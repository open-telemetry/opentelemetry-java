/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.trace.export;

import static java.util.Objects.requireNonNull;

import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.InternalTelemetryVersion;
import io.opentelemetry.sdk.common.impl.DaemonThreadFactory;
import io.opentelemetry.sdk.common.impl.JcTools;
import io.opentelemetry.sdk.common.internal.ComponentId;
import io.opentelemetry.sdk.common.internal.ThrowableUtil;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Implementation of the {@link SpanProcessor} that batches spans exported by the SDK then pushes
 * them to the exporter pipeline.
 *
 * <p>All spans reported by the SDK implementation are first added to a synchronized queue (with a
 * {@code maxQueueSize} maximum size, if queue is full spans are dropped). Spans are exported either
 * when there are {@code maxExportBatchSize} pending spans or {@code scheduleDelayNanos} has passed
 * since the last batch was submitted. Exporters that {@link SpanExporter#managesExportAdmission()
 * manage admission} can accept another batch while earlier exports are pending.
 */
public final class BatchSpanProcessor implements SpanProcessor {

  private static final Logger logger = Logger.getLogger(BatchSpanProcessor.class.getName());

  private static final String WORKER_THREAD_NAME =
      BatchSpanProcessor.class.getSimpleName() + "_WorkerThread";

  private final boolean exportUnsampledSpans;
  private final Worker worker;

  /**
   * Returns a new {@link BatchSpanProcessor} with default configuration which batches spans
   * exported by the SDK then pushes them to the {@code spanExporter}.
   *
   * <p>This is a convenience method equivalent to {@code
   * BatchSpanProcessor.builder(spanExporter).build()}. Use {@link #builder(SpanExporter)} if you
   * need to customize the configuration.
   *
   * @param spanExporter the {@link SpanExporter} to which the Spans are pushed.
   * @return a new {@link BatchSpanProcessor}.
   * @since 1.64.0
   */
  public static BatchSpanProcessor create(SpanExporter spanExporter) {
    requireNonNull(spanExporter, "spanExporter");
    return builder(spanExporter).build();
  }

  /**
   * Returns a new Builder for {@link BatchSpanProcessor}.
   *
   * @param spanExporter the {@link SpanExporter} to which the Spans are pushed.
   * @return a new {@link BatchSpanProcessorBuilder}.
   * @throws NullPointerException if the {@code spanExporter} is {@code null}.
   */
  public static BatchSpanProcessorBuilder builder(SpanExporter spanExporter) {
    return new BatchSpanProcessorBuilder(spanExporter);
  }

