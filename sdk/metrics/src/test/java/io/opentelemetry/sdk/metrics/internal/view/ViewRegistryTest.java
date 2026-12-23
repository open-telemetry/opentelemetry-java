/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics.internal.view;

import static io.opentelemetry.api.common.AttributeKey.stringKey;
import static io.opentelemetry.sdk.metrics.internal.view.ViewRegistry.DEFAULT_STREAM;
import static io.opentelemetry.sdk.metrics.internal.view.ViewRegistry.DROP_STREAM;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.netmikey.logunit.api.LogCapturer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.internal.testing.slf4j.SuppressLogger;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.metrics.Aggregation;
import io.opentelemetry.sdk.metrics.ExplicitBucketHistogramOptions;
import io.opentelemetry.sdk.metrics.InstrumentSelector;
import io.opentelemetry.sdk.metrics.InstrumentType;
import io.opentelemetry.sdk.metrics.InstrumentValueType;
import io.opentelemetry.sdk.metrics.export.CardinalityLimitSelector;
import io.opentelemetry.sdk.metrics.export.DefaultAggregationSelector;
import io.opentelemetry.sdk.metrics.internal.debug.SourceInfo;
import io.opentelemetry.sdk.metrics.internal.descriptor.Advice;
import io.opentelemetry.sdk.metrics.internal.descriptor.InstrumentDescriptor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Stream;
import javax.annotation.Nullable;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

class ViewRegistryTest {

  @RegisterExtension LogCapturer logs = LogCapturer.create().captureForType(ViewRegistry.class);

  private static final InstrumentationScopeInfo INSTRUMENTATION_SCOPE_INFO =
      InstrumentationScopeInfo.builder("name")
          .setVersion("version")
          .setSchemaUrl("schema_url")
          .build();

  private static RegisteredView registeredView(
      InstrumentSelector instrumentSelector, StreamConfig config) {
    return RegisteredView.create(instrumentSelector, config, SourceInfo.noSourceInfo());
  }

  @Test
  void findViews_SelectionOnType() {
    RegisteredView registeredView =
        registeredView(
            InstrumentSelector.builder().setType(InstrumentType.COUNTER).build(),
            StreamConfig.builder().setDescription("description").build());
    ViewRegistry viewRegistry =
        ViewRegistry.create(
            DefaultAggregationSelector.getDefault(),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Collections.singletonList(registeredView),
            ViewMatchingMode.INDEPENDENT);

    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "", "", "", InstrumentType.COUNTER, InstrumentValueType.LONG, Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .containsExactly(ResolvedStream.builder().setDescription("description").build());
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
        .isEqualTo(Collections.singletonList(DEFAULT_STREAM));

    assertThat(logs.getEvents()).hasSize(0);
  }

  @Test
  void findViews_SelectionOnUnit() {
    RegisteredView registeredView =
        registeredView(
            InstrumentSelector.builder().setUnit("ms").build(),
            StreamConfig.builder().setDescription("description").build());
    ViewRegistry viewRegistry =
        ViewRegistry.create(
            DefaultAggregationSelector.getDefault(),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Collections.singletonList(registeredView),
            ViewMatchingMode.INDEPENDENT);

    assertThat(
            viewRegistry.findViews(
                InstrumentDescriptor.create(
                    "", "", "ms", InstrumentType.COUNTER, InstrumentValueType.LONG, Advice.empty()),
                INSTRUMENTATION_SCOPE_INFO))
        .containsExactly(ResolvedStream.builder().setDescription("description").build());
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
        .isEqualTo(Collections.singletonList(DEFAULT_STREAM));

    assertThat(logs.getEvents()).hasSize(0);
  }

  @Test
  void findViews_SelectionOnName() {
    RegisteredView registeredView =
        registeredView(
            InstrumentSelector.builder().setName("overridden").build(),
            StreamConfig.builder().setDescription("description").build());
    ViewRegistry viewRegistry =
        ViewRegistry.create(
            DefaultAggregationSelector.getDefault(),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Collections.singletonList(registeredView),
            ViewMatchingMode.INDEPENDENT);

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
        .containsExactly(ResolvedStream.builder().setDescription("description").build());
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
        .isEqualTo(Collections.singletonList(DEFAULT_STREAM));

    assertThat(logs.getEvents()).hasSize(0);
  }

