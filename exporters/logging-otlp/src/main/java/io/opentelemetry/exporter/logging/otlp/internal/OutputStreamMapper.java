/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.exporter.logging.otlp.internal;

import static java.util.Objects.requireNonNull;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import javax.annotation.Nullable;

/**
 * Maps an {@link OutputStream} before it is written to by an OTLP stdout exporter.
 *
 * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
 * at any time.
 */
@FunctionalInterface
public interface OutputStreamMapper {

  /** Maps the given {@code output} stream. */
  OutputStream map(OutputStream output) throws IOException;

  /**
   * Applies the {@code mapper} to {@code outputStream}, protecting {@link System#out} and {@link
   * System#err} from being closed when the mapped stream is closed.
   */
  @SuppressWarnings({"SystemOut", "ReferenceEquality"})
  static OutputStream mapOutputStream(
      OutputStream outputStream, @Nullable OutputStreamMapper mapper) {
    if (mapper == null) {
      return outputStream;
    }
    OutputStream targetStream =
        (outputStream == System.out || outputStream == System.err)
            ? new FilterOutputStream(outputStream) {
              @Override
              public void write(byte[] b, int off, int len) throws IOException {
                out.write(b, off, len);
              }

              @Override
              public void close() throws IOException {
                out.flush();
              }
            }
            : outputStream;
    try {
      return requireNonNull(mapper.map(targetStream), "outputStreamMapper returned null");
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to map output stream", e);
    }
  }
}
