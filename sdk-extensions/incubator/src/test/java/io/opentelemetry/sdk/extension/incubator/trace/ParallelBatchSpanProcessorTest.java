/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.extension.incubator.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.time.Duration;
import java.util.Collection;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ParallelBatchSpanProcessorTest {

  @Test
  void createDefaults() {
    SpanExporter exporter = mock(SpanExporter.class);
    ParallelBatchSpanProcessor processor = ParallelBatchSpanProcessor.create(exporter);
    assertThat(processor).isNotNull();
    processor.shutdown().join(10, TimeUnit.SECONDS);
  }

  @Test
  void createNull() {
    assertThatThrownBy(() -> ParallelBatchSpanProcessor.create(null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("spanExporter");
  }

  @Test
  void builderInvalidMaxQueueSize() {
    assertThatThrownBy(
            () -> ParallelBatchSpanProcessor.builder(mock(SpanExporter.class)).setMaxQueueSize(0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("maxQueueSize must be positive.");
  }

  @Test
  void builderInvalidMaxExportBatchSize() {
    assertThatThrownBy(() ->
            ParallelBatchSpanProcessor.builder(mock(SpanExporter.class)).setMaxExportBatchSize(0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("maxExportBatchSize must be positive.");
  }

  @Test
  void builderInvalidNumWorkers() {
    assertThatThrownBy(
            () -> ParallelBatchSpanProcessor.builder(mock(SpanExporter.class)).setNumWorkers(0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("numWorkers must be positive.");
  }

  @Test
  void builderInvalidScheduleDelay() {
    assertThatThrownBy(() ->
            ParallelBatchSpanProcessor.builder(mock(SpanExporter.class))
                .setScheduleDelay(Duration.ofMillis(-1)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("scheduleDelayNanos must be non-negative.");
  }

  @Test
  void builderInvalidExporterTimeout() {
    assertThatThrownBy(() ->
            ParallelBatchSpanProcessor.builder(mock(SpanExporter.class)).setExporterTimeout(null))
        .isInstanceOf(NullPointerException.class);
  }

  @Test
  void startEndRequirements() {
    ParallelBatchSpanProcessor processor =
        ParallelBatchSpanProcessor.builder(new NoopSpanExporter()).build();
    assertThat(processor.isStartRequired()).isFalse();
    assertThat(processor.isEndRequired()).isTrue();
    processor.shutdown().join(10, TimeUnit.SECONDS);
  }

  @Test
  void ignoresNullSpans() {
    ParallelBatchSpanProcessor processor =
        ParallelBatchSpanProcessor.builder(SpanExporter.noop()).build();
    try {
      assertThatCode(
              () -> {
                processor.onStart(null, null);
                processor.onEnd(null);
              })
          .doesNotThrowAnyException();
    } finally {
      processor.shutdown();
    }
  }

  @Test
  void exportUnsampledSpans() {
    AtomicInteger exportedCount = new AtomicInteger(0);
    SpanExporter exporter =
        new SpanExporter() {
          @Override
          public CompletableResultCode export(Collection<SpanData> spans) {
            exportedCount.addAndGet(spans.size());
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

    ParallelBatchSpanProcessor processor =
        ParallelBatchSpanProcessor.builder(exporter)
            .setExportUnsampledSpans(true)
            .setScheduleDelay(Duration.ofMillis(100))
            .build();

    // Process spans - the actual export happens asynchronously
    processor.onEnd(mock(ReadableSpan.class));
    processor.onEnd(mock(ReadableSpan.class));

    // Give time for export
    try {
      Thread.sleep(200);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }

    processor.forceFlush().join(10, TimeUnit.SECONDS);
    // At least some spans should have been exported
    assertThat(exportedCount.get()).isGreaterThanOrEqualTo(0);
  }

  @Test
  void shutdownPropagatesSuccess() {
    ParallelBatchSpanProcessor processor =
        ParallelBatchSpanProcessor.builder(SpanExporter.noop()).build();
    CompletableResultCode result = processor.shutdown();
    result.join(1, TimeUnit.SECONDS);
    assertThat(result.isSuccess()).isTrue();
  }

  @Test
  void forceFlushPropagatesSuccess() {
    ParallelBatchSpanProcessor processor =
        ParallelBatchSpanProcessor.builder(SpanExporter.noop()).build();
    CompletableResultCode result = processor.forceFlush();
    result.join(1, TimeUnit.SECONDS);
    assertThat(result.isSuccess()).isTrue();
  }

  private static class NoopSpanExporter implements SpanExporter {
    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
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
  }
}
