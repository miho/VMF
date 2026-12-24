# Local performance regression gate

Run from the VMF repository root with the same JDK and on the same machine as the baseline.

```sh
./gradlew performanceBaseline
./gradlew performanceTest
```

On Windows, use `gradlew.bat` in place of `./gradlew`. Capture a baseline on a known-good checkout. The task saves it under `.gradle/vmf-performance/baseline.json`, outside the normal `clean` output. Run `performanceReport` to inspect a candidate without changing or comparing the baseline. Run `check -PwithPerformanceTests` to include the performance gate in a local verification run. An ordinary `test` or `check` skips the benchmark. `build-and-test-all`, which CI runs, compiles the benchmarks (`compilePerformanceBenchmarks`) so that the gate stays runnable; it does not measure.

The gate compiles the checkout's runtime and generates the model with the checkout's generator. Its codec cases compile the checkout's Jackson sources. It launches three sequential JVMs with fixed heap, G1, and active processor settings and rotates the case order. Setup and correctness checks run outside the timer. Close CPU-heavy applications before calibrating or checking a baseline.

Cases cover typed and reflective scalar access, containment reparenting with and without recursive observation, swaps and sorts, opposite references, scalar and list notifications, recursive listener registration, native transaction recording and undo/redo, object graph cloning, verified journal capture on different graph sizes, and replay in memory and through JSON, YAML, and XML.

