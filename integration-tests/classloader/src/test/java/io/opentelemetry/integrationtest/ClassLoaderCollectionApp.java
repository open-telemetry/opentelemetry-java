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
    // Use a short call timeout: OkHttp's AsyncTimeout watchdog keeps the last scheduled call
    // timeout (and through it the RealCall, request body, and application classes) reachable
    // until the call timeout elapses. The default 10s timeout would race the GC assertion below.
    OtlpHttpSpanExporter exporter =
        OtlpHttpSpanExporter.builder()
            .setEndpoint(endpoint)
            .setExecutorService(executorService)
            .setTimeout(Duration.ofSeconds(2))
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
