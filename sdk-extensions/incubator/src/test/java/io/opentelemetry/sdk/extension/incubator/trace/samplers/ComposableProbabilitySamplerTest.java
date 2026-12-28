/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.extension.incubator.trace.samplers;

import static io.opentelemetry.sdk.extension.incubator.trace.samplers.TestUtil.traceIdGenerator;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingDecision;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;
import java.util.Collections;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class ComposableProbabilitySamplerTest {
  @Test
  void testDescription() {
    assertThat(ComposableSampler.probability(1.0).getDescription())
        .isEqualTo("ComposableProbabilitySampler{threshold=0, ratio=1.0}");
    assertThat(ComposableSampler.probability(1.0))
        .hasToString("ComposableProbabilitySampler{threshold=0, ratio=1.0}");

    assertThat(ComposableSampler.probability(0.5).getDescription())
        .isEqualTo("ComposableProbabilitySampler{threshold=8, ratio=0.5}");
    assertThat(ComposableSampler.probability(0.25).getDescription())
        .isEqualTo("ComposableProbabilitySampler{threshold=c, ratio=0.25}");
    assertThat(ComposableSampler.probability(0).getDescription())
        .isEqualTo("ComposableProbabilitySampler{threshold=max, ratio=0.0}");
  }

  @ParameterizedTest
  @CsvSource({
    "1.0, 0",
    "0.5, 36028797018963968",
    "0.25, 54043195528445952",
    "0.125, 63050394783186944",
    "0.0, 72057594037927936",
    "0.45, 39631676720860364",
    "0.2, 57646075230342348",
    "0.13, 62690106812997304",
    "0.05, 68454714336031539",
  })
  void sampling(double ratio, long threshold) {
    Supplier<String> generator = traceIdGenerator();
    Sampler sampler = CompositeSampler.wrap(ComposableSampler.probability(ratio));
    int numSampled = 0;
    for (int i = 0; i < 10000; i++) {
      SamplingResult result =
          sampler.shouldSample(
              Context.root(),
              generator.get(),
              "span",
              SpanKind.SERVER,
              Attributes.empty(),
              Collections.emptyList());
      if (result.getDecision() == SamplingDecision.RECORD_AND_SAMPLE) {
        numSampled++;
        OtelTraceState otTraceState =
            OtelTraceState.parse(result.getUpdatedTraceState(TraceState.getDefault()));
        assertThat(otTraceState.getThreshold()).isEqualTo(threshold);
        assertThat(otTraceState.getRandomValue()).isEqualTo(-1);
      }
    }
    int expectedNumSampled = (int) Math.round(10000 * ratio);
    // NB: It would be better to calculate a standard deviation based on the numbers.
    // But our random seed in TestUtil conveniently allows the test to pass so don't bother.
    assertThat(Math.abs(numSampled - expectedNumSampled)).isLessThan(50);
  }

  @ParameterizedTest
  @MethodSource("validBoundaryRatios")
  void validBoundaryRatio(double ratio, long threshold, boolean adjustedCountReliable) {
    SamplingIntent intent =
        ComposableSampler.probability(ratio)
            .getSamplingIntent(
                Context.root(),
                "span",
                SpanKind.SERVER,
                Attributes.empty(),
                Collections.emptyList());

    assertThat(intent.getThreshold()).isEqualTo(threshold);
    assertThat(intent.isAdjustedCountReliable()).isEqualTo(adjustedCountReliable);
  }

  static Stream<Arguments> validBoundaryRatios() {
    return Stream.of(
        Arguments.argumentSet("zero", 0.0, ImmutableSamplingIntent.INVALID_THRESHOLD, false),
        Arguments.argumentSet(
            "negative zero", -0.0, ImmutableSamplingIntent.INVALID_THRESHOLD, false),
        Arguments.argumentSet("minimum", Math.scalb(1.0, -56), (1L << 56) - 1, true),
        Arguments.argumentSet("maximum", 1.0, 0L, true));
  }

  @ParameterizedTest
  @MethodSource("invalidRatios")
  void invalidRatioThrows(double ratio) {
    assertThatThrownBy(() -> ComposableSampler.probability(ratio))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("ratio must be 0.0 or in range [2^-56, 1.0]");
  }

  @SuppressWarnings("unused")
  static Stream<Arguments> invalidRatios() {
    return Stream.of(
        Arguments.argumentSet("less than 0.0", -0.5),
        Arguments.argumentSet("tiny positive", 1e-300),
        Arguments.argumentSet("just below minimum", Math.nextDown(Math.scalb(1.0, -56))),
        Arguments.argumentSet("greater than 1.0", 2.0),
        Arguments.argumentSet("just above maximum", Math.nextUp(1.0)),
        Arguments.argumentSet("negative infinity", Double.NEGATIVE_INFINITY),
        Arguments.argumentSet("positive infinity", Double.POSITIVE_INFINITY),
        Arguments.argumentSet("NaN", Double.NaN));
  }
}
