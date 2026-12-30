/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.metrics.internal.view;

import com.google.auto.value.AutoValue;
import io.opentelemetry.sdk.metrics.InstrumentSelector;
import io.opentelemetry.sdk.metrics.internal.debug.SourceInfo;
import javax.annotation.concurrent.Immutable;

/**
 * A selector and the stream settings to apply when it matches.
 *
 * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
 * at any time.
 */
@AutoValue
@Immutable
public abstract class RegisteredView {
  public static RegisteredView create(
      InstrumentSelector selector, StreamConfig config, SourceInfo sourceInfo) {
    return new AutoValue_RegisteredView(selector, config, sourceInfo);
  }

  RegisteredView() {}

  public abstract InstrumentSelector getInstrumentSelector();

  public abstract StreamConfig getStreamConfig();

  public abstract SourceInfo getViewSourceInfo();

  @Override
  public final String toString() {
    return "RegisteredView{instrumentSelector="
        + getInstrumentSelector()
        + ", streamConfig="
        + getStreamConfig()
        + "}";
  }
}
