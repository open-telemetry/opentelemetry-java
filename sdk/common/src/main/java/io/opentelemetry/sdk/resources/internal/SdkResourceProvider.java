/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.resources.internal;

import static java.util.Objects.requireNonNull;

import io.opentelemetry.common.impl.ThrottlingLogger;
import io.opentelemetry.sdk.common.Clock;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.internal.ThrowableUtil;
import io.opentelemetry.sdk.resources.Resource;
import java.io.Closeable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nullable;

/**
 * Provides the {@link Resource} used by the SDK by merging the results of a configured, ordered
 * list of {@link ResourceDetector}s.
 *
 * <p>All detectors are invoked once when the provider is built. Static resources are cached for the
 * lifetime of the provider; when refreshable detectors are configured, an expired read triggers an
 * asynchronous background refresh while continuing to return the cached {@link Resource} without
 * blocking callers. A failed detector retains its last resource until the next refresh interval. A
 * fatal error halts all future refreshes and is rethrown on the worker thread. Reads continue to
 * return the last published resource.
 *
 * <p>Attaching a provider to a signal leaves its lifecycle with the caller. Unless registered for
 * SDK shutdown, call {@link #shutdown()} or {@link #close()} after all users of the provider have
 * finished.
 *
 * <p>This class is internal and experimental. Its APIs are unstable and can change at any time. Its
 * APIs (or a version of them) may be promoted to the public stable API in the future, but no
 * guarantees are made.
 */
public final class SdkResourceProvider implements Closeable {

  private static final Logger logger = Logger.getLogger(SdkResourceProvider.class.getName());
  private static final long SHUTDOWN_TIMEOUT_MILLIS = 5_000;
  private static final DetectorSlot[] EMPTY_SLOTS = new DetectorSlot[0];

  private final ThrottlingLogger throttlingLogger = ThrottlingLogger.create(logger);
  private final List<ResourceDetector> detectors;
  private final Clock clock;
  @Nullable private final Resource staticResource;
  @Nullable private final Resource staticPrefix;
  private final DetectorSlot[] slots;
  @Nullable private final Executor refreshExecutor;
  @Nullable private final ExecutorService ownedExecutor;
  @Nullable private final ThreadFactory shutdownThreadFactory;
  private final AtomicBoolean refreshing = new AtomicBoolean(false);
  private final AtomicBoolean isShutdown = new AtomicBoolean(false);
  private volatile boolean refreshHalted;
  private final CompletableResultCode shutdownResult = new CompletableResultCode();
  @Nullable private volatile Snapshot snapshot;

  private SdkResourceProvider(
      List<ResourceDetector> detectors,
      Clock clock,
      @Nullable Resource staticResource,
      @Nullable Resource staticPrefix,
      DetectorSlot[] slots,
      @Nullable Snapshot snapshot,
      @Nullable Executor refreshExecutor,
      @Nullable ExecutorService ownedExecutor) {
    this.detectors = detectors;
    this.clock = clock;
    this.staticResource = staticResource;
    this.staticPrefix = staticPrefix;
    this.slots = slots;
    this.snapshot = snapshot;
    this.refreshExecutor = refreshExecutor;
    this.ownedExecutor = ownedExecutor;
    this.shutdownThreadFactory =
        ownedExecutor == null
            ? null
            : ResourceProviderThreadFactory.create("SdkResourceProvider-shutdown");
  }

