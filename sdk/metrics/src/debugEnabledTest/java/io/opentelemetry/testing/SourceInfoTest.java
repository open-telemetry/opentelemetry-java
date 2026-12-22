/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.testing;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.sdk.metrics.InstrumentType;
import io.opentelemetry.sdk.metrics.InstrumentValueType;
import io.opentelemetry.sdk.metrics.internal.debug.SourceInfo;
import io.opentelemetry.sdk.metrics.internal.descriptor.Advice;
import io.opentelemetry.sdk.metrics.internal.descriptor.InstrumentDescriptor;
import io.opentelemetry.sdk.metrics.internal.descriptor.MetricDescriptor;
import io.opentelemetry.sdk.metrics.internal.state.DebugUtils;
import io.opentelemetry.sdk.metrics.internal.view.ResolvedStream;
import org.junit.jupiter.api.Test;

// Note: This class MUST be outside the io.opentelemetry.metrics package to work correctly.
class SourceInfoTest {
  // Note: The line numbers for these statics are used as part of the test.
  private static final SourceInfo info = SourceInfo.fromCurrentStack();

  @Test
  void sourceInfoFindsStackTrace() {
    assertThat(info.shortDebugString()).isEqualTo("SourceInfoTest.java:23");
    assertThat(info.multiLineDebugString())
        .startsWith(
            "\tat io.opentelemetry.testing.SourceInfoTest.<clinit>(SourceInfoTest.java:23)\n");
  }

  @Test
  void testDuplicateExceptionMessage_pureInstruments() {
    MetricDescriptor simple =
        MetricDescriptor.create(
            ResolvedStream.builder().setViewSourceInfo(SourceInfo.fromCurrentStack()).build(),
            InstrumentDescriptor.create(
                "name",
                "description",
                "unit",
                InstrumentType.OBSERVABLE_COUNTER,
                InstrumentValueType.DOUBLE,
                Advice.empty()));
    MetricDescriptor simpleWithNewDescription =
        MetricDescriptor.create(
            ResolvedStream.builder().setViewSourceInfo(SourceInfo.fromCurrentStack()).build(),
            InstrumentDescriptor.create(
                "name2",
                "description2",
                "unit2",
                InstrumentType.COUNTER,
                InstrumentValueType.LONG,
                Advice.empty()));
    assertThat(DebugUtils.duplicateMetricErrorMessage(simple, simpleWithNewDescription))
        .contains("Found duplicate metric definition: name")
        .contains("- InstrumentDescription [description2] does not match [description]")
        .contains("- InstrumentName [name2] does not match [name]")
        .contains("- InstrumentUnit [unit2] does not match [unit]")
        .contains("- InstrumentType [COUNTER] does not match [OBSERVABLE_COUNTER]")
        .contains("- InstrumentValueType [LONG] does not match [DOUBLE]")
        .contains(simple.getSourceInstrument().getSourceInfo().multiLineDebugString())
        .contains("Original instrument registered with same name but is incompatible.")
        .contains(
            simpleWithNewDescription.getSourceInstrument().getSourceInfo().multiLineDebugString());
  }

  @Test
  void testDuplicateExceptionMessage_viewBasedConflict() {
    SourceInfo simpleSourceInfo = SourceInfo.fromCurrentStack();
    MetricDescriptor simple =
        MetricDescriptor.create(
            ResolvedStream.builder().setName("name2").setViewSourceInfo(simpleSourceInfo).build(),
            InstrumentDescriptor.create(
                "name",
                "description",
                "unit",
                InstrumentType.HISTOGRAM,
                InstrumentValueType.DOUBLE,
                Advice.empty()));
    MetricDescriptor simpleWithNewDescription =
        MetricDescriptor.create(
            ResolvedStream.builder().setViewSourceInfo(SourceInfo.fromCurrentStack()).build(),
            InstrumentDescriptor.create(
                "name2",
                "description2",
                "unit",
                InstrumentType.HISTOGRAM,
                InstrumentValueType.DOUBLE,
                Advice.empty()));
    assertThat(DebugUtils.duplicateMetricErrorMessage(simple, simpleWithNewDescription))
        .contains("Found duplicate metric definition: name2")
        .contains(simple.getSourceInstrument().getSourceInfo().multiLineDebugString())
        .contains("- InstrumentDescription [description2] does not match [description]")
        .contains("Conflicting view registered")
        .contains(simpleSourceInfo.multiLineDebugString())
        .contains("FROM instrument name")
        .contains(
            simpleWithNewDescription.getSourceInstrument().getSourceInfo().multiLineDebugString());
  }

  @Test
  void testDuplicateExceptionMessage_viewBasedConflict2() {
    SourceInfo problemViewSourceInfo = SourceInfo.fromCurrentStack();
    ResolvedStream problemView =
        ResolvedStream.builder().setName("name").setViewSourceInfo(problemViewSourceInfo).build();
    MetricDescriptor simple =
        MetricDescriptor.create(
            ResolvedStream.builder().setViewSourceInfo(SourceInfo.fromCurrentStack()).build(),
            InstrumentDescriptor.create(
                "name",
                "description",
                "unit2",
                InstrumentType.HISTOGRAM,
                InstrumentValueType.DOUBLE,
                Advice.empty()));
    MetricDescriptor simpleWithNewDescription =
        MetricDescriptor.create(
            problemView,
            InstrumentDescriptor.create(
                "name2",
                "description",
                "unit",
                InstrumentType.HISTOGRAM,
                InstrumentValueType.DOUBLE,
                Advice.empty()));
    assertThat(DebugUtils.duplicateMetricErrorMessage(simple, simpleWithNewDescription))
        .contains("Found duplicate metric definition: name")
        .contains("VIEW defined")
        .contains(problemViewSourceInfo.multiLineDebugString())
        .contains("FROM instrument name2")
        .contains(simple.getSourceInstrument().getSourceInfo().multiLineDebugString())
        .contains("- InstrumentUnit [unit] does not match [unit2]")
        .contains("Original instrument registered with same name but is incompatible.")
        .contains(
            simpleWithNewDescription.getSourceInstrument().getSourceInfo().multiLineDebugString());
  }
}
