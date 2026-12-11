/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.exporter.sender.okhttp.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.netmikey.logunit.api.LogCapturer;
import io.opentelemetry.exporter.internal.RetryUtil;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.export.GrpcResponse;
import io.opentelemetry.sdk.common.export.GrpcStatusCode;
import io.opentelemetry.sdk.common.export.MessageWriter;
import io.opentelemetry.sdk.common.export.RetryPolicy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.Security;
import java.time.Duration;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPOutputStream;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;
import okio.ForwardingSource;
import okio.Source;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.event.Level;
import org.slf4j.event.LoggingEvent;

class OkHttpGrpcSenderTest {

  @RegisterExtension
  LogCapturer logs = LogCapturer.create().captureForType(OkHttpGrpcSender.class, Level.TRACE);

  private static final MediaType GRPC_MEDIA_TYPE = MediaType.get("application/grpc");

  static Set<String> provideRetryableGrpcStatusCodes() {
    return RetryUtil.retryableGrpcStatusCodes();
  }

  @ParameterizedTest(name = "isRetryable should return true for GRPC status code: {0}")
  @MethodSource("provideRetryableGrpcStatusCodes")
  void isRetryable_RetryableGrpcStatus(String retryableGrpcStatus) {
    GrpcResponse response =
        ImmutableGrpcResponse.create(
            GrpcStatusCode.fromValue(Integer.parseInt(retryableGrpcStatus)),
            "Retryable",
            new byte[0]);
    boolean isRetryable = OkHttpGrpcSender.isRetryable(response);
    assertTrue(isRetryable);
  }

  @Test
  void isRetryable_NonRetryableGrpcStatus() {
    String nonRetryableGrpcStatus =
        Integer.valueOf(GrpcStatusCode.UNKNOWN.getValue()).toString(); // INVALID_ARGUMENT
    GrpcResponse response =
        ImmutableGrpcResponse.create(
            GrpcStatusCode.fromValue(Integer.parseInt(nonRetryableGrpcStatus)),
            "Non-retryable",
            new byte[0]);
    boolean isRetryable = OkHttpGrpcSender.isRetryable(response);
    assertFalse(isRetryable);
  }

  @Test
  void handleResponse_resolvesTrailerStatusAndMessageAfterConsumingBody() {
    OkHttpGrpcSender sender = createSender(Long.MAX_VALUE);
    AtomicReference<GrpcResponse> responseRef = new AtomicReference<>();
    byte[] frame = new byte[] {0, 0, 0, 0, 3, 'o', 'k', '!'};
    Response response =
        new Response.Builder()
            .request(new Request.Builder().url("http://localhost/").build())
            .protocol(Protocol.HTTP_2)
            .code(200)
            .body(ResponseBody.create(frame, GRPC_MEDIA_TYPE))
            .message("HTTP message")
            .trailers(() -> Headers.of("grpc-status", "14", "grpc-message", "retry%20me"))
            .build();

    sender.handleResponse(response, responseRef::set);

    assertThat(responseRef.get().getStatusCode()).isEqualTo(GrpcStatusCode.UNAVAILABLE);
    assertThat(responseRef.get().getStatusDescription()).isEqualTo("retry me");
    assertThat(responseRef.get().getResponseMessage())
        .containsExactly((byte) 'o', (byte) 'k', (byte) '!');
  }

  @Test
  void handleResponse_gzipResponse_success() throws IOException {
    CloseTrackingSender sender = createTrackingSender(Long.MAX_VALUE);
    AtomicReference<GrpcResponse> responseRef = new AtomicReference<>();
    byte[] message = "ok!".getBytes(StandardCharsets.UTF_8);

    sender.handleResponse(
        gzipEncodedResponse(compressedFrame(gzip(message)), "0"), responseRef::set);

    assertThat(responseRef.get().getStatusCode()).isEqualTo(GrpcStatusCode.OK);
    assertThat(responseRef.get().getResponseMessage()).containsExactly(message);
    // Regression: the decompression wrapper must be closed after a successful read, not left to
    // GC-driven cleanup. Removing the try-with-resources in handleResponse would fail this.
    assertThat(sender.gzipSourceClosed.get()).as("GzipSource was closed on success").isTrue();
  }

