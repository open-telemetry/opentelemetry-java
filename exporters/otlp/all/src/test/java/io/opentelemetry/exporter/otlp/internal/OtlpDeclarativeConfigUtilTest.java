/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.exporter.otlp.internal;

import static io.opentelemetry.exporter.otlp.internal.OtlpConfigUtil.PROTOCOL_HTTP_PROTOBUF;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.opentelemetry.api.config.DeclarativeConfigProperties;
import io.opentelemetry.common.ComponentLoader;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigurationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class OtlpDeclarativeConfigUtilTest {

  @Test
  void incubatorIsAbsentFromDefaultClasspath() {
    assertThatThrownBy(() -> Class.forName("io.opentelemetry.api.incubator.config.ConfigProvider"))
        .isInstanceOf(ClassNotFoundException.class);
  }

  @Test
  void configureOtlpExporterBuilder_withoutIncubator_setsNoopMeterProvider() {
    DeclarativeConfigProperties config = DeclarativeConfigProperties.empty();
    AtomicReference<ComponentLoader> componentLoaderRef = new AtomicReference<>();
    AtomicBoolean noopMeterProviderSet = new AtomicBoolean(false);
    AtomicBoolean internalTelemetryVersionSet = new AtomicBoolean(false);

    OtlpDeclarativeConfigUtil.configureOtlpExporterBuilder(
        "spans",
        config,
        componentLoaderRef::set,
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
        version -> internalTelemetryVersionSet.set(true),
        () -> noopMeterProviderSet.set(true));

    assertThat(componentLoaderRef.get()).isSameAs(config.getComponentLoader());
    assertThat(noopMeterProviderSet.get()).isTrue();
    assertThat(internalTelemetryVersionSet.get()).isFalse();
  }

  @Test
  void getOtlpHttpProtocol_unsupportedEncoding_throws() {
    DeclarativeConfigProperties config =
        mock(DeclarativeConfigProperties.class, CALLS_REAL_METHODS);
    when(config.getString("encoding")).thenReturn("foo");

    assertThatThrownBy(() -> OtlpDeclarativeConfigUtil.getOtlpHttpProtocol(config))
        .isInstanceOf(ConfigurationException.class)
        .hasMessage("Unsupported OTLP HTTP encoding: foo");
  }
}
