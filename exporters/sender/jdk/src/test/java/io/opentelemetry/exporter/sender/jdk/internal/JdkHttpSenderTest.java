/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.exporter.sender.jdk.internal;

import static org.assertj.core.api.Assertions.as;
import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.opentelemetry.api.impl.InstrumentationUtil;
import io.opentelemetry.context.Context;
import io.opentelemetry.exporter.internal.TlsUtil;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.export.HttpResponse;
import io.opentelemetry.sdk.common.export.MessageWriter;
import io.opentelemetry.sdk.common.export.RetryPolicy;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.ConnectException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledForJreRange;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class JdkHttpSenderTest {

  private final HttpClient realHttpClient =
      HttpClient.newBuilder().connectTimeout(Duration.ofMillis(10)).build();
  @Mock private HttpClient mockHttpClient;
  @Mock private JdkHttpSender.Sleeper sleeper;
  private JdkHttpSender sender;

  @BeforeEach
  void setup() throws IOException, InterruptedException {
    // Can't directly spy on HttpClient for some reason, so create a real instance and a mock that
    // delegates to the real thing
    when(mockHttpClient.send(any(), any()))
        .thenAnswer(invocation ->
            realHttpClient.send(invocation.getArgument(0), invocation.getArgument(1)));
    sender =
        new JdkHttpSender(
            mockHttpClient,
            // Connecting to a non-routable IP address to trigger connection timeout
            URI.create("http://10.255.255.1"),
            "text/plain",
            null,
            Duration.ofSeconds(10),
            Collections::emptyMap,
            RetryPolicy.builder().setMaxAttempts(2).setInitialBackoff(Duration.ofMillis(1)).build(),
            null,
            Long.MAX_VALUE);
  }

  @Test
  @EnabledForJreRange(
      minVersion = 21,
      disabledReason = "HttpClient#close has been added in Java 21")
  void testShutdown() throws Exception {
    CompletableResultCode result = sender.shutdown();
    result.join(1, TimeUnit.SECONDS);
    assertThat(result.isSuccess()).isTrue();
    Method close = HttpClient.class.getMethod("close");
    close.invoke(verify(mockHttpClient));
  }

  @Test
  @EnabledForJreRange(
      minVersion = 21,
      disabledReason = "HttpClient#close has been added in Java 21")
  void testShutdownException() throws Exception {
    Method close = HttpClient.class.getMethod("close");
    close.invoke(doThrow(new RuntimeException("testShutdownException")).when(mockHttpClient));

    CompletableResultCode result = sender.shutdown();
    result.join(1, TimeUnit.SECONDS);
    assertThat(result.isSuccess()).isFalse();
    assertThat(result.getFailureThrowable()).isInstanceOf(RuntimeException.class);
    assertThat(result.getFailureThrowable().getMessage()).isEqualTo("testShutdownException");
  }

  @Test
  void shutdown_managedExecutor_awaitsTermination() {
    CompletableResultCode result = sender.shutdown();
    result.join(10, TimeUnit.SECONDS);

    assertThat(result.isSuccess()).isTrue();
    assertThat(sender)
        .extracting("executorService", as(InstanceOfAssertFactories.type(ExecutorService.class)))
        .satisfies(executor -> assertThat(executor.isTerminated()).isTrue());
  }

  @Test
  void shutdown_nonManagedExecutor_doesNotShutDownExecutor() {
    ExecutorService customExecutor = Executors.newSingleThreadExecutor();
    try {
      JdkHttpSender testSender =
          new JdkHttpSender(
              mockHttpClient,
              URI.create("http://localhost"),
              "text/plain",
              null,
              Duration.ofSeconds(10),
              Collections::emptyMap,
              null,
              customExecutor,
              Long.MAX_VALUE);

      CompletableResultCode result = testSender.shutdown();

      assertThat(result.isDone()).isTrue();
      assertThat(result.isSuccess()).isTrue();
      assertThat(customExecutor.isShutdown()).isFalse();
    } finally {
      customExecutor.shutdownNow();
    }
  }

  @Test
  void sendInternal_RetryableConnectTimeoutException() throws IOException, InterruptedException {
    assertThatThrownBy(() -> sender.sendInternal(new NoOpRequestBodyWriter()))
        .satisfies(e ->
            assertThat((e instanceof HttpConnectTimeoutException) || (e instanceof IOException))
                .isTrue());

    verify(mockHttpClient, times(2)).send(any(), any());
  }

  @Test
  void sendInternal_RetryableConnectException() throws IOException, InterruptedException {
    sender =
        new JdkHttpSender(
            mockHttpClient,
            // Connecting to localhost on an unused port address to trigger
            // java.net.ConnectException (or java.net.http.HttpConnectTimeoutException on linux java
            // 11+)
            URI.create("http://localhost:" + freePort()),
            "text/plain",
            null,
            Duration.ofSeconds(10),
            Collections::emptyMap,
            RetryPolicy.builder().setMaxAttempts(2).setInitialBackoff(Duration.ofMillis(1)).build(),
            null,
            Long.MAX_VALUE);

    assertThatThrownBy(() -> sender.sendInternal(new NoOpRequestBodyWriter()))
        .satisfies(e ->
            assertThat(
                    (e instanceof ConnectException) || (e instanceof HttpConnectTimeoutException))
                .isTrue());

    verify(mockHttpClient, times(2)).send(any(), any());
  }

  private static int freePort() {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  @Test
  void sendInternal_RetryableIoException() throws IOException, InterruptedException {
    doThrow(new IOException("error!")).when(mockHttpClient).send(any(), any());

    assertThatThrownBy(() -> sender.sendInternal(new NoOpRequestBodyWriter()))
        .isInstanceOf(IOException.class)
        .hasMessage("error!");

    verify(mockHttpClient, times(2)).send(any(), any());
  }

  @ParameterizedTest
  @MethodSource("retryAfterArgs")
  @SuppressWarnings("unchecked") // Mockito uses a raw class token for HttpResponse<InputStream>.
  void sendInternal_retryAfter(String retryAfter, long minDelayNanos, long maxDelayNanos)
      throws IOException, InterruptedException {
    java.net.http.HttpResponse<InputStream> retryableResponse =
        mock(java.net.http.HttpResponse.class);
    when(retryableResponse.statusCode()).thenReturn(502);
    when(retryableResponse.body()).thenReturn(new ByteArrayInputStream(new byte[0]));
    when(retryableResponse.headers())
        .thenReturn(
            HttpHeaders.of(
                Collections.singletonMap("Retry-After", Collections.singletonList(retryAfter)),
                (a, b) -> true));
    java.net.http.HttpResponse<InputStream> successResponse =
        mock(java.net.http.HttpResponse.class);
    when(successResponse.statusCode()).thenReturn(200);
    when(successResponse.body()).thenReturn(new ByteArrayInputStream(new byte[0]));
    when(successResponse.headers())
        .thenReturn(HttpHeaders.of(Collections.emptyMap(), (a, b) -> true));
    doReturn(retryableResponse, successResponse).when(mockHttpClient).send(any(), any());

    JdkHttpSender testSender =
        new JdkHttpSender(
            mockHttpClient,
            URI.create("http://localhost"),
            "text/plain",
            null,
            Duration.ofMinutes(1),
            Collections::emptyMap,
            RetryPolicy.builder()
                .setMaxAttempts(2)
                .setInitialBackoff(Duration.ofSeconds(1))
                .setMaxBackoff(Duration.ofSeconds(1))
                .build(),
            null,
            Long.MAX_VALUE);
    try {
      assertThat(testSender.sendInternal(new NoOpRequestBodyWriter(), sleeper).getStatusCode())
          .isEqualTo(200);
      verify(mockHttpClient, times(2)).send(any(), any());
      ArgumentCaptor<Long> delayNanos = ArgumentCaptor.forClass(Long.class);
      verify(sleeper).sleep(delayNanos.capture());
      assertThat(delayNanos.getValue()).isBetween(minDelayNanos, maxDelayNanos);
    } finally {
      testSender.shutdown();
    }
  }

  private static Stream<Arguments> retryAfterArgs() {
    return Stream.of(
        Arguments.argumentSet("zero delay", "0", 0L, 0L),
        Arguments.argumentSet("nonzero delay", "2", 2_000_000_000L, 2_000_000_000L),
        Arguments.argumentSet(
            "malformed header", "not-a-retry-after", 800_000_000L, 1_200_000_000L));
  }

  @Test
  void sendInternal_NonRetryableException() throws IOException, InterruptedException {
    doThrow(new SSLException("unknown error")).when(mockHttpClient).send(any(), any());

    assertThatThrownBy(() -> sender.sendInternal(new NoOpRequestBodyWriter()))
        .isInstanceOf(IOException.class)
        .hasMessage("unknown error");

    verify(mockHttpClient, times(1)).send(any(), any());
  }

  @Test
  void defaultExecutor_isBounded() {
    JdkHttpSender defaultSender =
        new JdkHttpSender(
            URI.create("http://localhost"),
            "text/plain",
            null,
            Duration.ofNanos(1),
            Duration.ofSeconds(10),
            Collections::emptyMap,
            null,
            null,
            null,
            null,
            Long.MAX_VALUE,
            null,
            null);

    try {
      int expectedMax = Math.max(Runtime.getRuntime().availableProcessors(), 5);
      assertThat(defaultSender)
          .extracting(
              "executorService", as(InstanceOfAssertFactories.type(ThreadPoolExecutor.class)))
          .satisfies(executor -> {
            assertThat(executor.getMaximumPoolSize()).isEqualTo(expectedMax);
            assertThat(executor.getRejectedExecutionHandler())
                .isInstanceOf(ThreadPoolExecutor.AbortPolicy.class);
          });
    } finally {
      defaultSender.shutdown();
    }
  }

  @Test
  @EnabledForJreRange(minVersion = 20)
  void buildClient_rejectsDiscardedNamedGroups() throws Exception {
    HttpClient.Builder builder = mock(HttpClient.Builder.class);
    when(builder.build()).thenReturn(mockHttpClient);
    when(mockHttpClient.sslParameters()).thenReturn(new SSLParameters());

    assertThatThrownBy(
            () -> JdkHttpSender.buildClient(builder, Collections.singletonList("secp256r1")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("did not retain configured named groups")
        .hasMessageContaining("secp256r1");
    if (AutoCloseable.class.isInstance(mockHttpClient)) {
      HttpClient.class.getMethod("close").invoke(verify(mockHttpClient));
    }
  }

  @Test
  @EnabledForJreRange(minVersion = 20)
  void buildClient_retainsNamedGroups() {
    HttpClient.Builder builder = mock(HttpClient.Builder.class);
    when(builder.build()).thenReturn(mockHttpClient);
    SSLParameters params = new SSLParameters();
    TlsUtil.applyNamedGroups(params, Collections.singletonList("secp256r1"));
    when(mockHttpClient.sslParameters()).thenReturn(params);

    assertThat(JdkHttpSender.buildClient(builder, Collections.singletonList("secp256r1")))
        .isSameAs(mockHttpClient);
  }

  @Test
  void connectTimeout() {
    sender =
        new JdkHttpSender(
            URI.create("http://localhost"),
            "text/plain",
            null,
            Duration.ofNanos(1),
            Duration.ofSeconds(10),
            Collections::emptyMap,
            null,
            null,
            null,
            null,
            Long.MAX_VALUE,
            null,
            null);

    assertThat(sender)
        .extracting("client", as(InstanceOfAssertFactories.type(HttpClient.class)))
        .satisfies(httpClient ->
            assertThat(httpClient.connectTimeout().get()).isEqualTo(Duration.ofSeconds(10)));
  }

  @SuppressWarnings("unchecked") // Mockito uses a raw class token for HttpResponse<InputStream>.
  @Test
  void send_successfulResponse_callsOnResponse() throws Exception {
    java.net.http.HttpResponse<InputStream> mockJdkResponse =
        mock(java.net.http.HttpResponse.class);
    when(mockJdkResponse.statusCode()).thenReturn(200);
    when(mockJdkResponse.body()).thenReturn(new ByteArrayInputStream(new byte[0]));
    when(mockJdkResponse.headers())
        .thenReturn(HttpHeaders.of(Collections.emptyMap(), (a, b) -> true));
    doReturn(mockJdkResponse).when(mockHttpClient).send(any(), any());

    JdkHttpSender testSender =
        new JdkHttpSender(
            mockHttpClient,
            URI.create("http://localhost"),
            "text/plain",
            null,
            Duration.ofSeconds(10),
            Collections::emptyMap,
            null,
            null,
            Long.MAX_VALUE);

    try {
      CountDownLatch latch = new CountDownLatch(1);
      AtomicReference<HttpResponse> responseRef = new AtomicReference<>();
      AtomicReference<Throwable> errorRef = new AtomicReference<>();

      testSender.send(
          new NoOpRequestBodyWriter(),
          response -> {
            responseRef.set(response);
            latch.countDown();
          },
          error -> {
            errorRef.set(error);
            latch.countDown();
          });

      assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(responseRef.get()).isNotNull();
      assertThat(responseRef.get().getStatusCode()).isEqualTo(200);
      assertThat(errorRef.get()).isNull();
    } finally {
      testSender.shutdown();
    }
  }

  @SuppressWarnings("unchecked") // Mockito uses a raw class token for HttpResponse<InputStream>.
  @Test
  void sendInternal_unsupportedContentEncoding_closesBody() throws Exception {
    AtomicBoolean closed = new AtomicBoolean();
    java.net.http.HttpResponse<InputStream> mockJdkResponse =
        mock(java.net.http.HttpResponse.class);
    when(mockJdkResponse.statusCode()).thenReturn(200);
    when(mockJdkResponse.body())
        .thenReturn(
            new ByteArrayInputStream(new byte[0]) {
              @Override
              public void close() throws IOException {
                closed.set(true);
                super.close();
              }
            });
    when(mockJdkResponse.headers())
        .thenReturn(
            HttpHeaders.of(
                Collections.singletonMap("Content-Encoding", Collections.singletonList("br")),
                (a, b) -> true));
    doReturn(mockJdkResponse).when(mockHttpClient).send(any(), any());

    JdkHttpSender testSender =
        new JdkHttpSender(
            mockHttpClient,
            URI.create("http://localhost"),
            "text/plain",
            null,
            Duration.ofSeconds(10),
            Collections::emptyMap,
            null,
            null,
            Long.MAX_VALUE);

    try {
      assertThatThrownBy(() -> testSender.sendInternal(new NoOpRequestBodyWriter()))
          .isInstanceOf(IOException.class)
          .hasMessage("Unsupported Content-Encoding: br");
      assertThat(closed.get()).isTrue();
    } finally {
      testSender.shutdown();
    }
  }

  @Test
  void send_ioException_callsOnError() throws Exception {
    IOException exception = new IOException("send failed");
    doThrow(exception).when(mockHttpClient).send(any(), any());

    JdkHttpSender testSender =
        new JdkHttpSender(
            mockHttpClient,
            URI.create("http://localhost"),
            "text/plain",
            null,
            Duration.ofSeconds(10),
            Collections::emptyMap,
            null,
            null,
            Long.MAX_VALUE);

    try {
      CountDownLatch latch = new CountDownLatch(1);
      AtomicReference<HttpResponse> responseRef = new AtomicReference<>();
      AtomicReference<Throwable> errorRef = new AtomicReference<>();

      testSender.send(
          new NoOpRequestBodyWriter(),
          response -> {
            responseRef.set(response);
            latch.countDown();
          },
          error -> {
            errorRef.set(error);
            latch.countDown();
          });

      assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(errorRef.get()).isSameAs(exception);
      assertThat(responseRef.get()).isNull();
    } finally {
      testSender.shutdown();
    }
  }

  @Test
  void send_rejectedExecution_callsOnError() {
    ThreadPoolExecutor executor =
        new ThreadPoolExecutor(0, 1, 0, TimeUnit.SECONDS, new SynchronousQueue<>());
    executor.shutdown();

    JdkHttpSender testSender =
        new JdkHttpSender(
            mockHttpClient,
            URI.create("http://localhost"),
            "text/plain",
            null,
            Duration.ofSeconds(10),
            Collections::emptyMap,
            null,
            executor,
            Long.MAX_VALUE);

    AtomicReference<HttpResponse> responseRef = new AtomicReference<>();
    AtomicReference<Throwable> errorRef = new AtomicReference<>();

    testSender.send(new NoOpRequestBodyWriter(), responseRef::set, errorRef::set);

    assertThat(errorRef.get()).isNotNull();
    assertThat(errorRef.get()).isInstanceOf(RejectedExecutionException.class);
    assertThat(responseRef.get()).isNull();
  }

  @SuppressWarnings("unchecked") // Mockito uses a raw class token for HttpResponse<InputStream>.
  @Test
  void send_suppressesInstrumentation() throws Exception {
    java.net.http.HttpResponse<InputStream> mockJdkResponse =
        mock(java.net.http.HttpResponse.class);
    when(mockJdkResponse.statusCode()).thenReturn(200);
    when(mockJdkResponse.body()).thenReturn(new ByteArrayInputStream(new byte[0]));
    when(mockJdkResponse.headers())
        .thenReturn(HttpHeaders.of(Collections.emptyMap(), (a, b) -> true));

    AtomicBoolean suppressed = new AtomicBoolean(false);
    doAnswer(
            invocation -> {
              suppressed.set(InstrumentationUtil.shouldSuppressInstrumentation(Context.current()));
              return mockJdkResponse;
            })
        .when(mockHttpClient)
        .send(any(), any());

    // Context.taskWrapping stands in for the java agent's executor instrumentation, which
    // propagates the calling thread's context to the thread the request is sent on.
    ExecutorService executor = Context.taskWrapping(Executors.newSingleThreadExecutor());
    JdkHttpSender testSender =
        new JdkHttpSender(
            mockHttpClient,
            URI.create("http://localhost"),
            "text/plain",
            null,
            Duration.ofSeconds(10),
            Collections::emptyMap,
            null,
            executor,
            Long.MAX_VALUE);

    try {
      CountDownLatch latch = new CountDownLatch(1);

      testSender.send(
          new NoOpRequestBodyWriter(), response -> latch.countDown(), error -> latch.countDown());

      assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(suppressed.get()).isTrue();
    } finally {
      testSender.shutdown();
      executor.shutdownNow();
    }
  }

  private static class NoOpRequestBodyWriter implements MessageWriter {
    @Override
    public void writeMessage(OutputStream output) {}

    @Override
    public int getContentLength() {
      return 0;
    }
  }

  @SuppressWarnings("unchecked") // Mockito uses a raw class token for HttpResponse<InputStream>.
  @Test
  void sendInternal_gzipResponse_closesGzipWrapper() throws Exception {
    // A valid gzip payload (empty content) is enough — we care about close(), not content.
    ByteArrayOutputStream raw = new ByteArrayOutputStream();
    try (GZIPOutputStream gz = new GZIPOutputStream(raw)) {
      gz.write(new byte[0]);
    }
    byte[] gzipped = raw.toByteArray();

    AtomicInteger closeCount = new AtomicInteger();
    java.net.http.HttpResponse<InputStream> mockJdkResponse =
        mock(java.net.http.HttpResponse.class);
    when(mockJdkResponse.statusCode()).thenReturn(200);
    when(mockJdkResponse.body())
        .thenReturn(
            new ByteArrayInputStream(gzipped) {
              @Override
              public void close() throws IOException {
                closeCount.incrementAndGet();
                super.close();
              }
            });
    when(mockJdkResponse.headers())
        .thenReturn(
            HttpHeaders.of(
                Collections.singletonMap("Content-Encoding", Collections.singletonList("gzip")),
                (a, b) -> true));
    doReturn(mockJdkResponse).when(mockHttpClient).send(any(), any());

    JdkHttpSender testSender =
        new JdkHttpSender(
            mockHttpClient,
            URI.create("http://localhost"),
            "text/plain",
            null,
            Duration.ofSeconds(10),
            Collections::emptyMap,
            null,
            null,
            Long.MAX_VALUE);

    try {
      HttpResponse response = testSender.sendInternal(new NoOpRequestBodyWriter());
      assertThat(response.getStatusCode()).isEqualTo(200);
      // Without closing the GZIPInputStream wrapper the body stream is closed once by the outer
      // try-with-resources, leaking the wrapper's native Inflater. With the fix the wrapper is
      // also closed, which forwards close() to the underlying stream — so the counter is >= 2.
      assertThat(closeCount.get())
          .withFailMessage(
              "GZIPInputStream wrapper was not closed (close count = %d); its native Inflater"
                  + " would leak on every gzip response",
              closeCount.get())
          .isGreaterThanOrEqualTo(2);
    } finally {
      testSender.shutdown();
    }
  }
}
