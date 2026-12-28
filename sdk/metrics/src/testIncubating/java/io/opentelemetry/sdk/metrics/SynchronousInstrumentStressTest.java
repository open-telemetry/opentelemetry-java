/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics;

import static io.opentelemetry.api.common.Attributes.empty;
import static io.opentelemetry.sdk.metrics.InstrumentType.COUNTER;
import static io.opentelemetry.sdk.metrics.InstrumentType.GAUGE;
import static io.opentelemetry.sdk.metrics.InstrumentType.HISTOGRAM;
import static io.opentelemetry.sdk.metrics.InstrumentType.UP_DOWN_COUNTER;
import static java.util.Collections.emptyList;
import static java.util.Collections.singletonList;
import static java.util.stream.Collectors.toList;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.incubator.metrics.BoundLongHistogram;
import io.opentelemetry.api.incubator.metrics.ExtendedDoubleCounter;
import io.opentelemetry.api.incubator.metrics.ExtendedDoubleGauge;
import io.opentelemetry.api.incubator.metrics.ExtendedDoubleHistogram;
import io.opentelemetry.api.incubator.metrics.ExtendedDoubleUpDownCounter;
import io.opentelemetry.api.incubator.metrics.ExtendedLongCounter;
import io.opentelemetry.api.incubator.metrics.ExtendedLongGauge;
import io.opentelemetry.api.incubator.metrics.ExtendedLongHistogram;
import io.opentelemetry.api.incubator.metrics.ExtendedLongUpDownCounter;
import io.opentelemetry.api.metrics.LongHistogram;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.internal.testing.CleanupExtension;
import io.opentelemetry.sdk.common.export.MemoryMode;
import io.opentelemetry.sdk.metrics.data.AggregationTemporality;
import io.opentelemetry.sdk.metrics.data.DoublePointData;
import io.opentelemetry.sdk.metrics.data.ExponentialHistogramBuckets;
import io.opentelemetry.sdk.metrics.data.ExponentialHistogramPointData;
import io.opentelemetry.sdk.metrics.data.HistogramPointData;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.metrics.data.PointData;
import io.opentelemetry.sdk.metrics.export.DefaultAggregationSelector;
import io.opentelemetry.sdk.metrics.internal.aggregator.ExplicitBucketHistogramUtils;
import io.opentelemetry.sdk.metrics.internal.data.ImmutableDoublePointData;
import io.opentelemetry.sdk.metrics.internal.data.ImmutableExponentialHistogramData;
import io.opentelemetry.sdk.metrics.internal.data.ImmutableExponentialHistogramPointData;
import io.opentelemetry.sdk.metrics.internal.data.ImmutableGaugeData;
import io.opentelemetry.sdk.metrics.internal.data.ImmutableHistogramData;
import io.opentelemetry.sdk.metrics.internal.data.ImmutableHistogramPointData;
import io.opentelemetry.sdk.metrics.internal.data.ImmutableLongPointData;
import io.opentelemetry.sdk.metrics.internal.data.ImmutableMetricData;
import io.opentelemetry.sdk.metrics.internal.data.ImmutableSumData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.IntConsumer;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.invocation.InvocationOnMock;

/**
 * {@link #stressTest(AggregationTemporality, InstrumentType, Aggregation, MemoryMode,
 * InstrumentValueType, boolean)} performs a stress test to confirm simultaneous record and
 * collections do not have concurrency issues like lost writes, partial writes, duplicate writes,
 * etc. All combinations of the following dimensions are tested: aggregation temporality, instrument
 * type (synchronous), memory mode, instrument value type, and whether recording goes through bound
 * instruments ({@code Extended*#bind(Attributes)}) or unbound instruments.
 *
 * <p>Lives in {@code testIncubating} because the bound dimension exercises {@code
 * opentelemetry-api-incubator}, which the base {@code test} source set is not allowed to depend on.
 */
class SynchronousInstrumentStressTest {

  private static final String INSTRUMENT_NAME = "instrument";
  private static final List<Double> BUCKET_BOUNDARIES =
      ExplicitBucketHistogramUtils.DEFAULT_HISTOGRAM_BUCKET_BOUNDARIES;
  private static final double[] BUCKET_BOUNDARIES_ARR =
      BUCKET_BOUNDARIES.stream().mapToDouble(Double::doubleValue).toArray();

  private static final AttributeKey<String> KEY = AttributeKey.stringKey("key");
  private static final Attributes ATTR_1 = Attributes.of(KEY, "value1");
  private static final Attributes ATTR_2 = Attributes.of(KEY, "value2");
  private static final Attributes ATTR_3 = Attributes.of(KEY, "value3");
  private static final Attributes ATTR_4 = Attributes.of(KEY, "value4");

  @RegisterExtension CleanupExtension cleanup = new CleanupExtension();

  // Can change to a higher value when making changes to internals to improve confidence of
  // correctness.
  private static final int STRESS_TEST_REPETITIONS = 10;

  private static final int GATE_RECORDERS = 8;

  @ParameterizedTest
  @MethodSource("stressTestArgs")
  @Timeout(value = 1, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SAME_THREAD)
  void stressTest(
      AggregationTemporality aggregationTemporality,
      InstrumentType instrumentType,
      Aggregation aggregation,
      MemoryMode memoryMode,
      InstrumentValueType instrumentValueType,
      boolean bound)
      throws ExecutionException, InterruptedException {
    for (int repetition = 0; repetition < STRESS_TEST_REPETITIONS; repetition++) {
      stressTestOnce(
          aggregationTemporality,
          instrumentType,
          aggregation,
          memoryMode,
          instrumentValueType,
          bound);
    }
  }

