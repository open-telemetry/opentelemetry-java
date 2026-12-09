/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics;

import static io.opentelemetry.sdk.testing.assertj.OpenTelemetryAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;

import io.github.netmikey.logunit.api.LogCapturer;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.DoubleCounter;
import io.opentelemetry.api.metrics.DoubleGauge;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.metrics.DoubleUpDownCounter;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.LongGauge;
import io.opentelemetry.api.metrics.LongHistogram;
import io.opentelemetry.api.metrics.LongUpDownCounter;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.context.Context;
import io.opentelemetry.internal.testing.slf4j.SuppressLogger;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.slf4j.event.Level;

@SuppressLogger(loggerName = "io.opentelemetry.usage")
class SynchronousInstrumentNullArgumentsTest {

  private final InMemoryMetricReader reader = InMemoryMetricReader.create();
  private final SdkMeterProvider meterProvider =
      SdkMeterProvider.builder().registerMetricReader(reader).build();
  private final Meter meter = meterProvider.get(getClass().getName());

  @RegisterExtension
  LogCapturer apiUsageLogs =
      LogCapturer.create().captureForLogger("io.opentelemetry.usage", Level.TRACE);

  @Test
  void synchronousInstrumentsIgnoreNullAttributesAndContext() {
    List<Instrument> instruments = createInstruments();

    for (Instrument instrument : instruments) {
      assertThatNoException()
          .as("%s.%s with null attributes", instrument.apiName, instrument.methodName)
          .isThrownBy(() -> instrument.withAttributes.accept(null));
      assertThatNoException()
          .as("%s.%s with null context", instrument.apiName, instrument.methodName)
          .isThrownBy(() -> instrument.withAttributesAndContext.accept(Attributes.empty(), null));
      assertThatNoException()
          .as("%s.%s with both arguments null", instrument.apiName, instrument.methodName)
          .isThrownBy(() -> instrument.withAttributesAndContext.accept(null, null));

      apiUsageLogs.assertContains(
          event -> event.getLevel() == Level.TRACE,
          instrument.apiName + "." + instrument.methodName + "(): attributes is null");
      apiUsageLogs.assertContains(
          event -> event.getLevel() == Level.TRACE,
          instrument.apiName + "." + instrument.methodName + "(): context is null");
    }

    assertThat(reader.collectAllMetrics()).isEmpty();

    instruments.forEach(instrument -> instrument.withAttributes.accept(Attributes.empty()));
    assertThat(reader.collectAllMetrics()).hasSize(instruments.size());
  }

  private List<Instrument> createInstruments() {
    LongCounter longCounter = meter.counterBuilder("longCounter").build();
    DoubleCounter doubleCounter = meter.counterBuilder("doubleCounter").ofDoubles().build();
    LongUpDownCounter longUpDownCounter = meter.upDownCounterBuilder("longUpDownCounter").build();
    DoubleUpDownCounter doubleUpDownCounter =
        meter.upDownCounterBuilder("doubleUpDownCounter").ofDoubles().build();
    DoubleHistogram doubleHistogram = meter.histogramBuilder("doubleHistogram").build();
    LongHistogram longHistogram = meter.histogramBuilder("longHistogram").ofLongs().build();
    DoubleGauge doubleGauge = meter.gaugeBuilder("doubleGauge").build();
    LongGauge longGauge = meter.gaugeBuilder("longGauge").ofLongs().build();

    return Arrays.asList(
        new Instrument(
            "LongCounter",
            "add",
            attributes -> longCounter.add(1, attributes),
            (attributes, context) -> longCounter.add(1, attributes, context)),
        new Instrument(
            "DoubleCounter",
            "add",
            attributes -> doubleCounter.add(1, attributes),
            (attributes, context) -> doubleCounter.add(1, attributes, context)),
        new Instrument(
            "LongUpDownCounter",
            "add",
            attributes -> longUpDownCounter.add(1, attributes),
            (attributes, context) -> longUpDownCounter.add(1, attributes, context)),
        new Instrument(
            "DoubleUpDownCounter",
            "add",
            attributes -> doubleUpDownCounter.add(1, attributes),
            (attributes, context) -> doubleUpDownCounter.add(1, attributes, context)),
        new Instrument(
            "DoubleHistogram",
            "record",
            attributes -> doubleHistogram.record(1, attributes),
            (attributes, context) -> doubleHistogram.record(1, attributes, context)),
        new Instrument(
            "LongHistogram",
            "record",
            attributes -> longHistogram.record(1, attributes),
            (attributes, context) -> longHistogram.record(1, attributes, context)),
        new Instrument(
            "DoubleGauge",
            "set",
            attributes -> doubleGauge.set(1, attributes),
            (attributes, context) -> doubleGauge.set(1, attributes, context)),
        new Instrument(
            "LongGauge",
            "set",
            attributes -> longGauge.set(1, attributes),
            (attributes, context) -> longGauge.set(1, attributes, context)));
  }

  private static final class Instrument {
    private final String apiName;
    private final String methodName;
    private final Consumer<Attributes> withAttributes;
    private final BiConsumer<Attributes, Context> withAttributesAndContext;

    private Instrument(
        String apiName,
        String methodName,
        Consumer<Attributes> withAttributes,
        BiConsumer<Attributes, Context> withAttributesAndContext) {
      this.apiName = apiName;
      this.methodName = methodName;
      this.withAttributes = withAttributes;
      this.withAttributesAndContext = withAttributesAndContext;
    }
  }
}
