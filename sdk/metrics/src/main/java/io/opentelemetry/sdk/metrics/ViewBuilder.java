/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics;

import io.opentelemetry.sdk.common.export.MemoryMode;
import io.opentelemetry.sdk.common.internal.IncludeExcludePredicate;
import io.opentelemetry.sdk.metrics.internal.SdkMeterProviderUtil;
import io.opentelemetry.sdk.metrics.internal.aggregator.AggregatorFactory;
import io.opentelemetry.sdk.metrics.internal.state.MetricStorage;
import io.opentelemetry.sdk.metrics.internal.view.StringPredicates;
import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import javax.annotation.Nullable;

/**
 * A builder for {@link View}.
 *
 * @since 1.14.0
 */
public final class ViewBuilder {

  @Nullable private String name;
  @Nullable private String description;
  @Nullable private Aggregation explicitAggregation;
  @Nullable private Predicate<String> explicitAttributeFilter;
  @Nullable private Integer explicitCardinalityLimit;
  @Nullable private Boolean enabled;

  ViewBuilder() {}

  /**
   * Sets the name of the resulting metric.
   *
   * @param name metric name or {@code null} if the matched instrument name should be used.
   */
  public ViewBuilder setName(String name) {
    this.name = name;
    return this;
  }

  /**
   * Sets the description of the resulting metric.
   *
   * @param description metric description or {@code null} if the matched instrument description
   *     should be used.
   */
  public ViewBuilder setDescription(String description) {
    this.description = description;
    return this;
  }

  /**
   * Sets {@link Aggregation}.
   *
   * @param aggregation aggregation to use.
   */
  public ViewBuilder setAggregation(Aggregation aggregation) {
    Objects.requireNonNull(aggregation, "aggregation");
    if (!(aggregation instanceof AggregatorFactory)) {
      throw new IllegalArgumentException(
          "Custom Aggregation implementations are currently not supported. "
              + "Use one of the standard implementations returned by the static factories in the Aggregation class.");
    }
    this.explicitAggregation = aggregation;
    return this;
  }

  /**
   * Sets a filter which retains attribute keys included in {@code keysToRetain}.
   *
   * <p>Note: Attributes dropped by this filter may still appear on recorded exemplars. If you need
   * to remove sensitive data from exemplars, you must disable exemplars entirely (e.g., using
   * {@link SdkMeterProviderBuilder#setExemplarFilter(ExemplarFilter)} with {@link
   * ExemplarFilter#alwaysOff()}), filter them using a delegating exporter, or filter them in the
   * OpenTelemetry Collector.
   *
   * @since 1.30.0
   */
  public ViewBuilder setAttributeFilter(Set<String> keysToRetain) {
    Objects.requireNonNull(keysToRetain, "keysToRetain");
    if (keysToRetain.isEmpty()) {
      // include/exclude predicate requires to include or exclude at least one
      // thus an empty list of keys is effectively equivalent to ignore all of them
      return setAttributeFilter(
          IncludeExcludePredicate.createPatternMatching(null, Collections.singletonList("*")));
    }
    return setAttributeFilter(IncludeExcludePredicate.createExactMatching(keysToRetain, null));
  }

  /**
   * Sets a filter for attributes keys.
   *
   * <p>Only attribute keys that pass the supplied {@link Predicate} will be included in the output.
   *
   * <p>Note: Attributes dropped by this filter may still appear on recorded exemplars. If you need
   * to remove sensitive data from exemplars, you must disable exemplars entirely (e.g., using
   * {@link SdkMeterProviderBuilder#setExemplarFilter(ExemplarFilter)} with {@link
   * ExemplarFilter#alwaysOff()}), filter them using a delegating exporter, or filter them in the
   * OpenTelemetry Collector.
   *
   * @param keyFilter filter for attribute keys to include.
   */
  public ViewBuilder setAttributeFilter(Predicate<String> keyFilter) {
    Objects.requireNonNull(keyFilter, "keyFilter");
    this.explicitAttributeFilter = keyFilter;
    return this;
  }

  /**
   * Set the cardinality limit.
   *
   * <p>Read {@link MemoryMode} to understand the memory usage behavior of reaching cardinality
   * limit.
   *
   * @param cardinalityLimit the maximum number of series for a metric
   * @since 1.44.0
   */
  public ViewBuilder setCardinalityLimit(int cardinalityLimit) {
    if (cardinalityLimit <= 0) {
      throw new IllegalArgumentException("cardinalityLimit must be > 0");
    }
    this.explicitCardinalityLimit = cardinalityLimit;
    return this;
  }

  /**
   * Sets whether the metric stream from the view is produced.
   *
   * <p>This method is experimental so not public. You may reflectively call it using {@link
   * SdkMeterProviderUtil#setEnabled(ViewBuilder, boolean)}.
   *
   * @param enabled whether the metric stream from the view is produced
   */
  ViewBuilder setEnabled(boolean enabled) {
    this.enabled = enabled;
    return this;
  }

  /** Returns a {@link View} with the configuration of this builder. */
  public View build() {
    int explicitFlags = 0;
    Aggregation aggregation;
    if (explicitAggregation != null) {
      aggregation = explicitAggregation;
      explicitFlags |= View.EXPLICIT_AGGREGATION;
    } else {
      aggregation = Aggregation.defaultAggregation();
    }
    Predicate<String> attributeFilter;
    if (explicitAttributeFilter != null) {
      attributeFilter = explicitAttributeFilter;
      explicitFlags |= View.EXPLICIT_ATTRIBUTE_FILTER;
    } else {
      attributeFilter = StringPredicates.ALL;
    }
    int cardinalityLimit;
    if (explicitCardinalityLimit != null) {
      cardinalityLimit = explicitCardinalityLimit;
      explicitFlags |= View.EXPLICIT_CARDINALITY_LIMIT;
    } else {
      cardinalityLimit = MetricStorage.DEFAULT_MAX_CARDINALITY;
    }
    // TODO(jack-berg): Before stabilizing enabled, decide whether to reject views that explicitly
    // configure both enabled=false and an aggregation.
    return View.create(
        name, description, aggregation, attributeFilter, cardinalityLimit, enabled, explicitFlags);
  }
}