  @SuppressWarnings({"ThreadPriorityCheck", "ReferenceEquality"})
  private void stressTestOnce(
      AggregationTemporality aggregationTemporality,
      InstrumentType instrumentType,
      Aggregation aggregation,
      MemoryMode memoryMode,
      InstrumentValueType instrumentValueType,
      boolean bound)
      throws ExecutionException, InterruptedException {
    // Define list of measurements to record. Shuffled 0..1999.
    int measurementCount = 2000;
    List<Long> measurements = new ArrayList<>();
    for (int i = 0; i < measurementCount; i++) {
      measurements.add((long) i);
    }
    Collections.shuffle(measurements);

    List<MetricData> collectedMetrics =
        runStressLoop(
            aggregationTemporality,
            instrumentType,
            aggregation,
            memoryMode,
            instrumentValueType,
            bound,
            measurements);
    int threadCount = 4;

    // Assert collected data is consistent with recorded measurements by independently computing the
    // expected aggregated value and comparing to the actual results.
    // NOTE: this does not validate the absence of partial writes for cumulative instruments which
    // track multiple fields. For example, explicit histogram tracks sum and bucket counts. These
    // should be atomically updated such that we never collect the sum without corresponding bucket
    // counts update, or vice versa. This test asserts that the cumulative state at the end is
    // consistent, and interim collects unknowingly see partial writes.
    AtomicLong lastValue = new AtomicLong(0);
    AtomicLong sum = new AtomicLong(0);
    AtomicLong min = new AtomicLong(Long.MAX_VALUE);
    AtomicLong max = new AtomicLong(-1);
    List<Long> bucketCounts = new ArrayList<>();
    for (int i = 0; i < BUCKET_BOUNDARIES.size() + 1; i++) {
      bucketCounts.add(0L);
    }
    AtomicLong totalCount = new AtomicLong(0);
    AtomicLong zeroCount = new AtomicLong(0);
    LongStream.range(0, threadCount)
        .flatMap(i -> measurements.stream().mapToLong(l -> l))
        .forEach(measurement -> {
          lastValue.set(measurement);
          sum.addAndGet(measurement);
          min.updateAndGet(v -> Math.min(v, measurement));
          max.updateAndGet(v -> Math.max(v, measurement));
          totalCount.incrementAndGet();
          int bucketIndex =
              ExplicitBucketHistogramUtils.findBucketIndex(
                  BUCKET_BOUNDARIES_ARR, (double) measurement);
          bucketCounts.set(bucketIndex, bucketCounts.get(bucketIndex) + 1);
          if (measurement == 0) {
            zeroCount.incrementAndGet();
          }
        });

    boolean isCumulative = aggregationTemporality == AggregationTemporality.CUMULATIVE;
    List<PointData> points =
        Stream.of(ATTR_1, ATTR_2, ATTR_3, ATTR_4)
            .map(attr -> getReducedPointData(collectedMetrics, isCumulative, attr))
            .collect(toList());
    if (aggregation == Aggregation.sum()) {
      if (instrumentValueType == InstrumentValueType.DOUBLE) {
        assertThat(points)
            .allSatisfy(point ->
                assertThat(point)
                    .isInstanceOfSatisfying(
                        DoublePointData.class,
                        p -> assertThat(p.getValue()).isEqualTo((double) sum.get())));

      } else {
        assertThat(points)
            .allSatisfy(point ->
                assertThat(point)
                    .isInstanceOfSatisfying(
                        LongPointData.class, p -> assertThat(p.getValue()).isEqualTo(sum.get())));
      }
    } else if (aggregation == Aggregation.lastValue()) {
      if (instrumentValueType == InstrumentValueType.DOUBLE) {
        assertThat(points)
            .allSatisfy(point ->
                assertThat(point)
                    .isInstanceOfSatisfying(
                        DoublePointData.class,
                        p -> assertThat(p.getValue()).isEqualTo((double) lastValue.get())));
      } else {
        assertThat(points)
            .allSatisfy(point ->
                assertThat(point)
                    .isInstanceOfSatisfying(
                        LongPointData.class,
                        p -> assertThat(p.getValue()).isEqualTo(lastValue.get())));
      }
    } else if (aggregation == Aggregation.explicitBucketHistogram()) {
      assertThat(points)
          .allSatisfy(point ->
              assertThat(point)
                  .isInstanceOfSatisfying(
                      HistogramPointData.class,
                      p -> {
                        assertThat(p.getSum()).isEqualTo((double) sum.get());
                        assertThat(p.getMin()).isEqualTo((double) min.get());
                        assertThat(p.getMax()).isEqualTo((double) max.get());
                        assertThat(p.getCount())
                            .isEqualTo(bucketCounts.stream().reduce(0L, Long::sum));
                        assertThat(p.getCounts()).isEqualTo(bucketCounts);
                      }));
    } else if (aggregation == Aggregation.base2ExponentialBucketHistogram()) {
      assertThat(points)
          .allSatisfy(point ->
              assertThat(point)
                  .isInstanceOfSatisfying(
                      ExponentialHistogramPointData.class,
                      p -> {
                        assertThat(p.getSum()).isEqualTo((double) sum.get());
                        assertThat(p.getMin()).isEqualTo((double) min.get());
                        assertThat(p.getMax()).isEqualTo((double) max.get());
                        assertThat(p.getZeroCount()).isEqualTo(zeroCount.get());
                        assertThat(
                                p.getPositiveBuckets().getBucketCounts().stream()
                                    .reduce(0L, Long::sum))
                            .isEqualTo(totalCount.get() - zeroCount.get());
                      }));
    } else {
      throw new IllegalArgumentException();
    }
  }

  /**
   * Complements {@link #stressTest} by asserting that no <em>interim</em> collected snapshot ever
   * shows a partial write — e.g., a histogram with {@code sum} disagreeing with the sum of its
   * bucket counts, indicating the collector observed a recorder mid-write.
   *
   * <p>Every recorder records a uniform value of 1, so the assertions are checkable per snapshot
   * without knowing which specific observations completed at snapshot time: for any histogram
   * point, {@code sum == count * 1}, and the sum of bucket counts equals {@code count}.
   *
   * <p>Assertions run after the stress phase completes, so the collector loop is never slowed down.
   * Scoped to histogram aggregations — the invariant is trivial for scalar aggregations
   * (sum/last-value), which don't span multiple mutable fields per record.
   */
  @ParameterizedTest
  @MethodSource("stressTestArgs")
  @Timeout(value = 1, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SAME_THREAD)
  void partialWriteStressTest(
      AggregationTemporality aggregationTemporality,
      InstrumentType instrumentType,
      Aggregation aggregation,
      MemoryMode memoryMode,
      InstrumentValueType instrumentValueType,
      boolean bound)
      throws ExecutionException, InterruptedException {
    for (int repetition = 0; repetition < STRESS_TEST_REPETITIONS; repetition++) {
      partialWriteStressTestOnce(
          aggregationTemporality,
          instrumentType,
          aggregation,
          memoryMode,
          instrumentValueType,
          bound);
    }
  }

