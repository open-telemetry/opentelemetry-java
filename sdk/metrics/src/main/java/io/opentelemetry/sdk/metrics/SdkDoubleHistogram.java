/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.metrics.DoubleHistogramBuilder;
import io.opentelemetry.api.metrics.LongHistogramBuilder;
import io.opentelemetry.common.impl.ApiUsageLogger;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.internal.ThrottlingLogger;
import io.opentelemetry.sdk.metrics.internal.aggregator.ExplicitBucketHistogramUtils;
import io.opentelemetry.sdk.metrics.internal.descriptor.InstrumentDescriptor;
import io.opentelemetry.sdk.metrics.internal.state.WriteableMetricStorage;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

class SdkDoubleHistogram extends AbstractInstrument implements DoubleHistogram {
  private static final Logger logger = Logger.getLogger(SdkDoubleHistogram.class.getName());

  private final ThrottlingLogger throttlingLogger = new ThrottlingLogger(logger);
  final SdkMeter sdkMeter;
  final WriteableMetricStorage storage;

  SdkDoubleHistogram(
      InstrumentDescriptor descriptor, SdkMeter sdkMeter, WriteableMetricStorage storage) {
    super(descriptor, sdkMeter);
    this.sdkMeter = sdkMeter;
    this.storage = storage;
  }

  @Override
  public boolean isEnabled() {
    return sdkMeter.isMeterEnabled() && storage.isEnabled();
  }

  @Override
  public void record(double value, Attributes attributes, Context context) {
    if (attributes == null) {
      ApiUsageLogger.logNullParam(DoubleHistogram.class, "record", "attributes");
      return;
    }
    if (context == null) {
      ApiUsageLogger.logNullParam(DoubleHistogram.class, "record", "context");
      return;
    }
    if (!validateNonNegative(value)) {
      return;
    }
    storage.recordDouble(value, attributes, context);
  }

  @Override
  public void record(double value, Attributes attributes) {
    record(value, attributes, currentOrRootContext());
  }

  @Override
  public void record(double value) {
    record(value, Attributes.empty());
  }

  /**
   * Returns true if {@code value} is non-negative, otherwise logs a warning and returns false.
   * Shared by the unbound and bound ({@link ExtendedSdkDoubleHistogram}) record paths.
   */
  boolean validateNonNegative(double value) {
    if (value < 0) {
      throttlingLogger.log(
          Level.WARNING,
          "Histograms can only record non-negative values. Instrument "
              + getDescriptor().getName()
              + " has recorded a negative value.");
      return false;
    }
    return true;
  }

  static class SdkDoubleHistogramBuilder implements DoubleHistogramBuilder {

    final InstrumentBuilder builder;

    SdkDoubleHistogramBuilder(SdkMeter sdkMeter, String name) {
      builder =
          new InstrumentBuilder(
              name, InstrumentType.HISTOGRAM, InstrumentValueType.DOUBLE, sdkMeter);
    }

    @Override
    public DoubleHistogramBuilder setDescription(String description) {
      builder.setDescription(description);
      return this;
    }

    @Override
    public DoubleHistogramBuilder setUnit(String unit) {
      builder.setUnit(unit);
      return this;
    }

    @Override
    public SdkDoubleHistogram build() {
      return builder.buildSynchronousInstrument(SdkDoubleHistogram::new);
    }

    @Override
    public LongHistogramBuilder ofLongs() {
      return builder.swapBuilder(SdkLongHistogram.SdkLongHistogramBuilder::new);
    }

    @Override
    public DoubleHistogramBuilder setExplicitBucketBoundariesAdvice(List<Double> bucketBoundaries) {
      if (bucketBoundaries == null) {
        ApiUsageLogger.logNullParam(
            DoubleHistogramBuilder.class, "setExplicitBucketBoundariesAdvice", "bucketBoundaries");
        return this;
      }
      String error =
          ExplicitBucketHistogramUtils.getBucketBoundariesValidationError(bucketBoundaries);
      if (error != null) {
        ApiUsageLogger.logUsageIssue(
            DoubleHistogramBuilder.class, "setExplicitBucketBoundariesAdvice", error);
        return this;
      }
      builder.setExplicitBucketBoundaries(bucketBoundaries);
      return this;
    }

    @Override
    public String toString() {
      return builder.toStringHelper(getClass().getSimpleName());
    }
  }
}
