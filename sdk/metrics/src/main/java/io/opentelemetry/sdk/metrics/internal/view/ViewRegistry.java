/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics.internal.view;

import static java.util.Objects.requireNonNull;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.common.internal.GlobUtil;
import io.opentelemetry.sdk.metrics.Aggregation;
import io.opentelemetry.sdk.metrics.InstrumentSelector;
import io.opentelemetry.sdk.metrics.InstrumentType;
import io.opentelemetry.sdk.metrics.SdkMeterProviderBuilder;
import io.opentelemetry.sdk.metrics.View;
import io.opentelemetry.sdk.metrics.ViewBuilder;
import io.opentelemetry.sdk.metrics.export.CardinalityLimitSelector;
import io.opentelemetry.sdk.metrics.export.DefaultAggregationSelector;
import io.opentelemetry.sdk.metrics.internal.SdkMeterProviderUtil;
import io.opentelemetry.sdk.metrics.internal.aggregator.AggregationUtil;
import io.opentelemetry.sdk.metrics.internal.aggregator.AggregatorFactory;
import io.opentelemetry.sdk.metrics.internal.debug.SourceInfo;
import io.opentelemetry.sdk.metrics.internal.descriptor.Advice;
import io.opentelemetry.sdk.metrics.internal.descriptor.InstrumentDescriptor;
import io.opentelemetry.sdk.metrics.internal.state.MetricStorage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nullable;
import javax.annotation.concurrent.Immutable;

/**
 * Central location for Views to be registered. Registration of a view is done via the {@link
 * SdkMeterProviderBuilder}.
 *
 * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
 * at any time.
 */
@Immutable
public final class ViewRegistry {
  static final View DEFAULT_VIEW = View.builder().build();
  static final ResolvedStream DEFAULT_STREAM =
      defaultStream(Aggregation.defaultAggregation(), MetricStorage.DEFAULT_MAX_CARDINALITY);
  static final ResolvedStream DROP_STREAM =
      defaultStream(Aggregation.drop(), MetricStorage.DEFAULT_MAX_CARDINALITY);

  private static final Logger logger = Logger.getLogger(ViewRegistry.class.getName());

  private final ViewMatchingMode viewMatchingMode;
  private final Map<InstrumentType, ResolvedStream> defaultStreams;
  private final List<RegisteredView> registeredViews;

  ViewRegistry(
      DefaultAggregationSelector defaultAggregationSelector,
      CardinalityLimitSelector cardinalityLimitSelector,
      List<RegisteredView> registeredViews,
      ViewMatchingMode viewMatchingMode) {
    this.viewMatchingMode = viewMatchingMode;
    this.defaultStreams = new HashMap<>();
    for (InstrumentType type : InstrumentType.values()) {
      // A selector may allocate a new aggregation on each call. Reuse it for identical streams.
      defaultStreams.put(
          type,
          defaultStream(
              StreamConfig.validateAggregation(
                  defaultAggregationSelector.getDefaultAggregation(type)),
              StreamConfig.validateCardinalityLimit(
                  cardinalityLimitSelector.getCardinalityLimit(type))));
    }
    this.registeredViews = registeredViews;
  }

  private static ResolvedStream defaultStream(Aggregation aggregation, int limit) {
    View view =
        aggregation.equals(Aggregation.defaultAggregation())
            ? DEFAULT_VIEW
            : View.builder().setAggregation(aggregation).build();
    return ResolvedStream.create(
        view, AttributesFilters.ALLOW_ALL, limit, SourceInfo.noSourceInfo());
  }

  /** Returns a {@link ViewRegistry}. */
  public static ViewRegistry create(
      DefaultAggregationSelector defaultAggregationSelector,
      CardinalityLimitSelector cardinalityLimitSelector,
      List<RegisteredView> registeredViews,
      ViewMatchingMode viewMatchingMode) {
    return new ViewRegistry(
        defaultAggregationSelector,
        cardinalityLimitSelector,
        new ArrayList<>(registeredViews),
        viewMatchingMode);
  }

  /** Return a {@link ViewRegistry} using the default aggregation and no views registered. */
  public static ViewRegistry create() {
    return create(
        unused -> Aggregation.defaultAggregation(),
        CardinalityLimitSelector.defaultCardinalityLimitSelector(),
        Collections.emptyList(),
        ViewMatchingMode.INDEPENDENT);
  }

