/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.integrationtest;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.common.ComponentLoader;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.export.HttpResponse;
import io.opentelemetry.sdk.common.export.HttpSender;
import io.opentelemetry.sdk.common.export.HttpSenderConfig;
import io.opentelemetry.sdk.common.export.HttpSenderProvider;
import io.opentelemetry.sdk.common.export.MessageWriter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Emits and exports a span using the SDK and OTLP exporter APIs.
 *
 * <p>This class is loaded reflectively by {@link ClassLoaderCollectionTest} in an isolated class
 * loader, so it must not reference anything from the test class loader. The HTTP sender is replaced
 * through {@link ComponentLoader} so the test exercises the exporter marshalling path without
 * opening a socket.
 *
 * <p>This class is internal and is hence not for public use. Its APIs are unstable and can change
 * at any time.
 */
public final class ClassLoaderCollectionApp {

  private static final AtomicBoolean SENT = new AtomicBoolean();

  private ClassLoaderCollectionApp() {}

  public static void run() {
    OtlpHttpSpanExporter exporter =
        OtlpHttpSpanExporter.builder()
            .setEndpoint("http://localhost:4318/v1/traces")
            .setComponentLoader(new NoNetworkComponentLoader())
            .build();
    SdkTracerProvider tracerProvider =
        SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
    try {
      Span span = tracerProvider.get("classloader-test").spanBuilder("export").startSpan();
      span.end();
    } finally {
      tracerProvider.close();
    }
    if (!SENT.get()) {
      throw new IllegalStateException("expected the OTLP exporter to write a request message");
    }
  }

  private static final class NoNetworkComponentLoader implements ComponentLoader {
    @Override
    public <T> Iterable<T> load(Class<T> spiClass) {
      if (spiClass == HttpSenderProvider.class) {
        return Collections.singletonList(spiClass.cast(new NoNetworkHttpSenderProvider()));
      }
      return Collections.emptyList();
    }
  }

  private static final class NoNetworkHttpSenderProvider implements HttpSenderProvider {
    @Override
    public HttpSender createSender(HttpSenderConfig config) {
      return new NoNetworkHttpSender();
    }
  }

  private static final class NoNetworkHttpSender implements HttpSender {
    @Override
    public void send(
        MessageWriter messageWriter,
        Consumer<HttpResponse> onResponse,
        Consumer<Throwable> onError) {
      try {
        messageWriter.writeMessage(new DiscardingOutputStream());
      } catch (IOException e) {
        onError.accept(e);
        return;
      }
      SENT.set(true);
      onResponse.accept(new NoContentResponse());
    }

    @Override
    public CompletableResultCode shutdown() {
      return CompletableResultCode.ofSuccess();
    }
  }

  private static final class NoContentResponse implements HttpResponse {
    @Override
    public int getStatusCode() {
      return 200;
    }

    @Override
    public String getStatusMessage() {
      return "OK";
    }

    @Override
    public byte[] getResponseBody() {
      return new byte[0];
    }
  }

  private static final class DiscardingOutputStream extends OutputStream {
    @Override
    public void write(int b) {}

    @Override
    public void write(byte[] b, int off, int len) {}
  }
}
