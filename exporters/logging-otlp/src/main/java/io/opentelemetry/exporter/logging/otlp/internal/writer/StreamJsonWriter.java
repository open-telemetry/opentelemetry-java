/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.exporter.logging.otlp.internal.writer;

import static java.util.Objects.requireNonNull;

import io.opentelemetry.exporter.internal.marshal.Marshaler;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.internal.ThrottlingLogger;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nullable;

/**
 * This class is internal and is hence not for public use. Its APIs are unstable and can change at
 * any time.
 */
public class StreamJsonWriter implements JsonWriter {

  private static final Logger internalLogger = Logger.getLogger(StreamJsonWriter.class.getName());

  private final ThrottlingLogger logger = new ThrottlingLogger(internalLogger);

  private final String type;
  private final OutputStream outputStream;

  public StreamJsonWriter(
      OutputStream originalStream, String type, @Nullable OutputStreamMapper mapper) {
    this.outputStream = mapOutputStream(originalStream, mapper);
    this.type = type;
  }

  @SuppressWarnings({"SystemOut", "ReferenceEquality"})
  private static OutputStream mapOutputStream(
      OutputStream outputStream, @Nullable OutputStreamMapper mapper) {
    if (mapper == null) {
      return outputStream;
    }
    OutputStream targetStream =
        (outputStream == System.out || outputStream == System.err)
            ? new NonClosingOutputStream(outputStream)
            : outputStream;
    try {
      return requireNonNull(mapper.map(targetStream), "outputStreamMapper returned null");
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to map output stream", e);
    }
  }

  @Override
  public CompletableResultCode write(Marshaler exportRequest) {
    try {
      exportRequest.writeJsonTo(outputStream);
      outputStream.write('\n');
      outputStream.flush();
      return CompletableResultCode.ofSuccess();
    } catch (IOException e) {
      logger.log(Level.WARNING, "Unable to write OTLP JSON " + type, e);
      return CompletableResultCode.ofFailure();
    }
  }

  @Override
  public CompletableResultCode flush() {
    try {
      outputStream.flush();
      return CompletableResultCode.ofSuccess();
    } catch (IOException e) {
      logger.log(Level.WARNING, "Failed to flush items", e);
      return CompletableResultCode.ofFailure();
    }
  }

  @SuppressWarnings({"SystemOut", "ReferenceEquality"})
  @Override
  public CompletableResultCode close() {
    if (outputStream == System.out || outputStream == System.err) {
      // closing System.out or System.err is not allowed - it breaks the output stream
      return CompletableResultCode.ofSuccess();
    }
    try {
      outputStream.close();
      return CompletableResultCode.ofSuccess();
    } catch (IOException e) {
      logger.log(Level.WARNING, "Failed to close stream", e);
      return CompletableResultCode.ofFailure();
    }
  }

  @Override
  public String toString() {
    return "StreamJsonWriter{" + "outputStream=" + getName(outputStream) + '}';
  }

  @SuppressWarnings({"SystemOut", "ReferenceEquality"})
  private static String getName(OutputStream outputStream) {
    if (outputStream == System.out) {
      return "stdout";
    }
    if (outputStream == System.err) {
      return "stderr";
    }
    return outputStream.toString();
  }
}
