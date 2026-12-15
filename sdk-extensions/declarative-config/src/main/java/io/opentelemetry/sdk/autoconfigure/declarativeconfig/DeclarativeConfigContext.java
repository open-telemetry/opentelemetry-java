/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import io.opentelemetry.api.config.DeclarativeConfigException;
import io.opentelemetry.api.config.DeclarativeConfigProperties;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.common.ComponentLoader;
import io.opentelemetry.sdk.autoconfigure.spi.declarativeconfig.ComponentProvider;
import io.opentelemetry.sdk.autoconfigure.spi.internal.AutoConfigureListener;
import io.opentelemetry.sdk.common.InternalTelemetryVersion;
import java.io.Closeable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.annotation.Nullable;

/**
 * Declarative configuration context and state carrier.
 *
 * <p>This implements {@link ComponentLoader} with an implementation which delegates to an
 * underlying instance while tracking instances which implement {@link AutoConfigureListener},
 * accessible via {@link #getListeners()}.
 */
class DeclarativeConfigContext implements ComponentLoader {

  static final boolean INCUBATOR_AVAILABLE;

  static {
    boolean incubatorAvailable = false;
    try {
      Class.forName("io.opentelemetry.api.incubator.ExtendedOpenTelemetry");
      incubatorAvailable = true;
    } catch (ClassNotFoundException e) {
      // Not available
    }
    INCUBATOR_AVAILABLE = incubatorAvailable;
  }

  private final ComponentLoader componentLoader;
  private final Set<AutoConfigureListener> listeners =
      Collections.newSetFromMap(new IdentityHashMap<>());
  private final List<Closeable> closeables = new ArrayList<>();
  @Nullable private volatile MeterProvider meterProvider;
  private DeclarativeConfigProperties modelProperties = DeclarativeConfigProperties.empty();
  // Typed as Object to avoid referencing ConfigProvider when api:incubator is absent.
  @Nullable private Object configProvider;
  @Nullable private List<ComponentProvider> componentProviders = null;

  @Nullable
  @SuppressWarnings("deprecation")
  private List<io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider>
      legacyComponentProviders = null;

  @Nullable private DeclarativeConfigurationBuilder builder;

  DeclarativeConfigContext(ComponentLoader componentLoader) {
    this.componentLoader = componentLoader;
  }

  /** Return the underlying component loader. */
  ComponentLoader getDelegateComponentLoader() {
    return componentLoader;
  }

  /**
   * Add the {@code closeable} to the list of closeables to clean up if configuration fails
   * exceptionally, and return it.
   */
  <T extends Closeable> T addCloseable(T closeable) {
    closeables.add(closeable);
    return closeable;
  }

  List<Closeable> getCloseables() {
    return Collections.unmodifiableList(closeables);
  }

  public void setMeterProvider(MeterProvider meterProvider) {
    this.meterProvider = meterProvider;
  }

  void setModelProperties(DeclarativeConfigProperties modelProperties) {
    this.modelProperties = modelProperties;
  }

  void setConfigProvider(Object configProvider) {
    this.configProvider = configProvider;
  }

  void setBuilder(DeclarativeConfigurationBuilder builder) {
    this.builder = builder;
  }

  DeclarativeConfigurationBuilder getBuilder() {
    return Objects.requireNonNull(builder, "builder has not been set");
  }

  /**
   * Overload of {@link #setInternalTelemetry(Consumer, Consumer)} for components which do not
   * support setting {@link InternalTelemetryVersion} because they only support {@link
   * InternalTelemetryVersion#LATEST}.
   */
  public void setInternalTelemetry(Consumer<Supplier<MeterProvider>> meterProviderSetter) {
    setInternalTelemetry(meterProviderSetter, unused -> {});
  }

  /**
   * Set internal telemetry on built-in components.
   *
   * @param meterProviderSetter the component meter provider setter
   * @param internalTelemetrySetter the component internal telemetry setter
   */
  public void setInternalTelemetry(
      Consumer<Supplier<MeterProvider>> meterProviderSetter,
      Consumer<InternalTelemetryVersion> internalTelemetrySetter) {
    InternalTelemetryVersion telemetryVersion = getInternalTelemetryVersion();
    if (telemetryVersion != null) {
      meterProviderSetter.accept(() -> Objects.requireNonNull(meterProvider));
      internalTelemetrySetter.accept(telemetryVersion);
    } else {
      meterProviderSetter.accept(MeterProvider::noop);
    }
  }

