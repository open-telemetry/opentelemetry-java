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
import static org.mockito.Mockito.when;

import io.opentelemetry.api.config.DeclarativeConfigException;
import io.opentelemetry.api.config.DeclarativeConfigProperties;
import io.opentelemetry.api.incubator.config.ConfigProvider;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.common.ComponentLoader;
import io.opentelemetry.sdk.autoconfigure.spi.declarativeconfig.ComponentProvider;
import io.opentelemetry.sdk.autoconfigure.spi.internal.ExtendedDeclarativeConfigProperties;
import io.opentelemetry.sdk.common.InternalTelemetryVersion;
import io.opentelemetry.sdk.resources.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class DeclarativeConfigContextIncubatingTest {

  private final ComponentLoader componentLoader =
      spy(ComponentLoader.forClassLoader(getClass().getClassLoader()));
  private final DeclarativeConfigContext context = new DeclarativeConfigContext(componentLoader);

  @Test
  @SuppressWarnings("deprecation")
  void legacyComponentProviderLoaded() {
    Resource expectedResource = Resource.builder().put("source", "legacy").build();
    io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider legacyProvider =
        new io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider() {
          @Override
          public Class<?> getType() {
            return Resource.class;
          }

          @Override
          public String getName() {
            return "legacy-test";
          }

          @Override
          public Object create(
              io.opentelemetry.api.incubator.config.DeclarativeConfigProperties config) {
            assertThat(config).isInstanceOf(LegacyYamlDeclarativeConfigProperties.class);
            return expectedResource;
          }
        };

    doReturn(Collections.singletonList(legacyProvider))
        .when(componentLoader)
        .load(io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider.class);

    Resource resource =
        context.loadComponent(
            Resource.class,
            ConfigKeyValue.of(
                "legacy-test",
                YamlDeclarativeConfigProperties.create(Collections.emptyMap(), componentLoader)));

    assertThat(resource).isSameAs(expectedResource);
  }

  @Test
  @SuppressWarnings("deprecation")
  void legacyComponentProviderConflictWhenModernProviderExists() {
    Resource modernResource = Resource.builder().put("source", "modern").build();
    Resource legacyResource = Resource.builder().put("source", "legacy").build();

    ComponentProvider modernProvider =
        new ComponentProvider() {
          @Override
          public Class<?> getType() {
            return Resource.class;
          }

          @Override
          public String getName() {
            return "duplicate-test";
          }

          @Override
          public Object create(DeclarativeConfigProperties config) {
            assertThat(config).isInstanceOf(ExtendedDeclarativeConfigProperties.class);
            return modernResource;
          }
        };

    io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider legacyProvider =
        new io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider() {
          @Override
          public Class<?> getType() {
            return Resource.class;
          }

          @Override
          public String getName() {
            return "duplicate-test";
          }

          @Override
          public Object create(
              io.opentelemetry.api.incubator.config.DeclarativeConfigProperties config) {
            return legacyResource;
          }
        };

    doReturn(Collections.singletonList(modernProvider))
        .when(componentLoader)
        .load(ComponentProvider.class);
    doReturn(Collections.singletonList(legacyProvider))
        .when(componentLoader)
        .load(io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider.class);

    assertThatThrownBy(() ->
            context.loadComponent(
                Resource.class,
                ConfigKeyValue.of(
                    "duplicate-test",
                    YamlDeclarativeConfigProperties.create(
                        Collections.emptyMap(), componentLoader))))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessageContaining("Component provider conflict. Multiple providers detected for");
  }

  @Test
  @SuppressWarnings("deprecation")
  void legacyComponentProviderConflictWhenMultipleLegacyProvidersExist() {
    Resource legacyResource1 = Resource.builder().put("source", "legacy1").build();
    Resource legacyResource2 = Resource.builder().put("source", "legacy2").build();

    io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider legacyProvider1 =
        new io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider() {
          @Override
          public Class<?> getType() {
            return Resource.class;
          }

          @Override
          public String getName() {
            return "duplicate-legacy";
          }

          @Override
          public Object create(
              io.opentelemetry.api.incubator.config.DeclarativeConfigProperties config) {
            return legacyResource1;
          }
        };

    io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider legacyProvider2 =
        new io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider() {
          @Override
          public Class<?> getType() {
            return Resource.class;
          }

          @Override
          public String getName() {
            return "duplicate-legacy";
          }

          @Override
          public Object create(
              io.opentelemetry.api.incubator.config.DeclarativeConfigProperties config) {
            return legacyResource2;
          }
        };

    doReturn(Arrays.asList(legacyProvider1, legacyProvider2))
        .when(componentLoader)
        .load(io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider.class);

    assertThatThrownBy(() ->
            context.loadComponent(
                Resource.class,
                ConfigKeyValue.of(
                    "duplicate-legacy",
                    YamlDeclarativeConfigProperties.create(
                        Collections.emptyMap(), componentLoader))))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessageContaining("Component provider conflict. Multiple providers detected for");
  }

  @Test
  void setInternalTelemetry_legacy() {
    ConfigProvider configProvider = mock(ConfigProvider.class);
    DeclarativeConfigProperties otelSdkProps = mock(DeclarativeConfigProperties.class);
    when(configProvider.getInstrumentationConfig("otel_sdk")).thenReturn(otelSdkProps);
    when(otelSdkProps.getString("internal_telemetry_version")).thenReturn("legacy");

    DeclarativeConfigContext ctx = new DeclarativeConfigContext(componentLoader);
    ctx.setConfigProvider(configProvider);

    AtomicReference<InternalTelemetryVersion> versionRef = new AtomicReference<>();
    ctx.setInternalTelemetry(supplier -> {}, versionRef::set);

    assertThat(versionRef.get()).isEqualTo(InternalTelemetryVersion.LEGACY);
  }

  @Test
  void setInternalTelemetry_invalid() {
    ConfigProvider configProvider = mock(ConfigProvider.class);
    DeclarativeConfigProperties otelSdkProps = mock(DeclarativeConfigProperties.class);
    when(configProvider.getInstrumentationConfig("otel_sdk")).thenReturn(otelSdkProps);
    when(otelSdkProps.getString("internal_telemetry_version")).thenReturn("invalid_ver");

    DeclarativeConfigContext ctx = new DeclarativeConfigContext(componentLoader);
    ctx.setConfigProvider(configProvider);

    assertThatThrownBy(() -> ctx.setInternalTelemetry(supplier -> {}, version -> {}))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessageContaining("Invalid sdk telemetry version: invalid_ver");
  }

  @Test
  void setInternalTelemetry_latest() {
    ConfigProvider configProvider = mock(ConfigProvider.class);
    DeclarativeConfigProperties otelSdkProps = mock(DeclarativeConfigProperties.class);
    when(configProvider.getInstrumentationConfig("otel_sdk")).thenReturn(otelSdkProps);
    when(otelSdkProps.getString("internal_telemetry_version")).thenReturn("latest");

    DeclarativeConfigContext ctx = new DeclarativeConfigContext(componentLoader);
    ctx.setConfigProvider(configProvider);

    AtomicReference<InternalTelemetryVersion> versionRef = new AtomicReference<>();
    ctx.setInternalTelemetry(supplier -> {}, versionRef::set);

    assertThat(versionRef.get()).isEqualTo(InternalTelemetryVersion.LATEST);
  }

  @Test
  void setInternalTelemetry_unsetWithConfigProvider() {
    ConfigProvider configProvider = mock(ConfigProvider.class);
    DeclarativeConfigProperties otelSdkProps = mock(DeclarativeConfigProperties.class);
    when(configProvider.getInstrumentationConfig("otel_sdk")).thenReturn(otelSdkProps);
    when(otelSdkProps.getString("internal_telemetry_version")).thenReturn(null);

    DeclarativeConfigContext ctx = new DeclarativeConfigContext(componentLoader);
    ctx.setConfigProvider(configProvider);

    AtomicReference<MeterProvider> meterProviderRef = new AtomicReference<>();
    AtomicReference<InternalTelemetryVersion> versionRef = new AtomicReference<>();
    ctx.setInternalTelemetry(supplier -> meterProviderRef.set(supplier.get()), versionRef::set);

    assertThat(meterProviderRef.get()).isSameAs(MeterProvider.noop());
    assertThat(versionRef.get()).isNull();
  }

  @Test
  void extendedDeclarativeConfigPropertiesDelegatesAllMethods() {
    ConfigProvider configProvider = mock(ConfigProvider.class);
    DeclarativeConfigContext ctx = new DeclarativeConfigContext(componentLoader);
    ctx.setConfigProvider(configProvider);

    AtomicReference<DeclarativeConfigProperties> captured = new AtomicReference<>();
    ComponentProvider provider =
        new ComponentProvider() {
          @Override
          public Class<?> getType() {
            return Resource.class;
          }

          @Override
          public String getName() {
            return "extended-test";
          }

          @Override
          public Object create(DeclarativeConfigProperties config) {
            captured.set(config);
            return Resource.empty();
          }
        };
    doReturn(Collections.singletonList(provider))
        .when(componentLoader)
        .load(ComponentProvider.class);

    Map<String, Object> props = new HashMap<>();
    props.put("str", "val");
    props.put("bool", true);
    props.put("int", 42);
    props.put("long", 123L);
    props.put("double", 3.14);
    props.put("list", Arrays.asList("a", "b"));
    props.put("nested", Collections.singletonMap("inner", "nested_val"));
    props.put("nested_list", Collections.singletonList(Collections.singletonMap("entry", "value")));

    ctx.loadComponent(
        Resource.class,
        ConfigKeyValue.of(
            "extended-test", YamlDeclarativeConfigProperties.create(props, componentLoader)));

    ExtendedDeclarativeConfigProperties extended =
        (ExtendedDeclarativeConfigProperties) captured.get();
    assertThat(extended).isNotNull();
    assertThat(extended.getConfigProvider()).isSameAs(configProvider);
    assertThat(extended.getString("str")).isEqualTo("val");
    assertThat(extended.getBoolean("bool")).isTrue();
    assertThat(extended.getInt("int")).isEqualTo(42);
    assertThat(extended.getLong("long")).isEqualTo(123L);
    assertThat(extended.getDouble("double")).isEqualTo(3.14);
    assertThat(extended.isString("str")).isTrue();
    assertThat(extended.isBoolean("bool")).isTrue();
    assertThat(extended.isInt("int")).isTrue();
    assertThat(extended.isLong("long")).isTrue();
    assertThat(extended.isDouble("double")).isTrue();
    assertThat(extended.getScalarList("list", String.class)).containsExactly("a", "b");
    assertThat(extended.getStructured("nested").getString("inner")).isEqualTo("nested_val");
    assertThat(extended.getStructuredList("nested_list")).hasSize(1);
    assertThat(extended.getPropertyKeys())
        .containsExactlyInAnyOrder(
            "str", "bool", "int", "long", "double", "list", "nested", "nested_list");
    assertThat(extended.getComponentLoader()).isSameAs(componentLoader);
    assertThat(extended.toString()).startsWith("ExtendedDeclarativeConfigPropertiesImpl{");
  }

  @Test
  void legacyComponentProviderWithoutIncubatorThrows() throws Exception {
    ClassLoader withoutIncubatorLoader =
        new ClassLoader(getClass().getClassLoader()) {
          @Override
          protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith("io.opentelemetry.api.incubator.")) {
              throw new ClassNotFoundException(name);
            }
            if (name.startsWith("io.opentelemetry.sdk.autoconfigure.declarativeconfig.")) {
              synchronized (this) {
                Class<?> clazz = findLoadedClass(name);
                if (clazz == null) {
                  try (InputStream is =
                      getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                    if (is != null) {
                      byte[] bytes = readBytes(is);
                      clazz = defineClass(name, bytes, 0, bytes.length);
                    }
                  } catch (IOException e) {
                    throw new ClassNotFoundException(name, e);
                  }
                }
                if (clazz != null) {
                  if (resolve) {
                    resolveClass(clazz);
                  }
                  return clazz;
                }
              }
            }
            return super.loadClass(name, resolve);
          }
        };

    Class<?> runnerClass =
        withoutIncubatorLoader.loadClass(LegacyWithoutIncubatorRunner.class.getName());
    Runnable runner = (Runnable) runnerClass.getDeclaredConstructor().newInstance();
    runner.run();
  }

  private static byte[] readBytes(InputStream inputStream) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buffer = new byte[1024];
    int readCount;
    while ((readCount = inputStream.read(buffer, 0, buffer.length)) != -1) {
      out.write(buffer, 0, readCount);
    }
    return out.toByteArray();
  }

  public static class LegacyWithoutIncubatorRunner implements Runnable {

    public LegacyWithoutIncubatorRunner() {}

    @Override
    @SuppressWarnings("deprecation")
    public void run() {
      io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider legacyProvider =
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
              return Resource.empty();
            }
          };
      ComponentLoader componentLoader =
          new ComponentLoader() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> Iterable<T> load(Class<T> spiClass) {
              if (spiClass
                  == io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider.class) {
                return Collections.singletonList((T) legacyProvider);
              }
              return Collections.emptyList();
            }
          };
      DeclarativeConfigContext context = new DeclarativeConfigContext(componentLoader);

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
                  + legacyProvider.getClass().getName()
                  + " requires opentelemetry-api-incubator on the classpath");
    }
  }
}
