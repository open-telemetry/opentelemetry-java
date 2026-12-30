/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure;

import static java.util.Objects.requireNonNull;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.common.ComponentLoader;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.context.propagation.TextMapPropagator;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.OpenTelemetrySdkBuilder;
import io.opentelemetry.sdk.autoconfigure.internal.SpiHelper;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizerProvider;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigurationException;
import io.opentelemetry.sdk.autoconfigure.spi.internal.AutoConfigureListener;
import io.opentelemetry.sdk.autoconfigure.spi.internal.DefaultConfigProperties;
import io.opentelemetry.sdk.autoconfigure.spi.traces.SdkTracerProviderConfigurer;
import io.opentelemetry.sdk.internal.OpenTelemetrySdkBuilderUtil;
import io.opentelemetry.sdk.logs.LogRecordProcessor;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.SdkLoggerProviderBuilder;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.SdkMeterProviderBuilder;
import io.opentelemetry.sdk.metrics.export.MetricExporter;
import io.opentelemetry.sdk.metrics.export.MetricReader;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.resources.internal.SdkResourceProvider;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SdkTracerProviderBuilder;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import java.io.Closeable;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nullable;

/**
 * A builder for configuring auto-configuration of the OpenTelemetry SDK. Notably, auto-configured
 * components can be customized, for example by delegating to them from a wrapper that tweaks
 * behavior such as filtering out telemetry attributes.
 *
 * @since 1.28.0
 */
public final class AutoConfiguredOpenTelemetrySdkBuilder implements AutoConfigurationCustomizer {

  private static final Logger logger =
      Logger.getLogger(AutoConfiguredOpenTelemetrySdkBuilder.class.getName());
  private static final boolean DECLARATIVE_CONFIG_AVAILABLE;

  static {
    boolean declarativeConfigAvailable = false;
    try {
      Class.forName(
          "io.opentelemetry.sdk.autoconfigure.declarativeconfig.DeclarativeConfiguration",
          false,
          AutoConfiguredOpenTelemetrySdkBuilder.class.getClassLoader());
      declarativeConfigAvailable = true;
    } catch (ClassNotFoundException e) {
      // Not available
    }
    DECLARATIVE_CONFIG_AVAILABLE = declarativeConfigAvailable;
  }

  @Nullable private ConfigProperties config;

  private BiFunction<SdkTracerProviderBuilder, ConfigProperties, SdkTracerProviderBuilder>
      tracerProviderCustomizer = (a, unused) -> a;
  private BiFunction<? super TextMapPropagator, ConfigProperties, ? extends TextMapPropagator>
      propagatorCustomizer = (a, unused) -> a;
  private BiFunction<? super SpanExporter, ConfigProperties, ? extends SpanExporter>
      spanExporterCustomizer = (a, unused) -> a;

  private BiFunction<? super SpanProcessor, ConfigProperties, ? extends SpanProcessor>
      spanProcessorCustomizer = (a, unused) -> a;
  private BiFunction<? super Sampler, ConfigProperties, ? extends Sampler> samplerCustomizer =
      (a, unused) -> a;

  private BiFunction<SdkMeterProviderBuilder, ConfigProperties, SdkMeterProviderBuilder>
      meterProviderCustomizer = (a, unused) -> a;
  private BiFunction<? super MetricExporter, ConfigProperties, ? extends MetricExporter>
      metricExporterCustomizer = (a, unused) -> a;
  private BiFunction<? super MetricReader, ConfigProperties, ? extends MetricReader>
      metricReaderCustomizer = (a, unused) -> a;

  private BiFunction<SdkLoggerProviderBuilder, ConfigProperties, SdkLoggerProviderBuilder>
      loggerProviderCustomizer = (a, unused) -> a;
  private BiFunction<? super LogRecordExporter, ConfigProperties, ? extends LogRecordExporter>
      logRecordExporterCustomizer = (a, unused) -> a;
  private BiFunction<? super LogRecordProcessor, ConfigProperties, ? extends LogRecordProcessor>
      logRecordProcessorCustomizer = (a, unused) -> a;

