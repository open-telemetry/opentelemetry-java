/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics.internal.view;

import com.google.auto.value.AutoValue;
import io.opentelemetry.sdk.metrics.Aggregation;
import io.opentelemetry.sdk.metrics.internal.aggregator.AggregatorFactory;
import java.util.Objects;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import javax.annotation.concurrent.Immutable;

/**
 * Stream settings as supplied by the caller. Null means unspecified, even when the corresponding
 * default is a valid explicit choice.
 *
 * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
 * at any time.
 */
@AutoValue
@Immutable
public abstract class StreamConfig {
  public static Builder builder() {
    return new Builder();
  }

  StreamConfig() {}

  @Nullable
  public abstract String getName();

  @Nullable
  public abstract String getDescription();

  @Nullable
  public abstract Aggregation getAggregation();

  @Nullable
  public abstract Predicate<String> getAttributeFilter();

  @Nullable
  public abstract Integer getCardinalityLimit();

  @Nullable
  public abstract Boolean getEnabled();

  /**
   * Builds a configuration without filling in defaults.
   *
   * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
   * at any time.
   */
  public static final class Builder {
    @Nullable private String name;
    @Nullable private String description;
    @Nullable private Aggregation aggregation;
    @Nullable private Predicate<String> attributeFilter;
    @Nullable private Integer cardinalityLimit;
    @Nullable private Boolean enabled;

    private Builder() {}

    public Builder setName(@Nullable String name) {
      this.name = name;
      return this;
    }

    public Builder setDescription(@Nullable String description) {
      this.description = description;
      return this;
    }

    public Builder setAggregation(Aggregation aggregation) {
      this.aggregation = validateAggregation(aggregation);
      return this;
    }

    public Builder setAttributeFilter(Predicate<String> filter) {
      this.attributeFilter = Objects.requireNonNull(filter, "filter");
      return this;
    }

    public Builder setCardinalityLimit(int limit) {
      this.cardinalityLimit = validateCardinalityLimit(limit);
      return this;
    }

    public Builder setEnabled(@Nullable Boolean enabled) {
      this.enabled = enabled;
      return this;
    }

    public StreamConfig build() {
      return new AutoValue_StreamConfig(
          name, description, aggregation, attributeFilter, cardinalityLimit, enabled);
    }
  }

  static Aggregation validateAggregation(Aggregation aggregation) {
    if (!(aggregation instanceof AggregatorFactory)) {
      throw new IllegalArgumentException(
          "Custom Aggregation implementations are currently not supported.");
    }
    return aggregation;
  }

  static int validateCardinalityLimit(int limit) {
    if (limit <= 0) {
      throw new IllegalArgumentException("cardinalityLimit must be > 0");
    }
    return limit;
  }
}
