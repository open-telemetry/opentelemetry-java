/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.logs;

import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.internal.ThrottlingLogger;
import io.opentelemetry.sdk.common.internal.ThrowableUtil;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Invokes log record processor callbacks and logs nonfatal failures. */
final class LogRecordProcessorUtil {
  private static final Logger logger = Logger.getLogger(LogRecordProcessorUtil.class.getName());
  private static final ThrottlingLogger throttlingLogger = new ThrottlingLogger(logger);

  static void onEmit(LogRecordProcessor processor, Context context, ReadWriteLogRecord logRecord) {
    try {
      processor.onEmit(context, logRecord);
    } catch (Throwable t) {
      ThrowableUtil.propagateIfFatal(t);
      throttlingLogger.log(
          Level.WARNING, "LogRecordProcessor.onEmit failed. Enable FINE logging for details.");
      logger.log(Level.FINE, "LogRecordProcessor.onEmit failed", t);
    }
  }

  private LogRecordProcessorUtil() {}
}