  private BiFunction<? super Resource, ConfigProperties, ? extends Resource> resourceCustomizer =
      (a, unused) -> a;

  private Supplier<Map<String, String>> propertiesSupplier = Collections::emptyMap;

  private final List<Function<ConfigProperties, Map<String, String>>> propertiesCustomizers =
      new ArrayList<>();

  private Function<ConfigProperties, ConfigProperties> configPropertiesCustomizer =
      Function.identity();

  private ComponentLoader componentLoader =
      ComponentLoader.forClassLoader(AutoConfiguredOpenTelemetrySdk.class.getClassLoader());

  private boolean registerShutdownHook = true;

  private boolean setResultAsGlobal = false;

  private boolean customized;

  AutoConfiguredOpenTelemetrySdkBuilder() {}

  /**
   * Sets the {@link ConfigProperties} to use when resolving properties for auto-configuration.
   * {@link #addPropertiesSupplier(Supplier)} and {@link #addPropertiesCustomizer(Function)} will
   * have no effect if this method is used.
   */
  AutoConfiguredOpenTelemetrySdkBuilder setConfig(ConfigProperties config) {
    requireNonNull(config, "config");
    this.config = config;
    return this;
  }

  /**
   * Adds a {@link BiFunction} to invoke with the {@link SdkTracerProviderBuilder} to allow
   * customization. The return value of the {@link BiFunction} will replace the passed-in argument.
   *
   * <p>Multiple calls will execute the customizers in order.
   *
   * <p>Prefer {@link #addResourceCustomizer(BiFunction)} instead of calling {@link
   * SdkTracerProviderBuilder#setResource(Resource)} or {@link
   * SdkTracerProviderBuilder#addResource(Resource)} on the builder. Modifying the resource at the
   * signal provider level can opt that signal out of the shared SDK resource provider, and {@link
   * SdkTracerProviderBuilder#setResource(Resource)} replaces detected resources and any results
   * from {@link #addResourceCustomizer(BiFunction)}.
   */
  @Override
  public AutoConfiguredOpenTelemetrySdkBuilder addTracerProviderCustomizer(
      BiFunction<SdkTracerProviderBuilder, ConfigProperties, SdkTracerProviderBuilder>
          tracerProviderCustomizer) {
    requireNonNull(tracerProviderCustomizer, "tracerProviderCustomizer");
    this.tracerProviderCustomizer =
        mergeCustomizer(this.tracerProviderCustomizer, tracerProviderCustomizer);
    return this;
  }

  /**
   * Adds a {@link BiFunction} to invoke with the default autoconfigured {@link TextMapPropagator}
   * to allow customization. The return value of the {@link BiFunction} will replace the passed-in
   * argument.
   *
   * <p>Multiple calls will execute the customizers in order.
   */
  @Override
  public AutoConfiguredOpenTelemetrySdkBuilder addPropagatorCustomizer(
      BiFunction<? super TextMapPropagator, ConfigProperties, ? extends TextMapPropagator>
          propagatorCustomizer) {
    requireNonNull(propagatorCustomizer, "propagatorCustomizer");
    this.propagatorCustomizer = mergeCustomizer(this.propagatorCustomizer, propagatorCustomizer);
    return this;
  }

  /**
   * Adds a {@link BiFunction} to invoke with the default autoconfigured {@link Resource} to allow
   * customization. The return value of the {@link BiFunction} will replace the passed-in argument.
   *
   * <p>Multiple calls will execute the customizers in order.
   */
  @Override
  public AutoConfiguredOpenTelemetrySdkBuilder addResourceCustomizer(
      BiFunction<? super Resource, ConfigProperties, ? extends Resource> resourceCustomizer) {
    requireNonNull(resourceCustomizer, "resourceCustomizer");
    this.resourceCustomizer = mergeCustomizer(this.resourceCustomizer, resourceCustomizer);
    return this;
  }

