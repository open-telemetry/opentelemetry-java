/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk;

import static java.util.Objects.requireNonNull;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.logs.LoggerBuilder;
import io.opentelemetry.api.logs.LoggerProvider;
import io.opentelemetry.api.metrics.MeterBuilder;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.TracerBuilder;
import io.opentelemetry.api.trace.TracerProvider;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.internal.ThrowableUtil;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.resources.internal.SdkResourceProvider;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import java.io.Closeable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nullable;
import javax.annotation.concurrent.ThreadSafe;

/** The SDK implementation of {@link OpenTelemetry}. */
@ThreadSafe
public class OpenTelemetrySdk implements OpenTelemetry, Closeable {

  private static final Logger LOGGER = Logger.getLogger(OpenTelemetrySdk.class.getName());

  private final AtomicBoolean isShutdown = new AtomicBoolean(false);
  private final CompletableResultCode shutdownResult = new CompletableResultCode();
  @Nullable private volatile Thread shutdownThread;
  private final ObfuscatedTracerProvider tracerProvider;
  private final ObfuscatedMeterProvider meterProvider;
  private final ObfuscatedLoggerProvider loggerProvider;
  private final ContextPropagators propagators;
  private final List<SdkResourceProvider> registeredResourceProviders;

  protected OpenTelemetrySdk(
      SdkTracerProvider tracerProvider,
      SdkMeterProvider meterProvider,
      SdkLoggerProvider loggerProvider,
      ContextPropagators propagators) {
    this(tracerProvider, meterProvider, loggerProvider, propagators, Collections.emptyList());
  }

  OpenTelemetrySdk(
      SdkTracerProvider tracerProvider,
      SdkMeterProvider meterProvider,
      SdkLoggerProvider loggerProvider,
      ContextPropagators propagators,
      List<SdkResourceProvider> registeredResourceProviders) {
    this.tracerProvider = new ObfuscatedTracerProvider(tracerProvider);
    this.meterProvider = new ObfuscatedMeterProvider(meterProvider);
    this.loggerProvider = new ObfuscatedLoggerProvider(loggerProvider);
    this.propagators = propagators;
    this.registeredResourceProviders = new ArrayList<>(registeredResourceProviders);
  }

  /**
   * Returns a new {@link OpenTelemetrySdkBuilder} for configuring an instance of {@linkplain
   * OpenTelemetrySdk the OpenTelemetry SDK}.
   */
  public static OpenTelemetrySdkBuilder builder() {
    return new OpenTelemetrySdkBuilder();
  }

  @Override
  public final TracerProvider getTracerProvider() {
    return tracerProvider;
  }

  /** Returns the {@link SdkTracerProvider} for this {@link OpenTelemetrySdk}. */
  public final SdkTracerProvider getSdkTracerProvider() {
    return tracerProvider.unobfuscate();
  }

  @Override
  public final MeterProvider getMeterProvider() {
    return meterProvider;
  }

  /** Returns the {@link SdkMeterProvider} for this {@link OpenTelemetrySdk}. */
  public final SdkMeterProvider getSdkMeterProvider() {
    return meterProvider.unobfuscate();
  }

  @Override
  public final LoggerProvider getLogsBridge() {
    return loggerProvider;
  }

  /**
   * Returns the {@link SdkLoggerProvider} for this {@link OpenTelemetrySdk}.
   *
   * @since 1.19.0
   */
  public final SdkLoggerProvider getSdkLoggerProvider() {
    return loggerProvider.unobfuscate();
  }

  @Override
  public final ContextPropagators getPropagators() {
    return propagators;
  }

  /**
   * Shuts down the signal providers and any resource providers explicitly registered with this SDK.
   * Resource providers attached only to a signal remain under the caller's ownership.
   *
   * @return the shared result, completed when all shutdown attempts finish. A recursive call from a
   *     provider on the initiating thread is a no-op and returns immediate success.
   */
  public CompletableResultCode shutdown() {
    if (OpenTelemetrySdkBuilder.INCUBATOR_AVAILABLE) {
      OpenTelemetrySdk delegate = IncubatingUtil.getDelegate(this);
      if (delegate != null) {
        return delegate.shutdown();
      }
    }
    if (!isShutdown.compareAndSet(false, true)) {
      // A provider may delegate back to this SDK, even through a composite processor. Returning
      // the in-flight result here would make shutdown wait for itself.
      if (Thread.currentThread() == shutdownThread) {
        return CompletableResultCode.ofSuccess();
      }
      logShutdown(Level.INFO, "Multiple shutdown calls", null);
      return shutdownResult;
    }
    List<Supplier<CompletableResultCode>> shutdowns = new ArrayList<>();
    shutdowns.add(tracerProvider.unobfuscate()::shutdown);
    shutdowns.add(meterProvider.unobfuscate()::shutdown);
    shutdowns.add(loggerProvider.unobfuscate()::shutdown);
    for (SdkResourceProvider resourceProvider : registeredResourceProviders) {
      shutdowns.add(resourceProvider::shutdown);
    }
    List<CompletableResultCode> results = new ArrayList<>();
    Error fatal = null;
    shutdownThread = Thread.currentThread();
    try {
      for (Supplier<CompletableResultCode> shutdown : shutdowns) {
        try {
          CompletableResultCode result = shutdownSafely(shutdown);
          // A provider may also forward the SDK result obtained on a different thread.
          if (result != shutdownResult) {
            results.add(result);
          }
        } catch (Error e) {
          // Give all providers a chance to release their resources before rethrowing.
          if (fatal == null) {
            fatal = e;
          }
          results.add(CompletableResultCode.ofExceptionalFailure(e));
        }
      }
    } finally {
      shutdownThread = null;
    }
    CompletableResultCode combined = CompletableResultCode.ofAll(results);
    combined.whenComplete(() -> {
      if (combined.isSuccess()) {
        shutdownResult.succeed();
      } else {
        shutdownResult.failExceptionally(combined.getFailureThrowable());
      }
    });
    if (fatal != null) {
      throw fatal;
    }
    return shutdownResult;
  }

