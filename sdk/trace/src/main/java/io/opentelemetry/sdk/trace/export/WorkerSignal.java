/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.trace.export;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Coalesces notifications for a single consumer that rechecks queued spans and flush requests.
 *
 * <p>Producers must publish their work before calling {@link #signal()}. The consumer must recheck
 * that work after {@link #await(long)} returns, including on timeout, before waiting again. A
 * successful await means at least one notification was observed, not exactly one unit of work.
 *
 * <p>Coalescing is best effort: racing producers may transiently publish more than one permit. The
 * consumer drains any extra permits after acquiring one, before rechecking the published work.
 */
final class WorkerSignal {
  private final Semaphore notifications = new Semaphore(0);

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
