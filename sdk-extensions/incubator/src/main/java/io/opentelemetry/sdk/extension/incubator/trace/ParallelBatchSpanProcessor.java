/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.extension.incubator.trace;

import static io.opentelemetry.api.internal.Utils.checkArgument;
import static java.util.Objects.requireNonNull;

import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Experimental parallel batch span processor for high-throughput scenarios.
 *
 * <p>This processor uses multiple worker threads for parallel exports, unlike the single-threaded
 * {@link io.opentelemetry.sdk.trace.export.BatchSpanProcessor}. Use this when:
 *
 * <ul>
 *   <li>High throughput span production rates
 *   <li>Exporter can handle concurrent exports
 *   <li>Cannot afford span drops
 * </ul>
 *
 * <p><b>Warning</b>: This is an experimental API that may change at any time. Do not use in
 * production environments.
 *
 * <p><b>Thread safety</b>: Exporters must be thread-safe since multiple worker threads may call
 * {@link SpanExporter#export} concurrently.
 *
 * @since 1.70.0
 */
public final class ParallelBatchSpanProcessor implements SpanProcessor {

  private final boolean exportUnsampledSpans;
  private final List<Worker> workers;
  private final SpanExporter spanExporter;
  private final AtomicInteger workerIndex = new AtomicInteger(0);
  private final AtomicReference<CompletableResultCode> shutdownResult = new AtomicReference<>();

  /**
   * Returns a new {@link ParallelBatchSpanProcessor} with default configuration.
   *
   * @param spanExporter the {@link SpanExporter} to which the Spans are pushed.
   * @return a new {@link ParallelBatchSpanProcessor}.
   * @throws NullPointerException if the {@code spanExporter} is {@code null}.
   */
  public static ParallelBatchSpanProcessor create(SpanExporter spanExporter) {
    return builder(spanExporter).build();
  }

  /**
   * Returns a new Builder for {@link ParallelBatchSpanProcessor}.
   *
   * @param spanExporter the {@link SpanExporter} to which the Spans are pushed.
   * @return a new {@link ParallelBatchSpanProcessorBuilder}.
   * @throws NullPointerException if the {@code spanExporter} is {@code null}.
   */
  public static ParallelBatchSpanProcessorBuilder builder(SpanExporter spanExporter) {
    return new ParallelBatchSpanProcessorBuilder(spanExporter);
  }

  ParallelBatchSpanProcessor(
      List<Worker> workers, boolean exportUnsampledSpans, SpanExporter spanExporter) {
    this.workers = workers;
    this.exportUnsampledSpans = exportUnsampledSpans;
    this.spanExporter = spanExporter;
  }

  @Override
  public void onStart(Context parentContext, ReadWriteSpan span) {}

  @Override
  public boolean isStartRequired() {
    return false;
  }

  @Override
  public void onEnd(ReadableSpan span) {
    if (span != null && (exportUnsampledSpans || span.getSpanContext().isSampled())) {
      // Round-robin distribution of spans to workers
      int index = workerIndex.getAndIncrement() % workers.size();
      if (index < 0) {
        index = -index;
      }
      Worker worker = workers.get(index);
      worker.addSpan(span);
    }
  }

  @Override
  public boolean isEndRequired() {
    return true;
  }

  @Override
  public CompletableResultCode shutdown() {
    CompletableResultCode result = new CompletableResultCode();
    if (!shutdownResult.compareAndSet(null, result)) {
      return requireNonNull(shutdownResult.get());
    }
    AtomicInteger pendingWorkers = new AtomicInteger(workers.size());
    AtomicBoolean hasFlushFailure = new AtomicBoolean(false);

    // First, shutdown all workers (flush their queues)
    for (Worker worker : workers) {
      CompletableResultCode workerResult = worker.shutdown();
      workerResult.whenComplete(() -> {
        if (!workerResult.isSuccess()) {
          hasFlushFailure.set(true);
        }
        if (pendingWorkers.decrementAndGet() == 0) {
          // All workers have completed their shutdown/flush
          if (hasFlushFailure.get()) {
            result.fail();
          } else {
            // Now call exporter shutdown ONCE
            CompletableResultCode rawExporterShutdown = spanExporter.shutdown();
            CompletableResultCode exporterShutdown =
                rawExporterShutdown == null
                    ? CompletableResultCode.ofSuccess()
                    : rawExporterShutdown;
            exporterShutdown.whenComplete(() -> {
              if (!exporterShutdown.isSuccess()) {
                result.fail();
              } else {
                result.succeed();
              }
            });
          }
        }
      });
    }

    return result;
  }

  @Override
  public CompletableResultCode forceFlush() {
    CompletableResultCode result = new CompletableResultCode();
    AtomicInteger pendingWorkers = new AtomicInteger(workers.size());
    AtomicBoolean hasFailure = new AtomicBoolean(false);

    for (Worker worker : workers) {
      CompletableResultCode workerResult = worker.forceFlush();
      workerResult.whenComplete(() -> {
        if (!workerResult.isSuccess()) {
          hasFailure.set(true);
        }
        if (pendingWorkers.decrementAndGet() == 0) {
          if (hasFailure.get()) {
            result.fail();
          } else {
            result.succeed();
          }
        }
      });
    }

    return result;
  }

  // Visible for testing
  List<Worker> getWorkers() {
    return workers;
  }

  /** Builder for {@link ParallelBatchSpanProcessor}. */
  public static final class ParallelBatchSpanProcessorBuilder {

    private static final long DEFAULT_SCHEDULE_DELAY_MILLIS = 5000;
    private static final int DEFAULT_MAX_QUEUE_SIZE = 2048;
    private static final int DEFAULT_MAX_EXPORT_BATCH_SIZE = 512;
    private static final long DEFAULT_EXPORT_TIMEOUT_MILLIS = 30_000;
    private static final int DEFAULT_NUM_WORKERS = 2;

    private final SpanExporter spanExporter;
    private boolean exportUnsampledSpans = false;
    private long scheduleDelayNanos = TimeUnit.MILLISECONDS.toNanos(DEFAULT_SCHEDULE_DELAY_MILLIS);
    private int maxQueueSize = DEFAULT_MAX_QUEUE_SIZE;
    private int maxExportBatchSize = DEFAULT_MAX_EXPORT_BATCH_SIZE;
    private long exporterTimeoutNanos =
        TimeUnit.MILLISECONDS.toNanos(DEFAULT_EXPORT_TIMEOUT_MILLIS);
    private int numWorkers = DEFAULT_NUM_WORKERS;

    ParallelBatchSpanProcessorBuilder(SpanExporter spanExporter) {
      this.spanExporter = requireNonNull(spanExporter, "spanExporter");
    }

    /**
     * Sets whether unsampled spans should be exported. If unset, defaults to exporting only sampled
     * spans.
     *
     * @param exportUnsampledSpans whether to export unsampled spans
     * @return this builder
     * @since 1.70.0
     */
    public ParallelBatchSpanProcessorBuilder setExportUnsampledSpans(boolean exportUnsampledSpans) {
      this.exportUnsampledSpans = exportUnsampledSpans;
      return this;
    }

    /**
     * Sets the delay interval between two consecutive exports. If unset, defaults to {@value
     * DEFAULT_SCHEDULE_DELAY_MILLIS}ms.
     *
     * @param delay the delay duration
     * @return this builder
     * @since 1.70.0
     */
    public ParallelBatchSpanProcessorBuilder setScheduleDelay(Duration delay) {
      requireNonNull(delay, "delay");
      long nanos = delay.toNanos();
      checkArgument(nanos >= 0, "scheduleDelayNanos must be non-negative.");
      this.scheduleDelayNanos = nanos;
      return this;
    }

    /**
     * Sets the maximum time an export will be allowed to run before being cancelled. If unset,
     * defaults to {@value DEFAULT_EXPORT_TIMEOUT_MILLIS}ms.
     *
     * @param timeout the timeout duration
     * @return this builder
     * @since 1.70.0
     */
    public ParallelBatchSpanProcessorBuilder setExporterTimeout(Duration timeout) {
      requireNonNull(timeout, "timeout");
      if (timeout.toNanos() == 0) {
        this.exporterTimeoutNanos = Long.MAX_VALUE;
      } else {
        this.exporterTimeoutNanos = timeout.toNanos();
      }
      return this;
    }

    /**
     * Sets the maximum number of Spans that are kept in each worker's queue before start dropping.
     * More memory than this value may be allocated to optimize queue access.
     *
     * <p>Default value is {@code 2048}.
     *
     * @param maxQueueSize the maximum number of Spans per queue
     * @return this builder
     * @throws IllegalArgumentException if {@code maxQueueSize} is not positive
     * @since 1.70.0
     */
    public ParallelBatchSpanProcessorBuilder setMaxQueueSize(int maxQueueSize) {
      if (maxQueueSize <= 0) {
        throw new IllegalArgumentException("maxQueueSize must be positive.");
      }
      this.maxQueueSize = maxQueueSize;
      return this;
    }

    /**
     * Sets the maximum batch size for every export per worker. This must be smaller or equal to
     * {@code maxQueueSize}.
     *
     * <p>Default value is {@code 512}.
     *
     * @param maxExportBatchSize the maximum batch size per export
     * @return this builder
     * @since 1.70.0
     */
    public ParallelBatchSpanProcessorBuilder setMaxExportBatchSize(int maxExportBatchSize) {
      if (maxExportBatchSize <= 0) {
        throw new IllegalArgumentException("maxExportBatchSize must be positive.");
      }
      this.maxExportBatchSize = maxExportBatchSize;
      return this;
    }

    /**
     * Sets the number of worker threads. Each worker has its own queue and exports independently.
     *
     * <p>Default value is 2.
     *
     * @param numWorkers the number of worker threads
     * @return this builder
     * @throws IllegalArgumentException if {@code numWorkers} is not positive
     * @since 1.70.0
     */
    public ParallelBatchSpanProcessorBuilder setNumWorkers(int numWorkers) {
      if (numWorkers <= 0) {
        throw new IllegalArgumentException("numWorkers must be positive.");
      }
      this.numWorkers = numWorkers;
      return this;
    }

    /**
     * Returns a new {@link ParallelBatchSpanProcessor}.
     *
     * @return a new {@link ParallelBatchSpanProcessor}.
     * @since 1.70.0
     */
    public ParallelBatchSpanProcessor build() {
      List<Worker> workerList = new ArrayList<>(numWorkers);
      for (int i = 0; i < numWorkers; i++) {
        workerList.add(
            new Worker(
                spanExporter,
                scheduleDelayNanos,
                maxExportBatchSize,
                exporterTimeoutNanos,
                maxQueueSize));
      }
      return new ParallelBatchSpanProcessor(workerList, exportUnsampledSpans, spanExporter);
    }
  }
}
