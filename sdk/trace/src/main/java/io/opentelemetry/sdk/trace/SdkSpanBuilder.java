/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.trace;

import static io.opentelemetry.api.common.AttributeKey.booleanKey;
import static io.opentelemetry.api.common.AttributeKey.doubleKey;
import static io.opentelemetry.api.common.AttributeKey.longKey;
import static io.opentelemetry.api.common.AttributeKey.stringKey;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.internal.ImmutableSpanContext;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanId;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceId;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.common.impl.ApiUsageLogger;
import io.opentelemetry.common.impl.ThrottlingLogger;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.common.internal.AttributeUtil;
import io.opentelemetry.sdk.common.internal.AttributesMap;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.samplers.SamplingDecision;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nullable;

/** {@link SdkSpanBuilder} is SDK implementation of {@link SpanBuilder}. */
class SdkSpanBuilder implements SpanBuilder {

  private static final ThrottlingLogger logger =
      ThrottlingLogger.create(Logger.getLogger(SdkSpanBuilder.class.getName()));

  private static final int MAX_TYPE_LENGTH = 255;

  private static final Span RANDOM_TRACE_ID_PRIMORDIAL_SPAN =
      Span.wrap(
          SpanContext.create(
              TraceId.getInvalid(),
              SpanId.getInvalid(),
              TraceFlags.builder().setRandomTraceId(true).build(),
              TraceState.getDefault()));

  // Pre-built for the common case where parentContext is root (no extra context to preserve).
  private static final Context ROOT_CONTEXT_WITH_RANDOM_TRACE_ID_BIT =
      Context.root().with(RANDOM_TRACE_ID_PRIMORDIAL_SPAN);
  private static final Context NO_PARENT =
      Context.root().with(ContextKey.named("opentelemetry-no-parent"), Boolean.TRUE);

  private final String spanName;
  private final InstrumentationScopeInfo instrumentationScopeInfo;
  private final TracerSharedState tracerSharedState;
  private final SpanLimits spanLimits;

  @Nullable private Context parent; // null means: Use current context.
  private SpanKind spanKind = SpanKind.INTERNAL;
  @Nullable private String type;
  @Nullable private AttributesMap attributes;
  @Nullable private List<LinkData> links;
  private int totalNumberOfLinksAdded = 0;
  private long startEpochNanos = 0;

  SdkSpanBuilder(
      String spanName,
      InstrumentationScopeInfo instrumentationScopeInfo,
      TracerSharedState tracerSharedState,
      SpanLimits spanLimits) {
    this.spanName = spanName;
    this.instrumentationScopeInfo = instrumentationScopeInfo;
    this.tracerSharedState = tracerSharedState;
    this.spanLimits = spanLimits;
  }

  @Override
  public SpanBuilder setParent(Context context) {
    if (context == null) {
      return this;
    }
    this.parent = context;
    return this;
  }

  @Override
  public SpanBuilder setNoParent() {
    this.parent = NO_PARENT;
    return this;
  }

  @Override
  public SpanBuilder setSpanKind(SpanKind spanKind) {
    if (spanKind == null) {
      return this;
    }
    this.spanKind = spanKind;
    return this;
  }

  public SpanBuilder setType(String type) {
    if (type == null) {
      ApiUsageLogger.logNullParam(SpanBuilder.class, "setType", "type");
      return this;
    }
    if (type.isEmpty()) {
      return this;
    }
    this.type = type;
    return this;
  }

  @Override
  public SpanBuilder addLink(SpanContext spanContext) {
    if (spanContext == null || (!spanContext.isValid() && spanContext.getTraceState().isEmpty())) {
      return this;
    }
    addLink(LinkData.create(spanContext));
    return this;
  }

  @Override
  public SpanBuilder addLink(SpanContext spanContext, Attributes attributes) {
    if (spanContext == null) {
      return this;
    }
    if (attributes == null) {
      attributes = Attributes.empty();
    }
    if (!spanContext.isValid() && attributes.isEmpty() && spanContext.getTraceState().isEmpty()) {
      return this;
    }
    int totalAttributeCount = attributes.size();
    addLink(
        LinkData.create(
            spanContext,
            AttributeUtil.applyAttributesLimit(
                attributes,
                spanLimits.getMaxNumberOfAttributesPerLink(),
                spanLimits.getMaxAttributeValueLength()),
            totalAttributeCount));
    return this;
  }

