/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.threadcontext;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.ReadableSpan;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import jdk.internal.misc.Unsafe;

/**
 * Serializes thread context to an off-heap buffer using the OTEP-4947 data format.
 *
 * @see <a
 *     href="https://github.com/open-telemetry/opentelemetry-specification/blob/main/oteps/profiles/4947-thread-ctx.md">OTEP
 *     4947</a>
 */
class ThreadContextPublisher {

  // the data layout has a fixed size header followed by an array of N attribute data items.
  // individual and overall size limits apply due to size field and performance constraints.

  private static final int HEADER_LENGTH = 28;
  private static final int MAX_SINGLE_STRING_BYTES = 255;
  // spec: recommended limit record to 10 cache lines
  private static final int MAX_TOTAL_ATTRIBUTE_BYTES = 640 - HEADER_LENGTH;

  private static final Unsafe UNSAFE = Unsafe.getUnsafe();

  private final List<AttributeKey<?>> attributeKeys;

  /**
   * Create a publisher which will expose the given attributes.
   *
   * @param attributeKeys the keys, in the array positions they occupy in the process context
   *     dictionary.
   */
  ThreadContextPublisher(List<AttributeKey<?>> attributeKeys) {
    this.attributeKeys = attributeKeys;
  }

  /**
   * Hook point called from ContextStorage. Given previous and updated Context, determine if any
   * relevant state has changed and, if so, publish it to the off-heap thread context, returning the
   * resulting buffer's location.
   *
   * <p>Important: if a non-zero value is returned, it is the caller's responsibility to eventually
   * call release(value) to free the off-heap memory.
   *
   * @param beforeAttach the prior state.
   * @param toAttach the current state.
   * @return 0 if not published, otherwise the memory address of the context record.
   */
  long publishIfChanged(@Nullable Context beforeAttach, @Nonnull Context toAttach) {
    Objects.requireNonNull(toAttach, "toAttach");

    Span a = beforeAttach == null ? null : Span.fromContext(beforeAttach);
    Span b = Span.fromContext(toAttach);
    // ugly: the store API doesn't consider that a Span may be read other than by the exporter,
    // so we have to cheat a bit to look inside it...
    if (a instanceof ReadableSpan spanBefore && b instanceof ReadableSpan spanAfter) {
      return publishIfChanged(spanBefore, spanAfter);
    }
    return 0;
  }

  /**
   * Given previous and updated Spans, determine if any relevant state has changed and, if so,
   * publish it to the off-heap thread context, returning the resulting buffer's location.
   *
   * <p>Important: if a non-zero value is returned, it is the caller's responsibility to eventually
   * call release(value) to free the off-heap memory.
   *
   * @param spanBefore the prior state.
   * @param spanAfter the current state.
   * @return 0 if not published, otherwise the memory address of the context record.
   */
  long publishIfChanged(@Nullable ReadableSpan spanBefore, @Nonnull ReadableSpan spanAfter) {
    Objects.requireNonNull(spanAfter, "spanAfter");

    // first, walk the subset of attributes in which we are interested and determine if the
    // new and old values differ. cache the new values - getAttribute is deceptively expensive!

    boolean hasAttributeDiffs = false;
    Object[] attributeValues = new Object[attributeKeys.size()];

    for (int i = 0; i < attributeKeys.size(); i++) {
      AttributeKey<?> attributeKey = attributeKeys.get(i);
      Object valueBefore = spanBefore == null ? null : spanBefore.getAttribute(attributeKey);
      Object valueAfter = spanAfter.getAttribute(attributeKey);
      hasAttributeDiffs = hasAttributeDiffs || !Objects.equals(valueBefore, valueAfter);
      attributeValues[i] = valueAfter;
    }

    // if the subset of the span that is of interest to us is unchanged,
    // we skip the overhead of republishing
    if ((spanBefore != null
            && Objects.equals(spanBefore.getSpanContext(), spanAfter.getSpanContext()))
        && !hasAttributeDiffs) {
      return 0;
    }

    // convert the attributes to serializable form, checking for space constraints along the way
    byte[][] values = new byte[attributeValues.length][];
    int spaceUsed = 0;
    for (int i = 0; i < attributeValues.length; i++) {
      if (attributeValues[i] != null) {
        byte[] bytes = attributeValues[i].toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_SINGLE_STRING_BYTES) {
          continue;
        }
        int incrementalSize = 2 + bytes.length;
        if (MAX_TOTAL_ATTRIBUTE_BYTES - spaceUsed >= incrementalSize) {
          values[i] = bytes;
          spaceUsed += incrementalSize;
        }
      }
    }

    return publish(spanAfter.getSpanContext(), spaceUsed, values);
  }

  /**
   * Deallocate the off-heap buffer allocated by publishing. Caution: do not call this method whilst
   * the TLS still points to the buffer.
   *
   * @param address the off-heap memory buffer.
   */
  void release(long address) {
    UNSAFE.freeMemory(address);
  }

  // allocate and fill off-heap buffer with given data.
  // format:
  // https://github.com/open-telemetry/opentelemetry-specification/blob/main/oteps/profiles/4947-thread-ctx.md#thread-local-context-record
  private static long publish(SpanContext spanContext, int numAttributeBytes, byte[][] values) {

    long baseAddress = UNSAFE.allocateMemory(HEADER_LENGTH + numAttributeBytes);

    // fixed length header fields: trace-id(16), span-id(8),
    //   valid(1),trace-flags(1), attrs-data-size(2) = 28 bytes total
    // TODO getXIdBytes is expensive as it converts from string form. tuning options?
    UNSAFE.copyMemory(
        spanContext.getTraceIdBytes(), Unsafe.ARRAY_BYTE_BASE_OFFSET, null, baseAddress, 16);
    UNSAFE.copyMemory(
        spanContext.getSpanIdBytes(), Unsafe.ARRAY_BYTE_BASE_OFFSET, null, baseAddress + 16, 8);

    UNSAFE.putByte(baseAddress + 24, (byte) 1);
    UNSAFE.putByte(baseAddress + 25, spanContext.getTraceFlags().asByte());
    UNSAFE.putShort(baseAddress + 26, (short) numAttributeBytes);

    // variable length trailer, repeated attribute entries, each:
    //  key(1), length(1), val(N=length).
    int offset = HEADER_LENGTH;
    for (int i = 0; i < values.length; i++) {
      if (values[i] != null) {
        UNSAFE.putByte(baseAddress + offset, (byte) i);
        UNSAFE.putByte(baseAddress + offset + 1, (byte) values[i].length);
        UNSAFE.copyMemory(
            values[i],
            Unsafe.ARRAY_BYTE_BASE_OFFSET,
            null,
            baseAddress + offset + 2,
            values[i].length);
        offset += values[i].length + 2;
      }
    }

    return baseAddress;
  }
}