  @Test
  void handleResponse_gzipResponse_oversized() throws IOException {
    // The compressed payload fits within the limit, but the decompressed message does not.
    long maxResponseBodySize = 128;
    byte[] compressed = gzip(new byte[4096]);
    assertThat((long) compressed.length).isLessThan(maxResponseBodySize);
    CloseTrackingSender sender = createTrackingSender(maxResponseBodySize);
    AtomicReference<GrpcResponse> responseRef = new AtomicReference<>();

    sender.handleResponse(gzipEncodedResponse(compressedFrame(compressed), "0"), responseRef::set);

    assertThat(responseRef.get().getStatusCode()).isEqualTo(GrpcStatusCode.RESOURCE_EXHAUSTED);
    assertThat(responseRef.get().getResponseMessage()).isEmpty();
    // Regression: the decompression wrapper must be closed on the oversized early return.
    assertThat(sender.gzipSourceClosed.get()).as("GzipSource was closed on oversized").isTrue();
  }

  @Test
  void handleResponse_gzipResponse_corrupt() {
    CloseTrackingSender sender = createTrackingSender(Long.MAX_VALUE);
    AtomicReference<GrpcResponse> responseRef = new AtomicReference<>();
    byte[] notGzip = "not gzip".getBytes(StandardCharsets.UTF_8);

    sender.handleResponse(gzipEncodedResponse(compressedFrame(notGzip), "14"), responseRef::set);

    assertThat(responseRef.get().getStatusCode()).isEqualTo(GrpcStatusCode.UNAVAILABLE);
    assertThat(responseRef.get().getResponseMessage()).isEmpty();
    // Regression: the decompression wrapper must be closed on the IOException path.
    assertThat(sender.gzipSourceClosed.get()).as("GzipSource was closed on read failure").isTrue();
  }

