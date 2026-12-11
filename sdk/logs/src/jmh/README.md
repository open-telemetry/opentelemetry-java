# Batch log queue benchmark

This benchmark drives `BatchLogRecordProcessor` through `logRecordBuilder().emit()` with four
producers sharing one processor. The queue has 2,048 slots, the maximum batch size is 512, and the
schedule delay is 10 ms. The exporter counts the records it receives and returns immediately.

## Build the comparison

Use JDK 25 for both builds. Run from the root of the PR checkout. The baseline worktree uses the SDK
code before the queue change and the same benchmark source.

```bash
candidate="$(pwd)"
baseline="$(mktemp -d)/baseline"
source_file=sdk/logs/src/jmh/java/io/opentelemetry/sdk/logs/LogsBenchmarks.java

git worktree add --detach "$baseline" af9a727818b9757c11d1e2a0151d852a1f2df1fa
cp "$candidate/$source_file" "$baseline/$source_file"
for checkout in "$baseline" "$candidate"; do
  (cd "$checkout" && ./gradlew :sdk:logs:jmhJar)
done
```

## Saturated load

Run throughput and sample time separately. The command uses three JVM forks per mode, with three
1-second warmup iterations and five 1-second measurement iterations per fork.

```bash
set -eo pipefail
run_jmh() {
  local checkout="$1" mode="$2"
  local results="$checkout/sdk/logs/build/results/jmh"
  mkdir -p "$results"
  java -jar "$checkout"/sdk/logs/build/libs/*-jmh.jar 'LogsBenchmarks\.emitBatchLog$' \
    -t 4 -f 3 -wi 3 -i 5 -w 1s -r 1s -bm "$mode" -tu us -foe true \
    -jvmArgs "-Xms2g -Xmx2g" -rf json -rff "$results/$mode.json" \
    | tee "$results/$mode.log"
}

run_jmh "$baseline" thrpt
run_jmh "$candidate" thrpt
run_jmh "$candidate" sample
run_jmh "$baseline" sample
```

Each `COUNTS` line reports attempted and exported records. The processor drains pending records at
the end of the iteration before reading the exported count. To calculate the drop rate, sum the
counts from the measured throughput iterations and divide the number dropped by the number
attempted. Multiply JMH's throughput by the exported fraction to estimate the export rate. Use the
sample run for P99 latency on the producer thread.
