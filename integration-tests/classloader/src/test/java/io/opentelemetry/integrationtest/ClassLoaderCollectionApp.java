/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.integrationtest;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.time.Duration;
import java.util.concurrent.ExecutorService;

/**
 * Emits and exports a span using the SDK and OTLP HTTP exporter APIs.
 *
 * <p>This class is loaded reflectively by {@link ClassLoaderCollectionTest} in an isolated class
 * loader, so it must not reference anything from the test class loader. The exporter uses the real
 * HTTP sender and the provided executor, which is owned by the test and kept alive after SDK
 * shutdown.
 *
 * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
 * at any time.
 */
public final class ClassLoaderCollectionApp {

  private ClassLoaderCollectionApp() {}

  public static void run(String endpoint, ExecutorService executorService) {
    OtlpHttpSpanExporter exporter =
        OtlpHttpSpanExporter.builder()
            .setEndpoint(endpoint)
            .setExecutorService(executorService)
            // On older JDKs, OkHttp helper threads can inherit the protection domains of
            // application code on the stack. Avoid starting them from the retry interceptor
            // or from connection pool cleanup during exporter shutdown.
            .setRetryPolicy(null)
            .addHeader("Connection", "close")
            // Okio's watchdog can retain the call until its timeout. Keep this below the
            // GC assertion's timeout while allowing for a cold start on busy CI workers.
            .setTimeout(Duration.ofSeconds(5))
            .build();
    SdkTracerProvider tracerProvider =
        SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
    try {
      Span span = tracerProvider.get("classloader-test").spanBuilder("export").startSpan();
      span.end();
    } finally {
      tracerProvider.close();
    }
  }
}
