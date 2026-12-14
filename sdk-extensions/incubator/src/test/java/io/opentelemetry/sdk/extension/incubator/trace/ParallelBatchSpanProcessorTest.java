/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.extension.incubator.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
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
        ParallelBatchSpanProcessor.builder(SpanExporter.noop()).build();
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

  private static ReadableSpan span(boolean sampled) {
    SpanContext context = mock(SpanContext.class);
    when(context.isSampled()).thenReturn(sampled);
    ReadableSpan span = mock(ReadableSpan.class);
    when(span.getSpanContext()).thenReturn(context);
    SpanData data = mock(SpanData.class);
    when(span.toSpanData()).thenReturn(data);
    return span;
  }

  @Test
  void exportUnsampledSpans() {
    RecordingExporter exporter = new RecordingExporter();
    ParallelBatchSpanProcessor processor =
        ParallelBatchSpanProcessor.builder(exporter).setExportUnsampledSpans(true).build();
    ReadableSpan first = span(false);
    ReadableSpan second = span(false);
    try {
      processor.onEnd(first);
      processor.onEnd(second);
      assertThat(processor.forceFlush().join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
      assertThat(exporter.exported)
          .containsExactlyInAnyOrder(first.toSpanData(), second.toSpanData());
    } finally {
      processor.shutdown().join(10, TimeUnit.SECONDS);
    }
  }

  @Test
  void distributesSampledSpansAcrossWorkersInFullBatches() throws InterruptedException {
    CountDownLatch batches = new CountDownLatch(2);
    Queue<List<SpanData>> exported = new ConcurrentLinkedQueue<>();
    SpanExporter exporter =
        new RecordingExporter() {
          @Override
          public CompletableResultCode export(Collection<SpanData> spans) {
            exported.add(new ArrayList<>(spans));
            batches.countDown();
            return CompletableResultCode.ofSuccess();
          }
        };
    ReadableSpan first = span(true);
    ReadableSpan second = span(true);
    ParallelBatchSpanProcessor processor =
        ParallelBatchSpanProcessor.builder(exporter)
            .setNumWorkers(2)
            .setMaxExportBatchSize(2)
            .setScheduleDelay(Duration.ofMinutes(1))
            .build();
    try {
      processor.onEnd(span(false));
      processor.onEnd(first);
      processor.onEnd(second);
      processor.onEnd(first);
      processor.onEnd(second);
      assertThat(batches.await(10, TimeUnit.SECONDS)).isTrue();
    } finally {
      processor.shutdown().join(10, TimeUnit.SECONDS);
    }
    assertThat(exported)
        .containsExactlyInAnyOrder(
            Arrays.asList(first.toSpanData(), first.toSpanData()),
            Arrays.asList(second.toSpanData(), second.toSpanData()));
  }

  @Test
  void dropsOverflowWhileExportIsPending() throws InterruptedException {
    CountDownLatch started = new CountDownLatch(1);
    CompletableResultCode pending = new CompletableResultCode();
    RecordingExporter exporter =
        new RecordingExporter() {
          @Override
          public CompletableResultCode export(Collection<SpanData> spans) {
            super.export(spans);
            started.countDown();
            return pending;
          }
        };
    ReadableSpan first = span(true);
    ReadableSpan queued = span(true);
    ReadableSpan dropped = span(true);
    ParallelBatchSpanProcessor processor =
        ParallelBatchSpanProcessor.builder(exporter)
            .setNumWorkers(1)
            .setMaxQueueSize(1)
            .setMaxExportBatchSize(1)
            .setExporterTimeout(Duration.ZERO)
            .build();
    try {
      processor.onEnd(first);
      assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
      processor.onEnd(queued);
      processor.onEnd(dropped);
    } finally {
      pending.succeed();
      assertThat(processor.shutdown().join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
    }
    assertThat(exporter.exported).containsExactly(first.toSpanData(), queued.toSpanData());
    assertThat(processor.shutdown().join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
  }

  @Test
  void continuesAfterFailureExceptionAndTimeout() {
    AtomicInteger attempts = new AtomicInteger();
    RecordingExporter exporter =
        new RecordingExporter() {
          @Override
          public CompletableResultCode export(Collection<SpanData> spans) {
            switch (attempts.incrementAndGet()) {
              case 1:
                return CompletableResultCode.ofFailure();
              case 2:
                throw new IllegalStateException("export failed");
              case 3:
                return new CompletableResultCode();
              default:
                return super.export(spans);
            }
          }
        };
    ParallelBatchSpanProcessor processor =
        ParallelBatchSpanProcessor.builder(exporter)
            .setNumWorkers(1)
            .setMaxExportBatchSize(1)
            .setExporterTimeout(Duration.ofMillis(10))
            .build();
    ReadableSpan last = span(true);
    processor.onEnd(span(true));
    processor.onEnd(span(true));
    processor.onEnd(span(true));
    processor.onEnd(last);
    assertThat(processor.shutdown().join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
    assertThat(attempts.get()).isEqualTo(4);
    assertThat(exporter.exported).containsExactly(last.toSpanData());
  }

  @Test
  void repeatedShutdownWaitsForPendingExport() throws InterruptedException {
    SpanExporter exporter = mock(SpanExporter.class);
    CountDownLatch started = new CountDownLatch(1);
    CompletableResultCode pending = new CompletableResultCode();
    when(exporter.export(anyCollection()))
        .thenAnswer(invocation -> {
          started.countDown();
          return pending;
        });
    when(exporter.shutdown()).thenReturn(CompletableResultCode.ofSuccess());
    ParallelBatchSpanProcessor processor =
        ParallelBatchSpanProcessor.builder(exporter)
            .setNumWorkers(1)
            .setMaxExportBatchSize(1)
            .setExporterTimeout(Duration.ZERO)
            .build();
    CompletableResultCode first;
    try {
      processor.onEnd(span(true));
      assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
      first = processor.shutdown();
      CompletableResultCode second = processor.shutdown();
      assertThat(first.isDone()).isFalse();
      assertThat(second.isDone()).isFalse();
      assertThat(second).isSameAs(first);
      verify(exporter, never()).shutdown();
    } finally {
      pending.succeed();
      processor.shutdown().join(10, TimeUnit.SECONDS);
    }
    assertThat(first.isSuccess()).isTrue();
    verify(exporter).shutdown();
  }

  @Test
  void shutdownPropagatesExporterFailure() {
    SpanExporter exporter = mock(SpanExporter.class);
    when(exporter.shutdown()).thenReturn(CompletableResultCode.ofFailure());
    CompletableResultCode result = ParallelBatchSpanProcessor.create(exporter).shutdown();
    assertThat(result.join(10, TimeUnit.SECONDS).isDone()).isTrue();
    assertThat(result.isSuccess()).isFalse();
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
    try {
      assertThat(processor.forceFlush().join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
    } finally {
      processor.shutdown().join(10, TimeUnit.SECONDS);
    }
  }

  private static class RecordingExporter implements SpanExporter {
    private final Queue<SpanData> exported = new ConcurrentLinkedQueue<>();

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
      exported.addAll(spans);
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
