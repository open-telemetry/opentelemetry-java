/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.type;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.netmikey.logunit.api.LogCapturer;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.context.propagation.TextMapPropagator;
import io.opentelemetry.internal.testing.slf4j.SuppressLogger;
import io.opentelemetry.sdk.common.Clock;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.SdkLoggerProviderBuilder;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import io.opentelemetry.sdk.logs.export.SimpleLogRecordProcessor;
import io.opentelemetry.sdk.logs.internal.SdkLoggerProviderUtil;
import io.opentelemetry.sdk.metrics.Aggregation;
import io.opentelemetry.sdk.metrics.InstrumentSelector;
import io.opentelemetry.sdk.metrics.InstrumentType;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.SdkMeterProviderBuilder;
import io.opentelemetry.sdk.metrics.View;
import io.opentelemetry.sdk.metrics.export.MetricExporter;
import io.opentelemetry.sdk.metrics.export.PeriodicMetricReader;
import io.opentelemetry.sdk.metrics.internal.SdkMeterProviderUtil;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.resources.internal.SdkResourceProvider;
import io.opentelemetry.sdk.trace.IdGenerator;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SdkTracerProviderBuilder;
import io.opentelemetry.sdk.trace.SpanLimits;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.trace.internal.SdkTracerProviderUtil;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Filter;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OpenTelemetrySdkTest {

  @RegisterExtension
  LogCapturer logCapturer = LogCapturer.create().captureForLogger(OpenTelemetrySdk.class.getName());

  @Mock private MetricExporter metricExporter;
  @Mock private SdkTracerProvider tracerProvider;
  @Mock private SdkMeterProvider meterProvider;
  @Mock private SdkLoggerProvider loggerProvider;
  @Mock private ContextPropagators propagators;

  @AfterEach
  void tearDown() {
    GlobalOpenTelemetry.resetForTest();
  }

  @Test
  void buildAndRegisterGlobal() {
    OpenTelemetrySdk sdk =
        OpenTelemetrySdk.builder().setPropagators(propagators).buildAndRegisterGlobal();
    assertThat(GlobalOpenTelemetry.get()).extracting("delegate").isSameAs(sdk);
    assertThat(sdk.getTracerProvider().get(""))
        .isSameAs(GlobalOpenTelemetry.getTracerProvider().get(""))
        .isSameAs(GlobalOpenTelemetry.get().getTracer(""));
    assertThat(sdk.getMeterProvider().get(""))
        .isSameAs(GlobalOpenTelemetry.get().getMeterProvider().get(""))
        .isSameAs(GlobalOpenTelemetry.get().getMeter(""));

    assertThat(GlobalOpenTelemetry.getPropagators())
        .isSameAs(GlobalOpenTelemetry.get().getPropagators())
        .isSameAs(sdk.getPropagators())
        .isSameAs(propagators);
  }

  @Test
  void buildAndRegisterGlobal_castingGlobalToSdkFails() {
    OpenTelemetrySdk.builder().buildAndRegisterGlobal();

    assertThatThrownBy(
            () -> {
              @SuppressWarnings("unused")
              OpenTelemetrySdk shouldFail = (OpenTelemetrySdk) GlobalOpenTelemetry.get();
            })
        .isInstanceOf(ClassCastException.class);
  }

  @Test
  void builderDefaults() {
    OpenTelemetrySdk openTelemetry = OpenTelemetrySdk.builder().build();
    assertThat(openTelemetry.getTracerProvider())
        .isInstanceOfSatisfying(
            OpenTelemetrySdk.ObfuscatedTracerProvider.class,
            obfuscatedTracerProvider ->
                assertThat(obfuscatedTracerProvider.unobfuscate())
                    .isInstanceOf(SdkTracerProvider.class));
    assertThat(openTelemetry.getMeterProvider())
        .isInstanceOfSatisfying(
            OpenTelemetrySdk.ObfuscatedMeterProvider.class,
            obfuscatedMeterProvider ->
                assertThat(obfuscatedMeterProvider.unobfuscate())
                    .isInstanceOf(SdkMeterProvider.class));
  }

  @Test
  void builder() {
    OpenTelemetrySdk openTelemetry =
        OpenTelemetrySdk.builder()
            .setTracerProvider(tracerProvider)
            .setMeterProvider(meterProvider)
            .setLoggerProvider(loggerProvider)
            .setPropagators(propagators)
            .build();
    assertThat(
            ((OpenTelemetrySdk.ObfuscatedTracerProvider) openTelemetry.getTracerProvider())
                .unobfuscate())
        .isEqualTo(tracerProvider);
    assertThat(openTelemetry.getSdkTracerProvider()).isEqualTo(tracerProvider);
    assertThat(
            ((OpenTelemetrySdk.ObfuscatedMeterProvider) openTelemetry.getMeterProvider())
                .unobfuscate())
        .isEqualTo(meterProvider);
    assertThat(openTelemetry.getSdkLoggerProvider()).isEqualTo(loggerProvider);
    assertThat(openTelemetry.getPropagators()).isEqualTo(propagators);
  }

  @Test
  void getTracer() {
    assertThat(GlobalOpenTelemetry.getTracer("testTracer1"))
        .isSameAs(GlobalOpenTelemetry.getTracerProvider().get("testTracer1"));
    assertThat(GlobalOpenTelemetry.getTracer("testTracer2", "testVersion"))
        .isSameAs(GlobalOpenTelemetry.getTracerProvider().get("testTracer2", "testVersion"));
    assertThat(
            GlobalOpenTelemetry.tracerBuilder("testTracer2")
                .setInstrumentationVersion("testVersion")
                .setSchemaUrl("https://example.invalid")
                .build())
        .isSameAs(
            GlobalOpenTelemetry.getTracerProvider()
                .tracerBuilder("testTracer2")
                .setInstrumentationVersion("testVersion")
                .setSchemaUrl("https://example.invalid")
                .build());
  }

  @Test
  void tracerBuilder() {
    OpenTelemetrySdk openTelemetry =
        OpenTelemetrySdk.builder()
            .setTracerProvider(
                SdkTracerProvider.builder()
                    .addSpanProcessor(SimpleSpanProcessor.create(mock(SpanExporter.class)))
                    .build())
            .build();
    assertThat(openTelemetry.tracerBuilder("instr"))
        .isNotSameAs(OpenTelemetry.noop().tracerBuilder("instr"));
  }

  @Test
  void tracerBuilder_ViaProvider() {
    OpenTelemetrySdk openTelemetry =
        OpenTelemetrySdk.builder()
            .setTracerProvider(
                SdkTracerProvider.builder()
                    .addSpanProcessor(SimpleSpanProcessor.create(mock(SpanExporter.class)))
                    .build())
            .build();
    assertThat(openTelemetry.getTracerProvider().tracerBuilder("instr"))
        .isNotSameAs(OpenTelemetry.noop().tracerBuilder("instr"));
  }

  @Test
  void getTracerProvider() {
    OpenTelemetrySdk openTelemetry =
        OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build();
    assertThat(openTelemetry.getTracerProvider())
        .asInstanceOf(type(OpenTelemetrySdk.ObfuscatedTracerProvider.class))
        .isNotNull()
        .extracting(OpenTelemetrySdk.ObfuscatedTracerProvider::unobfuscate)
        .isSameAs(tracerProvider);
    assertThat(openTelemetry.getSdkTracerProvider()).isNotNull();
  }

  @Test
  void getMeter() {
    assertThat(GlobalOpenTelemetry.getMeter("testMeter1"))
        .isSameAs(GlobalOpenTelemetry.getMeterProvider().get("testMeter1"));
    assertThat(
            GlobalOpenTelemetry.meterBuilder("testMeter2")
                .setInstrumentationVersion("testVersion")
                .setSchemaUrl("https://example.invalid")
                .build())
        .isSameAs(
            GlobalOpenTelemetry.getMeterProvider()
                .meterBuilder("testMeter2")
                .setInstrumentationVersion("testVersion")
                .setSchemaUrl("https://example.invalid")
                .build());
  }

  @Test
  void meterBuilder() {
    when(metricExporter.getDefaultAggregation(any())).thenCallRealMethod();
    OpenTelemetrySdk openTelemetry =
        OpenTelemetrySdk.builder()
            .setMeterProvider(
                SdkMeterProvider.builder()
                    .registerMetricReader(PeriodicMetricReader.create(metricExporter))
                    .build())
            .build();
    assertThat(openTelemetry.meterBuilder("instr"))
        .isNotSameAs(OpenTelemetry.noop().meterBuilder("instr"));
  }

  @Test
  void meterBuilder_ViaProvider() {
    when(metricExporter.getDefaultAggregation(any())).thenCallRealMethod();
    OpenTelemetrySdk openTelemetry =
        OpenTelemetrySdk.builder()
            .setMeterProvider(
                SdkMeterProvider.builder()
                    .registerMetricReader(PeriodicMetricReader.create(metricExporter))
                    .build())
            .build();
    assertThat(openTelemetry.getMeterProvider().meterBuilder("instr"))
        .isNotSameAs(OpenTelemetry.noop().meterBuilder("instr"));
  }

  @Test
  void getMeterProvider() {
    OpenTelemetrySdk openTelemetry =
        OpenTelemetrySdk.builder().setMeterProvider(meterProvider).build();
    assertThat(openTelemetry.getMeterProvider())
        .asInstanceOf(type(OpenTelemetrySdk.ObfuscatedMeterProvider.class))
        .isNotNull()
        .extracting(OpenTelemetrySdk.ObfuscatedMeterProvider::unobfuscate)
        .isSameAs(meterProvider);
    assertThat(openTelemetry.getSdkMeterProvider()).isNotNull();
  }

  // This is just a demonstration of maximum that one can do with OpenTelemetry configuration.
  // Demonstrates how clear or confusing is SDK configuration
  @Test
  void fullOpenTelemetrySdkConfigurationDemo() {
    when(metricExporter.getDefaultAggregation(any())).thenCallRealMethod();
    OpenTelemetrySdk.builder()
        .setMeterProvider(
            SdkMeterProvider.builder()
                .setResource(Resource.empty())
                .setClock(mock(Clock.class))
                .registerMetricReader(
                    PeriodicMetricReader.builder(metricExporter)
                        .setInterval(Duration.ofSeconds(10))
                        .build())
                .registerMetricReader(PeriodicMetricReader.create(metricExporter))
                .registerView(
                    InstrumentSelector.builder().setName("name").build(),
                    View.builder().setName("new-name").build())
                .registerView(
                    InstrumentSelector.builder().setType(InstrumentType.COUNTER).build(),
                    View.builder().setAttributeFilter(key -> key.equals("foo")).build())
                .build())
        .setTracerProvider(
            SdkTracerProvider.builder()
                .setSampler(mock(Sampler.class))
                .addSpanProcessor(SimpleSpanProcessor.create(mock(SpanExporter.class)))
                .addSpanProcessor(SimpleSpanProcessor.create(mock(SpanExporter.class)))
                .setClock(mock(Clock.class))
                .setIdGenerator(mock(IdGenerator.class))
                .setResource(Resource.empty())
                .setSpanLimits(SpanLimits.builder().setMaxNumberOfAttributes(512).build())
                .build())
        .setPropagators(ContextPropagators.create(mock(TextMapPropagator.class)))
        .build();
  }

  // This is just a demonstration of the bare minimal required configuration in order to get useful
  // SDK.
  // Demonstrates how clear or confusing is SDK configuration
  @Test
  void trivialOpenTelemetrySdkConfigurationDemo() {
    when(metricExporter.getDefaultAggregation(any())).thenCallRealMethod();
    OpenTelemetrySdk.builder()
        .setMeterProvider(
            SdkMeterProvider.builder()
                .registerMetricReader(PeriodicMetricReader.create(metricExporter))
                .build())
        .setTracerProvider(
            SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(mock(SpanExporter.class)))
                .build())
        .setPropagators(ContextPropagators.create(mock(TextMapPropagator.class)))
        .build();
  }

  // This is just a demonstration of two small but not trivial configurations.
  // Demonstrates how clear or confusing is SDK configuration
  @Test
  void minimalOpenTelemetrySdkConfigurationDemo() {
    when(metricExporter.getDefaultAggregation(any())).thenCallRealMethod();
    OpenTelemetrySdk.builder()
        .setMeterProvider(
            SdkMeterProvider.builder()
                .registerMetricReader(PeriodicMetricReader.create(metricExporter))
                .build())
        .setTracerProvider(
            SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(mock(SpanExporter.class)))
                .setSampler(mock(Sampler.class))
                .build())
        .setPropagators(ContextPropagators.create(mock(TextMapPropagator.class)))
        .build();

    OpenTelemetrySdk.builder()
        .setMeterProvider(
            SdkMeterProvider.builder()
                .registerMetricReader(PeriodicMetricReader.create(metricExporter))
                .registerView(
                    InstrumentSelector.builder().setType(InstrumentType.COUNTER).build(),
                    View.builder().setAggregation(Aggregation.explicitBucketHistogram()).build())
                .build())
        .setTracerProvider(
            SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(mock(SpanExporter.class)))
                .setSampler(mock(Sampler.class))
                .setIdGenerator(mock(IdGenerator.class))
                .build())
        .setPropagators(ContextPropagators.create(mock(TextMapPropagator.class)))
        .build();
  }

  @Test
  void shutdown() {
    when(tracerProvider.shutdown()).thenReturn(CompletableResultCode.ofSuccess());
    when(meterProvider.shutdown()).thenReturn(CompletableResultCode.ofSuccess());
    when(loggerProvider.shutdown()).thenReturn(CompletableResultCode.ofSuccess());

    OpenTelemetrySdk sdk =
        OpenTelemetrySdk.builder()
            .setTracerProvider(tracerProvider)
            .setMeterProvider(meterProvider)
            .setLoggerProvider(loggerProvider)
            .build();

    // First call should call shutdown
    assertThat(sdk.shutdown().join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
    verify(tracerProvider).shutdown();
    verify(meterProvider).shutdown();
    verify(loggerProvider).shutdown();
    assertThat(logCapturer.getEvents()).isEmpty();

    // Subsequent calls should log not call shutdown
    Mockito.reset(tracerProvider, meterProvider, loggerProvider);
    assertThat(sdk.shutdown().join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
    sdk.close();

    verify(tracerProvider, never()).shutdown();
    verify(meterProvider, never()).shutdown();
    verify(loggerProvider, never()).shutdown();

    assertThat(logCapturer.getEvents())
        .hasSize(2)
        .allSatisfy(loggingEvent ->
            assertThat(loggingEvent.getMessage()).isEqualTo("Multiple shutdown calls"));
  }

  @Test
  void stringRepresentation() {
    SpanExporter spanExporter = mock(SpanExporter.class);
    when(spanExporter.toString()).thenReturn("MockSpanExporter{}");
    when(metricExporter.getDefaultAggregation(any())).thenCallRealMethod();
    when(metricExporter.toString()).thenReturn("MockMetricExporter{}");
    LogRecordExporter logRecordExporter = mock(LogRecordExporter.class);
    when(logRecordExporter.toString()).thenReturn("MockLogRecordExporter{}");
    TextMapPropagator propagator = mock(TextMapPropagator.class);
    when(propagator.toString()).thenReturn("MockTextMapPropagator{}");
    Resource resource =
        Resource.builder().put(AttributeKey.stringKey("service.name"), "otel-test").build();
    OpenTelemetrySdk sdk =
        OpenTelemetrySdk.builder()
            .setTracerProvider(
                SdkTracerProvider.builder()
                    .setResource(resource)
                    .addSpanProcessor(
                        SimpleSpanProcessor.create(
                            SpanExporter.composite(spanExporter, spanExporter)))
                    .build())
            .setMeterProvider(
                SdkMeterProvider.builder()
                    .setResource(resource)
                    .registerMetricReader(PeriodicMetricReader.create(metricExporter))
                    .registerView(
                        InstrumentSelector.builder().setName("instrument").build(),
                        View.builder().setName("new-instrument").build())
                    .build())
            .setLoggerProvider(
                SdkLoggerProvider.builder()
                    .setResource(resource)
                    .addLogRecordProcessor(
                        SimpleLogRecordProcessor.create(
                            LogRecordExporter.composite(logRecordExporter, logRecordExporter)))
                    .build())
            .setPropagators(ContextPropagators.create(propagator))
            .build();

    // Test that toString delegates to underlying classes, and make sure their toString is also
    // nice.
    assertThat(sdk.toString())
        .matches("OpenTelemetrySdk\\{.*}")
        .matches("OpenTelemetrySdk\\{tracerProvider=SdkTracerProvider\\{.*}.*}")
        .matches("OpenTelemetrySdk\\{.*, meterProvider=SdkMeterProvider\\{.*}.*}")
        .matches("OpenTelemetrySdk\\{.*, loggerProvider=SdkLoggerProvider\\{.*}.*}")
        .matches("OpenTelemetrySdk\\{.*, propagators=DefaultContextPropagators\\{.*}}");
  }

  @Test
  void builderDefaults_tracerProviderHasNoProcessors_spansNotRecording() {
    // Regression test for #8740: no processors must produce non-recording spans.
    OpenTelemetrySdk openTelemetry = OpenTelemetrySdk.builder().build();

    Span span = openTelemetry.getTracer("test").spanBuilder("test-span").startSpan();
    assertThat(span.isRecording()).isFalse();
  }

  @Test
  void tracerProviderWithSpanProcessor_spansRecording() {
    // Verify that configuring a SpanProcessor still produces recording spans.
    OpenTelemetrySdk openTelemetry =
        OpenTelemetrySdk.builder()
            .setTracerProvider(
                SdkTracerProvider.builder()
                    .addSpanProcessor(SimpleSpanProcessor.create(mock(SpanExporter.class)))
                    .build())
            .build();

    Span span = openTelemetry.getTracer("test").spanBuilder("test-span").startSpan();
    assertThat(span.isRecording()).isTrue();
  }

  @Test
  void shutdown_leavesSharedResourceProviderRunningForOtherSdks() {
    AtomicInteger calls = new AtomicInteger();
    try (SdkResourceProvider shared =
        SdkResourceProvider.builder()
            .addDetector(
                () -> calls.incrementAndGet() == 1 ? Resource.empty() : Resource.getDefault(),
                Duration.ofNanos(1))
            .build()) {
      SdkTracerProviderBuilder tracer = SdkTracerProvider.builder();
      SdkTracerProviderUtil.setSdkResourceProvider(tracer, shared);
      SdkMeterProviderBuilder meter = SdkMeterProvider.builder();
      SdkMeterProviderUtil.setSdkResourceProvider(meter, shared);
      SdkLoggerProviderBuilder logger = SdkLoggerProvider.builder();
      SdkLoggerProviderUtil.setSdkResourceProvider(logger, shared);
      OpenTelemetrySdk first =
          OpenTelemetrySdk.builder()
              .setTracerProvider(tracer.build())
              .setMeterProvider(meter.build())
              .setLoggerProvider(logger.build())
              .build();
      try (OpenTelemetrySdk second =
          OpenTelemetrySdk.builder().setTracerProvider(tracer.build()).build()) {
        assertThat(first.shutdown().join(5, TimeUnit.SECONDS).isSuccess()).isTrue();
        SdkResourceProvider borrowed =
            SdkTracerProviderUtil.getSdkResourceProvider(second.getSdkTracerProvider());
        assertThat(borrowed).isSameAs(shared);
        await()
            .untilAsserted(
                () -> assertThat(borrowed.getResource()).isEqualTo(Resource.getDefault()));
      }
    }
  }

  @Test
  void shutdown_closesRegisteredProviderOnceEvenWhenAlsoAttached() {
    SdkResourceProvider registered = mock(SdkResourceProvider.class);
    when(registered.shutdown()).thenReturn(CompletableResultCode.ofSuccess());
    SdkTracerProviderBuilder tracer = SdkTracerProvider.builder();
    SdkTracerProviderUtil.setSdkResourceProvider(tracer, registered);
    OpenTelemetrySdk sdk =
        OpenTelemetrySdk.builder()
            .setTracerProvider(tracer.build())
            .addResourceProvider(registered)
            .addResourceProvider(registered)
            .build();

    assertThat(sdk.shutdown().isSuccess()).isTrue();
    verify(registered).shutdown();
  }

  @Test
  @SuppressLogger(OpenTelemetrySdk.class)
  void shutdown_attemptsAllProvidersAndReportsSignalFailure() {
    IllegalStateException failure = new IllegalStateException("processor failed");
    when(tracerProvider.shutdown()).thenThrow(failure);
    when(meterProvider.shutdown()).thenReturn(CompletableResultCode.ofSuccess());
    when(loggerProvider.shutdown()).thenReturn(CompletableResultCode.ofSuccess());
    SdkResourceProvider registered = mock(SdkResourceProvider.class);
    CompletableResultCode pending = new CompletableResultCode();
    when(registered.shutdown()).thenReturn(pending);
    OpenTelemetrySdk sdk =
        OpenTelemetrySdk.builder()
            .setTracerProvider(tracerProvider)
            .setMeterProvider(meterProvider)
            .setLoggerProvider(loggerProvider)
            .addResourceProvider(registered)
            .build();

    CompletableResultCode result = sdk.shutdown();
    logCapturer.assertContains("Exception shutting down SDK provider.");
    verify(meterProvider).shutdown();
    verify(loggerProvider).shutdown();
    verify(registered).shutdown();
    assertThat(result.isDone()).isFalse();
    assertThat(sdk.shutdown()).isSameAs(result);
    pending.succeed();
    assertThat(result.isDone()).isTrue();
    assertThat(result.isSuccess()).isFalse();
    assertThat(result.getFailureThrowable()).isSameAs(failure);
    assertThat(sdk.shutdown()).isSameAs(result);
  }

  @Test
  void shutdown_rethrowsFatalErrorAfterInitiatingCleanupAndPreservesFailedResult() {
    NoClassDefFoundError failure = new NoClassDefFoundError("processor dependency");
    when(tracerProvider.shutdown()).thenThrow(failure);
    when(meterProvider.shutdown()).thenReturn(CompletableResultCode.ofSuccess());
    when(loggerProvider.shutdown()).thenReturn(CompletableResultCode.ofSuccess());
    SdkResourceProvider registered = mock(SdkResourceProvider.class);
    CompletableResultCode pending = new CompletableResultCode();
    when(registered.shutdown()).thenReturn(pending);
    OpenTelemetrySdk sdk =
        OpenTelemetrySdk.builder()
            .setTracerProvider(tracerProvider)
            .setMeterProvider(meterProvider)
            .setLoggerProvider(loggerProvider)
            .addResourceProvider(registered)
            .build();

    assertThatThrownBy(sdk::shutdown).isSameAs(failure);
    verify(meterProvider).shutdown();
    verify(loggerProvider).shutdown();
    verify(registered).shutdown();
    CompletableResultCode retry = sdk.shutdown();
    assertThat(retry.isDone()).isFalse();
    pending.succeed();
    assertThat(retry.isDone()).isTrue();
    assertThat(retry.getFailureThrowable()).isSameAs(failure);
    assertThat(sdk.shutdown()).isSameAs(retry);
  }

  @Test
  void shutdown_recursiveCallIsNoopButConcurrentCallSharesResult() throws Exception {
    OpenTelemetrySdk sdk = OpenTelemetrySdk.builder().setLoggerProvider(loggerProvider).build();
    FutureTask<CompletableResultCode> concurrent = new FutureTask<>(sdk::shutdown);
    CompletableResultCode pending = new CompletableResultCode();
    when(loggerProvider.shutdown())
        .thenAnswer(invocation -> {
          new Thread(concurrent).start();
          assertThat(concurrent.get(5, TimeUnit.SECONDS).isDone()).isFalse();
          // A composite processor can wrap the recursive result before returning it to the SDK.
          return CompletableResultCode.ofAll(Arrays.asList(sdk.shutdown(), pending));
        });

    CompletableResultCode result = sdk.shutdown();
    assertThat(result).isSameAs(concurrent.get(5, TimeUnit.SECONDS));
    assertThat(result.isDone()).isFalse();
    pending.succeed();
    assertThat(result.isSuccess()).isTrue();
    verify(loggerProvider).shutdown();
  }

  @Test
  void shutdown_doesNotWaitOnItsOwnResultForwardedByAnotherThread() {
    OpenTelemetrySdk sdk = OpenTelemetrySdk.builder().setLoggerProvider(loggerProvider).build();
    when(loggerProvider.shutdown())
        .thenAnswer(invocation -> {
          FutureTask<CompletableResultCode> nested = new FutureTask<>(sdk::shutdown);
          new Thread(nested).start();
          return nested.get(5, TimeUnit.SECONDS);
        });

    assertThat(sdk.shutdown().isSuccess()).isTrue();
    verify(loggerProvider).shutdown();
  }

  @Test
  void shutdown_loggingFailureDoesNotPreventCleanupOrMaskProcessorFailure() {
    Logger logger = Logger.getLogger(OpenTelemetrySdk.class.getName());
    Filter previous = logger.getFilter();
    IllegalStateException failure = new IllegalStateException("processor failed");
    when(loggerProvider.shutdown()).thenThrow(failure);
    SdkResourceProvider registered = mock(SdkResourceProvider.class);
    when(registered.shutdown()).thenReturn(CompletableResultCode.ofSuccess());
    OpenTelemetrySdk sdk =
        OpenTelemetrySdk.builder()
            .setLoggerProvider(loggerProvider)
            .addResourceProvider(registered)
            .build();
    try {
      logger.setFilter(record -> {
        throw new IllegalArgumentException("filter failed");
      });
      CompletableResultCode result = sdk.shutdown();
      assertThat(result.getFailureThrowable()).isSameAs(failure);
      assertThat(sdk.shutdown()).isSameAs(result);
      verify(registered).shutdown();
    } finally {
      logger.setFilter(previous);
    }
  }

  @Test
  void shutdown_reportsUnsuccessfulResourceShutdown() {
    SdkResourceProvider registered = mock(SdkResourceProvider.class);
    when(registered.shutdown()).thenReturn(CompletableResultCode.ofFailure());
    OpenTelemetrySdk sdk = OpenTelemetrySdk.builder().addResourceProvider(registered).build();

    CompletableResultCode result = sdk.shutdown();
    assertThat(result.isDone()).isTrue();
    assertThat(result.isSuccess()).isFalse();
    assertThat(result.getFailureThrowable()).isNull();
  }
}
