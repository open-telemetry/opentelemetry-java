plugins {
  id("otel.java-conventions")
}

description = "OpenTelemetry Class Loader Integration Tests"
otelJava.moduleName.set("io.opentelemetry.integration.tests.classloader")
otelJava.requireSuppressWarningsExplanation.set(false)
otelJava.osgiEnabled.set(false)

dependencies {
  testImplementation(project(":exporters:otlp:all"))
  testImplementation("com.squareup.okhttp3:okhttp")

  testImplementation("com.google.guava:guava-testlib")
  testImplementation("com.linecorp.armeria:armeria-junit5")
  testImplementation("io.opentelemetry.proto:opentelemetry-proto")
}

tasks {
  // Don't need javadoc.
  javadoc {
    isEnabled = false
  }
}

// Skip ossIndexAudit on test module
tasks.named("ossIndexAudit") {
  enabled = false
}