  @SuppressWarnings("ReferenceEquality")
  private void partialWriteStressTestOnce(
      AggregationTemporality aggregationTemporality,
      InstrumentType instrumentType,
      Aggregation aggregation,
      MemoryMode memoryMode,
      InstrumentValueType instrumentValueType,
      boolean bound)
      throws ExecutionException, InterruptedException {
    // Uniform value of 1 so that at any interim snapshot: sum == count.
    int measurementCount = 2000;
    List<Long> measurements = new ArrayList<>(measurementCount);
    for (int i = 0; i < measurementCount; i++) {
      measurements.add(1L);
    }

    List<MetricData> collectedMetrics =
        runStressLoop(
            aggregationTemporality,
            instrumentType,
            aggregation,
            memoryMode,
            instrumentValueType,
            bound,
            measurements);

    // Assert every collected point is internally consistent (no partial writes visible). Scalar
    // aggregators can't produce partial writes structurally, but we still exercise them for
    // general concurrent-path regression coverage with light per-type invariants.
    if (aggregation == Aggregation.explicitBucketHistogram()) {
      collectedMetrics.stream()
          .flatMap(m -> m.getHistogramData().getPoints().stream())
          .forEach(p -> {
            long bucketSum = p.getCounts().stream().reduce(0L, Long::sum);
            assertThat(p.getCount()).as("count == sum of bucket counts").isEqualTo(bucketSum);
            assertThat(p.getSum())
                .as("sum == count (uniform value=1)")
                .isEqualTo((double) p.getCount());
            if (p.getCount() > 0) {
              assertThat(p.hasMin()).isTrue();
              assertThat(p.getMin()).as("min == 1 (uniform value)").isEqualTo(1.0);
              assertThat(p.hasMax()).isTrue();
              assertThat(p.getMax()).as("max == 1 (uniform value)").isEqualTo(1.0);
            }
          });
    } else if (aggregation == Aggregation.base2ExponentialBucketHistogram()) {
      collectedMetrics.stream()
          .flatMap(m -> m.getExponentialHistogramData().getPoints().stream())
          .forEach(p -> {
            long positiveBucketSum =
                p.getPositiveBuckets().getBucketCounts().stream().reduce(0L, Long::sum);
            long negativeBucketSum =
                p.getNegativeBuckets().getBucketCounts().stream().reduce(0L, Long::sum);
            assertThat(p.getCount())
                .as("count == pos + neg + zero bucket counts")
                .isEqualTo(positiveBucketSum + negativeBucketSum + p.getZeroCount());
            assertThat(p.getSum())
                .as("sum == count (uniform value=1)")
                .isEqualTo((double) p.getCount());
            if (p.getCount() > 0) {
              assertThat(p.hasMin()).isTrue();
              assertThat(p.getMin()).as("min == 1 (uniform value)").isEqualTo(1.0);
              assertThat(p.hasMax()).isTrue();
              assertThat(p.getMax()).as("max == 1 (uniform value)").isEqualTo(1.0);
            }
          });
    } else if (aggregation == Aggregation.sum()) {
      // Uniform value=1 adds only. Sum should be a non-negative whole number.
      if (instrumentValueType == InstrumentValueType.DOUBLE) {
        collectedMetrics.stream()
            .flatMap(m -> m.getDoubleSumData().getPoints().stream())
            .forEach(p -> {
              assertThat(p.getValue()).as("sum non-negative").isGreaterThanOrEqualTo(0.0);
              assertThat(p.getValue()).as("sum is integral").isEqualTo(Math.floor(p.getValue()));
            });
      } else {
        collectedMetrics.stream()
            .flatMap(m -> m.getLongSumData().getPoints().stream())
            .forEach(
                p -> assertThat(p.getValue()).as("sum non-negative").isGreaterThanOrEqualTo(0L));
      }
    } else if (aggregation == Aggregation.lastValue()) {
      // Every observation is 1; any non-empty snapshot's value must be 1.
      if (instrumentValueType == InstrumentValueType.DOUBLE) {
        collectedMetrics.stream()
            .flatMap(m -> m.getDoubleGaugeData().getPoints().stream())
            .forEach(p -> assertThat(p.getValue()).as("last-value == 1").isEqualTo(1.0));
      } else {
        collectedMetrics.stream()
            .flatMap(m -> m.getLongGaugeData().getPoints().stream())
            .forEach(p -> assertThat(p.getValue()).as("last-value == 1").isEqualTo(1L));
      }
    } else {
      throw new IllegalArgumentException("Unexpected aggregation: " + aggregation);
    }
  }

  /**
   * A delta collector sets the low bit of a gate and waits for the gate to read exactly 1, while
   * recorders that find the bit set retry until it is cleared. A recorder's first attempt may add
   * to the gate before it sees the bit, but its retries must only read. If every retry added and
   * subtracted, then on a busy system, where threads are preempted and get uneven CPU time, some
   * retrying recorder would almost always be between its add and its subtract, the gate would never
   * read 1, and collection would livelock.
   *
   * <p>That window is a few instructions wide and the stress loops above do not hang on it, so this
   * test, {@link #newSeriesRecordersAddAtMostOnceWhileLocked()} and {@link
   * #bindersAddAtMostOnceWhileLocked()} hold the collector's lock directly, let recorders retry
   * against it, and count the adds the gate receives.
   */
  @Test
  @Timeout(value = 1, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SAME_THREAD)
  void boundRecordersAddAtMostOnceWhileLocked() throws Exception {
    InMemoryMetricReader reader = InMemoryMetricReader.createDelta();
    SdkMeterProvider meterProvider =
        SdkMeterProvider.builder().registerMetricReader(reader).build();
    cleanup.addCloseable(meterProvider);
    BoundLongHistogram bound =
        ((ExtendedLongHistogram)
                meterProvider.get("test").histogramBuilder(INSTRUMENT_NAME).ofLongs().build())
            .bind(ATTR_1);
    Object handle = field(field(bound, "boundHandle"), "handle");
    AtomicInteger adds = new AtomicInteger();
    AtomicInteger gate = installCountingGate(handle, "state", adds);

    invoke(handle, "lockForCollect");
    assertEachRecorderAddsAtMostOnce(
        adds,
        recorder -> bound.record(1),
        () -> {
          invoke(handle, "awaitRecorders");
          invoke(handle, "unlockAfterCollect");
        });

    assertThat(gate.get()).as("gate after release").isZero();
    assertThat(histogramCount(reader.collectAllMetrics())).isEqualTo(GATE_RECORDERS);
  }

  /**
   * Same as {@link #boundRecordersAddAtMostOnceWhileLocked()}, for the gate that new series take
   * while the collector swaps in the next set of series.
   */
  @Test
  @Timeout(value = 1, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SAME_THREAD)
  void newSeriesRecordersAddAtMostOnceWhileLocked() throws Exception {
    InMemoryMetricReader reader = InMemoryMetricReader.createDelta();
    SdkMeterProvider meterProvider =
        SdkMeterProvider.builder().registerMetricReader(reader).build();
    cleanup.addCloseable(meterProvider);
    SdkLongHistogram histogram =
        (SdkLongHistogram)
            meterProvider.get("test").histogramBuilder(INSTRUMENT_NAME).ofLongs().build();
    AtomicInteger adds = new AtomicInteger();
    AtomicInteger gate =
        installCountingGate(field(histogram.storage, "aggregatorHolder"), "newSeriesGate", adds);

    gate.addAndGet(1);
    assertEachRecorderAddsAtMostOnce(
        adds,
        recorder -> histogram.record(1, Attributes.of(KEY, "series" + recorder)),
        () -> gate.addAndGet(-1));

    assertThat(gate.get()).as("gate after release").isZero();
    assertThat(histogramCount(reader.collectAllMetrics())).isEqualTo(GATE_RECORDERS);
  }

