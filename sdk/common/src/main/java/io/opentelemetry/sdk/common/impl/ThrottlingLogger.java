/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.common.impl;

import static java.util.Objects.requireNonNull;
import static java.util.concurrent.TimeUnit.MINUTES;

import io.opentelemetry.sdk.common.Clock;
import io.opentelemetry.sdk.common.internal.RateLimiter;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nullable;

/**
 * Will limit the number of log messages emitted, so as not to spam when problems are happening.
 *
 * <p>This class is not intended for use by application developers. Its API is stable and will not
 * be changed or removed in a backwards-incompatible manner.
 */
public final class ThrottlingLogger {
  private static final double DEFAULT_RATE_LIMIT = 5;
  private static final double DEFAULT_THROTTLED_RATE_LIMIT = 1;
  private static final TimeUnit DEFAULT_RATE_TIME_UNIT = MINUTES;

  private final Logger delegate;
  private final AtomicBoolean throttled = new AtomicBoolean(false);
  private final RateLimiter fastRateLimiter;
  private final RateLimiter throttledRateLimiter;

  private final double rateLimit;
  private final double throttledRateLimit;
  private final TimeUnit rateTimeUnit;

  private ThrottlingLogger(
      Logger delegate,
      Clock clock,
      double rateLimit,
      double throttledRateLimit,
      TimeUnit rateTimeUnit) {
    this.delegate = delegate;
    this.rateLimit = rateLimit;
    this.throttledRateLimit = throttledRateLimit;
    this.rateTimeUnit = rateTimeUnit;
    this.fastRateLimiter =
        new RateLimiter(this.rateLimit / this.rateTimeUnit.toSeconds(1), this.rateLimit, clock);
    this.throttledRateLimiter =
        new RateLimiter(
            this.throttledRateLimit / this.rateTimeUnit.toSeconds(1),
            this.throttledRateLimit,
            clock);
  }

  /**
   * Creates a {@link ThrottlingLogger} that enforces a maximum number of log messages per minute.
   *
   * @param delegate the underlying logger to emit permitted messages to
   * @return the throttling logger
   */
  public static ThrottlingLogger create(Logger delegate) {
    return create(delegate, Clock.getDefault());
  }

  // Visible for testing
  static ThrottlingLogger create(
      Logger delegate, double rateLimit, double throttledRateLimit, TimeUnit rateTimeUnit) {
    return create(delegate, Clock.getDefault(), rateLimit, throttledRateLimit, rateTimeUnit);
  }

  // Visible for testing
  static ThrottlingLogger create(Logger delegate, Clock clock) {
    return create(
        delegate, clock, DEFAULT_RATE_LIMIT, DEFAULT_THROTTLED_RATE_LIMIT, DEFAULT_RATE_TIME_UNIT);
  }

  // Visible for testing
  static ThrottlingLogger create(
      Logger delegate,
      Clock clock,
      double rateLimit,
      double throttledRateLimit,
      TimeUnit rateTimeUnit) {
    requireNonNull(delegate, "delegate");
    requireNonNull(clock, "clock");
    requireNonNull(rateTimeUnit, "rateTimeUnit");
    return new ThrottlingLogger(delegate, clock, rateLimit, throttledRateLimit, rateTimeUnit);
  }

  /**
   * Logs a message at the given level.
   *
   * @param level the log level
   * @param message the log message
   */
  public void log(Level level, String message) {
    log(level, message, null);
  }

  /**
   * Logs a message at the given level with an optional throwable.
   *
   * @param level the log level
   * @param message the log message
   * @param throwable the associated throwable, or {@code null}
   */
  public void log(Level level, String message, @Nullable Throwable throwable) {
    if (!isLoggable(level)) {
      return;
    }
    if (throttled.get()) {
      if (throttledRateLimiter.trySpend(1.0)) {
        doLog(level, message, throwable);
      }
      return;
    }

    if (fastRateLimiter.trySpend(1.0)) {
      doLog(level, message, throwable);
      return;
    }

    if (throttled.compareAndSet(false, true)) {
      // spend the balance in the throttled one, so that it starts at zero.
      throttledRateLimiter.trySpend(throttledRateLimit);
      String timeUnitString = rateTimeUnit.toString().toLowerCase(Locale.ROOT);
      String throttleMessage =
          String.format(
              Locale.ROOT,
              "Too many log messages detected. Will only log %.0f time(s) per %s from now on.",
              throttledRateLimit,
              timeUnitString.substring(0, timeUnitString.length() - 1));
      delegate.log(level, throttleMessage);
      doLog(level, message, throwable);
    }
  }

  private void doLog(Level level, String message, @Nullable Throwable throwable) {
    if (throwable != null) {
      delegate.log(level, message, throwable);
    } else {
      delegate.log(level, message);
    }
  }

  /**
   * Returns whether the current wrapped logger is set to log at the given level.
   *
   * @param level the log level
   * @return {@code true} if the logger is enabled at {@code level}
   */
  public boolean isLoggable(Level level) {
    return delegate.isLoggable(level);
  }
}
