/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.incubator.ExtendedOpenTelemetry;
import io.opentelemetry.api.incubator.config.ConfigProvider;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.internal.ExtendedOpenTelemetrySdk;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * Validates that {@link DeclarativeConfigResult#getSdk()} preserves the {@link
 * ExtendedOpenTelemetrySdk} runtime subtype when {@code opentelemetry-api-incubator} is present on
 * the classpath so callers can explicitly cast to {@link ExtendedOpenTelemetry}.
 */
class PublicApiUsageIncubatingTest {

  @Test
  void parseAndCreate_preservesExtendedOpenTelemetrySdkWhenIncubatorAvailable() {
    String yaml =
        "file_format: \"1.2\"\n"
            + "resource:\n"
            + "  attributes:\n"
            + "    - name: service.name\n"
            + "      value: test-service\n"
            + "instrumentation/development:\n"
            + "  java:\n"
            + "    example:\n"
            + "      flag: true\n";
    InputStream inputStream = new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8));

    DeclarativeConfigResult result = DeclarativeConfiguration.parseAndCreate(inputStream);
    OpenTelemetrySdk sdk = result.getSdk();
    try {
      assertThat(sdk)
          .isInstanceOf(ExtendedOpenTelemetry.class)
          .isInstanceOf(ExtendedOpenTelemetrySdk.class);
      assertThat(result.getResource().getAttribute(AttributeKey.stringKey("service.name")))
          .isEqualTo("test-service");

      ConfigProvider configProvider = ((ExtendedOpenTelemetry) sdk).getConfigProvider();
      assertThat(configProvider.getInstrumentationConfig("example").getBoolean("flag")).isTrue();
    } finally {
      sdk.close();
    }
  }
}
