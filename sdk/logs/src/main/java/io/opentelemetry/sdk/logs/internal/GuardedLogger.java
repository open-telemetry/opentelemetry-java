/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.logs.internal;

import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nullable;

/**
 * A JUL logger that suppresses synchronous reentrant diagnostics across all instances on a thread.
 *
 * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
 * at any time.
 */
public final class GuardedLogger {
  private static final ThreadLocal<Boolean> logInProgress = new ThreadLocal<>();

  private final Logger delegate;

  /**
   * Creates a logger that prevents synchronous diagnostic feedback loops.
   *
   * @param delegate the logger to wrap
   */
  public GuardedLogger(Logger delegate) {
    this.delegate = Objects.requireNonNull(delegate, "delegate");
  }

  /**
   * Logs a message unless another guarded diagnostic is being emitted on this thread.
   *
   * @param level the log level
   * @param message the diagnostic message
   */
  public void log(Level level, String message) {
    log(level, message, null);
  }

  /**
   * Logs a message and throwable unless another guarded diagnostic is being emitted on this thread.
   *
   * @param level the log level
   * @param message the diagnostic message
   * @param throwable the failure, or null
   */
  public void log(Level level, String message, @Nullable Throwable throwable) {
    if (!isLoggable(level)) {
      return;
    }
    logInProgress.set(Boolean.TRUE);
    try {
      delegate.log(level, message, throwable);
    } finally {
      logInProgress.remove();
    }
  }

  /**
   * Returns whether the level is enabled and no guarded diagnostic is being emitted on this thread.
   *
   * @param level the log level
   * @return whether a diagnostic at this level can be emitted
   */
  public boolean isLoggable(Level level) {
    return !Boolean.TRUE.equals(logInProgress.get()) && delegate.isLoggable(level);
  }
}
