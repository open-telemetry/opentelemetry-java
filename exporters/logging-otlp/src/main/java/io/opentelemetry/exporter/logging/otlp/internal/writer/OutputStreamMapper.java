/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.exporter.logging.otlp.internal.writer;

import java.io.IOException;
import java.io.OutputStream;

/**
 * Maps an {@link OutputStream} before it is written to by an OTLP stdout exporter.
 *
 * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
 * at any time.
 */
@FunctionalInterface
public interface OutputStreamMapper {

  /**
   * Maps the given {@code output} stream.
   *
   * @param output the destination stream
   * @return the stream the exporter writes to
   * @throws IOException if the mapped stream cannot be created
   */
  OutputStream map(OutputStream output) throws IOException;
}