  @Nullable
  private InternalTelemetryVersion getInternalTelemetryVersion() {
    String internalTelemetryVersion =
        modelProperties
            .get("instrumentation/development")
            .get("java")
            .get("otel_sdk")
            .getString("internal_telemetry_version");
    if (internalTelemetryVersion == null) {
      return null;
    }
    switch (internalTelemetryVersion.toLowerCase(Locale.ROOT)) {
      case "legacy":
        return InternalTelemetryVersion.LEGACY;
      case "latest":
        return InternalTelemetryVersion.LATEST;
      default:
        throw new DeclarativeConfigException(
            "Invalid sdk telemetry version: " + internalTelemetryVersion);
    }
  }

  /**
   * Find a registered {@link ComponentProvider} with {@link ComponentProvider#getType()} matching
   * {@code type}, {@link ComponentProvider#getName()} matching {@code name}, and call {@link
   * ComponentProvider#create(DeclarativeConfigProperties)} with the given {@code model}.
   *
   * @throws DeclarativeConfigException if no matching providers are found, or if multiple are found
   *     (i.e. conflict), or if {@link ComponentProvider#create(DeclarativeConfigProperties)} throws
   */
  @SuppressWarnings({"unchecked", "deprecation"})
  <T> T loadComponent(Class<T> type, ConfigKeyValue configKeyValue) {
    String name = configKeyValue.getKey();
    DeclarativeConfigProperties config =
        INCUBATOR_AVAILABLE
            ? IncubatingUtil.extendConfigProperties(configKeyValue.getValue(), configProvider)
            : configKeyValue.getValue();

    List<ComponentProvider> providers = this.componentProviders;
    List<io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider> legacyProviders =
        this.legacyComponentProviders;
    if (providers == null || legacyProviders == null) {
      providers = ComponentLoader.loadList(this, ComponentProvider.class);
      legacyProviders =
          ComponentLoader.loadList(
              this, io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider.class);
      this.componentProviders = providers;
      this.legacyComponentProviders = legacyProviders;
    }
    List<ComponentProvider> matchedProviders =
        providers.stream()
            .filter(componentProvider ->
                componentProvider.getType() == type && name.equals(componentProvider.getName()))
            .collect(Collectors.toList());
    List<io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider> matchedLegacyProviders =
        legacyProviders.stream()
            .filter(componentProvider ->
                componentProvider.getType() == type && name.equals(componentProvider.getName()))
            .collect(Collectors.toList());

    int totalMatches = matchedProviders.size() + matchedLegacyProviders.size();
    if (totalMatches == 0) {
      throw new DeclarativeConfigException(
          "No component provider detected for " + type.getName() + " with name \"" + name + "\".");
    }
    if (totalMatches > 1) {
      List<String> providerClassNames = new ArrayList<>();
      matchedProviders.forEach(provider -> providerClassNames.add(provider.getClass().getName()));
      matchedLegacyProviders.forEach(
          provider -> providerClassNames.add(provider.getClass().getName()));
      throw new DeclarativeConfigException(
          "Component provider conflict. Multiple providers detected for "
              + type.getName()
              + " with name \""
              + name
              + "\": "
              + providerClassNames.stream().collect(Collectors.joining(",", "[", "]")));
    }

    Object component;
    String providerClassName;
    try {
      if (!matchedProviders.isEmpty()) {
        ComponentProvider provider = matchedProviders.get(0);
        providerClassName = provider.getClass().getName();
        component = provider.create(config);
      } else {
        io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider provider =
            matchedLegacyProviders.get(0);
        providerClassName = provider.getClass().getName();
        if (!INCUBATOR_AVAILABLE) {
          throw new IllegalStateException(
              "Legacy ComponentProvider "
                  + providerClassName
                  + " requires opentelemetry-api-incubator on the classpath");
        }
        component = IncubatingUtil.createLegacyComponent(provider, config);
      }
      if (component instanceof Closeable) {
        closeables.add((Closeable) component);
      }
      if (component != null && !type.isInstance(component)) {
        throw new DeclarativeConfigException(
            "Error configuring "
                + type.getName()
                + " with name \""
                + name
                + "\". Component provider "
                + providerClassName
                + " returned an unexpected component type: "
                + component.getClass().getName());
      }
      return (T) component;
    } catch (Throwable throwable) {
      throw new DeclarativeConfigException(
          "Error configuring " + type.getName() + " with name \"" + name + "\"", throwable);
    }
  }

  @Override
  public String toString() {
    return "DeclarativeConfigContext{componentLoader=" + componentLoader + '}';
  }

  @Override
  public <T> Iterable<T> load(Class<T> spiClass) {
    List<T> result = ComponentLoader.loadList(componentLoader, spiClass);
    result.forEach(entry -> {
      if (entry instanceof AutoConfigureListener) {
        listeners.add((AutoConfigureListener) entry);
      }
    });
    return result;
  }

  Set<AutoConfigureListener> getListeners() {
    return Collections.unmodifiableSet(listeners);
  }
}