  /** Returns the resolved streams for this instrument and meter. */
  public List<ResolvedStream> findViews(
      InstrumentDescriptor descriptor, InstrumentationScopeInfo meterScope) {
    List<RegisteredView> matches = new ArrayList<>();
    for (RegisteredView entry : registeredViews) {
      if (matchesSelector(entry.getInstrumentSelector(), descriptor, meterScope)) {
        matches.add(entry);
      }
    }
    if (matches.isEmpty()) {
      return defaultFor(descriptor);
    }
    if (viewMatchingMode == ViewMatchingMode.COMPOSABLE) {
      return findComposableViews(descriptor, matches);
    }

    List<ResolvedStream> result = new ArrayList<>();
    for (RegisteredView entry : matches) {
      StreamConfig config = entry.getStreamConfig();
      Aggregation aggregation = config.getAggregation();
      if (aggregation == null) {
        aggregation = Aggregation.defaultAggregation();
      }
      if (isCompatible(descriptor, aggregation, "View aggregation ")) {
        result.add(resolveStream(descriptor, config, aggregation, entry.getViewSourceInfo()));
      }
    }
    return result.isEmpty() ? defaultFor(descriptor) : Collections.unmodifiableList(result);
  }

  private List<ResolvedStream> findComposableViews(
      InstrumentDescriptor descriptor, List<RegisteredView> matchingViews) {
    // Collect distinct configured stream names case-insensitively, preserving order of appearance
    // Key: lowercase canonical name; Value: latest configured name casing
    LinkedHashMap<String, String> configuredNames = new LinkedHashMap<>();
    for (RegisteredView entry : matchingViews) {
      String viewName = entry.getStreamConfig().getName();
      if (viewName != null) {
        configuredNames.put(viewName.toLowerCase(Locale.ROOT), viewName);
      }
    }

    List<ResolvedStream> result = new ArrayList<>();

    if (configuredNames.isEmpty()) {
      // No matching View configures a stream name: single group using instrument's default name
      result.add(composeStreamGroup(descriptor, null, matchingViews));
    } else {
      for (Map.Entry<String, String> entry : configuredNames.entrySet()) {
        String canonicalName = entry.getKey();
        String targetName = entry.getValue();
        List<RegisteredView> group = new ArrayList<>();
        for (RegisteredView viewEntry : matchingViews) {
          String viewName = viewEntry.getStreamConfig().getName();
          if (viewName == null || canonicalName.equals(viewName.toLowerCase(Locale.ROOT))) {
            group.add(viewEntry);
          }
        }
        result.add(composeStreamGroup(descriptor, targetName, group));
      }
    }

    return Collections.unmodifiableList(result);
  }

  private ResolvedStream composeStreamGroup(
      InstrumentDescriptor descriptor, @Nullable String targetName, List<RegisteredView> group) {
    StreamConfig.Builder merged = StreamConfig.builder().setName(targetName);
    List<Predicate<String>> filters = new ArrayList<>();
    for (RegisteredView entry : group) {
      StreamConfig config = entry.getStreamConfig();
      if (config.getDescription() != null) {
        merged.setDescription(config.getDescription());
      }
      if (config.getEnabled() != null) {
        merged.setEnabled(config.getEnabled());
      }
      if (config.getCardinalityLimit() != null) {
        merged.setCardinalityLimit(config.getCardinalityLimit());
      }
      if (config.getAttributeFilter() != null) {
        filters.add(config.getAttributeFilter());
      }
    }
    if (!filters.isEmpty()) {
      merged.setAttributeFilter(CompositeAndPredicate.create(filters));
    }
    return resolveStream(
        descriptor,
        merged.build(),
        resolveAggregation(descriptor, group),
        group.get(group.size() - 1).getViewSourceInfo());
  }

  private Aggregation resolveAggregation(
      InstrumentDescriptor descriptor, List<RegisteredView> group) {
    // An incompatible aggregation invalidates only that setting, not the rest of the rule.
    for (int i = group.size() - 1; i >= 0; i--) {
      Aggregation aggregation = group.get(i).getStreamConfig().getAggregation();
      if (aggregation != null && isCompatible(descriptor, aggregation, "View aggregation ")) {
        return aggregation;
      }
    }
    return compatibleDefault(descriptor).getView().getAggregation();
  }

  private static boolean isCompatible(
      InstrumentDescriptor descriptor, Aggregation aggregation, String label) {
    if (((AggregatorFactory) aggregation).isCompatibleWithInstrument(descriptor)) {
      return true;
    }
    logger.log(
        Level.WARNING,
        label
            + AggregationUtil.aggregationName(aggregation)
            + " is incompatible with instrument "
            + descriptor.getName()
            + " of type "
            + descriptor.getType());
    return false;
  }

