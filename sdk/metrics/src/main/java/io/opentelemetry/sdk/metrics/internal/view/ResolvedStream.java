/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics.internal.view;

import com.google.auto.value.AutoValue;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.metrics.View;
import io.opentelemetry.sdk.metrics.internal.debug.SourceInfo;
import java.util.function.UnaryOperator;
import javax.annotation.concurrent.Immutable;

/**
 * Effective settings for metric storage after matching. The view describes the stream for metric
 * identity, while the recording filter can also incorporate instrument attribute advice.
 *
 * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
 * at any time.
 */
@AutoValue
@Immutable
public abstract class ResolvedStream {
  public static ResolvedStream create(
      View view,
      UnaryOperator<Attributes> attributesFilter,
      int cardinalityLimit,
      SourceInfo sourceInfo) {
    return new AutoValue_ResolvedStream(view, attributesFilter, cardinalityLimit, sourceInfo);
  }

  ResolvedStream() {}

  public abstract View getView();

  public abstract UnaryOperator<Attributes> getAttributesFilter();

  public abstract int getCardinalityLimit();

  public abstract SourceInfo getViewSourceInfo();
}
