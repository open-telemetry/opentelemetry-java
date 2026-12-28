import org.gradle.api.DefaultTask
import org.gradle.api.JavaVersion
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.process.CommandLineArgumentProvider
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipFile
import javax.inject.Inject

plugins {
  id("otel.java-conventions")
}

description = "R8 consumer integration tests"
otelJava.moduleName.set("io.opentelemetry.integration.tests.r8")
otelJava.requireSuppressWarningsExplanation.set(false)
otelJava.osgiEnabled.set(false)
otelJava.minJavaVersionSupported.set(JavaVersion.VERSION_11)

val consumerRuntime = configurations.create("consumerRuntime") {
  isCanBeConsumed = false
}
val r8Tool = configurations.create("r8Tool") {
  isCanBeConsumed = false
  isCanBeResolved = true
  extendsFrom(configurations.getByName("dependencyManagement"))
}
val r8JavaVersion = providers.gradleProperty("r8JavaVersion").map(String::toInt).orElse(25)

abstract class OptimizeConsumer @Inject constructor(private val execOperations: ExecOperations) : DefaultTask() {
  @get:Classpath abstract val r8Classpath: ConfigurableFileCollection

  @get:Classpath abstract val consumerClasspath: ConfigurableFileCollection

  @get:InputFiles abstract val consumerClasses: ConfigurableFileCollection

  @get:InputFile abstract val rulesFile: org.gradle.api.file.RegularFileProperty

  @get:InputFile abstract val keepRulesFile: RegularFileProperty

  @get:OutputDirectory abstract val optimizedOutput: DirectoryProperty

  @get:OutputFile abstract val logFile: RegularFileProperty

  @get:org.gradle.api.tasks.Nested abstract val launcher: org.gradle.api.provider.Property<org.gradle.jvm.toolchain.JavaLauncher>

  @TaskAction
  fun optimize() {
    val javaHome = launcher.get().metadata.installationPath.asFile
    val javaExecutable = javaHome.resolve("bin").resolve(if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java")
    val output = optimizedOutput.get().asFile
    val log = logFile.get().asFile
    val processOutput = ByteArrayOutputStream()
    output.deleteRecursively()
    output.mkdirs()
    log.parentFile.mkdirs()
    val arguments = mutableListOf(
      javaExecutable.absolutePath, "-cp", r8Classpath.asPath, "com.android.tools.r8.R8",
      "--release", "--classfile", "--output", output.absolutePath,
      "--pg-conf", rulesFile.get().asFile.absolutePath,
      "--pg-conf", keepRulesFile.get().asFile.absolutePath,
      "--lib", javaHome.absolutePath
    )
    consumerClasses.files.forEach { classes ->
      if (classes.isDirectory) {
        Files.walk(classes.toPath()).use { paths ->
          paths.filter {
            Files.isRegularFile(it) && it.toString().endsWith(".class") && it.fileName.toString() != "module-info.class"
          }
            .forEach { arguments.add(it.toString()) }
        }
      } else {
        arguments.add(classes.absolutePath)
      }
    }
    consumerClasspath.files.forEach { arguments.add(it.absolutePath) }
    val result = execOperations.exec {
      commandLine(arguments)
      standardOutput = processOutput
      errorOutput = processOutput
      isIgnoreExitValue = true
    }
    Files.write(log.toPath(), processOutput.toByteArray())
    check(result.exitValue == 0) {
      "R8 optimization failed with exit code ${result.exitValue}:\n${processOutput.toString(Charsets.UTF_8.name())}"
    }
  }
}

abstract class MergeConsumerRules : DefaultTask() {
  @get:Classpath abstract val consumerClasspath: ConfigurableFileCollection

  @get:org.gradle.api.tasks.OutputFile abstract val outputFile: org.gradle.api.file.RegularFileProperty

  @TaskAction
  fun merge() {
    val target = outputFile.get().asFile.toPath()
    Files.createDirectories(target.parent)
    val path = "META-INF/proguard/consumer-rules.pro"
    val contents = consumerClasspath.files.mapNotNull { entry ->
      if (entry.isDirectory) {
        val rules = entry.toPath().resolve(path)
        if (Files.isRegularFile(rules)) String(Files.readAllBytes(rules), Charsets.UTF_8) else null
      } else {
        ZipFile(entry).use { zip ->
          zip.getEntry(path)?.let { String(zip.getInputStream(it).use { input -> input.readAllBytes() }, Charsets.UTF_8) }
        }
      }
    }
    check(contents.isNotEmpty()) { "No consumer rules found" }
    Files.write(target, contents.joinToString("\n").toByteArray(Charsets.UTF_8))
  }
}

class ConsumerClasspathArguments(@get:Classpath val files: FileCollection) : CommandLineArgumentProvider {
  override fun asArguments(): Iterable<String> = listOf("-Dio.opentelemetry.otlp.r8.consumerClasspath=${files.asPath}")
}

dependencies {
  implementation(project(":exporters:otlp:all"))
  testImplementation("com.android.tools:r8")
  add(r8Tool.name, "com.android.tools:r8")
  add(consumerRuntime.name, project(":exporters:otlp:all"))
}

val mergedRules = tasks.register("mergeConsumerRules", MergeConsumerRules::class.java) {
  consumerClasspath.from(consumerRuntime)
  outputFile.set(layout.buildDirectory.file("r8/consumer-rules.pro"))
}
val optimize = tasks.register("optimizeConsumer", OptimizeConsumer::class.java) {
  dependsOn(tasks.named("classes"), mergedRules)
  r8Classpath.from(r8Tool)
  consumerClasspath.from(consumerRuntime)
  consumerClasses.from(sourceSets.main.get().output.classesDirs)
  rulesFile.set(mergedRules.flatMap { it.outputFile })
  keepRulesFile.set(layout.projectDirectory.file("consumer-keep-rules.pro"))
  optimizedOutput.set(layout.buildDirectory.dir("r8/optimized"))
  logFile.set(layout.buildDirectory.file("r8/optimization.log"))
  launcher.set(
    javaToolchains.launcherFor {
      languageVersion.set(r8JavaVersion.map(JavaLanguageVersion::of))
    },
  )
}

tasks.test {
  dependsOn(optimize)
  systemProperty("optimizedConsumer", layout.buildDirectory.dir("r8/optimized").get().asFile.absolutePath)
  systemProperty("optimizationLog", layout.buildDirectory.file("r8/optimization.log").get().asFile.absolutePath)
  javaLauncher.set(javaToolchains.launcherFor {
    languageVersion.set(r8JavaVersion.map(JavaLanguageVersion::of))
  })
  inputs.files(consumerRuntime)
  jvmArgumentProviders.add(ConsumerClasspathArguments(consumerRuntime))
}