  private void addLink(LinkData link) {
    totalNumberOfLinksAdded++;
    if (links == null) {
      links = new ArrayList<>(spanLimits.getMaxNumberOfLinks());
    }

    // don't bother doing anything with any links beyond the max.
    if (links.size() == spanLimits.getMaxNumberOfLinks()) {
      return;
    }

    links.add(link);
  }

  @Override
  public SpanBuilder setAttribute(String key, @Nullable String value) {
    return setAttribute(stringKey(key), value);
  }

  @Override
  public SpanBuilder setAttribute(String key, long value) {
    return setAttribute(longKey(key), value);
  }

  @Override
  public SpanBuilder setAttribute(String key, double value) {
    return setAttribute(doubleKey(key), value);
  }

  @Override
  public SpanBuilder setAttribute(String key, boolean value) {
    return setAttribute(booleanKey(key), value);
  }

  @Override
  public <T> SpanBuilder setAttribute(AttributeKey<T> key, @Nullable T value) {
    if (key == null || key.getKey().isEmpty() || value == null) {
      return this;
    }
    attributes().put(key, value);
    return this;
  }

  @Override
  public SpanBuilder setStartTimestamp(long startTimestamp, TimeUnit unit) {
    if (startTimestamp < 0 || unit == null) {
      return this;
    }
    startEpochNanos = unit.toNanos(startTimestamp);
    return this;
  }

