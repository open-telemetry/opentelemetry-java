/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.SdkLoggerProviderBuilder;
import io.opentelemetry.sdk.logs.internal.SdkLoggerProviderUtil;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.SdkMeterProviderBuilder;
import io.opentelemetry.sdk.metrics.internal.SdkMeterProviderUtil;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.resources.internal.SdkResourceProvider;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SdkTracerProviderBuilder;
import io.opentelemetry.sdk.trace.internal.SdkTracerProviderUtil;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;

class ExtendedOpenTelemetrySdkTest {

  private static final Resource RESOURCE_A =
      Resource.create(Attributes.of(AttributeKey.stringKey("a"), "1"));
  private static final Resource RESOURCE_B =
      Resource.create(Attributes.of(AttributeKey.stringKey("b"), "2"));

  @Test
  void getSdkResourceProvider_defaultResources_returnsAutoWrapped() {
    ExtendedOpenTelemetrySdk sdk = buildExtended(null, null, null, null, null, null);

    assertThat(sdk.getSdkResourceProvider().getResource()).isEqualTo(Resource.getDefault());
  }

  @Test
  void getSdkResourceProvider_sameSdkResourceProviderOnAll_returnsIt() {
    SdkResourceProvider resourceProvider = SdkResourceProvider.create(RESOURCE_A);
    ExtendedOpenTelemetrySdk sdk =
        buildExtended(null, resourceProvider, null, resourceProvider, null, resourceProvider);

    assertThat(sdk.getSdkResourceProvider()).isSameAs(resourceProvider);
  }

  @Test
  void getSdkResourceProvider_sharedRefreshableProviderDoesNotReadSnapshots() {
    try (SdkResourceProvider shared =
            spy(
                SdkResourceProvider.builder()
                    .addDetector(() -> RESOURCE_A, Duration.ofMinutes(1))
                    .build());
        ExtendedOpenTelemetrySdk sdk = buildExtended(null, shared, null, shared, null, shared)) {
      assertThat(sdk.getSdkResourceProvider()).isSameAs(shared);
      verify(shared, never()).getResource();
    }
  }

  @Test
  void getSdkResourceProvider_distinctRefreshableProvidersWithEqualValuesCanDiverge() {
    try (SdkResourceProvider first =
            SdkResourceProvider.builder()
                .addDetector(() -> RESOURCE_A, Duration.ofMinutes(1))
                .build();
        SdkResourceProvider second =
            SdkResourceProvider.builder()
                .addDetector(() -> RESOURCE_A, Duration.ofMinutes(1))
                .build();
        ExtendedOpenTelemetrySdk sdk = buildExtended(null, first, null, second, null, first)) {
      assertThatThrownBy(sdk::getSdkResourceProvider).isInstanceOf(IllegalStateException.class);
    }
  }

  @Test
  void getSdkResourceProvider_equivalentAutoWrappedResources_returnsFirst() {
    // Distinct RP instances resolving to the same Resource: composite check is equal-by-Resource
    // so this must succeed.
    ExtendedOpenTelemetrySdk sdk =
        buildExtended(RESOURCE_A, null, RESOURCE_A, null, RESOURCE_A, null);

    assertThat(sdk.getSdkResourceProvider().getResource()).isEqualTo(RESOURCE_A);
  }

  @Test
  void getSdkResourceProvider_mismatchedResources_throws() {
    ExtendedOpenTelemetrySdk sdk =
        buildExtended(RESOURCE_A, null, RESOURCE_B, null, RESOURCE_A, null);

    assertThatThrownBy(sdk::getSdkResourceProvider)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("configured with different");
  }

  @Test
  void shutdown_sharesResultWithWrappedSdk() {
    ExtendedOpenTelemetrySdk sdk = buildExtended(null, null, null, null, null, null);
    assertThat(sdk.shutdown()).isSameAs(sdk.getDelegate().shutdown());
  }

  @Test
  void shutdown_stopsRegisteredResourceProviderOnExtendedSdk() throws Exception {
    AtomicInteger calls = new AtomicInteger();
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicBoolean interrupted = new AtomicBoolean();
    SdkResourceProvider registeredRp =
        SdkResourceProvider.builder()
            .addDetector(
                () -> {
                  if (calls.incrementAndGet() > 1) {
                    started.countDown();
                    try {
                      release.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                      interrupted.set(true);
                      Thread.currentThread().interrupt();
                    }
                  }
                  return RESOURCE_A;
                },
                Duration.ofMillis(1),
                "registered")
            .build();

    ExtendedOpenTelemetrySdk sdk =
        (ExtendedOpenTelemetrySdk)
            OpenTelemetrySdkBuilderUtil.addResourceProvider(
                    OpenTelemetrySdk.builder(), registeredRp)
                .build();

    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (started.getCount() > 0 && System.nanoTime() < deadline) {
      registeredRp.getResource();
    }
    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
    assertThat(sdk.shutdown().join(5, TimeUnit.SECONDS).isSuccess()).isTrue();
    assertThat(interrupted.get()).isTrue();
  }

  private static ExtendedOpenTelemetrySdk buildExtended(
      @Nullable Resource tracerResource,
      @Nullable SdkResourceProvider tracerRp,
      @Nullable Resource meterResource,
      @Nullable SdkResourceProvider meterRp,
      @Nullable Resource loggerResource,
      @Nullable SdkResourceProvider loggerRp) {
    SdkTracerProviderBuilder tracerBuilder = SdkTracerProvider.builder();
    if (tracerResource != null) {
      tracerBuilder.setResource(tracerResource);
    }
    if (tracerRp != null) {
      SdkTracerProviderUtil.setSdkResourceProvider(tracerBuilder, tracerRp);
    }
    SdkMeterProviderBuilder meterBuilder =
        SdkMeterProvider.builder().registerMetricReader(InMemoryMetricReader.create());
    if (meterResource != null) {
      meterBuilder.setResource(meterResource);
    }
    if (meterRp != null) {
      SdkMeterProviderUtil.setSdkResourceProvider(meterBuilder, meterRp);
    }
    SdkLoggerProviderBuilder loggerBuilder = SdkLoggerProvider.builder();
    if (loggerResource != null) {
      loggerBuilder.setResource(loggerResource);
    }
    if (loggerRp != null) {
      SdkLoggerProviderUtil.setSdkResourceProvider(loggerBuilder, loggerRp);
    }
    return (ExtendedOpenTelemetrySdk)
        OpenTelemetrySdk.builder()
            .setTracerProvider(tracerBuilder.build())
            .setMeterProvider(meterBuilder.build())
            .setLoggerProvider(loggerBuilder.build())
            .build();
  }
}