  /**
   * Adds a {@link BiFunction} to invoke with the default autoconfigured {@link Sampler} to allow
   * customization. The return value of the {@link BiFunction} will replace the passed-in argument.
   *
   * <p>Multiple calls will execute the customizers in order.
   */
  @Override
  public AutoConfiguredOpenTelemetrySdkBuilder addSamplerCustomizer(
      BiFunction<? super Sampler, ConfigProperties, ? extends Sampler> samplerCustomizer) {
    requireNonNull(samplerCustomizer, "samplerCustomizer");
    this.samplerCustomizer = mergeCustomizer(this.samplerCustomizer, samplerCustomizer);
    return this;
  }

  /**
   * Adds a {@link BiFunction} to invoke with the default autoconfigured {@link SpanExporter} to
   * allow customization. The return value of the {@link BiFunction} will replace the passed-in
   * argument.
   *
   * <p>Multiple calls will execute the customizers in order.
   */
  @Override
  public AutoConfiguredOpenTelemetrySdkBuilder addSpanExporterCustomizer(
      BiFunction<? super SpanExporter, ConfigProperties, ? extends SpanExporter>
          spanExporterCustomizer) {
    requireNonNull(spanExporterCustomizer, "spanExporterCustomizer");
    this.spanExporterCustomizer =
        mergeCustomizer(this.spanExporterCustomizer, spanExporterCustomizer);
    return this;
  }

  /**
   * Adds a {@link BiFunction} to invoke for all autoconfigured {@link
   * io.opentelemetry.sdk.trace.SpanProcessor}. The return value of the {@link BiFunction} will
   * replace the passed-in argument. In contrast to {@link #addSpanExporterCustomizer(BiFunction)}
   * this allows modifications to happen before batching occurs. As a result, it is possible to
   * efficiently filter spans, add artificial spans or delay spans for enhancing them with external,
   * delayed data.
   *
   * <p>Multiple calls will execute the customizers in order.
   */
  @Override
  public AutoConfiguredOpenTelemetrySdkBuilder addSpanProcessorCustomizer(
      BiFunction<? super SpanProcessor, ConfigProperties, ? extends SpanProcessor>
          spanProcessorCustomizer) {
    requireNonNull(spanProcessorCustomizer, "spanProcessorCustomizer");
    this.spanProcessorCustomizer =
        mergeCustomizer(this.spanProcessorCustomizer, spanProcessorCustomizer);
    return this;
  }

  /**
   * Adds a {@link Supplier} of a map of property names and values to use as defaults for the {@link
   * ConfigProperties} used during auto-configuration. The order of precedence of properties is
   * system properties > environment variables > the suppliers registered with this method.
   *
   * <p>Multiple calls will cause properties to be merged in order, with later ones overwriting
   * duplicate keys in earlier ones.
   */
  @Override
  public AutoConfiguredOpenTelemetrySdkBuilder addPropertiesSupplier(
      Supplier<Map<String, String>> propertiesSupplier) {
    requireNonNull(propertiesSupplier, "propertiesSupplier");
    this.propertiesSupplier = mergeProperties(this.propertiesSupplier, propertiesSupplier);
    return this;
  }

  /**
   * Adds a {@link Function} to invoke with the {@link ConfigProperties} to allow customization. The
   * return value of the {@link Function} will be merged into the {@link ConfigProperties} before it
   * is used for auto-configuration, overwriting the properties that are already there.
   *
   * <p>Multiple calls will cause properties to be merged in order, with later ones overwriting
   * duplicate keys in earlier ones.
   */
  @Override
  public AutoConfiguredOpenTelemetrySdkBuilder addPropertiesCustomizer(
      Function<ConfigProperties, Map<String, String>> propertiesCustomizer) {
    requireNonNull(propertiesCustomizer, "propertiesCustomizer");
    this.propertiesCustomizers.add(propertiesCustomizer);
    return this;
  }