  private static CompletableResultCode shutdownSafely(Supplier<CompletableResultCode> shutdown) {
    try {
      return requireNonNull(shutdown.get(), "Provider shutdown returned null");
    } catch (Throwable t) {
      // A failing processor or reader must not prevent the remaining providers from shutting down.
      ThrowableUtil.propagateIfFatal(t);
      logShutdown(Level.WARNING, "Exception shutting down SDK provider.", t);
      return CompletableResultCode.ofExceptionalFailure(t);
    }
  }

  private static void logShutdown(Level level, String message, @Nullable Throwable failure) {
    try {
      LOGGER.log(level, message, failure);
    } catch (RuntimeException | Error ignored) {
      // A broken logging handler must not interrupt cleanup or mask the original failure.
    }
  }

  @Override
  public void close() {
    shutdown().join(10, TimeUnit.SECONDS);
  }

  @Override
  public String toString() {
    return "OpenTelemetrySdk{"
        + "tracerProvider="
        + tracerProvider.unobfuscate()
        + ", meterProvider="
        + meterProvider.unobfuscate()
        + ", loggerProvider="
        + loggerProvider.unobfuscate()
        + ", propagators="
        + propagators
        + "}";
  }

  /**
   * This class allows the SDK to unobfuscate an obfuscated static global provider.
   *
   * <p>Static global providers are obfuscated when they are returned from the API to prevent users
   * from casting them to their SDK specific implementation. For example, we do not want users to
   * use patterns like {@code (SdkTracerProvider) openTelemetry.getTracerProvider()}.
   */
  @ThreadSafe
  // Visible for testing
  static class ObfuscatedTracerProvider implements TracerProvider {

    private final SdkTracerProvider delegate;

    ObfuscatedTracerProvider(SdkTracerProvider delegate) {
      this.delegate = delegate;
    }

    @Override
    public Tracer get(String instrumentationScopeName) {
      return delegate.get(instrumentationScopeName);
    }

    @Override
    public Tracer get(String instrumentationScopeName, String instrumentationScopeVersion) {
      return delegate.get(instrumentationScopeName, instrumentationScopeVersion);
    }

    @Override
    public TracerBuilder tracerBuilder(String instrumentationScopeName) {
      return delegate.tracerBuilder(instrumentationScopeName);
    }

    public SdkTracerProvider unobfuscate() {
      return delegate;
    }
  }

  /**
   * This class allows the SDK to unobfuscate an obfuscated static global provider.
   *
   * <p>Static global providers are obfuscated when they are returned from the API to prevent users
   * from casting them to their SDK specific implementation. For example, we do not want users to
   * use patterns like {@code (SdkMeterProvider) openTelemetry.getMeterProvider()}.
   */
  @ThreadSafe
  // Visible for testing
  static class ObfuscatedMeterProvider implements MeterProvider {

    private final SdkMeterProvider delegate;

    ObfuscatedMeterProvider(SdkMeterProvider delegate) {
      this.delegate = delegate;
    }

    @Override
    public MeterBuilder meterBuilder(String instrumentationScopeName) {
      return delegate.meterBuilder(instrumentationScopeName);
    }

    public SdkMeterProvider unobfuscate() {
      return delegate;
    }
  }

  /**
   * This class allows the SDK to unobfuscate an obfuscated static global provider.
   *
   * <p>Static global providers are obfuscated when they are returned from the API to prevent users
   * from casting them to their SDK specific implementation. For example, we do not want users to
   * use patterns like {@code (SdkLoggerProvider) openTelemetry.getLogsBridge()}.
   */
  @ThreadSafe
  // Visible for testing
  static class ObfuscatedLoggerProvider implements LoggerProvider {

    private final SdkLoggerProvider delegate;

    ObfuscatedLoggerProvider(SdkLoggerProvider delegate) {
      this.delegate = delegate;
    }

    @Override
    public LoggerBuilder loggerBuilder(String instrumentationScopeName) {
      return delegate.loggerBuilder(instrumentationScopeName);
    }

    public SdkLoggerProvider unobfuscate() {
      return delegate;
    }
  }
}
