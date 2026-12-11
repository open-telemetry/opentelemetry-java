/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.integrationtest.proguard;

import static org.assertj.core.api.Assertions.assertThat;

import com.android.tools.r8.R8;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OtlpProguardConsumerTest {

  private static final List<String> OPTIONAL_TYPES =
      Arrays.asList(
          "io.opentelemetry.api.incubator.trace.ExtendedSpanBuilder",
          "io.opentelemetry.api.incubator.trace.ExtendedTracer",
          "io.opentelemetry.sdk.autoconfigure.spi.internal.AutoConfigureListener",
          "io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider",
          "io.opentelemetry.sdk.autoconfigure.spi.logs.ConfigurableLogRecordExporterProvider",
          "io.opentelemetry.sdk.autoconfigure.spi.metrics.ConfigurableMetricExporterProvider",
          "io.opentelemetry.sdk.autoconfigure.spi.traces.ConfigurableSpanExporterProvider");

  @TempDir Path tempDir;

  @Test
  void bundledConsumerRulesSuppressMissingOptionalTypes() throws Exception {
    List<Path> consumerClasspath = getConsumerClasspath();
    Path consumerRules = extractConsumerRules(consumerClasspath);
    String consumerRulesText =
        new String(Files.readAllBytes(consumerRules), StandardCharsets.UTF_8);
    for (String optionalType : OPTIONAL_TYPES) {
      assertThat(consumerRulesText).contains("-dontwarn " + optionalType);
    }
    Path consumerClass =
        getCodeSource(OtlpProguardConsumer.class)
            .resolve("io/opentelemetry/integrationtest/proguard/OtlpProguardConsumer.class");
    Path keepRules = tempDir.resolve("consumer-keep-rules.pro");
    Files.write(
        keepRules,
        Arrays.asList(
            "-keep class io.opentelemetry.integrationtest.proguard.OtlpProguardConsumer {",
            "  public static void main(java.lang.String[]);",
            "}",
            "# These optional classes belong to transitive dependencies, not the OTLP metadata under test.",
            "-dontwarn com.google.auto.value.**",
            "-dontwarn com.google.errorprone.annotations.**",
            "-dontwarn javax.annotation.**",
            "-dontwarn org.bouncycastle.jsse.**",
            "-dontwarn org.codehaus.mojo.animal_sniffer.**",
            "-dontwarn org.conscrypt.**",
            "-dontwarn org.jspecify.annotations.**",
            "-dontwarn org.openjsse.**"),
        StandardCharsets.UTF_8);

    R8Result withConsumerRules =
        runR8(
            consumerClass,
            consumerClasspath,
            keepRules,
            consumerRules,
            tempDir.resolve("with-rules"));
    assertThat(withConsumerRules.exitCode)
        .withFailMessage(
            "R8 failed with the packaged consumer rules:\n%s", withConsumerRules.output)
        .isZero();
    for (String optionalType : OPTIONAL_TYPES) {
      assertThat(withConsumerRules.output).doesNotContain("Missing class " + optionalType);
    }
  }

  private static List<Path> getConsumerClasspath() {
    String classpath = System.getProperty("io.opentelemetry.otlp.r8.consumerClasspath");
    assertThat(classpath).isNotBlank();
    List<Path> entries = new ArrayList<>();
    for (String entry : classpath.split(File.pathSeparator)) {
      if (!entry.isEmpty()) {
        entries.add(Paths.get(entry));
      }
    }
    return entries;
  }

  private Path extractConsumerRules(List<Path> consumerClasspath) throws IOException {
    Path output = tempDir.resolve("consumer-rules.pro");
    String pathInJar = "META-INF/proguard/consumer-rules.pro";
    for (Path entry : consumerClasspath) {
      if (Files.isDirectory(entry)) {
        Path rules = entry.resolve(pathInJar);
        if (Files.isRegularFile(rules)) {
          return Files.copy(rules, output);
        }
      } else if (Files.isRegularFile(entry)) {
        try (ZipFile zipFile = new ZipFile(entry.toFile())) {
          ZipEntry rules = zipFile.getEntry(pathInJar);
          if (rules != null) {
            try (InputStream input = zipFile.getInputStream(rules)) {
              Files.copy(input, output);
              return output;
            }
          }
        }
      }
    }
    throw new AssertionError("OTLP consumer rules were not found on the consumer classpath");
  }

  private static R8Result runR8(
      Path consumerClass,
      List<Path> consumerClasspath,
      Path keepRules,
      Path consumerRules,
      Path outputDirectory)
      throws IOException, InterruptedException, URISyntaxException {
    Path r8Jar = getCodeSource(R8.class);
    Path javaHome = Paths.get(System.getProperty("java.home"));
    String javaExecutable =
        System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
    Path logFile = outputDirectory.resolveSibling(outputDirectory.getFileName() + ".log");
    Files.createDirectories(outputDirectory);

    List<String> command = new ArrayList<>();
    command.add(javaHome.resolve("bin").resolve(javaExecutable).toString());
    command.add("-cp");
    command.add(r8Jar.toString());
    command.add("com.android.tools.r8.R8");
    command.add("--release");
    command.add("--classfile");
    command.add("--output");
    command.add(outputDirectory.toString());
    command.add("--pg-conf");
    command.add(keepRules.toString());
    if (consumerRules != null) {
      command.add("--pg-conf");
      command.add(consumerRules.toString());
    }
    command.add("--lib");
    command.add(javaHome.toString());
    command.add(consumerClass.toString());
    for (Path classpathEntry : consumerClasspath) {
      command.add(classpathEntry.toString());
    }

    Process process =
        new ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(logFile.toFile())
            .start();
    if (!process.waitFor(2, TimeUnit.MINUTES)) {
      process.destroyForcibly();
      throw new AssertionError("R8 did not finish within two minutes");
    }
    return new R8Result(
        process.exitValue(), new String(Files.readAllBytes(logFile), StandardCharsets.UTF_8));
  }

  private static Path getCodeSource(Class<?> type) throws URISyntaxException {
    return Paths.get(type.getProtectionDomain().getCodeSource().getLocation().toURI());
  }

  private static final class R8Result {

    private final int exitCode;
    private final String output;

    private R8Result(int exitCode, String output) {
      this.exitCode = exitCode;
      this.output = output;
    }
  }
}
