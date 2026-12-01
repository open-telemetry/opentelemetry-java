/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.logs.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.netmikey.logunit.api.LogCapturer;
import io.opentelemetry.internal.testing.slf4j.SuppressLogger;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@SuppressLogger(GuardedLoggerTest.class)
class GuardedLoggerTest {
  @RegisterExtension
  LogCapturer logs =
      LogCapturer.create()
          .captureForLogger(GuardedLoggerTest.class.getName(), org.slf4j.event.Level.TRACE);

  @Test
  void delegation() {
    GuardedLogger logger = new GuardedLogger(Logger.getLogger(GuardedLoggerTest.class.getName()));
    RuntimeException failure = new RuntimeException("failure");

    logger.log(Level.WARNING, "warning");
    logger.log(Level.FINE, "details", failure);

    assertThat(
            logs.assertContains(event -> event.getLevel() == org.slf4j.event.Level.WARN, "warning")
                .getThrowable())
        .isNull();
    assertThat(
            logs.assertContains(event -> event.getLevel() == org.slf4j.event.Level.DEBUG, "details")
                .getThrowable())
        .isSameAs(failure);
  }

  @Test
  void disabledLevel() {
    Logger delegate = mock(Logger.class);
    GuardedLogger logger = new GuardedLogger(delegate);

    assertThat(logger.isLoggable(Level.FINE)).isFalse();
    logger.log(Level.FINE, "disabled");

    verify(delegate, never()).log(any(), anyString(), nullable(Throwable.class));
  }

  private static Stream<Arguments> recursiveLoggers() {
    return Stream.of(
        Arguments.argumentSet("same instance", false),
        Arguments.argumentSet("different instance", true));
  }

  @ParameterizedTest
  @MethodSource("recursiveLoggers")
  void suppressesReentrantLogging(boolean differentInstance) {
    Logger delegate = mock(Logger.class);
    when(delegate.isLoggable(Level.WARNING)).thenReturn(true);
    when(delegate.isLoggable(Level.FINE)).thenReturn(true);
    GuardedLogger logger = new GuardedLogger(delegate);
    Logger otherDelegate = mock(Logger.class);
    when(otherDelegate.isLoggable(Level.FINE)).thenReturn(true);
    GuardedLogger nestedLogger = differentInstance ? new GuardedLogger(otherDelegate) : logger;
    doAnswer(
            invocation -> {
              assertThat(nestedLogger.isLoggable(Level.FINE)).isFalse();
              nestedLogger.log(Level.FINE, "nested", new RuntimeException());
              return null;
            })
        .when(delegate)
        .log(Level.WARNING, "outer", (Throwable) null);

    logger.log(Level.WARNING, "outer");
    logger.log(Level.WARNING, "later");

    verify(delegate).log(Level.WARNING, "outer", (Throwable) null);
    verify(delegate).log(Level.WARNING, "later", (Throwable) null);
    verify(delegate, times(2)).log(any(), anyString(), nullable(Throwable.class));
    verifyNoInteractions(otherDelegate);
  }

  private static Stream<Arguments> loggingFailures() {
    return Stream.of(
        Arguments.argumentSet("exception", new IllegalStateException()),
        Arguments.argumentSet("error", new AssertionError()));
  }

  @ParameterizedTest
  @MethodSource("loggingFailures")
  void releasesGuardAfterFailure(Throwable failure) {
    Logger delegate = mock(Logger.class);
    when(delegate.isLoggable(Level.WARNING)).thenReturn(true);
    GuardedLogger logger = new GuardedLogger(delegate);
    doThrow(failure).when(delegate).log(Level.WARNING, "fails", (Throwable) null);

    assertThatThrownBy(() -> logger.log(Level.WARNING, "fails")).isSameAs(failure);
    logger.log(Level.WARNING, "later");

    verify(delegate).log(Level.WARNING, "later", (Throwable) null);
  }

  @Test
  void doesNotSuppressOtherThreads() {
    Logger delegate = mock(Logger.class);
    when(delegate.isLoggable(Level.WARNING)).thenReturn(true);
    GuardedLogger logger = new GuardedLogger(delegate);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      doAnswer(
              invocation -> {
                executor
                    .submit(() -> logger.log(Level.WARNING, "other thread"))
                    .get(10, TimeUnit.SECONDS);
                return null;
              })
          .when(delegate)
          .log(Level.WARNING, "outer", (Throwable) null);

      logger.log(Level.WARNING, "outer");

      verify(delegate).log(Level.WARNING, "other thread", (Throwable) null);
    } finally {
      executor.shutdownNow();
    }
  }
}
