/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics.export;

import io.opentelemetry.api.internal.GuardedBy;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.sdk.common.Clock;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.InternalTelemetryVersion;
import io.opentelemetry.sdk.common.export.MemoryMode;
import io.opentelemetry.sdk.common.internal.ComponentId;
import io.opentelemetry.sdk.metrics.Aggregation;
import io.opentelemetry.sdk.metrics.InstrumentType;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.SdkMeterProviderBuilder;
import io.opentelemetry.sdk.metrics.data.AggregationTemporality;
import io.opentelemetry.sdk.metrics.data.MetricData;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Queue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nullable;

/**
 * A {@link MetricReader} which wraps a {@link MetricExporter} and automatically reads and exports
 * the metrics every export interval.
 *
 * <p>Register with {@link SdkMeterProvider} via {@link
 * SdkMeterProviderBuilder#registerMetricReader(MetricReader)}.
 *
 * @since 1.14.0
 */
public final class PeriodicMetricReader implements MetricReader {
  private static final Logger logger = Logger.getLogger(PeriodicMetricReader.class.getName());

  private static final Clock CLOCK = Clock.getDefault();

  private final ComponentId componentId = ComponentId.generateLazy("periodic_metric_reader");

  private final MetricExporter exporter;
  private final long intervalNanos;
  private final long exporterTimeoutNanos;
  private final int maxExportBatchSize;
  private final InternalTelemetryVersion internalTelemetryVersion;

  private final ScheduledExecutorService scheduler;
  private final Object lock = new Object();

  @GuardedBy("lock")
  private final Queue<Signal> signals = new ArrayDeque<>();

  @GuardedBy("lock")
  private boolean drainScheduled;

  @GuardedBy("lock")
  @Nullable
  private Thread drainThread;

  @GuardedBy("lock")
  private boolean tickPending;

  @GuardedBy("lock")
  private long nextTickNanos;

  @GuardedBy("lock")
  @Nullable
  private Long lastTickEndNanos;

  @GuardedBy("lock")
  @Nullable
  private CompletableResultCode shutdownResult;

  @GuardedBy("lock")
  @Nullable
  private ScheduledFuture<?> scheduledFuture;

  private volatile CollectionRegistration collectionRegistration = CollectionRegistration.noop();

  private volatile MetricReaderInstrumentation instrumentation =
      new MetricReaderInstrumentation(componentId, MeterProvider.noop());

  /**
   * Returns a new {@link PeriodicMetricReader} which exports to the {@code exporter} once every
   * minute.
   */
  public static PeriodicMetricReader create(MetricExporter exporter) {
    return builder(exporter).build();
  }

  /** Returns a new {@link PeriodicMetricReaderBuilder}. */
  public static PeriodicMetricReaderBuilder builder(MetricExporter exporter) {
    return new PeriodicMetricReaderBuilder(exporter);
  }

  PeriodicMetricReader(
      MetricExporter exporter,
      long intervalNanos,
      long exporterTimeoutNanos,
      ScheduledExecutorService scheduler,
      int maxExportBatchSize,
      InternalTelemetryVersion internalTelemetryVersion) {
    this.exporter = exporter;
    this.intervalNanos = intervalNanos;
    this.exporterTimeoutNanos = exporterTimeoutNanos;
    this.scheduler = scheduler;
    this.maxExportBatchSize = maxExportBatchSize;
    this.internalTelemetryVersion = internalTelemetryVersion;
  }

  @Override
  public AggregationTemporality getAggregationTemporality(InstrumentType instrumentType) {
    return exporter.getAggregationTemporality(instrumentType);
  }

  @Override
  public Aggregation getDefaultAggregation(InstrumentType instrumentType) {
    return exporter.getDefaultAggregation(instrumentType);
  }

  @Override
  public MemoryMode getMemoryMode() {
    return exporter.getMemoryMode();
  }

  /**
   * Forces a flush of all metrics.
   *
   * <p>If an export is already in progress, the flush will be queued behind it and completed when
   * the requested cycle finishes.
   */
  @Override
  public CompletableResultCode forceFlush() {
    CompletableResultCode result = new CompletableResultCode();
    boolean submit;
    synchronized (lock) {
      if (shutdownResult != null) {
        return CompletableResultCode.ofSuccess();
      }
      submit = enqueue(Signal.flush(result));
    }
    if (submit) {
      submitDrain();
    }
    return result;
  }

  @Override
  public CompletableResultCode shutdown() {
    CompletableResultCode result = new CompletableResultCode();
    boolean submit;
    boolean waitForDrain;
    synchronized (lock) {
      if (shutdownResult != null) {
        return shutdownResult;
      }
      shutdownResult = result;
      if (scheduledFuture != null) {
        scheduledFuture.cancel(false);
      }
      submit = enqueue(Signal.shutdown(result));
      waitForDrain = drainThread != Thread.currentThread();
    }
    if (submit) {
      submitDrain();
    }
    // Preserve the wait for the last export while allowing shutdown from an exporter callback.
    if (waitForDrain) {
      result.join(5, TimeUnit.SECONDS);
    }
    return result;
  }

  @Override
  public void register(CollectionRegistration collectionRegistration) {
    synchronized (lock) {
      if (shutdownResult != null) {
        return;
      }
      this.collectionRegistration = collectionRegistration;
      if (scheduledFuture == null) {
        nextTickNanos = CLOCK.nanoTime() + intervalNanos;
        scheduledFuture =
            scheduler.scheduleAtFixedRate(
                this::offerTick, intervalNanos, intervalNanos, TimeUnit.NANOSECONDS);
      }
    }
  }

