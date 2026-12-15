/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.opentelemetry.internal.testing.CleanupExtension;
import io.opentelemetry.internal.testing.slf4j.SuppressLogger;
import io.opentelemetry.sdk.internal.ExtendedOpenTelemetrySdk;
import io.opentelemetry.sdk.resources.ResourceBuilder;
import io.opentelemetry.sdk.trace.samplers.ParentBasedSamplerBuilder;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.stream.Stream;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class DeclarativeConfigurationExamplesIncubatingTest {

  @RegisterExtension CleanupExtension cleanup = new CleanupExtension();

  @ParameterizedTest
  @MethodSource("incubatingExampleFiles")
  @SuppressLogger(ParentBasedSamplerBuilder.class)
  @SuppressLogger(ResourceBuilder.class)
  void parseAndCreate_IncubatingExamples(File example) throws IOException {
    assertThat(example).exists();
    try (InputStream is = Files.newInputStream(example.toPath())) {
      assertThatCode(
              () -> {
                DeclarativeConfigResult result = DeclarativeConfiguration.parseAndCreate(is);
                cleanup.addCloseable(result.getSdk());
                assertThat(result.getSdk()).isInstanceOf(ExtendedOpenTelemetrySdk.class);
              })
          .as("Example file: " + example.getName())
          .doesNotThrowAnyException();
    }
  }

  private static Stream<Arguments> incubatingExampleFiles() {
    File configRepoRoot = new File(System.getenv("CONFIG_REPO_ROOT"));
    return Stream.of(
            "examples/otel-getting-started.yaml",
            "snippets/Resource_kitchen_sink.yaml",
            "snippets/Propagator_kitchen_sink.yaml",
            "snippets/ExperimentalInstrumentation_kitchen_sink.yaml",
            "snippets/ExperimentalGeneralInstrumentation_semconv_stability_opt_in.yaml")
        .map(path -> Arguments.argumentSet(path, new File(configRepoRoot, path)));
  }
}
