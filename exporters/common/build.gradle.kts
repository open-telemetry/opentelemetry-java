import net.ltgt.gradle.errorprone.errorprone

plugins {
  id("otel.java-conventions")
  id("otel.publish-conventions")

  id("otel.animalsniffer-conventions")
}

description = "OpenTelemetry Exporter Common"
otelJava.moduleName.set("io.opentelemetry.exporter.internal")
otelJava.requireSuppressWarningsExplanation.set(false)
otelJava.osgiOptionalPackages.set(listOf("io.opentelemetry.api.incubator.config", "io.opentelemetry.sdk.autoconfigure.spi"))
// sun.misc, io.grpc, and org.jspecify are not OSGi bundles and have no package versioning; must use unversioned optional.
otelJava.osgiUnversionedOptionalPackages.set(listOf("sun.misc", "io.grpc", "org.jspecify.annotations"))
// This bundle's exporters load sender implementations via SPI.
otelJava.osgiServiceLoaderRequires.set(listOf(
  "io.opentelemetry.sdk.common.export.GrpcSenderProvider",
  "io.opentelemetry.sdk.common.export.HttpSenderProvider"
))

java {
  sourceSets {
    create("java9") {
      java {
        srcDir("src/main/java9")
      }
      // Make java9 source set depend on main source set
      // since VarHandleStringEncoder implements StringEncoder from the main source set
      compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath
    }
  }
}

// Configure java9 compilation to see main source classes
sourceSets.named("java9") {
  compileClasspath += sourceSets.main.get().output
}

tasks.named<JavaCompile>("compileJava9Java") {
  options.release.set(9)
}

tasks.named<Jar>("jar") {
  manifest {
    attributes["Multi-Release"] = "true"
  }
  from(sourceSets.named("java9").get().output) {
    into("META-INF/versions/9")
  }
}

// Configure test to include java9 classes when running on Java 9+
// so that StringEncoderHolder.createUnsafeEncoder() can instantiate the Java 9 version
val javaVersion = JavaVersion.current()
if (javaVersion >= JavaVersion.VERSION_1_9) {
  sourceSets.named("test") {
    runtimeClasspath += sourceSets.named("java9").get().output
  }
}

val versions = project.property("versions") as Map<*, *>
dependencies {
  api(project(":api:all"))
  compileOnly(project(":sdk-extensions:autoconfigure-spi"))

  compileOnly(project(":api:incubator"))
  compileOnly(project(":sdk:common"))
  compileOnly(project(":exporters:common:compile-stub"))

  compileOnly("org.codehaus.mojo:animal-sniffer-annotations")

  annotationProcessor("com.google.auto.value:auto-value")

  // sun.misc.Unsafe from the JDK isn't found by the compiler, we provide our own trimmed down
  // version that we can compile against.
  compileOnly("io.grpc:grpc-stub")

  testImplementation(project(":sdk:common"))
  testImplementation(project(":sdk:testing"))

  testImplementation("com.google.protobuf:protobuf-java-util")
  testImplementation("com.linecorp.armeria:armeria-junit5")
  testImplementation("com.google.api.grpc:proto-google-common-protos")
  testImplementation("io.grpc:grpc-testing")
  testImplementation("edu.berkeley.cs.jqf:jqf-fuzz")
  testRuntimeOnly("io.grpc:grpc-netty-shaded")
}

val testJavaVersion = project.findProperty("testJavaVersion") as String?

testing {
  suites {
    register<JvmTestSuite>("testSenderProvider") {
      dependencies {
        implementation(project(":exporters:sender:jdk"))
        implementation(project(":exporters:sender:okhttp"))
        implementation(project(":exporters:sender:grpc-managed-channel"))
        implementation(project(":sdk:common"))
      }
      targets {
        all {
          testTask {
            enabled = !testJavaVersion.equals("8")
          }
        }
      }
    }
  }
  suites {
    register<JvmTestSuite>("testWithoutUnsafe") {}
  }
}

tasks {
  check {
    dependsOn(testing.suites)
  }

  withType<JavaCompile>().configureEach {
    // This check activates when gauvaa is available at compile time. Deactivate because guava is only present due to a transitive compileOnly dependency.
    options.errorprone.disable("PreferPreconditions")
  }

  withType<Test> {
    // Allow VarHandle access to String internals
    // generally users won't do this and so won't get the VarHandle implementation
    // but the Java agent is able to automatically open these modules
    // (see ModuleOpener.java in that repository)
    jvmArgs("--add-opens=java.base/java.lang=ALL-UNNAMED")
    jvmArgs("-XX:+IgnoreUnrecognizedVMOptions") // needed for Java 8
  }
}

afterEvaluate {
  tasks.named<JavaCompile>("compileTestSenderProviderJava") {
    options.release.set(11)
  }
}
