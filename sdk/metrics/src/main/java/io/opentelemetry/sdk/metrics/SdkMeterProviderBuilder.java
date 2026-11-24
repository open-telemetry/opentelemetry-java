/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.common.Clock;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.common.internal.ScopeConfigurator;
import io.opentelemetry.sdk.common.internal.ScopeConfiguratorBuilder;
import io.opentelemetry.sdk.metrics.export.CardinalityLimitSelector;
import io.opentelemetry.sdk.metrics.export.MetricProducer;
import io.opentelemetry.sdk.metrics.export.MetricReader;
import io.opentelemetry.sdk.metrics.internal.MeterConfig;
import io.opentelemetry.sdk.metrics.internal.SdkMeterProviderUtil;
import io.opentelemetry.sdk.metrics.internal.debug.SourceInfo;
import io.opentelemetry.sdk.metrics.internal.exemplar.ExemplarFilterInternal;
import io.opentelemetry.sdk.metrics.internal.view.AttributesFilters;
import io.opentelemetry.sdk.metrics.internal.view.RegisteredView;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.resources.internal.SdkResourceProvider;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import javax.annotation.Nullable;

/**
 * Builder class for the {@link SdkMeterProvider}.
 *
 * @since 1.14.0
 */
public final class SdkMeterProviderBuilder {

  /**
   * By default, the exemplar filter is set to sample with traces.
   *
   * @see #setExemplarFilter(ExemplarFilter)
   */
  private static final ExemplarFilterInternal DEFAULT_EXEMPLAR_FILTER =
      ExemplarFilterInternal.asExemplarFilterInternal(ExemplarFilter.traceBased());

  private enum ResourceSource {
    UNSET,
    DEFAULT_PROVIDER,
    EXPLICIT_RESOURCE,
    EXPLICIT_PROVIDER
  }

  private Clock clock = Clock.getDefault();
  private Resource resource = Resource.getDefault();
  @Nullable private SdkResourceProvider resourceProvider;
  private ResourceSource resourceSource = ResourceSource.UNSET;
  private final IdentityHashMap<MetricReader, CardinalityLimitSelector> metricReaders =
      new IdentityHashMap<>();
  private final List<MetricProducer> metricProducers = new ArrayList<>();
  private final List<RegisteredView> registeredViews = new ArrayList<>();
  private ExemplarFilterInternal exemplarFilter = DEFAULT_EXEMPLAR_FILTER;
  private ScopeConfiguratorBuilder<MeterConfig> meterConfiguratorBuilder =
      MeterConfig.configuratorBuilder();

  @Nullable
  private BiPredicate<InstrumentationScopeInfo, AttributeKey<?>> contextScopedAttributesFilter;

  SdkMeterProviderBuilder() {}

  /**
   * Assign a {@link Clock}.
   *
   * @param clock The clock to use for all temporal needs.
   */
  public SdkMeterProviderBuilder setClock(Clock clock) {
    Objects.requireNonNull(clock, "clock");
    this.clock = clock;
    return this;
  }

  /**
   * Assign a {@link Resource} to be attached to all metrics.
   *
   * @throws IllegalStateException if {@link #setSdkResourceProvider(SdkResourceProvider)} was
   *     already called
   */
  public SdkMeterProviderBuilder setResource(Resource resource) {
    Objects.requireNonNull(resource, "resource");
    if (resourceSource == ResourceSource.EXPLICIT_PROVIDER) {
      throw new IllegalStateException(
          "Cannot call setResource after setSdkResourceProvider has been called.");
    }
    this.resource = resource;
    this.resourceProvider = null;
    this.resourceSource = ResourceSource.EXPLICIT_RESOURCE;
    return this;
  }

  /**
   * Merge a {@link Resource} with the current.
   *
   * @param resource {@link Resource} to merge with current.
   * @throws IllegalStateException if {@link #setSdkResourceProvider(SdkResourceProvider)} was
   *     already called
   * @since 1.29.0
   */
  public SdkMeterProviderBuilder addResource(Resource resource) {
    Objects.requireNonNull(resource, "resource");
    if (resourceSource == ResourceSource.EXPLICIT_PROVIDER) {
      throw new IllegalStateException(
          "Cannot call addResource after setSdkResourceProvider has been called.");
    }
    Resource current = resourceProvider != null ? resourceProvider.getResource() : this.resource;
    this.resource = current.merge(resource);
    this.resourceProvider = null;
    this.resourceSource = ResourceSource.EXPLICIT_RESOURCE;
    return this;
  }

