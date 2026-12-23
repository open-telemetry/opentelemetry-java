/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.resources.internal;

import io.opentelemetry.sdk.resources.Resource;
import javax.annotation.Nullable;

/** A source of a {@link Resource} to be merged by an {@link SdkResourceProvider}. */
interface ResourceDetector {

  /**
   * Returns a diagnostic label for logging / debugging, or {@code null} if unnamed. This is not a
   * detector lookup identifier and need not be unique.
   */
  @Nullable
  String getName();

  /** Returns the {@link Resource} detected by this detector. */
  Resource getResource();

  /**
   * Returns the refresh interval in nanoseconds, or {@code <= 0} if this detector is static and
   * never requires re-invocation.
   */
  default long getRefreshIntervalNanos() {
    return 0;
  }
}
