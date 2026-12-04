/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.common.impl;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * This class was taken from Jaeger java client.
 * https://github.com/jaegertracing/jaeger-client-java/blob/master/jaeger-core/src/main/java/io/jaegertracing/internal/samplers/RateLimitingSampler.java
 *
 * <p>Variables have been renamed for clarity.
 *
 * <p>This class is not intended for use by application developers. Its API is stable and will not
 * be changed or removed in a backwards-incompatible manner.
 */
public final class RateLimiter {
  private final LongSupplier nanoTime;
  private final double creditsPerNanosecond;
  private final long maxBalance; // max balance in nano ticks
  private final AtomicLong currentBalance; // last op nano time less remaining balance

  private RateLimiter(double creditsPerSecond, double maxBalance, LongSupplier nanoTime) {
    this.nanoTime = nanoTime;
    this.creditsPerNanosecond = creditsPerSecond / 1.0e9;
    this.maxBalance = (long) (maxBalance / creditsPerNanosecond);
    this.currentBalance = new AtomicLong(nanoTime.getAsLong() - this.maxBalance);
  }

  /**
   * Creates a rate limiter with the provided parameters and an initial balance of {@code
   * maxBalance}.
   *
   * @param creditsPerSecond how many credits to accrue per second
   * @param maxBalance the maximum balance that the limiter can hold
   * @param nanoTime a thread-safe source of monotonic nanoseconds, such as {@link
   *     System#nanoTime()}
   * @return the rate limiter
   */
  public static RateLimiter create(
      double creditsPerSecond, double maxBalance, LongSupplier nanoTime) {
    return new RateLimiter(creditsPerSecond, maxBalance, nanoTime);
  }

  /**
   * Checks whether the provided cost can be spent and deducts it if sufficient credits are
   * available. This method is safe to call concurrently.
   *
   * @param itemCost the number of credits to spend
   * @return {@code true} if the credits were spent
   */
  public boolean trySpend(double itemCost) {
    long cost = (long) (itemCost / creditsPerNanosecond);
    long currentNanos;
    long currentBalanceNanos;
    long availableBalanceAfterWithdrawal;
    do {
      currentBalanceNanos = this.currentBalance.get();
      currentNanos = nanoTime.getAsLong();
      long currentAvailableBalance = currentNanos - currentBalanceNanos;
      if (currentAvailableBalance > maxBalance) {
        currentAvailableBalance = maxBalance;
      }
      availableBalanceAfterWithdrawal = currentAvailableBalance - cost;
      if (availableBalanceAfterWithdrawal < 0) {
        return false;
      }
    } while (!this.currentBalance.compareAndSet(
        currentBalanceNanos, currentNanos - availableBalanceAfterWithdrawal));
    return true;
  }
}
