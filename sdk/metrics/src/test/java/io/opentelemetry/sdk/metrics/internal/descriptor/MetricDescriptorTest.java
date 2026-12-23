/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics.internal.descriptor;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.sdk.metrics.Aggregation;
import io.opentelemetry.sdk.metrics.InstrumentType;
import io.opentelemetry.sdk.metrics.InstrumentValueType;
import io.opentelemetry.sdk.metrics.internal.debug.SourceInfo;
import io.opentelemetry.sdk.metrics.internal.view.ResolvedStream;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class MetricDescriptorTest {

  @Test
  void metricDescriptor_preservesInstrumentDescriptor() {
    ResolvedStream view = ResolvedStream.builder().build();
    InstrumentDescriptor instrument =
        InstrumentDescriptor.create(
            "name",
            "description",
            "unit",
            InstrumentType.COUNTER,
            InstrumentValueType.DOUBLE,
            Advice.empty());
    MetricDescriptor simple = MetricDescriptor.create(view, instrument);
    assertThat(simple.getName()).isEqualTo("name");
    assertThat(simple.getDescription()).isEqualTo("description");
    assertThat(simple.getAggregation()).isEqualTo(view.getAggregation());
    assertThat(simple.getSourceInstrument()).isEqualTo(instrument);
    assertThat(simple.getAggregationName()).isEqualTo("default");
  }

  @Test
  void metricDescriptor_overridesFromView() {
    ResolvedStream view =
        ResolvedStream.builder().setName("new_name").setDescription("new_description").build();
    InstrumentDescriptor instrument =
        InstrumentDescriptor.create(
            "name",
            "description",
            "unit",
            InstrumentType.HISTOGRAM,
            InstrumentValueType.DOUBLE,
            Advice.empty());
    MetricDescriptor simple = MetricDescriptor.create(view, instrument);
    assertThat(simple.getName()).isEqualTo("new_name");
    assertThat(simple.getDescription()).isEqualTo("new_description");
    assertThat(simple.getSourceInstrument()).isEqualTo(instrument);
    assertThat(simple.getAggregation()).isEqualTo(view.getAggregation());
    assertThat(simple.getAggregationName()).isEqualTo("default");
  }

  @Test
  void metricDescriptor_equals() {
    ResolvedStream view = ResolvedStream.builder().build();
    InstrumentDescriptor instrument =
        InstrumentDescriptor.create(
            "name",
            "description",
            "unit",
            InstrumentType.COUNTER,
            InstrumentValueType.DOUBLE,
            Advice.empty());
    MetricDescriptor descriptor1 = MetricDescriptor.create(view, instrument);
    // Same name (case-insensitive), description, view, source name (case-insensitive), source unit,
    // source description, source type, and source value type is equal. Advice is not part of
    // equals.
    MetricDescriptor descriptor2 =
        MetricDescriptor.create(
            ResolvedStream.builder().setViewSourceInfo(SourceInfo.fromCurrentStack()).build(),
            InstrumentDescriptor.create(
                "Name",
                "description",
                "unit",
                InstrumentType.COUNTER,
                InstrumentValueType.DOUBLE,
                Advice.builder().setExplicitBucketBoundaries(Arrays.asList(1.0, 2.0)).build()));
    assertThat(descriptor1).isEqualTo(descriptor2).hasSameHashCodeAs(descriptor2);
    // Explicit enablement changes how independent views apply attribute advice.
    MetricDescriptor enabled =
        MetricDescriptor.create(ResolvedStream.builder().setEnabled(true).build(), instrument);
    MetricDescriptor disabled =
        MetricDescriptor.create(ResolvedStream.builder().setEnabled(false).build(), instrument);
    assertThat(descriptor1).isNotEqualTo(enabled).isNotEqualTo(disabled);
    assertThat(enabled).isNotEqualTo(disabled);
    assertThat(
            MetricDescriptor.create(ResolvedStream.builder().setEnabled(true).build(), instrument))
        .isEqualTo(enabled)
        .hasSameHashCodeAs(enabled);
    // Different name overridden by view is not equal
    descriptor2 =
        MetricDescriptor.create(
            ResolvedStream.builder()
                .setName("bar")
                .setViewSourceInfo(SourceInfo.fromCurrentStack())
                .build(),
            instrument);
    assertThat(descriptor1).isNotEqualTo(descriptor2).doesNotHaveSameHashCodeAs(descriptor2);
    // Different description overridden by view is not equal
    descriptor2 =
        MetricDescriptor.create(
            ResolvedStream.builder()
                .setDescription("foo")
                .setViewSourceInfo(SourceInfo.fromCurrentStack())
                .build(),
            instrument);
    assertThat(descriptor1).isNotEqualTo(descriptor2).doesNotHaveSameHashCodeAs(descriptor2);
    // Different aggregation overridden by view is not equal
    descriptor2 =
        MetricDescriptor.create(
            ResolvedStream.builder()
                .setAggregation(Aggregation.lastValue())
                .setViewSourceInfo(SourceInfo.fromCurrentStack())
                .build(),
            instrument);
    assertThat(descriptor1).isNotEqualTo(descriptor2).doesNotHaveSameHashCodeAs(descriptor2);
    // Different attribute filters or cardinality limits must not share storage.
    assertThat(
            MetricDescriptor.create(
                ResolvedStream.builder().setAttributeFilter(key -> key.equals("route")).build(),
                instrument))
        .isNotEqualTo(descriptor1);
    assertThat(
            MetricDescriptor.create(
                ResolvedStream.builder().setCardinalityLimit(100).build(), instrument))
        .isNotEqualTo(descriptor1);
    // Different instrument source name is not equal
    descriptor2 =
        MetricDescriptor.create(
            view,
            InstrumentDescriptor.create(
                "foo",
                "description",
                "unit",
                InstrumentType.COUNTER,
                InstrumentValueType.DOUBLE,
                Advice.empty()));
    assertThat(descriptor1).isNotEqualTo(descriptor2).doesNotHaveSameHashCodeAs(descriptor2);
    // Different instrument source description is not equal
    descriptor2 =
        MetricDescriptor.create(
            view,
            InstrumentDescriptor.create(
                "name",
                "foo",
                "unit",
                InstrumentType.COUNTER,
                InstrumentValueType.DOUBLE,
                Advice.empty()));
    assertThat(descriptor1).isNotEqualTo(descriptor2).doesNotHaveSameHashCodeAs(descriptor2);
    // Different instrument source unit is not equal
    descriptor2 =
        MetricDescriptor.create(
            view,
            InstrumentDescriptor.create(
                "name",
                "description",
                "foo",
                InstrumentType.COUNTER,
                InstrumentValueType.DOUBLE,
                Advice.empty()));
    assertThat(descriptor1).isNotEqualTo(descriptor2).doesNotHaveSameHashCodeAs(descriptor2);
    // Different instrument source type is not equal
    descriptor2 =
        MetricDescriptor.create(
            view,
            InstrumentDescriptor.create(
                "name",
                "description",
                "unit",
                InstrumentType.HISTOGRAM,
                InstrumentValueType.DOUBLE,
                Advice.empty()));
    assertThat(descriptor1).isNotEqualTo(descriptor2).doesNotHaveSameHashCodeAs(descriptor2);
    // Different instrument source value type is not equal
    descriptor2 =
        MetricDescriptor.create(
            view,
            InstrumentDescriptor.create(
                "name",
                "description",
                "unit",
                InstrumentType.COUNTER,
                InstrumentValueType.LONG,
                Advice.empty()));
    assertThat(descriptor1).isNotEqualTo(descriptor2).doesNotHaveSameHashCodeAs(descriptor2);
  }
}
