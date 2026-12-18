/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.exporter.logging.otlp;

import static java.util.Collections.emptyMap;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import com.google.common.collect.ImmutableList;
import io.github.netmikey.logunit.api.LogCapturer;
import io.opentelemetry.api.config.DeclarativeConfigProperties;
import io.opentelemetry.exporter.logging.otlp.internal.OutputStreamMapper;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigurationException;
import io.opentelemetry.sdk.autoconfigure.spi.declarativeconfig.ComponentProvider;
import io.opentelemetry.sdk.autoconfigure.spi.internal.DefaultConfigProperties;
import io.opentelemetry.sdk.common.export.MemoryMode;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import javax.annotation.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.skyscreamer.jsonassert.JSONAssert;
import org.slf4j.event.LoggingEvent;

abstract class AbstractOtlpStdoutExporterTest<T> {

  private static PrintStream systemOut;

  private static final String TYPE = "experimental-otlp/stdout";

  private static final ByteArrayOutputStream SYSTEM_OUT_STREAM = new ByteArrayOutputStream();
  private static final PrintStream SYSTEM_OUT_PRINT_STREAM = new PrintStream(SYSTEM_OUT_STREAM);

  @RegisterExtension LogCapturer logs;
  private int skipLogs;
  private final String defaultConfigString;
  private final TestDataExporter<? super T> testDataExporter;
  protected final Class<?> exporterClass;
  private final Class<?> providerClass;
  private final Class<?> componentProviderType;

  @TempDir Path tempDir;

  public AbstractOtlpStdoutExporterTest(
      TestDataExporter<? super T> testDataExporter,
      Class<?> exporterClass,
      Class<?> providerClass,
      Class<?> componentProviderType,
      String defaultConfigString) {
    this.testDataExporter = testDataExporter;
    this.exporterClass = exporterClass;
    this.providerClass = providerClass;
    logs = LogCapturer.create().captureForType(exporterClass);
    this.defaultConfigString = defaultConfigString;
    this.componentProviderType = componentProviderType;
  }

  protected abstract T createExporter(
      @Nullable OutputStream outputStream, MemoryMode memoryMode, boolean wrapperJsonObject);

  protected abstract T createExporter(
      OutputStream outputStream, OutputStreamMapper outputStreamMapper);

  protected abstract T createExporterWithMapperBeforeOutput(
      OutputStream outputStream, OutputStreamMapper outputStreamMapper);

  protected abstract T createDefaultExporter();

  @SuppressWarnings("JdkObsolete") // Recommended alternative was introduced in java 10
  private String output(@Nullable OutputStream outputStream, @Nullable Path file) {
    if (outputStream == null) {
      return logs.getEvents().stream()
          .skip(skipLogs)
          .map(LoggingEvent::getMessage)
          .reduce("", (a, b) -> a + b + "\n")
          .trim();
    }

    if (file != null) {
      try {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8).trim();
      } catch (IOException e) {
        throw new RuntimeException(e);
      }
    }

