plugins {
  id("otel.java-conventions")
  id("otel.publish-conventions")

  id("otel.animalsniffer-conventions")
}

description = "OpenTelemetry OkHttp Senders"
otelJava.moduleName.set("io.opentelemetry.exporter.sender.okhttp.internal")
otelJava.requireSuppressWarningsExplanation.set(false)
otelJava.osgiServiceLoaderProvides.set(listOf(
  "io.opentelemetry.sdk.common.export.GrpcSenderProvider",
  "io.opentelemetry.sdk.common.export.HttpSenderProvider"
))
// okhttp3, okio, and org.jspecify.annotations are not OSGi bundles; imports must be optional.
// (org.jspecify.annotations is pulled in by OkHttp's Kotlin-compiled types, not this bundle's code.)
otelJava.osgiUnversionedOptionalPackages.set(listOf("okhttp3", "okio", "org.jspecify.annotations"))

tasks.withType<Test>().configureEach {
  systemProperty(
    "java.security.properties",
    file("src/test/resources/enable-legacy-tls.security").absolutePath
  )
}

dependencies {
  testImplementation(project(":exporters:common"))
  implementation(project(":sdk:common"))

  annotationProcessor("com.google.auto.value:auto-value")

  implementation("com.squareup.okhttp3:okhttp")

  compileOnly("io.grpc:grpc-stub")

  testImplementation("com.linecorp.armeria:armeria-junit5")
}

testing {
  suites {
    register<JvmTestSuite>("testOkHttp4") {
      sources {
        java {
          setSrcDirs(listOf("src/test/java"))
        }
      }
      dependencies {
        implementation(project(":exporters:common"))
        implementation(project(":sdk:common"))

        implementation(platform("com.squareup.okhttp3:okhttp-bom")) {
          version {
            strictly("4.12.0")
          }
        }

        implementation("com.squareup.okhttp3:okhttp")
        implementation("com.linecorp.armeria:armeria-junit5")
      }
      targets {
        all {
          testTask {
            // Only enable test suite in GitHub CI (CI=true)
            enabled = "true".equals(System.getenv("CI"))
          }
        }
      }
    }
  }
}

tasks {
  check {
    dependsOn(testing.suites)
  }
}
