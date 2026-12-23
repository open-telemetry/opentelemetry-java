/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.exporter.otlp.internal;

import static io.opentelemetry.exporter.otlp.internal.OtlpConfigUtil.PROTOCOL_HTTP_PROTOBUF;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.opentelemetry.api.config.DeclarativeConfigException;
import io.opentelemetry.api.config.DeclarativeConfigProperties;
import io.opentelemetry.api.incubator.config.ConfigProvider;
import io.opentelemetry.sdk.autoconfigure.spi.internal.ExtendedDeclarativeConfigProperties;
import io.opentelemetry.sdk.common.InternalTelemetryVersion;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class OtlpDeclarativeConfigUtilIncubatingTest {

  @ParameterizedTest
  @MethodSource("internalTelemetryVersions")
  void configureInternalTelemetry(
      @Nullable String version, @Nullable InternalTelemetryVersion expectedVersion) {
    AtomicBoolean noopMeterProviderSet = new AtomicBoolean();
    AtomicReference<InternalTelemetryVersion> versionRef = new AtomicReference<>();

    configure(extendedConfig(version), versionRef::set, () -> noopMeterProviderSet.set(true));

    assertThat(versionRef.get()).isEqualTo(expectedVersion);
    assertThat(noopMeterProviderSet.get()).isEqualTo(expectedVersion == null);
  }

  private static Stream<Arguments> internalTelemetryVersions() {
    return Stream.of(
        Arguments.argumentSet("unset", null, null),
        Arguments.argumentSet("legacy", "legacy", InternalTelemetryVersion.LEGACY),
        Arguments.argumentSet("latest", "latest", InternalTelemetryVersion.LATEST),
        Arguments.argumentSet("case insensitive", "LaTeSt", InternalTelemetryVersion.LATEST));
  }

  @Test
  void nonExtendedConfig() {
    assertThatThrownBy(
            () -> configure(DeclarativeConfigProperties.empty(), version -> {}, () -> {}))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Expected ExtendedDeclarativeConfigProperties");
  }

  @Test
  void invalidInternalTelemetryVersion() {
    assertThatThrownBy(() -> configure(extendedConfig("invalid"), version -> {}, () -> {}))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessage("Invalid sdk telemetry version: invalid");
  }

  private static void configure(
      DeclarativeConfigProperties config,
      Consumer<InternalTelemetryVersion> setVersion,
      Runnable setNoopMeterProvider) {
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
        PROTOCOL_HTTP_PROTOBUF,
        setVersion,
        setNoopMeterProvider);
  }

  private static ExtendedDeclarativeConfigProperties extendedConfig(@Nullable String version) {
    ExtendedDeclarativeConfigProperties config = mock(ExtendedDeclarativeConfigProperties.class);
    ConfigProvider configProvider = mock(ConfigProvider.class);
    DeclarativeConfigProperties sdkConfig = mock(DeclarativeConfigProperties.class);
    when(config.getConfigProvider()).thenReturn(configProvider);
    when(configProvider.getInstrumentationConfig("otel_sdk")).thenReturn(sdkConfig);
    when(sdkConfig.getString("internal_telemetry_version")).thenReturn(version);
    when(config.getStructured(eq("tls"), any(DeclarativeConfigProperties.class)))
        .thenReturn(DeclarativeConfigProperties.empty());
    return config;
  }
}
