/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.common.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Queue;
import org.jctools.queues.atomic.MpscAtomicArrayQueue;
import org.junit.jupiter.api.Test;

class JcToolsTest {

  @Test
  void drain_availableElements() {
    Queue<String> queue = JcTools.newFixedSizeQueue(10);
    queue.add("first");
    queue.add("second");
    ArrayList<String> batch = new ArrayList<>();

    int drained = JcTools.drain(queue, 5, batch::add);

    assertThat(drained).isEqualTo(2);
    assertThat(batch).containsExactly("first", "second");
    assertThat(queue).isEmpty();
  }

  @Test
  void drain_maxBatch() {
    Queue<String> queue = JcTools.newFixedSizeQueue(10);
    queue.add("first");
    queue.add("second");
    ArrayList<String> batch = new ArrayList<>();

    int drained = JcTools.drain(queue, 1, batch::add);

    assertThat(drained).isEqualTo(1);
    assertThat(batch).containsExactly("first");
    assertThat(queue).containsExactly("second");
  }

  @Test
  void drain_standardQueue() {
    Queue<String> queue = new ArrayDeque<>();
    queue.add("first");
    queue.add("second");
    ArrayList<String> batch = new ArrayList<>();

    assertThat(JcTools.drain(queue, 1, batch::add)).isEqualTo(1);
    assertThat(batch).containsExactly("first");
    assertThat(JcTools.drain(queue, 5, batch::add)).isEqualTo(1);
    assertThat(batch).containsExactly("first", "second");
    assertThat(queue).isEmpty();
  }

  @Test
  void drain_negativeLimit() {
    Queue<String> queue = new ArrayDeque<>();
    ArrayList<String> batch = new ArrayList<>();

    assertThatThrownBy(() -> JcTools.drain(queue, -1, batch::add))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void newFixedSizeQueue_roundsUpCapacity() {
    Queue<Object> queue = JcTools.newFixedSizeQueue(10);

    assertThat(queue).isInstanceOf(MpscAtomicArrayQueue.class);
    assertThat(((MpscAtomicArrayQueue<?>) queue).capacity()).isEqualTo(16);
  }
}
