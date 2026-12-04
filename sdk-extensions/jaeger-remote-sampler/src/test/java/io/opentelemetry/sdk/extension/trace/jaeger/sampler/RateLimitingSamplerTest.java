/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.extension.trace.jaeger.sampler;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.testing.time.TestClock;
import io.opentelemetry.sdk.trace.samplers.SamplingDecision;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;
import java.time.Duration;
import java.util.Collections;
import java.util.Locale;
import org.junit.jupiter.api.Test;

class RateLimitingSamplerTest {

  private static final String SPAN_NAME = "MySpanName";
  private static final SpanKind SPAN_KIND = SpanKind.INTERNAL;
  private static final String TRACE_ID = "12345678876543211234567887654321";
  private static final String PARENT_SPAN_ID = "8765432112345678";
  private static final Context spanContext =
      Context.root()
          .with(
              Span.wrap(
                  SpanContext.create(
                      TRACE_ID, PARENT_SPAN_ID, TraceFlags.getDefault(), TraceState.getDefault())));

  @Test
  void sampleOneTrace() {
    RateLimitingSampler sampler = new RateLimitingSampler(1);
    SamplingResult samplingResult =
        sampler.shouldSample(
            spanContext,
            TRACE_ID,
            SPAN_NAME,
            SPAN_KIND,
            Attributes.empty(),
            Collections.emptyList());
    assertThat(samplingResult.getDecision()).isEqualTo(SamplingDecision.RECORD_AND_SAMPLE);
    assertThat(
            sampler
                .shouldSample(
                    spanContext,
                    TRACE_ID,
                    SPAN_NAME,
                    SPAN_KIND,
                    Attributes.empty(),
                    Collections.emptyList())
                .getDecision())
        .isEqualTo(SamplingDecision.DROP);
    assertThat(samplingResult.getAttributes().size()).isEqualTo(2);
    assertThat(samplingResult.getAttributes().get(RateLimitingSampler.SAMPLER_PARAM)).isEqualTo(1d);
    assertThat(samplingResult.getAttributes().get(RateLimitingSampler.SAMPLER_TYPE))
        .isEqualTo(RateLimitingSampler.TYPE);
  }

  @Test
  void rateChangePreservesCreditsAndRefillsAtTheNewRate() {
    TestClock clock = TestClock.create();
    RateLimitingSampler sampler = new RateLimitingSampler(2, clock);
    assertThat(sample(sampler).getDecision()).isEqualTo(SamplingDecision.RECORD_AND_SAMPLE);
    assertThat(sample(sampler).getDecision()).isEqualTo(SamplingDecision.RECORD_AND_SAMPLE);
    assertThat(sample(sampler).getDecision()).isEqualTo(SamplingDecision.DROP);

    clock.advance(Duration.ofMillis(500));
    sampler.updateRate(4);
    SamplingResult result = sample(sampler);
    assertThat(result.getDecision()).isEqualTo(SamplingDecision.RECORD_AND_SAMPLE);
    assertThat(result.getAttributes().get(RateLimitingSampler.SAMPLER_PARAM)).isEqualTo(4.0);
    assertThat(sample(sampler).getDecision()).isEqualTo(SamplingDecision.DROP);

    clock.advance(Duration.ofMillis(250));
    assertThat(sample(sampler).getDecision()).isEqualTo(SamplingDecision.RECORD_AND_SAMPLE);
  }

  @Test
  void reducingTheRateCapsTheTransferredCredits() {
    TestClock clock = TestClock.create();
    RateLimitingSampler sampler = new RateLimitingSampler(4, clock);

    sampler.updateRate(2);

    assertThat(sample(sampler).getDecision()).isEqualTo(SamplingDecision.RECORD_AND_SAMPLE);
    assertThat(sample(sampler).getDecision()).isEqualTo(SamplingDecision.RECORD_AND_SAMPLE);
    assertThat(sample(sampler).getDecision()).isEqualTo(SamplingDecision.DROP);

    clock.advance(Duration.ofMillis(500));
    assertThat(sample(sampler).getDecision()).isEqualTo(SamplingDecision.RECORD_AND_SAMPLE);
    assertThat(sample(sampler).getDecision()).isEqualTo(SamplingDecision.DROP);
  }

  @Test
  void timeAtZeroRateDoesNotAccumulateCredits() {
    TestClock clock = TestClock.create();
    RateLimitingSampler sampler = new RateLimitingSampler(2, clock);

    sampler.updateRate(0);
    clock.advance(Duration.ofSeconds(10));
    assertThat(sample(sampler).getDecision()).isEqualTo(SamplingDecision.DROP);

    sampler.updateRate(4);
    assertThat(sample(sampler).getDecision()).isEqualTo(SamplingDecision.DROP);
    clock.advance(Duration.ofMillis(250));
    assertThat(sample(sampler).getDecision()).isEqualTo(SamplingDecision.RECORD_AND_SAMPLE);
  }

  private static SamplingResult sample(RateLimitingSampler sampler) {
    return sampler.shouldSample(
        spanContext, TRACE_ID, SPAN_NAME, SPAN_KIND, Attributes.empty(), Collections.emptyList());
  }

  @Test
  void descriptionShouldBeLocaleIndependent() {
    RateLimitingSampler sampler = new RateLimitingSampler(15);

    // PL locale uses ',' as decimal separator
    Locale.setDefault(Locale.forLanguageTag("PL"));
    assertThat(sampler.getDescription()).isEqualTo("RateLimitingSampler{15.00}");

    Locale.setDefault(Locale.ENGLISH);
    assertThat(sampler.getDescription()).isEqualTo("RateLimitingSampler{15.00}");
  }
}
