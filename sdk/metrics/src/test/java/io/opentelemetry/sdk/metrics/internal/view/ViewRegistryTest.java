/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics.internal.view;

import static io.opentelemetry.api.common.AttributeKey.stringKey;
import static io.opentelemetry.sdk.metrics.internal.view.ViewRegistry.DEFAULT_REGISTERED_VIEW;
import static io.opentelemetry.sdk.metrics.internal.view.ViewRegistry.DROP_REGISTERED_VIEW;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.netmikey.logunit.api.LogCapturer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.internal.testing.slf4j.SuppressLogger;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.metrics.Aggregation;
import io.opentelemetry.sdk.metrics.InstrumentSelector;
import io.opentelemetry.sdk.metrics.InstrumentType;
import io.opentelemetry.sdk.metrics.InstrumentValueType;
import io.opentelemetry.sdk.metrics.View;
import io.opentelemetry.sdk.metrics.ViewBuilder;
import io.opentelemetry.sdk.metrics.export.CardinalityLimitSelector;
import io.opentelemetry.sdk.metrics.export.DefaultAggregationSelector;
import io.opentelemetry.sdk.metrics.internal.SdkMeterProviderUtil;
import io.opentelemetry.sdk.metrics.internal.debug.SourceInfo;
import io.opentelemetry.sdk.metrics.internal.descriptor.Advice;
import io.opentelemetry.sdk.metrics.internal.descriptor.InstrumentDescriptor;
import io.opentelemetry.sdk.metrics.internal.state.MetricStorage;
import java.util.Arrays;
import java.util.Collections;
import javax.annotation.Nullable;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class ViewRegistryTest {

  @RegisterExtension LogCapturer logs = LogCapturer.create().captureForType(ViewRegistry.class);

  private static final InstrumentationScopeInfo INSTRUMENTATION_SCOPE_INFO =
      InstrumentationScopeInfo.builder("name")
          .setVersion("version")
          .setSchemaUrl("schema_url")
          .build();

  private static RegisteredView registeredView(InstrumentSelector instrumentSelector, View view) {
    return registeredView(instrumentSelector, view, null);
  }

  private static RegisteredView registeredView(
      InstrumentSelector instrumentSelector, View view, @Nullable Boolean enabled) {
    return RegisteredView.create(
        instrumentSelector,
        view,
        AttributesFilters.ALLOW_ALL,
        MetricStorage.DEFAULT_MAX_CARDINALITY,
        SourceInfo.fromCurrentStack(),
        enabled);
  }

  @Test
  void findViews_SelectionOnType() {
    RegisteredView registeredView =
        registeredView(
            InstrumentSelector.builder().setType(InstrumentType.COUNTER).build(),
            View.builder().setDescription("description").build());
    ViewRegistry viewRegistry =
        ViewRegistry.create(
            DefaultAggregationSelector.getDefault(),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Collections.singletonList(registeredView));

    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "", "", "", InstrumentType.COUNTER, InstrumentValueType.LONG, Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(registeredView));
    // this one doesn't match, so it gets the default still.
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "",
                    "",
                    "",
                    InstrumentType.UP_DOWN_COUNTER,
                    InstrumentValueType.LONG,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DEFAULT_REGISTERED_VIEW));

    assertThat(logs.getEvents()).hasSize(0);
  }

  @Test
  void findViews_SelectionOnUnit() {
    RegisteredView registeredView =
        registeredView(
            InstrumentSelector.builder().setUnit("ms").build(),
            View.builder().setDescription("description").build());
    ViewRegistry viewRegistry =
        ViewRegistry.create(
            DefaultAggregationSelector.getDefault(),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Collections.singletonList(registeredView));

    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "", "", "ms", InstrumentType.COUNTER, InstrumentValueType.LONG, Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(registeredView));
    // this one doesn't match, so it gets the default still.
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "",
                    "",
                    "",
                    InstrumentType.UP_DOWN_COUNTER,
                    InstrumentValueType.LONG,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DEFAULT_REGISTERED_VIEW));

    assertThat(logs.getEvents()).hasSize(0);
  }

  @Test
  void findViews_SelectionOnName() {
    RegisteredView registeredView =
        registeredView(
            InstrumentSelector.builder().setName("overridden").build(),
            View.builder().setDescription("description").build());
    ViewRegistry viewRegistry =
        ViewRegistry.create(
            DefaultAggregationSelector.getDefault(),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Collections.singletonList(registeredView));

    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "overridden",
                    "",
                    "",
                    InstrumentType.COUNTER,
                    InstrumentValueType.LONG,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(registeredView));
    // this one doesn't match, so it gets the default still.
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "default",
                    "",
                    "",
                    InstrumentType.COUNTER,
                    InstrumentValueType.LONG,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DEFAULT_REGISTERED_VIEW));

    assertThat(logs.getEvents()).hasSize(0);
  }

  @Test
  void findViews_MultipleMatchingViews() {
    RegisteredView registeredView1 =
        registeredView(
            InstrumentSelector.builder().setName("overridden").build(),
            View.builder().setAggregation(Aggregation.explicitBucketHistogram()).build());
    RegisteredView registeredView2 =
        registeredView(
            InstrumentSelector.builder().setName("*").build(),
            View.builder().setAggregation(Aggregation.sum()).build());

    ViewRegistry viewRegistry =
        ViewRegistry.create(
            DefaultAggregationSelector.getDefault(),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Arrays.asList(registeredView1, registeredView2));

    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "overridden",
                    "",
                    "",
                    InstrumentType.COUNTER,
                    InstrumentValueType.LONG,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Arrays.asList(registeredView1, registeredView2));
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "default",
                    "",
                    "",
                    InstrumentType.COUNTER,
                    InstrumentValueType.LONG,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(registeredView2));

    assertThat(logs.getEvents()).hasSize(0);
  }

  @Test
  void findViews_SelectionTypeAndName() {
    RegisteredView registeredView =
        registeredView(
            InstrumentSelector.builder()
                .setType(InstrumentType.COUNTER)
                .setName("overrides")
                .build(),
            View.builder().setAggregation(Aggregation.explicitBucketHistogram()).build());
    ViewRegistry viewRegistry =
        ViewRegistry.create(
            DefaultAggregationSelector.getDefault(),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Collections.singletonList(registeredView));

    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "overrides",
                    "",
                    "",
                    InstrumentType.COUNTER,
                    InstrumentValueType.LONG,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(registeredView));
    // this one doesn't match, so it gets the default still.
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "overrides",
                    "",
                    "",
                    InstrumentType.UP_DOWN_COUNTER,
                    InstrumentValueType.LONG,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DEFAULT_REGISTERED_VIEW));
    // this one doesn't match, so it gets the default still.
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "default",
                    "",
                    "",
                    InstrumentType.COUNTER,
                    InstrumentValueType.LONG,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DEFAULT_REGISTERED_VIEW));

    assertThat(logs.getEvents()).hasSize(0);
  }

  @Test
  @SuppressLogger(ViewRegistry.class)
  void findViews_DefaultAggregationSelector() {
    RegisteredView registeredView =
        registeredView(
            InstrumentSelector.builder().setName("overridden").build(),
            View.builder().setDescription("description").build());
    // Configure a default aggregation selector that defaults to exponential histogram aggregation
    // for histogram and gauge instruments. Note, gauges are incompatible with exponential
    // histograms.
    DefaultAggregationSelector defaultAggregationSelector =
        instrumentType ->
            instrumentType == InstrumentType.HISTOGRAM
                    || instrumentType == InstrumentType.OBSERVABLE_GAUGE
                ? Aggregation.base2ExponentialBucketHistogram()
                : Aggregation.defaultAggregation();

    ViewRegistry viewRegistry =
        ViewRegistry.create(
            defaultAggregationSelector,
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Collections.singletonList(registeredView));

    // Counter instrument should result in default view
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "test",
                    "",
                    "",
                    InstrumentType.COUNTER,
                    InstrumentValueType.DOUBLE,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DEFAULT_REGISTERED_VIEW));
    // Histogram instrument named overridden should match the registered view, for which the
    // aggregation is explicit bucket histogram
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "overridden",
                    "",
                    "",
                    InstrumentType.HISTOGRAM,
                    InstrumentValueType.DOUBLE,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(registeredView));
    // Histogram instrument named default should match no views, and should receive a default view
    // with the exponential histogram aggregation as dictated by the default aggregation
    // selector
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "default",
                    "",
                    "",
                    InstrumentType.HISTOGRAM,
                    InstrumentValueType.DOUBLE,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(
            Collections.singletonList(
                registeredView(
                    InstrumentSelector.builder().setName("*").build(),
                    View.builder()
                        .setAggregation(Aggregation.base2ExponentialBucketHistogram())
                        .build())));
    // At this point, no warning logs should have been produced.
    assertThat(logs.getEvents()).hasSize(0);
    // Gauge instrument matches no views, and should receive a default view with the exponential
    // histogram aggregation as dictated by the default aggregation selector. However, gauge is
    // incompatible with exponential histogram aggregation and the default view should be returned.
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "default",
                    "",
                    "",
                    InstrumentType.OBSERVABLE_GAUGE,
                    InstrumentValueType.DOUBLE,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DEFAULT_REGISTERED_VIEW));
    logs.assertContains(
        "Instrument default aggregation base2_exponential_bucket_histogram is incompatible with instrument default of type OBSERVABLE_GAUGE");
  }

  @Test
  @SuppressLogger(ViewRegistry.class)
  void findViews_IncompatibleViewIgnored() {
    RegisteredView registeredView =
        registeredView(
            InstrumentSelector.builder().setType(InstrumentType.OBSERVABLE_COUNTER).build(),
            View.builder().setAggregation(Aggregation.explicitBucketHistogram()).build());
    ViewRegistry viewRegistry =
        ViewRegistry.create(
            DefaultAggregationSelector.getDefault(),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Collections.singletonList(registeredView));

    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "test",
                    "",
                    "",
                    InstrumentType.OBSERVABLE_COUNTER,
                    InstrumentValueType.LONG,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DEFAULT_REGISTERED_VIEW));

    logs.assertContains(
        "View aggregation explicit_bucket_histogram is incompatible with instrument test of type OBSERVABLE_COUNTER");
  }

  @Test
  void defaults() {
    ViewRegistry viewRegistry = ViewRegistry.create();
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "", "", "", InstrumentType.COUNTER, InstrumentValueType.LONG, Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DEFAULT_REGISTERED_VIEW));
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "",
                    "",
                    "",
                    InstrumentType.UP_DOWN_COUNTER,
                    InstrumentValueType.LONG,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DEFAULT_REGISTERED_VIEW));
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "", "", "", InstrumentType.HISTOGRAM, InstrumentValueType.LONG, Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DEFAULT_REGISTERED_VIEW));
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "",
                    "",
                    "",
                    InstrumentType.OBSERVABLE_COUNTER,
                    InstrumentValueType.LONG,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DEFAULT_REGISTERED_VIEW));
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "",
                    "",
                    "",
                    InstrumentType.OBSERVABLE_GAUGE,
                    InstrumentValueType.LONG,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DEFAULT_REGISTERED_VIEW));
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "",
                    "",
                    "",
                    InstrumentType.OBSERVABLE_UP_DOWN_COUNTER,
                    InstrumentValueType.LONG,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DEFAULT_REGISTERED_VIEW));

    assertThat(logs.getEvents()).hasSize(0);
  }

  @Test
  @SuppressLogger(ViewRegistry.class)
  void findViews_ApplyAdvice() {
    // use incompatible aggregation for histogram
    DefaultAggregationSelector aggregationSelector =
        instrumentType ->
            instrumentType == InstrumentType.HISTOGRAM
                ? Aggregation.lastValue()
                : Aggregation.defaultAggregation();

    RegisteredView registeredView =
        registeredView(
            InstrumentSelector.builder().setName("test").build(),
            View.builder().setDescription("view applied").build());
    ViewRegistry viewRegistry =
        ViewRegistry.create(
            aggregationSelector,
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Collections.singletonList(registeredView));

    // A matching view with no attribute filter inherits the instrument's advice.
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "test",
                    "",
                    "",
                    InstrumentType.COUNTER,
                    InstrumentValueType.DOUBLE,
                    Advice.builder()
                        .setAttributes(Arrays.asList(stringKey("key1"), stringKey("key2")))
                        .build()),
                INSTRUMENTATION_SCOPE_INFO))
        .singleElement()
        .satisfies(
            view -> assertAdviceFilter(view, registeredView, stringKey("key1"), stringKey("key2")));

    // If there is no matching view and attributes advice was defined, use it
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "advice",
                    "",
                    "",
                    InstrumentType.COUNTER,
                    InstrumentValueType.DOUBLE,
                    Advice.builder()
                        .setAttributes(Arrays.asList(stringKey("key1"), stringKey("key2")))
                        .build()),
                INSTRUMENTATION_SCOPE_INFO))
        .hasSize(1)
        .element(0)
        .satisfies(view ->
            assertAdviceFilter(
                view, DEFAULT_REGISTERED_VIEW, stringKey("key1"), stringKey("key2")));

    // If there is no matching view and attributes advice was defined, use it - incompatible
    // aggregation case
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "histogram_advice",
                    "",
                    "",
                    InstrumentType.HISTOGRAM,
                    InstrumentValueType.DOUBLE,
                    Advice.builder()
                        .setAttributes(Arrays.asList(stringKey("key1"), stringKey("key2")))
                        .build()),
                INSTRUMENTATION_SCOPE_INFO))
        .hasSize(1)
        .element(0)
        .satisfies(view ->
            assertAdviceFilter(
                view, DEFAULT_REGISTERED_VIEW, stringKey("key1"), stringKey("key2")));

    // if advice is not defined, use the default view
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "advice",
                    "",
                    "",
                    InstrumentType.COUNTER,
                    InstrumentValueType.DOUBLE,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DEFAULT_REGISTERED_VIEW));
  }

  @Test
  @SuppressLogger(ViewRegistry.class)
  void findViews_OptInAndViewEnabled() {
    ViewBuilder enabledViewBuilder = View.builder().setDescription("enabled view");
    SdkMeterProviderUtil.setEnabled(enabledViewBuilder, /* enabled= */ true);
    RegisteredView enabledView =
        registeredView(
            InstrumentSelector.builder().setName("opt_in_enabled").build(),
            enabledViewBuilder.build(),
            /* enabled= */ true);

    ViewBuilder disabledViewBuilder = View.builder().setAggregation(Aggregation.sum());
    SdkMeterProviderUtil.setEnabled(disabledViewBuilder, /* enabled= */ false);
    RegisteredView disabledView =
        registeredView(
            InstrumentSelector.builder().setName("disabled_by_view").build(),
            disabledViewBuilder.build(),
            /* enabled= */ false);

    ViewBuilder incompatibleDisabledViewBuilder =
        View.builder().setAggregation(Aggregation.explicitBucketHistogram());
    SdkMeterProviderUtil.setEnabled(incompatibleDisabledViewBuilder, /* enabled= */ false);
    RegisteredView incompatibleDisabledView =
        registeredView(
            InstrumentSelector.builder().setName("incompatible_disabled").build(),
            incompatibleDisabledViewBuilder.build(),
            /* enabled= */ false);

    RegisteredView unsetEnabledView =
        registeredView(
            InstrumentSelector.builder().setName("opt_in_unset_view").build(),
            View.builder().setAggregation(Aggregation.sum()).build(),
            /* enabled= */ null);

    ViewRegistry viewRegistry =
        ViewRegistry.create(
            DefaultAggregationSelector.getDefault(),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Arrays.asList(enabledView, disabledView, incompatibleDisabledView, unsetEnabledView));

    // OptIn instrument with no matching view gets DROP_REGISTERED_VIEW
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "opt_in_no_view",
                    "",
                    "",
                    InstrumentType.COUNTER,
                    InstrumentValueType.LONG,
                    Advice.builder().setOptIn(true).build()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DROP_REGISTERED_VIEW));

    // OptIn instrument matching a view with enabled=true is enabled
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "opt_in_enabled",
                    "",
                    "",
                    InstrumentType.COUNTER,
                    InstrumentValueType.LONG,
                    Advice.builder().setOptIn(true).build()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(enabledView));

    // OptIn instrument matching a view without enabled=true gets drop aggregation
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "opt_in_unset_view",
                    "",
                    "",
                    InstrumentType.COUNTER,
                    InstrumentValueType.LONG,
                    Advice.builder().setOptIn(true).build()),
                INSTRUMENTATION_SCOPE_INFO))
        .hasSize(1)
        .element(0)
        .satisfies(rv -> assertThat(rv.getView().getAggregation()).isEqualTo(Aggregation.drop()));

    // Non-OptIn instrument matching a view with enabled=false gets drop aggregation regardless of
    // view's aggregation
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "disabled_by_view",
                    "",
                    "",
                    InstrumentType.COUNTER,
                    InstrumentValueType.LONG,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .hasSize(1)
        .element(0)
        .satisfies(rv -> assertThat(rv.getView().getAggregation()).isEqualTo(Aggregation.drop()));

    // Incompatible view with enabled=false still logs a warning and is ignored
    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "incompatible_disabled",
                    "",
                    "",
                    InstrumentType.OBSERVABLE_COUNTER,
                    InstrumentValueType.LONG,
                    Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .isEqualTo(Collections.singletonList(DEFAULT_REGISTERED_VIEW));
    logs.assertContains(
        "View aggregation explicit_bucket_histogram is incompatible with instrument incompatible_disabled of type OBSERVABLE_COUNTER");
  }

  private static void assertAdviceFilter(
      RegisteredView view, RegisteredView base, AttributeKey<?>... expectedKeys) {
    assertThat(view)
        .as("is the same as the original view, except the attributes filter")
        .usingRecursiveComparison()
        .withStrictTypeChecking()
        .ignoringFields("attributesFilter")
        .isEqualTo(base);
    // The advice filter uses FilteredAttributes.create under the hood; verify by applying it to a
    // superset of attributes and checking the retained keys.
    AttributesBuilder builder = Attributes.builder();
    for (AttributeKey<?> key : expectedKeys) {
      builder.put(key.getKey(), "v");
    }
    builder.put("extra", "drop");
    Attributes filtered = view.getAttributesFilter().apply(builder.build());
    assertThat(filtered.asMap().keySet())
        .asInstanceOf(InstanceOfAssertFactories.collection(AttributeKey.class))
        .containsExactlyInAnyOrder(expectedKeys);
  }
}