  static SdkResourceProvider createFromDetectors(
      List<ResourceDetector> detectors, Clock clock, @Nullable Executor refreshExecutor) {
    List<ResourceDetector> detectorSnapshot =
        Collections.unmodifiableList(new ArrayList<>(detectors));
    int firstRefreshableIndex = -1;
    for (int i = 0; i < detectorSnapshot.size(); i++) {
      if (detectorSnapshot.get(i).getRefreshIntervalNanos() > 0) {
        firstRefreshableIndex = i;
        break;
      }
    }
    if (firstRefreshableIndex < 0) {
      return new SdkResourceProvider(
          detectorSnapshot,
          clock,
          mergeStaticDetectors(detectorSnapshot, 0, detectorSnapshot.size()),
          null,
          EMPTY_SLOTS,
          null,
          null,
          null);
    }

    Resource staticPrefix =
        firstRefreshableIndex > 0
            ? mergeStaticDetectors(detectorSnapshot, 0, firstRefreshableIndex)
            : null;
    int slotCount = detectorSnapshot.size() - firstRefreshableIndex;
    DetectorSlot[] slots = new DetectorSlot[slotCount];
    Resource[] initialResources = new Resource[slotCount];
    long minNextRefresh = 0;
    boolean initializedMin = false;
    for (int i = 0; i < slotCount; i++) {
      ResourceDetector detector = detectorSnapshot.get(firstRefreshableIndex + i);
      long intervalNanos = detector.getRefreshIntervalNanos();
      Resource initial = detectRequired(detector);
      long nextRefresh = intervalNanos > 0 ? clock.nanoTime() + intervalNanos : 0;
      slots[i] = new DetectorSlot(detector, intervalNanos, initial, nextRefresh);
      initialResources[i] = initial;
      if (intervalNanos > 0 && (!initializedMin || nextRefresh - minNextRefresh < 0)) {
        minNextRefresh = nextRefresh;
        initializedMin = true;
      }
    }
    Snapshot initialSnapshot =
        new Snapshot(mergeResources(staticPrefix, initialResources), minNextRefresh);
    ExecutorService ownedExecutor = null;
    Executor resolvedExecutor;
    if (refreshExecutor != null) {
      resolvedExecutor = refreshExecutor;
    } else {
      ownedExecutor =
          Executors.newSingleThreadExecutor(
              ResourceProviderThreadFactory.create("SdkResourceProvider"));
      resolvedExecutor = ownedExecutor;
    }
    return new SdkResourceProvider(
        detectorSnapshot,
        clock,
        null,
        staticPrefix,
        slots,
        initialSnapshot,
        resolvedExecutor,
        ownedExecutor);
  }

  /** Returns a new {@link SdkResourceProviderBuilder}. */
  public static SdkResourceProviderBuilder builder() {
    return new SdkResourceProviderBuilder();
  }

  /** Returns an {@link SdkResourceProvider} backed by a single constant {@link Resource}. */
  public static SdkResourceProvider create(Resource resource) {
    requireNonNull(resource, "resource");
    return builder().addConstantResource(resource).build();
  }

  /**
   * Returns whether both providers are guaranteed to supply the same resource. Distinct refreshable
   * providers can diverge even when their current snapshots are equal.
   *
   * @param other the provider to compare with
   */
  public boolean isEquivalentTo(SdkResourceProvider other) {
    return this == other || (staticResource != null && staticResource.equals(other.staticResource));
  }

  /**
   * Returns the merged {@link Resource}.
   *
   * <p>Providers with only static detectors return the pre-merged {@link Resource} directly. When
   * refreshable detectors are configured, reads never block: upon observing an expired refresh
   * interval, a single background refresh task is dispatched while the currently cached {@link
   * Resource} is returned immediately.
   */
  public Resource getResource() {
    if (staticResource != null) {
      return staticResource;
    }
    Snapshot current = requireNonNull(this.snapshot);
    if (isShutdown.get() || refreshHalted) {
      return current.resource;
    }
    if (clock.nanoTime() - current.nextRefreshNanos < 0) {
      return current.resource;
    }
    if (!refreshing.compareAndSet(false, true)) {
      return current.resource;
    }
    if (isShutdown.get() || refreshHalted) {
      refreshing.set(false);
      return current.resource;
    }
    boolean submitted = false;
    try {
      requireNonNull(refreshExecutor).execute(this::runRefresh);
      submitted = true;
    } catch (Throwable t) {
      // Starting the executor's first worker can also fail on the calling application thread.
      ThrowableUtil.propagateIfFatal(t);
      advanceNextRefreshOnFailure();
      logFailure("Failed to schedule async resource refresh.", t);
    } finally {
      if (!submitted) {
        refreshing.set(false);
      }
    }
    return current.resource;
  }

