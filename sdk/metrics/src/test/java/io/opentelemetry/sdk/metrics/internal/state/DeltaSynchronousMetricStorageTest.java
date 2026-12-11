/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics.internal.state;

import static io.opentelemetry.sdk.metrics.internal.exemplar.ExemplarFilterInternal.asExemplarFilterInternal;
import static io.opentelemetry.sdk.testing.assertj.OpenTelemetryAssertions.assertThat;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.common.export.MemoryMode;
import io.opentelemetry.sdk.metrics.Aggregation;
import io.opentelemetry.sdk.metrics.ExemplarFilter;
import io.opentelemetry.sdk.metrics.InstrumentType;
import io.opentelemetry.sdk.metrics.InstrumentValueType;
import io.opentelemetry.sdk.metrics.data.AggregationTemporality;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.metrics.internal.aggregator.Aggregator;
import io.opentelemetry.sdk.metrics.internal.aggregator.AggregatorFactory;
import io.opentelemetry.sdk.metrics.internal.descriptor.Advice;
import io.opentelemetry.sdk.metrics.internal.descriptor.InstrumentDescriptor;
import io.opentelemetry.sdk.metrics.internal.descriptor.MetricDescriptor;
import io.opentelemetry.sdk.metrics.internal.export.RegisteredReader;
import io.opentelemetry.sdk.metrics.internal.view.AttributesFilters;
import io.opentelemetry.sdk.metrics.internal.view.ViewRegistry;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import io.opentelemetry.sdk.testing.time.TestClock;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The collector sets the low bit of a gate while it collects and waits to read exactly 1. Recorders
 * retry until it clears that bit. A retry that has seen the bit must only read: adding and
 * subtracting on every retry keeps the gate above 1, and the collector never finishes.
 *
 * <p>That window is a few instructions wide, so these tests take the collector lock directly and
 * read the gate. Both the bound-series gate and the new-series gate must stay at 1 while recorders
 * retry, and the recorded values must be collected once the lock is released.
 */
class DeltaSynchronousMetricStorageTest {

  private static final int RECORDERS = 8;
  private static final AttributeKey<String> SERIES = AttributeKey.stringKey("series");
  private static final Resource RESOURCE = Resource.empty();
  private static final InstrumentationScopeInfo SCOPE = InstrumentationScopeInfo.empty();
  private static final InstrumentDescriptor DESCRIPTOR =
      InstrumentDescriptor.create(
          "name",
          "description",
          "unit",
          InstrumentType.COUNTER,
          InstrumentValueType.LONG,
          Advice.empty());

  @Test
  @Timeout(value = 1, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SAME_THREAD)
  void boundRecordersDoNotIncrementWhileCollectorHoldsTheGate() throws Exception {
    DefaultSynchronousMetricStorage<?> storage = newDeltaStorage();
    BoundStorageHandle bound = storage.bind(Attributes.empty());
    Object handle = field(bound, "handle");
    AtomicInteger gate = counter(handle, "state");
    invoke(handle, "lockForCollect");

    List<Future<?>> recorders = new ArrayList<>();
    ExecutorService executor = Executors.newFixedThreadPool(RECORDERS);
    try {
      CountDownLatch started = new CountDownLatch(RECORDERS);
      for (int i = 0; i < RECORDERS; i++) {
        recorders.add(
            executor.submit(() -> {
              started.countDown();
              bound.recordLong(1, Context.root());
            }));
      }
      started.await();
      assertThat(maxWhileRetrying(gate)).isEqualTo(1);

      invoke(handle, "awaitRecorders");
      invoke(handle, "unlockAfterCollect");
      await(recorders);
    } finally {
      executor.shutdownNow();
    }

    assertThat(gate.get()).isZero();
    assertThat(collectedTotal(storage)).isEqualTo(RECORDERS);
  }

  @Test
  @Timeout(value = 1, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SAME_THREAD)
  void newSeriesRecordersDoNotIncrementWhileCollectorHoldsTheGate() throws Exception {
    DefaultSynchronousMetricStorage<?> storage = newDeltaStorage();
    AtomicInteger gate = counter(field(storage, "aggregatorHolder"), "newSeriesGate");
    gate.addAndGet(1);

    List<Future<?>> recorders = new ArrayList<>();
    ExecutorService executor = Executors.newFixedThreadPool(RECORDERS);
    try {
      CountDownLatch started = new CountDownLatch(RECORDERS);
      for (int i = 0; i < RECORDERS; i++) {
        Attributes attributes = Attributes.of(SERIES, Integer.toString(i));
        recorders.add(
            executor.submit(() -> {
              started.countDown();
              storage.recordLong(1, attributes, Context.root());
            }));
      }
      started.await();
      assertThat(maxWhileRetrying(gate)).isEqualTo(1);

      gate.addAndGet(-1);
      await(recorders);
    } finally {
      executor.shutdownNow();
    }

    assertThat(gate.get()).isZero();
    assertThat(collectedTotal(storage)).isEqualTo(RECORDERS);
  }

  /** Samples the gate while retrying recorders are running. */
  private static int maxWhileRetrying(AtomicInteger gate) {
    int max = 0;
    for (int i = 0; i < 1_000_000; i++) {
      max = Math.max(max, gate.get());
    }
    return max;
  }

  private static long collectedTotal(DefaultSynchronousMetricStorage<?> storage) {
    MetricData data = storage.collect(RESOURCE, SCOPE, /* epochNanos= */ 1);
    assertThat(data.getLongSumData().getAggregationTemporality())
        .isEqualTo(AggregationTemporality.DELTA);
    return data.getLongSumData().getPoints().stream().mapToLong(LongPointData::getValue).sum();
  }

  private static DefaultSynchronousMetricStorage<?> newDeltaStorage() {
    RegisteredReader reader =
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
    return DefaultSynchronousMetricStorage.create(
        reader,
        MetricDescriptor.create("name", "description", "unit"),
        aggregator,
        AttributesFilters.ALLOW_ALL,
        /* maxCardinality= */ 25,
        TestClock.create(),
        /* enabled= */ true,
        /* contextScopedAttributesFilter= */ null);
  }

  private static void await(List<Future<?>> recorders) throws Exception {
    for (Future<?> recorder : recorders) {
      recorder.get(10, TimeUnit.SECONDS);
    }
  }

  private static Object field(Object target, String name) throws Exception {
    Field field = target.getClass().getDeclaredField(name);
    field.setAccessible(true);
    return field.get(target);
  }

  private static AtomicInteger counter(Object target, String name) throws Exception {
    return (AtomicInteger) field(target, name);
  }

  private static void invoke(Object target, String name) throws Exception {
    Method method = target.getClass().getDeclaredMethod(name);
    method.setAccessible(true);
    method.invoke(target);
  }
}