  /**
   * Same as {@link #newSeriesRecordersAddAtMostOnceWhileLocked()}, for {@code bind()}, which takes
   * the new-series gate even when the series already exists.
   */
  @Test
  @Timeout(value = 1, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SAME_THREAD)
  void bindersAddAtMostOnceWhileLocked() throws Exception {
    InMemoryMetricReader reader = InMemoryMetricReader.createDelta();
    SdkMeterProvider meterProvider =
        SdkMeterProvider.builder().registerMetricReader(reader).build();
    cleanup.addCloseable(meterProvider);
    LongHistogram histogram =
        meterProvider.get("test").histogramBuilder(INSTRUMENT_NAME).ofLongs().build();
    AtomicInteger adds = new AtomicInteger();
    AtomicInteger gate =
        installCountingGate(
            field(((SdkLongHistogram) histogram).storage, "aggregatorHolder"),
            "newSeriesGate",
            adds);

    gate.addAndGet(1);
    assertEachRecorderAddsAtMostOnce(
        adds,
        recorder ->
            ((ExtendedLongHistogram) histogram)
                .bind(Attributes.of(KEY, "series" + recorder))
                .record(1),
        () -> gate.addAndGet(-1));

    assertThat(gate.get()).as("gate after release").isZero();
    assertThat(histogramCount(reader.collectAllMetrics())).isEqualTo(GATE_RECORDERS);
  }