  /**
   * Adds a {@link Function} to invoke with the {@link ConfigProperties} to allow customization.
   *
   * <p>The argument to the function is the {@link ConfigProperties}, with the {@link
   * #addPropertiesCustomizer(Function)} already applied.
   *
   * <p>The return value of the {@link Function} replace the {@link ConfigProperties} to be used.
   */
  AutoConfiguredOpenTelemetrySdkBuilder setConfigPropertiesCustomizer(
      Function<ConfigProperties, ConfigProperties> configPropertiesCustomizer) {
    requireNonNull(configPropertiesCustomizer, "configPropertiesCustomizer");
    this.configPropertiesCustomizer = configPropertiesCustomizer;
    return this;
  }

  /**
   * Adds a {@link BiFunction} to invoke with the {@link SdkMeterProviderBuilder} to allow
   * customization. The return value of the {@link BiFunction} will replace the passed-in argument.
   *
   * <p>Multiple calls will execute the customizers in order.
   *
   * <p>Prefer {@link #addResourceCustomizer(BiFunction)} instead of calling {@link
   * SdkMeterProviderBuilder#setResource(Resource)} or {@link
   * SdkMeterProviderBuilder#addResource(Resource)} on the builder. Modifying the resource at the
   * signal provider level can opt that signal out of the shared SDK resource provider, and {@link
   * SdkMeterProviderBuilder#setResource(Resource)} replaces detected resources and any results from
   * {@link #addResourceCustomizer(BiFunction)}.
   */
  @Override
  public AutoConfiguredOpenTelemetrySdkBuilder addMeterProviderCustomizer(
      BiFunction<SdkMeterProviderBuilder, ConfigProperties, SdkMeterProviderBuilder>
          meterProviderCustomizer) {
    requireNonNull(meterProviderCustomizer, "meterProviderCustomizer");
    this.meterProviderCustomizer =
        mergeCustomizer(this.meterProviderCustomizer, meterProviderCustomizer);
    return this;
  }

  /**
   * Adds a {@link BiFunction} to invoke with the default autoconfigured {@link MetricExporter} to
   * allow customization. The return value of the {@link BiFunction} will replace the passed-in
   * argument.
   *
   * <p>Multiple calls will execute the customizers in order.
   */
  @Override
  public AutoConfiguredOpenTelemetrySdkBuilder addMetricExporterCustomizer(
      BiFunction<? super MetricExporter, ConfigProperties, ? extends MetricExporter>
          metricExporterCustomizer) {
    requireNonNull(metricExporterCustomizer, "metricExporterCustomizer");
    this.metricExporterCustomizer =
        mergeCustomizer(this.metricExporterCustomizer, metricExporterCustomizer);
    return this;
  }

  /**
   * Adds a {@link BiFunction} to invoke with the autoconfigured {@link MetricReader} to allow
   * customization. The return value of the {@link BiFunction} will replace the passed-in argument.
   *
   * <p>Multiple calls will execute the customizers in order.
   */
  @Override
  public AutoConfiguredOpenTelemetrySdkBuilder addMetricReaderCustomizer(
      BiFunction<? super MetricReader, ConfigProperties, ? extends MetricReader> readerCustomizer) {
    requireNonNull(readerCustomizer, "readerCustomizer");
    this.metricReaderCustomizer = mergeCustomizer(this.metricReaderCustomizer, readerCustomizer);
    return this;
  }

  /**
   * Adds a {@link BiFunction} to invoke with the {@link SdkLoggerProviderBuilder} to allow
   * customization. The return value of the {@link BiFunction} will replace the passed-in argument.
   *
   * <p>Multiple calls will execute the customizers in order.
   *
   * <p>Prefer {@link #addResourceCustomizer(BiFunction)} instead of calling {@link
   * SdkLoggerProviderBuilder#setResource(Resource)} or {@link
   * SdkLoggerProviderBuilder#addResource(Resource)} on the builder. Modifying the resource at the
   * signal provider level can opt that signal out of the shared SDK resource provider, and {@link
   * SdkLoggerProviderBuilder#setResource(Resource)} replaces detected resources and any results
   * from {@link #addResourceCustomizer(BiFunction)}.
   */
  @Override
  public AutoConfiguredOpenTelemetrySdkBuilder addLoggerProviderCustomizer(
      BiFunction<SdkLoggerProviderBuilder, ConfigProperties, SdkLoggerProviderBuilder>
          loggerProviderCustomizer) {
    requireNonNull(loggerProviderCustomizer, "loggerProviderCustomizer");
    this.loggerProviderCustomizer =
        mergeCustomizer(this.loggerProviderCustomizer, loggerProviderCustomizer);
    return this;
  }

