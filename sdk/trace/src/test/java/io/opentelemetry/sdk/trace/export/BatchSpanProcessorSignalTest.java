/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.trace.export;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import io.opentelemetry.sdk.trace.export.BatchSpanProcessor.WorkerSignal;
import java.util.Collections;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class BatchSpanProcessorSignalTest {
  private final WorkerSignal signal = new WorkerSignal();

  @Test
  void coalescesNotificationsBeforeWait() throws InterruptedException {
    signal.signal();
    signal.signal();
    signal.signal();

    assertThat(signal.await(0)).isTrue();
    assertThat(signal.await(0)).isFalse();
  }

  @Test
  void acceptsAnotherNotificationAfterConsumption() throws InterruptedException {
    signal.signal();
    assertThat(signal.await(0)).isTrue();

    signal.signal();
    assertThat(signal.await(0)).isTrue();
    assertThat(signal.await(0)).isFalse();
  }

  @Test
  void acceptsNotificationAfterTimeout() throws InterruptedException {
    assertThat(signal.await(0)).isFalse();

    signal.signal();
    assertThat(signal.await(0)).isTrue();
  }

  @Test
  void coalescesConcurrentProducers() throws Exception {
    ExecutorService producers = Executors.newFixedThreadPool(8);
    CyclicBarrier start = new CyclicBarrier(8);
    try {
      Callable<Void> producer =
          () -> {
            start.await(5, TimeUnit.SECONDS);
            for (int i = 0; i < 1000; i++) {
              signal.signal();
            }
            return null;
          };
      for (Future<Void> result :
          producers.invokeAll(Collections.nCopies(8, producer), 5, TimeUnit.SECONDS)) {
        result.get();
      }

      assertThat(signal.await(0)).isTrue();
      assertThat(signal.await(0)).isFalse();
    } finally {
      producers.shutdownNow();
    }
  }

  @Test
  void wakesConsumer() throws Exception {
    FutureTask<Boolean> result = new FutureTask<>(() -> signal.await(TimeUnit.SECONDS.toNanos(5)));
    Thread consumer = new Thread(result, "signal-test-consumer");
    consumer.start();
    try {
      await()
          .untilAsserted(
              () -> assertThat(consumer.getState()).isEqualTo(Thread.State.TIMED_WAITING));

      signal.signal();

      assertThat(result.get(5, TimeUnit.SECONDS)).isTrue();
    } finally {
      result.cancel(true);
      consumer.join(5000);
      assertThat(consumer.isAlive()).isFalse();
    }
  }

  @Test
  void concurrentNotificationsDoNotHidePublishedWork() throws Exception {
    ExecutorService threads = Executors.newFixedThreadPool(2);
    AtomicInteger published = new AtomicInteger();
    CyclicBarrier start = new CyclicBarrier(2);
    try {
      Future<?> producer =
          threads.submit(() -> {
            start.await(5, TimeUnit.SECONDS);
            for (int i = 0; i < 10_000; i++) {
              published.incrementAndGet();
              signal.signal();
            }
            return null;
          });
      Future<Integer> consumer =
          threads.submit(() -> {
            start.await(5, TimeUnit.SECONDS);
            int observed = 0;
            while (observed != 10_000) {
              assertThat(signal.await(TimeUnit.SECONDS.toNanos(5))).isTrue();
              observed = published.get();
            }
            return observed;
          });

      producer.get(5, TimeUnit.SECONDS);
      assertThat(consumer.get(5, TimeUnit.SECONDS)).isEqualTo(10_000);
    } finally {
      threads.shutdownNow();
    }
  }

  @Test
  void interruptedWaitPreservesPendingNotification() throws InterruptedException {
    signal.signal();
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> signal.await(0)).isInstanceOf(InterruptedException.class);
    } finally {
      Thread.interrupted();
    }

    assertThat(signal.await(0)).isTrue();
    assertThat(signal.await(0)).isFalse();
  }
}
