/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics.internal.descriptor;

import com.google.auto.value.AutoValue;
import io.opentelemetry.sdk.metrics.Aggregation;
import io.opentelemetry.sdk.metrics.InstrumentType;
import io.opentelemetry.sdk.metrics.InstrumentValueType;
import io.opentelemetry.sdk.metrics.internal.aggregator.AggregationUtil;
import io.opentelemetry.sdk.metrics.internal.debug.SourceInfo;
import io.opentelemetry.sdk.metrics.internal.view.ResolvedStream;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import javax.annotation.concurrent.Immutable;

/**
 * Describes a metric that will be output.
 *
 * <p>Provides equality/identity semantics for detecting duplicate metrics of incompatible.
 *
 * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
 * at any time.
 */
@AutoValue
@Immutable
public abstract class MetricDescriptor {

  private final AtomicReference<SourceInfo> viewSourceInfo = new AtomicReference<>();
  private int hashcode;

  /**
   * Constructs a metric descriptor with no instrument and default view.
   *
   * <p>Used for testing + empty-storage only.
   */
  public static MetricDescriptor create(String name, String description, String unit) {
    return create(
        ResolvedStream.builder().setViewSourceInfo(SourceInfo.fromCurrentStack()).build(),
        InstrumentDescriptor.create(
            name,
            description,
            unit,
            InstrumentType.OBSERVABLE_GAUGE,
            InstrumentValueType.DOUBLE,
            Advice.empty()));
  }

  /** Construct the metric identity from the resolved settings, excluding diagnostic source info. */
  public static MetricDescriptor create(ResolvedStream stream, InstrumentDescriptor instrument) {
    MetricDescriptor descriptor =
        new AutoValue_MetricDescriptor(
            stream.getName(),
            stream.getDescription(),
            stream.getAggregation(),
            stream.getAttributeFilter(),
            stream.getCardinalityLimit(),
            stream.getEnabled(),
            instrument);
    descriptor.viewSourceInfo.set(stream.getViewSourceInfo());
    return descriptor;
  }

  MetricDescriptor() {}

  // Preserve explicit overrides for storage identity, even when they match the instrument.
  @Nullable
  abstract String getNameOverride();

  @Nullable
  abstract String getDescriptionOverride();

  public final String getName() {
    String name = getNameOverride();
    return name == null ? getSourceInstrument().getName() : name;
  }

  public final String getDescription() {
    String description = getDescriptionOverride();
    return description == null ? getSourceInstrument().getDescription() : description;
  }

  public abstract Aggregation getAggregation();

  // Compare the key predicate, not the recording function created separately for each storage.
  abstract Predicate<String> getAttributeFilter();

  abstract int getCardinalityLimit();

  // Independent views with the same key predicate can apply attribute advice differently
  // depending on whether the view was explicitly enabled.
  @Nullable
  abstract Boolean getEnabled();

  /**
   * The {@link SourceInfo} from where the view was registered. Ignored from {@link #equals(Object)}
   * and {@link #toString()}.
   */
  public final SourceInfo getViewSourceInfo() {
    SourceInfo sourceInfo = viewSourceInfo.get();
    return sourceInfo == null ? SourceInfo.noSourceInfo() : sourceInfo;
  }

  /** The instrument which lead to the creation of this metric. */
  public abstract InstrumentDescriptor getSourceInstrument();

  /** The {@link AggregationUtil#aggregationName(Aggregation)} of the view aggregation. */
  public String getAggregationName() {
    return AggregationUtil.aggregationName(getAggregation());
  }

  /** Instrument names are case-insensitive. Explicit view overrides retain their exact values. */
  @Override
  public final int hashCode() {
    int result = hashcode;
    if (result == 0) {
      result = 1;
      result *= 1000003;
      result ^= Objects.hashCode(getNameOverride());
      result *= 1000003;
      result ^= Objects.hashCode(getDescriptionOverride());
      result *= 1000003;
      result ^= getAggregation().hashCode();
      result *= 1000003;
      result ^= getAttributeFilter().hashCode();
      result *= 1000003;
      result ^= getCardinalityLimit();
      result *= 1000003;
      result ^= Objects.hashCode(getEnabled());
      result *= 1000003;
      result ^= getSourceInstrument().hashCode();
      hashcode = result;
    }
    return result;
  }

  /** Instrument names are case-insensitive. Explicit view overrides retain their exact values. */
  @Override
  public final boolean equals(Object o) {
    if (o == this) {
      return true;
    }
    if (o instanceof MetricDescriptor) {
      MetricDescriptor that = (MetricDescriptor) o;
      return Objects.equals(getNameOverride(), that.getNameOverride())
          && Objects.equals(getDescriptionOverride(), that.getDescriptionOverride())
          && this.getAggregation().equals(that.getAggregation())
          && this.getAttributeFilter().equals(that.getAttributeFilter())
          && this.getCardinalityLimit() == that.getCardinalityLimit()
          && Objects.equals(this.getEnabled(), that.getEnabled())
          && this.getSourceInstrument().equals(that.getSourceInstrument());
    }
    return false;
  }
}