  /**
   * Adds a {@link BiFunction} to invoke with the default autoconfigured {@link LogRecordExporter}
   * to allow customization. The return value of the {@link BiFunction} will replace the passed-in
   * argument.
   *
   * <p>Multiple calls will execute the customizers in order.
   */
  @Override
  public AutoConfiguredOpenTelemetrySdkBuilder addLogRecordExporterCustomizer(
      BiFunction<? super LogRecordExporter, ConfigProperties, ? extends LogRecordExporter>
          logRecordExporterCustomizer) {
    requireNonNull(logRecordExporterCustomizer, "logRecordExporterCustomizer");
    this.logRecordExporterCustomizer =
        mergeCustomizer(this.logRecordExporterCustomizer, logRecordExporterCustomizer);
    return this;
  }

  /**
   * Adds a {@link BiFunction} to invoke for all autoconfigured {@link
   * io.opentelemetry.sdk.logs.LogRecordProcessor}s. The return value of the {@link BiFunction} will
   * replace the passed-in argument. In contrast to {@link
   * #addLogRecordExporterCustomizer(BiFunction)} this allows modifications to happen before
   * batching occurs. As a result, it is possible to efficiently filter logs, add artificial logs or
   * delay logs for enhancing them with external, delayed data.
   *
   * <p>Multiple calls will execute the customizers in order.
   */
  @Override
  public AutoConfiguredOpenTelemetrySdkBuilder addLogRecordProcessorCustomizer(
      BiFunction<? super LogRecordProcessor, ConfigProperties, ? extends LogRecordProcessor>
          logRecordProcessorCustomizer) {
    requireNonNull(logRecordProcessorCustomizer, "logRecordProcessorCustomizer");
    this.logRecordProcessorCustomizer =
        mergeCustomizer(this.logRecordProcessorCustomizer, logRecordProcessorCustomizer);
    return this;
  }

  /**
   * Disable the registration of a shutdown hook to shut down the SDK when appropriate. By default,
   * the shutdown hook is registered.
   *
   * <p>Skipping the registration of the shutdown hook may cause unexpected behavior. This
   * configuration is for SDK consumers that require control over the SDK lifecycle. In this case,
   * alternatives must be provided by the SDK consumer to shut down the SDK.
   */
  public AutoConfiguredOpenTelemetrySdkBuilder disableShutdownHook() {
    this.registerShutdownHook = false;
    return this;
  }

  /**
   * Sets whether the configured {@link OpenTelemetrySdk} should be set as the application's
   * {@linkplain io.opentelemetry.api.GlobalOpenTelemetry global} instance.
   *
   * <p>By default, {@link GlobalOpenTelemetry} is not set.
   */
  public AutoConfiguredOpenTelemetrySdkBuilder setResultAsGlobal() {
    this.setResultAsGlobal = true;
    return this;
  }

  /** Sets the {@link ClassLoader} to be used to load SPI implementations. */
  public AutoConfiguredOpenTelemetrySdkBuilder setServiceClassLoader(
      ClassLoader serviceClassLoader) {
    requireNonNull(serviceClassLoader, "serviceClassLoader");
    this.componentLoader = ComponentLoader.forClassLoader(serviceClassLoader);
    return this;
  }

  /** Sets the {@link ComponentLoader} to be used to load SPI implementations. */
  public AutoConfiguredOpenTelemetrySdkBuilder setComponentLoader(ComponentLoader componentLoader) {
    requireNonNull(componentLoader, "componentLoader");
    this.componentLoader = componentLoader;
    return this;
  }

