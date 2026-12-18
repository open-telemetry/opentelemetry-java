import aQute.bnd.gradle.BundleTaskExtension
import io.opentelemetry.gradle.OtelVersionClassPlugin

plugins {
  id("otel.java-conventions")
  id("otel.publish-conventions")
  id("otel.animalsniffer-conventions")
  id("otel.jmh-conventions")
}
apply<OtelVersionClassPlugin>()

description = "OpenTelemetry SDK Common"
otelJava.moduleName.set("io.opentelemetry.sdk.common")
otelJava.osgiOptionalPackages.set(listOf("io.opentelemetry.api.incubator"))

val shadedDeps = project(":sdk:common-shaded-deps")
val shadedClasses = shadedDeps.layout.buildDirectory.dir("extracted/shadow")
val extractShadowJar = "${shadedDeps.path}:extractShadowJar"
val shadedSources = shadedDeps.file("src/main/java")
val shadedJavadocClasspath = configurations.create("shadedJavadocClasspath") {
  isCanBeConsumed = false
}

sourceSets.main {
  output.dir(shadedClasses, "builtBy" to extractShadowJar)
}

// Project dependencies compile against class directories instead of the packaged JAR.
configurations.apiElements {
  outgoing.variants.named("classes") {
    artifact(shadedClasses) {
      type = ArtifactTypeDefinition.JVM_CLASS_DIRECTORY
      builtBy(extractShadowJar)
    }
  }
}

afterEvaluate {
  tasks.jar {
    extensions.configure<BundleTaskExtension> {
      bnd("-exportcontents: !io.opentelemetry.sdk.common.internal.shaded.jctools.*,io.opentelemetry.*")
    }
  }
}

dependencies {
  api(project(":api:all"))
  compileOnly(project(":api:incubator"))
  shadedJavadocClasspath(shadedDeps)

  annotationProcessor("com.google.auto.value:auto-value")

  testAnnotationProcessor("com.google.auto.value:auto-value")

  testImplementation(project(":sdk:testing"))
  testImplementation("com.google.guava:guava-testlib")
  testImplementation("io.opentelemetry.semconv:opentelemetry-semconv-incubating")
}

tasks {
  named<Jar>("sourcesJar") {
    from(shadedSources)
  }

  javadoc {
    source(shadedSources)
    classpath += shadedJavadocClasspath
  }

  test {
    // For checking version number included in Resource.
    systemProperty("otel.test.project-version", project.version.toString())
  }
}
