/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics.internal.state;

import static io.opentelemetry.sdk.metrics.internal.exemplar.ExemplarFilterInternal.asExemplarFilterInternal;
import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.export.MemoryMode;
import io.opentelemetry.sdk.metrics.Aggregation;
import io.opentelemetry.sdk.metrics.ExemplarFilter;
import io.opentelemetry.sdk.metrics.InstrumentType;
import io.opentelemetry.sdk.metrics.InstrumentValueType;
import io.opentelemetry.sdk.metrics.data.AggregationTemporality;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.internal.aggregator.Aggregator;
import io.opentelemetry.sdk.metrics.internal.aggregator.AggregatorFactory;
import io.opentelemetry.sdk.metrics.internal.descriptor.Advice;
import io.opentelemetry.sdk.metrics.internal.descriptor.InstrumentDescriptor;
import io.opentelemetry.sdk.metrics.internal.descriptor.MetricDescriptor;
import io.opentelemetry.sdk.metrics.internal.export.RegisteredReader;
import io.opentelemetry.sdk.metrics.internal.state.DeltaSynchronousMetricStorage.DeltaAggregatorHandle;
import io.opentelemetry.sdk.metrics.internal.view.AttributesFilters;
import io.opentelemetry.sdk.metrics.internal.view.ViewRegistry;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import io.opentelemetry.sdk.testing.time.TestClock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class DeltaSynchronousMetricStorageTest {

  private static final InstrumentDescriptor DESCRIPTOR =
      InstrumentDescriptor.create(
          "name",
          "description",
          "unit",
          InstrumentType.COUNTER,
          InstrumentValueType.LONG,
          Advice.empty());

  /**
   * Bound recorders retry the same handle while the collector holds it, because a bound handle is
   * carried into the next holder. If a failed retry increments and then decrements {@code state},
   * enough concurrent retries keep {@code state} above 1 and {@code awaitRecorders()} never
   * returns, so the collector and every recorder spin forever. A failed retry must leave {@code
   * state} untouched.
   */
  @Test
  @Timeout(value = 1, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SAME_THREAD)
  void boundRecordersRetryingLockedHandle_doNotWriteState() throws Exception {
    DeltaAggregatorHandle<LongPointData> handle = newBoundHandle();
    handle.lockForCollect();

    int recorderCount = 8;
    ExecutorService executor = Executors.newFixedThreadPool(recorderCount);
    CountDownLatch started = new CountDownLatch(recorderCount);
    List<Future<?>> recorders = new ArrayList<>();
    int maxObservedState;
    try {
      for (int i = 0; i < recorderCount; i++) {
        recorders.add(
            executor.submit(() -> {
              started.countDown();
              handle.recordLong(1, Attributes.empty(), Context.root());
            }));
      }
      started.await();

      maxObservedState = 0;
      for (int i = 0; i < 1_000_000; i++) {
        maxObservedState = Math.max(maxObservedState, handle.state.get());
      }
    } finally {
      handle.awaitRecorders();
      handle.unlockAfterCollect();
      for (Future<?> recorder : recorders) {
        recorder.get(10, TimeUnit.SECONDS);
      }
      executor.shutdownNow();
    }

    assertThat(maxObservedState).as("state while locked with spinning recorders").isEqualTo(1);
    assertThat(handle.state.get()).as("state after all recorders finished").isZero();
  }

  private static DeltaAggregatorHandle<LongPointData> newBoundHandle() {
    RegisteredReader deltaReader =
        RegisteredReader.create(
            InMemoryMetricReader.builder()
                .setAggregationTemporalitySelector(unused -> AggregationTemporality.DELTA)
                .build(),
            ViewRegistry.create());
    Aggregator<LongPointData> aggregator =
        ((AggregatorFactory) Aggregation.sum())
            .createAggregator(
                DESCRIPTOR,
                asExemplarFilterInternal(ExemplarFilter.alwaysOff()),
                MemoryMode.IMMUTABLE_DATA);
    @SuppressWarnings("unchecked")
    DeltaSynchronousMetricStorage<LongPointData> storage =
        (DeltaSynchronousMetricStorage<LongPointData>)
            DefaultSynchronousMetricStorage.create(
                deltaReader,
                MetricDescriptor.create("name", "description", "unit"),
                aggregator,
                AttributesFilters.ALLOW_ALL,
                /* maxCardinality= */ 25,
                TestClock.create(),
                /* enabled= */ true,
                /* contextScopedAttributesFilter= */ null);
    return new DeltaAggregatorHandle<>(storage, aggregator.createHandle(0));
  }
}
