import io.opentelemetry.gradle.OtelJavaExtension
import net.ltgt.gradle.errorprone.CheckSeverity
import net.ltgt.gradle.errorprone.errorprone
import org.gradle.api.JavaVersion
import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
  `java-library`

  checkstyle
  eclipse
  idea

  id("biz.aQute.bnd.builder")
  id("otel.errorprone-conventions")
  id("otel.jacoco-conventions")
  id("otel.spotless-conventions")
  id("org.sonatype.gradle.plugins.scan")
}

val otelJava = extensions.create<OtelJavaExtension>("otelJava")

base {
  // May be set already by a parent project, only set if not.
  // TODO(anuraaga): Make this less hacky by creating a "module group" plugin.
  if (!archivesName.get().startsWith("opentelemetry-")) {
    archivesName.set("opentelemetry-$name")
  }
}

// normalize timestamps and file ordering in jars, making the outputs reproducible
// see open-telemetry/opentelemetry-java#4488
tasks.withType<AbstractArchiveTask>().configureEach {
  isPreserveFileTimestamps = false
  isReproducibleFileOrder = true
}

java {
  toolchain {
    languageVersion.set(JavaLanguageVersion.of(25))
  }

  withJavadocJar()
  withSourcesJar()
}

checkstyle {
  configDirectory.set(file("$rootDir/buildscripts/"))
  toolVersion = "14.5.0"
  isIgnoreFailures = false
  configProperties["rootDir"] = rootDir
}

ossIndexAudit {
  // Guide PAT authentication ignores this, but the scan plugin requires it.
  username = "unused"
  password = System.getenv("SONATYPE_GUIDE_PAT") ?: ""
  outputFormat = org.sonatype.gradle.plugins.scan.ossindex.OutputFormat.JSON_CYCLONE_DX_1_4
  isPrintBanner = false
}

val testJavaVersion = gradle.startParameter.projectProperties.get("testJavaVersion")?.let(JavaVersion::toVersion)