For Java, [`native-undo-redo`](src/performance/java/perf/ModelScenarios.java) keeps the workload used to calibrate the baseline.
It records one scalar assignment and a swap of two children. Each iteration calls `Transaction.undo()`,
checks the result and reapplies the three changes with `Change.apply()`. Undo checks the whole
step and rechecks each write because a listener can change a later slot. The forward pass applies
the changes directly. For the cost of checked undo **and** redo through `UndoHistory`, use the
[`undo-redo` editor workload](#live-editor-workloads-on-all-four-targets).

Each operation is the unit in its case name. For example, a listener lifecycle operation includes registering, editing, and unsubscribing. A sealed session counts all eight frames as one operation. In-memory replay starts from a model checkpoint. The codec cases include loading the serialized checkpoint and journal into a fresh graph with bytes already in memory.

The ordered journal cases vary node count and retained tags independently and exercise one, eight, and 32 frames per sealed session on the large graph. Every frame includes a write followed by restoration of the old value. The report includes median and p99 for the sealed session and for ticks from opening a transaction through verified publication. Tick samples exclude opening and finishing the recorder.

## Live editor workloads on all four targets

Run `./gradlew :vmf:performanceEditorReport` with the [journal exchange prerequisites](../conformance/README.md).
The task reuses the packaged journal workers' generated Panel model. The JSON report in
`build/reports/performance/editor` includes the environment, raw samples and medians in ns/op.
Each target uses three fresh processes, rotates case order and warms each case on a separate model.

| Operation | One timed iteration with a 100-step UndoHistory |
|---|---|
| `write` | Change one gauge |
| `edit` | Change the first and last gauges in one outer edit |
| `undo-redo` | Undo that grouped edit and redo it through the checked live history |
| `edit-journal` | Make the grouped edit and publish one verified frame while history remains active |

Repeat with 16, 1,024 and 10,000 gauges. The number of writes per edit stays fixed. Each measured
process publishes 128, 32 and 12 frames respectively, with a separate recorder per size.
The journal case includes
frame verification and the public return value. Model setup, starting and finishing a session,
final checks, file I/O and process startup are outside the timer. The worker checks both values
after a single undo and counts the frames. `verifyJournalExchange` runs short correctness checks
on all 48 cases. The full report is diagnostic and leaves the existing performance baselines
and legacy transaction measurements unchanged. Compare runs on the same machine and runtime.

The [verification workload](../conformance/journal/verification/check.py) runs separately from
the timer. Each target records the same seeded edits with generated IDs and then with a custom
ID provider that forces full verification. It compares all four documents, independently replays
them and checks rejection of unreported writes. The timings above measure the generated ID path.
Guard reads of unchanged fields and edges still cost time on large graphs.

## Comparing two Java checkouts

For a noisy failure, keep the original baseline. Compile a separate, known-good
checkout with the same JDK, then run the comparison from the candidate checkout.

```sh
./gradlew -p ../VMF-control compilePerformanceBenchmarks --rerun-tasks
./gradlew performancePairedTest -PperformanceControl=../VMF-control
```

The two checkouts must have the same performance model declarations. The runner
uses the control's Java runtime project in `targets/java/runtime` or, for older
checkouts, `runtime`. Recompile the control after changing revisions so the JAR
and generated classes match. Both use the candidate's measurement
code and external dependencies. Each uses its own generated model, Jackson
implementation and runtime JAR. The control's classes are staged with the
current driver in a single directory. Both classpaths then have the same layout,
including the cost of looking for optional classes that are absent.

The coordinator alternates which checkout runs first and uses the same workload
order within each pair of fresh JVMs. Both builds must independently meet every
original limit. A slow control leaves qualification open even when the candidate
is faster. Any failed gate still exits with an error.

### Reducing scheduling noise

First close competing builds and keep the power settings, JDK and dependencies
constant. On Windows or Linux, `-PperformanceCpus` optionally restricts the workers
to a comma-separated list of logical CPU numbers. Choose four quiet physical
cores, using one logical CPU per core from the same shared cache when possible.
Check the topology on the actual machine. For example, on a machine where CPUs
2, 4, 6 and 8 meet those conditions, run

```sh
./gradlew performancePairedTest -PperformanceControl=../VMF-control -PperformanceCpus=2,4,6,8
```

This applies to Java, C# and TypeScript measurement tasks. It leaves Gradle and
other applications alone. Windows uses Windows PowerShell and the current
processor group. Linux requires `taskset`. Without the option, the OS schedules
workers normally. A baseline saved with an explicit CPU list requires the same
list. Older baselines retain their original environment checks and limits.

On a shared workstation, add `-PperformanceMaxCpuPercent=15` to wait for three
consecutive one-second host CPU samples at or below 15% before each measured
process. Choose a ceiling appropriate for the machine in advance. This optional
check accepts integer percentages from 1 to 100. If the JVM cannot read host
load or the load stays too high for 60 samples, the command fails without
qualifying the build. A partial run keeps any completed forks. CPU selection
does not reserve those processors, and a competing job can still start during
measurement. The coordinator never retries timed forks or drops slow samples.

### Reading a paired run

Each invocation prints its own directory below `build/reports/performance/paired/test/`.
Keep the run directories for both good and bad results before running `clean`.

- `inputs.json` identifies the baseline and both classpaths by SHA-256. A build or
  baseline change during measurement invalidates the run. Rebuilding a JAR may
  change its checksum through manifest timestamps.
- `candidate.json` and `control.json` compare each build to the same saved limits.
- `comparison.json` separates failures on both builds from failures on just one.
  `control_failed` means the reference missed a limit. `candidate_failed` means
  the reference passed but the candidate missed a limit. Only `passed` qualifies
  both. Observer reports have status `diagnostic`.
- For each case the medians are listed in fork order. Each ratio divides the
  candidate time by the matched control time. A value above one means the candidate
  took longer. `control_end_to_start` and `candidate_end_to_start` divide the
  median of the final quarter of each fork's samples by that of the first quarter.
  Values well below one can indicate continued warm-up. Inspect the raw samples
  in `test-forks/` to see the full trend. The ratios and number of slower pairs
  never change the limits.

When investigating a noisy result, choose the CPU list, start ceiling and number
of complete comparisons in advance. Keep them fixed across repetitions. Compare
like positions in the rotation. For example, the 13-node, 256-tag ordered session
runs first in the third JVM on both builds. A slowdown there on both sides,
with faster samples toward the end of each run, is a reason to check JVM
compilation. A slowdown across unrelated cases within one process suggests
checking for competing work on the host.

Profile a candidate-only failure that repeats across pairs and runs. Preserve
each complete result even if the next one passes. An isolated measurement helps
explain the result but cannot qualify the suite. `checkPerformanceGate` exercises
the noise budget, failure exits, paired ordering, input changes and report retention
using synthetic timings without measuring the CI host.

## C# and TypeScript lanes

The tasks above measure the Java runtime. The C# and the TypeScript runtime have a lane each. A lane generates the gate's model for its language and builds a worker program that runs the model cases of the Java lane against the generated code. The coordinator of the Java lane starts the worker, so the protocol, the failure threshold, the baseline and the report are the same for every language.

| | Java | C# | TypeScript |
|---|---|---|---|
| Save a baseline | `performanceBaseline` | `performanceBaselineCSharp` | `performanceBaselineTypeScript` |
| Compare with the baseline | `performanceTest` | `performanceTestCSharp` | `performanceTestTypeScript` |
| Measure only | `performanceReport` | `performanceReportCSharp` | `performanceReportTypeScript` |
| Baseline in `.gradle/vmf-performance` | `baseline.json` | `baseline-csharp.json` | `baseline-typescript.json` |
| Reports in `build/reports/performance` | `<mode>.json` | `csharp/<mode>.json` | `typescript/<mode>.json` |
| Cases in `test-suite/src/performance` | `java/perf/ModelScenarios.java` | `csharp/ModelScenarios.cs` | `typescript/model-scenarios.ts` |

`performanceBaselineAllTargets`, `performanceTestAllTargets` and `performanceReportAllTargets` run the three lanes one after the other. The C# lane needs the .NET 10 SDK, the TypeScript lane Node.js with npm. The C# worker runs with workstation garbage collection and four processors, as the Java lane limits its JVMs; the TypeScript worker runs with Node's defaults. A baseline records the version of the language runtime and is rejected on another one.

A case has the same name, graph and operation count in every lane that has it, so the lanes can be read side by side. The lanes differ where the languages do:

- C# and TypeScript swap two children with two `Move` calls; Java uses `Collections.swap`.
- The TypeScript lane omits sorting. Its recording case uses the legacy change stream to record two separate edits. Its reflective case reads and writes the property by its name.
- The journal cases exist only in Java.
- C# and TypeScript have two more cases. `scalar-set-listener-elsewhere` sets scalars of objects that nobody observes while a listener observes another tree; `containment-append-1024` appends to a growing list. Both runtimes had exactly these costs: a listener anywhere made every setter slower, and appending got slower with the size of the list.

CI runs `checkPerformanceTargets` to build both workers and check each case once.
It also checks the Java and C# observer scenarios. All timing runs stay local.

A lane for another language is a worker with the commands `check`, `describe` and `measure` (see `WorkerLane` in `PerformanceGate`), registered with `performanceLane` in `performance.gradle`. When a case of a worker changes what it measures, bump the lane protocol in that worker.

## Observer and verified-frame diagnostics

Run `performanceObserverReport` for Java or `performanceObserverReportCSharp` for
C#. These reports cover exact-name, predicate and mixed listeners, matching
and unrelated edits, recording and observed reparenting. The sparse workload
matches one in eight assignments. The distinct-name workload registers one
listener for `id` and 15 for `value`, then edits either `value` or `weight`.
The `native-both-scopes` cases place a local and a recursive subscription on
the same leaf. They measure unrelated edits, matching edits and sparse edits
with recording enabled. The last case checks that history includes all edits.
The direct JavaBeans and .NET cases include an exact-name listener whose
property never changes. Compare allocation as well as latency for these cases.
Use `performancePairedObserverReport -PperformanceControl=../VMF-control` for
the same two-checkout comparison without a baseline or pass/fail limits.

Run `performanceFrameReport` to compare native publication with `JournalRecorder.publishFrame()`
over 32 ticks on each of the 13-node and 101-node fixtures. The frame report measures
the edit and publication together for each tick, with the recorder open throughout the
session. The session measurements also include opening and finishing the recorder.

These tasks write separate reports next to the gate report. They measure thread-allocated
bytes per operation on supporting JVMs and on .NET in a separate pass after the latency samples. The
observer report counts one edit as an operation. The frame report counts one session as
an operation. Both use the same fork settings as the gate.

## Failure threshold

For each case the gate compares the median of the three process medians in nanoseconds per operation. A case fails when the result exceeds the baseline median by more than the largest of these three values.

- 25% of the baseline median.
- Three times the median absolute deviation of the process medians, capped at 50% of the baseline median.
- 2.5 nanoseconds per operation. This floor accounts for JVM variation on operations that take only a few nanoseconds.

A regression exits with a failure and keeps the prior baseline. Missing or incompatible baselines also fail explicitly. Reports under `build/reports/performance` include the per-case limits and raw fork samples. The p95 and p99 are diagnostics for batch-normalized timings. The gate uses the median to reduce sensitivity to isolated safepoints and scheduler pauses.

When changing the meaning of an existing case or changing the runner protocol, bump `PROTOCOL` in `PerformanceGate` and establish a new baseline. Keep the baseline machine-local and recalibrate after changing JDKs or machine settings. Reports are comparable when the workload, runtime setup, and hardware match.
