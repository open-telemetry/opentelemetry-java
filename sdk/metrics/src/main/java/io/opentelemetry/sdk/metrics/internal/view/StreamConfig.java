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
  /** Returns a builder with every setting unspecified. */
  public static Builder builder() {
    return new Builder();
  }

  StreamConfig() {}

  /** Returns the configured stream name, or {@code null} if unspecified. */
  @Nullable
  public abstract String getName();

  /** Returns the configured stream description, or {@code null} if unspecified. */
  @Nullable
  public abstract String getDescription();

  /** Returns the configured aggregation, or {@code null} if unspecified. */
  @Nullable
  public abstract Aggregation getAggregation();

  /** Returns the configured attribute key filter, or {@code null} if unspecified. */
  @Nullable
  public abstract Predicate<String> getAttributeFilter();

  /** Returns the configured cardinality limit, or {@code null} if unspecified. */
  @Nullable
  public abstract Integer getCardinalityLimit();

  /** Returns the configured enabled flag, or {@code null} if unspecified. */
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

    /** Sets the metric name used to group matching views. */
    public Builder setName(String name) {
      this.name = Objects.requireNonNull(name, "name");
      return this;
    }

    /** Overrides the instrument description. */
    public Builder setDescription(String description) {
      this.description = Objects.requireNonNull(description, "description");
      return this;
    }

    /** Sets a supported SDK aggregation. An explicit default resets an earlier choice. */
    public Builder setAggregation(Aggregation aggregation) {
      this.aggregation = validateAggregation(aggregation);
      return this;
    }

    /** Keeps keys accepted by this predicate. Composed filters must all accept a key. */
    public Builder setAttributeFilter(Predicate<String> filter) {
      this.attributeFilter = Objects.requireNonNull(filter, "filter");
      return this;
    }

    /** Sets the maximum number of time series. The limit must be positive. */
    public Builder setCardinalityLimit(int limit) {
      this.cardinalityLimit = validateCardinalityLimit(limit);
      return this;
    }

    /** Enables an opt-in instrument or disables the stream when false. */
    public Builder setEnabled(boolean enabled) {
      this.enabled = enabled;
      return this;
    }

    /** Builds the stream configuration, preserving unspecified settings. */
    public StreamConfig build() {
      return new AutoValue_StreamConfig(
          name, description, aggregation, attributeFilter, cardinalityLimit, enabled);
    }
  }

  /** Rejects unsupported implementations before instrument-specific checks. */
  static Aggregation validateAggregation(Aggregation aggregation) {
    if (!(aggregation instanceof AggregatorFactory)) {
      throw new IllegalArgumentException(
          "Custom Aggregation implementations are currently not supported.");
    }
    return aggregation;
  }

  /** Checks the positive limit required by metric storage. */
  static int validateCardinalityLimit(int limit) {
    if (limit <= 0) {
      throw new IllegalArgumentException("cardinalityLimit must be > 0");
    }
    return limit;
  }
}
