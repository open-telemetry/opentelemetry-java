plugins {
  id("otel.java-conventions")
}

description = "OTLP Exporter Integration Tests"
otelJava.moduleName.set("io.opentelemetry.integration.tests.otlp")
otelJava.requireSuppressWarningsExplanation.set(false)
otelJava.osgiEnabled.set(false)

val r8ConsumerRuntime = configurations.create("r8ConsumerRuntime") {
  isCanBeConsumed = false
}

dependencies {
  api("org.testcontainers:testcontainers-junit-jupiter")

  implementation(project(":exporters:otlp:all"))
  implementation(project(":api:incubator"))

  compileOnly("com.google.errorprone:error_prone_annotations")

  implementation("com.linecorp.armeria:armeria-grpc-protocol")
  implementation("com.linecorp.armeria:armeria-junit5")
  implementation("io.opentelemetry.proto:opentelemetry-proto")
  implementation("org.assertj:assertj-core")
  implementation("org.awaitility:awaitility")
  implementation("org.junit.jupiter:junit-jupiter-params")

  add(r8ConsumerRuntime.name, project(":exporters:otlp:all"))
}

testing {
  suites {
    register<JvmTestSuite>("testGrpcJava") {
      dependencies {
        runtimeOnly("io.grpc:grpc-netty-shaded")
        runtimeOnly("io.grpc:grpc-stub")
      }
    }

    register<JvmTestSuite>("testR8Consumer") {
      dependencies {
        implementation("com.android.tools:r8")
        implementation(project(":exporters:otlp:all"))
      }
      targets {
        all {
          testTask.configure {
            doFirst {
              systemProperty("io.opentelemetry.otlp.r8.consumerClasspath", r8ConsumerRuntime.asPath)
            }
          }
        }
      }
    }
  }
}

tasks {
  // Don't need javadoc.
  javadoc {
    isEnabled = false
  }

  check {
    dependsOn(testing.suites)
  }
}

// Skip ossIndexAudit on test module
tasks.named("ossIndexAudit") {
  enabled = false
}
