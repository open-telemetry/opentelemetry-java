/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.common.impl;

import java.util.Queue;
import java.util.function.Consumer;
import org.jctools.queues.MessagePassingQueue;
import org.jctools.queues.atomic.MpscAtomicArrayQueue;

/**
 * Queue factories and bulk operations for SDK components.
 *
 * <p>This class is not intended for use by application developers. Its API is stable and will not
 * be changed or removed in a backwards-incompatible manner.
 */
public final class JcTools {

  /**
   * Creates a bounded queue for multiple producers and a single consumer.
   *
   * @param capacity the requested capacity, which may be rounded up to a power of two
   * @param <T> the element type
   * @return a new queue
   */
  public static <T> Queue<T> newFixedSizeQueue(int capacity) {
    return new MpscAtomicArrayQueue<>(capacity);
  }

  /**
   * Returns the actual capacity of a queue created by {@link #newFixedSizeQueue(int)}.
   *
   * @param queue the queue to inspect
   * @return the capacity after rounding up to a power of two
   */
  public static long capacity(Queue<?> queue) {
    return ((MessagePassingQueue<?>) queue).capacity();
  }

  /**
   * Removes up to {@code limit} elements from the queue and passes them to the consumer.
   *
   * @param queue the queue to drain
   * @param limit the maximum number of elements to remove
   * @param consumer the consumer of the removed elements
   * @param <T> the element type
   * @return the number of elements removed
   * @throws IllegalArgumentException if {@code limit} is negative
   */
  @SuppressWarnings("unchecked")
  public static <T> int drain(Queue<T> queue, int limit, Consumer<T> consumer) {
    if (queue instanceof MessagePassingQueue) {
      return ((MessagePassingQueue<T>) queue).drain(consumer::accept, limit);
    }
    if (limit < 0) {
      throw new IllegalArgumentException("limit is negative: " + limit);
    }
    int drained = 0;
    while (drained < limit) {
      T element = queue.poll();
      if (element == null) {
        break;
      }
      consumer.accept(element);
      drained++;
    }
    return drained;
  }

  private JcTools() {}
}
