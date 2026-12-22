/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.logs;

import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.internal.ThrowableUtil;
import io.opentelemetry.sdk.logs.internal.GuardedLogger;
import java.util.logging.Level;

/** Invokes log record processor callbacks and logs nonfatal failures. */
final class LogRecordProcessorUtil {
  private static final GuardedLogger logger = new GuardedLogger(LogRecordProcessorUtil.class);

  static void onEmit(LogRecordProcessor processor, Context context, ReadWriteLogRecord logRecord) {
    try {
      processor.onEmit(context, logRecord);
    } catch (Throwable t) {
      ThrowableUtil.propagateIfFatal(t);
      logger.logThrottled(
          context,
          Level.WARNING,
          "LogRecordProcessor.onEmit failed. Enable FINE logging for details.");
      logger.log(context, Level.FINE, "LogRecordProcessor.onEmit failed", t);
    }
  }

  private LogRecordProcessorUtil() {}
}
