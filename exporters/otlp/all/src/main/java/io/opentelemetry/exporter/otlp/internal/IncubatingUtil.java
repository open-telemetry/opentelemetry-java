/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.exporter.otlp.internal;

import io.opentelemetry.api.config.DeclarativeConfigException;
import io.opentelemetry.api.config.DeclarativeConfigProperties;
import io.opentelemetry.api.incubator.config.ConfigProvider;
import io.opentelemetry.sdk.autoconfigure.spi.internal.ExtendedDeclarativeConfigProperties;
import io.opentelemetry.sdk.common.InternalTelemetryVersion;
import java.util.Locale;
import javax.annotation.Nullable;

/**
 * Utilities for interacting with {@code io.opentelemetry:opentelemetry-api-incubator}, which is not
 * guaranteed to be present on the classpath. For all methods, callers MUST first separately
 * reflectively confirm that the incubator is available on the classpath.
 */
final class IncubatingUtil {

  @Nullable
  static InternalTelemetryVersion getInternalTelemetryVersion(
      DeclarativeConfigProperties baseConfig) {
    checkArgument(
        baseConfig instanceof ExtendedDeclarativeConfigProperties,
        "Expected ExtendedDeclarativeConfigProperties");
    ExtendedDeclarativeConfigProperties config = (ExtendedDeclarativeConfigProperties) baseConfig;
    ConfigProvider configProvider = config.getConfigProvider();
    String internalTelemetryVersion =
        configProvider.getInstrumentationConfig("otel_sdk").getString("internal_telemetry_version");
    if (internalTelemetryVersion == null) {
      return null;
    }
    switch (internalTelemetryVersion.toLowerCase(Locale.ROOT)) {
      case "legacy":
        return InternalTelemetryVersion.LEGACY;
      case "latest":
        return InternalTelemetryVersion.LATEST;
      default:
        throw new DeclarativeConfigException(
            "Invalid sdk telemetry version: " + internalTelemetryVersion);
    }
  }

  private static void checkArgument(boolean isValid, String message) {
    if (!isValid) {
      throw new IllegalArgumentException(message);
    }
  }

  private IncubatingUtil() {}
}
