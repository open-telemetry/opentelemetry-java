/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure;

import static io.opentelemetry.sdk.testing.assertj.OpenTelemetryAssertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

import io.opentelemetry.api.config.DeclarativeConfigProperties;
import io.opentelemetry.exporter.logging.LoggingSpanExporter;
import io.opentelemetry.internal.testing.CleanupExtension;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.internal.OpenTelemetrySdkBuilderUtil;
import io.opentelemetry.sdk.internal.SdkConfigProvider;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.SdkLoggerProviderBuilder;
import io.opentelemetry.sdk.logs.internal.SdkLoggerProviderUtil;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.SdkMeterProviderBuilder;
import io.opentelemetry.sdk.metrics.internal.SdkMeterProviderUtil;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.resources.internal.SdkResourceProvider;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SdkTracerProviderBuilder;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.internal.SdkTracerProviderUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class DeclarativeConfigurationSpiTest {

  @RegisterExtension private static final CleanupExtension cleanup = new CleanupExtension();

  @Test
  void configFromSpi() {
    SdkResourceProvider expectedResourceProvider =
        SdkResourceProvider.builder()
            .addConstantResource(Resource.getDefault(), "default")
            .addConstantResource(Resource.empty(), "test")
            .addConstantResource(
                Resource.builder().put("service.name", "test").build(), "attributes")
            .build();
    SdkMeterProviderBuilder expectedMeterBuilder = SdkMeterProvider.builder();
    SdkMeterProviderUtil.setSdkResourceProvider(expectedMeterBuilder, expectedResourceProvider);
    SdkLoggerProviderBuilder expectedLoggerBuilder = SdkLoggerProvider.builder();
    SdkLoggerProviderUtil.setSdkResourceProvider(expectedLoggerBuilder, expectedResourceProvider);
    SdkTracerProviderBuilder expectedTracerBuilder =
        SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(LoggingSpanExporter.create()));
    SdkTracerProviderUtil.setSdkResourceProvider(expectedTracerBuilder, expectedResourceProvider);
    OpenTelemetrySdk expectedSdk =
        OpenTelemetrySdkBuilderUtil.setConfigProvider(
                OpenTelemetrySdk.builder()
                    .setMeterProvider(expectedMeterBuilder.build())
                    .setLoggerProvider(expectedLoggerBuilder.build())
                    .setTracerProvider(expectedTracerBuilder.build()),
                SdkConfigProvider.create(DeclarativeConfigProperties.empty()))
            .build();
    cleanup.addCloseable(expectedSdk);
    AutoConfiguredOpenTelemetrySdkBuilder builder = spy(AutoConfiguredOpenTelemetrySdk.builder());
    Thread thread = new Thread();
    doReturn(thread).when(builder).shutdownHook(any());

    AutoConfiguredOpenTelemetrySdk autoConfiguredOpenTelemetrySdk = builder.build();
    cleanup.addCloseable(autoConfiguredOpenTelemetrySdk.getOpenTelemetrySdk());

    assertThat(autoConfiguredOpenTelemetrySdk.getOpenTelemetrySdk().toString())
        .isEqualTo(expectedSdk.toString());

    assertThat(TestResourceDetector.initialized).isTrue();
  }
}
