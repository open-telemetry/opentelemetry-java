/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.internal;

import io.opentelemetry.sdk.OpenTelemetrySdkBuilder;
import io.opentelemetry.sdk.resources.internal.SdkResourceProvider;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * A collection of methods that allow use of experimental features prior to availability in public
 * APIs.
 *
 * <p>This class is internal and experimental. Its APIs are unstable and can change at any time. Its
 * APIs (or a version of them) may be promoted to the public stable API in the future, but no
 * guarantees are made.
 */
public final class OpenTelemetrySdkBuilderUtil {

  private OpenTelemetrySdkBuilderUtil() {}

  /** Reflectively set the {@link SdkConfigProvider} on the {@link OpenTelemetrySdkBuilder}. */
  public static OpenTelemetrySdkBuilder setConfigProvider(
      OpenTelemetrySdkBuilder builder, SdkConfigProvider configProvider) {
    try {
      Method method =
          OpenTelemetrySdkBuilder.class.getDeclaredMethod("setConfigProvider", Object.class);
      method.setAccessible(true);
      method.invoke(builder, configProvider);
    } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException e) {
      throw new IllegalStateException(
          "Error calling setConfigProvider on OpenTelemetrySdkBuilder", e);
    }
    return builder;
  }

  /**
   * Registers a resource provider for shutdown by the built SDK. This does not attach it to any
   * signal. Leave providers shared across SDKs unregistered and close them after all users finish.
   *
   * @param builder the SDK builder
   * @param resourceProvider the resource provider whose lifecycle the SDK will manage
   * @return the SDK builder
   */
  public static OpenTelemetrySdkBuilder addResourceProvider(
      OpenTelemetrySdkBuilder builder, SdkResourceProvider resourceProvider) {
    try {
      Method method =
          OpenTelemetrySdkBuilder.class.getDeclaredMethod(
              "addResourceProvider", SdkResourceProvider.class);
      method.setAccessible(true);
      method.invoke(builder, resourceProvider);
    } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException e) {
      throw new IllegalStateException(
          "Error calling addResourceProvider on OpenTelemetrySdkBuilder", e);
    }
    return builder;
  }
}
