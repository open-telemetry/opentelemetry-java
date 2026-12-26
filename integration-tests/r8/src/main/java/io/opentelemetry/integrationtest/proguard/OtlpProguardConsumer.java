/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.integrationtest.proguard;

import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter;

/** Minimal application that consumes the OTLP exporter without optional OpenTelemetry APIs. */
public final class OtlpProguardConsumer {

  private OtlpProguardConsumer() {}

  public static void main(String[] args) {
    OtlpGrpcSpanExporter.builder().setEndpoint("http://localhost:4317").build().shutdown();
    OtlpHttpSpanExporter.builder()
        .setEndpoint("http://localhost:4318/v1/traces")
        .build()
        .shutdown();
  }
}
