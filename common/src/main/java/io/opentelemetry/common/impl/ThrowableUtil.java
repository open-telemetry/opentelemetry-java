/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.common.impl;

/**
 * {@link Throwable} utilities.
 *
 * <p>This class is not intended for use by application developers. Its API is stable and will not
 * be changed or removed in a backwards-incompatible manner.
 */
public final class ThrowableUtil {

  /**
   * Throw the {@link Throwable} if fatal.
   *
   * <p>Taken from RxJava throwIfFatal, which was taken from scala.
   *
   * @param t the throwable to check
   */
  public static void propagateIfFatal(Throwable t) {
    if (t instanceof VirtualMachineError) {
      throw (VirtualMachineError) t;
    } else if (t instanceof ThreadDeath) {
      throw (ThreadDeath) t;
    } else if (t instanceof LinkageError) {
      throw (LinkageError) t;
    }
  }

  private ThrowableUtil() {}
}
