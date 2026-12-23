/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.integrationtest;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.common.testing.GcFinalization;
import com.google.protobuf.InvalidProtocolBufferException;
import com.linecorp.armeria.common.HttpResponse;
import com.linecorp.armeria.common.HttpStatus;
import com.linecorp.armeria.server.ServerBuilder;
import com.linecorp.armeria.testing.junit5.server.ServerExtension;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import java.io.File;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.net.URLClassLoader;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

class ClassLoaderCollectionTest {

  private static final String APP_CLASS_NAME =
      "io.opentelemetry.integrationtest.ClassLoaderCollectionApp";

  // The HTTP client creates long-lived daemon threads. Delegate those libraries to the test class
  // loader so their threads do not retain the isolated application class loader.
  private static final List<String> SHARED_PACKAGE_PREFIXES =
      Arrays.asList("kotlin.", "kotlinx.", "okhttp3.", "okio.");

  private static final ClassLoader HOST_CLASS_LOADER = ClassLoader.getSystemClassLoader();

  private static final AtomicReference<ExportTraceServiceRequest> receivedRequest =
      new AtomicReference<>();

  @RegisterExtension
  static final ServerExtension server =
      new ServerExtension() {
        @Override
        protected void configure(ServerBuilder sb) {
          sb.service(
              "/v1/traces",
              (ctx, req) -> {
                CompletableFuture<HttpResponse> response =
                    req.aggregate()
                        .thenApply(aggregated -> {
                          try {
                            receivedRequest.set(
                                ExportTraceServiceRequest.parseFrom(aggregated.content().array()));
                          } catch (InvalidProtocolBufferException e) {
                            return HttpResponse.of(HttpStatus.BAD_REQUEST);
                          }
                          return HttpResponse.of(HttpStatus.OK);
                        });
                return HttpResponse.of(response);
              });
          sb.http(0);
        }
      };

  /**
   * Creates OkHttp's shared TaskRunner and Okio watchdog threads before the application runs so
   * they are created by the test class loader. On Java 8-17 a new thread captures the protection
   * domains of the classes on the creating thread's stack; if these long-lived threads were first
   * created by application-loaded code, they would retain the application class loader.
   */
  @BeforeAll
  static void warmUpHttpClient() throws Exception {
    OkHttpClient client = new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(2)).build();
    try (Response response =
        client
            .newCall(
                new Request.Builder()
                    .url("http://localhost:" + server.httpPort() + "/v1/traces")
                    .build())
            .execute()) {
      assertThat(response.code()).isEqualTo(200);
    }
  }

  @BeforeEach
  void reset() {
    receivedRequest.set(null);
  }

  @Test
  @Timeout(60)
  void applicationClassLoaderIsCollectedAfterExportAndShutdown() throws Exception {
    URL[] classpath = classpathUrls();
    String endpoint = "http://localhost:" + server.httpPort() + "/v1/traces";
    ExecutorService exporterExecutor =
        Executors.newSingleThreadExecutor(runnable -> {
          Thread thread = new Thread(runnable, "classloader-collection-test");
          thread.setDaemon(true);
          return thread;
        });
    // Create the executor thread before running the application so it also captures the test
    // class loader's protection domains rather than the application's.
    exporterExecutor.submit(() -> {}).get();
    AtomicReference<WeakReference<ClassLoader>> loaderReference = new AtomicReference<>();
    AtomicReference<Throwable> appFailure = new AtomicReference<>();
    CountDownLatch appFinished = new CountDownLatch(1);
    CountDownLatch releaseThread = new CountDownLatch(1);

    // The application thread and export executor are owned by the test and stay alive after SDK
    // shutdown so that thread termination cannot mask retained thread-local state.
    Thread applicationThread =
        new Thread(
            () -> {
              try {
                loaderReference.set(runApp(classpath, endpoint, exporterExecutor));
              } catch (Throwable t) {
                appFailure.set(t);
              } finally {
                appFinished.countDown();
              }
              awaitUninterruptibly(releaseThread);
            },
            "classloader-collection-application");

    applicationThread.start();
    try {
      assertThat(appFinished.await(30, TimeUnit.SECONDS)).isTrue();
      if (appFailure.get() != null) {
        throw new AssertionError("Application failed", appFailure.get());
      }

      ExportTraceServiceRequest request = receivedRequest.get();
      assertThat(request).isNotNull();
      assertThat(request.getResourceSpansList()).hasSize(1);
      ResourceSpans resourceSpans = request.getResourceSpans(0);
      assertThat(resourceSpans.getScopeSpansList()).hasSize(1);
      ScopeSpans scopeSpans = resourceSpans.getScopeSpans(0);
      assertThat(scopeSpans.getSpansList()).hasSize(1);
      assertThat(scopeSpans.getSpans(0).getName()).isEqualTo("export");

      // Fails while the export thread still retains application classes in thread-local state,
      // which is how a real application class loader would be kept alive after shutdown.
      GcFinalization.awaitClear(loaderReference.get());
    } finally {
      releaseThread.countDown();
      applicationThread.join(TimeUnit.SECONDS.toMillis(10));
      exporterExecutor.shutdownNow();
      exporterExecutor.awaitTermination(10, TimeUnit.SECONDS);
    }
  }

  /**
   * Runs the application in an isolated class loader and returns a weak reference to it. Kept in a
   * separate method so the application thread does not hold a strong reference to the loader while
   * it waits for the test to finish.
   */
  private static WeakReference<ClassLoader> runApp(
      URL[] classpath, String endpoint, ExecutorService exporterExecutor) throws Exception {
    // Use the platform class loader as the parent so JDK classes resolve, while OpenTelemetry and
    // application classes are defined by the isolated loader rather than the test class loader.
    URLClassLoader appClassLoader =
        new URLClassLoader(classpath, HOST_CLASS_LOADER.getParent()) {
          @Override
          protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            for (String prefix : SHARED_PACKAGE_PREFIXES) {
              if (name.startsWith(prefix)) {
                return HOST_CLASS_LOADER.loadClass(name);
              }
            }
            return super.loadClass(name, resolve);
          }
        };
    try {
      Class<?> appClass = Class.forName(APP_CLASS_NAME, true, appClassLoader);
      appClass
          .getMethod("run", String.class, ExecutorService.class)
          .invoke(null, endpoint, exporterExecutor);
    } finally {
      appClassLoader.close();
    }
    return new WeakReference<>(appClassLoader);
  }

  private static URL[] classpathUrls() throws Exception {
    List<URL> urls = new ArrayList<>();
    for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
      if (!entry.isEmpty()) {
        urls.add(new File(entry).toURI().toURL());
      }
    }
    return urls.toArray(new URL[0]);
  }

  private static void awaitUninterruptibly(CountDownLatch latch) {
    boolean interrupted = false;
    try {
      while (true) {
        try {
          latch.await();
          return;
        } catch (InterruptedException e) {
          interrupted = true;
        }
      }
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }
}
