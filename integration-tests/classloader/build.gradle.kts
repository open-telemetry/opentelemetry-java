plugins {
  id("otel.java-conventions")
}

description = "OpenTelemetry Class Loader Integration Tests"
otelJava.moduleName.set("io.opentelemetry.integration.tests.classloader")
otelJava.requireSuppressWarningsExplanation.set(false)
otelJava.osgiEnabled.set(false)

dependencies {
  testImplementation(project(":exporters:otlp:all"))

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

// On Java 8 this test can time out after shutdown with no strong path to the loader in
// the heap. Limit compilation to C1 for this test on that JDK to make unloading predictable.
if (providers.gradleProperty("testJavaVersion").orNull == "8") {
  tasks.withType<Test>().configureEach {
    jvmArgs("-XX:TieredStopAtLevel=1")
  }
}

// Skip ossIndexAudit on test module
tasks.named("ossIndexAudit") {
  enabled = false
}
