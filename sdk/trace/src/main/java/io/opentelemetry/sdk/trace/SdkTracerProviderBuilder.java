/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.trace;

import static java.util.Objects.requireNonNull;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.sdk.common.Clock;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.common.internal.ExceptionAttributeResolver;
import io.opentelemetry.sdk.common.internal.ScopeConfigurator;
import io.opentelemetry.sdk.common.internal.ScopeConfiguratorBuilder;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.resources.internal.SdkResourceProvider;
import io.opentelemetry.sdk.trace.internal.SdkTracerProviderUtil;
import io.opentelemetry.sdk.trace.internal.TracerConfig;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.annotation.Nullable;

/** Builder of {@link SdkTracerProvider}. */
public final class SdkTracerProviderBuilder {
  private static final Sampler DEFAULT_SAMPLER = Sampler.parentBased(Sampler.alwaysOn());

  private enum ResourceSource {
    UNSET,
    DEFAULT_PROVIDER,
    EXPLICIT_RESOURCE,
    EXPLICIT_PROVIDER
  }

  private final List<SpanProcessor> spanProcessors = new ArrayList<>();

  private Clock clock = Clock.getDefault();
  private IdGenerator idsGenerator = IdGenerator.random();
  private Resource resource = Resource.getDefault();
  @Nullable private SdkResourceProvider resourceProvider;
  private ResourceSource resourceSource = ResourceSource.UNSET;
  private Supplier<SpanLimits> spanLimitsSupplier = SpanLimits::getDefault;
  private Sampler sampler = DEFAULT_SAMPLER;
  private ScopeConfiguratorBuilder<TracerConfig> tracerConfiguratorBuilder =
      TracerConfig.configuratorBuilder();
  private ExceptionAttributeResolver exceptionAttributeResolver =
      ExceptionAttributeResolver.getDefault();
  private Supplier<MeterProvider> meterProvider = MeterProvider::noop;

  @Nullable
  private BiPredicate<InstrumentationScopeInfo, AttributeKey<?>> contextScopedAttributesFilter;

  /**
   * Assign a {@link Clock}. {@link Clock} will be used each time a {@link Span} is started, ended
   * or any event is recorded.
   *
   * <p>The {@code clock} must be thread-safe and return immediately (no remote calls, as contention
   * free as possible).
   *
   * @param clock The clock to use for all temporal needs.
   * @return this
   */
  public SdkTracerProviderBuilder setClock(Clock clock) {
    requireNonNull(clock, "clock");
    this.clock = clock;
    return this;
  }

  /**
   * Assign an {@link IdGenerator}. {@link IdGenerator} will be used each time a {@link Span} is
   * started.
   *
   * <p>The {@code idGenerator} must be thread-safe and return immediately (no remote calls, as
   * contention free as possible).
   *
   * @param idGenerator A generator for trace and span ids.
   * @return this
   */
  public SdkTracerProviderBuilder setIdGenerator(IdGenerator idGenerator) {
    requireNonNull(idGenerator, "idGenerator");
    this.idsGenerator = idGenerator;
    return this;
  }