tasks {
  withType<JavaCompile>().configureEach {
    with(options) {
      errorprone.check(
        "SuppressWarningsWithoutExplanation",
        otelJava.requireSuppressWarningsExplanation.map {
          if (it) CheckSeverity.ERROR else CheckSeverity.OFF
        },
      )

      release.set(otelJava.minJavaVersionSupported.map { it.majorVersion.toInt() })

      if (name != "jmhCompileGeneratedClasses") {
        compilerArgs.addAll(
          listOf(
            "-Xlint:all",
            // We suppress the "try" warning because it disallows managing an auto-closeable with
            // try-with-resources without referencing the auto-closeable within the try block.
            "-Xlint:-try",
            // We suppress the "processing" warning as suggested in
            // https://groups.google.com/forum/#!topic/bazel-discuss/_R3A9TJSoPM
            "-Xlint:-processing",
            // We suppress the "options" warning because it prevents compilation on modern JDKs
            "-Xlint:-options",
            "-Xlint:-serial",
            "-Xlint:-this-escape",
            // We suppress the "deprecation" warning because --release 8 causes javac to warn on
            // importing deprecated classes (fixed in JDK 9+, see https://bugs.openjdk.org/browse/JDK-8032211).
            // We use a custom Error Prone check instead (OtelDeprecatedApiUsage).
            "-Xlint:-deprecation",
            // Fail build on any warning
            "-Werror",
          ),
        )
      }

      encoding = "UTF-8"

      if (name.contains("Test")) {
        // serialVersionUID is basically guaranteed to be useless in tests
        compilerArgs.add("-Xlint:-serial")
      }
    }
  }

  withType<Test>().configureEach {
    useJUnitPlatform()

    val defaultMaxRetries = if (System.getenv().containsKey("CI")) 2 else 0
    val maxTestRetries = gradle.startParameter.projectProperties["maxTestRetries"]?.toInt() ?: defaultMaxRetries

    develocity.testRetry {
      // You can see tests that were retried by this mechanism in the collected test reports and build scans.
      maxRetries.set(maxTestRetries);
    }

    testLogging {
      exceptionFormat = TestExceptionFormat.FULL
      showExceptions = true
      showCauses = true
      showStackTraces = true

      showStandardStreams = true
    }
    maxHeapSize = "1500m"

    doFirst {
      // Test dependencies (mockito and assertj) still use Unsafe memory-access methods deprecated by JEP 498.
      if (javaLauncher.get().metadata.languageVersion.asInt() >= 24) {
        jvmArgs("--sun-misc-unsafe-memory-access=allow")
      }
    }
  }

  withType<Javadoc>().configureEach {
    exclude("io/opentelemetry/**/internal/**")

    with(options as StandardJavadocDocletOptions) {
      source = "8"
      encoding = "UTF-8"
      docEncoding = "UTF-8"
      breakIterator(true)

      addBooleanOption("html5", true)
      addBooleanOption("Xdoclint:all,-missing", true)
    }
  }

  afterEvaluate {
    if (otelJava.osgiEnabled.get()) {
      named<Jar>("jar") {
        // Configure OSGi metadata
        bundle {
          // Compute import packages.
          // Certain packages like javax.annotation.* are always optional.
          // Modules may have additional optional packages, typically corresponding to compileOnly dependencies.
          // Append wildcard "*" last to import any other referenced packages.
          val optionalPackages = mutableListOf("javax.annotation")
          optionalPackages.addAll(otelJava.osgiOptionalPackages.get())
          val importPackages = optionalPackages.joinToString(",") { "$it.*;resolution:=optional;version=\"\${@}\"" } + ",*"

          // Packages not on the compile classpath (e.g. due to circular dependencies) cannot use
          // version="${@}" since BND cannot resolve the version. Add them as optional imports without
          // a version constraint; they are listed before the wildcard so BND uses our explicit
          // instruction rather than auto-detecting them with a version.
          val unversionedOptionalPackages = otelJava.osgiUnversionedOptionalPackages.get()
          val unversionedImports = unversionedOptionalPackages.joinToString(",") { "$it.*;resolution:=optional" }
          val fullImportPackages = if (unversionedImports.isNotEmpty()) "$unversionedImports,$importPackages" else importPackages

          // BND uses the first matching rule, so exclusions must precede the wildcard.
          val exportExclusions = otelJava.osgiExcludedExports.get().map { "!$it.*" }
          val bndInstructions = mutableMapOf(
            "-exportcontents" to (exportExclusions + "io.opentelemetry.*").joinToString(","),
            "Import-Package" to fullImportPackages
          )

          // OSGi ServiceLoader Mediator capabilities.
          // Providers declare what SPI implementations they register via META-INF/services.
          // Consumers declare what SPI interfaces they discover at runtime via ServiceLoader.
          // Both require the corresponding extender from a ServiceLoader mediator (e.g. SPI Fly).
          val slProvides = otelJava.osgiServiceLoaderProvides.get()
          val slRequires = otelJava.osgiServiceLoaderRequires.get()
          val requireClauses = mutableListOf<String>()

          if (slProvides.isNotEmpty()) {
            bndInstructions["Provide-Capability"] = slProvides.joinToString(",") {
              "osgi.serviceloader;osgi.serviceloader=\"$it\""
            }
            requireClauses.add("osgi.extender;filter:=\"(osgi.extender=osgi.serviceloader.registrar)\"")
          }
          if (slRequires.isNotEmpty()) {
            slRequires.forEach {
              // resolution:=optional: hints the BND resolver to include provider bundles.
              // Does not add the processor extender — use osgiServiceLoaderProcessor for that.
              requireClauses.add("osgi.serviceloader;filter:=\"(osgi.serviceloader=$it)\";cardinality:=multiple;resolution:=optional")
            }
          }
          if (otelJava.osgiServiceLoaderProcessor.get()) {
            // Mandatory: actively pulls a ServiceLoader processor (e.g. SPI Fly) into the resolved
            // bundle set so that ServiceLoader.load() calls are routed via the OSGi service registry.
            // Set on whichever bundle contains the ServiceLoader.load() call site.
            requireClauses.add("osgi.extender;filter:=\"(osgi.extender=osgi.serviceloader.processor)\"")
          }
          if (requireClauses.isNotEmpty()) {
            bndInstructions["Require-Capability"] = requireClauses.joinToString(",")
          }

          bnd(bndInstructions)
        }
      }
    }
  }

  withType<Jar>().configureEach {
    inputs.property("moduleName", otelJava.moduleName)

    manifest {
      attributes(
        "Automatic-Module-Name" to otelJava.moduleName,
        "Built-By" to System.getProperty("user.name"),
        "Built-JDK" to System.getProperty("java.version"),
        "Implementation-Title" to project.name,
        "Implementation-Version" to project.version,
      )
    }
  }

  afterEvaluate {
    withType<Javadoc>().configureEach {
      with(options as StandardJavadocDocletOptions) {
        val title = "${project.description}"
        docTitle = title
        windowTitle = title
      }
    }
  }
}

afterEvaluate {
  tasks.withType<Test>().configureEach {
    if (testJavaVersion != null) {
      javaLauncher.set(
        javaToolchains.launcherFor {
          languageVersion.set(JavaLanguageVersion.of(testJavaVersion.majorVersion))
        }
      )
      isEnabled = isEnabled && testJavaVersion >= otelJava.minJavaVersionSupported.get()
    }
  }
}

