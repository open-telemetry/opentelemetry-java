/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import io.opentelemetry.api.config.DeclarativeConfigException;
import io.opentelemetry.api.config.DeclarativeConfigProperties;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.common.ComponentLoader;
import io.opentelemetry.sdk.autoconfigure.spi.declarativeconfig.ComponentProvider;
import io.opentelemetry.sdk.common.InternalTelemetryVersion;
import io.opentelemetry.sdk.resources.Resource;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class DeclarativeConfigContextTest {

  private final ComponentLoader componentLoader =
      spy(ComponentLoader.forClassLoader(getClass().getClassLoader()));
  private final DeclarativeConfigContext context = new DeclarativeConfigContext(componentLoader);

  @Test
  @SuppressWarnings("deprecation")
  void componentProvidersCached() {
    // First loadComponent call should load providers
    assertThatThrownBy(() ->
            context.loadComponent(
                Resource.class,
                ConfigKeyValue.of(
                    "nonexistent",
                    YamlDeclarativeConfigProperties.create(
                        Collections.emptyMap(), componentLoader))))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessageContaining("No component provider detected");

    // Second loadComponent call should use cached providers, not reload
    assertThatThrownBy(() ->
            context.loadComponent(
                Resource.class,
                ConfigKeyValue.of(
                    "another",
                    YamlDeclarativeConfigProperties.create(
                        Collections.emptyMap(), componentLoader))))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessageContaining("No component provider detected");

    // Verify spiHelper.load() was only called once
    verify(componentLoader, times(1)).load(ComponentProvider.class);
    verify(componentLoader, times(1))
        .load(io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider.class);
  }

  @Test
  @SuppressWarnings("deprecation")
  void legacyComponentProviderWithoutIncubatorThrows() {
    assertThat(DeclarativeConfigContext.INCUBATOR_AVAILABLE).isFalse();
    io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider provider =
        new io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider() {
          @Override
          public Class<?> getType() {
            return Resource.class;
          }

          @Override
          public String getName() {
            return "legacy-without-incubator";
          }

          @Override
          public Object create(
              io.opentelemetry.api.incubator.config.DeclarativeConfigProperties config) {
            throw new AssertionError("Legacy provider must not be invoked without incubator");
          }
        };
    doReturn(Collections.singletonList(provider))
        .when(componentLoader)
        .load(io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider.class);

    assertThatThrownBy(() ->
            context.loadComponent(
                Resource.class,
                ConfigKeyValue.of(
                    "legacy-without-incubator",
                    YamlDeclarativeConfigProperties.create(
                        Collections.emptyMap(), componentLoader))))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasCauseInstanceOf(IllegalStateException.class)
        .hasRootCauseMessage(
            "Legacy ComponentProvider "
                + provider.getClass().getName()
                + " requires opentelemetry-api-incubator on the classpath");
  }

  @Test
  void componentConfigForwardsTypeIntrospection() {
    AtomicReference<DeclarativeConfigProperties> received = new AtomicReference<>();
    ComponentProvider provider =
        new ComponentProvider() {
          @Override
          public Class<?> getType() {
            return Resource.class;
          }

          @Override
          public String getName() {
            return "test";
          }

          @Override
          public Object create(DeclarativeConfigProperties config) {
            received.set(config);
            return Resource.empty();
          }
        };
    doReturn(Collections.singletonList(provider))
        .when(componentLoader)
        .load(ComponentProvider.class);

    Map<String, Object> properties = new HashMap<>();
    properties.put("str_key", "value");
    properties.put("bool_key", true);
    properties.put("int_key", 1);
    properties.put("double_key", 1.5);
    context.loadComponent(
        Resource.class,
        ConfigKeyValue.of(
            "test", YamlDeclarativeConfigProperties.create(properties, componentLoader)));

    DeclarativeConfigProperties config = received.get();
    assertThat(config).isNotNull();
    assertThat(config.isString("str_key")).isTrue();
    assertThat(config.isBoolean("bool_key")).isTrue();
    assertThat(config.isInt("int_key")).isTrue();
    assertThat(config.isLong("int_key")).isTrue();
    assertThat(config.isDouble("double_key")).isTrue();
    assertThat(config.isString("int_key")).isFalse();
  }

  @Test
  void componentProviderUnexpectedComponentType() {
    ComponentProvider provider =
        new ComponentProvider() {
          @Override
          public Class<?> getType() {
            return Resource.class;
          }

          @Override
          public String getName() {
            return "bad-type";
          }

          @Override
          public Object create(DeclarativeConfigProperties config) {
            return "not-a-resource";
          }
        };

    doReturn(Collections.singletonList(provider))
        .when(componentLoader)
        .load(ComponentProvider.class);

    assertThatThrownBy(() ->
            context.loadComponent(
                Resource.class,
                ConfigKeyValue.of(
                    "bad-type",
                    YamlDeclarativeConfigProperties.create(
                        Collections.emptyMap(), componentLoader))))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessageStartingWith(
            "Error configuring io.opentelemetry.sdk.resources.Resource with name \"bad-type\"")
        .hasCauseInstanceOf(DeclarativeConfigException.class)
        .hasRootCauseMessage(
            "Error configuring io.opentelemetry.sdk.resources.Resource with name \"bad-type\". Component provider "
                + provider.getClass().getName()
                + " returned an unexpected component type: java.lang.String");
  }

  @Test
  void componentProviderThrowsExceptionWrapped() {
    ComponentProvider provider =
        new ComponentProvider() {
          @Override
          public Class<?> getType() {
            return Resource.class;
          }

          @Override
          public String getName() {
            return "throws-error";
          }

          @Override
          public Object create(DeclarativeConfigProperties config) {
            throw new IllegalStateException("initialization failure");
          }
        };

    doReturn(Collections.singletonList(provider))
        .when(componentLoader)
        .load(ComponentProvider.class);

    assertThatThrownBy(() ->
            context.loadComponent(
                Resource.class,
                ConfigKeyValue.of(
                    "throws-error",
                    YamlDeclarativeConfigProperties.create(
                        Collections.emptyMap(), componentLoader))))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessageStartingWith(
            "Error configuring io.opentelemetry.sdk.resources.Resource with name \"throws-error\"")
        .hasCauseInstanceOf(IllegalStateException.class);
  }

  @Test
  void setInternalTelemetry_noConfiguration() {
    AtomicReference<MeterProvider> meterProviderRef = new AtomicReference<>();
    AtomicReference<InternalTelemetryVersion> versionRef = new AtomicReference<>();

    context.setInternalTelemetry(supplier -> meterProviderRef.set(supplier.get()), versionRef::set);

    assertThat(meterProviderRef.get()).isSameAs(MeterProvider.noop());
    assertThat(versionRef.get()).isNull();
  }

  @ParameterizedTest
  @MethodSource("internalTelemetryVersions")
  void setInternalTelemetry(
      @Nullable String version, @Nullable InternalTelemetryVersion expectedVersion) {
    context.setModelProperties(internalTelemetryProperties(version));
    MeterProvider meterProvider = mock(MeterProvider.class);
    context.setMeterProvider(meterProvider);
    AtomicReference<MeterProvider> meterProviderRef = new AtomicReference<>();
    AtomicReference<InternalTelemetryVersion> versionRef = new AtomicReference<>();

    context.setInternalTelemetry(supplier -> meterProviderRef.set(supplier.get()), versionRef::set);

    assertThat(versionRef.get()).isEqualTo(expectedVersion);
    assertThat(meterProviderRef.get())
        .isSameAs(expectedVersion == null ? MeterProvider.noop() : meterProvider);
  }

  private static Stream<Arguments> internalTelemetryVersions() {
    return Stream.of(
        Arguments.argumentSet("unset", null, null),
        Arguments.argumentSet("legacy", "legacy", InternalTelemetryVersion.LEGACY),
        Arguments.argumentSet("latest", "latest", InternalTelemetryVersion.LATEST),
        Arguments.argumentSet("case insensitive", "LaTeSt", InternalTelemetryVersion.LATEST));
  }

  @Test
  void setInternalTelemetry_invalidVersion() {
    context.setModelProperties(internalTelemetryProperties("invalid"));

    assertThatThrownBy(() -> context.setInternalTelemetry(supplier -> {}, version -> {}))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessage("Invalid sdk telemetry version: invalid");
  }

  private DeclarativeConfigProperties internalTelemetryProperties(@Nullable String version) {
    Map<String, String> sdkProperties =
        version == null
            ? Collections.emptyMap()
            : Collections.singletonMap("internal_telemetry_version", version);
    return YamlDeclarativeConfigProperties.create(
        Collections.singletonMap(
            "instrumentation/development",
            Collections.singletonMap("java", Collections.singletonMap("otel_sdk", sdkProperties))),
        componentLoader);
  }
}
