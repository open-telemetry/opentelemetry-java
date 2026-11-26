/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import static io.opentelemetry.sdk.testing.assertj.OpenTelemetryAssertions.assertThat;
import static java.util.Collections.singletonList;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import io.opentelemetry.api.config.DeclarativeConfigException;
import io.opentelemetry.common.ComponentLoader;
import io.opentelemetry.exporter.otlp.http.metrics.OtlpHttpMetricExporter;
import io.opentelemetry.exporter.prometheus.PrometheusHttpServer;
import io.opentelemetry.exporter.prometheus.PrometheusHttpServerBuilder;
import io.opentelemetry.exporter.prometheus.TranslationStrategy;
import io.opentelemetry.internal.testing.CleanupExtension;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.CardinalityLimitsModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.IncludeExcludeModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.MetricReaderModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.OtlpHttpMetricExporterModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.PeriodicMetricReaderModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.PullMetricExporterModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.PullMetricReaderModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.PushMetricExporterModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.ExperimentalPrometheusMetricExporterModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.ExperimentalPrometheusTranslationStrategyModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.PeriodicMetricReaderModelAccessor;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.PullMetricExporterModelAccessor;
import io.opentelemetry.sdk.common.export.ProxyOptions;
import io.opentelemetry.sdk.common.internal.IncludeExcludePredicate;
import io.opentelemetry.sdk.metrics.InstrumentType;
import io.opentelemetry.sdk.metrics.export.MetricReader;
import io.opentelemetry.sdk.metrics.export.PeriodicMetricReader;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;
import javax.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class MetricReaderFactoryTest {

  @RegisterExtension CleanupExtension cleanup = new CleanupExtension();

  private static final DeclarativeConfigContext context =
      spy(
          new DeclarativeConfigContext(
              ComponentLoader.forClassLoader(MetricReaderFactoryTest.class.getClassLoader())));

  @BeforeEach
  void setup() {
    context.setBuilder(new DeclarativeConfigurationBuilder());
    clearInvocations(context);
  }

  @ParameterizedTest
  @MethodSource("createTestCases")
  void create(
      MetricReaderModel model,
      MetricReader expectedReader,
      Integer expectedDefaultCardinalityLimit,
      boolean verifyLoadComponent) {
    cleanup.addCloseable(expectedReader);
    MetricReaderAndCardinalityLimits readerAndCardinalityLimits =
        MetricReaderFactory.getInstance().create(model, context);
    MetricReader reader = readerAndCardinalityLimits.getMetricReader();
    cleanup.addCloseable(reader);

    assertThat(reader.toString()).isEqualTo(expectedReader.toString());
    if (expectedDefaultCardinalityLimit == null) {
      assertThat(readerAndCardinalityLimits.getCardinalityLimitsSelector()).isNull();
    } else {
      assertThat(
              readerAndCardinalityLimits
                  .getCardinalityLimitsSelector()
                  .getCardinalityLimit(InstrumentType.COUNTER))
          .isEqualTo(expectedDefaultCardinalityLimit);
    }
    if (verifyLoadComponent) {
      verify(context).loadComponent(eq(MetricReader.class), any(ConfigKeyValue.class));
    }
  }

  /**
   * Find a random unused port. There's a small race if another process takes it before we
   * initialize. Consider adding retries to this test if it flakes, presumably it never will on CI
   * since there's no prometheus there blocking the well-known port.
   */
  static Stream<Arguments> createTestCases() throws IOException {
    List<Arguments> testCases =
        new ArrayList<>(
            Arrays.asList(
                Arguments.argumentSet(
                    "periodic defaults",
                    new MetricReaderModel()
                        .setPeriodic(
                            new PeriodicMetricReaderModel()
                                .setExporter(
                                    new PushMetricExporterModel()
                                        .setOtlpHttp(new OtlpHttpMetricExporterModel()))),
                    PeriodicMetricReader.builder(
                            OtlpHttpMetricExporter.builder()
                                .setProxyOptions(ProxyOptions.noProxy())
                                .setComponentLoader(context)
                                .build())
                        .build(),
                    null,
                    false),
                Arguments.argumentSet(
                    "periodic configured",
                    new MetricReaderModel()
                        .setPeriodic(
                            PeriodicMetricReaderModelAccessor.setMaxExportBatchSize(
                                new PeriodicMetricReaderModel()
                                    .setExporter(
                                        new PushMetricExporterModel()
                                            .setOtlpHttp(new OtlpHttpMetricExporterModel()))
                                    .setInterval(1)
                                    .setTimeout(2)
                                    .setCardinalityLimits(
                                        new CardinalityLimitsModel().setDefault(100)),
                                200)),
                    PeriodicMetricReader.builder(
                            OtlpHttpMetricExporter.builder()
                                .setProxyOptions(ProxyOptions.noProxy())
                                .setComponentLoader(context)
                                .build())
                        .setInterval(Duration.ofMillis(1))
                        .setExporterTimeout(Duration.ofMillis(2))
                        .setMaxExportBatchSize(200)
                        .build(),
                    100,
                    false)));

    int prom1Port = randomAvailablePort();
    PrometheusHttpServer prom1Expected = PrometheusHttpServer.builder().setPort(prom1Port).build();
    // Close immediately to release the port before MetricReaderFactory creates a server on it
    prom1Expected.close();
    testCases.add(
        Arguments.argumentSet(
            "pull prometheus defaults",
            new MetricReaderModel()
                .setPull(
                    new PullMetricReaderModel()
                        .setExporter(
                            PullMetricExporterModelAccessor.setPrometheus(
                                new PullMetricExporterModel(),
                                new ExperimentalPrometheusMetricExporterModel()
                                    .setPort(prom1Port)))),
            prom1Expected,
            null,
            true));

    int prom2Port = randomAvailablePort();
    PrometheusHttpServer prom2Expected =
        PrometheusHttpServer.builder()
            .setHost("localhost")
            .setPort(prom2Port)
            .setOtelScopeLabelsEnabled(false)
            .setTargetInfoMetricEnabled(false)
            .setTranslationStrategy(TranslationStrategy.UNDERSCORE_ESCAPING_WITHOUT_SUFFIXES)
            .setAllowedResourceAttributesFilter(
                IncludeExcludePredicate.createPatternMatching(
                    singletonList("foo"), singletonList("bar")))
            .build();
    prom2Expected.close();
    // Close immediately to release the port before MetricReaderFactory creates a server on it
    testCases.add(
        Arguments.argumentSet(
            "pull prometheus configured",
            new MetricReaderModel()
                .setPull(
                    new PullMetricReaderModel()
                        .setCardinalityLimits(new CardinalityLimitsModel().setDefault(100))
                        .setExporter(
                            PullMetricExporterModelAccessor.setPrometheus(
                                new PullMetricExporterModel(),
                                new ExperimentalPrometheusMetricExporterModel()
                                    .setHost("localhost")
                                    .setPort(prom2Port)
                                    .setResourceConstantLabels(
                                        new IncludeExcludeModel()
                                            .setIncluded(singletonList("foo"))
                                            .setExcluded(singletonList("bar")))
                                    .setScopeInfoEnabled(false)
                                    .setTargetInfoEnabledDevelopment(false)
                                    .setTranslationStrategy(
                                        ExperimentalPrometheusTranslationStrategyModel
                                            .UNDERSCORE_ESCAPING_WITHOUT_SUFFIXES_DEVELOPMENT)))),
            prom2Expected,
            100,
            true));

    int prom3Port = randomAvailablePort();
    PrometheusHttpServer prom3Expected =
        PrometheusHttpServer.builder()
            .setPort(prom3Port)
            .setTranslationStrategy(TranslationStrategy.NO_TRANSLATION)
            .build();
    prom3Expected.close();
    // Close immediately to release the port before MetricReaderFactory creates a server on it
    testCases.add(
        Arguments.argumentSet(
            "pull prometheus no translation",
            new MetricReaderModel()
                .setPull(
                    new PullMetricReaderModel()
                        .setExporter(
                            PullMetricExporterModelAccessor.setPrometheus(
                                new PullMetricExporterModel(),
                                new ExperimentalPrometheusMetricExporterModel()
                                    .setHost("localhost")
                                    .setPort(prom3Port)
                                    .setTranslationStrategy(
                                        ExperimentalPrometheusTranslationStrategyModel
                                            .NO_TRANSLATION_DEVELOPMENT)))),
            prom3Expected,
            null,
            true));

    testCases.add(
        prometheusResourceConstantLabelsTestCase(
            "pull prometheus empty resource constant labels", new IncludeExcludeModel(), null));
    testCases.add(
        prometheusResourceConstantLabelsTestCase(
            "pull prometheus included resource constant labels",
            new IncludeExcludeModel().setIncluded(singletonList("foo")),
            IncludeExcludePredicate.createPatternMatching(singletonList("foo"), null)));
    testCases.add(
        prometheusResourceConstantLabelsTestCase(
            "pull prometheus excluded resource constant labels",
            new IncludeExcludeModel().setExcluded(singletonList("bar")),
            IncludeExcludePredicate.createPatternMatching(null, singletonList("bar"))));

    return testCases.stream();
  }

  @ParameterizedTest
  @MethodSource("createInvalidTestCases")
  void create_Invalid(MetricReaderModel model, String expectedMessage) {
    assertThatThrownBy(() -> MetricReaderFactory.getInstance().create(model, context))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessage(expectedMessage);
  }

  static Stream<Arguments> createInvalidTestCases() {
    return Stream.of(
        Arguments.argumentSet(
            "null periodic reader exporter",
            new MetricReaderModel().setPeriodic(new PeriodicMetricReaderModel()),
            "periodic metric reader exporter is required but is null"),
        Arguments.argumentSet(
            "null pull reader",
            new MetricReaderModel().setPull(new PullMetricReaderModel()),
            "pull metric reader exporter is required but is null"),
        Arguments.argumentSet(
            "null pull reader exporter",
            new MetricReaderModel()
                .setPull(new PullMetricReaderModel().setExporter(new PullMetricExporterModel())),
            "metric reader must have exactly one entry but has 0"));
  }

  private static Arguments prometheusResourceConstantLabelsTestCase(
      String name,
      IncludeExcludeModel resourceConstantLabels,
      @Nullable Predicate<String> expectedFilter)
      throws IOException {
    int port = randomAvailablePort();
    PrometheusHttpServerBuilder expectedBuilder = PrometheusHttpServer.builder().setPort(port);
    if (expectedFilter != null) {
      expectedBuilder.setAllowedResourceAttributesFilter(expectedFilter);
    }
    PrometheusHttpServer expected = expectedBuilder.build();
    // Close immediately to release the port before MetricReaderFactory creates a server on it
    expected.close();
    return Arguments.argumentSet(
        name,
        new MetricReaderModel()
            .setPull(
                new PullMetricReaderModel()
                    .setExporter(
                        PullMetricExporterModelAccessor.setPrometheus(
                            new PullMetricExporterModel(),
                            new ExperimentalPrometheusMetricExporterModel()
                                .setPort(port)
                                .setResourceConstantLabels(resourceConstantLabels)))),
        expected,
        null,
        true);
  }

  private static int randomAvailablePort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }
}