  /**
   * Sets the {@link MeterProvider} to export metrics about this {@link PeriodicMetricReader} to.
   * Automatically called by the meter provider the reader is registered to.
   */
  @SuppressWarnings("UnusedMethod")
  private void setMeterProvider(MeterProvider meterProvider) {
    if (internalTelemetryVersion != InternalTelemetryVersion.LEGACY) {
      instrumentation = new MetricReaderInstrumentation(componentId, meterProvider);
    }
  }

  @Override
  public String toString() {
    return "PeriodicMetricReader{"
        + "exporter="
        + exporter
        + ", intervalNanos="
        + intervalNanos
        + ", maxExportBatchSize="
        + maxExportBatchSize
        + ", exporterTimeoutNanos="
        + exporterTimeoutNanos
        + '}';
  }

  private void offerTick() {
    boolean submit;
    synchronized (lock) {
      long tickNanos = nextTickNanos;
      nextTickNanos += intervalNanos;
      // On a single-threaded scheduler, overdue ticks can only run after the export completes.
      // Skip ticks whose scheduled times fell during the previous periodic export.
      if (shutdownResult != null
          || tickPending
          || (lastTickEndNanos != null && lastTickEndNanos - tickNanos >= 0)) {
        return;
      }
      tickPending = true;
      submit = enqueue(Signal.TICK);
    }
    if (submit) {
      submitDrain();
    }
  }

  @GuardedBy("lock")
  private boolean enqueue(Signal signal) {
    signals.add(signal);
    if (drainScheduled) {
      return false;
    }
    drainScheduled = true;
    return true;
  }

  private void submitDrain() {
    try {
      scheduler.execute(this::drain);
    } catch (RejectedExecutionException e) {
      logger.log(Level.WARNING, "Metric reader executor rejected a drain task", e);
      Queue<Signal> rejected;
      synchronized (lock) {
        rejected = new ArrayDeque<>(signals);
        signals.clear();
        drainScheduled = false;
        tickPending = false;
      }
      for (Signal signal : rejected) {
        CompletableResultCode result = signal.result;
        if (result != null) {
          if (signal.shutdown) {
            finishShutdown(result, /* success= */ false);
          } else {
            result.failExceptionally(e);
          }
        }
      }
    }
  }

  private void drain() {
    synchronized (lock) {
      drainThread = Thread.currentThread();
    }
    while (true) {
      Signal signal;
      synchronized (lock) {
        signal = signals.poll();
        if (signal == null) {
          drainThread = null;
          drainScheduled = false;
          return;
        }
      }
      boolean success = runCycle();
      CompletableResultCode result = signal.result;
      if (result == null) {
        synchronized (lock) {
          tickPending = false;
          lastTickEndNanos = CLOCK.nanoTime();
        }
      } else if (signal.shutdown) {
        finishShutdown(result, success);
      } else {
        completeAfter(result, success, exporter::flush);
      }
    }
  }

  private void finishShutdown(CompletableResultCode result, boolean success) {
    scheduler.shutdown();
    completeAfter(result, success, exporter::shutdown);
  }

  private static void completeAfter(
      CompletableResultCode result, boolean success, Supplier<CompletableResultCode> operation) {
    try {
      CompletableResultCode code = operation.get();
      code.whenComplete(() -> {
        if (success && code.isSuccess()) {
          result.succeed();
        } else {
          result.fail();
        }
      });
    } catch (RuntimeException e) {
      result.failExceptionally(e);
    }
  }

  /** Collect + export one cycle. Returns true iff collection and all batches succeeded. */
  private boolean runCycle() {
    long startNanoTime = CLOCK.nanoTime();
    String error = null;
    Collection<MetricData> metricData;
    try {
      metricData = collectionRegistration.collectAllMetrics();
    } catch (Throwable t) {
      error = t.getClass().getName();
      logger.log(Level.WARNING, "Exception thrown by the metric collection", t);
      return false;
    } finally {
      long durationNanos = CLOCK.nanoTime() - startNanoTime;
      instrumentation.recordCollection(durationNanos / 1_000_000_000.0, error);
    }

    if (metricData.isEmpty()) {
      logger.log(Level.FINE, "No metric data to export - skipping export.");
      return true;
    }

    try {
      return doExport(metricData);
    } catch (Throwable t) {
      logger.log(Level.WARNING, "Exporter threw an Exception", t);
      return false;
    }
  }

  private boolean doExport(Collection<MetricData> metricData) {
    if (maxExportBatchSize == 0) {
      return exportOne(metricData);
    }
    boolean anyFailed = false;
    for (Collection<MetricData> batch :
        MetricExportBatcher.batchMetrics(metricData, maxExportBatchSize)) {
      if (!exportOne(batch)) {
        anyFailed = true;
      }
    }
    return !anyFailed;
  }

  private boolean exportOne(Collection<MetricData> batch) {
    CompletableResultCode result = exporter.export(batch);
    // Wait before collecting or exporting another batch, including on a multi-threaded executor.
    result.join(exporterTimeoutNanos, TimeUnit.NANOSECONDS);
    if (!result.isDone()) {
      logger.log(Level.WARNING, "Exporter timed out");
      return false;
    }
    if (!result.isSuccess()) {
      logger.log(Level.WARNING, "Exporter failed");
      return false;
    }
    return true;
  }

  private static final class Signal {
    private static final Signal TICK = new Signal(null, /* shutdown= */ false);

    @Nullable final CompletableResultCode result;
    final boolean shutdown;

    private Signal(@Nullable CompletableResultCode result, boolean shutdown) {
      this.result = result;
      this.shutdown = shutdown;
    }

    static Signal flush(CompletableResultCode result) {
      return new Signal(result, /* shutdown= */ false);
    }

    static Signal shutdown(CompletableResultCode result) {
      return new Signal(result, /* shutdown= */ true);
    }
  }
}
