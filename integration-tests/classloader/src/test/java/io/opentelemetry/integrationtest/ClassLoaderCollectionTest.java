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
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;

class ClassLoaderCollectionTest {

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

  @Test
  @Timeout(60)
  void applicationClassLoaderIsCollectedAfterExportAndShutdown() throws Exception {
    receivedRequest.set(null);
    URL[] classpath = classpathUrls();
    String endpoint = "http://localhost:" + server.httpPort() + "/v1/traces";
    ExecutorService exporterExecutor =
        Executors.newSingleThreadExecutor(runnable -> {
          Thread thread = new Thread(runnable, "classloader-collection-test");
          thread.setDaemon(true);
          return thread;
        });
    try {
      // Start the export worker on the host before the isolated application can create it.
      // Both the test thread and this worker stay alive through the GC check.
      Thread exportThread = exporterExecutor.submit(Thread::currentThread).get();
      ReferenceQueue<ClassLoader> collected = new ReferenceQueue<>();
      WeakReference<ClassLoader> loaderReference =
          runApp(classpath, endpoint, exporterExecutor, collected);

      // Shutdown may complete inside the HTTP callback. Let that callback return before GC.
      assertThat(exporterExecutor.submit(Thread::currentThread).get()).isSameAs(exportThread);
      ExportTraceServiceRequest request = receivedRequest.get();
      assertThat(request).isNotNull();
      assertThat(request.getResourceSpansList()).hasSize(1);
      ResourceSpans resourceSpans = request.getResourceSpans(0);
      assertThat(resourceSpans.getScopeSpansList()).hasSize(1);
      ScopeSpans scopeSpans = resourceSpans.getScopeSpans(0);
      assertThat(scopeSpans.getSpansList()).hasSize(1);
      assertThat(scopeSpans.getSpans(0).getName()).isEqualTo("export");

      // Wait for the GC notification without repeatedly dereferencing the loader.
      GcFinalization.awaitDone(() -> loaderReference.equals(collected.poll()));
      // Terminating the worker would clear its thread-locals and mask a leak.
      assertThat(exportThread.isAlive()).isTrue();
    } finally {
      exporterExecutor.shutdownNow();
      exporterExecutor.awaitTermination(10, TimeUnit.SECONDS);
    }
  }

  /**
   * Runs the application in an isolated class loader and returns a weak reference to it. Kept in a
   * separate method so the test thread drops all strong references before checking for collection.
   */
  private static WeakReference<ClassLoader> runApp(
      URL[] classpath,
      String endpoint,
      ExecutorService exporterExecutor,
      ReferenceQueue<ClassLoader> collected)
      throws Exception {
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
      Class<?> appClass =
          Class.forName(ClassLoaderCollectionApp.class.getName(), true, appClassLoader);
      assertThat(appClass.getClassLoader()).isSameAs(appClassLoader);
      appClass
          .getMethod("run", String.class, ExecutorService.class)
          .invoke(null, endpoint, exporterExecutor);
    } finally {
      appClassLoader.close();
    }
    return new WeakReference<>(appClassLoader, collected);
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
}
