/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.threadcontext;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.common.InstrumentationLibraryInfo;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.data.SpanData;
import javax.annotation.Nullable;

class ReadableSpanImpl implements ReadableSpan {

  private final SpanContext spanContext;
  private final Attributes attributes;

  public ReadableSpanImpl(SpanContext spanContext, Attributes attributes) {
    this.spanContext = spanContext;
    this.attributes = attributes;
  }

  @Override
  public SpanContext getSpanContext() {
    return spanContext;
  }

  @Override
  public SpanContext getParentSpanContext() {
    throw new RuntimeException("not implemented");
  }

  @Override
  public String getName() {
    throw new RuntimeException("not implemented");
  }

  @Override
  public SpanData toSpanData() {
    throw new RuntimeException("not implemented");
  }

  @Override
  @Deprecated
  public InstrumentationLibraryInfo getInstrumentationLibraryInfo() {
    throw new RuntimeException("not implemented");
  }

  @Override
  public boolean hasEnded() {
    throw new RuntimeException("not implemented");
  }

  @Override
  public long getLatencyNanos() {
    throw new RuntimeException("not implemented");
  }

  @Override
  public SpanKind getKind() {
    throw new RuntimeException("not implemented");
  }

  @Nullable
  @Override
  public <T> T getAttribute(AttributeKey<T> key) {
    return attributes.get(key);
  }
}