  /**
   * Returns a new {@link AutoConfiguredOpenTelemetrySdk} holding components auto-configured using
   * the settings of this {@link AutoConfiguredOpenTelemetrySdkBuilder}.
   */
  public AutoConfiguredOpenTelemetrySdk build() {
    if (!setResultAsGlobal) {
      return buildImpl();
    }
    AtomicReference<AutoConfiguredOpenTelemetrySdk> autoConfiguredRef = new AtomicReference<>();
    GlobalOpenTelemetry.set(() -> {
      AutoConfiguredOpenTelemetrySdk sdk = buildImpl();
      autoConfiguredRef.set(sdk);
      return sdk.getOpenTelemetrySdk();
    });
    AutoConfiguredOpenTelemetrySdk sdk = Objects.requireNonNull(autoConfiguredRef.get());
    logger.log(
        Level.FINE,
        "Global OpenTelemetry set to {0} by autoconfiguration",
        sdk.getOpenTelemetrySdk());
    return sdk;
  }

  private AutoConfiguredOpenTelemetrySdk buildImpl() {
    AutoConfiguredOpenTelemetrySdk fromFileConfiguration =
        maybeConfigureFromFile(
            this.config != null
                ? this.config
                : DefaultConfigProperties.create(Collections.emptyMap(), componentLoader),
            componentLoader);
    if (fromFileConfiguration != null) {
      maybeRegisterShutdownHook(fromFileConfiguration.getOpenTelemetrySdk());
      return fromFileConfiguration;
    }

    SpiHelper spiHelper = SpiHelper.create(componentLoader);
    if (!customized) {
      customized = true;
      mergeSdkTracerProviderConfigurer();
      for (AutoConfigurationCustomizerProvider customizer :
          spiHelper.loadOrdered(AutoConfigurationCustomizerProvider.class)) {
        customizer.customize(this);
      }
    }
    ConfigProperties config = getConfig();

    SdkResourceProvider resourceProvider =
        ResourceConfiguration.configureResourceProvider(config, spiHelper, resourceCustomizer);

    // Track any closeable resources created throughout configuration. If an exception short
    // circuits configuration, partially configured components will be closed.
    List<Closeable> closeables = new ArrayList<>();
    closeables.add(resourceProvider);

    try {
      Resource resource = resourceProvider.getResource();
      OpenTelemetrySdkBuilder sdkBuilder = OpenTelemetrySdk.builder();

      // The propagation system is part of the API and functions in the absence of an SDK.
      ContextPropagators propagators =
          PropagatorConfiguration.configurePropagators(config, spiHelper, propagatorCustomizer);
      sdkBuilder.setPropagators(propagators);

      boolean sdkEnabled = !config.getBoolean("otel.sdk.disabled", false);
      if (sdkEnabled) {
        OpenTelemetrySdkBuilderUtil.addResourceProvider(sdkBuilder, resourceProvider);
        configureSdk(sdkBuilder, config, resourceProvider, spiHelper, closeables);
      } else {
        closeables.remove(resourceProvider);
        resourceProvider.close();
      }

      OpenTelemetrySdk openTelemetrySdk = sdkBuilder.build();
      maybeRegisterShutdownHook(openTelemetrySdk);
      callAutoConfigureListeners(spiHelper, openTelemetrySdk);

      return AutoConfiguredOpenTelemetrySdk.create(openTelemetrySdk, resource, config);
    } catch (RuntimeException e) {
      logger.info(
          "Error encountered during autoconfiguration. Closing partially configured components.");
      for (Closeable closeable : closeables) {
        try {
          logger.fine("Closing " + closeable.getClass().getName());
          closeable.close();
        } catch (IOException ex) {
          logger.log(Level.WARNING, "Error closing " + closeable.getClass().getName(), ex);
        }
      }
      if (e instanceof ConfigurationException) {
        throw e;
      }
      throw new ConfigurationException("Unexpected configuration error", e);
    }
  }