  /**
   * Stops scheduling refreshes and interrupts any worker owned by this provider. Subsequent reads
   * return the last cached resource. Repeated calls return the same result.
   *
   * @return a result that completes when refresh work has stopped, or fails if a running worker
   *     does not terminate within five seconds. Idle providers complete immediately.
   */
  public CompletableResultCode shutdown() {
    if (!isShutdown.compareAndSet(false, true)) {
      return shutdownResult;
    }
    ExecutorService executor = ownedExecutor;
    if (executor == null) {
      return shutdownResult.succeed();
    }
    try {
      long startNanos = System.nanoTime();
      List<Runnable> dropped = executor.shutdownNow();
      // An idle worker may still be exiting. Only an in-flight refresh needs a waiter.
      if (dropped.isEmpty() && refreshing.get() && !executor.isTerminated()) {
        requireNonNull(shutdownThreadFactory)
            .newThread(() -> awaitTerminationAndComplete(executor, startNanos))
            .start();
        return shutdownResult;
      }
    } catch (Throwable t) {
      shutdownResult.failExceptionally(t);
      ThrowableUtil.propagateIfFatal(t);
      return shutdownResult;
    }
    return shutdownResult.succeed();
  }

  private void awaitTerminationAndComplete(ExecutorService executor, long startNanos) {
    try {
      long remaining =
          TimeUnit.MILLISECONDS.toNanos(SHUTDOWN_TIMEOUT_MILLIS) - (System.nanoTime() - startNanos);
      if (executor.awaitTermination(remaining, TimeUnit.NANOSECONDS)) {
        shutdownResult.succeed();
      } else {
        shutdownResult.fail();
        logSafely(
            Level.WARNING,
            "Resource refresh worker did not terminate within "
                + SHUTDOWN_TIMEOUT_MILLIS
                + " ms, proceeding with shutdown since worker threads are daemon threads.",
            null);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      shutdownResult.fail();
    }
  }

  /**
   * Closes this {@link SdkResourceProvider}, waiting up to 10 seconds for background shutdown to
   * complete.
   */
  @Override
  public void close() {
    shutdown().join(10, TimeUnit.SECONDS);
  }

  private void runRefresh() {
    boolean haltOnExit = false;
    try {
      refreshSlots();
    } catch (Throwable t) {
      try {
        ThrowableUtil.propagateIfFatal(t);
      } catch (Error fatal) {
        haltOnExit = true;
        logSafely(
            isShutdown.get() ? Level.FINE : Level.SEVERE,
            "Fatal error refreshing ResourceDetectors; halting refreshes.",
            fatal);
        throw fatal;
      }
      advanceNextRefreshOnFailure();
      logFailure("Unexpected failure refreshing ResourceDetectors.", t);
    } finally {
      if (haltOnExit) {
        // Halt future refreshes before releasing refreshing so subsequent reads do not respawn and
        // terminate workers after a fatal error.
        refreshHalted = true;
      }
      refreshing.set(false);
    }
  }

  private static void logSafely(Level level, String message, @Nullable Throwable failure) {
    try {
      logger.log(level, message, failure);
    } catch (RuntimeException | Error ignored) {
      // Best-effort diagnostics must preserve the original failure.
    }
  }

  private void refreshSlots() {
    if (isShutdown.get()) {
      return;
    }
    Snapshot latest = requireNonNull(this.snapshot);
    long now = clock.nanoTime();
    if (now - latest.nextRefreshNanos < 0) {
      return;
    }
    Resource[] updatedResources = new Resource[slots.length];
    long[] updatedNextRefresh = new long[slots.length];
    boolean changed = false;
    long minNextRefresh = 0;
    boolean initializedMin = false;
    for (int i = 0; i < slots.length; i++) {
      if (isShutdown.get()) {
        return;
      }
      DetectorSlot slot = slots[i];
      updatedResources[i] = slot.cachedResource;
      updatedNextRefresh[i] = slot.nextRefreshNanos;
      if (slot.refreshIntervalNanos <= 0) {
        continue;
      }
      if (now - slot.nextRefreshNanos >= 0) {
        Resource refreshed = safeDetect(slot);
        if (refreshed != null && !refreshed.equals(slot.cachedResource)) {
          updatedResources[i] = refreshed;
          changed = true;
        }
        now = clock.nanoTime();
        updatedNextRefresh[i] = now + slot.refreshIntervalNanos;
      }
      if (!initializedMin || updatedNextRefresh[i] - minNextRefresh < 0) {
        minNextRefresh = updatedNextRefresh[i];
        initializedMin = true;
      }
    }
    if (isShutdown.get()) {
      return;
    }
    Resource nextResource =
        changed ? mergeResources(staticPrefix, updatedResources) : latest.resource;
    if (changed && nextResource.equals(latest.resource)) {
      nextResource = latest.resource;
    }
    for (int i = 0; i < slots.length; i++) {
      slots[i].cachedResource = updatedResources[i];
      slots[i].nextRefreshNanos = updatedNextRefresh[i];
    }
    this.snapshot = new Snapshot(nextResource, minNextRefresh);
  }

  private void advanceNextRefreshOnFailure() {
    Snapshot current = this.snapshot;
    if (current == null || isShutdown.get()) {
      return;
    }
    long now = clock.nanoTime();
    long minNextRefresh = 0;
    boolean initializedMin = false;
    for (DetectorSlot slot : slots) {
      if (slot.refreshIntervalNanos <= 0) {
        continue;
      }
      if (now - slot.nextRefreshNanos >= 0) {
        slot.nextRefreshNanos = now + slot.refreshIntervalNanos;
      }
      long candidate = slot.nextRefreshNanos;
      if (!initializedMin || candidate - minNextRefresh < 0) {
        minNextRefresh = candidate;
        initializedMin = true;
      }
    }
    if (initializedMin) {
      this.snapshot = new Snapshot(current.resource, minNextRefresh);
    }
  }

  @Nullable
  private Resource safeDetect(DetectorSlot slot) {
    try {
      Resource result = slot.detector.getResource();
      if (result == null) {
        logFailure("ResourceDetector [" + slot.detector.getName() + "] returned null.", null);
      }
      return result;
    } catch (Throwable t) {
      ThrowableUtil.propagateIfFatal(t);
      logFailure("ResourceDetector [" + slot.detector.getName() + "] threw an exception.", t);
      return null;
    }
  }

  private void logFailure(String message, @Nullable Throwable t) {
    try {
      if (isShutdown.get()) {
        logger.log(Level.FINE, message, t);
      } else {
        throttlingLogger.log(Level.WARNING, message, t);
      }
    } catch (RuntimeException | Error ignored) {
      // Diagnostics must not escape to the caller or abort the remaining detectors.
    }
  }

  private static Resource mergeStaticDetectors(
      List<ResourceDetector> detectors, int fromIndex, int toIndex) {
    if (fromIndex >= toIndex) {
      return Resource.empty();
    }
    Resource resource = detectRequired(detectors.get(fromIndex));
    for (int i = fromIndex + 1; i < toIndex; i++) {
      resource = resource.merge(detectRequired(detectors.get(i)));
    }
    return resource;
  }

  private static Resource detectRequired(ResourceDetector detector) {
    Resource detected = detector.getResource();
    if (detected == null) {
      throw new NullPointerException(
          "ResourceDetector [" + detector.getName() + "] returned null.");
    }
    return detected;
  }

  private static Resource mergeResources(
      @Nullable Resource staticPrefix, Resource[] slotResources) {
    Resource resource = staticPrefix != null ? staticPrefix : slotResources[0];
    int startIndex = staticPrefix != null ? 0 : 1;
    for (int i = startIndex; i < slotResources.length; i++) {
      resource = resource.merge(slotResources[i]);
    }
    return resource;
  }

  @Override
  public String toString() {
    return "SdkResourceProvider{detectors=" + detectors + "}";
  }

  private static final class Snapshot {
    private final Resource resource;
    private final long nextRefreshNanos;

    private Snapshot(Resource resource, long nextRefreshNanos) {
      this.resource = resource;
      this.nextRefreshNanos = nextRefreshNanos;
    }
  }

  private static final class DetectorSlot {
    private final ResourceDetector detector;
    private final long refreshIntervalNanos;
    private Resource cachedResource;
    private long nextRefreshNanos;

    private DetectorSlot(
        ResourceDetector detector,
        long refreshIntervalNanos,
        Resource cachedResource,
        long nextRefreshNanos) {
      this.detector = detector;
      this.refreshIntervalNanos = refreshIntervalNanos;
      this.cachedResource = cachedResource;
      this.nextRefreshNanos = nextRefreshNanos;
    }
  }
}
