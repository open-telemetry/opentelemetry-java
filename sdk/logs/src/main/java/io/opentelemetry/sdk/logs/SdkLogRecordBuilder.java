/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.logs;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.Value;
import io.opentelemetry.api.logs.LogRecordBuilder;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.common.impl.ApiUsageLogger;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.common.internal.AttributesMap;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import javax.annotation.Nullable;

/**
 * SDK implementation of {@link LogRecordBuilder}.
 *
 * <p>Note: When context-scoped attributes are enabled, {@link #emit()} mutates the builder's
 * internal attribute storage in-place by appending filtered context-scoped attributes, then
 * transfers ownership of that attribute map directly to the created {@link ReadWriteLogRecord}.
 * Consequently, builder instances are single-use lifecycle objects and reusing a builder across
 * multiple {@link #emit()} calls is unsupported.
 */
class SdkLogRecordBuilder implements LogRecordBuilder {

  private final LoggerSharedState loggerSharedState;
  private final LogLimits logLimits;
  private final SdkLogger logger;

  private final InstrumentationScopeInfo instrumentationScopeInfo;
  private long timestampEpochNanos;
  private long observedTimestampEpochNanos;
  @Nullable private Context context;
  private Severity severity = Severity.UNDEFINED_SEVERITY_NUMBER;
  @Nullable private String severityText;
  @Nullable private Value<?> body;
  @Nullable private String eventName;
  @Nullable private AttributesMap attributes;

  SdkLogRecordBuilder(
      LoggerSharedState loggerSharedState,
      InstrumentationScopeInfo instrumentationScopeInfo,
      SdkLogger logger) {
    this.loggerSharedState = loggerSharedState;
    this.logLimits = loggerSharedState.getLogLimits();
    this.instrumentationScopeInfo = instrumentationScopeInfo;
    this.logger = logger;
  }

  @Override
  public SdkLogRecordBuilder setEventName(String eventName) {
    this.eventName = eventName;
    return this;
  }

  @Override
  public SdkLogRecordBuilder setTimestamp(long timestamp, TimeUnit unit) {
    if (unit == null) {
      ApiUsageLogger.logNullParam(LogRecordBuilder.class, "setTimestamp", "unit");
      return this;
    }
    this.timestampEpochNanos = unit.toNanos(timestamp);
    return this;
  }

  @Override
  public SdkLogRecordBuilder setTimestamp(Instant instant) {
    if (instant == null) {
      ApiUsageLogger.logNullParam(LogRecordBuilder.class, "setTimestamp", "instant");
      return this;
    }
    this.timestampEpochNanos =
        TimeUnit.SECONDS.toNanos(instant.getEpochSecond()) + instant.getNano();
    return this;
  }

  @Override
  public LogRecordBuilder setObservedTimestamp(long timestamp, TimeUnit unit) {
    if (unit == null) {
      ApiUsageLogger.logNullParam(LogRecordBuilder.class, "setObservedTimestamp", "unit");
      return this;
    }
    this.observedTimestampEpochNanos = unit.toNanos(timestamp);
    return this;
  }

  @Override
  public LogRecordBuilder setObservedTimestamp(Instant instant) {
    if (instant == null) {
      ApiUsageLogger.logNullParam(LogRecordBuilder.class, "setObservedTimestamp", "instant");
      return this;
    }
    this.observedTimestampEpochNanos =
        TimeUnit.SECONDS.toNanos(instant.getEpochSecond()) + instant.getNano();
    return this;
  }

  @Override
  public SdkLogRecordBuilder setContext(Context context) {
    this.context = context;
    return this;
  }

  @Override
  public SdkLogRecordBuilder setSeverity(Severity severity) {
    if (severity == null) {
      ApiUsageLogger.logNullParam(LogRecordBuilder.class, "setSeverity", "severity");
      return this;
    }
    this.severity = severity;
    return this;
  }

  @Override
  public SdkLogRecordBuilder setSeverityText(String severityText) {
    this.severityText = severityText;
    return this;
  }