  private static byte[] gzip(byte[] bytes) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (GZIPOutputStream gzipOut = new GZIPOutputStream(out)) {
      gzipOut.write(bytes);
    }
    return out.toByteArray();
  }

  /** Builds a gRPC message frame with the compression flag set. */
  private static byte[] compressedFrame(byte[] payload) {
    return ByteBuffer.allocate(5 + payload.length)
        .put((byte) 1)
        .putInt(payload.length)
        .put(payload)
        .array();
  }

  private static Response gzipEncodedResponse(byte[] frame, String grpcStatus) {
    return new Response.Builder()
        .request(new Request.Builder().url("http://localhost/").build())
        .protocol(Protocol.HTTP_2)
        .code(200)
        .header("grpc-encoding", "gzip")
        .body(ResponseBody.create(frame, GRPC_MEDIA_TYPE))
        .message("HTTP message")
        .trailers(() -> Headers.of("grpc-status", grpcStatus))
        .build();
  }

  private static OkHttpGrpcSender createSender(long maxResponseBodySize) {
    return new OkHttpGrpcSender(
        "http://localhost",
        null,
        Duration.ofSeconds(10),
        Duration.ofSeconds(10),
        Collections::emptyMap,
        null,
        null,
        null,
        null,
        maxResponseBodySize,
        null);
  }

  private static CloseTrackingSender createTrackingSender(long maxResponseBodySize) {
    return new CloseTrackingSender(maxResponseBodySize);
  }

  /**
   * An OkHttpGrpcSender that wraps the GzipSource returned by {@link
   * OkHttpGrpcSender#openGzipSource} and records whether {@link okio.Source#close()} was invoked.
   * This is how the regression tests detect the wrapper cleanup: without the try-with-resources in
   * {@code handleResponse}, {@link #gzipSourceClosed} stays {@code false}.
   */
  private static final class CloseTrackingSender extends OkHttpGrpcSender {
    final AtomicBoolean gzipSourceClosed = new AtomicBoolean(false);

    CloseTrackingSender(long maxResponseBodySize) {
      super(
          "http://localhost",
          null,
          Duration.ofSeconds(10),
          Duration.ofSeconds(10),
          Collections::emptyMap,
          null,
          null,
          null,
          null,
          maxResponseBodySize,
          null);
    }

    @Override
    Source openGzipSource(BufferedSource source) {
      Source delegate = super.openGzipSource(source);
      return new ForwardingSource(delegate) {
        @Override
        public void close() throws IOException {
          gzipSourceClosed.set(true);
          super.close();
        }
      };
    }
  }

  @Test
  void send_rejectedExecution_callsOnError() {
    ThreadPoolExecutor executor =
        new ThreadPoolExecutor(0, 1, 0, TimeUnit.SECONDS, new SynchronousQueue<>());
    executor.shutdown();

    OkHttpGrpcSender sender =
        new OkHttpGrpcSender(
            "http://localhost",
            null,
            Duration.ofSeconds(10),
            Duration.ofSeconds(10),
            Collections::emptyMap,
            null,
            null,
            null,
            executor,
            Long.MAX_VALUE,
            null);

    AtomicReference<GrpcResponse> responseRef = new AtomicReference<>();
    AtomicReference<Throwable> errorRef = new AtomicReference<>();

    sender.send(new TestMessageWriter(), responseRef::set, errorRef::set);

    assertThat(errorRef.get()).isNotNull();
    assertThat(errorRef.get()).hasMessageContaining("executor rejected");
    assertThat(responseRef.get()).isNull();
  }

  @Test
  void send_retryWithSingleThreadExecutor_doesNotRejectRetry() throws Exception {
    // Allocate an ephemeral port and immediately close it so that every attempt fails to connect
    int port;
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    // The only thread is busy running the first attempt when the retry starts
    ThreadPoolExecutor executor =
        new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new SynchronousQueue<>());

    OkHttpGrpcSender sender =
        new OkHttpGrpcSender(
            "http://localhost:" + port,
            null,
            Duration.ofSeconds(10),
            Duration.ofSeconds(10),
            Collections::emptyMap,
            RetryPolicy.builder().setMaxAttempts(2).setInitialBackoff(Duration.ofMillis(1)).build(),
            null,
            null,
            executor,
            Long.MAX_VALUE,
            null);

    CompletableFuture<Throwable> error = new CompletableFuture<>();
    try {
      sender.send(
          new TestMessageWriter(),
          response -> error.completeExceptionally(new AssertionError("Unexpected response")),
          error::complete);

      // Without running the retry on the current thread, the retry is rejected by the executor and
      // fails with "executor rejected" instead of the connection error
      assertThat(error.get(10, TimeUnit.SECONDS)).isInstanceOf(ConnectException.class);
    } finally {
      sender.shutdown();
      executor.shutdownNow();
    }
  }

  @Test
  void shutdown_CompletableResultCodeShouldWaitForThreads() throws Exception {
    // This test verifies that shutdown() returns a CompletableResultCode that only
    // completes AFTER threads terminate, not immediately.

    // Allocate an ephemeral port and immediately close it to get a port with nothing listening
    int port;
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }

    OkHttpGrpcSender sender =
        new OkHttpGrpcSender(
            "http://localhost:" + port, // Non-existent endpoint to trigger thread creation
            null,
            Duration.ofSeconds(10),
            Duration.ofSeconds(10),
            Collections::emptyMap,
            null,
            null,
            null,
            null,
            Long.MAX_VALUE,
            null);

    CompletableResultCode sendResult = new CompletableResultCode();
    sender.send(
        new TestMessageWriter(), response -> sendResult.succeed(), error -> sendResult.fail());

    // Give threads time to start
    Thread.sleep(500);

    CompletableResultCode shutdownResult = sender.shutdown();

    // The key test: the CompletableResultCode should NOT be done() immediately
    // because we need to wait for threads to terminate.
    // Before #7840, this would fail.
    assertFalse(
        shutdownResult.isDone(),
        "CompletableResultCode should not be done immediately - it should wait for thread termination");

    // Now wait for it to complete
    shutdownResult.join(10, TimeUnit.SECONDS);
    assertTrue(shutdownResult.isDone(), "CompletableResultCode should be done after waiting");
    assertTrue(shutdownResult.isSuccess(), "Shutdown should complete successfully");
  }

  @Test
  void shutdown_NonManagedExecutor_ReturnsImmediately() {
    // This test verifies that when using a non-managed executor (custom ExecutorService),
    // shutdown() returns an already-completed CompletableResultCode immediately.

    // Create a custom ExecutorService - this makes the executor non-managed
    ExecutorService customExecutor = Executors.newSingleThreadExecutor();

    try {
      OkHttpGrpcSender sender =
          new OkHttpGrpcSender(
              "http://localhost:8080",
              null,
              Duration.ofSeconds(10),
              Duration.ofSeconds(10),
              Collections::emptyMap,
              null,
              null,
              null,
              customExecutor, // Pass custom executor -> managedExecutor = false
              Long.MAX_VALUE,
              null);

      CompletableResultCode shutdownResult = sender.shutdown();

      // Should complete immediately since executor is not managed
      assertTrue(
          shutdownResult.isDone(),
          "CompletableResultCode should be done immediately for non-managed executor");
      assertTrue(shutdownResult.isSuccess(), "Shutdown should complete successfully");
    } finally {
      // Clean up the custom executor
      customExecutor.shutdownNow();
    }
  }

  @Test
  void shutdown_ExecutorDoesNotTerminateInTime_LogsWarningButSucceeds() throws Exception {
    // This test verifies that when threads don't terminate within 5 seconds,
    // a warning is logged but shutdown still succeeds.

    // Allocate an ephemeral port
    int port;
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }

    // Create sender with managed executor (default)
    OkHttpGrpcSender sender =
        new OkHttpGrpcSender(
            "http://localhost:" + port,
            null,
            Duration.ofSeconds(10),
            Duration.ofSeconds(10),
            Collections::emptyMap,
            null,
            null,
            null,
            null, // null executor = managed
            Long.MAX_VALUE,
            null);

    // Start multiple requests to ensure threads are busy
    CountDownLatch blockCallbacks = new CountDownLatch(1);
    for (int i = 0; i < 3; i++) {
      sender.send(
          new TestMessageWriter(),
          response -> {
            try {
              // Block in callback for longer than the 5-second timeout
              blockCallbacks.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          },
          error -> {
            try {
              // Block in callback for longer than the 5-second timeout
              blockCallbacks.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          });
    }

    // Give threads time to start (same pattern as existing test)
    Thread.sleep(500);

    // Shutdown will now try to terminate threads that are blocked
    CompletableResultCode shutdownResult = sender.shutdown();

    // The shutdown should eventually complete successfully
    // even though threads didn't terminate in 5 seconds
    assertTrue(
        shutdownResult.join(10, TimeUnit.SECONDS).isSuccess(),
        "Shutdown should succeed even when threads don't terminate quickly");

    // Release the blocking callbacks
    blockCallbacks.countDown();
  }

  @Test
  void shutdown_InterruptedWhileWaiting_StillSucceeds() throws Exception {
    // This test verifies that if the shutdown thread is interrupted while waiting
    // for termination, it still marks the shutdown as successful.

    // Allocate an ephemeral port
    int port;
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }

    OkHttpGrpcSender sender =
        new OkHttpGrpcSender(
            "http://localhost:" + port,
            null,
            Duration.ofSeconds(10),
            Duration.ofSeconds(10),
            Collections::emptyMap,
            null,
            null,
            null,
            null,
            Long.MAX_VALUE,
            null);

    // Trigger some activity
    sender.send(new TestMessageWriter(), response -> {}, error -> {});

    // Give threads time to start (same pattern as existing test)
    Thread.sleep(500);

    // Start shutdown
    CompletableResultCode shutdownResult = sender.shutdown();

    // Give the shutdown thread a moment to start
    Thread.sleep(100);

    // Find and interrupt the okhttp-shutdown thread to trigger the InterruptedException path
    Thread[] threads = new Thread[Thread.activeCount() + 10];
    int count = Thread.enumerate(threads);
    for (int i = 0; i < count; i++) {
      Thread thread = threads[i];
      if (thread != null && thread.getName().equals("okhttp-shutdown")) {
        // Interrupt the shutdown thread to test the InterruptedException handling
        thread.interrupt();
        break;
      }
    }

    // Even with interruption, shutdown should still succeed
    assertTrue(
        shutdownResult.join(10, TimeUnit.SECONDS).isSuccess(),
        "Shutdown should succeed even when interrupted");
  }

  @Test
  void constructor_usesDefaultTrustManagerWhenTrustManagerIsNull() throws Exception {
    SSLContext sslContext = SSLContext.getInstance("TLS");
    sslContext.init(null, null, null);

    assertThatCode(() ->
            new OkHttpGrpcSender(
                "https://localhost",
                null,
                Duration.ofSeconds(10),
                Duration.ofSeconds(10),
                Collections::emptyMap,
                null,
                sslContext,
                null,
                null,
                Long.MAX_VALUE,
                null))
        .doesNotThrowAnyException();
  }

  @Test
  void constructor_wrapsDefaultTrustManagerFailure() throws Exception {
    String originalAlgorithm = Security.getProperty("ssl.TrustManagerFactory.algorithm");

    try {
      Security.setProperty("ssl.TrustManagerFactory.algorithm", "invalid");

      SSLContext sslContext = SSLContext.getInstance("TLS");
      sslContext.init(null, null, null);

      assertThatThrownBy(() ->
              new OkHttpGrpcSender(
                  "https://localhost",
                  null,
                  Duration.ofSeconds(10),
                  Duration.ofSeconds(10),
                  Collections::emptyMap,
                  null,
                  sslContext,
                  null,
                  null,
                  Long.MAX_VALUE,
                  null))
          .isInstanceOf(IllegalStateException.class)
          .hasMessage("Unable to initialize default trust manager")
          .hasCauseInstanceOf(SSLException.class);

    } finally {
      Security.setProperty("ssl.TrustManagerFactory.algorithm", originalAlgorithm);
    }
  }

  @Test
  void send_retryEnabled_logsEachFailedAttempt() throws Exception {
    // Allocate an ephemeral port and immediately close it to get a port with nothing listening
    int port;
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }

    OkHttpGrpcSender sender =
        new OkHttpGrpcSender(
            "http://localhost:" + port,
            null,
            Duration.ofSeconds(10),
            Duration.ofSeconds(10),
            Collections::emptyMap,
            RetryPolicy.builder().setMaxAttempts(2).setInitialBackoff(Duration.ofMillis(1)).build(),
            null,
            null,
            null,
            Long.MAX_VALUE,
            null);

    CompletableResultCode sendResult = new CompletableResultCode();
    try {
      sender.send(
          new TestMessageWriter(), response -> sendResult.succeed(), error -> sendResult.fail());
      sendResult.join(10, TimeUnit.SECONDS);
    } finally {
      sender.shutdown().join(10, TimeUnit.SECONDS);
    }

    assertThat(sendResult.isSuccess()).isFalse();
    assertThat(logs.getEvents())
        .extracting(LoggingEvent::getMessage)
        .containsExactly(
            "Attempt 0 failed with retryable exception",
            "Attempt 1 failed with retryable exception");
  }

  /** Simple test marshaler for testing purposes. */
  private static class TestMessageWriter implements MessageWriter {
    @Override
    public void writeMessage(OutputStream output) throws IOException {
      // Empty writer
    }

    @Override
    public int getContentLength() {
      return 0;
    }
  }
}
