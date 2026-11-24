/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.logs;

import static java.util.Objects.requireNonNull;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.logs.LogRecordBuilder;
import io.opentelemetry.api.logs.Logger;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.Clock;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.common.internal.ExceptionAttributeResolver;
import io.opentelemetry.sdk.common.internal.ScopeConfigurator;
import io.opentelemetry.sdk.common.internal.ScopeConfiguratorBuilder;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.logs.internal.LoggerConfig;
import io.opentelemetry.sdk.logs.internal.SdkLoggerProviderUtil;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.resources.internal.SdkResourceProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.annotation.Nullable;

/**
 * Builder class for {@link SdkLoggerProvider} instances.
 *
 * @since 1.27.0
 */
public final class SdkLoggerProviderBuilder {

  private enum ResourceSource {
    UNSET,
    DEFAULT_PROVIDER,
    EXPLICIT_RESOURCE,
    EXPLICIT_PROVIDER
  }

  private final List<LogRecordProcessor> logRecordProcessors = new ArrayList<>();
  private Resource resource = Resource.getDefault();
  @Nullable private SdkResourceProvider resourceProvider;
  private ResourceSource resourceSource = ResourceSource.UNSET;
  private Supplier<LogLimits> logLimitsSupplier = LogLimits::getDefault;
  private Clock clock = Clock.getDefault();
  private ScopeConfiguratorBuilder<LoggerConfig> loggerConfiguratorBuilder =
      LoggerConfig.configuratorBuilder();
  private ExceptionAttributeResolver exceptionAttributeResolver =
      ExceptionAttributeResolver.getDefault();
  private Supplier<MeterProvider> meterProvider = MeterProvider::noop;

  @Nullable
  private BiPredicate<InstrumentationScopeInfo, AttributeKey<?>> contextScopedAttributesFilter;

  SdkLoggerProviderBuilder() {}

