/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.trace.export;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Coalesces notifications from multiple producers for a single consumer.
 *
 * <p>Pending work must be stored separately in a thread-safe queue or other safely published state.
 * Producers must publish their work before calling {@link #signal()}. The consumer must recheck
 * that state after {@link #await(long)} returns, including on timeout, before waiting again.
 * Notifications may coalesce, so they must not be the sole mechanism for publishing work.
 *
 * <p>A successful await means at least one notification was observed, not exactly one unit of work.
 * This helper neither stores nor counts work items.
 *
 * <p>Coalescing is best effort: racing producers may transiently publish more than one permit. The
 * consumer drains any extra permits after acquiring one, before rechecking the published work.
 *
 * <p>Signaling may wake a waiting consumer and is not guaranteed to be wait-free.
 */
final class WorkerSignal {
  private final Semaphore notifications;

  WorkerSignal() {
    this(new Semaphore(0));
  }

  // Allows tests to inspect pending notifications without consuming them.
  WorkerSignal(Semaphore notifications) {
    this.notifications = notifications;
  }

  void signal() {
    // Best-effort coalescing also avoids accumulating permits while the worker is busy.
    // Producers that race past zero may both release; await coalesces those permits.
    if (notifications.availablePermits() == 0) {
      notifications.release();
    }
  }

  boolean await(long timeoutNanos) throws InterruptedException {
    if (!notifications.tryAcquire(timeoutNanos, TimeUnit.NANOSECONDS)) {
      return false;
    }
    // Already awake: true means at least one notification, so coalesce additional notifications
    // before the worker rechecks work. This is not a counting semaphore for individual work
    // items.
    // Draining before waiting could discard the notification that should wake the worker.
    notifications.drainPermits();
    return true;
  }
}
