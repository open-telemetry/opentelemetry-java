/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.logs.internal;

import io.opentelemetry.common.impl.ThrottlingLogger;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.context.Scope;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nullable;

/**
 * A JUL logger that suppresses diagnostic feedback loops across all instances using the supplied
 * context. Suppression follows context propagation, including across threads.
 *
 * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
 * at any time.
 */
public final class GuardedLogger {
  private static final ContextKey<Boolean> LOG_IN_PROGRESS =
      ContextKey.named("opentelemetry-logs-diagnostic-in-progress");

  private final Logger delegate;
  private final ThrottlingLogger throttlingLogger;

  /**
   * Creates a logger that prevents diagnostic feedback loops.
   *
   * @param loggerClass the class used to name the logger
   */
  public GuardedLogger(Class<?> loggerClass) {
    this(Logger.getLogger(loggerClass.getName()));
  }

  GuardedLogger(Logger delegate) {
    this.delegate = Objects.requireNonNull(delegate, "delegate");
    this.throttlingLogger = ThrottlingLogger.create(delegate);
  }

  /**
   * Logs a message unless the supplied context suppresses guarded diagnostics.
   *
   * @param context the context associated with the operation
   * @param level the log level
   * @param message the diagnostic message
   */
  public void log(Context context, Level level, String message) {
    log(context, level, message, null);
  }

  /**
   * Logs a message and throwable unless the supplied context suppresses guarded diagnostics.
   *
   * @param context the context associated with the operation
   * @param level the log level
   * @param message the diagnostic message
   * @param throwable the failure, or null
   */
  public void log(Context context, Level level, String message, @Nullable Throwable throwable) {
    if (!isLoggable(context, level)) {
      return;
    }
    try (Scope unused = context.with(LOG_IN_PROGRESS, Boolean.TRUE).makeCurrent()) {
      delegate.log(level, message, throwable);
    }
  }

  /**
   * Logs a rate-limited message unless the supplied context suppresses guarded diagnostics.
   *
   * @param context the context associated with the operation
   * @param level the log level
   * @param message the diagnostic message
   */
  public void logThrottled(Context context, Level level, String message) {
    if (!isLoggable(context, level)) {
      return;
    }
    try (Scope unused = context.with(LOG_IN_PROGRESS, Boolean.TRUE).makeCurrent()) {
      throttlingLogger.log(level, message);
    }
  }

  /**
   * Returns whether the level is enabled and the supplied context permits guarded diagnostics.
   *
   * @param context the context associated with the operation
   * @param level the log level
   * @return whether a diagnostic at this level can be emitted
   */
  public boolean isLoggable(Context context, Level level) {
    return !Boolean.TRUE.equals(context.get(LOG_IN_PROGRESS)) && delegate.isLoggable(level);
  }
}
