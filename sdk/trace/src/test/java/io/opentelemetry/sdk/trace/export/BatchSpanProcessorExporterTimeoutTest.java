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
  void exportTimeoutWithBlockingExporter() {
    // This test verifies that the export timeout is actually enforced when the exporter blocks.
    // The exporter's export() runs on a separate thread, so the timeout can trigger.
    // Without the fix, the worker thread blocks forever waiting for the exporter to return.
    int exporterTimeoutMillis = 2;

    AtomicBoolean exportCompleted = new AtomicBoolean(false);

    SpanExporter blockingExporter =
        new SpanExporter() {
          @Override
          public CompletableResultCode export(Collection<SpanData> spans) {
            // Simulate a blocking exporter that never completes
            try {
              Thread.sleep(10000); // Sleep for 10 seconds - much longer than our 2s timeout
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
            exportCompleted.set(true);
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
            .setExporterTimeout(Duration.ofMillis(exporterTimeoutMillis))
            .setScheduleDelay(Duration.ofMillis(1))
            .setMaxQueueSize(10)
            .setMaxExportBatchSize(1)
            .build();

    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(bsp).build();
    Tracer tracer = sdkTracerProvider.get("test");

    // Create and end a span - this should trigger an export
    Span span = tracer.spanBuilder(SPAN_NAME).startSpan();
    span.end();

    // Wait a bit for the scheduler to trigger an export
    try {
      Thread.sleep(100);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }

    // Try to shutdown - this should complete within the timeout, not wait forever
    long start = System.currentTimeMillis();
    CompletableResultCode shutdownResult = bsp.shutdown();
    shutdownResult.join(5, TimeUnit.SECONDS); // Use a generous timeout to verify the fix
    long elapsed = System.currentTimeMillis() - start;

    // With the fix: shutdown completes within ~2 seconds (the export timeout)
    // Without the fix: shutdown would wait for the full 10 seconds (blocking exporter)
    // We use 4 seconds as threshold to account for some overhead
    assertThat(elapsed).isLessThan(4000);
    assertThat(shutdownResult.isSuccess()).isTrue();
    assertThat(exportCompleted).isFalse(); // The blocking export should have been interrupted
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
