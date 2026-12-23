/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.trace.export;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.time.Duration;
import java.util.Collection;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Tests for BatchSpanProcessor export timeout behavior (Issue #7511).
 *
 * <p>Issue #7511: BatchSpanProcessor does not trigger export timeout when exporter blocks inside
 * export(). The fix runs the export on a separate thread so the timeout can be enforced.
 */
class BatchSpanProcessorExporterTimeoutTest {

  private static final String SPAN_NAME = "TestSpan";

  private SdkTracerProvider sdkTracerProvider;
  private BatchSpanProcessor bsp;

  @AfterEach
  void cleanup() {
    if (sdkTracerProvider != null) {
      sdkTracerProvider.shutdown();
    }
  }

  @Test
  @Timeout(10)
  void exportTimeoutWithBlockingExporter() throws InterruptedException {
    CountDownLatch exportStarted = new CountDownLatch(1);
    CountDownLatch exportInterrupted = new CountDownLatch(1);

    SpanExporter blockingExporter =
        new SpanExporter() {
          @Override
          public CompletableResultCode export(Collection<SpanData> spans) {
            exportStarted.countDown();
            try {
              new CountDownLatch(1).await();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              exportInterrupted.countDown();
              return CompletableResultCode.ofFailure();
            }
            return CompletableResultCode.ofSuccess();
          }

          @Override
          public CompletableResultCode flush() {
            return CompletableResultCode.ofSuccess();
          }

          @Override
          public CompletableResultCode shutdown() {
            return CompletableResultCode.ofSuccess();
          }
        };

    bsp =
        BatchSpanProcessor.builder(blockingExporter)
            .setExporterTimeout(Duration.ofMillis(100))
            .setScheduleDelay(Duration.ofMillis(1))
            .setMaxQueueSize(10)
            .setMaxExportBatchSize(1)
            .build();

    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(bsp).build();
    Tracer tracer = sdkTracerProvider.get("test");

    // Create and end a span - this should trigger an export
    Span span = tracer.spanBuilder(SPAN_NAME).startSpan();
    span.end();

    assertThat(exportStarted.await(2, TimeUnit.SECONDS)).isTrue();
    assertThat(bsp.shutdown().join(5, TimeUnit.SECONDS).isSuccess()).isTrue();
    assertThat(exportInterrupted.await(2, TimeUnit.SECONDS)).isTrue();
  }

  @Test
  @Timeout(10)
  void exporterTimeoutWithSlowExporter() {
    // This test verifies that forceFlush respects the export timeout
    int exporterTimeoutMillis = 50;

    CountDownLatch exportStarted = new CountDownLatch(1);
    CountDownLatch exportCanComplete = new CountDownLatch(1);

    SpanExporter slowExporter =
        new SpanExporter() {
          @Override
          public CompletableResultCode export(Collection<SpanData> spans) {
            exportStarted.countDown();
            try {
              exportCanComplete.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
            return CompletableResultCode.ofSuccess();
          }

          @Override
          public CompletableResultCode flush() {
            return CompletableResultCode.ofSuccess();
          }

          @Override
          public CompletableResultCode shutdown() {
            return CompletableResultCode.ofSuccess();
          }
        };

    bsp =
        BatchSpanProcessor.builder(slowExporter)
            .setExporterTimeout(Duration.ofMillis(exporterTimeoutMillis))
            .setScheduleDelay(Duration.ofMillis(1))
            .build();

    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(bsp).build();
    Tracer tracer = sdkTracerProvider.get("test");

    Span span = tracer.spanBuilder(SPAN_NAME).startSpan();
    span.end();

    // Wait for export to start
    assertThatCode(() -> exportStarted.await(2, TimeUnit.SECONDS)).doesNotThrowAnyException();

    // forceFlush should return quickly after the timeout
    long start = System.currentTimeMillis();
    CompletableResultCode flushResult = bsp.forceFlush();
    flushResult.join(2, TimeUnit.SECONDS);
    long elapsed = System.currentTimeMillis() - start;

    // With the fix: forceFlush completes within ~50-100ms (the export timeout)
    assertThat(elapsed).isLessThan(500);
    exportCanComplete.countDown(); // Allow the export to complete
  }

  @Test
  @Timeout(10)
  void normalExportCompletesSuccessfully() {
    // This test ensures normal exports still work correctly with the fix
    CountDownLatch exportCompleted = new CountDownLatch(1);
    AtomicBoolean exportSucceeded = new AtomicBoolean(false);

    SpanExporter normalExporter =
        new SpanExporter() {
          @Override
          public CompletableResultCode export(Collection<SpanData> spans) {
            exportSucceeded.set(true);
            exportCompleted.countDown();
            return CompletableResultCode.ofSuccess();
          }

          @Override
          public CompletableResultCode flush() {
            return CompletableResultCode.ofSuccess();
          }

          @Override
          public CompletableResultCode shutdown() {
            return CompletableResultCode.ofSuccess();
          }
        };

    bsp =
        BatchSpanProcessor.builder(normalExporter)
            .setExporterTimeout(Duration.ofMillis(5000))
            .setScheduleDelay(Duration.ofMillis(1))
            .build();

    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(bsp).build();
    Tracer tracer = sdkTracerProvider.get("test");

    Span span = tracer.spanBuilder(SPAN_NAME).startSpan();
    span.end();

    // Wait for export to complete
    assertThatCode(() -> exportCompleted.await(2, TimeUnit.SECONDS)).doesNotThrowAnyException();

    assertThat(exportSucceeded.get()).isTrue();

    CompletableResultCode flushResult = bsp.forceFlush();
    assertThat(flushResult.join(1, TimeUnit.SECONDS).isSuccess()).isTrue();
  }
}
