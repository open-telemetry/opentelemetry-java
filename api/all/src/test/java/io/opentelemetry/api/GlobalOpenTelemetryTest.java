/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GlobalOpenTelemetryTest {

  @BeforeEach
  @AfterEach
  void resetGlobal() {
    GlobalOpenTelemetry.resetForTest();
  }

  @Test
  void resetForTest_clearsSetGlobalCaller() throws Exception {
    Field setGlobalCaller = GlobalOpenTelemetry.class.getDeclaredField("setGlobalCaller");
    setGlobalCaller.setAccessible(true);

    GlobalOpenTelemetry.set(OpenTelemetry.noop());
    assertThat(setGlobalCaller.get(null)).isNotNull();

    GlobalOpenTelemetry.resetForTest();
    assertThat(setGlobalCaller.get(null)).isNull();
  }
}