  /**
   * Assign a {@link Resource} to be attached to all {@link LogRecordData} created by {@link
   * Logger}s obtained from the {@link SdkLoggerProvider}.
   *
   * @param resource the resource
   * @return this
   * @throws IllegalStateException if {@link #setSdkResourceProvider(SdkResourceProvider)} was
   *     already called
   */
  public SdkLoggerProviderBuilder setResource(Resource resource) {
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
  public SdkLoggerProviderBuilder addResource(Resource resource) {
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
   * Sets the {@link SdkResourceProvider} used to resolve the {@link Resource} attached to all log
   * records.
   *
   * <p>Mutually exclusive with {@link #setResource(Resource)} and {@link #addResource(Resource)}.
   * The conflicting setter throws {@link IllegalStateException} if both are configured.
   *
   * <p>This method is experimental so not public. You may reflectively call it using {@link
   * SdkLoggerProviderUtil#setSdkResourceProvider(SdkLoggerProviderBuilder, SdkResourceProvider)}.
   */
  SdkLoggerProviderBuilder setSdkResourceProvider(SdkResourceProvider resourceProvider) {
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
   * SdkLoggerProviderUtil#setDefaultSdkResourceProvider(SdkLoggerProviderBuilder,
   * SdkResourceProvider)}.
   */
  SdkLoggerProviderBuilder setDefaultSdkResourceProvider(SdkResourceProvider resourceProvider) {
    requireNonNull(resourceProvider, "resourceProvider");
    if (resourceSource == ResourceSource.UNSET
        || resourceSource == ResourceSource.DEFAULT_PROVIDER) {
      this.resourceProvider = resourceProvider;
      this.resourceSource = ResourceSource.DEFAULT_PROVIDER;
    }
    return this;
  }

  /**
   * Assign a {@link Supplier} of {@link LogLimits}. {@link LogLimits} will be retrieved each time a
   * {@link Logger#logRecordBuilder()} is called.
   *
   * <p>The {@code logLimitsSupplier} must be thread-safe and return immediately (no remote calls,
   * as contention free as possible).
   *
   * @param logLimitsSupplier the supplier that will be used to retrieve the {@link LogLimits} for
   *     every {@link LogRecordBuilder}.
   * @return this
   */
  public SdkLoggerProviderBuilder setLogLimits(Supplier<LogLimits> logLimitsSupplier) {
    requireNonNull(logLimitsSupplier, "logLimitsSupplier");
    this.logLimitsSupplier = logLimitsSupplier;
    return this;
  }

  /**
   * Add a log processor. {@link LogRecordProcessor#onEmit(Context, ReadWriteLogRecord)} will be
   * called each time a log is emitted by {@link Logger} instances obtained from the {@link
   * SdkLoggerProvider}.
   *
   * @param processor the log processor
   * @return this
   */
  public SdkLoggerProviderBuilder addLogRecordProcessor(LogRecordProcessor processor) {
    requireNonNull(processor, "processor");
    logRecordProcessors.add(processor);
    return this;
  }

  /**
   * Add a log processor as first. {@link LogRecordProcessor#onEmit(Context, ReadWriteLogRecord)}
   * will be called each time a log is emitted by {@link Logger} instances obtained from the {@link
   * SdkLoggerProvider}.
   *
   * <p>Compared to {@link SdkLoggerProviderBuilder#addLogRecordProcessor(LogRecordProcessor)}, this
   * method adds the processor to the beginning of the processor pipeline. So the {@code processor}
   * given will be executed before than the other processors already added.
   *
   * @param processor the log processor
   * @return this
   * @since 1.50.0
   */
  public SdkLoggerProviderBuilder addLogRecordProcessorFirst(LogRecordProcessor processor) {
    requireNonNull(processor, "processor");
    logRecordProcessors.add(0, processor);
    return this;
  }

  /**
   * Assign a {@link Clock}.
   *
   * @param clock The clock to use for all temporal needs.
   * @return this
   */
  public SdkLoggerProviderBuilder setClock(Clock clock) {
    requireNonNull(clock, "clock");
    this.clock = clock;
    return this;
  }

  /**
   * Set the logger configurator, which computes {@link LoggerConfig} for each {@link
   * InstrumentationScopeInfo}.
   *
   * <p>This method is experimental so not public. You may reflectively call it using {@link
   * SdkLoggerProviderUtil#setLoggerConfigurator(SdkLoggerProviderBuilder, ScopeConfigurator)}.
   *
   * <p>Overrides any matchers added via {@link #addLoggerConfiguratorCondition(Predicate,
   * LoggerConfig)}.
   *
   * @see LoggerConfig#configuratorBuilder()
   */
  SdkLoggerProviderBuilder setLoggerConfigurator(
      ScopeConfigurator<LoggerConfig> loggerConfigurator) {
    this.loggerConfiguratorBuilder = loggerConfigurator.toBuilder();
    return this;
  }

  /**
   * Adds a condition to the logger configurator, which computes {@link LoggerConfig} for each
   * {@link InstrumentationScopeInfo}.
   *
   * <p>This method is experimental so not public. You may reflectively call it using {@link
   * SdkLoggerProviderUtil#addLoggerConfiguratorCondition(SdkLoggerProviderBuilder, Predicate,
   * LoggerConfig)}.
   *
   * <p>Applies after any previously added conditions.
   *
   * <p>If {@link #setLoggerConfigurator(ScopeConfigurator)} was previously called, this condition
   * will only be applied if the {@link ScopeConfigurator#apply(Object)} returns null for the
   * matched {@link InstrumentationScopeInfo}(s).
   *
   * @see ScopeConfiguratorBuilder#nameEquals(String)
   * @see ScopeConfiguratorBuilder#nameMatchesGlob(String)
   */
  SdkLoggerProviderBuilder addLoggerConfiguratorCondition(
      Predicate<InstrumentationScopeInfo> scopeMatcher, LoggerConfig loggerConfig) {
    this.loggerConfiguratorBuilder.addCondition(scopeMatcher, loggerConfig);
    return this;
  }

  /**
   * Set the exception attribute resolver, which resolves {@code exception.*} attributes an
   * exception is set on a log.
   *
   * <p>This method is experimental so not public. You may reflectively call it using {@link
   * SdkLoggerProviderUtil#setExceptionAttributeResolver(SdkLoggerProviderBuilder,
   * ExceptionAttributeResolver)}.
   */
  SdkLoggerProviderBuilder setExceptionAttributeResolver(
      ExceptionAttributeResolver exceptionAttributeResolver) {
    requireNonNull(exceptionAttributeResolver, "exceptionAttributeResolver");
    this.exceptionAttributeResolver = exceptionAttributeResolver;
    return this;
  }

  /**
   * Sets the {@link MeterProvider} to use to generate <a
   * href="https://opentelemetry.io/docs/specs/semconv/otel/sdk-metrics/#log-metrics">SDK Log
   * Metrics</a>.
   *
   * @since 1.58.0
   */
  public SdkLoggerProviderBuilder setMeterProvider(Supplier<MeterProvider> meterProvider) {
    requireNonNull(meterProvider, "meterProvider");
    this.meterProvider = meterProvider;
    return this;
  }

  /**
   * Sets the filter predicate to determine which context-scoped attributes are inherited by log
   * records.
   *
   * <p>This method is experimental so not public. You may reflectively call it using {@link
   * SdkLoggerProviderUtil#setContextScopedAttributesFilter(SdkLoggerProviderBuilder, BiPredicate)}.
   */
  SdkLoggerProviderBuilder setContextScopedAttributesFilter(
      @Nullable
          BiPredicate<InstrumentationScopeInfo, AttributeKey<?>> contextScopedAttributesFilter) {
    this.contextScopedAttributesFilter = contextScopedAttributesFilter;
    return this;
  }

  /**
   * Create a {@link SdkLoggerProvider} instance.
   *
   * @return an instance configured with the provided options
   */
  public SdkLoggerProvider build() {
    SdkResourceProvider effectiveSdkResourceProvider =
        resourceProvider != null ? resourceProvider : SdkResourceProvider.create(resource);
    return new SdkLoggerProvider(
        effectiveSdkResourceProvider,
        logLimitsSupplier,
        logRecordProcessors,
        clock,
        loggerConfiguratorBuilder.build(),
        exceptionAttributeResolver,
        meterProvider,
        contextScopedAttributesFilter);
  }
}
