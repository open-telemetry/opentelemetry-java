/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.logs.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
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
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.internal.testing.slf4j.SuppressLogger;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
    GuardedLogger logger = new GuardedLogger(GuardedLoggerTest.class);
    RuntimeException failure = new RuntimeException("failure");
    Context original = Context.current();

    logger.log(original, Level.WARNING, "warning");
    logger.log(original, Level.FINE, "details", failure);
    logger.logThrottled(original, Level.WARNING, "throttled warning");

    assertThat(Context.current()).isSameAs(original);

    assertThat(
            logs.assertContains(event -> event.getLevel() == org.slf4j.event.Level.WARN, "warning")
                .getThrowable())
        .isNull();
    assertThat(
            logs.assertContains(event -> event.getLevel() == org.slf4j.event.Level.DEBUG, "details")
                .getThrowable())
        .isSameAs(failure);
    assertThat(
            logs.assertContains(
                    event -> event.getLevel() == org.slf4j.event.Level.WARN, "throttled warning")
                .getThrowable())
        .isNull();
  }

  @Test
  void disabledLevel() {
    Logger delegate = mock(Logger.class);
    GuardedLogger logger = new GuardedLogger(delegate);

    assertThat(logger.isLoggable(Context.current(), Level.FINE)).isFalse();
    logger.log(Context.current(), Level.FINE, "disabled");
    logger.logThrottled(Context.current(), Level.FINE, "disabled");

    verify(delegate, never()).log(any(), anyString());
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
    ContextKey<String> contextKey = ContextKey.named("test-key");
    Context original = Context.current();
    Context context = original.with(contextKey, "value");
    doAnswer(
            invocation -> {
              assertThat(Context.current().get(contextKey)).isEqualTo("value");
              assertThat(nestedLogger.isLoggable(Context.current(), Level.FINE)).isFalse();
              nestedLogger.log(Context.current(), Level.FINE, "nested", new RuntimeException());
              return null;
            })
        .when(delegate)
        .log(Level.WARNING, "outer", (Throwable) null);

    logger.log(context, Level.WARNING, "outer");
    logger.log(context, Level.WARNING, "later");

    assertThat(Context.current()).isSameAs(original);

    verify(delegate).log(Level.WARNING, "outer", (Throwable) null);
    verify(delegate).log(Level.WARNING, "later", (Throwable) null);
    verify(delegate, times(2)).log(any(), anyString(), nullable(Throwable.class));
    verifyNoInteractions(otherDelegate);
  }

  @Test
  void suppressesReentrantThrottledLogging() {
    Logger delegate = mock(Logger.class);
    when(delegate.isLoggable(Level.WARNING)).thenReturn(true);
    when(delegate.isLoggable(Level.FINE)).thenReturn(true);
    GuardedLogger logger = new GuardedLogger(delegate);
    ContextKey<String> contextKey = ContextKey.named("test-key");
    Context original = Context.current();
    Context context = original.with(contextKey, "value");
    doAnswer(
            invocation -> {
              assertThat(Context.current().get(contextKey)).isEqualTo("value");
              logger.logThrottled(Context.current(), Level.WARNING, "nested");
              logger.log(Context.current(), Level.FINE, "nested");
              return null;
            })
        .when(delegate)
        .log(eq(Level.WARNING), anyString());

    for (int i = 0; i < 6; i++) {
      logger.logThrottled(context, Level.WARNING, "warning");
    }

    assertThat(Context.current()).isSameAs(original);
    verify(delegate, never()).log(Level.WARNING, "nested");
    verify(delegate, times(6)).log(Level.WARNING, "warning");
    verify(delegate, never()).log(eq(Level.FINE), anyString(), nullable(Throwable.class));
    verify(delegate)
        .log(
            Level.WARNING,
            "Too many log messages detected. Will only log 1 time(s) per minute from now on.");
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

    Context original = Context.current();
    Context context = original.with(ContextKey.named("test-key"), "value");
    assertThatThrownBy(() -> logger.log(context, Level.WARNING, "fails")).isSameAs(failure);
    assertThat(Context.current()).isSameAs(original);
    logger.log(context, Level.WARNING, "later");

    verify(delegate).log(Level.WARNING, "later", (Throwable) null);
  }

  @Test
  void suppressesPropagatedLogging() throws Exception {
    Logger delegate = mock(Logger.class);
    when(delegate.isLoggable(Level.WARNING)).thenReturn(true);
    GuardedLogger logger = new GuardedLogger(delegate);
    Logger otherDelegate = mock(Logger.class);
    when(otherDelegate.isLoggable(Level.WARNING)).thenReturn(true);
    GuardedLogger nestedLogger = new GuardedLogger(otherDelegate);
    AtomicReference<Context> capturedContext = new AtomicReference<>();
    doAnswer(
            invocation -> {
              capturedContext.set(Context.current());
              return null;
            })
        .when(delegate)
        .log(Level.WARNING, "outer", (Throwable) null);

    logger.log(Context.current(), Level.WARNING, "outer");

    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      executor
          .submit(() -> {
            Context context = capturedContext.get();
            assertThat(nestedLogger.isLoggable(context, Level.WARNING)).isFalse();
            nestedLogger.log(context, Level.WARNING, "propagated");
          })
          .get(10, TimeUnit.SECONDS);
      verifyNoInteractions(otherDelegate);

      executor
          .submit(() -> nestedLogger.log(Context.current(), Level.WARNING, "independent"))
          .get(10, TimeUnit.SECONDS);
      verify(otherDelegate).log(Level.WARNING, "independent", (Throwable) null);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void doesNotSuppressOtherThreadsWithoutPropagation() {
    Logger delegate = mock(Logger.class);
    when(delegate.isLoggable(Level.WARNING)).thenReturn(true);
    GuardedLogger logger = new GuardedLogger(delegate);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      doAnswer(
              invocation -> {
                executor
                    .submit(() -> logger.log(Context.current(), Level.WARNING, "other thread"))
                    .get(10, TimeUnit.SECONDS);
                return null;
              })
          .when(delegate)
          .log(Level.WARNING, "outer", (Throwable) null);

      logger.log(Context.current(), Level.WARNING, "outer");

      verify(delegate).log(Level.WARNING, "other thread", (Throwable) null);
    } finally {
      executor.shutdownNow();
    }
  }
}
