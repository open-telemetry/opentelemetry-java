/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.resources.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.google.common.util.concurrent.Uninterruptibles;
import io.github.netmikey.logunit.api.LogCapturer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.internal.testing.slf4j.SuppressLogger;
import io.opentelemetry.sdk.common.Clock;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.resources.ResourceBuilder;
import io.opentelemetry.sdk.testing.time.TestClock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Filter;
import java.util.logging.Logger;
import java.util.stream.Stream;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.event.Level;

class SdkResourceProviderTest {

  @RegisterExtension
  LogCapturer logs = LogCapturer.create().captureForType(SdkResourceProvider.class);

  private static final Resource RESOURCE_A =
      Resource.create(Attributes.of(AttributeKey.stringKey("a"), "1"));
  private static final Resource RESOURCE_B =
      Resource.create(Attributes.of(AttributeKey.stringKey("b"), "2"));

  @Test
  void create_wrapsResourceInConstantDetector() {
    SdkResourceProvider provider = SdkResourceProvider.create(RESOURCE_A);

    assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
  }

  @Test
  void create_nullResource_throws() {
    assertThatThrownBy(() -> SdkResourceProvider.create(null))
        .isInstanceOf(NullPointerException.class)
        .hasMessageContaining("resource");
  }

  @Test
  void builder_singleConstantResource() {
    SdkResourceProvider provider =
        SdkResourceProvider.builder().addConstantResource(RESOURCE_A).build();

    assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
  }

  @Test
  void builder_multipleConstantResources_mergedInOrder() {
    AttributeKey<String> sharedKey = AttributeKey.stringKey("shared");
    Resource first = RESOURCE_A.toBuilder().put(sharedKey, "first").build();
    Resource second = RESOURCE_B.toBuilder().put(sharedKey, "second").build();
    SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .addConstantResource(first)
            .addConstantResource(second)
            .build();

    assertThat(provider.getResource()).isEqualTo(first.merge(second));
    assertThat(provider.getResource().getAttribute(sharedKey)).isEqualTo("second");
  }

  @Test
  void builder_conflictingSchemaUrls_usesSequentialMergeSemantics() {
    Resource first = Resource.create(RESOURCE_A.getAttributes(), "https://example.com/schema/1");
    Resource second = Resource.create(RESOURCE_B.getAttributes(), "https://example.com/schema/2");
    Resource third = Resource.create(Attributes.empty(), "https://example.com/schema/3");
    SdkResourceProviderBuilder builder =
        SdkResourceProvider.builder().addConstantResource(first).addConstantResource(second);

    assertThat(builder.build().getResource().getSchemaUrl()).isNull();

    SdkResourceProvider provider = builder.addConstantResource(third).build();

    assertThat(provider.getResource()).isEqualTo(first.merge(second).merge(third));
    assertThat(provider.getResource().getSchemaUrl()).isEqualTo(third.getSchemaUrl());
  }

  @Test
  void builder_reuse_doesNotChangePreviousProvider() {
    SdkResourceProviderBuilder builder =
        SdkResourceProvider.builder().addConstantResource(RESOURCE_A);
    SdkResourceProvider first = builder.build();
    SdkResourceProvider second = builder.addConstantResource(RESOURCE_B).build();

    assertThat(first.getResource()).isEqualTo(RESOURCE_A);
    assertThat(second.getResource()).isEqualTo(RESOURCE_A.merge(RESOURCE_B));
  }

  @Test
  void builder_addConstantResource_named() {
    SdkResourceProvider provider =
        SdkResourceProvider.builder().addConstantResource(RESOURCE_A, "my-detector").build();

    assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
    assertThat(provider.toString()).contains("ConstantResourceDetector{name=my-detector");
  }

  @Test
  void builder_addConstantResource_nullName() {
    SdkResourceProvider provider =
        SdkResourceProvider.builder().addConstantResource(RESOURCE_A, null).build();

    assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
    assertThat(provider.toString()).contains("ConstantResourceDetector{name=null");
  }

  @Test
  void builder_addConstantResource_nullResource_throws() {
    assertThatThrownBy(() -> SdkResourceProvider.builder().addConstantResource(null))
        .isInstanceOf(NullPointerException.class)
        .hasMessageContaining("resource");
    assertThatThrownBy(() -> SdkResourceProvider.builder().addConstantResource(null, "name"))
        .isInstanceOf(NullPointerException.class)
        .hasMessageContaining("resource");
  }

  @Test
  void builder_build_withoutAddConstantResource_throws() {
    assertThatThrownBy(() -> SdkResourceProvider.builder().build())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("At least one Resource must be added via addConstantResource");
  }

