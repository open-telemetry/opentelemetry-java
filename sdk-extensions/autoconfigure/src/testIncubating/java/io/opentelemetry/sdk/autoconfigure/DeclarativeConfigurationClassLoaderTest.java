/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.config.DeclarativeConfigProperties;
import io.opentelemetry.common.ComponentLoader;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.DeclarativeConfiguration;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.DeclarativeConfigurationProvider;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.OpenTelemetryConfigurationModel;
import io.opentelemetry.sdk.autoconfigure.spi.internal.DefaultConfigProperties;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.stream.Stream;
import javax.annotation.Nullable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class DeclarativeConfigurationClassLoaderTest {

  @ParameterizedTest
  @MethodSource("startupModes")
  void discoversParserAndMapperWithIsolatedSdk(boolean fromSpi, @TempDir Path tempDir)
      throws Exception {
    String[] entries = System.getProperty("java.class.path").split(File.pathSeparator);
    URL[] sdkClasspath = new URL[entries.length + 1];
    for (int i = 0; i < entries.length; i++) {
      sdkClasspath[i] = new File(entries[i]).toURI().toURL();
    }
    sdkClasspath[entries.length] = tempDir.toUri().toURL();

    Path configFile = tempDir.resolve("otel.yaml");
    if (fromSpi) {
      Path service =
          tempDir.resolve("META-INF/services/" + DeclarativeConfigurationProvider.class.getName());
      Files.createDirectories(service.getParent());
      Files.write(
          service,
          Collections.singletonList(ConstructorParsingProvider.class.getName()),
          StandardCharsets.UTF_8);
    } else {
      Files.write(configFile, Startup.YAML.getBytes(StandardCharsets.UTF_8));
    }

    URL[] apiClasspath = {
      locationOf(DeclarativeConfigProperties.class),
      locationOf(Context.class),
      locationOf(ComponentLoader.class)
    };
    try (URLClassLoader apiLoader =
            new URLClassLoader(apiClasspath, ClassLoader.getSystemClassLoader().getParent());
        URLClassLoader sdkLoader = new URLClassLoader(sdkClasspath, apiLoader)) {
      assertThat(sdkLoader.loadClass(DeclarativeConfigProperties.class.getName()).getClassLoader())
          .isSameAs(apiLoader);
      Object serviceName =
          sdkLoader
              .loadClass(Startup.class.getName())
              .getMethod("initialize", String.class)
              .invoke(null, fromSpi ? null : configFile.toString());
      assertThat(serviceName).isEqualTo("isolated");
    }
  }

  static Stream<Arguments> startupModes() {
    return Stream.of(
        Arguments.argumentSet("configuration file", false),
        Arguments.argumentSet("provider parses in its constructor", true));
  }

  private static URL locationOf(Class<?> type) {
    return type.getProtectionDomain().getCodeSource().getLocation();
  }

  public static final class Startup {
    static final String YAML =
        "file_format: \"1.2\"\n"
            + "resource:\n"
            + "  attributes:\n"
            + "    - name: service.name\n"
            + "      value: isolated\n"
            + "instrumentation/development:\n"
            + "  java:\n"
            + "    example:\n"
            + "      enabled: true\n";

    @Nullable
    public static String initialize(@Nullable String configFile) {
      AutoConfiguredOpenTelemetrySdkBuilder builder =
          AutoConfiguredOpenTelemetrySdk.builder().disableShutdownHook();
      builder.setConfig(
          DefaultConfigProperties.createFromMap(
              configFile == null
                  ? Collections.emptyMap()
                  : Collections.singletonMap("otel.config.file", configFile)));
      AutoConfiguredOpenTelemetrySdk configured = builder.build();
      try (OpenTelemetrySdk sdk = configured.getOpenTelemetrySdk()) {
        return configured.getResource().getAttribute(AttributeKey.stringKey("service.name"));
      }
    }

    private Startup() {}
  }

  public static final class ConstructorParsingProvider implements DeclarativeConfigurationProvider {
    private final OpenTelemetryConfigurationModel model;

    public ConstructorParsingProvider() {
      model =
          DeclarativeConfiguration.parse(
              new ByteArrayInputStream(Startup.YAML.getBytes(StandardCharsets.UTF_8)));
    }

    @Override
    public OpenTelemetryConfigurationModel getConfigurationModel() {
      return model;
    }
  }
}
