/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.logs;

import static io.opentelemetry.api.common.AttributeKey.booleanKey;
import static io.opentelemetry.api.common.AttributeKey.doubleKey;
import static io.opentelemetry.api.common.AttributeKey.longKey;
import static io.opentelemetry.api.common.AttributeKey.stringKey;
import static io.opentelemetry.api.common.AttributeKey.valueKey;
import static io.opentelemetry.sdk.testing.assertj.OpenTelemetryAssertions.assertThat;
import static io.opentelemetry.sdk.testing.assertj.OpenTelemetryAssertions.equalTo;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.Value;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.internal.testing.slf4j.SuppressLogger;
import io.opentelemetry.sdk.common.Clock;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.common.internal.ExceptionAttributeResolver;
import io.opentelemetry.sdk.logs.internal.LoggerConfig;
import io.opentelemetry.sdk.resources.Resource;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SdkLogRecordBuilderTest {

  private static final Resource RESOURCE = Resource.empty();
  private static final InstrumentationScopeInfo SCOPE_INFO = InstrumentationScopeInfo.empty();

  @Mock LoggerSharedState loggerSharedState;
  @Mock Clock clock;

  private final AtomicReference<ReadWriteLogRecord> emittedLog = new AtomicReference<>();
  private SdkLogRecordBuilder builder;

  @Test
  void nullRuntimeArgumentsRetainExistingValues() {
    builder
        .setTimestamp(12, TimeUnit.NANOSECONDS)
        .setObservedTimestamp(34, TimeUnit.NANOSECONDS)
        .setSeverity(Severity.WARN)
        .setBody("original");

    assertThat(builder.setTimestamp(56, null)).isSameAs(builder);
    assertThat(builder.setTimestamp(null)).isSameAs(builder);
    assertThat(builder.setObservedTimestamp(78, null)).isSameAs(builder);
    assertThat(builder.setObservedTimestamp(null)).isSameAs(builder);
    assertThat(builder.setSeverity(null)).isSameAs(builder);
    assertThat(builder.setBody((String) null)).isSameAs(builder);
    assertThat(builder.setBody((Value<?>) null)).isSameAs(builder);
    builder.emit();

    assertThat(emittedLog.get().toLogRecordData())
        .hasTimestamp(12)
        .hasObservedTimestamp(34)
        .hasSeverity(Severity.WARN)
        .hasBody("original");
  }

  @BeforeEach
  void setup() {
    when(loggerSharedState.getLogLimits()).thenReturn(LogLimits.getDefault());
    when(loggerSharedState.getLogRecordProcessor())
        .thenReturn((context, logRecord) -> emittedLog.set(logRecord));
    when(loggerSharedState.getResource()).thenReturn(RESOURCE);
    when(loggerSharedState.getClock()).thenReturn(clock);
    when(loggerSharedState.getLoggerInstrumentation())
        .thenReturn(new SdkLoggerInstrumentation(MeterProvider::noop));
    when(loggerSharedState.getExceptionAttributeResolver())
        .thenReturn(ExceptionAttributeResolver.getDefault());

    SdkLogger logger = new SdkLogger(loggerSharedState, SCOPE_INFO, LoggerConfig.enabled());
    builder = new SdkLogRecordBuilder(loggerSharedState, SCOPE_INFO, logger);
  }

  @Test
  void emit_AllFields() {
    Instant timestamp = Instant.now();
    Instant observedTimestamp = Instant.now().plusNanos(100);

    String eventName = "my.event.name";
    String bodyStr = "body";
    String sevText = "sevText";
    Severity severity = Severity.DEBUG3;
    SpanContext spanContext =
        SpanContext.create(
            "33333333333333333333333333333333",
            "7777777777777777",
            TraceFlags.getSampled(),
            TraceState.getDefault());

    builder.setEventName(eventName);
    builder.setBody(bodyStr);
    builder.setTimestamp(123, TimeUnit.SECONDS);
    builder.setTimestamp(timestamp);
    builder.setObservedTimestamp(456, TimeUnit.SECONDS);
    builder.setObservedTimestamp(observedTimestamp);
    builder.setAttribute((String) null, (String) null);
    builder.setAttribute(AttributeKey.stringKey("k1"), "v1");
    builder.setAllAttributes(Attributes.builder().put("k2", "v2").put("k3", "v3").build());
    builder.setContext(Span.wrap(spanContext).storeInContext(Context.root()));
    builder.setSeverity(severity);
    builder.setSeverityText(sevText);
    builder.emit();
    assertThat(emittedLog.get().toLogRecordData())
        .hasResource(RESOURCE)
        .hasInstrumentationScope(SCOPE_INFO)
        .hasEventName(eventName)
        .hasBody(bodyStr)
        .hasTimestamp(TimeUnit.SECONDS.toNanos(timestamp.getEpochSecond()) + timestamp.getNano())
        .hasObservedTimestamp(
            TimeUnit.SECONDS.toNanos(observedTimestamp.getEpochSecond())
                + observedTimestamp.getNano())
        .hasAttributes(Attributes.builder().put("k1", "v1").put("k2", "v2").put("k3", "v3").build())
        .hasSpanContext(spanContext)
        .hasSeverity(severity)
        .hasSeverityText(sevText);
  }

  @Test
  void emit_NoFields() {
    when(clock.now()).thenReturn(10L);

    builder.emit();

    assertThat(emittedLog.get().toLogRecordData())
        .hasResource(RESOURCE)
        .hasInstrumentationScope(SCOPE_INFO)
        .hasBody((Value<?>) null)
        .hasTimestamp(0L)
        .hasObservedTimestamp(10L)
        .hasAttributes(Attributes.empty())
        .hasSpanContext(SpanContext.getInvalid())
        .hasSeverity(Severity.UNDEFINED_SEVERITY_NUMBER);
  }

  private static Stream<Arguments> nonfatalProcessorFailures() {
    return Stream.of(
        Arguments.argumentSet("runtime exception", new IllegalStateException()),
        Arguments.argumentSet("checked exception", new Exception()),
        Arguments.argumentSet("nonfatal error", new AssertionError()));
  }

  @ParameterizedTest
  @MethodSource("nonfatalProcessorFailures")
  @SuppressLogger(LogRecordProcessorUtil.class)
  void emit_processorThrows(Throwable failure) {
    LogRecordProcessor processor = mock(LogRecordProcessor.class);
    when(loggerSharedState.getLogRecordProcessor()).thenReturn(processor);
    doAnswer(
            invocation -> {
              throw failure;
            })
        .when(processor)
        .onEmit(any(), any());

    assertThatCode(builder::emit).doesNotThrowAnyException();
    verify(processor).onEmit(any(), any());
  }

  @Test
  void emit_processorThrowsFatalError() {
    LinkageError failure = new LinkageError();
    when(loggerSharedState.getLogRecordProcessor())
        .thenReturn((context, logRecord) -> {
          throw failure;
        });

    assertThatThrownBy(builder::emit).isSameAs(failure);
  }

  @Test
  void emit_ChecksLoggerIsEnabled() {
    SdkLogger logger = mock(SdkLogger.class);
    builder = new SdkLogRecordBuilder(loggerSharedState, SCOPE_INFO, logger);

    Severity severity = Severity.WARN;
    Context context = Context.current();

    // Configure mock to return false (disabled)
    when(logger.isEnabled(severity, context)).thenReturn(false);

    builder.setSeverity(severity).setContext(context).emit();

    // Verify isEnabled was called with correct parameters
    verify(logger).isEnabled(eq(severity), eq(context));

    // Verify log was not processed (because isEnabled returned false)
    assertThat(emittedLog.get()).isNull();
  }

  @Test
  void testConvenienceAttributeMethods() {
    builder
        .setAttribute("foo", "bar")
        .setAttribute("lk", 12L)
        .setAttribute("dk", 12.123)
        .setAttribute("bk", true)
        .setAttribute("ik", 13)
        .setAttribute("vk", Value.of(new byte[] {1, 2, 3}))
        .emit();
    assertThat(emittedLog.get().toLogRecordData())
        .hasAttributesSatisfyingExactly(
            equalTo(stringKey("foo"), "bar"),
            equalTo(longKey("lk"), 12L),
            equalTo(doubleKey("dk"), 12.123),
            equalTo(booleanKey("bk"), true),
            equalTo(longKey("ik"), 13L),
            equalTo(valueKey("vk"), Value.of(new byte[] {1, 2, 3})));
  }

  @Test
  void setException() {
    Exception exception = new Exception("error");

    builder.setException(exception).emit();

    assertThat(emittedLog.get().toLogRecordData()).hasException(exception);
  }

  @Test
  void setException_UserAttributesTakePrecedence() {
    builder
        .setAttribute(stringKey("exception.message"), "custom message")
        .setException(new Exception("error"))
        .emit();

    assertThat(emittedLog.get().toLogRecordData())
        .hasAttributesSatisfying(attributes -> {
          assertThat(attributes.get(stringKey("exception.type"))).isEqualTo("java.lang.Exception");
          assertThat(attributes.get(stringKey("exception.message"))).isEqualTo("custom message");
          assertThat(attributes.get(stringKey("exception.stacktrace"))).isNotNull();
        });
  }
}