  @Test
  void findViews_MultipleMatchingViews() {
    RegisteredView registeredView1 =
        registeredView(
            InstrumentSelector.builder().setName("overridden").build(),
            StreamConfig.builder().setAggregation(Aggregation.explicitBucketHistogram()).build());
    RegisteredView registeredView2 =
        registeredView(
            InstrumentSelector.builder().setName("*").build(),
            StreamConfig.builder().setAggregation(Aggregation.sum()).build());

    ViewRegistry viewRegistry =
        ViewRegistry.create(
            DefaultAggregationSelector.getDefault(),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Arrays.asList(registeredView1, registeredView2),
            ViewMatchingMode.INDEPENDENT);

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
        .extracting(ResolvedStream::getAggregation)
        .containsExactly(Aggregation.explicitBucketHistogram(), Aggregation.sum());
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
        .containsExactly(ResolvedStream.builder().setAggregation(Aggregation.sum()).build());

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
            StreamConfig.builder().setAggregation(Aggregation.explicitBucketHistogram()).build());
    ViewRegistry viewRegistry =
        ViewRegistry.create(
            DefaultAggregationSelector.getDefault(),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Collections.singletonList(registeredView),
            ViewMatchingMode.INDEPENDENT);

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
        .containsExactly(
            ResolvedStream.builder().setAggregation(Aggregation.explicitBucketHistogram()).build());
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
        .isEqualTo(Collections.singletonList(DEFAULT_STREAM));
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
        .isEqualTo(Collections.singletonList(DEFAULT_STREAM));