  /**
   * Starts recorders against a gate the caller has locked and lets them retry. Then releases the
   * gate and waits for every recorder to finish. Each recorder may add once before it sees the
   * lock, so the gate must receive at most one add per recorder while it is locked.
   */
  private static void assertEachRecorderAddsAtMostOnce(
      AtomicInteger adds, IntConsumer record, GateRelease release) throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(GATE_RECORDERS);
    int addsWhileLocked;
    try {
      CountDownLatch started = new CountDownLatch(GATE_RECORDERS);
      List<Future<?>> recorders = new ArrayList<>();
      for (int i = 0; i < GATE_RECORDERS; i++) {
        int recorder = i;
        recorders.add(
            executor.submit(() -> {
              started.countDown();
              record.accept(recorder);
            }));
      }
      started.await();
      try {
        Thread.sleep(100);
        addsWhileLocked = adds.get();
      } finally {
        release.run();
      }
      for (Future<?> recorder : recorders) {
        recorder.get(10, TimeUnit.SECONDS);
      }
    } finally {
      executor.shutdownNow();
    }
    assertThat(addsWhileLocked)
        .as("adds while the collector holds the gate")
        .isLessThanOrEqualTo(GATE_RECORDERS);
  }

  /**
   * Replaces the gate in {@code owner}'s {@code name} field with one that counts each add of 2 in
   * {@code adds}. {@link AtomicInteger#addAndGet} is final, so this relies on the inline mock
   * maker.
   */
  private static AtomicInteger installCountingGate(Object owner, String name, AtomicInteger adds)
      throws Exception {
    Field field = owner.getClass().getDeclaredField(name);
    field.setAccessible(true);
    assertThat(((AtomicInteger) field.get(owner)).get()).isZero();
    AtomicInteger gate = spy(new AtomicInteger());
    doAnswer(
            invocation -> {
              if ((int) invocation.getArgument(0) == 2) {
                adds.incrementAndGet();
              }
              return invocation.callRealMethod();
            })
        .when(gate)
        .addAndGet(anyInt());
    field.set(owner, gate);
    return gate;
  }

  private static long histogramCount(Collection<MetricData> metrics) {
    return metrics.stream()
        .flatMap(m -> m.getHistogramData().getPoints().stream())
        .mapToLong(HistogramPointData::getCount)
        .sum();
  }

  private static Object field(Object target, String name) throws Exception {
    Field field = target.getClass().getDeclaredField(name);
    field.setAccessible(true);
    return field.get(target);
  }

  private static void invoke(Object target, String name) throws Exception {
    Method method = target.getClass().getDeclaredMethod(name);
    method.setAccessible(true);
    method.invoke(target);
  }

  @FunctionalInterface
  private interface GateRelease {
    void run() throws Exception;
  }

  /**
   * Runs a record/collect stress loop and returns the collected metric snapshots. Each of the 4
   * recording threads iterates {@code measurements}, and for each measurement records it against
   * every attribute (or, when {@code bound}, every pre-bound instrument). The collector thread
   * continuously calls {@code collectAllMetrics} until recorders complete, then does one final
   * collect. Copies are taken of each collected {@link MetricData} because {@code REUSABLE_DATA}
   * mode reuses instances across collects.
   */
  @SuppressWarnings("ThreadPriorityCheck")
  private List<MetricData> runStressLoop(
      AggregationTemporality aggregationTemporality,
      InstrumentType instrumentType,
      Aggregation aggregation,
      MemoryMode memoryMode,
      InstrumentValueType instrumentValueType,
      boolean bound,
      List<Long> measurements)
      throws ExecutionException, InterruptedException {
    DefaultAggregationSelector aggregationSelector =
        DefaultAggregationSelector.getDefault().with(instrumentType, aggregation);
    InMemoryMetricReader reader =
        InMemoryMetricReader.builder()
            .setDefaultAggregationSelector(aggregationSelector)
            .setAggregationTemporalitySelector(unused -> aggregationTemporality)
            .setMemoryMode(memoryMode)
            .build();
    SdkMeterProvider meterProvider =
        SdkMeterProvider.builder().registerMetricReader(reader).build();
    cleanup.addCloseable(meterProvider);
    Meter meter = meterProvider.get("test");
    List<Attributes> attributes = Arrays.asList(ATTR_1, ATTR_2, ATTR_3, ATTR_4);
    Collections.shuffle(attributes);
    // When unbound, record through `instrument`, looking up the series by attributes on each call.
    // When bound, bind one instrument per series up front and record straight to those (no
    // per-record attribute lookup) — the record loop below forks accordingly.
    Instrument instrument = getInstrument(meter, instrumentType, instrumentValueType);
    List<BoundInstrument> boundInstruments = new ArrayList<>();
    if (bound) {
      for (Attributes attr : attributes) {
        boundInstruments.add(getBoundInstrument(meter, instrumentType, instrumentValueType, attr));
      }
    }

    int threadCount = 4;
    ExecutorService executor = Executors.newFixedThreadPool(threadCount + 1);
    CountDownLatch latch = new CountDownLatch(threadCount);
    CountDownLatch startSignal = new CountDownLatch(1);
    try {
      List<Future<?>> recordFutures = new ArrayList<>();
      for (int i = 0; i < threadCount; i++) {
        recordFutures.add(
            executor.submit(() -> {
              try {
                startSignal.await();
                for (Long measurement : measurements) {
                  if (Thread.currentThread().isInterrupted()) {
                    return null;
                  }
                  if (bound) {
                    for (BoundInstrument boundInstrument : boundInstruments) {
                      boundInstrument.record(measurement);
                    }
                  } else {
                    for (Attributes attr : attributes) {
                      instrument.record(measurement, attr);
                    }
                  }
                  Thread.yield();
                }
                return null;
              } finally {
                latch.countDown();
              }
            }));
      }

      Future<List<MetricData>> collectFuture =
          executor.submit(() -> {
            List<MetricData> collectedMetrics = new ArrayList<>();
            startSignal.await();
            while (latch.getCount() != 0) {
              if (Thread.currentThread().isInterrupted()) {
                return collectedMetrics;
              }
              Thread.yield();
              collectedMetrics.addAll(
                  reader.collectAllMetrics().stream()
                      .map(SynchronousInstrumentStressTest::copy)
                      .collect(toList()));
            }
            collectedMetrics.addAll(
                reader.collectAllMetrics().stream()
                    .map(SynchronousInstrumentStressTest::copy)
                    .collect(toList()));
            return collectedMetrics;
          });

      startSignal.countDown();
      for (Future<?> recordFuture : recordFutures) {
        recordFuture.get();
      }
      return collectFuture.get();
    } finally {
      executor.shutdownNow();
      assertThat(executor.awaitTermination(10, TimeUnit.SECONDS))
          .as("stress workers terminated")
          .isTrue();
    }
  }

  /**
   * Reproduces a livelock between delta collection and recording to a bound series. To collect a
   * bound series the collector sets the low bit of the series' gate and waits until the gate reads
   * exactly 1. Recorders that see the bit retry. If every retry added 2 and then subtracted 2, a
   * retrying recorder that is preempted between the two keeps the gate above 1. On a busy system
   * with many recording threads some retrying recorder is almost always in that state, so the gate
   * never reads 1 and collection never completes.
   *
   * <p>Preemption inside a window a few instructions wide is too rare to hit reliably on a test
   * machine, so this test replaces the series' gate with a {@link PreemptedGate} that parks a
   * recorder inside that window. It also orders the first collection: recorders start only after
   * the collector has locked the gate, the collector continues only after a recorder has added to
   * the locked gate, and that recorder stays in the window until the collector has seen the gate
   * above 1. The test asserts that collections keep completing while recorders run, and that every
   * recorded measurement is collected.
   */
  @ParameterizedTest
  @EnumSource(MemoryMode.class)
  @Timeout(value = 1, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SAME_THREAD)
  void boundDeltaCollectionCompletesWhenRecordersArePreempted(MemoryMode memoryMode)
      throws Exception {
    InMemoryMetricReader reader =
        InMemoryMetricReader.builder()
            .setAggregationTemporalitySelector(unused -> AggregationTemporality.DELTA)
            .setMemoryMode(memoryMode)
            .build();
    SdkMeterProvider meterProvider =
        SdkMeterProvider.builder().registerMetricReader(reader).build();
    cleanup.addCloseable(meterProvider);
    BoundLongHistogram histogram =
        ((ExtendedLongHistogram)
                meterProvider.get("test").histogramBuilder(INSTRUMENT_NAME).ofLongs().build())
            .bind(ATTR_1);
    PreemptedGate gate = installPreemptedGate(histogram);

    int threadCount = 8;
    int collections = 20;
    AtomicBoolean stop = new AtomicBoolean();
    AtomicLong recorded = new AtomicLong();
    // Daemon threads: if collection livelocks, recorders spin forever and must not keep the JVM up.
    ExecutorService executor =
        Executors.newFixedThreadPool(
            threadCount + 1,
            runnable -> {
              Thread thread = new Thread(runnable);
              thread.setDaemon(true);
              return thread;
            });
    try {
      List<Future<?>> recordFutures = new ArrayList<>();
      for (int i = 0; i < threadCount; i++) {
        recordFutures.add(
            executor.submit(() -> {
              assertThat(gate.collectionLocked.await(10, TimeUnit.SECONDS)).isTrue();
              while (!stop.get()) {
                histogram.record(1);
                recorded.incrementAndGet();
              }
              return null;
            }));
      }

      Future<Long> collectFuture =
          executor.submit(() -> {
            long count = 0;
            for (int i = 0; i < collections; i++) {
              count += histogramCount(reader.collectAllMetrics());
            }
            return count;
          });

      long collected;
      try {
        collected = collectFuture.get(10, TimeUnit.SECONDS);
      } catch (TimeoutException e) {
        throw new AssertionError("Collection livelocked while recorders were retrying", e);
      } finally {
        stop.set(true);
      }
      for (Future<?> recordFuture : recordFutures) {
        recordFuture.get(10, TimeUnit.SECONDS);
      }
      collected += histogramCount(reader.collectAllMetrics());
      assertThat(gate.recorderPreempted.getCount())
          .as("a recorder added to the locked gate")
          .isZero();
      assertThat(gate.collectorBlocked.getCount())
          .as("the collector saw a recorder in the window")
          .isZero();
      assertThat(recorded.get()).isPositive();
      assertThat(collected).isEqualTo(recorded.get());
    } finally {
      executor.shutdownNow();
    }
  }

  /**
   * Replaces the gate of the series behind {@code histogram} with a {@link PreemptedGate}. With a
   * single reader the path is {@code ExtendedSdkLongHistogram.boundHandle ->
   * DeltaBoundHandle.handle -> DeltaAggregatorHandle.state}.
   */
  private static PreemptedGate installPreemptedGate(BoundLongHistogram histogram) throws Exception {
    Object aggregatorHandle = field(field(histogram, "boundHandle"), "handle");
    Field state = aggregatorHandle.getClass().getDeclaredField("state");
    state.setAccessible(true);
    assertThat(((AtomicInteger) state.get(aggregatorHandle)).get()).isZero();
    PreemptedGate gate = new PreemptedGate();
    state.set(aggregatorHandle, gate.counter);
    return gate;
  }

  /**
   * A gate that simulates recorders being preempted between their add and their subtract. When an
   * add of 2 returns an odd value (the collector holds the gate, so the recorder will undo the add
   * and retry), the recorder stays parked, leaving the gate above 1, until a later recorder enters
   * the same window or 5 ms pass. This models a busy system, where some retrying recorder is almost
   * always off-CPU inside the window: if retries keep adding, the gate never reads 1; if retries
   * only read, the window empties within 5 ms.
   *
   * <p>The first collection is ordered so the test always reaches that window. The collector's
   * first lock releases {@link #collectionLocked} and then waits for {@link #recorderPreempted},
   * which the first recorder to add to the locked gate releases. Recorders in the window during
   * that collection stay there until the collector reads the gate above 1, which releases {@link
   * #collectorBlocked}. {@link AtomicInteger#addAndGet} and {@link AtomicInteger#get} are final, so
   * this relies on the inline mock maker.
   */
  private static final class PreemptedGate {
    final CountDownLatch collectionLocked = new CountDownLatch(1);
    final CountDownLatch recorderPreempted = new CountDownLatch(1);
    final CountDownLatch collectorBlocked = new CountDownLatch(1);
    final AtomicInteger counter = spy(new AtomicInteger());
    private final AtomicReference<Thread> collector = new AtomicReference<>();
    private final AtomicLong entered = new AtomicLong();

    PreemptedGate() {
      doAnswer(this::onAddAndGet).when(counter).addAndGet(anyInt());
      doAnswer(this::onGet).when(counter).get();
    }

    private int onAddAndGet(InvocationOnMock invocation) throws Throwable {
      int delta = invocation.getArgument(0);
      int result = (int) invocation.callRealMethod();
      if (delta == 1 && collector.compareAndSet(null, Thread.currentThread())) {
        collectionLocked.countDown();
        recorderPreempted.await(5, TimeUnit.SECONDS);
      } else if (delta == 2 && (result & 1) != 0) {
        recorderPreempted.countDown();
        if (collectorBlocked.getCount() > 0) {
          collectorBlocked.await(5, TimeUnit.SECONDS);
        } else {
          parkInWindow();
        }
      }
      return result;
    }

    private int onGet(InvocationOnMock invocation) throws Throwable {
      int result = (int) invocation.callRealMethod();
      if (result > 1 && Thread.currentThread() == collector.get()) {
        collectorBlocked.countDown();
      }
      return result;
    }

    private void parkInWindow() {
      long ticket = entered.incrementAndGet();
      long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(5);
      while (entered.get() == ticket && System.nanoTime() < deadline) {
        LockSupport.parkNanos(TimeUnit.MICROSECONDS.toNanos(50));
      }
    }
  }

  private static Stream<Arguments> stressTestArgs() {
    List<Arguments> argumentsList = new ArrayList<>();
    for (AggregationTemporality aggregationTemporality : AggregationTemporality.values()) {
      for (InstrumentTypeAndAggregation instrumentTypeAndAggregation :
          InstrumentTypeAndAggregation.values()) {
        for (MemoryMode memoryMode : MemoryMode.values()) {
          for (InstrumentValueType instrumentValueType : InstrumentValueType.values()) {
            for (boolean bound : new boolean[] {false, true}) {
              argumentsList.add(
                  Arguments.argumentSet(
                      aggregationTemporality
                          + " "
                          + instrumentTypeAndAggregation.instrumentType
                          + " "
                          + memoryMode
                          + " "
                          + instrumentValueType
                          + (bound ? " bound" : " unbound"),
                      aggregationTemporality,
                      instrumentTypeAndAggregation.instrumentType,
                      instrumentTypeAndAggregation.aggregation,
                      memoryMode,
                      instrumentValueType,
                      bound));
            }
          }
        }
      }
    }
    return argumentsList.stream();
  }

  private static Instrument getInstrument(
      Meter meter, InstrumentType instrumentType, InstrumentValueType instrumentValueType) {
    switch (instrumentType) {
      case COUNTER:
        return instrumentValueType == InstrumentValueType.DOUBLE
            ? meter.counterBuilder(INSTRUMENT_NAME).ofDoubles().build()::add
            : meter.counterBuilder(INSTRUMENT_NAME).build()::add;
      case UP_DOWN_COUNTER:
        return instrumentValueType == InstrumentValueType.DOUBLE
            ? meter.upDownCounterBuilder(INSTRUMENT_NAME).ofDoubles().build()::add
            : meter.upDownCounterBuilder(INSTRUMENT_NAME).build()::add;
      case HISTOGRAM:
        return instrumentValueType == InstrumentValueType.DOUBLE
            ? meter
                    .histogramBuilder(INSTRUMENT_NAME)
                    .setExplicitBucketBoundariesAdvice(BUCKET_BOUNDARIES)
                    .build()
                ::record
            : meter
                    .histogramBuilder(INSTRUMENT_NAME)
                    .setExplicitBucketBoundariesAdvice(BUCKET_BOUNDARIES)
                    .ofLongs()
                    .build()
                ::record;
      case GAUGE:
        return instrumentValueType == InstrumentValueType.DOUBLE
            ? meter.gaugeBuilder(INSTRUMENT_NAME).build()::set
            : meter.gaugeBuilder(INSTRUMENT_NAME).ofLongs().build()::set;
      case OBSERVABLE_COUNTER:
      case OBSERVABLE_UP_DOWN_COUNTER:
      case OBSERVABLE_GAUGE:
    }
    throw new IllegalArgumentException();
  }

  /**
   * Builds the instrument for the given type / value type and binds it to {@code attributes},
   * returning a {@link BoundInstrument} that records straight to that series. Mirrors {@link
   * #getInstrument} but for the bound API.
   */
  private static BoundInstrument getBoundInstrument(
      Meter meter,
      InstrumentType instrumentType,
      InstrumentValueType instrumentValueType,
      Attributes attributes) {
    boolean isDouble = instrumentValueType == InstrumentValueType.DOUBLE;
    switch (instrumentType) {
      case COUNTER:
        return isDouble
            ? ((ExtendedDoubleCounter) meter.counterBuilder(INSTRUMENT_NAME).ofDoubles().build())
                    .bind(attributes)
                ::add
            : ((ExtendedLongCounter) meter.counterBuilder(INSTRUMENT_NAME).build()).bind(attributes)
                ::add;
      case UP_DOWN_COUNTER:
        return isDouble
            ? ((ExtendedDoubleUpDownCounter)
                        meter.upDownCounterBuilder(INSTRUMENT_NAME).ofDoubles().build())
                    .bind(attributes)
                ::add
            : ((ExtendedLongUpDownCounter) meter.upDownCounterBuilder(INSTRUMENT_NAME).build())
                    .bind(attributes)
                ::add;
      case HISTOGRAM:
        return isDouble
            ? ((ExtendedDoubleHistogram)
                        meter
                            .histogramBuilder(INSTRUMENT_NAME)
                            .setExplicitBucketBoundariesAdvice(BUCKET_BOUNDARIES)
                            .build())
                    .bind(attributes)
                ::record
            : ((ExtendedLongHistogram)
                        meter
                            .histogramBuilder(INSTRUMENT_NAME)
                            .setExplicitBucketBoundariesAdvice(BUCKET_BOUNDARIES)
                            .ofLongs()
                            .build())
                    .bind(attributes)
                ::record;
      case GAUGE:
        return isDouble
            ? ((ExtendedDoubleGauge) meter.gaugeBuilder(INSTRUMENT_NAME).build()).bind(attributes)
                ::set
            : ((ExtendedLongGauge) meter.gaugeBuilder(INSTRUMENT_NAME).ofLongs().build())
                    .bind(attributes)
                ::set;
      case OBSERVABLE_COUNTER:
      case OBSERVABLE_UP_DOWN_COUNTER:
      case OBSERVABLE_GAUGE:
    }
    throw new IllegalArgumentException();
  }

  private interface Instrument {
    void record(long value, Attributes attributes);
  }

  @FunctionalInterface
  private interface BoundInstrument {
    void record(long value);
  }

  private static MetricData copy(MetricData m) {
    switch (m.getType()) {
      case LONG_GAUGE:
        return ImmutableMetricData.createLongGauge(
            m.getResource(),
            m.getInstrumentationScopeInfo(),
            m.getName(),
            m.getDescription(),
            m.getUnit(),
            ImmutableGaugeData.create(
                m.getLongGaugeData().getPoints().stream()
                    .map(p ->
                        ImmutableLongPointData.create(
                            p.getStartEpochNanos(),
                            p.getEpochNanos(),
                            p.getAttributes(),
                            p.getValue(),
                            p.getExemplars()))
                    .collect(toList())));
      case DOUBLE_GAUGE:
        return ImmutableMetricData.createDoubleGauge(
            m.getResource(),
            m.getInstrumentationScopeInfo(),
            m.getName(),
            m.getDescription(),
            m.getUnit(),
            ImmutableGaugeData.create(
                m.getDoubleGaugeData().getPoints().stream()
                    .map(p ->
                        ImmutableDoublePointData.create(
                            p.getStartEpochNanos(),
                            p.getEpochNanos(),
                            p.getAttributes(),
                            p.getValue(),
                            p.getExemplars()))
                    .collect(toList())));
      case LONG_SUM:
        return ImmutableMetricData.createLongSum(
            m.getResource(),
            m.getInstrumentationScopeInfo(),
            m.getName(),
            m.getDescription(),
            m.getUnit(),
            ImmutableSumData.create(
                m.getLongSumData().isMonotonic(),
                m.getLongSumData().getAggregationTemporality(),
                m.getLongSumData().getPoints().stream()
                    .map(p ->
                        ImmutableLongPointData.create(
                            p.getStartEpochNanos(),
                            p.getEpochNanos(),
                            p.getAttributes(),
                            p.getValue(),
                            p.getExemplars()))
                    .collect(toList())));
      case DOUBLE_SUM:
        return ImmutableMetricData.createDoubleSum(
            m.getResource(),
            m.getInstrumentationScopeInfo(),
            m.getName(),
            m.getDescription(),
            m.getUnit(),
            ImmutableSumData.create(
                m.getDoubleSumData().isMonotonic(),
                m.getDoubleSumData().getAggregationTemporality(),
                m.getDoubleSumData().getPoints().stream()
                    .map(p ->
                        ImmutableDoublePointData.create(
                            p.getStartEpochNanos(),
                            p.getEpochNanos(),
                            p.getAttributes(),
                            p.getValue(),
                            p.getExemplars()))
                    .collect(toList())));
      case HISTOGRAM:
        return ImmutableMetricData.createDoubleHistogram(
            m.getResource(),
            m.getInstrumentationScopeInfo(),
            m.getName(),
            m.getDescription(),
            m.getUnit(),
            ImmutableHistogramData.create(
                m.getHistogramData().getAggregationTemporality(),
                m.getHistogramData().getPoints().stream()
                    .map(p ->
                        ImmutableHistogramPointData.create(
                            p.getStartEpochNanos(),
                            p.getEpochNanos(),
                            p.getAttributes(),
                            p.getSum(),
                            p.hasMin(),
                            p.getMin(),
                            p.hasMax(),
                            p.getMax(),
                            p.getBoundaries(),
                            new ArrayList<>(p.getCounts()),
                            p.getExemplars()))
                    .collect(toList())));
      case EXPONENTIAL_HISTOGRAM:
        return ImmutableMetricData.createExponentialHistogram(
            m.getResource(),
            m.getInstrumentationScopeInfo(),
            m.getName(),
            m.getDescription(),
            m.getUnit(),
            ImmutableExponentialHistogramData.create(
                m.getExponentialHistogramData().getAggregationTemporality(),
                m.getExponentialHistogramData().getPoints().stream()
                    .map(p ->
                        ImmutableExponentialHistogramPointData.create(
                            p.getScale(),
                            p.getSum(),
                            p.getZeroCount(),
                            p.hasMin(),
                            p.getMin(),
                            p.hasMax(),
                            p.getMax(),
                            ExponentialHistogramBuckets.create(
                                p.getPositiveBuckets().getScale(),
                                p.getPositiveBuckets().getOffset(),
                                new ArrayList<>(p.getPositiveBuckets().getBucketCounts())),
                            ExponentialHistogramBuckets.create(
                                p.getNegativeBuckets().getScale(),
                                p.getNegativeBuckets().getOffset(),
                                new ArrayList<>(p.getNegativeBuckets().getBucketCounts())),
                            p.getStartEpochNanos(),
                            p.getEpochNanos(),
                            p.getAttributes(),
                            p.getExemplars()))
                    .collect(toList())));
      case SUMMARY:
    }
    throw new IllegalArgumentException();
  }

  /**
   * Reduce a list of metric data assumed to be uniform and for a single instrument to a single
   * point data. If cumulative, return the last point data. If delta, merge the data points.
   */
  private static PointData getReducedPointData(
      List<MetricData> metrics, boolean isCumulative, Attributes attributes) {
    metrics.forEach(metricData -> assertThat(metricData.getName()).isEqualTo(INSTRUMENT_NAME));
    MetricData first = metrics.get(0);
    switch (first.getType()) {
      case LONG_GAUGE:
        List<LongPointData> lgaugePoints =
            metrics.stream()
                .flatMap(m -> m.getLongGaugeData().getPoints().stream())
                .filter(p -> attributes.equals(p.getAttributes()))
                .collect(toList());
        return lgaugePoints.get(lgaugePoints.size() - 1);
      case DOUBLE_GAUGE:
        List<DoublePointData> dgaugePoints =
            metrics.stream()
                .flatMap(m -> m.getDoubleGaugeData().getPoints().stream())
                .filter(p -> attributes.equals(p.getAttributes()))
                .collect(toList());
        return dgaugePoints.get(dgaugePoints.size() - 1);
      case LONG_SUM:
        List<LongPointData> lsumPoints =
            metrics.stream()
                .flatMap(m -> m.getLongSumData().getPoints().stream())
                .filter(p -> attributes.equals(p.getAttributes()))
                .collect(toList());
        return isCumulative
            ? lsumPoints.get(lsumPoints.size() - 1)
            : lsumPoints.stream()
                .reduce(
                    ImmutableLongPointData.create(0, 0, empty(), 0),
                    (p1, p2) ->
                        ImmutableLongPointData.create(
                            0, 0, empty(), p1.getValue() + p2.getValue(), emptyList()));
      case DOUBLE_SUM:
        List<DoublePointData> dsumPoints =
            metrics.stream()
                .flatMap(m -> m.getDoubleSumData().getPoints().stream())
                .filter(p -> attributes.equals(p.getAttributes()))
                .collect(toList());
        return isCumulative
            ? dsumPoints.get(dsumPoints.size() - 1)
            : dsumPoints.stream()
                .reduce(
                    ImmutableDoublePointData.create(0, 0, empty(), 0),
                    (p1, p2) ->
                        ImmutableDoublePointData.create(
                            0, 0, empty(), p1.getValue() + p2.getValue(), emptyList()));
      case HISTOGRAM:
        List<HistogramPointData> histPoints =
            metrics.stream()
                .flatMap(m -> m.getHistogramData().getPoints().stream())
                .filter(p -> attributes.equals(p.getAttributes()))
                .collect(toList());
        return isCumulative
            ? histPoints.get(histPoints.size() - 1)
            : histPoints.stream()
                .reduce(
                    ImmutableHistogramPointData.create(
                        0,
                        0,
                        empty(),
                        0,
                        /* hasMin= */ true,
                        0,
                        /* hasMax= */ true,
                        0,
                        emptyList(),
                        singletonList(0L)),
                    (p1, p2) ->
                        ImmutableHistogramPointData.create(
                            0,
                            0,
                            empty(),
                            p1.getSum() + p2.getSum(),
                            p1.hasMin() || p2.hasMin(),
                            Math.min(p1.getMin(), p2.getMin()),
                            p2.hasMax() || p1.hasMax(),
                            Math.max(p1.getMax(), p2.getMax()),
                            p2.getBoundaries(),
                            mergeBuckets(p1.getCounts(), p2.getCounts())));
      case EXPONENTIAL_HISTOGRAM:
        List<ExponentialHistogramPointData> expoHistPoints =
            metrics.stream()
                .flatMap(m -> m.getExponentialHistogramData().getPoints().stream())
                .filter(p -> attributes.equals(p.getAttributes()))
                .collect(toList());
        return isCumulative
            ? expoHistPoints.get(expoHistPoints.size() - 1)
            : expoHistPoints.stream()
                .reduce(
                    // NOTE: we're only testing the correctness of sum, count, min, and max, so we
                    // skip the complexity of correctly merge which involves re-bucketing when the
                    // scale changes. The result is bucket counts with meaningless values, but
                    // correct aggregate counts.
                    ImmutableExponentialHistogramPointData.create(
                        0,
                        0,
                        0,
                        /* hasMin= */ true,
                        0,
                        /* hasMax= */ true,
                        0,
                        ExponentialHistogramBuckets.create(0, 0, emptyList()),
                        ExponentialHistogramBuckets.create(0, 0, emptyList()),
                        0,
                        0,
                        empty(),
                        emptyList()),
                    (p1, p2) ->
                        ImmutableExponentialHistogramPointData.create(
                            Math.min(p1.getScale(), p2.getScale()),
                            p1.getSum() + p2.getSum(),
                            p1.getZeroCount() + p2.getZeroCount(),
                            p1.hasMin() || p2.hasMin(),
                            Math.min(p1.getMin(), p2.getMin()),
                            p1.hasMax() || p2.hasMax(),
                            Math.max(p1.getMax(), p2.getMax()),
                            ExponentialHistogramBuckets.create(
                                0,
                                0,
                                mergeBuckets(
                                    p1.getPositiveBuckets().getBucketCounts(),
                                    p2.getPositiveBuckets().getBucketCounts())),
                            ExponentialHistogramBuckets.create(
                                0,
                                0,
                                mergeBuckets(
                                    p1.getNegativeBuckets().getBucketCounts(),
                                    p2.getNegativeBuckets().getBucketCounts())),
                            0,
                            0,
                            empty(),
                            emptyList()));
      case SUMMARY:
    }
    throw new IllegalArgumentException();
  }

  private static List<Long> mergeBuckets(List<Long> l1, List<Long> l2) {
    int size = Math.max(l1.size(), l2.size());
    List<Long> merged = new ArrayList<>(size);
    for (int i = 0; i < size; i++) {
      long mergedCount = 0;
      if (i < l1.size()) {
        mergedCount += l1.get(i);
      }
      if (i < l2.size()) {
        mergedCount += l2.get(i);
      }
      merged.add(mergedCount);
    }
    return merged;
  }

  @SuppressWarnings("ImmutableEnumChecker")
  private enum InstrumentTypeAndAggregation {
    COUNTER_SUM(COUNTER, Aggregation.sum()),
    UP_DOWN_COUNTER_SUM(UP_DOWN_COUNTER, Aggregation.sum()),
    GAUGE_LAST_VALUE(GAUGE, Aggregation.lastValue()),
    HISTOGRAM_EXPLICIT(HISTOGRAM, Aggregation.explicitBucketHistogram()),
    HISTOGRAM_BASE2_EXPONENTIAL(HISTOGRAM, Aggregation.base2ExponentialBucketHistogram());

    InstrumentTypeAndAggregation(InstrumentType instrumentType, Aggregation aggregation) {
      this.instrumentType = instrumentType;
      this.aggregation = aggregation;
    }

    private final InstrumentType instrumentType;
    private final Aggregation aggregation;
  }
}
