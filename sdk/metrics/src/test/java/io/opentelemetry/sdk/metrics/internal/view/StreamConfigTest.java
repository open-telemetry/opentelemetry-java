/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics.internal.view;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.opentelemetry.sdk.metrics.Aggregation;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StreamConfigTest {
  @ParameterizedTest
  @ValueSource(ints = {0, -1})
  void rejectsInvalidCardinality(int limit) {
    assertThatThrownBy(() -> StreamConfig.builder().setCardinalityLimit(limit))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            ViewRegistry.create(
                type -> Aggregation.defaultAggregation(),
                type -> limit,
                Collections.emptyList(),
                ViewMatchingMode.COMPOSABLE))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void rejectsUnsupportedAggregation() {
    Aggregation unsupported = new Aggregation() {};
    assertThatThrownBy(() -> StreamConfig.builder().setAggregation(unsupported))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            ViewRegistry.create(
                type -> unsupported,
                type -> 100,
                Collections.emptyList(),
                ViewMatchingMode.COMPOSABLE))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void descriptionDoesNotSupplyDefaults() {
    StreamConfig config = StreamConfig.builder().setDescription("latency").build();
    assertThat(config.getName()).isNull();
    assertThat(config.getEnabled()).isNull();
    assertThat(config.getAggregation()).isNull();
    assertThat(config.getAttributeFilter()).isNull();
    assertThat(config.getCardinalityLimit()).isNull();
  }
}
