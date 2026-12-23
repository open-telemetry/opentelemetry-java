/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics.internal;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.common.internal.ScopeConfigurator;
import io.opentelemetry.sdk.metrics.InstrumentSelector;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.SdkMeterProviderBuilder;
import io.opentelemetry.sdk.metrics.ViewBuilder;
import io.opentelemetry.sdk.metrics.internal.view.StreamConfig;
import io.opentelemetry.sdk.metrics.internal.view.ViewMatchingMode;
import io.opentelemetry.sdk.resources.internal.SdkResourceProvider;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import javax.annotation.Nullable;

/**
 * A collection of methods that allow use of experimental features prior to availability in public
 * APIs.
 *
 * <p>This class is internal and experimental. Its APIs are unstable and can change at any time. Its
 * APIs (or a version of them) may be promoted to the public stable API in the future, but no
 * guarantees are made.
 */
public final class SdkMeterProviderUtil {

  private SdkMeterProviderUtil() {}

  /** Reflectively set the {@link SdkResourceProvider} on the {@link SdkMeterProviderBuilder}. */
  public static void setSdkResourceProvider(
      SdkMeterProviderBuilder sdkMeterProviderBuilder, SdkResourceProvider resourceProvider) {
    try {
      Method method =
          SdkMeterProviderBuilder.class.getDeclaredMethod(
              "setSdkResourceProvider", SdkResourceProvider.class);
      method.setAccessible(true);
      method.invoke(sdkMeterProviderBuilder, resourceProvider);
    } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException e) {
      throw new IllegalStateException(
          "Error calling setSdkResourceProvider on SdkMeterProviderBuilder", e);
    }
  }

  /** Reflectively get the {@link SdkResourceProvider} from the {@link SdkMeterProvider}. */
  public static SdkResourceProvider getSdkResourceProvider(SdkMeterProvider sdkMeterProvider) {
    try {
      Method method = SdkMeterProvider.class.getDeclaredMethod("getSdkResourceProvider");
      method.setAccessible(true);
      return (SdkResourceProvider) method.invoke(sdkMeterProvider);
    } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException e) {
      throw new IllegalStateException(
          "Error calling getSdkResourceProvider on SdkMeterProvider", e);
    }
  }

  /** Reflectively set the {@link ScopeConfigurator} to the {@link SdkMeterProvider}. */
  public static void setMeterConfigurator(
      SdkMeterProvider sdkMeterProvider, ScopeConfigurator<MeterConfig> scopeConfigurator) {
    try {
      Method method =
          SdkMeterProvider.class.getDeclaredMethod("setMeterConfigurator", ScopeConfigurator.class);
      method.setAccessible(true);
      method.invoke(sdkMeterProvider, scopeConfigurator);
    } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException e) {
      throw new IllegalStateException("Error calling setMeterConfigurator on SdkMeterProvider", e);
    }
  }

  /** Reflectively set the {@link ScopeConfigurator} to the {@link SdkMeterProviderBuilder}. */
  public static SdkMeterProviderBuilder setMeterConfigurator(
      SdkMeterProviderBuilder sdkMeterProviderBuilder,
      ScopeConfigurator<MeterConfig> meterConfigurator) {
    try {
      Method method =
          SdkMeterProviderBuilder.class.getDeclaredMethod(
              "setMeterConfigurator", ScopeConfigurator.class);
      method.setAccessible(true);
      method.invoke(sdkMeterProviderBuilder, meterConfigurator);
    } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException e) {
      throw new IllegalStateException(
          "Error calling setMeterConfigurator on SdkMeterProviderBuilder", e);
    }
    return sdkMeterProviderBuilder;
  }

  /** Reflectively add a tracer configurator condition to the {@link SdkMeterProviderBuilder}. */
  public static SdkMeterProviderBuilder addMeterConfiguratorCondition(
      SdkMeterProviderBuilder sdkMeterProviderBuilder,
      Predicate<InstrumentationScopeInfo> scopeMatcher,
      MeterConfig meterConfig) {
    try {
      Method method =
          SdkMeterProviderBuilder.class.getDeclaredMethod(
              "addMeterConfiguratorCondition", Predicate.class, MeterConfig.class);
      method.setAccessible(true);
      method.invoke(sdkMeterProviderBuilder, scopeMatcher, meterConfig);
    } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException e) {
      throw new IllegalStateException(
          "Error calling addMeterConfiguratorCondition on SdkMeterProviderBuilder", e);
    }
    return sdkMeterProviderBuilder;
  }

  /** Reflectively set {@code enabled} on the {@link ViewBuilder}. */
  public static ViewBuilder setEnabled(ViewBuilder viewBuilder, boolean enabled) {
    try {
      Method method = ViewBuilder.class.getDeclaredMethod("setEnabled", boolean.class);
      method.setAccessible(true);
      method.invoke(viewBuilder, enabled);
    } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException e) {
      throw new IllegalStateException("Error calling setEnabled on ViewBuilder", e);
    }
    return viewBuilder;
  }

  /** Reflectively reset the {@link SdkMeterProvider}, clearing all registered instruments. */
  public static void resetForTest(SdkMeterProvider sdkMeterProvider) {
    try {
      Method method = SdkMeterProvider.class.getDeclaredMethod("resetForTest");
      method.setAccessible(true);
      method.invoke(sdkMeterProvider);
    } catch (NoSuchMethodException | InvocationTargetException | IllegalAccessException e) {
      throw new IllegalStateException("Error calling resetForTest on SdkMeterProvider", e);
    }
  }

  /**
   * Reflectively set the context-scoped attributes filter on the {@link SdkMeterProviderBuilder}.
   */
  public static SdkMeterProviderBuilder setContextScopedAttributesFilter(
      SdkMeterProviderBuilder sdkMeterProviderBuilder,
      @Nullable BiPredicate<InstrumentationScopeInfo, AttributeKey<?>> filter) {
    try {
      Method method =
          SdkMeterProviderBuilder.class.getDeclaredMethod(
              "setContextScopedAttributesFilter", BiPredicate.class);
      method.setAccessible(true);
      method.invoke(sdkMeterProviderBuilder, filter);
    } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException e) {
      throw new IllegalStateException(
          "Error calling setContextScopedAttributesFilter on SdkMeterProviderBuilder", e);
    }
    return sdkMeterProviderBuilder;
  }

  /** Reflectively set the {@link ViewMatchingMode} on the {@link SdkMeterProviderBuilder}. */
  public static SdkMeterProviderBuilder setViewMatchingMode(
      SdkMeterProviderBuilder sdkMeterProviderBuilder, ViewMatchingMode viewMatchingMode) {
    try {
      Method method =
          SdkMeterProviderBuilder.class.getDeclaredMethod(
              "setViewMatchingMode", ViewMatchingMode.class);
      method.setAccessible(true);
      method.invoke(sdkMeterProviderBuilder, viewMatchingMode);
    } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException e) {
      throw new IllegalStateException(
          "Error calling setViewMatchingMode on SdkMeterProviderBuilder", e);
    }
    return sdkMeterProviderBuilder;
  }

  /** Registers a view using stream settings that preserve omitted properties for composition. */
  public static SdkMeterProviderBuilder registerView(
      SdkMeterProviderBuilder builder, InstrumentSelector selector, StreamConfig config) {
    try {
      Method method =
          SdkMeterProviderBuilder.class.getDeclaredMethod(
              "registerView", InstrumentSelector.class, StreamConfig.class);
      method.setAccessible(true);
      method.invoke(builder, selector, config);
    } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException e) {
      throw new IllegalStateException("Error calling registerView on SdkMeterProviderBuilder", e);
    }
    return builder;
  }
}
