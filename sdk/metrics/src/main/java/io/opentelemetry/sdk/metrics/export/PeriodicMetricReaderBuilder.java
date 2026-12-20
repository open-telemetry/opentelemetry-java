/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics.export;

import static io.opentelemetry.api.internal.Utils.checkArgument;
import static java.util.Objects.requireNonNull;

import io.opentelemetry.sdk.common.InternalTelemetryVersion;
import io.opentelemetry.sdk.common.impl.DaemonThreadFactory;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import javax.annotation.Nullable;

/**
 * Builder for {@link PeriodicMetricReader}.
 *
 * @since 1.14.0
 */
public final class PeriodicMetricReaderBuilder {

  static final long DEFAULT_SCHEDULE_DELAY_MINUTES = 1;

  private final MetricExporter metricExporter;

  private InternalTelemetryVersion internalTelemetryVersion = InternalTelemetryVersion.LATEST;

  private long intervalNanos = TimeUnit.MINUTES.toNanos(DEFAULT_SCHEDULE_DELAY_MINUTES);

  @Nullable private Long exporterTimeoutNanos;

  @Nullable private ScheduledExecutorService executor;

  @Nullable private ThreadFactory workerThreadFactoryOverride;

  private int maxExportBatchSize;

  PeriodicMetricReaderBuilder(MetricExporter metricExporter) {
    this.metricExporter = metricExporter;
  }

  /**
   * Sets the interval of reads. If unset, defaults to {@value DEFAULT_SCHEDULE_DELAY_MINUTES}min.
   */
  public PeriodicMetricReaderBuilder setInterval(long interval, TimeUnit unit) {
    requireNonNull(unit, "unit");
    checkArgument(interval > 0, "interval must be positive");
    intervalNanos = unit.toNanos(interval);
    return this;
  }

  /**
   * Sets the interval of reads. If unset, defaults to {@value DEFAULT_SCHEDULE_DELAY_MINUTES}min.
   */
  public PeriodicMetricReaderBuilder setInterval(Duration interval) {
    requireNonNull(interval, "interval");
    return setInterval(interval.toNanos(), TimeUnit.NANOSECONDS);
  }

  /**
   * Sets the maximum time an export will be allowed to run before being reported as failed. If
   * unset, defaults to the configured interval. A timeout of {@code 0} disables the timeout.
   *
   * <p>When {@link #setMaxExportBatchSize(int)} is configured, the timeout applies to each
   * individual export(batch) invocation, not the aggregate export cycle.
   *
   * @since 1.68.0
   */
  public PeriodicMetricReaderBuilder setExporterTimeout(long timeout, TimeUnit unit) {
    requireNonNull(unit, "unit");
    checkArgument(timeout >= 0, "timeout must be non-negative");
    exporterTimeoutNanos = timeout == 0 ? Long.MAX_VALUE : unit.toNanos(timeout);
    return this;
  }

  /**
   * Sets the maximum time an export will be allowed to run before being reported as failed. If
   * unset, defaults to the configured interval. A {@link Duration#ZERO zero} timeout disables the
   * timeout.
   *
   * <p>When {@link #setMaxExportBatchSize(int)} is configured, the timeout applies to each
   * individual export(batch) invocation, not the aggregate export cycle.
   *
   * @since 1.68.0
   */
  public PeriodicMetricReaderBuilder setExporterTimeout(Duration timeout) {
    requireNonNull(timeout, "timeout");
    return setExporterTimeout(timeout.toNanos(), TimeUnit.NANOSECONDS);
  }

  /**
   * Sets the {@link ScheduledExecutorService} used to schedule periodic reads. Collection and
   * export run on the worker thread configured by {@link #setWorkerThreadFactory(ThreadFactory)}.
   */
  public PeriodicMetricReaderBuilder setExecutor(ScheduledExecutorService executor) {
    requireNonNull(executor, "executor");
    this.executor = executor;
    return this;
  }

  /**
   * Sets the {@link ThreadFactory} used to create the worker thread that collects and exports
   * metrics. If unset, defaults to a daemon thread named {@code PeriodicMetricReader-worker}.
   *
   * <p>The provided factory is used as-is, so it is responsible for any thread naming, daemon, or
   * context class loader settings. It is invoked once during {@link #build()}; if it returns {@code
   * null} or throws, construction fails.
   *
   * <p>Interrupting the worker thread terminates it, and the reader does not create a replacement
   * worker.
   *
   * <p>Calling this method more than once overrides the previously configured factory.
   */
  public PeriodicMetricReaderBuilder setWorkerThreadFactory(ThreadFactory workerThreadFactory) {
    requireNonNull(workerThreadFactory, "workerThreadFactory");
    this.workerThreadFactoryOverride = workerThreadFactory;
    return this;
  }

  /**
   * Sets the maximum number of data points to include in a single export batch. If unset, no
   * batching will be performed. The maximum number of data points is considered across MetricData
   * objects scheduled for export.
   *
   * @param maxExportBatchSize The maximum number of data points to include in a single export
   *     batch.
   * @since 1.67.0
   */
  public PeriodicMetricReaderBuilder setMaxExportBatchSize(int maxExportBatchSize) {
    checkArgument(maxExportBatchSize > 0, "maxExportBatchSize must be positive");
    this.maxExportBatchSize = maxExportBatchSize;
    return this;
  }

  /** Build a {@link PeriodicMetricReader} with the configuration of this builder. */
  public PeriodicMetricReader build() {
    ScheduledExecutorService executor = this.executor;
    if (executor == null) {
      executor =
          Executors.newScheduledThreadPool(1, DaemonThreadFactory.create("PeriodicMetricReader"));
    }
    ThreadFactory workerThreadFactory =
        workerThreadFactoryOverride != null
            ? workerThreadFactoryOverride
            : DaemonThreadFactory.create("PeriodicMetricReader-worker");
    return new PeriodicMetricReader(
        metricExporter,
        intervalNanos,
        exporterTimeoutNanos != null ? exporterTimeoutNanos : intervalNanos,
        executor,
        workerThreadFactory,
        maxExportBatchSize,
        internalTelemetryVersion);
  }

  /**
   * Sets the internal telemetry version used to control self-observability metrics.
   *
   * @since 1.65.0
   */
  public PeriodicMetricReaderBuilder setInternalTelemetryVersion(InternalTelemetryVersion version) {
    requireNonNull(version, "version");
    this.internalTelemetryVersion = version;
    return this;
  }
}
