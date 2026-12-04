/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.threadcontext;

import io.opentelemetry.common.impl.ApiUsageLogger;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextStorage;
import io.opentelemetry.context.Scope;
import java.util.Collections;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nullable;

/**
 * This is largely a copy of ThreadLocalContextStorage, but with an inner ScopeImpl that
 * additionally calls ThreadContextPublisher. The code duplication is tolerated as it avoids having
 * the regular ThreadLocalContextStorage reference something that requires access to Unsafe. <br>
 * Install with ContextStorage.addWrapper(_ -> new ThreadContextPublishingStorage()); <br>
 * Caution: Not suitable for use with virtual threads unless they have supporting instrumentation.
 */
public class ThreadContextPublishingStorage implements ContextStorage {

  private static final Logger logger =
      Logger.getLogger(ThreadContextPublishingStorage.class.getName());

  private static final ThreadLocal<Context> THREAD_LOCAL_STORAGE = new ThreadLocal<>();

  @Override
  @SuppressWarnings("ReferenceEquality")
  public Scope attach(Context toAttach) {
    if (toAttach == null) {
      ApiUsageLogger.logNullParam(Context.class, "attach", "toAttach");
      // Null context not allowed so ignore it.
      return NoopScope.INSTANCE;
    }

    Context beforeAttach = current();
    if (toAttach == beforeAttach) {
      return NoopScope.INSTANCE;
    }

    THREAD_LOCAL_STORAGE.set(toAttach);

    return new ScopeImpl(beforeAttach, toAttach);
  }

  /*
   * Maintain in-sync both a Java ThreadLocal copy of the state (see ThreadLocalContextStorage.ScopeImpl)
   * and an off-heap copy referenced through a TLS (C thread_local) such that external observers can use it.
   */
  private class ScopeImpl implements Scope {

    private static final ThreadContextPublisher CONTEXT_PUBLISHER =
        new ThreadContextPublisher(Collections.emptyList());

    @Nullable private final Context beforeAttach;
    private final Context toAttach;
    private boolean closed;

    // off-heap buffer address for self and our predecessor.
    private long storageAddress = 0;
    private long prevAddress = 0;

    private ScopeImpl(@Nullable Context beforeAttach, Context toAttach) {
      this.beforeAttach = beforeAttach;
      this.toAttach = toAttach;

      // write a new off-heap copy if it's out of sync
      storageAddress = CONTEXT_PUBLISHER.publishIfChanged(beforeAttach, toAttach);
      if (storageAddress != 0) {
        // update the TLS that points at the new off-heap buffer, cache the old value for later
        // restoration
        prevAddress = ThreadContextNative.writeOpenTelemetryCThreadLocal(storageAddress);
      }
    }

    @Override
    @SuppressWarnings("ReferenceEquality")
    public void close() {
      if (!closed && current() == toAttach) {
        closed = true;
        if (storageAddress != 0) {
          ThreadContextNative.writeOpenTelemetryCThreadLocal(prevAddress);
          // assert(result == storageAddress)
          CONTEXT_PUBLISHER.release(storageAddress);
        }
        THREAD_LOCAL_STORAGE.set(beforeAttach);
      } else {
        logger.log(
            Level.FINE,
            " Trying to close scope which does not represent current context. Ignoring the call.");
      }
    }
  }

  @Override
  @Nullable
  public Context current() {
    return THREAD_LOCAL_STORAGE.get();
  }

  private static class NoopScope implements Scope {
    private static final Scope INSTANCE = new NoopScope();

    @Override
    public void close() {}
  }
}
