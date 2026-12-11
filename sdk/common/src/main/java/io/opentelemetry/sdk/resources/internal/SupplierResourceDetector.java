/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.resources.internal;

import io.opentelemetry.sdk.resources.Resource;
import java.util.function.Supplier;
import javax.annotation.Nullable;

final class SupplierResourceDetector implements ResourceDetector {

  @Nullable private final String name;
  private final Supplier<Resource> resourceSupplier;
  private final long refreshIntervalNanos;

  SupplierResourceDetector(
      @Nullable String name, Supplier<Resource> resourceSupplier, long refreshIntervalNanos) {
    this.name = name;
    this.resourceSupplier = resourceSupplier;
    this.refreshIntervalNanos = refreshIntervalNanos;
  }

  @Nullable
  @Override
  public String getName() {
    return name;
  }

  @Override
  public Resource getResource() {
    return resourceSupplier.get();
  }

  @Override
  public long getRefreshIntervalNanos() {
    return refreshIntervalNanos;
  }

  @Override
  public String toString() {
    return "SupplierResourceDetector{name="
        + name
        + ", refreshIntervalNanos="
        + refreshIntervalNanos
        + "}";
  }
}
