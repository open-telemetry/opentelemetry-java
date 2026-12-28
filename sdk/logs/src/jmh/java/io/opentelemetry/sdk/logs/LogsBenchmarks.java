/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.logs;

import static java.util.stream.Collectors.joining;

import io.opentelemetry.api.logs.Logger;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.logs.export.BatchLogRecordProcessor;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.BenchmarkParams;
import org.openjdk.jmh.infra.ThreadParams;

@BenchmarkMode({Mode.AverageTime})
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 10, time = 1)
@Fork(1)
public class LogsBenchmarks {

  private static final Random RANDOM = new Random();

  @State(Scope.Benchmark)
  public static class BenchmarkState {

    private final SdkLoggerProvider sdk =
        SdkLoggerProvider.builder()
            .addLogRecordProcessor((context, logRecord) -> {
              // Do nothing
            })
            .build();

    private List<String> loggerNames;

    @Setup
    public void setup() {
      int numLoggers = 100;
      loggerNames = new ArrayList<>(numLoggers);
      for (int i = 0; i < numLoggers; i++) {
        loggerNames.add(
            IntStream.range(0, 50)
                .mapToObj(unused -> String.valueOf((char) RANDOM.nextInt(26)))
                .collect(joining()));
      }
    }
  }

  /**
   * Simulates the behavior of a log appender implementation, which has to bridge logs from logging
   * frameworks (Log4j, Logback, etc). The name of the logger being bridged is used as the
   * OpenTelemetry logger name. Therefore, each log processed has to obtain a logger.
   */
  @Benchmark
  @Threads(1)
  public void emitSimpleLog(BenchmarkState benchmarkState) {
    String loggerName =
        benchmarkState.loggerNames.get(RANDOM.nextInt(benchmarkState.loggerNames.size()));
    benchmarkState
        .sdk
        .get(loggerName)
        .logRecordBuilder()
        .setBody("log message body")
        .setSeverity(Severity.DEBUG)
        .emit();
  }

  @Benchmark
  @BenchmarkMode({Mode.Throughput, Mode.SampleTime})
  @Threads(4)
  public void emitBatchLog(BatchLogState state, LogProducer producer) {
    state.logger.logRecordBuilder().setBody("test message").emit();
    producer.attempted++;
  }

  @State(Scope.Benchmark)
  public static class BatchLogState {
    private SdkLoggerProvider sdk;
    private Logger logger;
    private LogProducer[] producers;
    private long exported;

    @Setup(Level.Iteration)
    public void setup(BenchmarkParams params) {
      exported = 0;
      producers = new LogProducer[params.getThreads()];
      LogRecordExporter exporter =
          new LogRecordExporter() {
            @Override
            public CompletableResultCode export(Collection<LogRecordData> logs) {
              exported += logs.size();
              return CompletableResultCode.ofSuccess();
            }

            @Override
            public CompletableResultCode flush() {
              return CompletableResultCode.ofSuccess();
            }

            @Override
            public CompletableResultCode shutdown() {
              return CompletableResultCode.ofSuccess();
            }
          };
      sdk =
          SdkLoggerProvider.builder()
              .addLogRecordProcessor(
                  BatchLogRecordProcessor.builder(exporter)
                      .setMaxQueueSize(2048)
                      .setMaxExportBatchSize(512)
                      .setScheduleDelay(Duration.ofMillis(10))
                      .build())
              .build();
      logger = sdk.get("benchmark");
    }

    @TearDown(Level.Iteration)
    @SuppressWarnings("SystemOut") // Report counts alongside the JMH scores.
    public void tearDown() {
      if (!sdk.shutdown().join(30, TimeUnit.SECONDS).isSuccess()) {
        throw new IllegalStateException("Failed to drain the batch log processor");
      }
      long attempted = 0;
      for (LogProducer producer : producers) {
        attempted += producer.attempted;
      }
      if (attempted == 0 || exported > attempted) {
        throw new IllegalStateException("Invalid batch log counts");
      }
      // Print the attempted and exported record counts, in that order.
      System.out.printf("COUNTS %d %d%n", attempted, exported);
    }
  }

  @State(Scope.Thread)
  public static class LogProducer {
    private long attempted;

    @Setup(Level.Iteration)
    public void setup(BatchLogState state, ThreadParams params) {
      attempted = 0;
      state.producers[params.getThreadIndex()] = this;
    }
  }
}
