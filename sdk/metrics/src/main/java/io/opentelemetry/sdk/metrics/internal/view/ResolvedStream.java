/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics.internal.view;

import com.google.auto.value.AutoValue;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.metrics.Aggregation;
import io.opentelemetry.sdk.metrics.internal.debug.SourceInfo;
import io.opentelemetry.sdk.metrics.internal.state.MetricStorage;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import javax.annotation.Nullable;
import javax.annotation.concurrent.Immutable;

/**
 * Settings used by storage after matching and composition. An absent name or description inherits
 * the corresponding instrument property.
 *
 * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
 * at any time.
 */
@AutoValue
@Immutable
public abstract class ResolvedStream {
  public static Builder builder() {
    return new AutoValue_ResolvedStream.Builder()
        .setAggregation(Aggregation.defaultAggregation())
        .setAttributeFilter(StringPredicates.ALL)
        .setCardinalityLimit(MetricStorage.DEFAULT_MAX_CARDINALITY)
        .setViewSourceInfo(SourceInfo.noSourceInfo());
  }

  ResolvedStream() {}

  @Nullable
  public abstract String getName();

  @Nullable
  public abstract String getDescription();

  public abstract Aggregation getAggregation();

  public abstract int getCardinalityLimit();

  /** Returns the view's explicit enabled setting, or {@code null} when omitted. */
  @Nullable
  public abstract Boolean getEnabled();

  public abstract Predicate<String> getAttributeFilter();

  @Nullable
  abstract List<AttributeKey<?>> getAttributeAdvice();

  public abstract SourceInfo getViewSourceInfo();

  abstract Builder toBuilder();

  /** Build the recording filter once per storage, outside the measurement path. */
  public final UnaryOperator<Attributes> getAttributesFilter() {
    List<AttributeKey<?>> advice = getAttributeAdvice();
    return advice == null
        ? AttributesFilters.byKeyName(getAttributeFilter())
        : AttributesFilters.byAdvice(advice);
  }

  /**
   * Builds the effective settings for one stream.
   *
   * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
   * at any time.
   */
  @AutoValue.Builder
  public abstract static class Builder {
    Builder() {}

    public abstract Builder setName(String name);

    public abstract Builder setDescription(String description);

    public abstract Builder setAggregation(Aggregation aggregation);

    public abstract Builder setAttributeFilter(Predicate<String> filter);

    abstract Builder setAttributeAdvice(List<AttributeKey<?>> advice);

    public abstract Builder setCardinalityLimit(int limit);

    public abstract Builder setEnabled(boolean enabled);

    public abstract Builder setViewSourceInfo(SourceInfo source);

    public abstract ResolvedStream build();
  }
}
