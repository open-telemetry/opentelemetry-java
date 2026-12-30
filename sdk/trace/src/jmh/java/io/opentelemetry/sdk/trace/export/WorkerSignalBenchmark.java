/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.trace.export;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

/**
 * Samples producer-side notification latency with contending producers and one consumer.
 *
 * <p>All JMH producer threads share one notification primitive. A separate consumer makes timed
 * waits, outside the measured method. The default is five producers; use JMH's {@code -t 1} and
 * {@code -t 5} in separate invocations to compare producer counts.
 *
 * <p>The queue variant uses the original one-slot queue operations. The semaphore variant uses
 * {@link WorkerSignal}. Samples include redundant, coalesced signal attempts; they do not represent
 * individual wakeups, exported spans, or {@code Span.end()} latency. Sampling, clock resolution,
 * and thread scheduling also affect the observed latency, so these results do not establish a
 * wait-free guarantee.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
@Threads(5)
@SuppressWarnings("PreferJavaTimeOverload")
public class WorkerSignalBenchmark {
  private static final long WAIT_TIMEOUT_NANOS = TimeUnit.MILLISECONDS.toNanos(1);

  @Param({"QUEUE", "SEMAPHORE"})
  private Implementation implementation;

  private final AtomicReference<Throwable> consumerFailure = new AtomicReference<>();
  private Notifications notifications;
  private volatile boolean running;
  private Thread consumer;

  @Setup(Level.Iteration)
  public void setup() throws InterruptedException {
    notifications =
        implementation == Implementation.QUEUE
            ? new QueueNotifications()
            : new SemaphoreNotifications();
    consumerFailure.set(null);
    running = true;
    CountDownLatch started = new CountDownLatch(1);
    consumer = new Thread(() -> consume(started), "worker-signal-benchmark-consumer");
    consumer.setDaemon(true);
    consumer.setUncaughtExceptionHandler((thread, failure) -> consumerFailure.set(failure));
    consumer.start();
    if (!started.await(5, TimeUnit.SECONDS)) {
      tearDown();
      throw new IllegalStateException("Notification consumer did not start");
    }
  }

  @TearDown(Level.Iteration)
  public void tearDown() throws InterruptedException {
    running = false;
    notifications.signal();
    consumer.join(5000);
    if (consumer.isAlive()) {
      throw new IllegalStateException("Notification consumer did not stop");
    }
    Throwable failure = consumerFailure.get();
    if (failure != null) {
      throw new IllegalStateException("Notification consumer failed", failure);
    }
  }

  @Benchmark
  public void signal() {
    notifications.signal();
  }

  private void consume(CountDownLatch started) {
    started.countDown();
    try {
      while (running) {
        notifications.await();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      if (running) {
        throw new IllegalStateException("Notification consumer interrupted during measurement", e);
      }
    }
  }

  public enum Implementation {
    QUEUE,
    SEMAPHORE
  }

  private interface Notifications {
    void signal();

    void await() throws InterruptedException;
  }

  private static final class QueueNotifications implements Notifications {
    private final ArrayBlockingQueue<Boolean> queue = new ArrayBlockingQueue<>(1);

    @Override
    public void signal() {
      queue.offer(true);
    }

    @Override
    public void await() throws InterruptedException {
      queue.poll(WAIT_TIMEOUT_NANOS, TimeUnit.NANOSECONDS);
    }
  }

  private static final class SemaphoreNotifications implements Notifications {
    private final WorkerSignal signal = new WorkerSignal();

    @Override
    public void signal() {
      signal.signal();
    }

    @Override
    public void await() throws InterruptedException {
      signal.await(WAIT_TIMEOUT_NANOS);
    }
  }
}
