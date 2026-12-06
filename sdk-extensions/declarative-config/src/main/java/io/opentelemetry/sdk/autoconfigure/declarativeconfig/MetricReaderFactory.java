/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import static io.opentelemetry.sdk.autoconfigure.declarativeconfig.FileConfigUtil.requireNonNull;

import io.opentelemetry.api.config.DeclarativeConfigException;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.MetricReaderModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.PeriodicMetricReaderModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.PullMetricExporterModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.PullMetricReaderModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.PushMetricExporterModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.PeriodicMetricReaderModelAccessor;
import io.opentelemetry.sdk.metrics.export.CardinalityLimitSelector;
import io.opentelemetry.sdk.metrics.export.MetricExporter;
import io.opentelemetry.sdk.metrics.export.MetricReader;
import io.opentelemetry.sdk.metrics.export.PeriodicMetricReader;
import io.opentelemetry.sdk.metrics.export.PeriodicMetricReaderBuilder;
import java.time.Duration;

final class MetricReaderFactory
    implements Factory<MetricReaderModel, MetricReaderAndCardinalityLimits> {

  private static final MetricReaderFactory INSTANCE = new MetricReaderFactory();

  private MetricReaderFactory() {}

  static MetricReaderFactory getInstance() {
    return INSTANCE;
  }

  @Override
  public MetricReaderAndCardinalityLimits create(
      MetricReaderModel model, DeclarativeConfigContext context) {
    FileConfigUtil.validateSingleKeyValue(context, model, "metric reader");

    if (model.getPeriodic() != null) {
      return PeriodicMetricReaderFactory.INSTANCE.create(model.getPeriodic(), context);
    }
    if (model.getPull() != null) {
      return PullMetricReaderFactory.INSTANCE.create(model.getPull(), context);
    }

    throw new DeclarativeConfigException("reader must be set");
  }

  private static class PeriodicMetricReaderFactory
      implements Factory<PeriodicMetricReaderModel, MetricReaderAndCardinalityLimits> {

    private static final PeriodicMetricReaderFactory INSTANCE = new PeriodicMetricReaderFactory();

    private PeriodicMetricReaderFactory() {}

    @Override
    public MetricReaderAndCardinalityLimits create(
        PeriodicMetricReaderModel model, DeclarativeConfigContext context) {
      PushMetricExporterModel exporterModel =
          requireNonNull(model.getExporter(), "periodic metric reader exporter");
      MetricExporter metricExporter =
          MetricExporterFactory.getInstance().create(exporterModel, context);

      PeriodicMetricReaderBuilder builder = PeriodicMetricReader.builder(metricExporter);

      context.setInternalTelemetry(unused -> {}, builder::setInternalTelemetryVersion);

      if (model.getInterval() != null) {
        builder.setInterval(Duration.ofMillis(model.getInterval()));
      }
      if (model.getTimeout() != null) {
        builder.setExporterTimeout(Duration.ofMillis(model.getTimeout()));
      }
      CardinalityLimitSelector cardinalityLimitSelector = null;
      if (model.getCardinalityLimits() != null) {
        cardinalityLimitSelector =
            CardinalityLimitsFactory.getInstance().create(model.getCardinalityLimits(), context);
      }
      Integer maxExportBatchSize = PeriodicMetricReaderModelAccessor.getMaxExportBatchSize(model);
      if (maxExportBatchSize != null) {
        builder.setMaxExportBatchSize(maxExportBatchSize);
      }

      MetricReader reader = context.addCloseable(builder.build());
      return MetricReaderAndCardinalityLimits.create(reader, cardinalityLimitSelector);
    }
  }

  private static class PullMetricReaderFactory
      implements Factory<PullMetricReaderModel, MetricReaderAndCardinalityLimits> {

    private static final PullMetricReaderFactory INSTANCE = new PullMetricReaderFactory();

    private PullMetricReaderFactory() {}

    @Override
    public MetricReaderAndCardinalityLimits create(
        PullMetricReaderModel model, DeclarativeConfigContext context) {
      PullMetricExporterModel exporterModel =
          requireNonNull(model.getExporter(), "pull metric reader exporter");
      CardinalityLimitSelector cardinalityLimitSelector = null;
      if (model.getCardinalityLimits() != null) {
        cardinalityLimitSelector =
            CardinalityLimitsFactory.getInstance().create(model.getCardinalityLimits(), context);
      }

      ConfigKeyValue metricReaderKeyValue =
          FileConfigUtil.validateSingleKeyValue(context, exporterModel, "metric reader");
      MetricReader metricReader = context.loadComponent(MetricReader.class, metricReaderKeyValue);
      return MetricReaderAndCardinalityLimits.create(metricReader, cardinalityLimitSelector);
    }
  }
}
