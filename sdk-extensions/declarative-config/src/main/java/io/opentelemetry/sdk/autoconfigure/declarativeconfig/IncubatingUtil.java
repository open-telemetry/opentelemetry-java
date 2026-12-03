/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import io.opentelemetry.api.config.DeclarativeConfigProperties;
import io.opentelemetry.api.incubator.config.ConfigProvider;
import io.opentelemetry.common.ComponentLoader;
import io.opentelemetry.sdk.OpenTelemetrySdkBuilder;
import io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider;
import io.opentelemetry.sdk.autoconfigure.spi.internal.ExtendedDeclarativeConfigProperties;
import io.opentelemetry.sdk.internal.OpenTelemetrySdkBuilderUtil;
import io.opentelemetry.sdk.internal.SdkConfigProvider;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;

/**
 * Utilities for interacting with {@code io.opentelemetry:opentelemetry-api-incubator}, which is not
 * guaranteed to be present on the classpath. For all methods, callers MUST first separately
 * reflectively confirm that the incubator is available on the classpath.
 */
final class IncubatingUtil {

  static void configureConfigProvider(
      DeclarativeConfigProperties modelProperties,
      DeclarativeConfigContext context,
      OpenTelemetrySdkBuilder builder) {
    SdkConfigProvider sdkConfigProvider = SdkConfigProvider.create(modelProperties);
    context.setConfigProvider(sdkConfigProvider);
    OpenTelemetrySdkBuilderUtil.setConfigProvider(builder, sdkConfigProvider);
  }

  @Nullable
  static String getInternalTelemetryVersion(Object configProvider) {
    return ((ConfigProvider) configProvider)
        .getInstrumentationConfig("otel_sdk")
        .getString("internal_telemetry_version");
  }

  static DeclarativeConfigProperties extendConfigProperties(
      DeclarativeConfigProperties delegate, @Nullable Object configProvider) {
    ConfigProvider resolvedConfigProvider =
        configProvider == null ? ConfigProvider.noop() : (ConfigProvider) configProvider;
    return new ExtendedDeclarativeConfigPropertiesImpl(delegate, resolvedConfigProvider);
  }

  @SuppressWarnings("deprecation")
  static Object createLegacyComponent(
      ComponentProvider provider, DeclarativeConfigProperties config) {
    return provider.create(new LegacyYamlDeclarativeConfigProperties(config));
  }

  private IncubatingUtil() {}

  private static class ExtendedDeclarativeConfigPropertiesImpl
      implements ExtendedDeclarativeConfigProperties {

    private final DeclarativeConfigProperties delegate;
    private final ConfigProvider configProvider;

    ExtendedDeclarativeConfigPropertiesImpl(
        DeclarativeConfigProperties delegate, ConfigProvider configProvider) {
      this.delegate = delegate;
      this.configProvider = configProvider;
    }

    @Override
    public ConfigProvider getConfigProvider() {
      return configProvider;
    }

    @Nullable
    @Override
    public String getString(String name) {
      return delegate.getString(name);
    }

    @Nullable
    @Override
    public Boolean getBoolean(String name) {
      return delegate.getBoolean(name);
    }

    @Nullable
    @Override
    public Integer getInt(String name) {
      return delegate.getInt(name);
    }

    @Nullable
    @Override
    public Long getLong(String name) {
      return delegate.getLong(name);
    }

    @Nullable
    @Override
    public Double getDouble(String name) {
      return delegate.getDouble(name);
    }

    @Override
    public boolean isString(String name) {
      return delegate.isString(name);
    }

    @Override
    public boolean isBoolean(String name) {
      return delegate.isBoolean(name);
    }

    @Override
    public boolean isInt(String name) {
      return delegate.isInt(name);
    }

    @Override
    public boolean isLong(String name) {
      return delegate.isLong(name);
    }

    @Override
    public boolean isDouble(String name) {
      return delegate.isDouble(name);
    }

    @Nullable
    @Override
    public <T> List<T> getScalarList(String name, Class<T> scalarType) {
      return delegate.getScalarList(name, scalarType);
    }

    @Nullable
    @Override
    public DeclarativeConfigProperties getStructured(String name) {
      return delegate.getStructured(name);
    }

    @Nullable
    @Override
    public List<DeclarativeConfigProperties> getStructuredList(String name) {
      return delegate.getStructuredList(name);
    }

    @Override
    public Set<String> getPropertyKeys() {
      return delegate.getPropertyKeys();
    }

    @Override
    public ComponentLoader getComponentLoader() {
      return delegate.getComponentLoader();
    }

    @Override
    public String toString() {
      return "ExtendedDeclarativeConfigPropertiesImpl{" + delegate + '}';
    }
  }
}
