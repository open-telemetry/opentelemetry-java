/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.extension.trace.propagation;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nullable;
import javax.annotation.concurrent.Immutable;

@Immutable
final class B3PropagatorExtractorMultipleHeaders implements B3PropagatorExtractor {
  private static final Logger logger =
      Logger.getLogger(B3PropagatorExtractorMultipleHeaders.class.getName());

  @Override
  public <C> Optional<Context> extract(
      Context context, @Nullable C carrier, TextMapGetter<C> getter) {
    if (context == null) {
      return Optional.of(Context.root());
    }
    if (getter == null) {
      return Optional.of(context);
    }
    return extractSpanContextFromMultipleHeaders(context, carrier, getter);
  }

  private static <C> Optional<Context> extractSpanContextFromMultipleHeaders(
      Context context, @Nullable C carrier, TextMapGetter<C> getter) {
    String traceId = getter.get(carrier, B3Propagator.TRACE_ID_HEADER);
    if (traceId == null) {
      return Optional.empty();
    }
    if (!Common.isTraceIdValid(traceId)) {
      logger.log(
          Level.FINE,
          "Invalid TraceId in B3 header: {0}. Returning INVALID span context.",
          traceId);
      return Optional.empty();
    }

    String spanId = getter.get(carrier, B3Propagator.SPAN_ID_HEADER);
    if (!Common.isSpanIdValid(spanId)) {
      logger.log(
          Level.FINE, "Invalid SpanId in B3 header: {0}. Returning INVALID span context.", spanId);
      return Optional.empty();
    }

    // if debug flag is set, then set sampled flag, and also set B3 debug to true in the context
    // for onward use by B3 injector
    if (B3Propagator.MULTI_HEADER_DEBUG.equals(getter.get(carrier, B3Propagator.DEBUG_HEADER))) {
      return Optional.of(
          context
              .with(B3Propagator.DEBUG_CONTEXT_KEY, true)
              .with(Span.wrap(Common.buildSpanContext(traceId, spanId, Common.TRUE_INT))));
    }

    String sampled = getter.get(carrier, B3Propagator.SAMPLED_HEADER);
    // Explicitly clear any inherited true value so injectors do not propagate stale debug state.
    if (Boolean.TRUE.equals(context.get(B3Propagator.DEBUG_CONTEXT_KEY))) {
      context = context.with(B3Propagator.DEBUG_CONTEXT_KEY, false);
    }
    return Optional.of(context.with(Span.wrap(Common.buildSpanContext(traceId, spanId, sampled))));
  }
}