  /**
   * Assign a {@link Resource} to be attached to all Spans created by Tracers.
   *
   * @param resource A Resource implementation.
   * @return this
   * @throws IllegalStateException if {@link #setSdkResourceProvider(SdkResourceProvider)} was
   *     already called
   */
  public SdkTracerProviderBuilder setResource(Resource resource) {
    requireNonNull(resource, "resource");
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
  public SdkTracerProviderBuilder addResource(Resource resource) {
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
   * spans.
   *
   * <p>Mutually exclusive with {@link #setResource(Resource)} and {@link #addResource(Resource)}.
   * The conflicting setter throws {@link IllegalStateException} if both are configured.
   *
   * <p>This method is experimental so not public. You may reflectively call it using {@link
   * SdkTracerProviderUtil#setSdkResourceProvider(SdkTracerProviderBuilder, SdkResourceProvider)}.
   */
  SdkTracerProviderBuilder setSdkResourceProvider(SdkResourceProvider resourceProvider) {
    requireNonNull(resourceProvider, "resourceProvider");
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
   * SdkTracerProviderUtil#setDefaultSdkResourceProvider(SdkTracerProviderBuilder,
   * SdkResourceProvider)}.
   */
  SdkTracerProviderBuilder setDefaultSdkResourceProvider(SdkResourceProvider resourceProvider) {
    requireNonNull(resourceProvider, "resourceProvider");
    if (resourceSource == ResourceSource.UNSET
        || resourceSource == ResourceSource.DEFAULT_PROVIDER) {
      this.resourceProvider = resourceProvider;
      this.resourceSource = ResourceSource.DEFAULT_PROVIDER;
    }
    return this;
  }

  /**
   * Assign an initial {@link SpanLimits} that should be used with this SDK.
   *
   * <p>This method is equivalent to calling {@link #setSpanLimits(Supplier)} like this {@code
   * #setSpanLimits(() -> spanLimits)}.
   *
   * @param spanLimits the limits that will be used for every {@link Span}.
   * @return this
   */
  public SdkTracerProviderBuilder setSpanLimits(SpanLimits spanLimits) {
    requireNonNull(spanLimits, "spanLimits");
    this.spanLimitsSupplier = () -> spanLimits;
    return this;
  }

  /**
   * Assign a {@link Supplier} of {@link SpanLimits}. {@link SpanLimits} will be retrieved each time
   * a {@link Span} is started.
   *
   * <p>The {@code spanLimitsSupplier} must be thread-safe and return immediately (no remote calls,
   * as contention free as possible).
   *
   * @param spanLimitsSupplier the supplier that will be used to retrieve the {@link SpanLimits} for
   *     every {@link Span}.
   * @return this
   */
  public SdkTracerProviderBuilder setSpanLimits(Supplier<SpanLimits> spanLimitsSupplier) {
    requireNonNull(spanLimitsSupplier, "spanLimitsSupplier");
    this.spanLimitsSupplier = spanLimitsSupplier;
    return this;
  }

  /**
   * Assign a {@link Sampler} to use for sampling traces. {@link Sampler} will be called each time a
   * {@link Span} is started.
   *
   * <p>The {@code sampler} must be thread-safe and return immediately (no remote calls, as
   * contention free as possible).
   *
   * @param sampler the {@link Sampler} to use for sampling traces.
   * @return this
   */
  public SdkTracerProviderBuilder setSampler(Sampler sampler) {
    requireNonNull(sampler, "sampler");
    this.sampler = sampler;
    return this;
  }

  /**
   * Add a SpanProcessor to the span pipeline that will be built. {@link SpanProcessor} will be
   * called each time a {@link Span} is started or ended.
   *
   * <p>The {@code spanProcessor} must be thread-safe and return immediately (no remote calls, as
   * contention free as possible).
   *
   * @param spanProcessor the processor to be added to the processing pipeline.
   * @return this
   */
  public SdkTracerProviderBuilder addSpanProcessor(SpanProcessor spanProcessor) {
    requireNonNull(spanProcessor, "spanProcessor");
    spanProcessors.add(spanProcessor);
    return this;
  }

  /**
   * Add a SpanProcessor to the beginning of the span pipeline that will be built. {@link
   * SpanProcessor} will be called each time a {@link Span} is started or ended.
   *
   * <p>The {@code spanProcessor} must be thread-safe and return immediately (no remote calls, as
   * contention free as possible).
   *
   * @param spanProcessor the processor to be added to the beginning of the span pipeline.
   * @return this
   * @since 1.50.0
   */
  public SdkTracerProviderBuilder addSpanProcessorFirst(SpanProcessor spanProcessor) {
    requireNonNull(spanProcessor, "spanProcessor");
    spanProcessors.add(0, spanProcessor);
    return this;
  }

  /**
   * Set the tracer configurator, which computes {@link TracerConfig} for each {@link
   * InstrumentationScopeInfo}.
   *
   * <p>This method is experimental so not public. You may reflectively call it using {@link
   * SdkTracerProviderUtil#setTracerConfigurator(SdkTracerProviderBuilder, ScopeConfigurator)}.
   *
   * <p>Overrides any matchers added via {@link #addTracerConfiguratorCondition(Predicate,
   * TracerConfig)}.
   *
   * @see TracerConfig#configuratorBuilder()
   */
  SdkTracerProviderBuilder setTracerConfigurator(
      ScopeConfigurator<TracerConfig> tracerConfigurator) {
    this.tracerConfiguratorBuilder = tracerConfigurator.toBuilder();
    return this;
  }

  /**
   * Adds a condition to the tracer configurator, which computes {@link TracerConfig} for each
   * {@link InstrumentationScopeInfo}.
   *
   * <p>This method is experimental so not public. You may reflectively call it using {@link
   * SdkTracerProviderUtil#addTracerConfiguratorCondition(SdkTracerProviderBuilder, Predicate,
   * TracerConfig)}.
   *
   * <p>Applies after any previously added conditions.
   *
   * <p>If {@link #setTracerConfigurator(ScopeConfigurator)} was previously called, this condition
   * will only be applied if the {@link ScopeConfigurator#apply(Object)} returns null for the
   * matched {@link InstrumentationScopeInfo}(s).
   *
   * @see ScopeConfiguratorBuilder#nameEquals(String)
   * @see ScopeConfiguratorBuilder#nameMatchesGlob(String)
   */
  SdkTracerProviderBuilder addTracerConfiguratorCondition(
      Predicate<InstrumentationScopeInfo> scopeMatcher, TracerConfig tracerConfig) {
    this.tracerConfiguratorBuilder.addCondition(scopeMatcher, tracerConfig);
    return this;
  }

  /**
   * Sets the exception attribute resolver, which resolves {@code exception.*} attributes when
   * {@link Span#recordException(Throwable)} is called.
   *
   * <p>This method is experimental so not public. You may reflectively call it using {@link
   * SdkTracerProviderUtil#setExceptionAttributeResolver(SdkTracerProviderBuilder,
   * ExceptionAttributeResolver)}.
   */
  SdkTracerProviderBuilder setExceptionAttributeResolver(
      ExceptionAttributeResolver exceptionAttributeResolver) {
    requireNonNull(exceptionAttributeResolver, "exceptionAttributeResolver");
    this.exceptionAttributeResolver = exceptionAttributeResolver;
    return this;
  }

  /**
   * Sets the {@link MeterProvider} to use to generate <a
   * href="https://opentelemetry.io/docs/specs/semconv/otel/sdk-metrics/#span-metrics">SDK Span
   * Metrics</a>.
   *
   * @since 1.58.0
   */
  public SdkTracerProviderBuilder setMeterProvider(Supplier<MeterProvider> meterProvider) {
    requireNonNull(meterProvider, "meterProvider");
    this.meterProvider = meterProvider;
    return this;
  }

  /**
   * Sets the filter predicate to determine which context-scoped attributes are inherited by spans.
   *
   * <p>This method is experimental so not public. You may reflectively call it using {@link
   * SdkTracerProviderUtil#setContextScopedAttributesFilter(SdkTracerProviderBuilder, BiPredicate)}.
   */
  SdkTracerProviderBuilder setContextScopedAttributesFilter(
      @Nullable
          BiPredicate<InstrumentationScopeInfo, AttributeKey<?>> contextScopedAttributesFilter) {
    this.contextScopedAttributesFilter = contextScopedAttributesFilter;
    return this;
  }

  /**
   * Create a new {@link SdkTracerProvider} instance with the configuration.
   *
   * @return The instance.
   */
  public SdkTracerProvider build() {
    SdkResourceProvider effectiveSdkResourceProvider =
        resourceProvider != null ? resourceProvider : SdkResourceProvider.create(resource);
    return new SdkTracerProvider(
        clock,
        idsGenerator,
        effectiveSdkResourceProvider,
        spanLimitsSupplier,
        sampler,
        spanProcessors,
        tracerConfiguratorBuilder.build(),
        exceptionAttributeResolver,
        meterProvider,
        contextScopedAttributesFilter);
  }

  SdkTracerProviderBuilder() {}
}
