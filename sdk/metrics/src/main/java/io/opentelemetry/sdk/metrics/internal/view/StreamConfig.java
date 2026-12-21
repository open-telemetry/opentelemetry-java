/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics.internal.view;

import com.google.auto.value.AutoValue;
import io.opentelemetry.sdk.metrics.Aggregation;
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
    return new AutoValue_StreamConfig.Builder();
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
  @AutoValue.Builder
  public abstract static class Builder {
    Builder() {}

    public abstract Builder setName(@Nullable String name);

    public abstract Builder setDescription(@Nullable String description);

    public abstract Builder setAggregation(Aggregation aggregation);

    public abstract Builder setAttributeFilter(Predicate<String> filter);

    public abstract Builder setCardinalityLimit(Integer limit);

    public abstract Builder setEnabled(@Nullable Boolean enabled);

    public abstract StreamConfig build();
  }
}