    assertThat(logs.getEvents()).hasSize(0);
  }

  @Test
  @SuppressLogger(ViewRegistry.class)
  void findViews_DefaultAggregationSelector() {
    RegisteredView registeredView =
        registeredView(
            InstrumentSelector.builder().setName("overridden").build(),
            StreamConfig.builder().setDescription("description").build());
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
            Collections.singletonList(registeredView),
            ViewMatchingMode.INDEPENDENT);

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
        .isEqualTo(Collections.singletonList(DEFAULT_STREAM));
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
        .containsExactly(ResolvedStream.builder().setDescription("description").build());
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
        .extracting(ResolvedStream::getAggregation)
        .containsExactly(Aggregation.base2ExponentialBucketHistogram());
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
        .isEqualTo(Collections.singletonList(DEFAULT_STREAM));
    logs.assertContains(
        "Instrument default aggregation base2_exponential_bucket_histogram is incompatible with instrument default of type OBSERVABLE_GAUGE");
  }

  @Test
  @SuppressLogger(ViewRegistry.class)
  void findViews_IncompatibleViewIgnored() {
    RegisteredView registeredView =
        registeredView(
            InstrumentSelector.builder().setType(InstrumentType.OBSERVABLE_COUNTER).build(),
            StreamConfig.builder().setAggregation(Aggregation.explicitBucketHistogram()).build());
    ViewRegistry viewRegistry =
        ViewRegistry.create(
            DefaultAggregationSelector.getDefault(),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Collections.singletonList(registeredView),
            ViewMatchingMode.INDEPENDENT);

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
        .isEqualTo(Collections.singletonList(DEFAULT_STREAM));

    logs.assertContains(
        "View aggregation explicit_bucket_histogram is incompatible with instrument test of type OBSERVABLE_COUNTER");
  }

  private static InstrumentDescriptor counter() {
    return InstrumentDescriptor.create(
        "my_counter",
        "desc",
        "1",
        InstrumentType.COUNTER,
        InstrumentValueType.LONG,
        Advice.empty());
  }

  private static InstrumentDescriptor instrument(String name, InstrumentType type, Advice advice) {
    return InstrumentDescriptor.create(name, "", "1", type, InstrumentValueType.DOUBLE, advice);
  }

  private static ResolvedStream onlyStream(ViewRegistry registry, InstrumentDescriptor instrument) {
    List<ResolvedStream> streams = registry.findViews(instrument, INSTRUMENTATION_SCOPE_INFO);
    assertThat(streams).hasSize(1);
    return streams.get(0);
  }

  private static ViewRegistry composableRegistry(List<RegisteredView> views) {
    return ViewRegistry.create(
        DefaultAggregationSelector.getDefault(),
        CardinalityLimitSelector.defaultCardinalityLimitSelector(),
        views,
        ViewMatchingMode.COMPOSABLE);
  }

  private static ViewRegistry composable(
      Aggregation readerAggregation, int readerLimit, StreamConfig... configs) {
    InstrumentSelector selector = InstrumentSelector.builder().setName("*").build();
    List<RegisteredView> views = new ArrayList<>();
    for (StreamConfig config : configs) {
      views.add(registeredView(selector, config));
    }
    return ViewRegistry.create(
        type -> readerAggregation, type -> readerLimit, views, ViewMatchingMode.COMPOSABLE);
  }

  @ParameterizedTest
  @EnumSource(ViewMatchingMode.class)
  void defaults(ViewMatchingMode mode) {
    ViewRegistry registry =
        ViewRegistry.create(
            DefaultAggregationSelector.getDefault(),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Collections.emptyList(),
            mode);
    for (InstrumentType type : InstrumentType.values()) {
      assertThat(onlyStream(registry, instrument("test", type, Advice.empty())))
          .isEqualTo(DEFAULT_STREAM);
    }
    assertThat(logs.getEvents()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(ViewMatchingMode.class)
  @SuppressLogger(ViewRegistry.class)
  void noMatchUsesReaderDefaultsAndAdvice(ViewMatchingMode mode) {
    RegisteredView other =
        registeredView(
            InstrumentSelector.builder().setName("other").build(),
            StreamConfig.builder().setAggregation(Aggregation.drop()).build());
    Aggregation histogram = Aggregation.base2ExponentialBucketHistogram();
    ViewRegistry registry =
        ViewRegistry.create(
            type ->
                type == InstrumentType.HISTOGRAM || type == InstrumentType.OBSERVABLE_GAUGE
                    ? histogram
                    : Aggregation.defaultAggregation(),
            type -> type == InstrumentType.COUNTER ? 50 : 2000,
            Collections.singletonList(other),
            mode);
    Advice advice =
        Advice.builder().setAttributes(Arrays.asList(stringKey("key1"), stringKey("key2"))).build();
    ResolvedStream counter =
        onlyStream(registry, instrument("counter", InstrumentType.COUNTER, advice));
    assertThat(counter.getCardinalityLimit()).isEqualTo(50);
    assertThat(counter.getAggregation()).isEqualTo(Aggregation.defaultAggregation());
    assertAdviceFilter(counter, stringKey("key1"), stringKey("key2"));
    assertThat(
            onlyStream(registry, instrument("histogram", InstrumentType.HISTOGRAM, Advice.empty()))
                .getAggregation())
        .isEqualTo(histogram);
    ResolvedStream gauge =
        onlyStream(registry, instrument("gauge", InstrumentType.OBSERVABLE_GAUGE, advice));
    assertThat(gauge.getAggregation()).isEqualTo(Aggregation.defaultAggregation());
    assertAdviceFilter(gauge, stringKey("key1"), stringKey("key2"));
    logs.assertContains(
        "Instrument default aggregation base2_exponential_bucket_histogram is incompatible with instrument gauge of type OBSERVABLE_GAUGE");
    assertThat(
            onlyStream(
                registry,
                instrument(
                    "opt_in", InstrumentType.COUNTER, Advice.builder().setOptIn(true).build())))
        .isEqualTo(DROP_STREAM);
  }

  @Test
  void independentMatchIgnoresAdviceUnlessEnabled() {
    ViewRegistry registry =
        ViewRegistry.create(
            DefaultAggregationSelector.getDefault(),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Collections.singletonList(
                registeredView(
                    InstrumentSelector.builder().setName("test").build(),
                    StreamConfig.builder().setDescription("view applied").build())),
            ViewMatchingMode.INDEPENDENT);
    Advice advice =
        Advice.builder().setAttributes(Collections.singletonList(stringKey("key1"))).build();
    assertThat(onlyStream(registry, instrument("test", InstrumentType.COUNTER, advice)))
        .isEqualTo(ResolvedStream.builder().setDescription("view applied").build());
  }

  @Test
  @SuppressLogger(ViewRegistry.class)
  void findViews_OptInAndViewEnabled() {
    StreamConfig.Builder enabledViewBuilder = StreamConfig.builder().setDescription("enabled view");
    enabledViewBuilder.setEnabled(true);
    RegisteredView enabledView =
        registeredView(
            InstrumentSelector.builder().setName("opt_in_enabled").build(),
            enabledViewBuilder.build());

    StreamConfig.Builder disabledViewBuilder =
        StreamConfig.builder().setAggregation(Aggregation.sum());
    disabledViewBuilder.setEnabled(false);
    RegisteredView disabledView =
        registeredView(
            InstrumentSelector.builder().setName("disabled_by_view").build(),
            disabledViewBuilder.build());

    StreamConfig.Builder incompatibleDisabledViewBuilder =
        StreamConfig.builder().setAggregation(Aggregation.explicitBucketHistogram());
    incompatibleDisabledViewBuilder.setEnabled(false);
    RegisteredView incompatibleDisabledView =
        registeredView(
            InstrumentSelector.builder().setName("incompatible_disabled").build(),
            incompatibleDisabledViewBuilder.build());

    RegisteredView unsetEnabledView =
        registeredView(
            InstrumentSelector.builder().setName("opt_in_unset_view").build(),
            StreamConfig.builder().setAggregation(Aggregation.sum()).build());

    ViewRegistry viewRegistry =
        ViewRegistry.create(
            DefaultAggregationSelector.getDefault(),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Arrays.asList(enabledView, disabledView, incompatibleDisabledView, unsetEnabledView),
            ViewMatchingMode.INDEPENDENT);

    // OptIn instrument with no matching view gets DROP_STREAM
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
        .isEqualTo(Collections.singletonList(DROP_STREAM));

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
        .containsExactly(
            ResolvedStream.builder().setDescription("enabled view").setEnabled(true).build());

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
        .satisfies(rv -> {
          assertThat(rv.getAggregation()).isEqualTo(Aggregation.drop());
          assertThat(rv.getEnabled()).isNull();
        });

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
        .satisfies(rv -> {
          assertThat(rv.getAggregation()).isEqualTo(Aggregation.drop());
          assertThat(rv.getEnabled()).isFalse();
        });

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
        .isEqualTo(Collections.singletonList(DEFAULT_STREAM));
    logs.assertContains(
        "View aggregation explicit_bucket_histogram is incompatible with instrument incompatible_disabled of type OBSERVABLE_COUNTER");
  }

  private static void assertAdviceFilter(ResolvedStream view, AttributeKey<?>... expectedKeys) {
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

  @Test
  void findComposableViews_AttributeFilterConjunction() {
    RegisteredView policyView =
        registeredView(
            InstrumentSelector.builder().setName("*").build(),
            StreamConfig.builder()
                .setAttributeFilter(
                    new HashSet<>(Arrays.asList("keep1", "keep2", "keep3"))::contains)
                .build());
    RegisteredView serviceView =
        registeredView(
            InstrumentSelector.builder().setName("my_counter").build(),
            StreamConfig.builder()
                .setAttributeFilter(new HashSet<>(Arrays.asList("keep1", "keep2"))::contains)
                .build());

    ViewRegistry viewRegistry = composableRegistry(Arrays.asList(policyView, serviceView));

    List<ResolvedStream> views = viewRegistry.findViews(counter(), INSTRUMENTATION_SCOPE_INFO);

    assertThat(views).hasSize(1);
    Attributes attributes =
        Attributes.builder()
            .put("keep1", "v1")
            .put("keep2", "v2")
            .put("keep3", "v3")
            .put("drop", "v4")
            .build();
    Attributes filtered = views.get(0).getAttributesFilter().apply(attributes);
    assertThat(filtered.asMap()).containsOnlyKeys(stringKey("keep1"), stringKey("keep2"));
  }

  @Test
  void findComposableViews_AttributeFilterOverridesAdvice() {
    RegisteredView view =
        registeredView(
            InstrumentSelector.builder().setName("my_counter").build(),
            StreamConfig.builder()
                .setAttributeFilter(Collections.singleton("custom_key")::contains)
                .build());

    ViewRegistry viewRegistry = composableRegistry(Collections.singletonList(view));

    List<ResolvedStream> views =
        viewRegistry.findViews(
            InstrumentDescriptor.create(
                "my_counter",
                "desc",
                "1",
                InstrumentType.COUNTER,
                InstrumentValueType.LONG,
                Advice.builder()
                    .setAttributes(Collections.singletonList(stringKey("advice_key")))
                    .build()),
            INSTRUMENTATION_SCOPE_INFO);

    assertThat(views).hasSize(1);
    Attributes attributes =
        Attributes.builder().put("custom_key", "v1").put("advice_key", "v2").build();
    Attributes filtered = views.get(0).getAttributesFilter().apply(attributes);
    assertThat(filtered.asMap()).containsOnlyKeys(stringKey("custom_key"));
  }

  @Test
  void findComposableViews_UnspecifiedAttributeFilterPreservesAdvice() {
    RegisteredView view =
        registeredView(
            InstrumentSelector.builder().setName("my_counter").build(),
            StreamConfig.builder().setDescription("custom description").build());

    ViewRegistry viewRegistry = composableRegistry(Collections.singletonList(view));

    List<ResolvedStream> views =
        viewRegistry.findViews(
            InstrumentDescriptor.create(
                "my_counter",
                "desc",
                "1",
                InstrumentType.COUNTER,
                InstrumentValueType.LONG,
                Advice.builder()
                    .setAttributes(Collections.singletonList(stringKey("advice_key")))
                    .build()),
            INSTRUMENTATION_SCOPE_INFO);

    assertThat(views).hasSize(1);
    Attributes attributes =
        Attributes.builder().put("advice_key", "v1").put("other_key", "v2").build();
    Attributes filtered = views.get(0).getAttributesFilter().apply(attributes);
    assertThat(filtered.asMap()).containsOnlyKeys(stringKey("advice_key"));
  }

  @Test
  void findComposableViews_DistinctConfiguredStreamNames() {
    RegisteredView globalPolicy =
        registeredView(
            InstrumentSelector.builder().setName("*").build(),
            StreamConfig.builder()
                .setAttributeFilter(Collections.singleton("allowed_key")::contains)
                .build());
    RegisteredView streamA =
        registeredView(
            InstrumentSelector.builder().setName("my_histogram").build(),
            StreamConfig.builder()
                .setName("histogram.stream_a")
                .setAggregation(Aggregation.sum())
                .build());
    RegisteredView streamB =
        registeredView(
            InstrumentSelector.builder().setName("my_histogram").build(),
            StreamConfig.builder()
                .setName("histogram.stream_b")
                .setAggregation(Aggregation.explicitBucketHistogram())
                .build());

    ViewRegistry viewRegistry = composableRegistry(Arrays.asList(globalPolicy, streamA, streamB));

    List<ResolvedStream> views =
        viewRegistry.findViews(
            InstrumentDescriptor.create(
                "my_histogram",
                "desc",
                "ms",
                InstrumentType.HISTOGRAM,
                InstrumentValueType.DOUBLE,
                Advice.empty()),
            INSTRUMENTATION_SCOPE_INFO);

    assertThat(views).hasSize(2);
    ResolvedStream resA =
        views.stream().filter(v -> "histogram.stream_a".equals(v.getName())).findFirst().get();
    ResolvedStream resB =
        views.stream().filter(v -> "histogram.stream_b".equals(v.getName())).findFirst().get();

    assertThat(resA.getAggregation()).isEqualTo(Aggregation.sum());
    assertThat(resB.getAggregation()).isEqualTo(Aggregation.explicitBucketHistogram());

    Attributes attrs =
        Attributes.builder().put("allowed_key", "v1").put("dropped_key", "v2").build();
    assertThat(resA.getAttributesFilter().apply(attrs).asMap())
        .containsOnlyKeys(stringKey("allowed_key"));
    assertThat(resB.getAttributesFilter().apply(attrs).asMap())
        .containsOnlyKeys(stringKey("allowed_key"));
  }

  @Test
  void findComposableViews_ThreeOrMoreViewsMerged() {
    RegisteredView view1 =
        registeredView(
            InstrumentSelector.builder().setName("my_counter").build(),
            StreamConfig.builder()
                .setAttributeFilter(new HashSet<>(Arrays.asList("a", "b", "c"))::contains)
                .build());
    RegisteredView view2 =
        registeredView(
            InstrumentSelector.builder().setName("my_counter").build(),
            StreamConfig.builder()
                .setAttributeFilter(new HashSet<>(Arrays.asList("b", "c", "d"))::contains)
                .setDescription("composed desc")
                .build());
    RegisteredView view3 =
        registeredView(
            InstrumentSelector.builder().setName("my_counter").build(),
            StreamConfig.builder()
                .setCardinalityLimit(500)
                .setAggregation(Aggregation.sum())
                .build());

    ViewRegistry viewRegistry = composableRegistry(Arrays.asList(view1, view2, view3));

    List<ResolvedStream> views = viewRegistry.findViews(counter(), INSTRUMENTATION_SCOPE_INFO);

    assertThat(views).hasSize(1);
    ResolvedStream composed = views.get(0);
    assertThat(composed.getDescription()).isEqualTo("composed desc");
    assertThat(composed.getCardinalityLimit()).isEqualTo(500);
    assertThat(composed.getAggregation()).isEqualTo(Aggregation.sum());

    Attributes attrs =
        Attributes.builder()
            .put("a", "1")
            .put("b", "2")
            .put("c", "3")
            .put("d", "4")
            .put("e", "5")
            .build();
    assertThat(composed.getAttributesFilter().apply(attrs).asMap())
        .containsOnlyKeys(stringKey("b"), stringKey("c"));
  }

  @Test
  void findComposableViews_CaseInsensitiveStreamNamesGrouped() {
    RegisteredView view1 =
        registeredView(
            InstrumentSelector.builder().setName("my_counter").build(),
            StreamConfig.builder().setName("HttpRequests").setDescription("desc1").build());
    RegisteredView view2 =
        registeredView(
            InstrumentSelector.builder().setName("my_counter").build(),
            StreamConfig.builder().setName("httprequests").setDescription("desc2").build());

    ViewRegistry viewRegistry = composableRegistry(Arrays.asList(view1, view2));

    List<ResolvedStream> views = viewRegistry.findViews(counter(), INSTRUMENTATION_SCOPE_INFO);

    // Both views differing only in case must merge into 1 stream group
    assertThat(views).hasSize(1);
    // Target stream name uses the casing of the last configured view in the group
    assertThat(views.get(0).getName()).isEqualTo("httprequests");
    assertThat(views.get(0).getDescription()).isEqualTo("desc2");
  }

  @Test
  void findComposableViews_MultipleFiltersEqualAcrossInvocations() {
    RegisteredView view1 =
        registeredView(
            InstrumentSelector.builder().setName("my_counter").build(),
            StreamConfig.builder()
                .setAttributeFilter(new HashSet<>(Arrays.asList("a", "b"))::contains)
                .build());
    RegisteredView view2 =
        registeredView(
            InstrumentSelector.builder().setName("my_counter").build(),
            StreamConfig.builder()
                .setAttributeFilter(new HashSet<>(Arrays.asList("b", "c"))::contains)
                .build());

    ViewRegistry viewRegistry = composableRegistry(Arrays.asList(view1, view2));

    InstrumentDescriptor descriptor = counter();

    List<ResolvedStream> views1 = viewRegistry.findViews(descriptor, INSTRUMENTATION_SCOPE_INFO);
    List<ResolvedStream> views2 = viewRegistry.findViews(descriptor, INSTRUMENTATION_SCOPE_INFO);

    assertThat(views1).hasSize(1);
    assertThat(views2).hasSize(1);

    ResolvedStream composedView1 = views1.get(0);
    ResolvedStream composedView2 = views2.get(0);

    // Verify value equality and hashCode contract across separate invocations
    assertThat(composedView1).isEqualTo(composedView2).hasSameHashCodeAs(composedView2);
  }

  @Test
  void findComposableViews_UnicodeStreamNamesDoNotCrash() {
    // Turkish capital I with dot above (\u0130) lowercases to \u0069\u0307 in Locale.ROOT (length 2
    // vs 1)
    String unicodeName = "İ";
    RegisteredView view =
        registeredView(
            InstrumentSelector.builder().setName("my_counter").build(),
            StreamConfig.builder().setName(unicodeName).setDescription("unicode desc").build());

    ViewRegistry viewRegistry = composableRegistry(Collections.singletonList(view));

    List<ResolvedStream> views = viewRegistry.findViews(counter(), INSTRUMENTATION_SCOPE_INFO);

    assertThat(views).hasSize(1);
    assertThat(views.get(0).getName()).isEqualTo(unicodeName);
    assertThat(views.get(0).getDescription()).isEqualTo("unicode desc");
  }

  @Test
  void findComposableViews_UnspecifiedDescriptionRemainsNull() {
    StreamConfig singleView = StreamConfig.builder().setAggregation(Aggregation.sum()).build();
    RegisteredView registered =
        registeredView(InstrumentSelector.builder().setName("my_counter").build(), singleView);

    ViewRegistry viewRegistry = composableRegistry(Collections.singletonList(registered));

    List<ResolvedStream> views =
        viewRegistry.findViews(
            InstrumentDescriptor.create(
                "my_counter",
                "instrument desc",
                "1",
                InstrumentType.COUNTER,
                InstrumentValueType.LONG,
                Advice.empty()),
            INSTRUMENTATION_SCOPE_INFO);

    assertThat(views).hasSize(1);
    assertThat(views.get(0).getDescription()).isNull();
    assertThat(views.get(0).getAggregation()).isEqualTo(singleView.getAggregation());
  }

  @ParameterizedTest
  @MethodSource("composableDropCompositionCases")
  void findComposableViews_ComposingAggregationDrop(
      List<RegisteredView> viewsToRegister,
      Aggregation expectedAggregation,
      @Nullable String expectedDescription,
      boolean filtersAttributes) {
    ViewRegistry viewRegistry = composableRegistry(viewsToRegister);

    List<ResolvedStream> views = viewRegistry.findViews(counter(), INSTRUMENTATION_SCOPE_INFO);

    assertThat(views).hasSize(1);
    ResolvedStream composed = views.get(0);
    assertThat(composed.getAggregation()).isEqualTo(expectedAggregation);
    assertThat(composed.getDescription()).isEqualTo(expectedDescription);
    if (filtersAttributes) {
      Attributes attrs = Attributes.builder().put("k1", "v1").put("drop_me", "v2").build();
      assertThat(composed.getAttributesFilter().apply(attrs).asMap())
          .containsOnlyKeys(stringKey("k1"));
    }
  }

  private static Stream<Arguments> composableDropCompositionCases() {
    InstrumentSelector selector = InstrumentSelector.builder().setName("my_counter").build();
    return Stream.of(
        Arguments.argumentSet(
            "drop overridden by subsequent sum",
            Arrays.asList(
                registeredView(
                    selector, StreamConfig.builder().setAggregation(Aggregation.drop()).build()),
                registeredView(
                    selector,
                    StreamConfig.builder()
                        .setAggregation(Aggregation.sum())
                        .setDescription("kept")
                        .build())),
            Aggregation.sum(),
            "kept",
            false),
        Arguments.argumentSet(
            "sum overridden by subsequent drop",
            Arrays.asList(
                registeredView(
                    selector, StreamConfig.builder().setAggregation(Aggregation.sum()).build()),
                registeredView(
                    selector,
                    StreamConfig.builder()
                        .setAggregation(Aggregation.drop())
                        .setDescription("dropped")
                        .build())),
            Aggregation.drop(),
            "dropped",
            false),
        Arguments.argumentSet(
            "drop preserved when subsequent view sets metadata and filter only",
            Arrays.asList(
                registeredView(
                    selector, StreamConfig.builder().setAggregation(Aggregation.drop()).build()),
                registeredView(
                    selector,
                    StreamConfig.builder()
                        .setDescription("metadata only")
                        .setAttributeFilter(Collections.singleton("k1")::contains)
                        .build())),
            Aggregation.drop(),
            "metadata only",
            true));
  }

  @Test
  void findComposableViews_AggregationDropNamedStreamIsolation() {
    RegisteredView droppedStream =
        registeredView(
            InstrumentSelector.builder().setName("my_counter").build(),
            StreamConfig.builder()
                .setName("stream.dropped")
                .setAggregation(Aggregation.drop())
                .build());
    RegisteredView activeStream =
        registeredView(
            InstrumentSelector.builder().setName("my_counter").build(),
            StreamConfig.builder()
                .setName("stream.active")
                .setAggregation(Aggregation.sum())
                .build());

    ViewRegistry viewRegistry = composableRegistry(Arrays.asList(droppedStream, activeStream));

    List<ResolvedStream> views = viewRegistry.findViews(counter(), INSTRUMENTATION_SCOPE_INFO);

    assertThat(views).hasSize(2);
    assertThat(views)
        .anySatisfy(rv -> {
          assertThat(rv.getName()).isEqualTo("stream.dropped");
          assertThat(rv.getAggregation()).isEqualTo(Aggregation.drop());
        })
        .anySatisfy(rv -> {
          assertThat(rv.getName()).isEqualTo("stream.active");
          assertThat(rv.getAggregation()).isEqualTo(Aggregation.sum());
        });
  }

  @ParameterizedTest
  @MethodSource("settingCases")
  void composedSettings(
      Aggregation expected, int limit, String description, StreamConfig[] configs) {
    ViewRegistry registry = composable(Aggregation.defaultAggregation(), 42, configs);
    ResolvedStream stream =
        onlyStream(registry, instrument("duration", InstrumentType.HISTOGRAM, Advice.empty()));
    assertThat(stream.getAggregation()).isEqualTo(expected);
    assertThat(stream.getCardinalityLimit()).isEqualTo(limit);
    assertThat(stream.getDescription()).isEqualTo(description);
  }

  private static Stream<Arguments> settingCases() {
    Aggregation exponential = Aggregation.base2ExponentialBucketHistogram();
    Aggregation explicit = Aggregation.explicitBucketHistogram();
    StreamConfig first =
        StreamConfig.builder()
            .setDescription("first")
            .setAggregation(exponential)
            .setCardinalityLimit(100)
            .build();
    StreamConfig description = StreamConfig.builder().setDescription("updated").build();
    return Stream.of(
        Arguments.argumentSet(
            "omitted settings inherit reader defaults",
            Aggregation.defaultAggregation(),
            42,
            "updated",
            new StreamConfig[] {description}),
        Arguments.argumentSet(
            "description alone preserves both settings",
            exponential,
            100,
            "updated",
            new StreamConfig[] {first, description}),
        Arguments.argumentSet(
            "later aggregation overrides only aggregation",
            explicit,
            100,
            "first",
            new StreamConfig[] {first, StreamConfig.builder().setAggregation(explicit).build()}),
        Arguments.argumentSet(
            "later limit and description override earlier values",
            exponential,
            500,
            "updated",
            new StreamConfig[] {
              first,
              StreamConfig.builder().setDescription("updated").setCardinalityLimit(500).build()
            }),
        Arguments.argumentSet(
            "explicit default resets aggregation",
            Aggregation.defaultAggregation(),
            100,
            "first",
            new StreamConfig[] {
              first, StreamConfig.builder().setAggregation(Aggregation.defaultAggregation()).build()
            }),
        Arguments.argumentSet(
            "explicit default resets limit",
            exponential,
            2000,
            "first",
            new StreamConfig[] {first, StreamConfig.builder().setCardinalityLimit(2000).build()}));
  }

  @ParameterizedTest
  @MethodSource("compatibilityCases")
  @SuppressLogger(ViewRegistry.class)
  void aggregationFallback(
      InstrumentType type,
      Aggregation reader,
      Aggregation expected,
      int warnings,
      String warning,
      StreamConfig[] configs) {
    ResolvedStream stream =
        onlyStream(composable(reader, 2000, configs), instrument("test", type, Advice.empty()));
    assertThat(stream.getAggregation()).isEqualTo(expected);
    assertThat(logs.getEvents()).hasSize(warnings);
    logs.getEvents().forEach(event -> assertThat(event.getMessage()).contains(warning));
  }

  private static Stream<Arguments> compatibilityCases() {
    Aggregation defaults = Aggregation.defaultAggregation();
    Aggregation histogram = Aggregation.base2ExponentialBucketHistogram();
    StreamConfig metadata = StreamConfig.builder().setDescription("custom").build();
    StreamConfig sum = StreamConfig.builder().setAggregation(Aggregation.sum()).build();
    StreamConfig incompatible =
        StreamConfig.builder().setAggregation(Aggregation.lastValue()).build();
    String warning =
        "View aggregation last_value is incompatible with instrument test of type COUNTER";
    return Stream.of(
        Arguments.argumentSet(
            "prefer earlier compatible aggregation",
            InstrumentType.COUNTER,
            defaults,
            Aggregation.sum(),
            1,
            warning,
            new StreamConfig[] {sum, incompatible}),
        Arguments.argumentSet(
            "warn for each incompatible view",
            InstrumentType.COUNTER,
            defaults,
            defaults,
            2,
            warning,
            new StreamConfig[] {incompatible, incompatible}),
        Arguments.argumentSet(
            "omission inherits reader aggregation",
            InstrumentType.HISTOGRAM,
            histogram,
            histogram,
            0,
            "",
            new StreamConfig[] {metadata}),
        Arguments.argumentSet(
            "incompatible view falls back to reader",
            InstrumentType.COUNTER,
            Aggregation.sum(),
            Aggregation.sum(),
            1,
            warning,
            new StreamConfig[] {metadata, incompatible}),
        Arguments.argumentSet(
            "incompatible reader falls back to SDK",
            InstrumentType.UP_DOWN_COUNTER,
            Aggregation.explicitBucketHistogram(),
            defaults,
            1,
            "Instrument default aggregation explicit_bucket_histogram is incompatible with instrument test of type UP_DOWN_COUNTER",
            new StreamConfig[] {metadata}));
  }

  @ParameterizedTest
  @MethodSource("optInCases")
  @SuppressLogger(ViewRegistry.class)
  void composedOptIn(boolean optIn, Aggregation expected, StreamConfig[] configs) {
    Advice advice =
        Advice.builder()
            .setOptIn(optIn)
            .setAttributes(Collections.singletonList(stringKey("advice_key")))
            .build();
    ResolvedStream stream =
        onlyStream(
            composable(Aggregation.defaultAggregation(), 2000, configs),
            instrument("test", InstrumentType.COUNTER, advice));
    assertThat(stream.getAggregation()).isEqualTo(expected);
    if (!expected.equals(Aggregation.drop())) {
      assertAdviceFilter(stream, stringKey("advice_key"));
    }
    assertThat(logs.getEvents()).isEmpty();
  }

  private static Stream<Arguments> optInCases() {
    StreamConfig enabled = StreamConfig.builder().setEnabled(true).build();
    StreamConfig disabled =
        StreamConfig.builder().setEnabled(false).setAggregation(Aggregation.sum()).build();
    StreamConfig sum = StreamConfig.builder().setAggregation(Aggregation.sum()).build();
    StreamConfig drop = StreamConfig.builder().setAggregation(Aggregation.drop()).build();
    return Stream.of(
        Arguments.argumentSet(
            "opt-in requires explicit enablement",
            true,
            Aggregation.drop(),
            new StreamConfig[] {StreamConfig.builder().setDescription("custom").build(), sum}),
        Arguments.argumentSet(
            "omission preserves enablement and advice",
            true,
            Aggregation.sum(),
            new StreamConfig[] {enabled, sum}),
        Arguments.argumentSet(
            "later disable wins", true, Aggregation.drop(), new StreamConfig[] {enabled, disabled}),
        Arguments.argumentSet(
            "later enable restores sum",
            false,
            Aggregation.sum(),
            new StreamConfig[] {disabled, enabled}),
        Arguments.argumentSet(
            "enable does not undo explicit drop",
            false,
            Aggregation.drop(),
            new StreamConfig[] {drop, enabled}));
  }

  @Test
  @SuppressLogger(ViewRegistry.class)
  void incompatibleAggregationStillAppliesDisabledFlag() {
    StreamConfig disabled =
        StreamConfig.builder()
            .setEnabled(false)
            .setAggregation(Aggregation.explicitBucketHistogram())
            .build();
    ResolvedStream stream =
        onlyStream(
            composable(Aggregation.defaultAggregation(), 2000, disabled),
            instrument("test", InstrumentType.OBSERVABLE_COUNTER, Advice.empty()));
    assertThat(stream.getAggregation()).isEqualTo(Aggregation.drop());
    logs.assertContains(
        "View aggregation explicit_bucket_histogram is incompatible with instrument test of type OBSERVABLE_COUNTER");
  }

  @Test
  void composableViewsReuseReaderAggregationAcrossRegistrations() {
    ViewRegistry registry =
        ViewRegistry.create(
            type ->
                Aggregation.explicitBucketHistogram(
                    ExplicitBucketHistogramOptions.builder()
                        .setBucketBoundaries(Arrays.asList(0.1, 0.3))
                        .build()),
            CardinalityLimitSelector.defaultCardinalityLimitSelector(),
            Collections.singletonList(
                registeredView(
                    InstrumentSelector.builder().setName("*").build(),
                    StreamConfig.builder().setDescription("custom").build())),
            ViewMatchingMode.COMPOSABLE);
    InstrumentDescriptor descriptor =
        InstrumentDescriptor.create(
            "duration",
            "",
            "s",
            InstrumentType.HISTOGRAM,
            InstrumentValueType.DOUBLE,
            Advice.empty());

    ResolvedStream first = registry.findViews(descriptor, INSTRUMENTATION_SCOPE_INFO).get(0);
    ResolvedStream second = registry.findViews(descriptor, INSTRUMENTATION_SCOPE_INFO).get(0);

    assertThat(first.getAggregation()).isSameAs(second.getAggregation());
  }
}