  private ResolvedStream resolveStream(
      InstrumentDescriptor descriptor,
      StreamConfig config,
      Aggregation aggregation,
      SourceInfo source) {
    Boolean enabled = config.getEnabled();
    Predicate<String> filter = config.getAttributeFilter();
    Integer limit = config.getCardinalityLimit();
    if (limit == null) {
      limit =
          viewMatchingMode == ViewMatchingMode.COMPOSABLE
              ? defaults(descriptor).getCardinalityLimit()
              : MetricStorage.DEFAULT_MAX_CARDINALITY;
    }
    Advice advice = descriptor.getAdvice();
    if (Boolean.FALSE.equals(enabled) || (advice.isOptIn() && !Boolean.TRUE.equals(enabled))) {
      aggregation = Aggregation.drop();
    }
    ViewBuilder builder = View.builder().setAggregation(aggregation);
    if (config.getName() != null) {
      builder.setName(config.getName());
    }
    if (config.getDescription() != null) {
      builder.setDescription(config.getDescription());
    }
    if (filter != null) {
      builder.setAttributeFilter(filter);
    }
    if (limit > 0) {
      builder.setCardinalityLimit(limit);
    }
    if (enabled != null) {
      SdkMeterProviderUtil.setEnabled(builder, enabled);
    }
    View view = builder.build();
    // Independent mode historically honors attribute advice only for explicitly enabled views
    // with the default filter. Composition honors advice whenever no rule specifies a filter.
    boolean useAdvice =
        viewMatchingMode == ViewMatchingMode.COMPOSABLE
            ? filter == null
            : Boolean.TRUE.equals(enabled)
                && view.getAttributeFilter().equals(StringPredicates.ALL);
    UnaryOperator<Attributes> attributesFilter =
        useAdvice && advice.hasAttributes()
            ? AttributesFilters.byAdvice(requireNonNull(advice.getAttributes()))
            : AttributesFilters.byKeyName(view.getAttributeFilter());
    return ResolvedStream.create(view, attributesFilter, limit, source);
  }

  private ResolvedStream defaults(InstrumentDescriptor descriptor) {
    return requireNonNull(defaultStreams.get(descriptor.getType()));
  }

  private ResolvedStream compatibleDefault(InstrumentDescriptor descriptor) {
    ResolvedStream stream = defaults(descriptor);
    return isCompatible(
            descriptor, stream.getView().getAggregation(), "Instrument default aggregation ")
        ? stream
        : DEFAULT_STREAM;
  }

  private List<ResolvedStream> defaultFor(InstrumentDescriptor descriptor) {
    Advice advice = descriptor.getAdvice();
    if (advice.isOptIn()) {
      return Collections.singletonList(DROP_STREAM);
    }
    ResolvedStream stream = compatibleDefault(descriptor);
    if (advice.hasAttributes()) {
      stream =
          ResolvedStream.create(
              stream.getView(),
              AttributesFilters.byAdvice(requireNonNull(advice.getAttributes())),
              stream.getCardinalityLimit(),
              stream.getViewSourceInfo());
    }
    return Collections.singletonList(stream);
  }

  // Matches an instrument selector against an instrument + meter.
  private static boolean matchesSelector(
      InstrumentSelector selector,
      InstrumentDescriptor descriptor,
      InstrumentationScopeInfo meterScope) {
    if (selector.getInstrumentType() != null
        && selector.getInstrumentType() != descriptor.getType()) {
      return false;
    }
    if (selector.getInstrumentUnit() != null
        && !selector.getInstrumentUnit().equals(descriptor.getUnit())) {
      return false;
    }
    if (selector.getInstrumentName() != null
        && !GlobUtil.createGlobPatternPredicate(selector.getInstrumentName())
            .test(descriptor.getName())) {
      return false;
    }
    return matchesMeter(selector, meterScope);
  }

  // Matches a meter selector against a meter.
  private static boolean matchesMeter(
      InstrumentSelector selector, InstrumentationScopeInfo meterScope) {
    if (selector.getMeterName() != null && !selector.getMeterName().equals(meterScope.getName())) {
      return false;
    }
    if (selector.getMeterVersion() != null
        && !selector.getMeterVersion().equals(meterScope.getVersion())) {
      return false;
    }
    return selector.getMeterSchemaUrl() == null
        || selector.getMeterSchemaUrl().equals(meterScope.getSchemaUrl());
  }
}
