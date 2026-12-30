/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.trace.export;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.netmikey.logunit.api.LogCapturer;
import io.opentelemetry.api.internal.GuardedBy;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.internal.testing.slf4j.SuppressLogger;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.slf4j.event.Level;

@SuppressWarnings("PreferJavaTimeOverload")
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BatchSpanProcessorTest {

  private static final String SPAN_NAME_1 = "MySpanName/1";
  private static final String SPAN_NAME_2 = "MySpanName/2";
  private static final long MAX_SCHEDULE_DELAY_MILLIS = 500;
  private SdkTracerProvider sdkTracerProvider;
  private final BlockingSpanExporter blockingSpanExporter = new BlockingSpanExporter();

  @Mock private Sampler mockSampler;
  @Mock private SpanExporter mockSpanExporter;

  @RegisterExtension
  LogCapturer logs = LogCapturer.create().captureForType(BatchSpanProcessor.class);

  @BeforeEach
  void setUp() {
    when(mockSpanExporter.shutdown()).thenReturn(CompletableResultCode.ofSuccess());
    when(mockSpanExporter.export(anyList())).thenReturn(CompletableResultCode.ofSuccess());

    when(mockSampler.shutdown()).thenReturn(CompletableResultCode.ofSuccess());
  }

  @AfterEach
  void cleanup() {
    if (sdkTracerProvider != null) {
      sdkTracerProvider.shutdown();
    }
  }

  private ReadableSpan createEndedSpan(String spanName) {
    Tracer tracer = sdkTracerProvider.get(getClass().getName());
    Span span = tracer.spanBuilder(spanName).startSpan();
    span.end();
    return (ReadableSpan) span;
  }

  @Test
  void builderDefaults() {
    BatchSpanProcessorBuilder builder =
        BatchSpanProcessor.builder(new WaitingSpanExporter(0, CompletableResultCode.ofSuccess()));
    assertThat(builder.getScheduleDelayNanos())
        .isEqualTo(
            TimeUnit.MILLISECONDS.toNanos(BatchSpanProcessorBuilder.DEFAULT_SCHEDULE_DELAY_MILLIS));
    assertThat(builder.getMaxQueueSize())
        .isEqualTo(BatchSpanProcessorBuilder.DEFAULT_MAX_QUEUE_SIZE);
    assertThat(builder.getMaxExportBatchSize())
        .isEqualTo(BatchSpanProcessorBuilder.DEFAULT_MAX_EXPORT_BATCH_SIZE);
    assertThat(builder.getExporterTimeoutNanos())
        .isEqualTo(
            TimeUnit.MILLISECONDS.toNanos(BatchSpanProcessorBuilder.DEFAULT_EXPORT_TIMEOUT_MILLIS));
  }

  @Test
  void createDefaults() {
    BatchSpanProcessor processor =
        BatchSpanProcessor.create(new WaitingSpanExporter(0, CompletableResultCode.ofSuccess()));
    assertThat(processor).isNotNull();
    processor.shutdown().join(10, TimeUnit.SECONDS);
  }

  @Test
  void createNull() {
    assertThatThrownBy(() -> BatchSpanProcessor.create(null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("spanExporter");
  }

  @Test
  void builderInvalidConfig() {
    assertThatThrownBy(() ->
            BatchSpanProcessor.builder(mockSpanExporter)
                .setScheduleDelay(-1, TimeUnit.MILLISECONDS))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("delay must be non-negative");
    assertThatThrownBy(() -> BatchSpanProcessor.builder(mockSpanExporter).setScheduleDelay(1, null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("unit");
    assertThatThrownBy(() -> BatchSpanProcessor.builder(mockSpanExporter).setScheduleDelay(null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("delay");
    assertThatThrownBy(() ->
            BatchSpanProcessor.builder(mockSpanExporter)
                .setExporterTimeout(-1, TimeUnit.MILLISECONDS))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("timeout must be non-negative");
    assertThatThrownBy(
            () -> BatchSpanProcessor.builder(mockSpanExporter).setExporterTimeout(1, null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("unit");
    assertThatThrownBy(() -> BatchSpanProcessor.builder(mockSpanExporter).setExporterTimeout(null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("timeout");
    assertThatThrownBy(() -> BatchSpanProcessor.builder(mockSpanExporter).setMaxQueueSize(0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("maxQueueSize must be positive.");
  }

  @Test
  @SuppressLogger(BatchSpanProcessorBuilder.class)
  void builderAdjustMaxBatchSize() {
    SpanExporter dummyExporter = new CompletableSpanExporter();

    BatchSpanProcessorBuilder builder =
        BatchSpanProcessor.builder(dummyExporter).setMaxQueueSize(513).setMaxExportBatchSize(1000);
    builder.build();

    assertThat(builder.getMaxExportBatchSize()).isEqualTo(513);
    assertThat(builder.getMaxQueueSize()).isEqualTo(513);
  }

  @Test
  @SuppressLogger(BatchSpanProcessorBuilder.class)
  void maxExportBatchSizeExceedsQueueSize() throws InterruptedException {
    // Given a processor configured with a maxExportBatchSize > maxQueueSize, ensure that after n =
    // maxQueueSize spans are ended, export is triggered and that the queue is fully drained and
    // exported.
    int maxQueueSize = 2048;
    when(mockSpanExporter.export(any())).thenReturn(CompletableResultCode.ofSuccess());
    sdkTracerProvider =
        SdkTracerProvider.builder()
            .addSpanProcessor(
                BatchSpanProcessor.builder(mockSpanExporter)
                    .setScheduleDelay(Duration.ofSeconds(Integer.MAX_VALUE))
                    .setMaxExportBatchSize(2049)
                    .setMaxQueueSize(maxQueueSize)
                    .build())
            .build();

    for (int i = 0; i < maxQueueSize; i++) {
      createEndedSpan("span " + i);
    }

    Thread.sleep(10);

    await().untilAsserted(() -> verify(mockSpanExporter, times(1)).export(any()));
  }

  @Test
  void startEndRequirements() {
    BatchSpanProcessor spansProcessor =
        BatchSpanProcessor.builder(new WaitingSpanExporter(0, CompletableResultCode.ofSuccess()))
            .build();
    assertThat(spansProcessor.isStartRequired()).isFalse();
    assertThat(spansProcessor.isEndRequired()).isTrue();
  }

  @Test
  void exportDifferentSampledSpans() {
    WaitingSpanExporter waitingSpanExporter =
        new WaitingSpanExporter(2, CompletableResultCode.ofSuccess());
    sdkTracerProvider =
        SdkTracerProvider.builder()
            .addSpanProcessor(
                BatchSpanProcessor.builder(waitingSpanExporter)
                    .setScheduleDelay(MAX_SCHEDULE_DELAY_MILLIS, TimeUnit.MILLISECONDS)
                    .build())
            .build();

    ReadableSpan span1 = createEndedSpan(SPAN_NAME_1);
    ReadableSpan span2 = createEndedSpan(SPAN_NAME_2);
    List<SpanData> exported = waitingSpanExporter.waitForExport();
    assertThat(exported).containsExactly(span1.toSpanData(), span2.toSpanData());
  }

  @Test
  void exportMoreSpansThanTheBufferSize() {
    CompletableSpanExporter spanExporter = new CompletableSpanExporter();

    sdkTracerProvider =
        SdkTracerProvider.builder()
            .addSpanProcessor(
                BatchSpanProcessor.builder(spanExporter)
                    .setMaxQueueSize(6)
                    .setMaxExportBatchSize(2)
                    .setScheduleDelay(MAX_SCHEDULE_DELAY_MILLIS, TimeUnit.MILLISECONDS)
                    .build())
            .build();

    ReadableSpan span1 = createEndedSpan(SPAN_NAME_1);
    ReadableSpan span2 = createEndedSpan(SPAN_NAME_1);
    ReadableSpan span3 = createEndedSpan(SPAN_NAME_1);
    ReadableSpan span4 = createEndedSpan(SPAN_NAME_1);
    ReadableSpan span5 = createEndedSpan(SPAN_NAME_1);
    ReadableSpan span6 = createEndedSpan(SPAN_NAME_1);

    spanExporter.succeed();

    await()
        .untilAsserted(() ->
            assertThat(spanExporter.getExported())
                .containsExactly(
                    span1.toSpanData(),
                    span2.toSpanData(),
                    span3.toSpanData(),
                    span4.toSpanData(),
                    span5.toSpanData(),
                    span6.toSpanData()));
  }

  @Test
  @SuppressLogger(BatchSpanProcessor.class)
  @SuppressLogger(BatchSpanProcessorBuilder.class)
  void droppedSpanIsLogged() {
    sdkTracerProvider =
        SdkTracerProvider.builder()
            .addSpanProcessor(
                BatchSpanProcessor.builder(mockSpanExporter)
                    .setMaxQueueSize(1)
                    .setMaxExportBatchSize(1_000)
                    .setScheduleDelay(Duration.ofDays(1))
                    .build())
            .build();

    // Fill the queue with the first span, then drop 2 more.
    createEndedSpan(SPAN_NAME_1);
    createEndedSpan(SPAN_NAME_2);
    createEndedSpan(SPAN_NAME_2);

    // Force export to trigger the drop count log.
    sdkTracerProvider.forceFlush().join(10, TimeUnit.SECONDS);

    logs.assertContains(
        loggingEvent -> loggingEvent.getLevel().equals(Level.WARN),
        "BatchSpanProcessor dropped 2 span(s) since the last export"
            + " because the queue is full (maxQueueSize=1)");
  }

  @Test
  void forceExport() {
    WaitingSpanExporter waitingSpanExporter =
        new WaitingSpanExporter(100, CompletableResultCode.ofSuccess(), 1);
    BatchSpanProcessor batchSpanProcessor =
        BatchSpanProcessor.builder(waitingSpanExporter)
            .setMaxQueueSize(10_000)
            // Force flush should send all spans, make sure the number of spans we check here is
            // not divisible by the batch size.
            .setMaxExportBatchSize(49)
            .setScheduleDelay(10, TimeUnit.SECONDS)
            .build();

    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(batchSpanProcessor).build();
    for (int i = 0; i < 50; i++) {
      createEndedSpan("notExported");
    }
    List<SpanData> exported = waitingSpanExporter.waitForExport();
    assertThat(exported).isNotNull();
    assertThat(exported.size()).isEqualTo(49);

    for (int i = 0; i < 50; i++) {
      createEndedSpan("notExported");
    }
    exported = waitingSpanExporter.waitForExport();
    assertThat(exported).isNotNull();
    assertThat(exported.size()).isEqualTo(49);

    batchSpanProcessor.forceFlush().join(10, TimeUnit.SECONDS);
    exported = waitingSpanExporter.getExported();
    assertThat(exported).isNotNull();
    assertThat(exported.size()).isEqualTo(2);
  }

  @Test
  void testEmptyQueue() {
    // Arrange
    WaitingSpanExporter waitingSpanExporter =
        new WaitingSpanExporter(100, CompletableResultCode.ofSuccess(), 1);
    BatchSpanProcessor batchSpanProcessor =
        BatchSpanProcessor.builder(waitingSpanExporter)
            .setMaxExportBatchSize(10)
            .setScheduleDelay(10, TimeUnit.SECONDS)
            .setMaxQueueSize(10_000)
            .build();
    // Act
    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(batchSpanProcessor).build();
    List<SpanData> exported = waitingSpanExporter.waitForExport();

    // Assert
    await().untilAsserted(() -> assertThat(batchSpanProcessor.getQueue()).isEmpty());
    assertThat(exported).isNotNull();
    assertThat(exported.size()).isEqualTo(0);
  }

  @Test
  void testQueueSizeSmallerThanMaxBatch() {
    // Arrange
    WaitingSpanExporter waitingSpanExporter =
        new WaitingSpanExporter(100, CompletableResultCode.ofSuccess(), 1);
    BatchSpanProcessor batchSpanProcessor =
        BatchSpanProcessor.builder(waitingSpanExporter)
            .setMaxExportBatchSize(11)
            .setScheduleDelay(10, TimeUnit.SECONDS)
            .setMaxQueueSize(10_000)
            .build();
    // Act
    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(batchSpanProcessor).build();
    for (int i = 0; i < 10; i++) {
      createEndedSpan("notExported");
    }
    List<SpanData> exported = waitingSpanExporter.waitForExport();

    // Assert
    assertThat(exported).isNotNull();
    assertThat(exported.size()).isEqualTo(0);
  }

  @Test
  void testQueueSizeSmallerThanMaxBatchWithForceFlush() {
    // Arrange
    WaitingSpanExporter waitingSpanExporter =
        new WaitingSpanExporter(100, CompletableResultCode.ofSuccess(), 1);
    BatchSpanProcessor batchSpanProcessor =
        BatchSpanProcessor.builder(waitingSpanExporter)
            .setMaxExportBatchSize(11)
            .setScheduleDelay(10, TimeUnit.SECONDS)
            .setMaxQueueSize(10_000)
            .build();
    // Act
    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(batchSpanProcessor).build();
    for (int i = 0; i < 10; i++) {
      createEndedSpan("notExported");
    }
    batchSpanProcessor.forceFlush().join(10, TimeUnit.SECONDS);
    List<SpanData> exported = waitingSpanExporter.waitForExport();

    // Assert
    assertThat(exported).isNotNull();
    assertThat(exported.size()).isEqualTo(10);
    await().untilAsserted(() -> assertThat(batchSpanProcessor.getQueue()).isEmpty());
  }

  @Test
  void exportSpansToMultipleExporters() {
    WaitingSpanExporter waitingSpanExporter =
        new WaitingSpanExporter(2, CompletableResultCode.ofSuccess());
    WaitingSpanExporter waitingSpanExporter2 =
        new WaitingSpanExporter(2, CompletableResultCode.ofSuccess());
    sdkTracerProvider =
        SdkTracerProvider.builder()
            .addSpanProcessor(
                BatchSpanProcessor.builder(
                        SpanExporter.composite(
                            Arrays.asList(waitingSpanExporter, waitingSpanExporter2)))
                    .setScheduleDelay(MAX_SCHEDULE_DELAY_MILLIS, TimeUnit.MILLISECONDS)
                    .build())
            .build();

    ReadableSpan span1 = createEndedSpan(SPAN_NAME_1);
    ReadableSpan span2 = createEndedSpan(SPAN_NAME_2);
    List<SpanData> exported1 = waitingSpanExporter.waitForExport();
    List<SpanData> exported2 = waitingSpanExporter2.waitForExport();
    assertThat(exported1).containsExactly(span1.toSpanData(), span2.toSpanData());
    assertThat(exported2).containsExactly(span1.toSpanData(), span2.toSpanData());
  }

  @Test
  @SuppressLogger(BatchSpanProcessor.class)
  void exportMoreSpansThanTheMaximumLimit() {
    int maxQueuedSpans = 8;
    WaitingSpanExporter waitingSpanExporter =
        new WaitingSpanExporter(maxQueuedSpans, CompletableResultCode.ofSuccess());
    sdkTracerProvider =
        SdkTracerProvider.builder()
            .addSpanProcessor(
                BatchSpanProcessor.builder(
                        SpanExporter.composite(
                            Arrays.asList(blockingSpanExporter, waitingSpanExporter)))
                    .setScheduleDelay(MAX_SCHEDULE_DELAY_MILLIS, TimeUnit.MILLISECONDS)
                    .setMaxQueueSize(maxQueuedSpans)
                    .setMaxExportBatchSize(maxQueuedSpans / 2)
                    .build())
            .build();

    List<SpanData> spansToExport = new ArrayList<>(maxQueuedSpans + 1);
    // Wait to block the worker thread in the BatchSpanProcessor. This ensures that no items
    // can be removed from the queue. Need to add a span to trigger the export otherwise the
    // pipeline is never called.
    spansToExport.add(createEndedSpan("blocking_span").toSpanData());
    blockingSpanExporter.waitUntilIsBlocked();

    for (int i = 0; i < maxQueuedSpans; i++) {
      // First export maxQueuedSpans, the worker thread is blocked so all items should be queued.
      spansToExport.add(createEndedSpan("span_1_" + i).toSpanData());
    }

    // Now we should start dropping.
    for (int i = 0; i < 7; i++) {
      createEndedSpan("span_2_" + i);
    }

    // Release the blocking exporter
    blockingSpanExporter.unblock();

    // While we wait for maxQueuedSpans we ensure that the queue is also empty after this.
    List<SpanData> exported = waitingSpanExporter.waitForExport();
    assertThat(exported).isNotNull();
    assertThat(exported).containsExactlyElementsOf(spansToExport);

    // Clear, reset, add another batch of spans, and confirm they are exported
    exported.clear();
    spansToExport.clear();
    waitingSpanExporter.reset();
    for (int i = 0; i < maxQueuedSpans; i++) {
      spansToExport.add(createEndedSpan("span_3_" + i).toSpanData());
    }

    exported = waitingSpanExporter.waitForExport();
    assertThat(exported).isNotNull();
    assertThat(exported).containsExactlyElementsOf(spansToExport);
  }

  @Test
  void ignoresNullSpans() {
    BatchSpanProcessor processor = BatchSpanProcessor.builder(mockSpanExporter).build();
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
  @SuppressLogger(MultiSpanExporter.class)
  void exporterThrowsException() {
    WaitingSpanExporter waitingSpanExporter =
        new WaitingSpanExporter(1, CompletableResultCode.ofSuccess());
    doThrow(new IllegalArgumentException("No export for you."))
        .when(mockSpanExporter)
        .export(ArgumentMatchers.anyList());
    sdkTracerProvider =
        SdkTracerProvider.builder()
            .addSpanProcessor(
                BatchSpanProcessor.builder(
                        SpanExporter.composite(
                            Arrays.asList(mockSpanExporter, waitingSpanExporter)))
                    .setScheduleDelay(MAX_SCHEDULE_DELAY_MILLIS, TimeUnit.MILLISECONDS)
                    .build())
            .build();
    ReadableSpan span1 = createEndedSpan(SPAN_NAME_1);
    List<SpanData> exported = waitingSpanExporter.waitForExport();
    assertThat(exported).containsExactly(span1.toSpanData());
    waitingSpanExporter.reset();
    // Continue to export after the exception was received.
    ReadableSpan span2 = createEndedSpan(SPAN_NAME_2);
    exported = waitingSpanExporter.waitForExport();
    assertThat(exported).containsExactly(span2.toSpanData());
  }

  @Test
  @Timeout(5)
  public void continuesIfExporterTimesOut() throws InterruptedException {
    int exporterTimeoutMillis = 10;
    BatchSpanProcessor bsp =
        BatchSpanProcessor.builder(mockSpanExporter)
            .setExporterTimeout(exporterTimeoutMillis, TimeUnit.MILLISECONDS)
            .setScheduleDelay(1, TimeUnit.MILLISECONDS)
            .setMaxQueueSize(1)
            .setMaxExportBatchSize(1)
            .build();
    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(bsp).build();

    CountDownLatch exported = new CountDownLatch(1);
    // We return a result we never complete, meaning it will timeout.
    when(mockSpanExporter.export(
            argThat(spans -> {
              assertThat(spans)
                  .anySatisfy(span -> assertThat(span.getName()).isEqualTo(SPAN_NAME_1));
              exported.countDown();
              return true;
            })))
        .thenReturn(new CompletableResultCode());
    createEndedSpan(SPAN_NAME_1);
    exported.await();
    // Timed out so the span was dropped.
    await().untilAsserted(() -> assertThat(bsp.getBatch()).isEmpty());

    // Still processing new spans.
    CountDownLatch exportedAgain = new CountDownLatch(1);
    reset(mockSpanExporter);
    when(mockSpanExporter.shutdown()).thenReturn(CompletableResultCode.ofSuccess());
    when(mockSpanExporter.export(
            argThat(spans -> {
              assertThat(spans)
                  .anySatisfy(span -> assertThat(span.getName()).isEqualTo(SPAN_NAME_2));
              exportedAgain.countDown();
              return true;
            })))
        .thenReturn(CompletableResultCode.ofSuccess());
    createEndedSpan(SPAN_NAME_2);
    exported.await();
    await().untilAsserted(() -> assertThat(bsp.getBatch()).isEmpty());
  }

  @Test
  void exportNotSampledSpans() {
    WaitingSpanExporter waitingSpanExporter =
        new WaitingSpanExporter(1, CompletableResultCode.ofSuccess());
    sdkTracerProvider =
        SdkTracerProvider.builder()
            .addSpanProcessor(
                BatchSpanProcessor.builder(waitingSpanExporter)
                    .setScheduleDelay(MAX_SCHEDULE_DELAY_MILLIS, TimeUnit.MILLISECONDS)
                    .build())
            .setSampler(mockSampler)
            .build();

    when(mockSampler.shouldSample(any(), any(), any(), any(), any(), anyList()))
        .thenReturn(SamplingResult.drop());
    sdkTracerProvider.get("test").spanBuilder(SPAN_NAME_1).startSpan().end();
    sdkTracerProvider.get("test").spanBuilder(SPAN_NAME_2).startSpan().end();
    when(mockSampler.shouldSample(any(), any(), any(), any(), any(), anyList()))
        .thenReturn(SamplingResult.recordAndSample());
    ReadableSpan span = createEndedSpan(SPAN_NAME_2);
    // Spans are recorded and exported in the same order as they are ended, we test that a non
    // sampled span is not exported by creating and ending a sampled span after a non sampled span
    // and checking that the first exported span is the sampled span (the non sampled did not get
    // exported).
    List<SpanData> exported = waitingSpanExporter.waitForExport();
    // Need to check this because otherwise the variable span1 is unused, other option is to not
    // have a span1 variable.
    assertThat(exported).containsExactly(span.toSpanData());
  }

  @Test
  void exportNotSampledSpans_recordOnly() {
    WaitingSpanExporter waitingSpanExporter =
        new WaitingSpanExporter(1, CompletableResultCode.ofSuccess());

    when(mockSampler.shouldSample(any(), any(), any(), any(), any(), anyList()))
        .thenReturn(SamplingResult.recordOnly());
    sdkTracerProvider =
        SdkTracerProvider.builder()
            .addSpanProcessor(
                BatchSpanProcessor.builder(waitingSpanExporter)
                    .setScheduleDelay(MAX_SCHEDULE_DELAY_MILLIS, TimeUnit.MILLISECONDS)
                    .build())
            .setSampler(mockSampler)
            .build();

    createEndedSpan(SPAN_NAME_1);
    when(mockSampler.shouldSample(any(), any(), any(), any(), any(), anyList()))
        .thenReturn(SamplingResult.recordAndSample());
    ReadableSpan span = createEndedSpan(SPAN_NAME_2);

    // Spans are recorded and exported in the same order as they are ended, we test that a non
    // exported span is not exported by creating and ending a sampled span after a non sampled span
    // and checking that the first exported span is the sampled span (the non sampled did not get
    // exported).
    List<SpanData> exported = waitingSpanExporter.waitForExport();
    // Need to check this because otherwise the variable span1 is unused, other option is to not
    // have a span1 variable.
    assertThat(exported).containsExactly(span.toSpanData());
  }

  @Test
  void exportUnsampledSpans_recordOnly() {
    WaitingSpanExporter waitingSpanExporter =
        new WaitingSpanExporter(1, CompletableResultCode.ofSuccess());

    when(mockSampler.shouldSample(any(), any(), any(), any(), any(), anyList()))
        .thenReturn(SamplingResult.recordOnly());
    sdkTracerProvider =
        SdkTracerProvider.builder()
            .addSpanProcessor(
                BatchSpanProcessor.builder(waitingSpanExporter)
                    .setExportUnsampledSpans(true)
                    .setScheduleDelay(MAX_SCHEDULE_DELAY_MILLIS, TimeUnit.MILLISECONDS)
                    .build())
            .setSampler(mockSampler)
            .build();

    ReadableSpan span1 = createEndedSpan(SPAN_NAME_1);
    when(mockSampler.shouldSample(any(), any(), any(), any(), any(), anyList()))
        .thenReturn(SamplingResult.recordAndSample());
    ReadableSpan span2 = createEndedSpan(SPAN_NAME_2);

    // Spans are recorded and exported in the same order as they are ended, we test that a non
    // exported span is not exported by creating and ending a sampled span after a non sampled span
    // and checking that the first exported span is the sampled span (the non sampled did not get
    // exported).
    List<SpanData> exported = waitingSpanExporter.waitForExport();
    // Need to check this because otherwise the variable span1 is unused, other option is to not
    // have a span1 variable.
    assertThat(exported).containsExactly(span1.toSpanData(), span2.toSpanData());
  }

  @Test
  @Timeout(10)
  @SuppressLogger(SdkTracerProvider.class)
  void shutdownFlushes() {
    WaitingSpanExporter waitingSpanExporter =
        new WaitingSpanExporter(1, CompletableResultCode.ofSuccess());
    // Set the export delay to large value, in order to confirm the #flush() below works

    sdkTracerProvider =
        SdkTracerProvider.builder()
            .addSpanProcessor(
                BatchSpanProcessor.builder(waitingSpanExporter)
                    .setScheduleDelay(10, TimeUnit.SECONDS)
                    .build())
            .build();

    ReadableSpan span2 = createEndedSpan(SPAN_NAME_2);

    // Force a shutdown, which forces processing of all remaining spans.
    sdkTracerProvider.shutdown().join(10, TimeUnit.SECONDS);

    List<SpanData> exported = waitingSpanExporter.getExported();
    assertThat(exported).containsExactly(span2.toSpanData());
    assertThat(waitingSpanExporter.shutDownCalled.get()).isTrue();
  }

  @Test
  void waitsForExportByDefault() throws InterruptedException {
    assertThat(SpanExporter.noop().managesExportAdmission()).isFalse();
    CompletableResultCode pending = new CompletableResultCode();
    CountDownLatch first = new CountDownLatch(1);
    CountDownLatch second = new CountDownLatch(1);
    when(mockSpanExporter.export(anyList()))
        .thenAnswer(invocation -> {
          first.countDown();
          return pending;
        })
        .thenAnswer(invocation -> {
          second.countDown();
          return CompletableResultCode.ofSuccess();
        });
    BatchSpanProcessor processor =
        BatchSpanProcessor.builder(mockSpanExporter).setMaxExportBatchSize(1).build();
    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(processor).build();
    try {
      createEndedSpan(SPAN_NAME_1);
      createEndedSpan(SPAN_NAME_2);
      assertThat(first.await(10, TimeUnit.SECONDS)).isTrue();
      assertThat(second.await(100, TimeUnit.MILLISECONDS)).isFalse();
    } finally {
      pending.succeed();
    }
    assertThat(processor.forceFlush().join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
    assertThat(second.getCount()).isZero();
  }

  @Test
  void exporterControlsBackpressureAndFlushWaitsForOutstandingBatches()
      throws InterruptedException {
    when(mockSpanExporter.managesExportAdmission()).thenReturn(true);
    CompletableResultCode first = new CompletableResultCode();
    CompletableResultCode second = new CompletableResultCode();
    List<Collection<SpanData>> batches = new ArrayList<>();
    CountDownLatch submitted = new CountDownLatch(2);
    when(mockSpanExporter.export(anyList()))
        .thenAnswer(invocation -> {
          batches.add(invocation.getArgument(0));
          submitted.countDown();
          return batches.size() == 1 ? first : second;
        });
    BatchSpanProcessor processor =
        BatchSpanProcessor.builder(mockSpanExporter).setMaxExportBatchSize(1).build();
    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(processor).build();
    try {
      createEndedSpan(SPAN_NAME_1);
      createEndedSpan(SPAN_NAME_2);
      CompletableResultCode flush = processor.forceFlush();
      assertThat(submitted.await(10, TimeUnit.SECONDS)).isTrue();
      second.succeed();
      assertThat(flush.join(100, TimeUnit.MILLISECONDS).isDone()).isFalse();
      assertThat(batches.get(0)).extracting(SpanData::getName).containsExactly(SPAN_NAME_1);
      assertThat(batches.get(1)).extracting(SpanData::getName).containsExactly(SPAN_NAME_2);
      first.succeed();
      assertThat(flush.join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
    } finally {
      first.succeed();
      second.succeed();
    }
  }

  @Test
  void blockedExporterStopsAdmissionUntilCapacityReturns() throws InterruptedException {
    when(mockSpanExporter.managesExportAdmission()).thenReturn(true);
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch capacity = new CountDownLatch(1);
    CompletableResultCode pending = new CompletableResultCode();
    when(mockSpanExporter.export(anyList()))
        .thenAnswer(invocation -> {
          started.countDown();
          capacity.await(10, TimeUnit.SECONDS);
          return pending;
        })
        .thenReturn(CompletableResultCode.ofSuccess());
    BatchSpanProcessor processor =
        BatchSpanProcessor.builder(mockSpanExporter).setMaxExportBatchSize(1).build();
    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(processor).build();
    CompletableResultCode flush;
    try {
      createEndedSpan(SPAN_NAME_1);
      assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
      createEndedSpan(SPAN_NAME_2);
      flush = processor.forceFlush();
      assertThat(processor.forceFlush()).isSameAs(flush);
      assertThat(flush.isDone()).isFalse();
      assertThat(processor.getQueue()).hasSize(1);
    } finally {
      capacity.countDown();
    }
    try {
      await().untilAsserted(() -> verify(mockSpanExporter, times(2)).export(anyList()));
    } finally {
      pending.fail();
    }
    // As for serialized exports, a failed batch does not prevent draining the queue.
    assertThat(flush.join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
  }

  @Test
  void repeatedShutdownWaitsForOutstandingExport() throws InterruptedException {
    when(mockSpanExporter.managesExportAdmission()).thenReturn(true);
    CompletableResultCode pending = new CompletableResultCode();
    CountDownLatch started = new CountDownLatch(1);
    when(mockSpanExporter.export(anyList()))
        .thenAnswer(invocation -> {
          started.countDown();
          return pending;
        });
    BatchSpanProcessor processor =
        BatchSpanProcessor.builder(mockSpanExporter).setMaxExportBatchSize(1).build();
    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(processor).build();
    createEndedSpan(SPAN_NAME_1);
    CompletableResultCode shutdown = processor.shutdown();
    try {
      assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
      assertThat(processor.shutdown()).isSameAs(shutdown);
      assertThat(processor.forceFlush()).isSameAs(shutdown);
      assertThat(shutdown.join(100, TimeUnit.MILLISECONDS).isDone()).isFalse();
      verify(mockSpanExporter, never()).shutdown();
    } finally {
      pending.succeed();
    }
    assertThat(shutdown.join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
    verify(mockSpanExporter).shutdown();
  }

  @Test
  void timedOutExportDoesNotBlockLaterFlushes() {
    when(mockSpanExporter.managesExportAdmission()).thenReturn(true);
    CompletableResultCode pending = new CompletableResultCode();
    when(mockSpanExporter.export(anyList())).thenReturn(pending, CompletableResultCode.ofSuccess());
    BatchSpanProcessor processor =
        BatchSpanProcessor.builder(mockSpanExporter)
            .setExporterTimeout(10, TimeUnit.MILLISECONDS)
            .build();
    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(processor).build();
    try {
      createEndedSpan(SPAN_NAME_1);
      CompletableResultCode flush = processor.forceFlush().join(10, TimeUnit.SECONDS);
      assertThat(flush.isDone()).isTrue();
      assertThat(flush.isSuccess()).isFalse();
      createEndedSpan(SPAN_NAME_2);
      assertThat(processor.forceFlush().join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
      verify(mockSpanExporter, times(2)).export(anyList());
      assertThat(pending.isDone()).isFalse();
    } finally {
      pending.succeed();
    }
  }

  @Test
  void laterFlushCoversSpansQueuedDuringActiveFlush() throws InterruptedException {
    when(mockSpanExporter.managesExportAdmission()).thenReturn(true);
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    List<String> exported = new ArrayList<>();
    when(mockSpanExporter.export(anyList()))
        .thenAnswer(invocation -> {
          Collection<SpanData> spans = invocation.getArgument(0);
          for (SpanData span : spans) {
            exported.add(span.getName());
          }
          started.countDown();
          release.await(10, TimeUnit.SECONDS);
          return CompletableResultCode.ofSuccess();
        });
    BatchSpanProcessor processor =
        BatchSpanProcessor.builder(mockSpanExporter).setScheduleDelay(1, TimeUnit.MINUTES).build();
    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(processor).build();
    createEndedSpan(SPAN_NAME_1);
    CompletableResultCode first = processor.forceFlush();
    CompletableResultCode second;
    try {
      assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
      createEndedSpan(SPAN_NAME_2);
      second = processor.forceFlush();
      assertThat(second).isNotSameAs(first);
    } finally {
      release.countDown();
    }
    assertThat(first.join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
    assertThat(second.join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
    assertThat(exported).containsExactly(SPAN_NAME_1, SPAN_NAME_2);
  }

  @Test
  void shutdownWaitsForAdmissionBeforeFinalDrain() throws Exception {
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch resume = new CountDownLatch(1);
    // The first queue metric is registered between admission and queue.offer().
    BatchSpanProcessor processor =
        BatchSpanProcessor.builder(mockSpanExporter)
            .setMeterProvider(() -> {
              entered.countDown();
              try {
                resume.await(10, TimeUnit.SECONDS);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return MeterProvider.noop();
            })
            .build();
    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(processor).build();
    CompletableFuture<Void> producer =
        CompletableFuture.runAsync(() -> createEndedSpan(SPAN_NAME_1));
    CompletableResultCode shutdown;
    try {
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
      shutdown = processor.shutdown();
      assertThat(shutdown.join(100, TimeUnit.MILLISECONDS).isDone()).isFalse();
    } finally {
      resume.countDown();
    }
    producer.get(10, TimeUnit.SECONDS);
    assertThat(shutdown.join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
    createEndedSpan(SPAN_NAME_2);
    verify(mockSpanExporter).export(anyList());
    assertThat(processor.getQueue()).isEmpty();
  }

  @Test
  void throwingExporterCompletesSharedShutdownExceptionally() {
    IllegalStateException failure = new IllegalStateException("shutdown failed");
    when(mockSpanExporter.shutdown()).thenThrow(failure);
    BatchSpanProcessor processor = BatchSpanProcessor.builder(mockSpanExporter).build();
    CompletableResultCode result = processor.shutdown().join(5, TimeUnit.SECONDS);
    assertThat(result.isDone()).isTrue();
    assertThat(result.isSuccess()).isFalse();
    assertThat(result.getFailureThrowable()).isSameAs(failure);
    assertThat(processor.shutdown()).isSameAs(result);
    assertThat(processor.forceFlush()).isSameAs(result);
    verify(mockSpanExporter).shutdown();
  }

  @Test
  void shutdownPropagatesSuccess() {
    BatchSpanProcessor processor = BatchSpanProcessor.builder(mockSpanExporter).build();
    CompletableResultCode result = processor.shutdown();
    result.join(1, TimeUnit.SECONDS);
    assertThat(result.isSuccess()).isTrue();
  }

  @Test
  void shutdownPropagatesFailure() {
    when(mockSpanExporter.shutdown()).thenReturn(CompletableResultCode.ofFailure());
    BatchSpanProcessor processor = BatchSpanProcessor.builder(mockSpanExporter).build();
    CompletableResultCode result = processor.shutdown();
    result.join(1, TimeUnit.SECONDS);
    assertThat(result.isSuccess()).isFalse();
  }

  @Test
  void getSpanExporter() {
    assertThat(BatchSpanProcessor.builder(mockSpanExporter).build().getSpanExporter())
        .isSameAs(mockSpanExporter);
  }

  @Test
  void stringRepresentation() {
    BatchSpanProcessor processor = BatchSpanProcessor.builder(mockSpanExporter).build();
    String processorStr = processor.toString();
    processor.close();
    assertThat(processorStr)
        .hasToString(
            "BatchSpanProcessor{"
                + "spanExporter=mockSpanExporter, "
                + "exportUnsampledSpans=false, "
                + "scheduleDelayNanos=5000000000, "
                + "maxExportBatchSize=512, "
                + "exporterTimeoutNanos=30000000000}");
  }

  @Test
  @Timeout(5)
  @SuppressLogger(BatchSpanProcessor.class)
  void exporterThrowsNonRuntimeException() {
    when(mockSpanExporter.export(anyList()))
        .thenAnswer(invocation -> {
          throw new Exception("No export for you.");
        });
    BatchSpanProcessor batchSpanProcessor =
        BatchSpanProcessor.builder(mockSpanExporter)
            .setScheduleDelay(MAX_SCHEDULE_DELAY_MILLIS, TimeUnit.MILLISECONDS)
            .build();
    sdkTracerProvider = SdkTracerProvider.builder().addSpanProcessor(batchSpanProcessor).build();
    createEndedSpan(SPAN_NAME_1);
    // Assert isEmpty() isTrue(). AbstractIterableAssert#isEmpty() iterates over list and can cause
    // ConcurrentModificationException
    await().untilAsserted(() -> assertThat(batchSpanProcessor.getBatch().isEmpty()).isTrue());
    // Continue to export after the exception.
    createEndedSpan(SPAN_NAME_2);
    await().untilAsserted(() -> assertThat(batchSpanProcessor.getQueue()).isEmpty());
  }

  private static final class BlockingSpanExporter implements SpanExporter {

    final Object monitor = new Object();

    private enum State {
      WAIT_TO_BLOCK,
      BLOCKED,
      UNBLOCKED
    }

    @GuardedBy("monitor")
    State state = State.WAIT_TO_BLOCK;

    @Override
    public CompletableResultCode export(Collection<SpanData> spanDataList) {
      synchronized (monitor) {
        while (state != State.UNBLOCKED) {
          try {
            state = State.BLOCKED;
            // Some threads may wait for Blocked State.
            monitor.notifyAll();
            monitor.wait();
          } catch (InterruptedException e) {
            // Do nothing
          }
        }
      }
      return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode flush() {
      return CompletableResultCode.ofSuccess();
    }

    private void waitUntilIsBlocked() {
      synchronized (monitor) {
        while (state != State.BLOCKED) {
          try {
            monitor.wait();
          } catch (InterruptedException e) {
            // Do nothing
          }
        }
      }
    }

    @Override
    public CompletableResultCode shutdown() {
      // Do nothing;
      return CompletableResultCode.ofSuccess();
    }

    private void unblock() {
      synchronized (monitor) {
        state = State.UNBLOCKED;
        monitor.notifyAll();
      }
    }
  }

  private static class CompletableSpanExporter implements SpanExporter {

    private final List<CompletableResultCode> results = new ArrayList<>();

    private final List<SpanData> exported = new ArrayList<>();

    private volatile boolean succeeded;

    List<SpanData> getExported() {
      return exported;
    }

    void succeed() {
      succeeded = true;
      results.forEach(CompletableResultCode::succeed);
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
      exported.addAll(spans);
      if (succeeded) {
        return CompletableResultCode.ofSuccess();
      }
      CompletableResultCode result = new CompletableResultCode();
      results.add(result);
      return result;
    }

    @Override
    public CompletableResultCode flush() {
      if (succeeded) {
        return CompletableResultCode.ofSuccess();
      } else {
        return CompletableResultCode.ofFailure();
      }
    }

    @Override
    public CompletableResultCode shutdown() {
      return flush();
    }
  }

  static class WaitingSpanExporter implements SpanExporter {

    private final List<SpanData> spanDataList = new ArrayList<>();
    private final int numberToWaitFor;
    private final CompletableResultCode exportResultCode;
    private CountDownLatch countDownLatch;
    private int timeout = 10;
    private final AtomicBoolean shutDownCalled = new AtomicBoolean(false);

    WaitingSpanExporter(int numberToWaitFor, CompletableResultCode exportResultCode) {
      countDownLatch = new CountDownLatch(numberToWaitFor);
      this.numberToWaitFor = numberToWaitFor;
      this.exportResultCode = exportResultCode;
    }

    WaitingSpanExporter(int numberToWaitFor, CompletableResultCode exportResultCode, int timeout) {
      this(numberToWaitFor, exportResultCode);
      this.timeout = timeout;
    }

    List<SpanData> getExported() {
      List<SpanData> result = new ArrayList<>(spanDataList);
      spanDataList.clear();
      return result;
    }

    /**
     * Waits until we received numberOfSpans spans to export. Returns the list of exported {@link
     * SpanData} objects, otherwise {@code null} if the current thread is interrupted.
     *
     * @return the list of exported {@link SpanData} objects, otherwise {@code null} if the current
     *     thread is interrupted.
     */
    @Nullable
    List<SpanData> waitForExport() {
      try {
        countDownLatch.await(timeout, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        // Preserve the interruption status as per guidance.
        Thread.currentThread().interrupt();
        return null;
      }
      return getExported();
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
      this.spanDataList.addAll(spans);
      for (int i = 0; i < spans.size(); i++) {
        countDownLatch.countDown();
      }
      return exportResultCode;
    }

    @Override
    public CompletableResultCode flush() {
      return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode shutdown() {
      shutDownCalled.set(true);
      return CompletableResultCode.ofSuccess();
    }

    public void reset() {
      this.countDownLatch = new CountDownLatch(numberToWaitFor);
    }
  }
}
