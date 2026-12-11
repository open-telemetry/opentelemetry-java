/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.resources.internal;

import static java.util.Objects.requireNonNull;

import io.opentelemetry.common.impl.ThrottlingLogger;
import io.opentelemetry.sdk.common.Clock;
import io.opentelemetry.sdk.resources.Resource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nullable;

/**
 * Provides the {@link Resource} used by the SDK by merging the results of a configured, ordered
 * list of {@link ResourceDetector}s.
 *
 * <p>All detectors are invoked once when the provider is built. Static resources are cached for the
 * lifetime of the provider; refreshable detectors are re-invoked lazily after their configured
 * refresh interval elapses while keeping hot-path reads lock-free.
 *
 * <p>This class is internal and experimental. Its APIs are unstable and can change at any time. Its
 * APIs (or a version of them) may be promoted to the public stable API in the future, but no
 * guarantees are made.
 */
public final class SdkResourceProvider {

  private static final Logger logger = Logger.getLogger(SdkResourceProvider.class.getName());
  private static final ThrottlingLogger throttlingLogger = ThrottlingLogger.create(logger);
  private static final DetectorSlot[] EMPTY_SLOTS = new DetectorSlot[0];

  private final List<ResourceDetector> detectors;
  private final Clock clock;
  @Nullable private final Resource staticResource;
  private final DetectorSlot[] slots;
  private final AtomicBoolean refreshing = new AtomicBoolean(false);
  @Nullable private volatile Snapshot snapshot;

  private SdkResourceProvider(
      List<ResourceDetector> detectors,
      Clock clock,
      @Nullable Resource staticResource,
      DetectorSlot[] slots,
      @Nullable Snapshot snapshot) {
    this.detectors = detectors;
    this.clock = clock;
    this.staticResource = staticResource;
    this.slots = slots;
    this.snapshot = snapshot;
  }

  static SdkResourceProvider createFromDetectors(List<ResourceDetector> detectors, Clock clock) {
    List<ResourceDetector> detectorSnapshot =
        Collections.unmodifiableList(new ArrayList<>(detectors));
    boolean hasRefreshable = false;
    for (ResourceDetector detector : detectorSnapshot) {
      if (detector.getRefreshIntervalNanos() > 0) {
        hasRefreshable = true;
        break;
      }
    }
    if (!hasRefreshable) {
      return new SdkResourceProvider(
          detectorSnapshot, clock, mergeDetectors(detectorSnapshot), EMPTY_SLOTS, null);
    }

    DetectorSlot[] slots = new DetectorSlot[detectorSnapshot.size()];
    long minNextRefresh = 0;
    boolean initializedMin = false;
    for (int i = 0; i < detectorSnapshot.size(); i++) {
      ResourceDetector detector = detectorSnapshot.get(i);
      long intervalNanos = detector.getRefreshIntervalNanos();
      Resource initial =
          requireNonNull(
              detector.getResource(),
              "ResourceDetector [" + detector.getName() + "] returned null.");
      long nextRefresh = intervalNanos > 0 ? clock.nanoTime() + intervalNanos : 0;
      slots[i] = new DetectorSlot(detector, intervalNanos, initial, nextRefresh);
      if (intervalNanos > 0 && (!initializedMin || nextRefresh - minNextRefresh < 0)) {
        minNextRefresh = nextRefresh;
        initializedMin = true;
      }
    }
    Snapshot initialSnapshot = new Snapshot(mergeSlots(slots), minNextRefresh);
    return new SdkResourceProvider(detectorSnapshot, clock, null, slots, initialSnapshot);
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

  /** Returns the merged {@link Resource}. */
  public Resource getResource() {
    if (staticResource != null) {
      return staticResource;
    }
    Snapshot current = requireNonNull(this.snapshot);
    if (clock.nanoTime() - current.nextRefreshNanos < 0) {
      return current.resource;
    }
    if (!refreshing.compareAndSet(false, true)) {
      return current.resource;
    }
    try {
      Snapshot latest = requireNonNull(this.snapshot);
      if (clock.nanoTime() - latest.nextRefreshNanos < 0) {
        return latest.resource;
      }
      boolean changed = false;
      long minNextRefresh = 0;
      boolean initializedMin = false;
      for (DetectorSlot slot : slots) {
        if (slot.refreshIntervalNanos <= 0) {
          continue;
        }
        if (clock.nanoTime() - slot.nextRefreshNanos >= 0) {
          Resource refreshed = safeDetect(slot);
          if (refreshed != null && !refreshed.equals(slot.cachedResource)) {
            slot.cachedResource = refreshed;
            changed = true;
          }
          slot.nextRefreshNanos = clock.nanoTime() + slot.refreshIntervalNanos;
        }
        if (!initializedMin || slot.nextRefreshNanos - minNextRefresh < 0) {
          minNextRefresh = slot.nextRefreshNanos;
          initializedMin = true;
        }
      }
      Resource nextResource = changed ? mergeSlots(slots) : latest.resource;
      this.snapshot = new Snapshot(nextResource, minNextRefresh);
      return nextResource;
    } finally {
      refreshing.set(false);
    }
  }

  @Nullable
  private static Resource safeDetect(DetectorSlot slot) {
    try {
      Resource result = slot.detector.getResource();
      if (result == null) {
        throttlingLogger.log(
            Level.WARNING, "ResourceDetector [" + slot.detector.getName() + "] returned null.");
      }
      return result;
    } catch (RuntimeException e) {
      throttlingLogger.log(
          Level.WARNING,
          "ResourceDetector [" + slot.detector.getName() + "] threw an exception.",
          e);
      return null;
    }
  }

  private static Resource mergeDetectors(List<ResourceDetector> detectors) {
    Resource resource = Resource.empty();
    for (ResourceDetector detector : detectors) {
      Resource detected =
          requireNonNull(
              detector.getResource(),
              "ResourceDetector [" + detector.getName() + "] returned null.");
      resource = resource.merge(detected);
    }
    return resource;
  }

  private static Resource mergeSlots(DetectorSlot[] slots) {
    Resource resource = Resource.empty();
    for (DetectorSlot slot : slots) {
      resource = resource.merge(slot.cachedResource);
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
