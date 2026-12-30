/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.resources.internal;

import io.opentelemetry.sdk.common.impl.DaemonThreadFactory;
import io.opentelemetry.sdk.common.internal.ThrowableUtil;
import java.lang.reflect.Constructor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicReference;

/** Keeps request-scoped inheritable thread locals off the refresh and shutdown threads. */
final class ResourceProviderThreadFactory {
  private ResourceProviderThreadFactory() {}

  static ThreadFactory create(String name) {
    // Java 9 added a public constructor that can disable thread-local inheritance.
    Constructor<Thread> constructor;
    try {
      constructor =
          Thread.class.getConstructor(
              ThreadGroup.class, Runnable.class, String.class, long.class, boolean.class);
    } catch (NoSuchMethodException | SecurityException e) {
      return createLegacy(name);
    }
    return DaemonThreadFactory.createWithDelegate(
        name,
        task -> {
          try {
            return constructor.newInstance(null, task, name, 0L, false);
          } catch (ReflectiveOperationException e) {
            if (e.getCause() != null) {
              ThrowableUtil.propagateIfFatal(e.getCause());
            }
            throw new IllegalStateException("Could not create " + name + " thread", e);
          }
        });
  }

  // Java 8 cannot disable inheritance. Construct the thread at provider setup so childValue()
  // never runs on the first expired read or during shutdown. Starting it is still lazy.
  static ThreadFactory createLegacy(String name) {
    ThreadFactory factory = DaemonThreadFactory.create(name);
    AtomicReference<Runnable> firstTask = new AtomicReference<>();
    AtomicReference<Thread> firstThread =
        new AtomicReference<>(factory.newThread(() -> firstTask.getAndSet(null).run()));
    return task -> {
      Thread thread = firstThread.getAndSet(null);
      if (thread == null) {
        return factory.newThread(task);
      }
      firstTask.set(task);
      return thread;
    };
  }
}
