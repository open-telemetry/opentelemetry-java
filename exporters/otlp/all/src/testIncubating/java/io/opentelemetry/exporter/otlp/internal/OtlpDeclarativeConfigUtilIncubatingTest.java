/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.exporter.otlp.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.opentelemetry.api.config.DeclarativeConfigException;
import io.opentelemetry.api.config.DeclarativeConfigProperties;
import io.opentelemetry.api.incubator.config.ConfigProvider;
import io.opentelemetry.common.ComponentLoader;
import io.opentelemetry.sdk.autoconfigure.spi.internal.ExtendedDeclarativeConfigProperties;
import io.opentelemetry.sdk.common.InternalTelemetryVersion;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;

class OtlpDeclarativeConfigUtilIncubatingTest {

  @Test
  void incubatorIsPresentOnIncubatingClasspath() {
    assertThat(ConfigProvider.class).isNotNull();
  }

  @Test
  void configureOtlpExporterBuilder_nonExtendedConfig_throwsBeforeMutatingBuilder() {
    AtomicBoolean componentLoaderSet = new AtomicBoolean(false);
    AtomicBoolean noopMeterProviderSet = new AtomicBoolean(false);

    assertThatThrownBy(() ->
            OtlpDeclarativeConfigUtil.configureOtlpExporterBuilder(
                "spans",
                DeclarativeConfigProperties.empty(),
                componentLoader -> componentLoaderSet.set(true),
                endpoint -> {},
                (k, v) -> {},
                compression -> {},
                timeout -> {},
                certs -> {},
                (key, cert) -> {},
                retry -> {},
                memoryMode -> {},
                maxReqSize -> {},
                true,
                version -> {},
                () -> noopMeterProviderSet.set(true)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Expected ExtendedDeclarativeConfigProperties");

    assertThat(componentLoaderSet.get()).isFalse();
    assertThat(noopMeterProviderSet.get()).isFalse();
  }

  @Test
  void configureOtlpExporterBuilder_unsetInternalTelemetryVersion_setsNoopMeterProvider() {
    ExtendedDeclarativeConfigProperties config = extendedConfig(ConfigProvider.noop());
    AtomicBoolean noopMeterProviderSet = new AtomicBoolean(false);
    AtomicReference<InternalTelemetryVersion> versionRef = new AtomicReference<>();

    invokeConfigure(config, versionRef, noopMeterProviderSet);

    assertThat(noopMeterProviderSet.get()).isTrue();
    assertThat(versionRef.get()).isNull();
  }

  @Test
  void configureOtlpExporterBuilder_legacyInternalTelemetryVersion() {
    ExtendedDeclarativeConfigProperties config =
        extendedConfig(configProviderWithVersion("legacy"));
    AtomicBoolean noopMeterProviderSet = new AtomicBoolean(false);
    AtomicReference<InternalTelemetryVersion> versionRef = new AtomicReference<>();

    invokeConfigure(config, versionRef, noopMeterProviderSet);

    assertThat(noopMeterProviderSet.get()).isFalse();
    assertThat(versionRef.get()).isEqualTo(InternalTelemetryVersion.LEGACY);
  }

  @Test
  void configureOtlpExporterBuilder_latestInternalTelemetryVersion() {
    ExtendedDeclarativeConfigProperties config =
        extendedConfig(configProviderWithVersion("latest"));
    AtomicBoolean noopMeterProviderSet = new AtomicBoolean(false);
    AtomicReference<InternalTelemetryVersion> versionRef = new AtomicReference<>();

    invokeConfigure(config, versionRef, noopMeterProviderSet);

    assertThat(noopMeterProviderSet.get()).isFalse();
    assertThat(versionRef.get()).isEqualTo(InternalTelemetryVersion.LATEST);
  }

  @Test
  void configureOtlpExporterBuilder_invalidInternalTelemetryVersion_throws() {
    ExtendedDeclarativeConfigProperties config =
        extendedConfig(configProviderWithVersion("invalid"));
    AtomicBoolean componentLoaderSet = new AtomicBoolean(false);

    assertThatThrownBy(() ->
            OtlpDeclarativeConfigUtil.configureOtlpExporterBuilder(
                "spans",
                config,
                loader -> componentLoaderSet.set(true),
                endpoint -> {},
                (k, v) -> {},
                compression -> {},
                timeout -> {},
                certs -> {},
                (key, cert) -> {},
                retry -> {},
                memoryMode -> {},
                maxReqSize -> {},
                true,
                version -> {},
                () -> {}))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessage("Invalid sdk telemetry version: invalid");

    assertThat(componentLoaderSet.get()).isFalse();
  }

  private static void invokeConfigure(
      ExtendedDeclarativeConfigProperties config,
      AtomicReference<InternalTelemetryVersion> versionRef,
      AtomicBoolean noopMeterProviderSet) {
    OtlpDeclarativeConfigUtil.configureOtlpExporterBuilder(
        "spans",
        config,
        componentLoader -> {},
        endpoint -> {},
        (k, v) -> {},
        compression -> {},
        timeout -> {},
        certs -> {},
        (key, cert) -> {},
        retry -> {},
        memoryMode -> {},
        maxReqSize -> {},
        true,
        versionRef::set,
        () -> noopMeterProviderSet.set(true));
  }

  private static ConfigProvider configProviderWithVersion(String version) {
    ConfigProvider configProvider = mock(ConfigProvider.class);
    DeclarativeConfigProperties otelSdkConfig = mock(DeclarativeConfigProperties.class);
    when(configProvider.getInstrumentationConfig("otel_sdk")).thenReturn(otelSdkConfig);
    when(otelSdkConfig.getString("internal_telemetry_version")).thenReturn(version);
    return configProvider;
  }

  private static ExtendedDeclarativeConfigProperties extendedConfig(ConfigProvider configProvider) {
    DeclarativeConfigProperties delegate = DeclarativeConfigProperties.empty();
    return new ExtendedDeclarativeConfigProperties() {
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
    };
  }
}