  // Visible for testing
  void configureSdk(
      OpenTelemetrySdkBuilder sdkBuilder,
      ConfigProperties config,
      SdkResourceProvider resourceProvider,
      SpiHelper spiHelper,
      List<Closeable> closeables) {
    Resource resource = resourceProvider.getResource();

    SdkMeterProviderBuilder meterProviderBuilder = SdkMeterProvider.builder();
    meterProviderBuilder.setResource(resource);
    MeterProviderConfiguration.configureMeterProvider(
        meterProviderBuilder,
        config,
        spiHelper,
        metricReaderCustomizer,
        metricExporterCustomizer,
        closeables);
    meterProviderBuilder = meterProviderCustomizer.apply(meterProviderBuilder, config);
    maybeAttachSdkResourceProvider(
        SdkMeterProviderBuilder.class, meterProviderBuilder, resourceProvider, resource);
    SdkMeterProvider meterProvider = meterProviderBuilder.build();
    closeables.add(meterProvider);

    SdkTracerProviderBuilder tracerProviderBuilder = SdkTracerProvider.builder();
    tracerProviderBuilder.setResource(resource);
    TracerProviderConfiguration.configureTracerProvider(
        tracerProviderBuilder,
        config,
        spiHelper,
        meterProvider,
        spanExporterCustomizer,
        spanProcessorCustomizer,
        samplerCustomizer,
        closeables);
    tracerProviderBuilder = tracerProviderCustomizer.apply(tracerProviderBuilder, config);
    maybeAttachSdkResourceProvider(
        SdkTracerProviderBuilder.class, tracerProviderBuilder, resourceProvider, resource);
    SdkTracerProvider tracerProvider = tracerProviderBuilder.build();
    closeables.add(tracerProvider);

    SdkLoggerProviderBuilder loggerProviderBuilder = SdkLoggerProvider.builder();
    loggerProviderBuilder.setResource(resource);
    LoggerProviderConfiguration.configureLoggerProvider(
        loggerProviderBuilder,
        config,
        spiHelper,
        meterProvider,
        logRecordExporterCustomizer,
        logRecordProcessorCustomizer,
        closeables);
    loggerProviderBuilder = loggerProviderCustomizer.apply(loggerProviderBuilder, config);
    maybeAttachSdkResourceProvider(
        SdkLoggerProviderBuilder.class, loggerProviderBuilder, resourceProvider, resource);
    SdkLoggerProvider loggerProvider = loggerProviderBuilder.build();
    closeables.add(loggerProvider);

    sdkBuilder
        .setTracerProvider(tracerProvider)
        .setLoggerProvider(loggerProvider)
        .setMeterProvider(meterProvider);
  }

  // Visible for testing
  static <T> void maybeAttachSdkResourceProvider(
      Class<T> builderClass,
      T providerBuilder,
      SdkResourceProvider resourceProvider,
      Resource configuredResource) {
    try {
      Field resourceProviderField = builderClass.getDeclaredField("resourceProvider");
      resourceProviderField.setAccessible(true);
      if (resourceProviderField.get(providerBuilder) != null) {
        return;
      }
      Field resourceField = builderClass.getDeclaredField("resource");
      resourceField.setAccessible(true);
      if (configuredResource.equals(resourceField.get(providerBuilder))) {
        Field resourceExplicitlySetField = builderClass.getDeclaredField("resourceExplicitlySet");
        resourceExplicitlySetField.setAccessible(true);
        resourceExplicitlySetField.setBoolean(providerBuilder, false);
        resourceField.set(providerBuilder, Resource.getDefault());
        resourceProviderField.set(providerBuilder, resourceProvider);
      }
    } catch (NoSuchFieldException | IllegalAccessException | RuntimeException e) {
      // Attaching the shared provider is an identity optimization when setResource already set the
      // identical Resource; skip gracefully if reflection is unavailable (e.g., JPMS or native
      // image without metadata).
      logger.log(
          Level.FINE, "Failed to attach SdkResourceProvider on " + builderClass.getName(), e);
    }
  }