  @Override
  public SdkLogRecordBuilder setBody(String body) {
    if (body == null) {
      ApiUsageLogger.logNullParam(LogRecordBuilder.class, "setBody", "body");
      return this;
    }
    return setBody(Value.of(body));
  }

  @Override
  public SdkLogRecordBuilder setBody(Value<?> value) {
    if (value == null) {
      ApiUsageLogger.logNullParam(LogRecordBuilder.class, "setBody", "body");
      return this;
    }
    this.body = value;
    return this;
  }

  @Override
  public SdkLogRecordBuilder setException(Throwable throwable) {
    if (throwable == null) {
      return this;
    }

    loggerSharedState
        .getExceptionAttributeResolver()
        .setExceptionAttributes(
            this::setExceptionAttribute,
            throwable,
            loggerSharedState.getLogLimits().getMaxAttributeValueLength());

    return this;
  }

  @Override
  public <T> SdkLogRecordBuilder setAttribute(AttributeKey<T> key, @Nullable T value) {
    if (key == null || key.getKey().isEmpty() || value == null) {
      return this;
    }
    if (this.attributes == null) {
      this.attributes =
          AttributesMap.create(
              logLimits.getMaxNumberOfAttributes(), logLimits.getMaxAttributeValueLength());
    }
    this.attributes.put(key, value);
    return this;
  }

  @Override
  public void emit() {
    if (loggerSharedState.hasBeenShutdown()) {
      return;
    }

    if (logger.canEmit()) {
      loggerSharedState.getLoggerInstrumentation().emitLog();
    }

    Context context = this.context == null ? Context.current() : this.context;
    if (!logger.isEnabled(severity, context)) {
      return;
    }
    long observedTimestampEpochNanos =
        this.observedTimestampEpochNanos == 0
            ? this.loggerSharedState.getClock().now()
            : this.observedTimestampEpochNanos;

    loggerSharedState
        .getLogRecordProcessor()
        .onEmit(context, createLogRecord(context, observedTimestampEpochNanos));
  }

  /**
   * Sets an exception-derived attribute only if it hasn't already been set by the user. This
   * ensures user-set attributes take precedence over exception-derived attributes.
   */
  protected <T> void setExceptionAttribute(AttributeKey<T> key, @Nullable T value) {
    if (key == null || key.getKey().isEmpty() || value == null) {
      return;
    }
    if (attributes == null || attributes.get(key) == null) {
      setAttribute(key, value);
    }
  }

  @SuppressWarnings("rawtypes")
  private void populateContextAttributes(Context context) {
    BiPredicate<InstrumentationScopeInfo, AttributeKey<?>> filter =
        loggerSharedState.getContextScopedAttributesFilter();
    if (filter == null || !SdkLogger.INCUBATOR_AVAILABLE) {
      return;
    }
    Attributes contextAttributes = IncubatingUtil.getContextAttributes(context);
    if (contextAttributes.isEmpty()) {
      return;
    }
    AttributesMap attrs = this.attributes;
    if (attrs == null) {
      attrs =
          AttributesMap.create(
              logLimits.getMaxNumberOfAttributes(), logLimits.getMaxAttributeValueLength());
      this.attributes = attrs;
    }
    AttributesMap nonNullAttrs = attrs;
    contextAttributes.forEach((key, value) -> {
      if (!filter.test(instrumentationScopeInfo, key)) {
        return;
      }
      if (!nonNullAttrs.containsKey(key.getKey())) {
        nonNullAttrs.put((AttributeKey) key, value);
      }
    });
  }

  protected ReadWriteLogRecord createLogRecord(Context context, long observedTimestampEpochNanos) {
    populateContextAttributes(context);
    return SdkReadWriteLogRecord.create(
        loggerSharedState.getLogLimits(),
        loggerSharedState.getResource(),
        instrumentationScopeInfo,
        timestampEpochNanos,
        observedTimestampEpochNanos,
        Span.fromContext(context).getSpanContext(),
        severity,
        severityText,
        body,
        attributes,
        eventName);
  }
}