  @Test
  void getResource_allDetectorsResolvedOnceAtCreation() {
    CountingDetector first = new CountingDetector(RESOURCE_A);
    CountingDetector second = new CountingDetector(RESOURCE_B);
    try (SdkResourceProvider provider =
        SdkResourceProvider.createFromDetectors(
            Arrays.asList(first, second), Clock.getDefault(), null)) {

      assertThat(first.invocations.get()).isEqualTo(1);
      assertThat(second.invocations.get()).isEqualTo(1);

      assertThat(provider.getResource()).isEqualTo(RESOURCE_A.merge(RESOURCE_B));
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A.merge(RESOURCE_B));

      assertThat(first.invocations.get()).isEqualTo(1);
      assertThat(second.invocations.get()).isEqualTo(1);
      assertThat(provider.shutdown().join(5, TimeUnit.SECONDS).isSuccess()).isTrue();
    }
  }

  @Test
  void builder_addDetector_namedAndUnnamed() {
    try (SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .addDetector(() -> RESOURCE_A, Duration.ofSeconds(10))
            .addDetector(() -> RESOURCE_B, Duration.ofSeconds(20), "dynamic-b")
            .build()) {

      assertThat(provider.getResource()).isEqualTo(RESOURCE_A.merge(RESOURCE_B));
      assertThat(provider.toString())
          .contains(
              "SupplierResourceDetector{name=null", "SupplierResourceDetector{name=dynamic-b");
    }
  }

  @ParameterizedTest
  @MethodSource("invalidDetectorArgs")
  void builder_addDetector_invalidArgs_throws(
      @Nullable Supplier<Resource> supplier,
      @Nullable Duration interval,
      Class<? extends Throwable> expectedType) {
    assertThatThrownBy(() -> SdkResourceProvider.builder().addDetector(supplier, interval))
        .isInstanceOf(expectedType);
    assertThatThrownBy(() -> SdkResourceProvider.builder().addDetector(supplier, interval, "name"))
        .isInstanceOf(expectedType);
  }

  private static Stream<Arguments> invalidDetectorArgs() {
    return Stream.of(
        Arguments.argumentSet(
            "null supplier", null, Duration.ofSeconds(10), NullPointerException.class),
        Arguments.argumentSet(
            "null interval",
            (Supplier<Resource>) () -> RESOURCE_A,
            null,
            NullPointerException.class),
        Arguments.argumentSet(
            "zero interval",
            (Supplier<Resource>) () -> RESOURCE_A,
            Duration.ZERO,
            IllegalArgumentException.class),
        Arguments.argumentSet(
            "negative interval",
            (Supplier<Resource>) () -> RESOURCE_A,
            Duration.ofSeconds(-1),
            IllegalArgumentException.class));
  }

  @ParameterizedTest
  @MethodSource("initialFailureSuppliers")
  void build_initialDetectorFailure_throws(
      Supplier<Resource> supplier, Class<? extends Throwable> expectedType) {
    SdkResourceProviderBuilder builder =
        SdkResourceProvider.builder().addDetector(supplier, Duration.ofSeconds(10), "broken");

    assertThatThrownBy(builder::build).isInstanceOf(expectedType);
  }

  private static Stream<Arguments> initialFailureSuppliers() {
    return Stream.of(
        Arguments.argumentSet(
            "returns null", (Supplier<Resource>) () -> null, NullPointerException.class),
        Arguments.argumentSet(
            "throws runtime exception",
            (Supplier<Resource>)
                () -> {
                  throw new IllegalStateException("boom");
                },
            IllegalStateException.class));
  }

  @Test
  void builder_reuse_withRefreshableDetector_isolatesInstances() {
    TestClock clock = TestClock.create();
    AtomicInteger valueA = new AtomicInteger(1);
    SdkResourceProviderBuilder builder =
        SdkResourceProvider.builder()
            .setClock(clock)
            .setRefreshExecutor(Runnable::run)
            .addDetector(
                () ->
                    Resource.create(
                        Attributes.of(AttributeKey.longKey("seq"), (long) valueA.get())),
                Duration.ofSeconds(10),
                "seq");

    try (SdkResourceProvider first = builder.build();
        SdkResourceProvider second = builder.addConstantResource(RESOURCE_B, "static-b").build()) {
      valueA.set(2);
      clock.advance(Duration.ofSeconds(10));

      assertThat(first.getResource())
          .isEqualTo(Resource.create(Attributes.of(AttributeKey.longKey("seq"), 1L)));
      assertThat(first.getResource())
          .isEqualTo(Resource.create(Attributes.of(AttributeKey.longKey("seq"), 2L)));

      assertThat(second.getResource())
          .isEqualTo(
              Resource.create(Attributes.of(AttributeKey.longKey("seq"), 1L)).merge(RESOURCE_B));
      assertThat(second.getResource())
          .isEqualTo(
              Resource.create(Attributes.of(AttributeKey.longKey("seq"), 2L)).merge(RESOURCE_B));
    }
  }

  @Test
  void getResource_cachesWithinTtlAndRefreshesOnExpiry() {
    TestClock clock = TestClock.create();
    AtomicInteger invocations = new AtomicInteger();
    AtomicReference<Resource> current = new AtomicReference<>(RESOURCE_A);

    try (SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(clock)
            .setRefreshExecutor(Runnable::run)
            .addDetector(
                () -> {
                  invocations.incrementAndGet();
                  return current.get();
                },
                Duration.ofSeconds(10),
                "dynamic")
            .build()) {

      assertThat(invocations.get()).isEqualTo(1);
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);

      current.set(RESOURCE_B);
      clock.advance(Duration.ofSeconds(9));
      clock.advance(Duration.ofNanos(999_999_999L));
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
      assertThat(invocations.get()).isEqualTo(1);

      clock.advance(Duration.ofNanos(1));
      // Triggering read returns stale value immediately and completes refresh on worker.
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
      assertThat(invocations.get()).isEqualTo(2);
      assertThat(provider.getResource()).isEqualTo(RESOURCE_B);
      assertThat(invocations.get()).isEqualTo(2);

      current.set(RESOURCE_A);
      assertThat(provider.getResource()).isEqualTo(RESOURCE_B);
      assertThat(invocations.get()).isEqualTo(2);

      clock.advance(Duration.ofSeconds(10));
      assertThat(provider.getResource()).isEqualTo(RESOURCE_B);
      assertThat(invocations.get()).isEqualTo(3);
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
      assertThat(invocations.get()).isEqualTo(3);
    }
  }

  @Test
  void getResource_multipleDetectorsWithDifferentTtls_reinvokesOnlyDue() {
    TestClock clock = TestClock.create();
    CountingDetector staticDetector = new CountingDetector(RESOURCE_A);
    AtomicInteger fastInvocations = new AtomicInteger();
    AtomicInteger slowInvocations = new AtomicInteger();
    AtomicReference<String> fastVal = new AtomicReference<>("fast-1");
    AtomicReference<String> slowVal = new AtomicReference<>("slow-1");

    try (SdkResourceProvider provider =
        SdkResourceProvider.createFromDetectors(
            Arrays.asList(
                staticDetector,
                new SupplierResourceDetector(
                    "fast",
                    () -> {
                      fastInvocations.incrementAndGet();
                      return Resource.create(
                          Attributes.of(AttributeKey.stringKey("fast"), fastVal.get()));
                    },
                    Duration.ofSeconds(10).toNanos()),
                new SupplierResourceDetector(
                    "slow",
                    () -> {
                      slowInvocations.incrementAndGet();
                      return Resource.create(
                          Attributes.of(AttributeKey.stringKey("slow"), slowVal.get()));
                    },
                    Duration.ofSeconds(30).toNanos())),
            clock,
            Runnable::run)) {

      assertThat(staticDetector.invocations.get()).isEqualTo(1);
      assertThat(fastInvocations.get()).isEqualTo(1);
      assertThat(slowInvocations.get()).isEqualTo(1);

      fastVal.set("fast-2");
      slowVal.set("slow-2");
      clock.advance(Duration.ofSeconds(10));
      assertThat(provider.getResource().getAttribute(AttributeKey.stringKey("fast")))
          .isEqualTo("fast-1");
      Resource at10s = provider.getResource();
      assertThat(at10s.getAttribute(AttributeKey.stringKey("fast"))).isEqualTo("fast-2");
      assertThat(at10s.getAttribute(AttributeKey.stringKey("slow"))).isEqualTo("slow-1");
      assertThat(fastInvocations.get()).isEqualTo(2);
      assertThat(slowInvocations.get()).isEqualTo(1);

      fastVal.set("fast-3");
      clock.advance(Duration.ofSeconds(10));
      assertThat(provider.getResource().getAttribute(AttributeKey.stringKey("fast")))
          .isEqualTo("fast-2");
      Resource at20s = provider.getResource();
      assertThat(at20s.getAttribute(AttributeKey.stringKey("fast"))).isEqualTo("fast-3");
      assertThat(at20s.getAttribute(AttributeKey.stringKey("slow"))).isEqualTo("slow-1");
      assertThat(fastInvocations.get()).isEqualTo(3);
      assertThat(slowInvocations.get()).isEqualTo(1);

      clock.advance(Duration.ofSeconds(10));
      assertThat(provider.getResource().getAttribute(AttributeKey.stringKey("slow")))
          .isEqualTo("slow-1");
      Resource at30s = provider.getResource();
      assertThat(at30s.getAttribute(AttributeKey.stringKey("fast"))).isEqualTo("fast-3");
      assertThat(at30s.getAttribute(AttributeKey.stringKey("slow"))).isEqualTo("slow-2");
      assertThat(fastInvocations.get()).isEqualTo(4);
      assertThat(slowInvocations.get()).isEqualTo(2);
      assertThat(staticDetector.invocations.get()).isEqualTo(1);
    }
  }

  @Test
  void getResource_unchangedRefresh_skipsReMergeAndPreservesInstance() {
    TestClock clock = TestClock.create();
    AtomicInteger invocations = new AtomicInteger();

    try (SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(clock)
            .setRefreshExecutor(Runnable::run)
            .addConstantResource(RESOURCE_A, "static")
            .addDetector(
                () -> {
                  invocations.incrementAndGet();
                  // Allocate a fresh equal instance on every call
                  return Resource.create(Attributes.of(AttributeKey.stringKey("b"), "2"));
                },
                Duration.ofSeconds(10),
                "dynamic")
            .build()) {

      Resource initial = provider.getResource();
      clock.advance(Duration.ofSeconds(10));
      Resource triggering = provider.getResource();
      Resource afterRefresh = provider.getResource();

      assertThat(invocations.get()).isEqualTo(2);
      assertThat(triggering).isSameAs(initial);
      assertThat(afterRefresh).isSameAs(initial);
    }
  }

  @Test
  @SuppressLogger(ResourceBuilder.class)
  void getResource_preservesLayerOrderAndEntitiesOnRefresh() {
    TestClock clock = TestClock.create();
    Entity hostBase =
        Entity.builder("host", Attributes.of(AttributeKey.stringKey("host.id"), "H1"))
            .setDescription(
                Attributes.of(
                    AttributeKey.stringKey("host.state"),
                    "init",
                    AttributeKey.stringKey("host.base"),
                    "keep"))
            .build();
    Entity hostInitial =
        Entity.builder("host", Attributes.of(AttributeKey.stringKey("host.id"), "H1"))
            .setDescription(
                Attributes.of(
                    AttributeKey.stringKey("host.state"),
                    "warm",
                    AttributeKey.stringKey("host.ephemeral"),
                    "tmp"))
            .build();
    Entity hostRefreshed =
        Entity.builder("host", Attributes.of(AttributeKey.stringKey("host.id"), "H1"))
            .setDescription(
                Attributes.of(
                    AttributeKey.stringKey("host.state"),
                    "ready",
                    AttributeKey.stringKey("host.tier"),
                    "canary"))
            .build();
    AtomicReference<Resource> dynamic =
        new AtomicReference<>(
            EntityUtil.createResource(Collections.singletonList(hostInitial)).toBuilder()
                .put("override.key", "from-detector")
                .build());

    try (SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(clock)
            .setRefreshExecutor(Runnable::run)
            .addConstantResource(
                EntityUtil.createResource(Collections.singletonList(hostBase)), "base-host")
            .addDetector(dynamic::get, Duration.ofSeconds(10), "dynamic-host")
            .addConstantResource(
                Resource.create(Attributes.of(AttributeKey.stringKey("override.key"), "from-cfg")),
                "cfg")
            .build()) {

      Resource first = provider.getResource();
      assertThat(first.getAttribute(AttributeKey.stringKey("host.id"))).isEqualTo("H1");
      assertThat(first.getAttribute(AttributeKey.stringKey("host.base"))).isEqualTo("keep");
      assertThat(first.getAttribute(AttributeKey.stringKey("host.state"))).isEqualTo("warm");
      assertThat(first.getAttribute(AttributeKey.stringKey("host.ephemeral"))).isEqualTo("tmp");
      assertThat(first.getAttribute(AttributeKey.stringKey("override.key"))).isEqualTo("from-cfg");

      dynamic.set(
          EntityUtil.createResource(Collections.singletonList(hostRefreshed)).toBuilder()
              .put("override.key", "from-detector-2")
              .build());
      clock.advance(Duration.ofSeconds(10));

      assertThat(provider.getResource()).isSameAs(first);
      Resource second = provider.getResource();
      assertThat(second.getAttribute(AttributeKey.stringKey("host.id"))).isEqualTo("H1");
      assertThat(second.getAttribute(AttributeKey.stringKey("host.base"))).isEqualTo("keep");
      assertThat(second.getAttribute(AttributeKey.stringKey("host.state"))).isEqualTo("ready");
      assertThat(second.getAttribute(AttributeKey.stringKey("host.ephemeral"))).isNull();
      assertThat(second.getAttribute(AttributeKey.stringKey("host.tier"))).isEqualTo("canary");
      assertThat(second.getAttribute(AttributeKey.stringKey("override.key"))).isEqualTo("from-cfg");
    }
  }

  @Test
  void getResource_leadingStaticPrefix_mergedOnceAndPreservedOnRefresh() {
    TestClock clock = TestClock.create();
    CountingDetector staticFirst =
        new CountingDetector(
            Resource.create(Attributes.of(AttributeKey.stringKey("shared"), "from-first")));
    CountingDetector staticSecond =
        new CountingDetector(
            Resource.create(Attributes.of(AttributeKey.stringKey("shared"), "from-second")));
    AtomicReference<String> dynamicVal = new AtomicReference<>("v1");

    try (SdkResourceProvider provider =
        SdkResourceProvider.createFromDetectors(
            Arrays.asList(
                staticFirst,
                staticSecond,
                new SupplierResourceDetector(
                    "dynamic",
                    () ->
                        Resource.create(
                            Attributes.of(AttributeKey.stringKey("dyn"), dynamicVal.get())),
                    Duration.ofSeconds(10).toNanos()),
                new ConstantResourceDetector(
                    "trailing",
                    Resource.create(Attributes.of(AttributeKey.stringKey("shared"), "from-tail")))),
            clock,
            Runnable::run)) {

      assertThat(staticFirst.invocations.get()).isEqualTo(1);
      assertThat(staticSecond.invocations.get()).isEqualTo(1);
      assertThat(provider.getResource().getAttribute(AttributeKey.stringKey("shared")))
          .isEqualTo("from-tail");
      assertThat(provider.getResource().getAttribute(AttributeKey.stringKey("dyn")))
          .isEqualTo("v1");

      dynamicVal.set("v2");
      clock.advance(Duration.ofSeconds(10));
      assertThat(provider.getResource().getAttribute(AttributeKey.stringKey("dyn")))
          .isEqualTo("v1");
      Resource refreshed = provider.getResource();
      assertThat(refreshed.getAttribute(AttributeKey.stringKey("shared"))).isEqualTo("from-tail");
      assertThat(refreshed.getAttribute(AttributeKey.stringKey("dyn"))).isEqualTo("v2");
      assertThat(staticFirst.invocations.get()).isEqualTo(1);
      assertThat(staticSecond.invocations.get()).isEqualTo(1);
    }
  }

  @Test
  void getResource_downstreamStaticOverrideMasking_preservesInstance() {
    TestClock clock = TestClock.create();
    AtomicReference<String> overriddenVal = new AtomicReference<>("dynamic-1");

    try (SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(clock)
            .setRefreshExecutor(Runnable::run)
            .addDetector(
                () ->
                    Resource.create(
                        Attributes.of(AttributeKey.stringKey("k"), overriddenVal.get())),
                Duration.ofSeconds(10),
                "dynamic")
            .addConstantResource(
                Resource.create(Attributes.of(AttributeKey.stringKey("k"), "constant")), "override")
            .build()) {

      Resource initial = provider.getResource();
      overriddenVal.set("dynamic-2");
      clock.advance(Duration.ofSeconds(10));
      assertThat(provider.getResource()).isSameAs(initial);
      Resource afterRefresh = provider.getResource();

      assertThat(afterRefresh).isSameAs(initial);
    }
  }

  @Test
  @SuppressLogger(SdkResourceProvider.class)
  void getResource_nonFatalSlotFailure_commitsHealthySiblingSlot() {
    TestClock clock = TestClock.create();
    AtomicReference<String> firstVal = new AtomicReference<>("v1");
    AtomicReference<Supplier<Resource>> secondSupplier = new AtomicReference<>(() -> RESOURCE_B);

    try (SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(clock)
            .setRefreshExecutor(Runnable::run)
            .addDetector(
                () -> Resource.create(Attributes.of(AttributeKey.stringKey("a"), firstVal.get())),
                Duration.ofSeconds(10),
                "first")
            .addDetector(() -> secondSupplier.get().get(), Duration.ofSeconds(10), "second")
            .build()) {

      firstVal.set("v2");
      secondSupplier.set(() -> {
        throw new AssertionError("non-fatal");
      });
      clock.advance(Duration.ofSeconds(10));

      assertThat(provider.getResource().getAttribute(AttributeKey.stringKey("a"))).isEqualTo("v1");
      Resource updated = provider.getResource();
      assertThat(updated.getAttribute(AttributeKey.stringKey("a"))).isEqualTo("v2");
      assertThat(updated.getAttribute(AttributeKey.stringKey("b"))).isEqualTo("2");
    }
  }

  @ParameterizedTest
  @MethodSource("fatalErrors")
  @SuppressLogger(SdkResourceProvider.class)
  void getResource_fatalErrorOnWorker_propagatesLogsHaltsRefreshesAndCompletesShutdown(
      Supplier<Error> fatalErrorFactory, Class<? extends Throwable> expectedType) throws Exception {
    TestClock clock = TestClock.create();
    AtomicInteger invocations = new AtomicInteger();
    AtomicReference<String> firstVal = new AtomicReference<>("v1");
    AtomicReference<Supplier<Resource>> secondSupplier = new AtomicReference<>(() -> RESOURCE_B);
    AtomicReference<Thread> workerThread = new AtomicReference<>();
    AtomicReference<Throwable> caughtFatal = new AtomicReference<>();
    CountDownLatch fatalUncaught = new CountDownLatch(1);
    try (SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(clock)
            .addDetector(
                () -> Resource.create(Attributes.of(AttributeKey.stringKey("a"), firstVal.get())),
                Duration.ofSeconds(10),
                "first")
            .addDetector(
                () -> {
                  if (invocations.incrementAndGet() > 1) {
                    Thread worker = Thread.currentThread();
                    workerThread.set(worker);
                    worker.setUncaughtExceptionHandler((thread, throwable) -> {
                      caughtFatal.set(throwable);
                      fatalUncaught.countDown();
                    });
                  }
                  return secondSupplier.get().get();
                },
                Duration.ofSeconds(10),
                "second")
            .build()) {

      Resource initial = provider.getResource();
      assertThat(initial.getAttribute(AttributeKey.stringKey("a"))).isEqualTo("v1");
      assertThat(invocations.get()).isEqualTo(1);

      Error expectedFatal = fatalErrorFactory.get();
      firstVal.set("v2");
      secondSupplier.set(() -> {
        throw expectedFatal;
      });
      clock.advance(Duration.ofSeconds(10));

      assertThat(provider.getResource()).isSameAs(initial);
      assertThat(fatalUncaught.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(caughtFatal.get()).isSameAs(expectedFatal).isInstanceOf(expectedType);
      await().until(() -> !workerThread.get().isAlive());
      assertThat(logs.getEvents())
          .anySatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getMessage())
                .contains("Fatal error refreshing ResourceDetectors; halting refreshes.");
          });

      // Fatal worker termination must halt subsequent refresh scheduling rather than respawning,
      // while safely serving the cached resource and completing shutdown cleanly.
      secondSupplier.set(() -> RESOURCE_B);
      clock.advance(Duration.ofSeconds(10));
      assertThat(provider.getResource()).isSameAs(initial);
      assertThat(invocations.get()).isEqualTo(2);
      assertThat(provider.shutdown().join(5, TimeUnit.SECONDS).isSuccess()).isTrue();
    }
  }

  private static Stream<Arguments> fatalErrors() {
    return Stream.of(
        Arguments.argumentSet(
            "LinkageError",
            (Supplier<Error>) () -> new LinkageError("missing optional linkage"),
            LinkageError.class),
        Arguments.argumentSet(
            "VirtualMachineError",
            (Supplier<Error>) () -> new VirtualMachineError("fatal") {},
            VirtualMachineError.class),
        Arguments.argumentSet(
            "ThreadDeath", (Supplier<Error>) ThreadDeath::new, ThreadDeath.class));
  }

  @Test
  @SuppressLogger(SdkResourceProvider.class)
  void getResource_nonFatalErrorEscapingRefreshSlots_appliesCooldownAndRecovers() {
    AtomicLong nanoTime = new AtomicLong(0);
    AtomicBoolean armWorkerClockFailure = new AtomicBoolean(true);
    AtomicBoolean failNextNanoTime = new AtomicBoolean(false);
    Clock flakyClock =
        new Clock() {
          @Override
          public long now() {
            return nanoTime.get();
          }

          @Override
          public long nanoTime() {
            if (failNextNanoTime.compareAndSet(true, false)) {
              throw new IllegalStateException("clock failure inside refreshSlots");
            }
            return nanoTime.get();
          }
        };
    AtomicInteger invocations = new AtomicInteger();
    AtomicReference<Resource> current = new AtomicReference<>(RESOURCE_A);

    try (SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(flakyClock)
            .setRefreshExecutor(task -> {
              if (armWorkerClockFailure.compareAndSet(true, false)) {
                failNextNanoTime.set(true);
              }
              task.run();
            })
            .addDetector(
                () -> {
                  invocations.incrementAndGet();
                  return current.get();
                },
                Duration.ofSeconds(10),
                "recoverable")
            .build()) {

      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
      assertThat(invocations.get()).isEqualTo(1);

      // TTL expires: refreshSlots() fails with a non-fatal exception, logs, and schedules a 10s
      // cooldown without halting future refreshes.
      current.set(RESOURCE_B);
      nanoTime.addAndGet(Duration.ofSeconds(10).toNanos());
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
      assertThat(invocations.get()).isEqualTo(1);
      assertThat(logs.getEvents())
          .anySatisfy(event ->
              assertThat(event.getMessage())
                  .contains("Unexpected failure refreshing ResourceDetectors."));

      // Within cooldown window (t=15s): no retry occurs.
      nanoTime.addAndGet(Duration.ofSeconds(5).toNanos());
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
      assertThat(invocations.get()).isEqualTo(1);

      // Once cooldown elapses (t=20s): next refresh runs and updates the cached resource.
      nanoTime.addAndGet(Duration.ofSeconds(5).toNanos());
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
      assertThat(invocations.get()).isEqualTo(2);
      assertThat(provider.getResource()).isEqualTo(RESOURCE_B);
    }
  }

  @Test
  @SuppressLogger(SdkResourceProvider.class)
  void getResource_nonFatalErrorEscapingRefreshSlots_updatesPerSlotCooldownIndependently() {
    AtomicLong nanoTime = new AtomicLong(0);
    AtomicBoolean armWorkerClockFailure = new AtomicBoolean(true);
    AtomicBoolean failNextNanoTime = new AtomicBoolean(false);
    Clock flakyClock =
        new Clock() {
          @Override
          public long now() {
            return nanoTime.get();
          }

          @Override
          public long nanoTime() {
            if (failNextNanoTime.compareAndSet(true, false)) {
              throw new IllegalStateException("clock failure inside refreshSlots");
            }
            return nanoTime.get();
          }
        };
    AtomicInteger fastInvocations = new AtomicInteger();
    AtomicInteger slowInvocations = new AtomicInteger();
    AtomicReference<String> fastVal = new AtomicReference<>("fast-1");
    AtomicReference<String> slowVal = new AtomicReference<>("slow-1");

    try (SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(flakyClock)
            .setRefreshExecutor(task -> {
              if (armWorkerClockFailure.compareAndSet(true, false)) {
                failNextNanoTime.set(true);
              }
              task.run();
            })
            .addDetector(
                () -> {
                  fastInvocations.incrementAndGet();
                  return Resource.create(
                      Attributes.of(AttributeKey.stringKey("fast"), fastVal.get()));
                },
                Duration.ofSeconds(10),
                "fast")
            .addDetector(
                () -> {
                  slowInvocations.incrementAndGet();
                  return Resource.create(
                      Attributes.of(AttributeKey.stringKey("slow"), slowVal.get()));
                },
                Duration.ofMinutes(60),
                "slow")
            .build()) {

      // Advance to t=60m so both the 10s fast detector and 60m slow detector are due.
      fastVal.set("fast-2");
      slowVal.set("slow-2");
      nanoTime.addAndGet(Duration.ofMinutes(60).toNanos());
      assertThat(provider.getResource().getAttribute(AttributeKey.stringKey("fast")))
          .isEqualTo("fast-1");
      assertThat(fastInvocations.get()).isEqualTo(1);
      assertThat(slowInvocations.get()).isEqualTo(1);

      // Snapshot cooldown is min(10s, 60m) = 10s, and slow slot deadline is pushed to +60m.
      nanoTime.addAndGet(Duration.ofSeconds(5).toNanos());
      assertThat(provider.getResource().getAttribute(AttributeKey.stringKey("fast")))
          .isEqualTo("fast-1");
      assertThat(fastInvocations.get()).isEqualTo(1);
      assertThat(slowInvocations.get()).isEqualTo(1);

      // At t=60m+10s only the 10s fast detector runs; the 60m slow detector remains in cooldown.
      nanoTime.addAndGet(Duration.ofSeconds(5).toNanos());
      assertThat(provider.getResource().getAttribute(AttributeKey.stringKey("fast")))
          .isEqualTo("fast-1");
      Resource afterFastCooldown = provider.getResource();
      assertThat(afterFastCooldown.getAttribute(AttributeKey.stringKey("fast")))
          .isEqualTo("fast-2");
      assertThat(afterFastCooldown.getAttribute(AttributeKey.stringKey("slow")))
          .isEqualTo("slow-1");
      assertThat(fastInvocations.get()).isEqualTo(2);
      assertThat(slowInvocations.get()).isEqualTo(1);

      // At t=120m the 60m slow detector cooldown expires and refreshes.
      nanoTime.addAndGet(Duration.ofMinutes(59).plusSeconds(50).toNanos());
      assertThat(provider.getResource().getAttribute(AttributeKey.stringKey("slow")))
          .isEqualTo("slow-1");
      Resource afterSlowCooldown = provider.getResource();
      assertThat(afterSlowCooldown.getAttribute(AttributeKey.stringKey("slow")))
          .isEqualTo("slow-2");
      assertThat(slowInvocations.get()).isEqualTo(2);
    }
  }

  @ParameterizedTest
  @MethodSource("runtimeFailureModes")
  @SuppressLogger(SdkResourceProvider.class)
  void getResource_runtimeFailurePreservesPreviousResource(Supplier<Resource> failingSupplier) {
    TestClock clock = TestClock.create();
    AtomicReference<Supplier<Resource>> current = new AtomicReference<>(() -> RESOURCE_A);
    try (SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(clock)
            .setRefreshExecutor(Runnable::run)
            .addDetector(() -> current.get().get(), Duration.ofSeconds(10), "flaky")
            .build()) {

      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);

      current.set(failingSupplier);
      clock.advance(Duration.ofSeconds(10));
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
      assertThat(logs.getEvents())
          .anySatisfy(event -> assertThat(event.getMessage()).contains("ResourceDetector [flaky]"));

      // Cooldown prevents hot-looping retries before the next TTL window even if recovery is ready
      current.set(() -> RESOURCE_B);
      clock.advance(Duration.ofSeconds(5));
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);

      // Recovers cleanly once the next TTL window expires (stale on trigger, updated next read)
      clock.advance(Duration.ofSeconds(5));
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
      assertThat(provider.getResource()).isEqualTo(RESOURCE_B);
    }
  }

  private static Stream<Arguments> runtimeFailureModes() {
    return Stream.of(
        Arguments.argumentSet(
            "throws runtime exception",
            (Supplier<Resource>)
                () -> {
                  throw new IllegalStateException("temporary failure");
                }),
        Arguments.argumentSet(
            "throws non-fatal error",
            (Supplier<Resource>)
                () -> {
                  throw new AssertionError("non-fatal error");
                }),
        Arguments.argumentSet("returns null", (Supplier<Resource>) () -> null));
  }

  @Test
  void getResource_concurrentRefresh_nonBlockingSingleFlightOnWorker() throws Exception {
    TestClock clock = TestClock.create();
    AtomicInteger invocations = new AtomicInteger();
    CountDownLatch refreshStarted = new CountDownLatch(1);
    CountDownLatch allowRefreshFinish = new CountDownLatch(1);
    AtomicReference<Thread> workerThread = new AtomicReference<>();

    try (SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(clock)
            .addDetector(
                () -> {
                  int call = invocations.incrementAndGet();
                  if (call == 1) {
                    return RESOURCE_A;
                  }
                  workerThread.set(Thread.currentThread());
                  refreshStarted.countDown();
                  try {
                    if (!allowRefreshFinish.await(10, TimeUnit.SECONDS)) {
                      throw new IllegalStateException("timed out waiting for test latch");
                    }
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                  }
                  return RESOURCE_B;
                },
                Duration.ofSeconds(10),
                "blocking")
            .build()) {

      clock.advance(Duration.ofSeconds(10));
      // Triggering read must return immediately with stale resource while background worker runs.
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
      assertThat(refreshStarted.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(workerThread.get()).isNotSameAs(Thread.currentThread());
      assertThat(workerThread.get().isDaemon()).isTrue();
      assertThat(workerThread.get().getName()).startsWith("SdkResourceProvider");

      // Concurrent reads must return the stale resource immediately without launching a second
      // task.
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
      assertThat(invocations.get()).isEqualTo(2);

      allowRefreshFinish.countDown();
      await().untilAsserted(() -> assertThat(provider.getResource()).isEqualTo(RESOURCE_B));
      assertThat(invocations.get()).isEqualTo(2);
    }
  }

  @Test
  void refreshAndShutdownDoNotInheritRequestState() throws Exception {
    TestClock clock = TestClock.create();
    InheritableThreadLocal<String> request =
        new InheritableThreadLocal<String>() {
          @Override
          protected String childValue(String parentValue) {
            throw new IllegalStateException("request state cannot be inherited");
          }
        };
    AtomicInteger calls = new AtomicInteger();
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch finish = new CountDownLatch(1);
    try (SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(clock)
            .addDetector(
                () -> {
                  if (calls.incrementAndGet() > 1) {
                    started.countDown();
                    Uninterruptibles.awaitUninterruptibly(finish);
                  }
                  return RESOURCE_A;
                },
                Duration.ofSeconds(1))
            .build()) {
      clock.advance(Duration.ofSeconds(1));
      CompletableResultCode result;
      request.set("request");
      try {
        provider.getResource();
        boolean running = started.await(5, TimeUnit.SECONDS);
        result = provider.shutdown();
        assertThat(running).isTrue();
        assertThat(result.isDone()).isFalse();
      } finally {
        request.remove();
        finish.countDown();
      }
      assertThat(result.join(5, TimeUnit.SECONDS).isSuccess()).isTrue();
    }
  }

  @Test
  void legacyThreadFactoryCapturesSetupContextAndStartsLazily() throws Exception {
    InheritableThreadLocal<String> context = new InheritableThreadLocal<>();
    AtomicReference<String> observed = new AtomicReference<>();
    try {
      context.set("setup");
      ThreadFactory factory = ResourceProviderThreadFactory.createLegacy("test");
      context.set("request");
      Thread worker = factory.newThread(() -> observed.set(context.get()));
      assertThat(worker.getState()).isEqualTo(Thread.State.NEW);
      worker.start();
      worker.join(5000);
      assertThat(observed.get()).isEqualTo("setup");
    } finally {
      context.remove();
    }
  }

  @Test
  void shutdown_cancelsInFlightRefreshQuietlyAndIsIdempotent() throws Exception {
    TestClock clock = TestClock.create();
    AtomicInteger invocations = new AtomicInteger();
    CountDownLatch refreshStarted = new CountDownLatch(1);
    CountDownLatch releaseWait = new CountDownLatch(1);
    AtomicBoolean interrupted = new AtomicBoolean();

    SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(clock)
            .addDetector(
                () -> {
                  int call = invocations.incrementAndGet();
                  if (call == 1) {
                    return RESOURCE_A;
                  }
                  refreshStarted.countDown();
                  try {
                    releaseWait.await(10, TimeUnit.SECONDS);
                  } catch (InterruptedException e) {
                    interrupted.set(true);
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                  }
                  return RESOURCE_B;
                },
                Duration.ofSeconds(10),
                "slow")
            .build();

    clock.advance(Duration.ofSeconds(10));
    assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
    assertThat(refreshStarted.await(5, TimeUnit.SECONDS)).isTrue();

    assertThat(provider.shutdown().join(5, TimeUnit.SECONDS).isSuccess()).isTrue();
    assertThat(interrupted.get()).isTrue();
    assertThat(provider.shutdown().join(5, TimeUnit.SECONDS).isSuccess()).isTrue();

    clock.advance(Duration.ofSeconds(20));
    assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
    assertThat(invocations.get()).isEqualTo(2);
    assertThat(logs.getEvents())
        .noneSatisfy(event -> assertThat(event.getLevel()).isEqualTo(Level.WARN));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @SuppressLogger(SdkResourceProvider.class)
  void shutdown_hungNonInterruptibleRefresh_completesFailedWithinBoundedWait(boolean logThrows)
      throws Exception {
    TestClock clock = TestClock.create();
    AtomicInteger invocations = new AtomicInteger();
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch releaseHungWorker = new CountDownLatch(1);

    SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(clock)
            .addDetector(
                () -> {
                  if (invocations.incrementAndGet() > 1) {
                    started.countDown();
                    boolean interrupted = false;
                    try {
                      while (true) {
                        try {
                          if (releaseHungWorker.await(15, TimeUnit.SECONDS)) {
                            break;
                          }
                        } catch (InterruptedException e) {
                          interrupted = true;
                        }
                      }
                    } finally {
                      if (interrupted) {
                        Thread.currentThread().interrupt();
                      }
                    }
                  }
                  return RESOURCE_A;
                },
                Duration.ofSeconds(10),
                "hung")
            .build();

    Logger logger = Logger.getLogger(SdkResourceProvider.class.getName());
    Filter previous = logger.getFilter();
    AtomicBoolean logAttempted = new AtomicBoolean();
    try {
      if (logThrows) {
        logger.setFilter(record -> {
          logAttempted.set(true);
          throw new IllegalStateException("filter failed");
        });
      }
      clock.advance(Duration.ofSeconds(10));
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
      assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

      CompletableResultCode shutdown = provider.shutdown();
      assertThat(shutdown.join(9, TimeUnit.SECONDS).isDone()).isTrue();
      assertThat(shutdown.isSuccess()).isFalse();
      if (logThrows) {
        await().untilTrue(logAttempted);
      } else {
        await()
            .untilAsserted(() ->
                assertThat(logs.getEvents())
                    .anySatisfy(event ->
                        assertThat(event.getMessage())
                            .contains("Resource refresh worker did not terminate within")));
      }
    } finally {
      logger.setFilter(previous);
      releaseHungWorker.countDown();
    }
  }

  @Test
  void shutdown_completionCallbackCanWaitForConcurrentShutdown() throws Exception {
    TestClock clock = TestClock.create();
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch finish = new CountDownLatch(1);
    CountDownLatch secondShutdown = new CountDownLatch(1);
    CompletableResultCode callback = new CompletableResultCode();
    AtomicInteger calls = new AtomicInteger();
    try (SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(clock)
            .addDetector(
                () -> {
                  if (calls.incrementAndGet() > 1) {
                    started.countDown();
                    if (!Uninterruptibles.awaitUninterruptibly(finish, 10, TimeUnit.SECONDS)) {
                      callback.fail();
                    }
                  }
                  return RESOURCE_A;
                },
                Duration.ofSeconds(10))
            .build()) {
      clock.advance(Duration.ofSeconds(10));
      provider.getResource();
      assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

      CompletableResultCode result = provider.shutdown();
      result.whenComplete(() -> {
        new Thread(
                () -> {
                  if (provider.shutdown() == result) {
                    secondShutdown.countDown();
                  }
                })
            .start();
        if (Uninterruptibles.awaitUninterruptibly(secondShutdown, 5, TimeUnit.SECONDS)) {
          callback.succeed();
        } else {
          callback.fail();
        }
      });
      finish.countDown();
      assertThat(callback.join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
      assertThat(result.isSuccess()).isTrue();
    } finally {
      finish.countDown();
    }
  }

  @ParameterizedTest
  @MethodSource("schedulingFailures")
  @SuppressLogger(SdkResourceProvider.class)
  void getResource_schedulingFailureServesCachedValueAndRetriesAfterCooldown(
      RuntimeException failure) {
    TestClock clock = TestClock.create();
    AtomicInteger execCalls = new AtomicInteger();
    AtomicReference<Resource> value = new AtomicReference<>(RESOURCE_A);
    Executor flakyExecutor =
        task -> {
          if (execCalls.incrementAndGet() == 1) {
            throw failure;
          }
          task.run();
        };

    try (SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(clock)
            .setRefreshExecutor(flakyExecutor)
            .addDetector(value::get, Duration.ofSeconds(10))
            .build()) {
      value.set(RESOURCE_B);
      clock.advance(Duration.ofSeconds(10));
      assertThat(provider.getResource()).isSameAs(RESOURCE_A);
      logs.assertContains("Failed to schedule async resource refresh.");
      assertThat(provider.getResource()).isSameAs(RESOURCE_A);
      assertThat(execCalls.get()).isOne();

      clock.advance(Duration.ofSeconds(10));
      assertThat(provider.getResource()).isSameAs(RESOURCE_A);
      assertThat(provider.getResource()).isSameAs(RESOURCE_B);
      assertThat(execCalls.get()).isEqualTo(2);
    }
  }

  private static Stream<RuntimeException> schedulingFailures() {
    return Stream.of(
        new RejectedExecutionException("busy"),
        new IllegalStateException("worker creation failed"));
  }

  @Test
  void getResource_failedSchedulingAndLoggingStillUseCooldown() {
    TestClock clock = TestClock.create();
    AtomicInteger attempts = new AtomicInteger();
    Logger logger = Logger.getLogger(SdkResourceProvider.class.getName());
    Filter previous = logger.getFilter();
    try (SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(clock)
            .setRefreshExecutor(task -> {
              attempts.incrementAndGet();
              throw new RejectedExecutionException("busy");
            })
            .addDetector(() -> RESOURCE_A, Duration.ofSeconds(1))
            .build()) {
      logger.setFilter(record -> {
        throw new IllegalArgumentException("filter failed");
      });
      clock.advance(Duration.ofSeconds(1));
      assertThat(provider.getResource()).isSameAs(RESOURCE_A);
      assertThat(provider.getResource()).isSameAs(RESOURCE_A);
      assertThat(attempts.get()).isOne();
      clock.advance(Duration.ofSeconds(1));
      assertThat(provider.getResource()).isSameAs(RESOURCE_A);
      assertThat(attempts.get()).isEqualTo(2);
    } finally {
      logger.setFilter(previous);
    }
  }

  @Test
  void getResource_executorRejectedDuringShutdown() {
    TestClock raceClock = TestClock.create();
    AtomicReference<SdkResourceProvider> providerRef = new AtomicReference<>();
    SdkResourceProvider racingProvider =
        SdkResourceProvider.builder()
            .setClock(raceClock)
            .setRefreshExecutor(task -> {
              providerRef.get().shutdown();
              throw new RejectedExecutionException("shutting down");
            })
            .addDetector(() -> RESOURCE_A, Duration.ofSeconds(10), "race")
            .build();
    providerRef.set(racingProvider);
    raceClock.advance(Duration.ofSeconds(10));

    assertThat(racingProvider.getResource()).isEqualTo(RESOURCE_A);
    assertThat(racingProvider.shutdown().join(5, TimeUnit.SECONDS).isSuccess()).isTrue();
  }

  @Test
  void getResource_nanoTimeWrapAround_refreshesAcrossOverflow() {
    AtomicLong nanoTime = new AtomicLong(Long.MAX_VALUE - Duration.ofSeconds(5).toNanos());
    Clock wrappingClock =
        new Clock() {
          @Override
          public long now() {
            return nanoTime.get();
          }

          @Override
          public long nanoTime() {
            return nanoTime.get();
          }
        };
    AtomicReference<Resource> current = new AtomicReference<>(RESOURCE_A);

    try (SdkResourceProvider provider =
        SdkResourceProvider.builder()
            .setClock(wrappingClock)
            .setRefreshExecutor(Runnable::run)
            .addDetector(current::get, Duration.ofSeconds(10), "wrapping")
            .build()) {

      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);

      current.set(RESOURCE_B);
      nanoTime.addAndGet(Duration.ofSeconds(6).toNanos()); // Wraps past Long.MAX_VALUE
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);

      nanoTime.addAndGet(Duration.ofSeconds(4).toNanos());
      assertThat(provider.getResource()).isEqualTo(RESOURCE_A);
      assertThat(provider.getResource()).isEqualTo(RESOURCE_B);
    }
  }

  private static final class CountingDetector implements ResourceDetector {
    final AtomicInteger invocations = new AtomicInteger();
    private final Resource resource;

    CountingDetector(Resource resource) {
      this.resource = resource;
    }

    @Override
    public String getName() {
      return "counting";
    }

    @Override
    public Resource getResource() {
      invocations.incrementAndGet();
      return resource;
    }
  }
}
