/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.extension.incubator.trace;

import static java.util.Objects.requireNonNull;

import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.impl.DaemonThreadFactory;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Worker that batches and exports spans. */
class Worker implements Runnable {

  private static final Logger logger = Logger.getLogger(Worker.class.getName());

  private final SpanExporter spanExporter;
  private final long scheduleDelayNanos;
  private final int maxExportBatchSize;
  private final long exporterTimeoutNanos;

  private long nextExportTime;

  private final Queue<ReadableSpan> queue;
  private final AtomicInteger queueSize = new AtomicInteger();
  private final AtomicInteger spansNeeded = new AtomicInteger(Integer.MAX_VALUE);
  private final BlockingQueue<Boolean> signal;
  private final AtomicReference<CompletableResultCode> flushRequested = new AtomicReference<>();
  private final AtomicBoolean isShutdown = new AtomicBoolean(false);
  private volatile boolean continueWork = true;
  private final List<SpanData> batch;
  private final int maxQueueSize;
  private final AtomicInteger droppedSpanCount = new AtomicInteger(0);

  Worker(
      SpanExporter spanExporter,
      long scheduleDelayNanos,
      int maxExportBatchSize,
      long exporterTimeoutNanos,
      int maxQueueSize) {
    this.spanExporter = requireNonNull(spanExporter, "spanExporter");
    this.scheduleDelayNanos = scheduleDelayNanos;
    this.maxExportBatchSize = maxExportBatchSize;
    this.exporterTimeoutNanos = exporterTimeoutNanos;
    this.queue = new ArrayBlockingQueue<>(maxQueueSize);
    this.signal = new ArrayBlockingQueue<>(1);
    this.batch = new ArrayList<>(maxExportBatchSize);
    this.maxQueueSize = maxQueueSize;

    Thread workerThread = DaemonThreadFactory.create(WORKER_THREAD_NAME).newThread(this);
    workerThread.start();
  }

  private static final String WORKER_THREAD_NAME =
      ParallelBatchSpanProcessor.class.getSimpleName() + "_WorkerThread";

  void addSpan(ReadableSpan span) {
    if (isShutdown.get()) {
      return;
    }
    if (!queue.offer(span)) {
      droppedSpanCount.incrementAndGet();
    } else {
      if (queueSize.incrementAndGet() >= spansNeeded.get()) {
        signal.offer(true);
      }
    }
  }

  @Override
  public void run() {
    updateNextExportTime();

    while (continueWork) {
      if (flushRequested.get() != null) {
        flush();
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
    int drained = 0;
    while (drained < limit && !queue.isEmpty()) {
      ReadableSpan span = queue.poll();
      if (span != null) {
        batch.add(span.toSpanData());
        drained++;
      }
    }
    queueSize.addAndGet(-drained);
    return drained;
  }

  private void flush() {
    int spansToFlush = queueSize.get();
    while (spansToFlush > 0) {
      int drained = drain(maxExportBatchSize - batch.size());
      spansToFlush -= drained;
      if (batch.size() >= maxExportBatchSize) {
        exportCurrentBatch();
      }
    }
    exportCurrentBatch();
    CompletableResultCode flushResult = flushRequested.get();
    if (flushResult != null) {
      flushResult.succeed();
      flushRequested.set(null);
    }
  }

  private void updateNextExportTime() {
    nextExportTime = System.nanoTime() + scheduleDelayNanos;
  }

  CompletableResultCode shutdown() {
    if (isShutdown.getAndSet(true)) {
      return CompletableResultCode.ofSuccess();
    }
    CompletableResultCode result = new CompletableResultCode();

    CompletableResultCode flushResult = forceFlush();
    flushResult.whenComplete(() -> {
      continueWork = false;
      if (!flushResult.isSuccess()) {
        result.fail();
      } else {
        result.succeed();
      }
    });

    return result;
  }

  CompletableResultCode forceFlush() {
    CompletableResultCode flushResult = new CompletableResultCode();
    if (flushRequested.compareAndSet(null, flushResult)) {
      signal.offer(true);
    }
    CompletableResultCode possibleResult = flushRequested.get();
    return possibleResult == null ? CompletableResultCode.ofSuccess() : possibleResult;
  }

  private void exportCurrentBatch() {
    if (batch.isEmpty()) {
      return;
    }

    int dropped = droppedSpanCount.getAndSet(0);
    if (dropped > 0) {
      logger.log(
          Level.WARNING,
          "ParallelBatchSpanProcessor dropped "
              + dropped
              + " span(s) since the last export because the queue is full"
              + " (maxQueueSize="
              + maxQueueSize
              + ")");
    }

    try {
      CompletableResultCode result = spanExporter.export(Collections.unmodifiableList(batch));
      result.join(exporterTimeoutNanos, TimeUnit.NANOSECONDS);
      if (!result.isSuccess()) {
        logger.log(Level.FINE, "Exporter failed");
      }
    } catch (Throwable t) {
      // Propagate fatal errors
      if (t instanceof OutOfMemoryError) {
        throw t;
      }
      logger.log(Level.WARNING, "Exporter threw an Exception", t);
    } finally {
      batch.clear();
    }
  }
}
