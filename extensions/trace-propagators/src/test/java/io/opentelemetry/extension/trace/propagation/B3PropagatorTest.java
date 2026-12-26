/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.extension.trace.propagation;

import static io.opentelemetry.extension.trace.propagation.B3Propagator.DEBUG_CONTEXT_KEY;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.netmikey.logunit.api.LogCapturer;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanId;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceId;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapSetter;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.event.Level;

/** Unit tests for {@link B3Propagator}. */
class B3PropagatorTest {

  private static final String TRACE_ID = "ff000000000000000000000000000041";
  private static final String EXTRA_TRACE_ID = "ff000000000000000000000000000045";
  private static final String TRACE_ID_ALL_ZERO = "00000000000000000000000000000000";
  private static final String SHORT_TRACE_ID = "ff00000000000000";
  private static final String SHORT_TRACE_ID_FULL = StringUtils.padLeft(SHORT_TRACE_ID, 32);
  private static final String SPAN_ID = "ff00000000000041";
  private static final String EXTRA_SPAN_ID = "ff00000000000045";
  private static final String SPAN_ID_ALL_ZERO = "0000000000000000";
  private static final TextMapSetter<Map<String, String>> setter = Map::put;
  private static final TextMapGetter<Map<String, String>> getter =
      new TextMapGetter<Map<String, String>>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
          return carrier.keySet();
        }

        @Nullable
        @Override
        public String get(Map<String, String> carrier, String key) {
          return carrier.get(key);
        }
      };
  private final B3Propagator b3Propagator = B3Propagator.injectingMultiHeaders();
  private final B3Propagator b3PropagatorSingleHeader = B3Propagator.injectingSingleHeader();

  @RegisterExtension
  LogCapturer logs =
      LogCapturer.create().captureForType(B3PropagatorExtractorMultipleHeaders.class, Level.DEBUG);

  private static SpanContext getSpanContext(Context context) {
    return Span.fromContext(context).getSpanContext();
  }

  private static Context withSpanContext(SpanContext spanContext, Context context) {
    return context.with(Span.wrap(spanContext));
  }

  @Test
  void inject_invalidContext() {
    Map<String, String> carrier = new LinkedHashMap<>();
    b3Propagator.inject(
        withSpanContext(
            SpanContext.create(
                TraceId.getInvalid(),
                SpanId.getInvalid(),
                TraceFlags.getSampled(),
                TraceState.builder().put("foo", "bar").build()),
            Context.current()),
        carrier,
        setter);
    assertThat(carrier).hasSize(0);
  }

  @Test
  void inject_SampledContext() {
    Map<String, String> carrier = new LinkedHashMap<>();
    b3Propagator.inject(
        withSpanContext(
            SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()),
            Context.current()),
        carrier,
        setter);
    assertThat(carrier).containsEntry(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    assertThat(carrier).containsEntry(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    assertThat(carrier).containsEntry(B3Propagator.SAMPLED_HEADER, "1");
  }

  @Test
  void inject_SampledContext_nullCarrierUsage() {
    Map<String, String> carrier = new LinkedHashMap<>();
    b3Propagator.inject(
        withSpanContext(
            SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()),
            Context.current()),
        null,
        (TextMapSetter<Map<String, String>>) (ignored, key, value) -> carrier.put(key, value));
    assertThat(carrier).containsEntry(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    assertThat(carrier).containsEntry(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    assertThat(carrier).containsEntry(B3Propagator.SAMPLED_HEADER, "1");
  }

  @Test
  void inject_NotSampledContext() {
    Map<String, String> carrier = new LinkedHashMap<>();
    b3Propagator.inject(
        withSpanContext(
            SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getDefault(), TraceState.getDefault()),
            Context.current()),
        carrier,
        setter);
    assertThat(carrier).containsEntry(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    assertThat(carrier).containsEntry(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    assertThat(carrier).containsEntry(B3Propagator.SAMPLED_HEADER, "0");
  }

  @Test
  void inject_nullContext() {
    Map<String, String> carrier = new LinkedHashMap<>();
    b3Propagator.inject(null, carrier, setter);
    assertThat(carrier).isEmpty();
    b3PropagatorSingleHeader.inject(null, carrier, setter);
    assertThat(carrier).isEmpty();
  }

  @Test
  void inject_nullSetter() {
    Map<String, String> carrier = new LinkedHashMap<>();
    Context context =
        withSpanContext(
            SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getDefault(), TraceState.getDefault()),
            Context.current());
    b3Propagator.inject(context, carrier, null);
    assertThat(carrier).isEmpty();
    b3PropagatorSingleHeader.inject(context, carrier, null);
    assertThat(carrier).isEmpty();
  }

  @Test
  void extract_Nothing() {
    // Context remains untouched.
    assertThat(
            b3Propagator.extract(Context.current(), Collections.<String, String>emptyMap(), getter))
        .isSameAs(Context.current());
    assertThat(logs.getEvents()).isEmpty();
  }

  @Test
  void extract_SampledContext_Int() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    carrier.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    carrier.put(B3Propagator.SAMPLED_HEADER, Common.TRUE_INT);

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
  }

  @Test
  void extract_SampledContext_Bool() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    carrier.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    carrier.put(B3Propagator.SAMPLED_HEADER, "true");

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
  }

  @Test
  void extract_NotSampledContext() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    carrier.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    carrier.put(B3Propagator.SAMPLED_HEADER, Common.FALSE_INT);

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                TRACE_ID, SPAN_ID, TraceFlags.getDefault(), TraceState.getDefault()));
  }

  @Test
  void extract_SampledContext_Int_Short_TraceId() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(B3Propagator.TRACE_ID_HEADER, SHORT_TRACE_ID);
    carrier.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    carrier.put(B3Propagator.SAMPLED_HEADER, Common.TRUE_INT);

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                SHORT_TRACE_ID_FULL, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
  }

  @Test
  void extract_SampledContext_Bool_Short_TraceId() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(B3Propagator.TRACE_ID_HEADER, SHORT_TRACE_ID);
    carrier.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    carrier.put(B3Propagator.SAMPLED_HEADER, "true");

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                SHORT_TRACE_ID_FULL, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
  }

  @Test
  void extract_NotSampledContext_Short_TraceId() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(B3Propagator.TRACE_ID_HEADER, SHORT_TRACE_ID);
    carrier.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    carrier.put(B3Propagator.SAMPLED_HEADER, Common.FALSE_INT);

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                SHORT_TRACE_ID_FULL, SPAN_ID, TraceFlags.getDefault(), TraceState.getDefault()));
  }

  @Test
  void extract_InvalidTraceId_NotHex() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(B3Propagator.TRACE_ID_HEADER, "g" + TRACE_ID.substring(1));
    invalidHeaders.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    invalidHeaders.put(B3Propagator.SAMPLED_HEADER, Common.TRUE_INT);
    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void extract_EmptyTraceId() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(B3Propagator.TRACE_ID_HEADER, "");
    invalidHeaders.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    invalidHeaders.put(B3Propagator.SAMPLED_HEADER, Common.TRUE_INT);
    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void extract_InvalidTraceId_TooShort() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID.substring(2));
    invalidHeaders.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    invalidHeaders.put(B3Propagator.SAMPLED_HEADER, Common.TRUE_INT);
    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void extract_InvalidTraceId_TooLong() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID + "00");
    invalidHeaders.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    invalidHeaders.put(B3Propagator.SAMPLED_HEADER, Common.TRUE_INT);
    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void extract_InvalidTraceId_AllZero() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID_ALL_ZERO);
    invalidHeaders.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    invalidHeaders.put(B3Propagator.SAMPLED_HEADER, Common.TRUE_INT);
    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void extract_InvalidSpanId_NotHex() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    invalidHeaders.put(B3Propagator.SPAN_ID_HEADER, "g" + SPAN_ID.substring(1));
    invalidHeaders.put(B3Propagator.SAMPLED_HEADER, Common.TRUE_INT);
    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void extract_EmptySpanId() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    invalidHeaders.put(B3Propagator.SPAN_ID_HEADER, "");
    invalidHeaders.put(B3Propagator.SAMPLED_HEADER, Common.TRUE_INT);
    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void extract_InvalidSpanId_TooShort() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    invalidHeaders.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID.substring(2));
    invalidHeaders.put(B3Propagator.SAMPLED_HEADER, Common.TRUE_INT);
    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void extract_InvalidSpanId_TooLong() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    invalidHeaders.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID + "00");
    invalidHeaders.put(B3Propagator.SAMPLED_HEADER, Common.TRUE_INT);
    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void extract_InvalidSpanId_AllZeros() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    invalidHeaders.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID_ALL_ZERO);
    invalidHeaders.put(B3Propagator.SAMPLED_HEADER, Common.TRUE_INT);
    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void inject_invalidContext_SingleHeader() {
    Map<String, String> carrier = new LinkedHashMap<>();
    b3PropagatorSingleHeader.inject(
        withSpanContext(
            SpanContext.create(
                TraceId.getInvalid(),
                SpanId.getInvalid(),
                TraceFlags.getSampled(),
                TraceState.builder().put("foo", "bar").build()),
            Context.current()),
        carrier,
        setter);
    assertThat(carrier).hasSize(0);
  }

  @Test
  void inject_SampledContext_SingleHeader() {
    Map<String, String> carrier = new LinkedHashMap<>();
    b3PropagatorSingleHeader.inject(
        withSpanContext(
            SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()),
            Context.current()),
        carrier,
        setter);

    assertThat(carrier)
        .containsEntry(B3Propagator.COMBINED_HEADER, TRACE_ID + "-" + SPAN_ID + "-" + "1");
  }

  @Test
  void inject_NotSampledContext_SingleHeader() {
    Map<String, String> carrier = new LinkedHashMap<>();
    b3PropagatorSingleHeader.inject(
        withSpanContext(
            SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getDefault(), TraceState.getDefault()),
            Context.current()),
        carrier,
        setter);

    assertThat(carrier)
        .containsEntry(B3Propagator.COMBINED_HEADER, TRACE_ID + "-" + SPAN_ID + "-" + "0");
  }

  @Test
  void extract_Nothing_SingleHeader() {
    // Context remains untouched.
    assertThat(
            b3Propagator.extract(Context.current(), Collections.<String, String>emptyMap(), getter))
        .isSameAs(Context.current());
  }

  @Test
  void extract_SampledContext_Int_SingleHeader() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(B3Propagator.COMBINED_HEADER, TRACE_ID + "-" + SPAN_ID + "-" + Common.TRUE_INT);

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
  }

  @Test
  void extract_SampledContext_DebugFlag_SingleHeader() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(
        B3Propagator.COMBINED_HEADER, TRACE_ID + "-" + SPAN_ID + "-" + Common.TRUE_INT + "-" + "0");

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
  }

  @Test
  void extract_SampledContext_Bool_SingleHeader() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(B3Propagator.COMBINED_HEADER, TRACE_ID + "-" + SPAN_ID + "-" + "true");

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
  }

  @Test
  void extract_SampledContext_Bool_DebugFlag_SingleHeader() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(B3Propagator.COMBINED_HEADER, TRACE_ID + "-" + SPAN_ID + "-" + "true" + "-" + "0");

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
  }

  @Test
  void extract_NotSampledContext_SingleHeader() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(B3Propagator.COMBINED_HEADER, TRACE_ID + "-" + SPAN_ID + "-" + Common.FALSE_INT);

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                TRACE_ID, SPAN_ID, TraceFlags.getDefault(), TraceState.getDefault()));
  }

  @Test
  void extract_SampledContext_Int_SingleHeader_Short_TraceId() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(
        B3Propagator.COMBINED_HEADER, SHORT_TRACE_ID + "-" + SPAN_ID + "-" + Common.TRUE_INT);

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                SHORT_TRACE_ID_FULL, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
  }

  @Test
  void extract_SampledContext_DebugFlag_SingleHeader_Short_TraceId() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(
        B3Propagator.COMBINED_HEADER,
        SHORT_TRACE_ID + "-" + SPAN_ID + "-" + Common.TRUE_INT + "-" + "0");

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                SHORT_TRACE_ID_FULL, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
  }

  @Test
  void extract_SampledContext_Bool_SingleHeader_Short_TraceId() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(B3Propagator.COMBINED_HEADER, SHORT_TRACE_ID + "-" + SPAN_ID + "-" + "true");

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                SHORT_TRACE_ID_FULL, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
  }

  @Test
  void extract_SampledContext_Bool_DebugFlag_SingleHeader_Short_TraceId() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(
        B3Propagator.COMBINED_HEADER, SHORT_TRACE_ID + "-" + SPAN_ID + "-" + "true" + "-" + "0");

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                SHORT_TRACE_ID_FULL, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
  }

  @Test
  void extract_NotSampledContext_SingleHeader_Short_TraceId() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(
        B3Propagator.COMBINED_HEADER, SHORT_TRACE_ID + "-" + SPAN_ID + "-" + Common.FALSE_INT);

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                SHORT_TRACE_ID_FULL, SPAN_ID, TraceFlags.getDefault(), TraceState.getDefault()));
  }

  @Test
  void extract_Null_SingleHeader() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(B3Propagator.COMBINED_HEADER, null);

    verifyInvalidBehavior(invalidHeaders);
  }

  private void verifyInvalidBehavior(Map<String, String> invalidHeaders) {
    Context input = Context.current();
    Context extractedContext = b3Propagator.extract(input, invalidHeaders, getter);
    assertThat(extractedContext).isSameAs(input);
    assertThat(getSpanContext(extractedContext)).isSameAs(SpanContext.getInvalid());
  }

  @Test
  void extract_Empty_SingleHeader() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(B3Propagator.COMBINED_HEADER, "");

    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void extract_InvalidTraceId_SingleHeader() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(
        B3Propagator.COMBINED_HEADER,
        "abcdefghijklmnopabcdefghijklmnop" + "-" + SPAN_ID + "-" + Common.TRUE_INT);

    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void extract_InvalidTraceId_Size_SingleHeader() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(
        B3Propagator.COMBINED_HEADER,
        "abcdefghijklmnopabcdefghijklmnop" + "00" + "-" + SPAN_ID + "-" + Common.TRUE_INT);

    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void extract_InvalidSpanId_SingleHeader() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(
        B3Propagator.COMBINED_HEADER, TRACE_ID + "-" + "abcdefghijklmnop" + "-" + Common.TRUE_INT);

    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void extract_InvalidSpanId_Size_SingleHeader() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(
        B3Propagator.COMBINED_HEADER,
        TRACE_ID + "-" + "abcdefghijklmnop" + "00" + "-" + Common.TRUE_INT);

    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void extract_TooFewParts_SingleHeader() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(B3Propagator.COMBINED_HEADER, TRACE_ID);

    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void extract_TooManyParts_SingleHeader() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(
        B3Propagator.COMBINED_HEADER,
        TRACE_ID + "-" + SPAN_ID + "-" + Common.TRUE_INT + "-extra-extra");
    verifyInvalidBehavior(invalidHeaders);
  }

  @Test
  void extract_SampledContext_Int_From_SingleHeader_When_MultipleHeadersAlsoPresent() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(B3Propagator.COMBINED_HEADER, TRACE_ID + "-" + SPAN_ID + "-" + Common.TRUE_INT);
    carrier.put(B3Propagator.TRACE_ID_HEADER, EXTRA_TRACE_ID);
    carrier.put(B3Propagator.SPAN_ID_HEADER, EXTRA_SPAN_ID);
    carrier.put(B3Propagator.SAMPLED_HEADER, Common.TRUE_INT);

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
  }

  @Test
  void extract_SampledContext_Int_From_MultipleHeaders_When_InvalidSingleHeaderProvided() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(
        B3Propagator.COMBINED_HEADER, TRACE_ID + "-" + "abcdefghijklmnop" + "-" + Common.TRUE_INT);
    carrier.put(B3Propagator.TRACE_ID_HEADER, EXTRA_TRACE_ID);
    carrier.put(B3Propagator.SPAN_ID_HEADER, EXTRA_SPAN_ID);
    carrier.put(B3Propagator.SAMPLED_HEADER, Common.TRUE_INT);

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), carrier, getter)))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                EXTRA_TRACE_ID, EXTRA_SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
  }

  @Test
  void extract_Invalid_When_Invalid_Single_And_MultipleHeaders_Provided() {
    Map<String, String> invalidHeaders = new LinkedHashMap<>();
    invalidHeaders.put(
        B3Propagator.COMBINED_HEADER, TRACE_ID + "-" + "abcdefghijklmnop" + "-" + Common.TRUE_INT);
    invalidHeaders.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    invalidHeaders.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID + "00");
    invalidHeaders.put(B3Propagator.SAMPLED_HEADER, Common.TRUE_INT);

    assertThat(getSpanContext(b3Propagator.extract(Context.current(), invalidHeaders, getter)))
        .isSameAs(SpanContext.getInvalid());
  }

  @Test
  void extract_nullContext() {
    assertThat(b3Propagator.extract(null, Collections.emptyMap(), getter)).isSameAs(Context.root());
    assertThat(b3PropagatorSingleHeader.extract(null, Collections.emptyMap(), getter))
        .isSameAs(Context.root());
  }

  @Test
  void extract_nullGetter() {
    Context context =
        withSpanContext(
            SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getDefault(), TraceState.getDefault()),
            Context.current());
    assertThat(b3Propagator.extract(context, Collections.emptyMap(), null)).isSameAs(context);
    assertThat(b3PropagatorSingleHeader.extract(context, Collections.emptyMap(), null))
        .isSameAs(context);
  }

  @Test
  void fieldsList_multiInject() {
    assertThat(b3Propagator.fields())
        .containsExactly(
            B3Propagator.TRACE_ID_HEADER,
            B3Propagator.SPAN_ID_HEADER,
            B3Propagator.SAMPLED_HEADER,
            B3Propagator.DEBUG_HEADER);
  }

  @Test
  void fieldsList_singleHeader() {
    assertThat(b3PropagatorSingleHeader.fields()).containsExactly(B3Propagator.COMBINED_HEADER);
  }

  @Test
  void headerNames() {
    assertThat(B3Propagator.TRACE_ID_HEADER).isEqualTo("X-B3-TraceId");
    assertThat(B3Propagator.SPAN_ID_HEADER).isEqualTo("X-B3-SpanId");
    assertThat(B3Propagator.SAMPLED_HEADER).isEqualTo("X-B3-Sampled");
    assertThat(B3Propagator.COMBINED_HEADER).isEqualTo("b3");
  }

  @Test
  void extract_emptyCarrier() {
    Map<String, String> emptyHeaders = new HashMap<>();
    assertThat(getSpanContext(b3Propagator.extract(Context.current(), emptyHeaders, getter)))
        .isEqualTo(SpanContext.getInvalid());
  }

  @Test
  void extract_DebugContext_SingleHeader() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(B3Propagator.COMBINED_HEADER, TRACE_ID + "-" + SPAN_ID + "-" + "d");

    Context context = b3Propagator.extract(Context.current(), carrier, getter);
    assertThat(getSpanContext(context))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
    assertThat(context.get(DEBUG_CONTEXT_KEY)).isTrue();
  }

  @Test
  void extract_DebugContext_MultipleHeaders() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    carrier.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    carrier.put(B3Propagator.DEBUG_HEADER, Common.TRUE_INT);

    Context context = b3Propagator.extract(Context.current(), carrier, getter);
    assertThat(getSpanContext(context))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
    assertThat(context.get(DEBUG_CONTEXT_KEY)).isTrue();
  }

  @Test
  void extract_DebugContext_SampledFalseDebugTrue_MultipleHeaders() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    carrier.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    carrier.put(B3Propagator.SAMPLED_HEADER, Common.FALSE_INT);
    carrier.put(B3Propagator.DEBUG_HEADER, Common.TRUE_INT);

    Context context = b3Propagator.extract(Context.current(), carrier, getter);
    assertThat(getSpanContext(context))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
    assertThat(context.get(DEBUG_CONTEXT_KEY)).isTrue();
  }

  @Test
  void extract_DebugContext_SampledTrueDebugTrue_MultipleHeaders() {
    Map<String, String> carrier = new LinkedHashMap<>();
    carrier.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    carrier.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    carrier.put(B3Propagator.SAMPLED_HEADER, Common.TRUE_INT);
    carrier.put(B3Propagator.DEBUG_HEADER, Common.TRUE_INT);

    Context context = b3Propagator.extract(Context.current(), carrier, getter);
    assertThat(getSpanContext(context))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()));
    assertThat(context.get(DEBUG_CONTEXT_KEY)).isTrue();
  }

  @ParameterizedTest
  @MethodSource("extract_NonDebugHeadersClearInheritedDebugContext")
  void extract_NonDebugHeadersClearInheritedDebugContext(
      Map<String, String> input, String expectedSampledFlag) {
    Context baseContext = Context.root().with(DEBUG_CONTEXT_KEY, true);
    Context extracted = b3Propagator.extract(baseContext, input, getter);

    assertThat(extracted.get(DEBUG_CONTEXT_KEY)).isFalse();
    assertExtractedSpan(extracted, /* sampled= */ Common.TRUE_INT.equals(expectedSampledFlag));

    Map<String, String> singleHeaderOutput = new LinkedHashMap<>();
    b3PropagatorSingleHeader.inject(extracted, singleHeaderOutput, setter);
    assertThat(singleHeaderOutput)
        .containsEntry(
            B3Propagator.COMBINED_HEADER, TRACE_ID + "-" + SPAN_ID + "-" + expectedSampledFlag);

    Map<String, String> multiHeaderOutput = new LinkedHashMap<>();
    b3Propagator.inject(extracted, multiHeaderOutput, setter);
    assertThat(multiHeaderOutput)
        .doesNotContainKey(B3Propagator.DEBUG_HEADER)
        .containsEntry(B3Propagator.SAMPLED_HEADER, expectedSampledFlag);
  }

  static Stream<Arguments> extract_NonDebugHeadersClearInheritedDebugContext() {
    return Stream.of(
        Arguments.argumentSet(
            "single header sampled",
            headersFor(/* singleHeader= */ true, Common.TRUE_INT),
            Common.TRUE_INT),
        Arguments.argumentSet(
            "single header denied",
            headersFor(/* singleHeader= */ true, Common.FALSE_INT),
            Common.FALSE_INT),
        Arguments.argumentSet(
            "single header deferred", headersFor(/* singleHeader= */ true, null), Common.FALSE_INT),
        Arguments.argumentSet(
            "multiple headers sampled",
            headersFor(/* singleHeader= */ false, Common.TRUE_INT),
            Common.TRUE_INT),
        Arguments.argumentSet(
            "multiple headers denied",
            headersFor(/* singleHeader= */ false, Common.FALSE_INT),
            Common.FALSE_INT),
        Arguments.argumentSet(
            "multiple headers deferred",
            headersFor(/* singleHeader= */ false, null),
            Common.FALSE_INT));
  }

  @ParameterizedTest
  @MethodSource("extract_NonDebugFlagsClearInheritedDebugContext")
  void extract_NonDebugFlagsClearInheritedDebugContext(String debugFlag) {
    Context baseContext = Context.root().with(DEBUG_CONTEXT_KEY, true);
    Map<String, String> input = new LinkedHashMap<>();
    input.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    input.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    input.put(B3Propagator.DEBUG_HEADER, debugFlag);

    Context extracted = b3Propagator.extract(baseContext, input, getter);
    assertThat(extracted.get(DEBUG_CONTEXT_KEY)).isFalse();
    assertThat(getSpanContext(extracted).isSampled()).isFalse();
  }

  static Stream<Arguments> extract_NonDebugFlagsClearInheritedDebugContext() {
    return Stream.of(
        Arguments.argumentSet("non-debug flag 0", Common.FALSE_INT),
        Arguments.argumentSet("empty non-debug flag", ""));
  }

  @ParameterizedTest
  @MethodSource("extract_NoOrInvalidB3HeadersPreserveInheritedDebugContext")
  void extract_NoOrInvalidB3HeadersPreserveInheritedDebugContext(Map<String, String> input) {
    SpanContext span = Common.buildSpanContext(TRACE_ID, SPAN_ID, Common.TRUE_INT);
    Context baseContext = withSpanContext(span, Context.root().with(DEBUG_CONTEXT_KEY, true));

    Context extracted = b3Propagator.extract(baseContext, input, getter);
    assertThat(extracted.get(DEBUG_CONTEXT_KEY)).isTrue();
    assertThat(getSpanContext(extracted)).isEqualTo(span);
  }

  static Stream<Arguments> extract_NoOrInvalidB3HeadersPreserveInheritedDebugContext() {
    Map<String, String> invalidMultiHeaderTraceId = new LinkedHashMap<>();
    invalidMultiHeaderTraceId.put(B3Propagator.TRACE_ID_HEADER, "invalid");
    invalidMultiHeaderTraceId.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    Map<String, String> invalidMultiHeaderSpanId = new LinkedHashMap<>();
    invalidMultiHeaderSpanId.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    invalidMultiHeaderSpanId.put(B3Propagator.SPAN_ID_HEADER, "invalid");
    return Stream.of(
        Arguments.argumentSet("missing headers", Collections.<String, String>emptyMap()),
        Arguments.argumentSet(
            "invalid single header",
            Collections.singletonMap(B3Propagator.COMBINED_HEADER, "invalid")),
        Arguments.argumentSet("invalid multiple header trace id", invalidMultiHeaderTraceId),
        Arguments.argumentSet("invalid multiple header span id", invalidMultiHeaderSpanId));
  }

  @ParameterizedTest
  @MethodSource("validNonDebugHeaders")
  void extract_ValidNonDebugHeadersLeaveDebugContextUnset(Map<String, String> input) {
    Context baseContext = Context.root();
    Context extracted = b3Propagator.extract(baseContext, input, getter);

    assertThat(extracted.get(DEBUG_CONTEXT_KEY)).isNull();
    assertExtractedSpan(extracted, /* sampled= */ true);
  }

  @ParameterizedTest
  @MethodSource("validNonDebugHeaders")
  void extract_ValidNonDebugHeadersPreserveFalseDebugContext(Map<String, String> input) {
    Context baseContext = Context.root().with(DEBUG_CONTEXT_KEY, false);
    Context extracted = b3Propagator.extract(baseContext, input, getter);

    assertThat(extracted.get(DEBUG_CONTEXT_KEY)).isFalse();
    assertExtractedSpan(extracted, /* sampled= */ true);
  }

  static Stream<Arguments> validNonDebugHeaders() {
    return Stream.of(
        Arguments.argumentSet(
            "single header", headersFor(/* singleHeader= */ true, Common.TRUE_INT)),
        Arguments.argumentSet(
            "multiple headers", headersFor(/* singleHeader= */ false, Common.TRUE_INT)));
  }

  private static Map<String, String> headersFor(boolean singleHeader, @Nullable String sampled) {
    Map<String, String> headers = new LinkedHashMap<>();
    if (singleHeader) {
      String value = TRACE_ID + "-" + SPAN_ID;
      headers.put(B3Propagator.COMBINED_HEADER, sampled == null ? value : value + "-" + sampled);
    } else {
      headers.put(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
      headers.put(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
      if (sampled != null) {
        headers.put(B3Propagator.SAMPLED_HEADER, sampled);
      }
    }
    return headers;
  }

  private static void assertExtractedSpan(Context context, boolean sampled) {
    assertThat(getSpanContext(context))
        .isEqualTo(
            SpanContext.createFromRemoteParent(
                TRACE_ID,
                SPAN_ID,
                sampled ? TraceFlags.getSampled() : TraceFlags.getDefault(),
                TraceState.getDefault()));
  }

  @Test
  void inject_ReusedCarrier_DoesNotRetainDebugFlag() {
    Map<String, String> carrier = new LinkedHashMap<>();

    Context debugContext =
        withSpanContext(
            SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()),
            Context.root().with(DEBUG_CONTEXT_KEY, true));

    b3Propagator.inject(debugContext, carrier, setter);
    assertThat(carrier).containsEntry(B3Propagator.DEBUG_HEADER, Common.TRUE_INT);

    for (String header : b3Propagator.fields()) {
      carrier.remove(header);
    }

    Context normalContext =
        withSpanContext(
            SpanContext.create(
                EXTRA_TRACE_ID, EXTRA_SPAN_ID, TraceFlags.getDefault(), TraceState.getDefault()),
            Context.root());

    b3Propagator.inject(normalContext, carrier, setter);

    assertThat(carrier).doesNotContainKey(B3Propagator.DEBUG_HEADER);
    assertThat(carrier).containsEntry(B3Propagator.SAMPLED_HEADER, Common.FALSE_INT);

    // The receiver must also see this request as unsampled.
    Context extractedContext = b3Propagator.extract(Context.root(), carrier, getter);
    assertThat(getSpanContext(extractedContext).isSampled()).isFalse();
  }

  @Test
  void inject_DebugContext_MultipleHeaders() {
    Map<String, String> carrier = new LinkedHashMap<>();
    Context context = Context.current().with(DEBUG_CONTEXT_KEY, true);
    b3Propagator.inject(
        withSpanContext(
            SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()),
            context),
        carrier,
        setter);
    assertThat(carrier).containsEntry(B3Propagator.TRACE_ID_HEADER, TRACE_ID);
    assertThat(carrier).containsEntry(B3Propagator.SPAN_ID_HEADER, SPAN_ID);
    assertThat(carrier).containsEntry(B3Propagator.DEBUG_HEADER, Common.TRUE_INT);
    assertThat(carrier).doesNotContainKey(B3Propagator.SAMPLED_HEADER);

    Context extracted = b3Propagator.extract(Context.root(), carrier, getter);
    assertThat(getSpanContext(extracted).isSampled()).isTrue();
    assertThat(extracted.get(DEBUG_CONTEXT_KEY)).isTrue();
  }

  @Test
  void inject_DebugContext_SingleHeader() {
    Map<String, String> carrier = new LinkedHashMap<>();
    Context context = Context.current().with(DEBUG_CONTEXT_KEY, true);
    b3PropagatorSingleHeader.inject(
        withSpanContext(
            SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault()),
            context),
        carrier,
        setter);
    assertThat(carrier)
        .containsEntry(
            B3Propagator.COMBINED_HEADER,
            TRACE_ID + "-" + SPAN_ID + "-" + B3Propagator.SINGLE_HEADER_DEBUG);
  }

  @Test
  void toString_Valid() {
    assertThat(b3Propagator.toString())
        .isEqualTo("B3Propagator{b3PropagatorInjector=B3PropagatorInjectorMultipleHeaders}");
    assertThat(b3PropagatorSingleHeader.toString())
        .isEqualTo("B3Propagator{b3PropagatorInjector=B3PropagatorInjectorSingleHeader}");
  }
}