  BatchSpanProcessor(
      SpanExporter spanExporter,
      boolean exportUnsampledSpans,
      Supplier<MeterProvider> meterProvider,
      InternalTelemetryVersion telemetryVersion,
      long scheduleDelayNanos,
      int maxQueueSize,
      int maxExportBatchSize,
      long exporterTimeoutNanos) {
    this.exportUnsampledSpans = exportUnsampledSpans;
    Queue<ReadableSpan> queue = JcTools.newFixedSizeQueue(maxQueueSize);
    this.worker =
        new Worker(
            spanExporter,
            meterProvider,
            telemetryVersion,
            scheduleDelayNanos,
            maxExportBatchSize,
            exporterTimeoutNanos,
            queue,
            JcTools.capacity(queue));
    Thread workerThread = DaemonThreadFactory.create(WORKER_THREAD_NAME).newThread(worker);
    workerThread.start();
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
      worker.addSpan(span);
    }
  }

  @Override
  public boolean isEndRequired() {
    return true;
  }

  /**
   * Stops accepting spans and waits for producers already admitting spans to finish before the
   * final flush. Repeated calls share the same result, which fails if the final flush fails or the
   * exporter fails or throws during shutdown.
   */
  @Override
  public CompletableResultCode shutdown() {
    return worker.shutdown();
  }

  /**
   * Flushes spans queued before this request. A request made while a drain is in progress triggers
   * another drain. Once shutdown begins, this returns the shared shutdown result.
   */
  @Override
  public CompletableResultCode forceFlush() {
    return worker.forceFlush();
  }

  /**
   * Return the processor's configured {@link SpanExporter}.
   *
   * @since 1.37.0
   */
  public SpanExporter getSpanExporter() {
    return worker.spanExporter;
  }

  // Visible for testing
  List<SpanData> getBatch() {
    return worker.batch;
  }

  // Visible for testing
  Queue<ReadableSpan> getQueue() {
    return worker.queue;
  }

  @Override
  public String toString() {
    return "BatchSpanProcessor{"
        + "spanExporter="
        + worker.spanExporter
        + ", exportUnsampledSpans="
        + exportUnsampledSpans
        + ", scheduleDelayNanos="
        + worker.scheduleDelayNanos
        + ", maxExportBatchSize="
        + worker.maxExportBatchSize
        + ", exporterTimeoutNanos="
        + worker.exporterTimeoutNanos
        + '}';
  }

  // Worker is a thread that batches multiple spans and calls the registered SpanExporter to export
  // the data.
  private static final class Worker implements Runnable {

    private final SpanProcessorInstrumentation spanProcessorInstrumentation;

    private final SpanExporter spanExporter;
    private final long scheduleDelayNanos;
    private final int maxExportBatchSize;
    private final long exporterTimeoutNanos;

    private long nextExportTime;

    private final Queue<ReadableSpan> queue;
    private final AtomicInteger queueSize = new AtomicInteger();
    // When waiting on the spans queue, exporter thread sets this atomic to the number of more
    // spans it needs before doing an export. Writer threads would then wait for the queue to reach
    // spansNeeded size before notifying the exporter thread about new entries.
    // Integer.MAX_VALUE is used to imply that exporter thread is not expecting any signal. Since
    // exporter thread doesn't expect any signal initially, this value is initialized to
    // Integer.MAX_VALUE.
    private final AtomicInteger spansNeeded = new AtomicInteger(Integer.MAX_VALUE);
    private final BlockingQueue<Boolean> signal;
    private final AtomicReference<CompletableResultCode> flushRequested = new AtomicReference<>();
    private final AtomicReference<CompletableResultCode> shutdownResult = new AtomicReference<>();
    private final boolean managesAdmission;
    // Shutdown releases the initial reference. The last admitted producer starts the final drain.
    private final AtomicInteger admissions = new AtomicInteger(1);
    private PendingExports pendingExports = new PendingExports();

    private volatile boolean continueWork = true;
    private final ArrayList<SpanData> batch;
    private final long maxQueueSize;
    private final AtomicInteger droppedSpanCount = new AtomicInteger(0);

    private Worker(
        SpanExporter spanExporter,
        Supplier<MeterProvider> meterProvider,
        InternalTelemetryVersion telemetryVersion,
        long scheduleDelayNanos,
        int maxExportBatchSize,
        long exporterTimeoutNanos,
        Queue<ReadableSpan> queue,
        long maxQueueSize) {
      this.spanExporter = spanExporter;
      this.managesAdmission = spanExporter.managesExportAdmission();
      this.scheduleDelayNanos = scheduleDelayNanos;
      this.maxExportBatchSize = maxExportBatchSize;
      this.exporterTimeoutNanos = exporterTimeoutNanos;
      this.queue = queue;
      this.signal = new ArrayBlockingQueue<>(1);

      spanProcessorInstrumentation =
          SpanProcessorInstrumentation.get(
              telemetryVersion, ComponentId.generateLazy("batching_span_processor"), meterProvider);
      this.maxQueueSize = maxQueueSize;

      this.batch = new ArrayList<>(this.maxExportBatchSize);
    }

    private void addSpan(ReadableSpan span) {
      int current;
      do {
        current = admissions.get();
        if (current == 0 || shutdownResult.get() != null) {
          spanProcessorInstrumentation.dropSpansAlreadyShutdown(1);
          return;
        }
      } while (!admissions.compareAndSet(current, current + 1));

      try {
        spanProcessorInstrumentation.buildQueueMetricsOnce(maxQueueSize, queue::size);
        if (!queue.offer(span)) {
          spanProcessorInstrumentation.dropSpansQueueFull(1);
          droppedSpanCount.incrementAndGet();
        } else if (queueSize.incrementAndGet() >= spansNeeded.get()) {
          signal.offer(true);
        }
      } finally {
        releaseAdmission();
      }
    }

    @Override
    public void run() {
      updateNextExportTime();

      while (continueWork) {
        if (flushRequested.get() != null) {
          // Detach this request before draining so a later flush covers newly queued spans.
          flush(requireNonNull(flushRequested.getAndSet(null)));
          if (!continueWork) {
            return;
          }
        }
        drain(maxExportBatchSize - batch.size());

        if (batch.size() >= maxExportBatchSize || System.nanoTime() >= nextExportTime) {
          exportCurrentBatch();
          updateNextExportTime();
        }
        if (queue.isEmpty()) {
          try {
            long pollWaitTime = nextExportTime - System.nanoTime();
            if (pollWaitTime > 0) {
              spansNeeded.set(maxExportBatchSize - batch.size());
              signal.poll(pollWaitTime, TimeUnit.NANOSECONDS);
              spansNeeded.set(Integer.MAX_VALUE);
            }
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
          }
        }
      }
    }

    private int drain(int limit) {
      int drained = JcTools.drain(queue, limit, span -> batch.add(span.toSpanData()));
      queueSize.addAndGet(-drained);
      return drained;
    }

    private void flush(CompletableResultCode flushResult) {
      int spansToFlush = queueSize.get();
      while (spansToFlush > 0) {
        int drained = drain(maxExportBatchSize - batch.size());
        spansToFlush -= drained;
        if (batch.size() >= maxExportBatchSize) {
          exportCurrentBatch();
        }
      }
      exportCurrentBatch();
      if (managesAdmission) {
        // A late completion must only affect the exports covered by this flush.
        PendingExports outstanding = pendingExports;
        pendingExports = new PendingExports();
        if (!outstanding.awaitCompletion(exporterTimeoutNanos)) {
          flushResult.fail();
          return;
        }
      }
      flushResult.succeed();
    }

    private static final class PendingExports {
      // Hold one reference until the worker has submitted the last batch for this flush.
      private final AtomicInteger remaining = new AtomicInteger(1);
      private final CompletableResultCode drained = new CompletableResultCode();

      void track(CompletableResultCode result) {
        remaining.incrementAndGet();
        result.whenComplete(() -> {
          release();
          if (!result.isSuccess()) {
            logger.log(Level.FINE, "Exporter failed");
          }
        });
      }

      private void release() {
        if (remaining.decrementAndGet() == 0) {
          drained.succeed();
        }
      }

      boolean awaitCompletion(long timeoutNanos) {
        release();
        return drained.join(timeoutNanos, TimeUnit.NANOSECONDS).isSuccess();
      }
    }

    private void updateNextExportTime() {
      nextExportTime = System.nanoTime() + scheduleDelayNanos;
    }

    private CompletableResultCode shutdown() {
      CompletableResultCode result = new CompletableResultCode();
      if (!shutdownResult.compareAndSet(null, result)) {
        return requireNonNull(shutdownResult.get());
      }

      releaseAdmission();
      return result;
    }

    private void releaseAdmission() {
      if (admissions.decrementAndGet() != 0) {
        return;
      }
      CompletableResultCode result = requireNonNull(shutdownResult.get());
      CompletableResultCode flushResult = requestFlush();
      flushResult.whenComplete(() -> {
        continueWork = false;
        CompletableResultCode exporterShutdown;
        try {
          exporterShutdown = spanExporter.shutdown();
        } catch (Throwable t) {
          result.failExceptionally(t);
          ThrowableUtil.propagateIfFatal(t);
          return;
        }
        exporterShutdown.whenComplete(() -> {
          if (!flushResult.isSuccess() || !exporterShutdown.isSuccess()) {
            result.fail();
          } else {
            result.succeed();
          }
        });
      });
    }

    private CompletableResultCode forceFlush() {
      CompletableResultCode shutdown = shutdownResult.get();
      if (shutdown != null) {
        return shutdown;
      }
      CompletableResultCode flush = requestFlush();
      // Shutdown may have taken its final flush before this request was published.
      shutdown = shutdownResult.get();
      return shutdown != null ? shutdown : flush;
    }

    private CompletableResultCode requestFlush() {
      CompletableResultCode result = new CompletableResultCode();
      while (!flushRequested.compareAndSet(null, result)) {
        CompletableResultCode requested = flushRequested.get();
        if (requested != null) {
          return requested;
        }
        // The worker took the previous request. Publish another for the next drain.
      }
      signal.offer(true);
      return result;
    }

    private void exportCurrentBatch() {
      if (batch.isEmpty()) {
        return;
      }

      int dropped = droppedSpanCount.getAndSet(0);
      if (dropped > 0) {
        logger.log(
            Level.WARNING,
            "BatchSpanProcessor dropped "
                + dropped
                + " span(s) since the last export because the queue is full"
                + " (maxQueueSize="
                + maxQueueSize
                + ")");
      }

      try {
        // We always increment for every export invocation, so we increment before the export call
        // to make sure thrown errors don't affect it.
        spanProcessorInstrumentation.finishSpans(batch.size());
        // An asynchronous exporter may retain its batch after the worker starts the next one.
        List<SpanData> spans = managesAdmission ? new ArrayList<>(batch) : batch;
        CompletableResultCode result = spanExporter.export(Collections.unmodifiableList(spans));
        if (managesAdmission && !result.isDone()) {
          pendingExports.track(result);
          return;
        }
        result.join(exporterTimeoutNanos, TimeUnit.NANOSECONDS);
        if (!result.isSuccess()) {
          logger.log(Level.FINE, "Exporter failed");
        }
      } catch (Throwable t) {
        ThrowableUtil.propagateIfFatal(t);
        logger.log(Level.WARNING, "Exporter threw an Exception", t);
      } finally {
        batch.clear();
      }
    }
  }
}
