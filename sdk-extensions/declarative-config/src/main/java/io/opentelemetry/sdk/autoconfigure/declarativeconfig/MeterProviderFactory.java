/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import static io.opentelemetry.sdk.autoconfigure.declarativeconfig.FileConfigUtil.requireNonNull;

import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.ExemplarFilterModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.MeterProviderModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.MetricReaderModel;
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
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.SdkMeterProviderBuilder;
import io.opentelemetry.sdk.metrics.export.CardinalityLimitSelector;
import io.opentelemetry.sdk.metrics.internal.MeterConfig;
import io.opentelemetry.sdk.metrics.internal.SdkMeterProviderUtil;
import io.opentelemetry.sdk.metrics.internal.view.ViewMatchingMode;
import java.util.List;

final class MeterProviderFactory implements Factory<MeterProviderModel, SdkMeterProviderBuilder> {

  private static final MeterProviderFactory INSTANCE = new MeterProviderFactory();

  private MeterProviderFactory() {}

  static MeterProviderFactory getInstance() {
    return INSTANCE;
  }

  @Override
  public SdkMeterProviderBuilder create(
      MeterProviderModel model, DeclarativeConfigContext context) {
    SdkMeterProviderBuilder builder = SdkMeterProvider.builder();

    List<MetricReaderModel> readerModels = model.getReaders();
    if (readerModels != null) {
      readerModels.forEach(readerModel -> {
        MetricReaderAndCardinalityLimits readerAndCardinalityLimits =
            MetricReaderFactory.getInstance().create(readerModel, context);
        CardinalityLimitSelector cardinalityLimits =
            readerAndCardinalityLimits.getCardinalityLimitsSelector();
        if (cardinalityLimits == null) {
          builder.registerMetricReader(readerAndCardinalityLimits.getMetricReader());
        } else {
          builder.registerMetricReader(
              readerAndCardinalityLimits.getMetricReader(), cardinalityLimits);
        }
      });
    }

    List<ViewModel> viewModels = model.getViews();
    if (viewModels != null) {
      viewModels.forEach(viewModel -> {
        ViewSelectorModel selector = requireNonNull(viewModel.getSelector(), "view selector");
        ViewStreamModel stream = requireNonNull(viewModel.getStream(), "view stream");
        SdkMeterProviderUtil.registerStream(
            builder,
            InstrumentSelectorFactory.getInstance().create(selector, context),
            ViewFactory.getInstance().create(stream, context));
      });
    }

    ExperimentalMeterConfiguratorModel meterConfiguratorModel =
        MeterProviderModelAccessor.getMeterConfigurator(model);
    if (meterConfiguratorModel != null) {
      ExperimentalMeterConfigModel defaultConfigModel = meterConfiguratorModel.getDefaultConfig();
      ScopeConfiguratorBuilder<MeterConfig> configuratorBuilder = ScopeConfigurator.builder();
      if (defaultConfigModel != null) {
        configuratorBuilder.setDefault(
            MeterConfigFactory.INSTANCE.create(defaultConfigModel, context));
      }
      List<ExperimentalMeterMatcherAndConfigModel> meterMatcherAndConfigs =
          meterConfiguratorModel.getMeters();
      if (meterMatcherAndConfigs != null) {
        for (ExperimentalMeterMatcherAndConfigModel meterMatcherAndConfig :
            meterMatcherAndConfigs) {
          String name = requireNonNull(meterMatcherAndConfig.getName(), "meter matcher name");
          ExperimentalMeterConfigModel config = meterMatcherAndConfig.getConfig();
          if (name == null || config == null) {
            continue;
          }
          configuratorBuilder.addCondition(
              ScopeConfiguratorBuilder.nameMatchesGlob(name),
              MeterConfigFactory.INSTANCE.create(config, context));
        }
      }
      SdkMeterProviderUtil.setMeterConfigurator(builder, configuratorBuilder.build());
    }

    ExperimentalViewMatchingModeModel viewMatchingModeModel =
        MeterProviderModelAccessor.getViewMatchingMode(model);
    if (viewMatchingModeModel != null) {
      ViewMatchingMode viewMatchingMode =
          viewMatchingModeModel == ExperimentalViewMatchingModeModel.COMPOSABLE
              ? ViewMatchingMode.COMPOSABLE
              : ViewMatchingMode.INDEPENDENT;
      SdkMeterProviderUtil.setViewMatchingMode(builder, viewMatchingMode);
    }

    ExemplarFilterModel exemplarFilterModel = model.getExemplarFilter();
    if (exemplarFilterModel != null) {
      builder.setExemplarFilter(
          ExemplarFilterFactory.getInstance().create(exemplarFilterModel, context));
    }

    return builder;
  }

  private static class MeterConfigFactory
      implements Factory<ExperimentalMeterConfigModel, MeterConfig> {

    private static final MeterConfigFactory INSTANCE = new MeterConfigFactory();

    @Override
    public MeterConfig create(
        ExperimentalMeterConfigModel model, DeclarativeConfigContext context) {
      if (model.getEnabled() != null && !model.getEnabled()) {
        return MeterConfig.disabled();
      }
      return MeterConfig.defaultConfig();
    }
  }
}