  /**
   * Sets the {@link SdkResourceProvider} used to resolve the {@link Resource} attached to all
   * metrics.
   *
   * <p>Mutually exclusive with {@link #setResource(Resource)} and {@link #addResource(Resource)}.
   * The conflicting setter throws {@link IllegalStateException} if both are configured.
   *
   * <p>This method is experimental so not public. You may reflectively call it using {@link
   * SdkMeterProviderUtil#setSdkResourceProvider(SdkMeterProviderBuilder, SdkResourceProvider)}.
   */
  SdkMeterProviderBuilder setSdkResourceProvider(SdkResourceProvider resourceProvider) {
    Objects.requireNonNull(resourceProvider, "resourceProvider");
    if (resourceSource == ResourceSource.EXPLICIT_RESOURCE) {
      throw new IllegalStateException(
          "Cannot call setSdkResourceProvider after setResource or addResource has been called.");
    }
    this.resourceProvider = resourceProvider;
    this.resourceSource = ResourceSource.EXPLICIT_PROVIDER;
    return this;
  }

  /**
   * Sets the default {@link SdkResourceProvider} used if neither a {@link Resource} nor an {@link
   * SdkResourceProvider} was explicitly configured.
   *
   * <p>Unlike {@link #setSdkResourceProvider(SdkResourceProvider)}, this does not prevent
   * subsequent calls to {@link #setResource(Resource)} or {@link #addResource(Resource)} from
   * overriding or merging with this provider's resource, and is a no-op if a resource or provider
   * has already been explicitly set.
   *
   * <p>This method is experimental so not public. You may reflectively call it using {@link
   * SdkMeterProviderUtil#setDefaultSdkResourceProvider(SdkMeterProviderBuilder,
   * SdkResourceProvider)}.
   */
  SdkMeterProviderBuilder setDefaultSdkResourceProvider(SdkResourceProvider resourceProvider) {
    Objects.requireNonNull(resourceProvider, "resourceProvider");
    if (resourceSource == ResourceSource.UNSET
        || resourceSource == ResourceSource.DEFAULT_PROVIDER) {
      this.resourceProvider = resourceProvider;
      this.resourceSource = ResourceSource.DEFAULT_PROVIDER;
    }
    return this;
  }

  /**
   * Set the {@link ExemplarFilter} used for all instruments from all meters.
   *
   * @since 1.56.0
   */
  public SdkMeterProviderBuilder setExemplarFilter(ExemplarFilter filter) {
    this.exemplarFilter = ExemplarFilterInternal.asExemplarFilterInternal(filter);
    return this;
  }

  /**
   * Register a {@link View}.
   *
   * <p>The {@code view} influences how instruments which match the {@code selector} are aggregated
   * and exported.
   *
   * <p>For example, the following code registers a view which changes all histogram instruments to
   * aggregate with bucket boundaries different from the default:
   *
   * <pre>{@code
   * // create a SdkMeterProviderBuilder
   * SdkMeterProviderBuilder meterProviderBuilder = SdkMeterProvider.builder();
   *
   * // register the view with the SdkMeterProviderBuilder
   * meterProviderBuilder.registerView(
   *   InstrumentSelector.builder()
   *       .setType(InstrumentType.HISTOGRAM)
   *       .build(),
   *   View.builder()
   *       .setAggregation(
   *           Aggregation.explicitBucketHistogram(Arrays.asList(10d, 20d, 30d, 40d, 50d)))
   *       .build());
   * }</pre>
   */
  public SdkMeterProviderBuilder registerView(InstrumentSelector selector, View view) {
    Objects.requireNonNull(selector, "selector");
    Objects.requireNonNull(view, "view");
    registeredViews.add(
        RegisteredView.create(
            selector,
            view,
            AttributesFilters.byKeyName(view.getAttributeFilter()),
            view.getCardinalityLimit(),
            SourceInfo.fromCurrentStack(),
            view.getEnabled()));
    return this;
  }

