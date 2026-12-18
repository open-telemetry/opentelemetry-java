/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.threadcontext;

import static org.assertj.core.api.AssertionsForClassTypes.assertThat;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanId;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceId;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.ReadableSpan;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import jdk.internal.misc.Unsafe;
import org.junit.jupiter.api.Test;

class ThreadContextPublisherTest {

  static final ThreadContextPublisher threadContextPublisher =
      new ThreadContextPublisher(List.of(AttributeKey.stringKey("url.path")));

  @Test
  void dontPublishUnchangedContext() {
    assertThat(threadContextPublisher.publishIfChanged(Context.root(), Context.root()))
        .isEqualTo(0);
  }

  @Test
  void dontPublishUnchangedUnannotatedSpan() {
    ReadableSpan spanBefore =
        new ReadableSpanImpl(
            SpanContext.create(
                TraceId.fromLongs(1L, 2L),
                SpanId.fromLong(3L),
                TraceFlags.getSampled(),
                TraceState.getDefault()),
            Attributes.empty());

    ReadableSpan spanAfter =
        new ReadableSpanImpl(
            SpanContext.create(
                TraceId.fromLongs(1L, 2L),
                SpanId.fromLong(3L),
                TraceFlags.getSampled(),
                TraceState.getDefault()),
            Attributes.empty());

    assertThat(threadContextPublisher.publishIfChanged(spanBefore, spanAfter)).isEqualTo(0);
  }

  @Test
  void dontPublishUnchangedAnnotatedSpan() {
    ReadableSpan spanBefore =
        new ReadableSpanImpl(
            SpanContext.create(
                TraceId.fromLongs(1L, 2L),
                SpanId.fromLong(3L),
                TraceFlags.getSampled(),
                TraceState.getDefault()),
            Attributes.builder().put(AttributeKey.stringKey("url.path"), "before").build());

    ReadableSpan spanAfter =
        new ReadableSpanImpl(
            SpanContext.create(
                TraceId.fromLongs(1L, 2L),
                SpanId.fromLong(3L),
                TraceFlags.getSampled(),
                TraceState.getDefault()),
            Attributes.builder().put(AttributeKey.stringKey("url.path"), "before").build());

    assertThat(threadContextPublisher.publishIfChanged(spanBefore, spanAfter)).isEqualTo(0);
  }

  @Test
  void dontPublishUninterestingAttribute() {
    ReadableSpan spanBefore =
        new ReadableSpanImpl(
            SpanContext.create(
                TraceId.fromLongs(1L, 2L),
                SpanId.fromLong(3L),
                TraceFlags.getSampled(),
                TraceState.getDefault()),
            Attributes.builder().put(AttributeKey.stringKey("ignore.me"), "before").build());

    ReadableSpan spanAfter =
        new ReadableSpanImpl(
            SpanContext.create(
                TraceId.fromLongs(1L, 2L),
                SpanId.fromLong(3L),
                TraceFlags.getSampled(),
                TraceState.getDefault()),
            Attributes.builder().put(AttributeKey.stringKey("ignore.me"), "after").build());

    assertThat(threadContextPublisher.publishIfChanged(spanBefore, spanAfter)).isEqualTo(0);
  }

  @Test
  void publishUnannotatedSpan() {
    ReadableSpan spanAfter =
        new ReadableSpanImpl(
            SpanContext.create(
                TraceId.fromLongs(1L, 2L),
                SpanId.fromLong(3L),
                TraceFlags.getSampled(),
                TraceState.getDefault()),
            Attributes.empty());

    long addr = threadContextPublisher.publishIfChanged(null, spanAfter);
    threadContextPublisher.release(addr);
    assertThat(addr).isNotEqualTo(0);
  }

  @Test
  void publishAnnotationChangeSpan() {
    ReadableSpan spanBefore =
        new ReadableSpanImpl(
            SpanContext.create(
                TraceId.fromLongs(1L, 2L),
                SpanId.fromLong(3L),
                TraceFlags.getSampled(),
                TraceState.getDefault()),
            Attributes.builder().put(AttributeKey.stringKey("url.path"), "before").build());

    ReadableSpan spanAfter =
        new ReadableSpanImpl(
            SpanContext.create(
                TraceId.fromLongs(1L, 2L),
                SpanId.fromLong(3L),
                TraceFlags.getSampled(),
                TraceState.getDefault()),
            Attributes.builder().put(AttributeKey.stringKey("url.path"), "after").build());

    long addr = threadContextPublisher.publishIfChanged(spanBefore, spanAfter);
    threadContextPublisher.release(addr);
    assertThat(addr).isNotEqualTo(0);
  }

  @Test
  void readPublished() {
    ReadableSpan spanAfter =
        new ReadableSpanImpl(
            SpanContext.create(
                TraceId.fromLongs(1L, 2L),
                SpanId.fromLong(3L),
                TraceFlags.getSampled(),
                TraceState.getDefault()),
            Attributes.builder().put(AttributeKey.stringKey("url.path"), "TEST").build());

    long addr = threadContextPublisher.publishIfChanged(null, spanAfter);
    assertThat(addr).isNotEqualTo(0);

    byte[] actual = new byte[34];
    Unsafe.getUnsafe().copyMemory(null, addr, actual, Unsafe.ARRAY_BYTE_BASE_OFFSET, actual.length);

    threadContextPublisher.release(addr);

    SpanContext spanContext = spanAfter.getSpanContext();
    ByteBuffer byteBuffer = ByteBuffer.allocate(28 + (2 + "TEST".length()));
    byteBuffer.order(ByteOrder.nativeOrder());
    byteBuffer.put(0, spanContext.getTraceIdBytes());
    byteBuffer.put(16, spanContext.getSpanIdBytes());
    byteBuffer.put(24, (byte) 1);
    byteBuffer.put(25, spanContext.getTraceFlags().asByte());

    byteBuffer.putShort(26, (short) (2 + "TEST".length()));
    byteBuffer.put(28, (byte) 0);
    byteBuffer.put(29, (byte) "TEST".length());
    byteBuffer.put(30, "TEST".getBytes(StandardCharsets.UTF_8));
    byte[] expected = byteBuffer.array();

    assertThat(actual).isEqualTo(expected);
  }
}
