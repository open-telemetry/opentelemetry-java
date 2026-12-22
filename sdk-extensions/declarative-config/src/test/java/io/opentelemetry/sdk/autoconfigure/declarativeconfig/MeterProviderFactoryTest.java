/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import static io.opentelemetry.sdk.metrics.internal.SdkMeterProviderUtil.setMeterConfigurator;
import static io.opentelemetry.sdk.metrics.internal.SdkMeterProviderUtil.setViewMatchingMode;
import static io.opentelemetry.sdk.testing.assertj.OpenTelemetryAssertions.assertThat;

import io.opentelemetry.common.ComponentLoader;
import io.opentelemetry.exporter.otlp.http.metrics.OtlpHttpMetricExporter;
import io.opentelemetry.internal.testing.CleanupExtension;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.ExemplarFilterModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.MeterProviderModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.MetricReaderModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.OtlpHttpMetricExporterModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.PeriodicMetricReaderModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.PushMetricExporterModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.ViewModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.ViewSelectorModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.ViewStreamModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.ExperimentalMeterConfigModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.ExperimentalMeterConfiguratorModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.ExperimentalMeterMatcherAndConfigModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.ExperimentalViewMatchingModeModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.MeterProviderModelAccessor;
import io.opentelemetry.sdk.common.internal.ScopeConfigurator;
import io.opentelemetry.sdk.common.internal.ScopeConfiguratorBuilder;
import io.opentelemetry.sdk.metrics.ExemplarFilter;
import io.opentelemetry.sdk.metrics.InstrumentSelector;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.metrics.export.PeriodicMetricReader;
import io.opentelemetry.sdk.metrics.internal.MeterConfig;
import io.opentelemetry.sdk.metrics.internal.SdkMeterProviderUtil;
import io.opentelemetry.sdk.metrics.internal.aggregator.ExplicitBucketHistogramUtils;
import io.opentelemetry.sdk.metrics.internal.view.StreamConfig;
import io.opentelemetry.sdk.metrics.internal.view.ViewMatchingMode;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class MeterProviderFactoryTest {

  @RegisterExtension CleanupExtension cleanup = new CleanupExtension();

  private static final DeclarativeConfigContext context =
      new DeclarativeConfigContext(
          ComponentLoader.forClassLoader(MeterProviderFactoryTest.class.getClassLoader()));

  @BeforeEach
  void setup() {
    context.setBuilder(new DeclarativeConfigurationBuilder());
  }

  @ParameterizedTest
  @MethodSource("createArguments")
  void create(MeterProviderModel model, SdkMeterProvider expectedProvider) {
    List<Closeable> closeables = new ArrayList<>();
    cleanup.addCloseable(expectedProvider);

    SdkMeterProvider provider = MeterProviderFactory.getInstance().create(model, context).build();
    cleanup.addCloseable(provider);
    cleanup.addCloseables(closeables);

    assertThat(provider.toString()).isEqualTo(expectedProvider.toString());
  }

  private static Stream<Arguments> createArguments() {
    return Stream.of(
        Arguments.argumentSet(
            "defaults", new MeterProviderModel(), SdkMeterProvider.builder().build()),
        Arguments.argumentSet(
            "with view matching mode composable",
            MeterProviderModelAccessor.setViewMatchingMode(
                new MeterProviderModel(), ExperimentalViewMatchingModeModel.COMPOSABLE),
            setViewMatchingMode(SdkMeterProvider.builder(), ViewMatchingMode.COMPOSABLE).build()),
        Arguments.argumentSet(
            "with view matching mode independent",
            MeterProviderModelAccessor.setViewMatchingMode(
                new MeterProviderModel(), ExperimentalViewMatchingModeModel.INDEPENDENT),
            setViewMatchingMode(SdkMeterProvider.builder(), ViewMatchingMode.INDEPENDENT).build()),
        Arguments.argumentSet(
            "with reader view and meter configurator",
            MeterProviderModelAccessor.setMeterConfigurator(
                    new MeterProviderModel()
                        .setReaders(
                            Collections.singletonList(
                                new MetricReaderModel()
                                    .setPeriodic(
                                        new PeriodicMetricReaderModel()
                                            .setExporter(
                                                new PushMetricExporterModel()
                                                    .setOtlpHttp(
                                                        new OtlpHttpMetricExporterModel())))))
                        .setViews(
                            Collections.singletonList(
                                new ViewModel()
                                    .setSelector(
                                        new ViewSelectorModel()
                                            .setInstrumentName("instrument-name"))
                                    .setStream(
                                        new ViewStreamModel()
                                            .setName("stream-name")
                                            .setAttributeKeys(null)))),
                    new ExperimentalMeterConfiguratorModel()
                        .setDefaultConfig(new ExperimentalMeterConfigModel().setEnabled(false))
                        .setMeters(
                            Collections.singletonList(
                                new ExperimentalMeterMatcherAndConfigModel()
                                    .setName("foo")
                                    .setConfig(
                                        new ExperimentalMeterConfigModel().setEnabled(true)))))
                .setExemplarFilter(ExemplarFilterModel.ALWAYS_ON),
            SdkMeterProviderUtil.registerView(
                    setMeterConfigurator(
                            SdkMeterProvider.builder(),
                            ScopeConfigurator.<MeterConfig>builder()
                                .setDefault(MeterConfig.disabled())
                                .addCondition(
                                    ScopeConfiguratorBuilder.nameMatchesGlob("foo"),
                                    MeterConfig.enabled())
                                .build())
                        .setExemplarFilter(ExemplarFilter.alwaysOn())
                        .registerMetricReader(
                            PeriodicMetricReader.builder(
                                    OtlpHttpMetricExporter.builder()
                                        .setComponentLoader(context)
                                        .build())
                                .build()),
                    InstrumentSelector.builder().setName("instrument-name").build(),
                    StreamConfig.builder().setName("stream-name").build())
                .build()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void composeYamlViews(boolean resetAggregation) {
    String yaml =
        "file_format: \"1.2\"\n"
            + "meter_provider:\n"
            + "  view_matching_mode/development: composable\n"
            + "  views:\n"
            + "    - selector:\n"
            + "        instrument_name: duration\n"
            + "      stream:\n"
            + "        aggregation:\n"
            + "          explicit_bucket_histogram:\n"
            + "            boundaries:\n"
            + "              - 0.1\n"
            + "              - 0.3\n"
            + "    - selector:\n"
            + "        instrument_name: duration\n"
            + "      stream:\n"
            + "        name: latency\n"
            + (resetAggregation ? "        aggregation:\n          default: {}\n" : "");
    MeterProviderModel model =
        DeclarativeConfiguration.parse(
                new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)))
            .getMeterProvider();
    InMemoryMetricReader reader = InMemoryMetricReader.create();
    SdkMeterProvider provider =
        MeterProviderFactory.getInstance()
            .create(model, context)
            .registerMetricReader(reader)
            .build();
    cleanup.addCloseable(provider);

    provider.get("test").histogramBuilder("duration").build().record(0.2);
    Collection<MetricData> metrics = reader.collectAllMetrics();
    assertThat(metrics).hasSize(1);
    MetricData metric = metrics.iterator().next();
    assertThat(metric.getName()).isEqualTo("latency");
    List<Double> boundaries =
        metric.getHistogramData().getPoints().iterator().next().getBoundaries();
    if (resetAggregation) {
      assertThat(boundaries)
          .isEqualTo(ExplicitBucketHistogramUtils.DEFAULT_HISTOGRAM_BUCKET_BOUNDARIES);
    } else {
      assertThat(boundaries).containsExactly(0.1, 0.3);
    }
  }
}