    try {
      return SYSTEM_OUT_STREAM.toString(StandardCharsets.UTF_8.name()).trim();
    } catch (UnsupportedEncodingException e) {
      throw new RuntimeException(e);
    }
  }

  @BeforeAll
  @SuppressWarnings("SystemOut")
  static void setUpStatic() {
    systemOut = System.out;
    System.setOut(SYSTEM_OUT_PRINT_STREAM);
  }

  @AfterAll
  @SuppressWarnings("SystemOut")
  static void tearDownStatic() {
    System.setOut(systemOut);
  }

  @BeforeEach
  void setUp() {
    SYSTEM_OUT_STREAM.reset();
  }

  enum OutputType {
    LOGGER,
    SYSTEM_OUT,
    FILE,
    FILE_AND_BUFFERED_WRITER
  }

  static Stream<Arguments> exportTestCases() {
    return ImmutableList.of(
        testCase(OutputType.SYSTEM_OUT, MemoryMode.IMMUTABLE_DATA, /* wrapperJsonObject= */ true),
        testCase(OutputType.SYSTEM_OUT, MemoryMode.IMMUTABLE_DATA, /* wrapperJsonObject= */ false),
        testCase(OutputType.FILE, MemoryMode.IMMUTABLE_DATA, /* wrapperJsonObject= */ true),
        testCase(OutputType.FILE, MemoryMode.IMMUTABLE_DATA, /* wrapperJsonObject= */ false),
        testCase(
            OutputType.FILE_AND_BUFFERED_WRITER,
            MemoryMode.IMMUTABLE_DATA,
            /* wrapperJsonObject= */ true),
        testCase(
            OutputType.FILE_AND_BUFFERED_WRITER,
            MemoryMode.IMMUTABLE_DATA,
            /* wrapperJsonObject= */ false),
        testCase(OutputType.LOGGER, MemoryMode.IMMUTABLE_DATA, /* wrapperJsonObject= */ true),
        testCase(OutputType.LOGGER, MemoryMode.IMMUTABLE_DATA, /* wrapperJsonObject= */ false),
        testCase(OutputType.SYSTEM_OUT, MemoryMode.REUSABLE_DATA, /* wrapperJsonObject= */ true),
        testCase(OutputType.SYSTEM_OUT, MemoryMode.REUSABLE_DATA, /* wrapperJsonObject= */ false),
        testCase(OutputType.FILE, MemoryMode.REUSABLE_DATA, /* wrapperJsonObject= */ true),
        testCase(OutputType.FILE, MemoryMode.REUSABLE_DATA, /* wrapperJsonObject= */ false),
        testCase(
            OutputType.FILE_AND_BUFFERED_WRITER,
            MemoryMode.REUSABLE_DATA,
            /* wrapperJsonObject= */ true),
        testCase(
            OutputType.FILE_AND_BUFFERED_WRITER,
            MemoryMode.REUSABLE_DATA,
            /* wrapperJsonObject= */ false),
        testCase(OutputType.LOGGER, MemoryMode.REUSABLE_DATA, /* wrapperJsonObject= */ true),
        testCase(OutputType.LOGGER, MemoryMode.REUSABLE_DATA, /* wrapperJsonObject= */ false))
        .stream();
  }

  private static Arguments testCase(
      OutputType type, MemoryMode memoryMode, boolean wrapperJsonObject) {
    String name =
        "output="
            + type
            + ", wrapperJsonObject="
            + wrapperJsonObject
            + ", memoryMode="
            + memoryMode;
    return Arguments.argumentSet(name, type, memoryMode, wrapperJsonObject);
  }

  @SuppressWarnings("SystemOut")
  @ParameterizedTest
  @MethodSource("exportTestCases")
  void exportWithProgrammaticConfig(
      OutputType outputType, MemoryMode memoryMode, boolean wrapperJsonObject) throws Exception {
    OutputStream outputStream;
    Path file = null;
    switch (outputType) {
      case LOGGER:
        outputStream = null;
        break;
      case SYSTEM_OUT:
        outputStream = System.out;
        break;
      case FILE:
        file = tempDir.resolve("test.log");
        outputStream = Files.newOutputStream(file);
        break;
      case FILE_AND_BUFFERED_WRITER:
        file = tempDir.resolve("test.log");
        outputStream = new BufferedOutputStream(Files.newOutputStream(file));
        break;
      default:
        throw new IllegalStateException("Unexpected value: " + outputType);
    }

    Supplier<T> exporter = () -> createExporter(outputStream, memoryMode, wrapperJsonObject);

    if (memoryMode == MemoryMode.REUSABLE_DATA && !wrapperJsonObject) {
      assertThatExceptionOfType(IllegalArgumentException.class)
          .isThrownBy(exporter::get)
          .withMessage("Reusable data mode is not supported without wrapperJsonObject");
      return;
    }

    testDataExporter.export(exporter.get());

    String output = output(outputStream, file);
    String expectedJson = testDataExporter.getExpectedJson(wrapperJsonObject);
    JSONAssert.assertEquals("Got \n" + output, expectedJson, output, false);

    if (wrapperJsonObject) {
      assertThat(output).doesNotContain("\n");
    }

    if (file == null) {
      // no need to test again for file - and it's not working with files
      assertDoubleOutput(exporter, expectedJson, outputStream);
    }
  }

  private void assertDoubleOutput(
      Supplier<T> exporter, String expectedJson, @Nullable OutputStream outputStream)
      throws Exception {
    SYSTEM_OUT_STREAM.reset();
    skipLogs = logs.getEvents().size();
    testDataExporter.export(exporter.get());
    testDataExporter.export(exporter.get());

    String[] lines = output(outputStream, null).split("\n");
    assertThat(lines).hasSize(2);
    for (String line : lines) {
      JSONAssert.assertEquals("Got \n" + line, expectedJson, line, false);
    }
  }

  @Test
  void testShutdown() {
    T exporter = createDefaultExporter();
    assertThat(testDataExporter.shutdown(exporter).isSuccess()).isTrue();
    assertThat(testDataExporter.export(exporter).join(10, TimeUnit.SECONDS).isSuccess()).isFalse();
    assertThat(testDataExporter.flush(exporter).join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
    assertThat(output(null, null)).isEmpty();
    assertThat(testDataExporter.shutdown(exporter).isSuccess()).isTrue();
    logs.assertContains("Calling shutdown() multiple times.");
  }

  @Test
  void defaultToString() {
    assertThat(createDefaultExporter()).hasToString(defaultConfigString);

    assertThat(exporterFromProvider(DefaultConfigProperties.createFromMap(emptyMap())))
        .hasToString(defaultConfigString);
  }

  @Test
  void providerConfig() {
    assertThat(
            exporterFromProvider(
                DefaultConfigProperties.createFromMap(
                    singletonMap("otel.java.exporter.memory_mode", "immutable_data"))))
        .extracting("memoryMode")
        .isEqualTo(MemoryMode.IMMUTABLE_DATA);
    assertThat(
            exporterFromProvider(
                DefaultConfigProperties.createFromMap(
                    singletonMap("otel.java.exporter.memory_mode", "reusable_data"))))
        .extracting("memoryMode")
        .isEqualTo(MemoryMode.REUSABLE_DATA);
  }

  @Test
  void componentProviderConfig() {
    DeclarativeConfigProperties properties = spy(DeclarativeConfigProperties.empty());
    T exporter = exporterFromComponentProvider(properties);

    assertThat(exporter).extracting("wrapperJsonObject").isEqualTo(true);
    assertThat(exporter).extracting("memoryMode").isEqualTo(MemoryMode.IMMUTABLE_DATA);
    assertThat(exporter)
        .extracting("jsonWriter")
        .extracting(Object::toString)
        .isEqualTo("StreamJsonWriter{outputStream=stdout}");

    when(properties.getString("memory_mode")).thenReturn("IMMUTABLE_DATA");
    assertThat(exporterFromComponentProvider(properties))
        .extracting("memoryMode")
        .isEqualTo(MemoryMode.IMMUTABLE_DATA);

    when(properties.getString("memory_mode")).thenReturn("REUSABLE_DATA");
    assertThat(exporterFromComponentProvider(properties))
        .extracting("memoryMode")
        .isEqualTo(MemoryMode.REUSABLE_DATA);
  }

  @Test
  void componentProviderConfigOutputStreamStdout() {
    DeclarativeConfigProperties properties = spy(DeclarativeConfigProperties.empty());
    when(properties.getString("output_stream")).thenReturn("stdout");

    assertThat(exporterFromComponentProvider(properties))
        .extracting("jsonWriter")
        .extracting(Object::toString)
        .isEqualTo("StreamJsonWriter{outputStream=stdout}");
  }

  static Stream<Arguments> outputStreamFileTestCases() {
    return Stream.of(
        Arguments.argumentSet("file uri", "test.jsonl"),
        Arguments.argumentSet("missing parent directory", "missing/test.jsonl"));
  }

  @ParameterizedTest
  @MethodSource("outputStreamFileTestCases")
  void componentProviderConfigOutputStreamFile(String relativePath) throws Exception {
    Path file = tempDir.resolve(relativePath);
    DeclarativeConfigProperties properties = spy(DeclarativeConfigProperties.empty());
    when(properties.getString("output_stream")).thenReturn(file.toUri().toString());

    T exporter = exporterFromComponentProvider(properties);
    testDataExporter.export(exporter);

    String output = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).trim();
    JSONAssert.assertEquals(
        "Got \n" + output,
        testDataExporter.getExpectedJson(/* withWrapper= */ true),
        output,
        false);

    // an exporter created later for the same path appends instead of truncating
    testDataExporter.shutdown(exporter);
    T secondExporter = exporterFromComponentProvider(properties);
    testDataExporter.export(secondExporter);
    testDataExporter.shutdown(secondExporter);
    assertThat(new String(Files.readAllBytes(file), StandardCharsets.UTF_8).trim().split("\n"))
        .hasSize(2);
  }

  static Stream<Arguments> outputStreamUnrecognizedTestCases() {
    return Stream.of(
        Arguments.argumentSet("no scheme", "not-a-stream"),
        Arguments.argumentSet("upper case stdout", "STDOUT"),
        Arguments.argumentSet("upper case file scheme", "FILE:///test.jsonl"),
        Arguments.argumentSet("unsupported scheme", "http://example.com/traces.jsonl"),
        Arguments.argumentSet("relative file uri", "file://traces.jsonl"),
        Arguments.argumentSet("malformed file uri", "file:///with space.jsonl"));
  }

  @ParameterizedTest
  @MethodSource("outputStreamUnrecognizedTestCases")
  void componentProviderConfigOutputStreamUnrecognized(String value) {
    DeclarativeConfigProperties properties = spy(DeclarativeConfigProperties.empty());
    when(properties.getString("output_stream")).thenReturn(value);

    assertThatExceptionOfType(ConfigurationException.class)
        .isThrownBy(() -> exporterFromComponentProvider(properties))
        .withMessage(
            "Unrecognized output_stream: " + value + ". Expected \"stdout\" or a file:// URI.");
  }

  @Test
  void componentProviderConfigOutputStreamNotOpenable() {
    DeclarativeConfigProperties properties = spy(DeclarativeConfigProperties.empty());
    // the path exists but is a directory, so it cannot be opened for writing
    when(properties.getString("output_stream")).thenReturn(tempDir.toUri().toString());

    assertThatExceptionOfType(ConfigurationException.class)
        .isThrownBy(() -> exporterFromComponentProvider(properties))
        .withMessageStartingWith("Unable to open output_stream: ")
        .withCauseInstanceOf(IOException.class);
  }

  @SuppressWarnings("unchecked") // Each test subclass selects a provider that creates T.
  protected T exporterFromComponentProvider(DeclarativeConfigProperties properties) {
    return (T)
        StreamSupport.stream(
                properties.getComponentLoader().load(ComponentProvider.class).spliterator(), false)
            .filter(p -> {
              return "otlp_file/development".equals(p.getName())
                  && p.getType().equals(componentProviderType);
            })
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("No provider found"))
            .create(properties);
  }

  @SuppressWarnings("unchecked") // Each test subclass selects a provider that creates T.
  protected T exporterFromProvider(ConfigProperties config) {
    Object provider = loadProvider(config);

    try {
      return (T)
          provider
              .getClass()
              .getDeclaredMethod("createExporter", ConfigProperties.class)
              .invoke(provider, config);
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  private Object loadProvider(ConfigProperties config) {
    return StreamSupport.stream(
            config.getComponentLoader().load(providerClass).spliterator(), false)
        .filter(p -> {
          try {
            return AbstractOtlpStdoutExporterTest.TYPE.equals(
                p.getClass().getDeclaredMethod("getName").invoke(p));
          } catch (Exception e) {
            throw new RuntimeException(e);
          }
        })
        .findFirst()
        .orElseThrow(() -> new IllegalStateException("No provider found"));
  }

  enum StreamTransformation {
    GZIP,
    PREFIX_SUFFIX_FRAMING,
    TRUNCATION
  }

  static Stream<Arguments> outputStreamMapperTestCases() {
    ImmutableList.Builder<Arguments> builder = ImmutableList.builder();
    for (StreamTransformation transformation : StreamTransformation.values()) {
      for (boolean mapperBeforeOutput : new boolean[] {false, true}) {
        builder.add(
            Arguments.argumentSet(
                "transformation=" + transformation + ", mapperBeforeOutput=" + mapperBeforeOutput,
                transformation,
                mapperBeforeOutput));
      }
    }
    return builder.build().stream();
  }

  @ParameterizedTest
  @MethodSource("outputStreamMapperTestCases")
  void exportWithOutputStreamMapper(StreamTransformation transformation, boolean mapperBeforeOutput)
      throws Exception {
    ByteArrayOutputStream baos = new ByteArrayOutputStream();
    OutputStreamMapper mapper;
    switch (transformation) {
      case GZIP:
        mapper = GZIPOutputStream::new;
        break;
      case PREFIX_SUFFIX_FRAMING:
        mapper =
            out -> {
              out.write("PREFIX:".getBytes(StandardCharsets.UTF_8));
              return new FilterOutputStream(out) {
                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                  out.write(b, off, len);
                }

                @Override
                public void close() throws IOException {
                  out.write(":SUFFIX".getBytes(StandardCharsets.UTF_8));
                  super.close();
                }
              };
            };
        break;
      case TRUNCATION:
        mapper =
            out ->
                new FilterOutputStream(out) {
                  private int remaining = 32;

                  @Override
                  public void write(int b) throws IOException {
                    if (remaining > 0) {
                      remaining--;
                      out.write(b);
                    }
                  }

                  @Override
                  public void write(byte[] b, int off, int len) throws IOException {
                    int toWrite = Math.min(len, remaining);
                    if (toWrite > 0) {
                      remaining -= toWrite;
                      out.write(b, off, toWrite);
                    }
                  }
                };
        break;
      default:
        throw new IllegalStateException("Unexpected transformation: " + transformation);
    }

    T exporter =
        mapperBeforeOutput
            ? createExporterWithMapperBeforeOutput(baos, mapper)
            : createExporter(baos, mapper);

    // Export twice to verify whole-stream transformation behavior across consecutive exports
    testDataExporter.export(exporter);
    testDataExporter.export(exporter);
    testDataExporter.shutdown(exporter);

    String expectedJson = testDataExporter.getExpectedJson(/* withWrapper= */ true);
    switch (transformation) {
      case GZIP:
        String decompressed = gunzip(baos.toByteArray()).trim();
        String[] gzipLines = decompressed.split("\n");
        assertThat(gzipLines).hasSize(2);
        for (String line : gzipLines) {
          JSONAssert.assertEquals("Got \n" + line, expectedJson, line, false);
        }
        break;
      case PREFIX_SUFFIX_FRAMING:
        String framed = new String(baos.toByteArray(), StandardCharsets.UTF_8);
        assertThat(framed).startsWith("PREFIX:").endsWith(":SUFFIX");
        String inner =
            framed.substring("PREFIX:".length(), framed.length() - ":SUFFIX".length()).trim();
        String[] framedLines = inner.split("\n");
        assertThat(framedLines).hasSize(2);
        for (String line : framedLines) {
          JSONAssert.assertEquals("Got \n" + line, expectedJson, line, false);
        }
        break;
      case TRUNCATION:
        byte[] truncatedBytes = baos.toByteArray();
        assertThat(truncatedBytes).hasSize(32);
        assertThat(new String(truncatedBytes, StandardCharsets.UTF_8)).startsWith("{\"resource");
        break;
    }
  }

  private static String gunzip(byte[] compressed) throws IOException {
    try (GZIPInputStream gzipIn = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
      ByteArrayOutputStream decompressed = new ByteArrayOutputStream();
      byte[] buffer = new byte[1024];
      int len;
      while ((len = gzipIn.read(buffer)) != -1) {
        decompressed.write(buffer, 0, len);
      }
      return new String(decompressed.toByteArray(), StandardCharsets.UTF_8);
    }
  }

  @Test
  @SuppressWarnings("SystemOut")
  void mappedSystemOutAndSystemErrNotClosedOnShutdown() throws Exception {
    PrintStream prevOut = System.out;
    PrintStream prevErr = System.err;
    try {
      AtomicBoolean outClosed = new AtomicBoolean();
      ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
      System.setOut(
          new PrintStream(outBytes, /* autoFlush= */ false, StandardCharsets.UTF_8.name()) {
            @Override
            public void close() {
              outClosed.set(true);
              super.close();
            }
          });
      T stdoutExporter = createExporter(System.out, BufferedOutputStream::new);
      testDataExporter.export(stdoutExporter);
      testDataExporter.shutdown(stdoutExporter);
      assertThat(outClosed).isFalse();
      String stdoutOutput = new String(outBytes.toByteArray(), StandardCharsets.UTF_8).trim();
      JSONAssert.assertEquals(
          "Got \n" + stdoutOutput,
          testDataExporter.getExpectedJson(/* withWrapper= */ true),
          stdoutOutput,
          false);

      AtomicBoolean errClosed = new AtomicBoolean();
      ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
      System.setErr(
          new PrintStream(errBytes, /* autoFlush= */ false, StandardCharsets.UTF_8.name()) {
            @Override
            public void close() {
              errClosed.set(true);
              super.close();
            }
          });
      T stderrExporter = createExporter(System.err, GZIPOutputStream::new);
      testDataExporter.export(stderrExporter);
      testDataExporter.shutdown(stderrExporter);
      assertThat(errClosed).isFalse();
      String stderrOutput = gunzip(errBytes.toByteArray()).trim();
      JSONAssert.assertEquals(
          "Got \n" + stderrOutput,
          testDataExporter.getExpectedJson(/* withWrapper= */ true),
          stderrOutput,
          false);
    } finally {
      System.setOut(prevOut);
      System.setErr(prevErr);
    }
  }

  @Test
  @SuppressWarnings("NullAway")
  void outputStreamMapperNull() {
    assertThatThrownBy(() -> createExporter(new ByteArrayOutputStream(), null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("outputStreamMapper");
  }

  @Test
  @SuppressWarnings("NullAway")
  void outputStreamMapperReturnsNull() {
    assertThatThrownBy(() -> createExporter(new ByteArrayOutputStream(), out -> null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("outputStreamMapper returned null");
  }

  @Test
  void outputStreamMapperThrowsIoException() {
    assertThatThrownBy(() ->
            createExporter(
                new ByteArrayOutputStream(),
                out -> {
                  throw new IOException("boom");
                }))
        .isInstanceOf(UncheckedIOException.class)
        .hasCauseInstanceOf(IOException.class);
  }
}
