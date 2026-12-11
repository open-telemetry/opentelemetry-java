/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.exporter.internal.marshal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import org.junit.jupiter.api.Test;

class CodedOutputStreamTest {

  @Test
  void nestedEncodersKeepTheirOwnBuffers() throws Exception {
    ByteArrayOutputStream outer = new ByteArrayOutputStream();
    ByteArrayOutputStream inner = new ByteArrayOutputStream();
    try (CodedOutputStream outerEncoder = CodedOutputStream.newInstance(outer)) {
      outerEncoder.write((byte) 1);
      try (CodedOutputStream innerEncoder = CodedOutputStream.newInstance(inner)) {
        innerEncoder.write((byte) 2);
      }
      outerEncoder.write((byte) 3);
    }

    assertThat(outer.toByteArray()).containsExactly(1, 3);
    assertThat(inner.toByteArray()).containsExactly(2);
  }
}