  /** Registers a {@link MetricReader}. */
  public SdkMeterProviderBuilder registerMetricReader(MetricReader reader) {
    metricReaders.put(reader, CardinalityLimitSelector.defaultCardinalityLimitSelector());
    return this;
  }

  /**
   * Registers a {@link MetricReader} with a {@link CardinalityLimitSelector}.
   *
   * <p>If {@link #registerMetricReader(MetricReader)} is used, the {@link
   * CardinalityLimitSelector#defaultCardinalityLimitSelector()} is used.
   *
   * @since 1.44.0
   */
  public SdkMeterProviderBuilder registerMetricReader(
      MetricReader reader, CardinalityLimitSelector cardinalityLimitSelector) {
    metricReaders.put(reader, cardinalityLimitSelector);
    return this;
  }

  /**
   * Registers a {@link MetricProducer}.
   *
   * @since 1.31.0
   */
  public SdkMeterProviderBuilder registerMetricProducer(MetricProducer metricProducer) {
    metricProducers.add(metricProducer);
    return this;
  }

  /**
   * Set the meter configurator, which computes {@link MeterConfig} for each {@link
   * InstrumentationScopeInfo}.
   *
   * <p>This method is experimental so not public. You may reflectively call it using {@link
   * SdkMeterProviderUtil#setMeterConfigurator(SdkMeterProviderBuilder, ScopeConfigurator)}.
   *
   * <p>Overrides any matchers added via {@link #addMeterConfiguratorCondition(Predicate,
   * MeterConfig)}.
   *
   * @see MeterConfig#configuratorBuilder()
   */
  SdkMeterProviderBuilder setMeterConfigurator(ScopeConfigurator<MeterConfig> meterConfigurator) {
    this.meterConfiguratorBuilder = meterConfigurator.toBuilder();
    return this;
  }

  /**
   * Adds a condition to the meter configurator, which computes {@link MeterConfig} for each {@link
   * InstrumentationScopeInfo}.
   *
   * <p>This method is experimental so not public. You may reflectively call it using {@link
   * SdkMeterProviderUtil#addMeterConfiguratorCondition(SdkMeterProviderBuilder, Predicate,
   * MeterConfig)}.
   *
   * <p>Applies after any previously added conditions.
   *
   * <p>If {@link #setMeterConfigurator(ScopeConfigurator)} was previously called, this condition
   * will only be applied if the {@link ScopeConfigurator#apply(Object)} returns null for the
   * matched {@link InstrumentationScopeInfo}(s).
   *
   * @see ScopeConfiguratorBuilder#nameEquals(String)
   * @see ScopeConfiguratorBuilder#nameMatchesGlob(String)
   */
  SdkMeterProviderBuilder addMeterConfiguratorCondition(
      Predicate<InstrumentationScopeInfo> scopeMatcher, MeterConfig meterConfig) {
    this.meterConfiguratorBuilder.addCondition(scopeMatcher, meterConfig);
    return this;
  }

  /**
   * Sets the filter predicate to determine which context-scoped attributes are inherited by
   * synchronous metric measurements.
   *
   * <p>Note: Bound instruments (e.g. {@code BoundLongCounter}) do not inherit context-scoped
   * attributes because their attributes are pre-resolved at {@code bind()} time and bound recording
   * operations do not receive or evaluate Context.
   *
   * <p>This method is experimental so not public. You may reflectively call it using {@link
   * SdkMeterProviderUtil#setContextScopedAttributesFilter(SdkMeterProviderBuilder, BiPredicate)}.
   */
  SdkMeterProviderBuilder setContextScopedAttributesFilter(
      @Nullable
          BiPredicate<InstrumentationScopeInfo, AttributeKey<?>> contextScopedAttributesFilter) {
    this.contextScopedAttributesFilter = contextScopedAttributesFilter;
    return this;
  }

  /** Returns an {@link SdkMeterProvider} built with the configuration of this builder. */
  public SdkMeterProvider build() {
    SdkResourceProvider effectiveSdkResourceProvider =
        resourceProvider != null ? resourceProvider : SdkResourceProvider.create(resource);
    return new SdkMeterProvider(
        registeredViews,
        metricReaders,
        metricProducers,
        clock,
        effectiveSdkResourceProvider,
        exemplarFilter,
        meterConfiguratorBuilder.build(),
        contextScopedAttributesFilter);
  }
}
