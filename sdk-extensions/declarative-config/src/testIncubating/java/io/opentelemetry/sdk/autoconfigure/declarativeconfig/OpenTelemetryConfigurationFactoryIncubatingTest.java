/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.incubator.ExtendedOpenTelemetry;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.internal.ExtendedOpenTelemetrySdk;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class OpenTelemetryConfigurationFactoryIncubatingTest {

  @ParameterizedTest
  @MethodSource("sdkModes")
  void create_preservesInstrumentationConfig(boolean disabled) {
    String yaml =
        "file_format: \"1.2\"\n"
            + "disabled: "
            + disabled
            + "\n"
            + "instrumentation/development:\n"
            + "  java:\n"
            + "    example:\n"
            + "      flag: true\n";

    try (OpenTelemetrySdk sdk =
        DeclarativeConfiguration.parseAndCreate(
                new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)))
            .getSdk()) {
      assertThat(sdk).isInstanceOf(ExtendedOpenTelemetrySdk.class);
      assertThat(
              ((ExtendedOpenTelemetry) sdk)
                  .getConfigProvider()
                  .getInstrumentationConfig("example")
                  .getBoolean("flag"))
          .isTrue();
    }
  }

  private static Stream<Arguments> sdkModes() {
    return Stream.of(
        Arguments.argumentSet("enabled", false), Arguments.argumentSet("disabled", true));
  }
}