// Add version information to published artifacts.
plugins.withId("otel.publish-conventions") {
  tasks {
    register("generateVersionResource") {
      val moduleName = otelJava.moduleName
      val propertiesDir = moduleName.map { File(layout.buildDirectory.asFile.get(), "generated/properties/${it.replace('.', '/')}") }
      val versionProperty = project.version.toString()

      inputs.property("project.version", versionProperty)
      outputs.dir(propertiesDir)

      doLast {
        File(propertiesDir.get(), "version.properties").writeText("sdk.version=${versionProperty}")
      }
    }
  }

  sourceSets {
    main {
      output.dir("${layout.buildDirectory.asFile.get()}/generated/properties", "builtBy" to "generateVersionResource")
    }
  }
}

configurations.configureEach {
  resolutionStrategy {
    failOnVersionConflict()
    preferProjectModules()
  }
}

val dependencyManagement = configurations.create("dependencyManagement") {
  isCanBeConsumed = false
  isCanBeResolved = false
}

val mockitoAgent = configurations.create("mockitoAgent") {
  extendsFrom(dependencyManagement)
}

dependencies {
  dependencyManagement(platform(project(":dependencyManagement")))
  afterEvaluate {
    configurations.configureEach {
      if (isCanBeResolved && !isCanBeConsumed) {
        extendsFrom(dependencyManagement)
      }
    }
  }

  mockitoAgent("org.mockito:mockito-core")

  compileOnly("com.google.auto.value:auto-value-annotations")
  compileOnly("com.google.code.findbugs:jsr305")

  // Workaround for @javax.annotation.Generated
  // see: https://github.com/grpc/grpc-java/issues/3633
  compileOnly("javax.annotation:javax.annotation-api")

  modules {
    // checkstyle uses the very old google-collections which causes Java 9 module conflict with
    // guava which is also on the classpath
    module("com.google.collections:google-collections") {
      replacedBy("com.google.guava:guava", "google-collections is now part of Guava")
    }
  }
}

testing {
  suites.withType(JvmTestSuite::class).configureEach {
    useJUnitJupiter()

    dependencies {
      implementation(project())

      implementation(project(":testing-internal"))

      compileOnly("com.google.auto.value:auto-value-annotations")
      compileOnly("com.google.errorprone:error_prone_annotations")
      compileOnly("com.google.code.findbugs:jsr305")

      implementation("nl.jqno.equalsverifier:equalsverifier")
      implementation("org.mockito:mockito-core")
      implementation("org.mockito:mockito-junit-jupiter")
      implementation("org.assertj:assertj-core")
      implementation("org.awaitility:awaitility")
      implementation("org.junit-pioneer:junit-pioneer")
      implementation("io.github.netmikey.logunit:logunit-jul")

      runtimeOnly("org.slf4j:slf4j-simple")
    }

    targets {
      all {
        testTask.configure {
          systemProperty("java.util.logging.config.class", "io.opentelemetry.internal.testing.slf4j.JulBridgeInitializer")
          systemProperty("org.slf4j.simpleLogger.log.io.micrometer.core.instrument.MeterRegistry", "error")
          systemProperty("org.slf4j.simpleLogger.log.tc", "error")
          // Silence ApiUsageLogger output in tests. Includes the one-shot WARNING that fires on
          // first misuse plus the per-event FINEST logs. Tests that intentionally exercise API
          // misuse can re-enable this logger locally with @SuppressLogger or a Handler override.
          systemProperty("org.slf4j.simpleLogger.log.io.opentelemetry.usage", "off")

          // Starting in java 21, dynamically attaching agents triggers warnings. Mockito depends on
          // agents to redefine classes. Hence, on java 21+ we get warnings of the form:
          //    WARNING: A Java agent has been loaded dynamically (/Users/jberg/.gradle/caches/modules-2/files-2.1/net.bytebuddy/byte-buddy-agent/1.12.19/450917cf3b358b691a824acf4c67aa89c826f67e/byte-buddy-agent-1.12.19.jar)
          //    WARNING: If a serviceability tool is in use, please run with -XX:+EnableDynamicAgentLoading to hide this warning
          //    WARNING: If a serviceability tool is not in use, please run with -Djdk.instrument.traceUsage for more information
          //    WARNING: Dynamic loading of agents will be disallowed by default in a future release
          // To remove these warnings, we attach the byte-buddy-agent used by mockito directly.
          val mockitoAgent: FileCollection = mockitoAgent
          doFirst {
            // -Xshare:off: the agent appends to the bootstrap classpath, which disables CDS and
            // causes a warning in every test process without it.
            val mockitoAgentJar = mockitoAgent.files.single { it.name.contains("byte-buddy-agent")}
            jvmArgs("-Xshare:off", "-javaagent:${mockitoAgentJar}")
          }
        }
      }
    }
  }
}
