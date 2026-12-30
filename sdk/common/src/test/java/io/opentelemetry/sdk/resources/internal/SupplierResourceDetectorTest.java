/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.resources.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.resources.Resource;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class SupplierResourceDetectorTest {

  private static final Resource RESOURCE =
      Resource.create(Attributes.of(AttributeKey.stringKey("k"), "v"));

  @Test
  void supplier_unnamed() {
    long intervalNanos = Duration.ofSeconds(10).toNanos();
    ResourceDetector detector = new SupplierResourceDetector(null, () -> RESOURCE, intervalNanos);

    assertThat(detector.getName()).isNull();
    assertThat(detector.getResource()).isEqualTo(RESOURCE);
    assertThat(detector.getRefreshIntervalNanos()).isEqualTo(intervalNanos);
    assertThat(detector.toString())
        .contains("SupplierResourceDetector{name=null", "refreshIntervalNanos=" + intervalNanos);
  }

  @Test
  void supplier_named() {
    long intervalNanos = Duration.ofSeconds(30).toNanos();
    ResourceDetector detector =
        new SupplierResourceDetector("my-detector", () -> RESOURCE, intervalNanos);

    assertThat(detector.getName()).isEqualTo("my-detector");
    assertThat(detector.getResource()).isEqualTo(RESOURCE);
    assertThat(detector.getRefreshIntervalNanos()).isEqualTo(intervalNanos);
    assertThat(detector.toString())
        .contains(
            "SupplierResourceDetector{name=my-detector", "refreshIntervalNanos=" + intervalNanos);
  }
}
