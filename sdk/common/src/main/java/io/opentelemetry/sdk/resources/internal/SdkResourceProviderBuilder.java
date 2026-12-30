/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.resources.internal;

import static java.util.Objects.requireNonNull;

import io.opentelemetry.sdk.common.Clock;
import io.opentelemetry.sdk.resources.Resource;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import javax.annotation.Nullable;

/**
 * Builder for {@link SdkResourceProvider}.
 *
 * <p>This class is internal and experimental. Its APIs are unstable and can change at any time. Its
 * APIs (or a version of them) may be promoted to the public stable API in the future, but no
 * guarantees are made.
 */
public final class SdkResourceProviderBuilder {

  private final List<ResourceDetector> detectors = new ArrayList<>();
  private Clock clock = Clock.getDefault();
  @Nullable private Executor refreshExecutor;

  SdkResourceProviderBuilder() {}

  /**
   * Adds a constant {@link Resource} with no name.
   *
   * @param resource the resource to add
   * @return this builder
   */
  public SdkResourceProviderBuilder addConstantResource(Resource resource) {
    return addConstantResource(resource, null);
  }

  /**
   * Adds a constant {@link Resource}. Resources are merged in the order they are added, with
   * later-added attributes winning on conflict (per {@link Resource#merge}).
   *
   * @param resource the resource to add
   * @param name a diagnostic label for logging / debugging, or {@code null} if unnamed. This is not
   *     a detector lookup identifier and need not be unique.
   * @return this builder
   */
  public SdkResourceProviderBuilder addConstantResource(Resource resource, @Nullable String name) {
    requireNonNull(resource, "resource");
    detectors.add(new ConstantResourceDetector(name, resource));
    return this;
  }

  /**
   * Adds a refreshable {@link Resource} detector with no name.
   *
   * <p>The supplier is invoked once during {@link #build()} and re-invoked asynchronously on a
   * background worker thread after {@code refreshInterval} elapses when {@link
   * SdkResourceProvider#getResource()} is called. Suppliers should return promptly rather than
   * stalling refreshes indefinitely inside {@link Supplier#get()}.
   *
   * @param resourceSupplier supplier invoked to obtain the detector's {@link Resource}
   * @param refreshInterval minimum positive duration between refreshes
   * @return this builder
   */
  public SdkResourceProviderBuilder addDetector(
      Supplier<Resource> resourceSupplier, Duration refreshInterval) {
    return addDetector(resourceSupplier, refreshInterval, null);
  }

  /**
   * Adds a refreshable {@link Resource} detector. Resources are merged in the order detectors are
   * added, with later-added attributes winning on conflict (per {@link Resource#merge}).
   *
   * <p>The supplier is invoked once during {@link #build()} and re-invoked asynchronously on a
   * background worker thread after {@code refreshInterval} elapses when {@link
   * SdkResourceProvider#getResource()} is called. Suppliers should return promptly rather than
   * stalling refreshes indefinitely inside {@link Supplier#get()}.
   *
   * @param resourceSupplier supplier invoked to obtain the detector's {@link Resource}
   * @param refreshInterval minimum positive duration between refreshes
   * @param name a diagnostic label for logging / debugging, or {@code null} if unnamed. This is not
   *     a detector lookup identifier and need not be unique.
   * @return this builder
   */
  public SdkResourceProviderBuilder addDetector(
      Supplier<Resource> resourceSupplier, Duration refreshInterval, @Nullable String name) {
    requireNonNull(resourceSupplier, "resourceSupplier");
    requireNonNull(refreshInterval, "refreshInterval");
    if (refreshInterval.isNegative() || refreshInterval.isZero()) {
      throw new IllegalArgumentException("refreshInterval must be positive");
    }
    long refreshIntervalNanos = refreshInterval.toNanos();
    detectors.add(new SupplierResourceDetector(name, resourceSupplier, refreshIntervalNanos));
    return this;
  }

  // Visible for testing
  SdkResourceProviderBuilder setClock(Clock clock) {
    this.clock = requireNonNull(clock, "clock");
    return this;
  }

  // Visible for testing
  SdkResourceProviderBuilder setRefreshExecutor(Executor refreshExecutor) {
    this.refreshExecutor = requireNonNull(refreshExecutor, "refreshExecutor");
    return this;
  }

  /**
   * Returns a new {@link SdkResourceProvider}.
   *
   * @throws IllegalStateException if no resource or detector has been added before calling {@code
   *     build()}.
   */
  public SdkResourceProvider build() {
    if (detectors.isEmpty()) {
      throw new IllegalStateException(
          "At least one Resource must be added via addConstantResource or addDetector before calling build().");
    }
    return SdkResourceProvider.createFromDetectors(detectors, clock, refreshExecutor);
  }
}