  @Nullable
  private static AutoConfiguredOpenTelemetrySdk maybeConfigureFromFile(
      ConfigProperties config, ComponentLoader componentLoader) {
    if (DECLARATIVE_CONFIG_AVAILABLE) {
      AutoConfiguredOpenTelemetrySdk sdk = DeclarativeConfigUtil.configureFromSpi(componentLoader);
      if (sdk != null) {
        logger.fine("Autoconfigured from SPI by opentelemetry-sdk-extension-declarative-config");
        return sdk;
      }
    }

    String configurationFile = config.getString("otel.config.file");
    if (configurationFile == null || configurationFile.isEmpty()) {
      return null;
    }

    if (!DECLARATIVE_CONFIG_AVAILABLE) {
      throw new ConfigurationException(
          "Cannot autoconfigure from config file without opentelemetry-sdk-extension-declarative-config on the classpath");
    }
    return DeclarativeConfigUtil.configureFromFile(logger, configurationFile, componentLoader);
  }

  private void maybeRegisterShutdownHook(OpenTelemetrySdk openTelemetrySdk) {
    if (!registerShutdownHook) {
      return;
    }
    Runtime.getRuntime().addShutdownHook(shutdownHook(openTelemetrySdk));
  }

  // Visible for testing
  void callAutoConfigureListeners(SpiHelper spiHelper, OpenTelemetrySdk openTelemetrySdk) {
    for (AutoConfigureListener listener : spiHelper.getListeners()) {
      try {
        listener.afterAutoConfigure(openTelemetrySdk);
      } catch (Throwable throwable) {
        logger.log(
            Level.WARNING, "Error invoking listener " + listener.getClass().getName(), throwable);
      }
    }
  }

  @SuppressWarnings("deprecation") // Support deprecated SdkTracerProviderConfigurer
  void mergeSdkTracerProviderConfigurer() {
    for (SdkTracerProviderConfigurer configurer :
        componentLoader.load(SdkTracerProviderConfigurer.class)) {
      addTracerProviderCustomizer((builder, config) -> {
        configurer.configure(builder, config);
        return builder;
      });
    }
  }

  private ConfigProperties getConfig() {
    ConfigProperties config = this.config;
    if (config == null) {
      config = computeConfigProperties();
    }
    return config;
  }

  private ConfigProperties computeConfigProperties() {
    DefaultConfigProperties properties =
        DefaultConfigProperties.create(propertiesSupplier.get(), componentLoader);
    for (Function<ConfigProperties, Map<String, String>> customizer : propertiesCustomizers) {
      Map<String, String> overrides = customizer.apply(properties);
      properties = properties.withOverrides(overrides);
    }
    return configPropertiesCustomizer.apply(properties);
  }

  // Visible for testing
  @SuppressWarnings("SystemOut")
  Thread shutdownHook(OpenTelemetrySdk sdk) {
    return new Thread(() -> {
      try {
        sdk.close();
      } catch (Throwable e) {
        // https://github.com/open-telemetry/opentelemetry-java/issues/6827
        // logging deps might not be on the classpath at this point
        System.out.printf("%s Flush failed during shutdown: %s%n", Level.WARNING, e);
      }
    });
  }

  private static <I, O1, O2> BiFunction<I, ConfigProperties, O2> mergeCustomizer(
      BiFunction<? super I, ConfigProperties, ? extends O1> first,
      BiFunction<? super O1, ConfigProperties, ? extends O2> second) {
    return (I configured, ConfigProperties config) -> {
      O1 firstResult = first.apply(configured, config);
      return second.apply(firstResult, config);
    };
  }

  private static Supplier<Map<String, String>> mergeProperties(
      Supplier<Map<String, String>> first, Supplier<Map<String, String>> second) {
    return () -> {
      Map<String, String> merged = new HashMap<>();
      merged.putAll(first.get());
      merged.putAll(second.get());
      return merged;
    };
  }
}