  @Override
  @SuppressWarnings({"rawtypes", "ReferenceEquality"})
  public Span startSpan() {
    boolean isNoParent = parent == NO_PARENT;
    Context parentContext =
        isNoParent ? Context.root() : (parent == null ? Context.current() : parent);
    Span parentSpan = Span.fromContext(parentContext);
    SpanContext parentSpanContext = parentSpan.getSpanContext();
    String traceId;
    boolean isTraceIdRandom;
    IdGenerator idGenerator = tracerSharedState.getIdGenerator();
    String spanId = idGenerator.generateSpanId();

    Context parentContextForSampler = parentContext;
    if (!parentSpanContext.isValid()) {
      // New root span.
      traceId = idGenerator.generateTraceId();
      if (idGenerator.generatesRandomTraceIds()) {
        isTraceIdRandom = true;
        // Replace parentContext for sampling with one with RANDOM_TRACE_ID bit set.
        // Use the pre-built singleton when parentContext is root to avoid an allocation;
        // otherwise graft onto parentContext to preserve any extra context values. An invalid
        // parent span may still carry a TraceState (for example explicit randomness), which the
        // sampler needs to see, so keep it on the span used for sampling.
        Span samplingParentSpan = RANDOM_TRACE_ID_PRIMORDIAL_SPAN;
        TraceState parentTraceState = parentSpanContext.getTraceState();
        if (!parentTraceState.isEmpty()) {
          samplingParentSpan =
              Span.wrap(
                  SpanContext.create(
                      TraceId.getInvalid(),
                      SpanId.getInvalid(),
                      RANDOM_TRACE_ID_PRIMORDIAL_SPAN.getSpanContext().getTraceFlags(),
                      parentTraceState));
        }
        parentContextForSampler =
            parentContext == Context.root()
                ? ROOT_CONTEXT_WITH_RANDOM_TRACE_ID_BIT
                : parentContext.with(samplingParentSpan);
      } else {
        isTraceIdRandom = false;
      }
    } else {
      // New child span.
      traceId = parentSpanContext.getTraceId();
      isTraceIdRandom = parentSpanContext.getTraceFlags().isTraceIdRandom();
    }
    List<LinkData> currentLinks = links;
    List<LinkData> immutableLinks =
        currentLinks == null ? Collections.emptyList() : Collections.unmodifiableList(currentLinks);
    // Avoid any possibility to modify the links list by adding links to the Builder after the
    // startSpan is called. If that happens all the links will be added in a new list.
    links = null;
    BiPredicate<InstrumentationScopeInfo, AttributeKey<?>> filter =
        tracerSharedState.getContextScopedAttributesFilter();
    if (filter != null && SdkTracer.INCUBATOR_AVAILABLE) {
      Context contextForAttributes = isNoParent ? Context.current() : parentContext;
      Attributes contextAttributes = IncubatingUtil.getContextAttributes(contextForAttributes);
      if (!contextAttributes.isEmpty()) {
        AttributesMap spanAttributes = attributes();
        contextAttributes.forEach((key, value) -> {
          if (!filter.test(instrumentationScopeInfo, key)) {
            return;
          }
          if (!spanAttributes.containsKey(key.getKey())) {
            spanAttributes.put((AttributeKey) key, value);
          }
        });
      }
    }
    Attributes immutableAttributes = attributes == null ? Attributes.empty() : attributes;
    String validatedType = type;
    if (validatedType != null && !isValidType(validatedType)) {
      if (logger.isLoggable(Level.WARNING)) {
        logger.log(
            Level.WARNING,
            "Span type \""
                + (validatedType.length() > MAX_TYPE_LENGTH
                    ? validatedType.substring(0, MAX_TYPE_LENGTH) + "..."
                    : validatedType)
                + "\" is invalid, creating span without a type. Span types must consist of "
                + MAX_TYPE_LENGTH
                + " or fewer characters including alphanumeric, _, ., -, /, and start with a"
                + " letter.");
      }
      validatedType = null;
    }
    SamplingResult samplingResult =
        tracerSharedState
            .getSampler()
            .shouldSample(
                parentContextForSampler,
                traceId,
                spanName,
                spanKind,
                immutableAttributes,
                immutableLinks);
    SamplingDecision samplingDecision = samplingResult.getDecision();

    TraceState samplingResultTraceState =
        samplingResult.getUpdatedTraceState(parentSpanContext.getTraceState());
    SpanContext spanContext =
        ImmutableSpanContext.create(
            traceId,
            spanId,
            TraceFlags.builder()
                .setSampled(isSampled(samplingDecision))
                .setRandomTraceId(isTraceIdRandom)
                .build(),
            samplingResultTraceState,
            /* remote= */ false,
            tracerSharedState.isIdGeneratorSafeToSkipIdValidation());

    Runnable recordEndSpanMetrics =
        tracerSharedState.getTracerInstrumentation().startSpan(parentSpanContext, samplingDecision);

    if (!isRecording(samplingDecision)) {
      return Span.wrap(spanContext);
    }
    Attributes samplingAttributes = samplingResult.getAttributes();
    if (!samplingAttributes.isEmpty()) {
      samplingAttributes.forEach((key, value) -> attributes().put((AttributeKey) key, value));
    }

    // Avoid any possibility to modify the attributes by adding attributes to the Builder after the
    // startSpan is called. If that happens all the attributes will be added in a new map.
    AttributesMap recordedAttributes = attributes;
    attributes = null;

    return SdkSpan.startSpan(
        spanContext,
        spanName,
        instrumentationScopeInfo,
        spanKind,
        validatedType,
        parentSpan,
        parentContext,
        spanLimits,
        tracerSharedState.getActiveSpanProcessor(),
        tracerSharedState.getExceptionAttributesResolver(),
        tracerSharedState.getClock(),
        tracerSharedState.getResource(),
        recordedAttributes,
        currentLinks,
        totalNumberOfLinksAdded,
        startEpochNanos,
        recordEndSpanMetrics);
  }

  private AttributesMap attributes() {
    AttributesMap attributes = this.attributes;
    if (attributes == null) {
      this.attributes =
          AttributesMap.create(
              spanLimits.getMaxNumberOfAttributes(), spanLimits.getMaxAttributeValueLength());
      attributes = this.attributes;
    }
    return attributes;
  }

  // Visible for testing
  static boolean isValidType(String type) {
    int length = type.length();
    if (length > MAX_TYPE_LENGTH) {
      return false;
    }
    for (int i = 0; i < length; i++) {
      char c = type.charAt(i);
      if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
        continue;
      }
      if (i == 0) {
        return false;
      }
      if ((c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-' || c == '/') {
        continue;
      }
      return false;
    }
    return true;
  }

  // Visible for testing
  static boolean isRecording(SamplingDecision decision) {
    return SamplingDecision.RECORD_ONLY.equals(decision)
        || SamplingDecision.RECORD_AND_SAMPLE.equals(decision);
  }

  // Visible for testing
  static boolean isSampled(SamplingDecision decision) {
    return SamplingDecision.RECORD_AND_SAMPLE.equals(decision);
  }
}
