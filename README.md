# Kotlin Flow: Stop and Resume an Import

This lab uses the fixed indexer from the previous lab. The client loads one
page at a time, and the import counts files with the requested extension.

## Run the tests

Use JDK 25.

PowerShell:

```powershell
.\gradlew.bat :proof:test --tests "lab.proof.FileImportTest" --console=plain
.\gradlew.bat build --console=plain
```

Linux/macOS:

```bash
bash ./gradlew :proof:test --tests "lab.proof.FileImportTest" --console=plain
bash ./gradlew build --console=plain
```

The JUnit report is in `proof/build/reports/tests/test/index.html`.

## How it works

- [PageClient.kt][client] loads one page at a time and records its number
  in `requestedPages`. Its cold Flow loads pages only when collected.
- [FileImport.kt][import] uses `filter` and `take` to stop at the requested
  limit. Each matching file is passed to the existing indexer. A read-only
  StateFlow exposes the current status, file count and line count.
- [FileImportTest.kt][tests] checks loading, filtering, progress, errors,
  cancellation, resume and restart.

[client]: fixed/src/main/kotlin/lab/fixed/PageClient.kt
[import]: fixed/src/main/kotlin/lab/fixed/FileImport.kt
[tests]: proof/src/test/kotlin/lab/proof/FileImportTest.kt

The caller runs `start()` in a coroutine and can cancel its Job. The import
keeps the partial result and rethrows the cancellation exception.

If a page fails to load, the import saves its number. After an error,
`resume()` retries that page with the remaining limit, using the same indexer
and StateFlow. `restart()` creates a new import with empty statistics,
using the same client.

## Verification and results

The normal import stops after three Kotlin files. It counts 24 lines and
requests only the first two pages.

If the second page fails, the import keeps the file already processed
from the first page.

The following output was recorded during an earlier local check:

```text
Normal import: ImportProgress(status=DONE, files=3, totalLines=24, failedPage=null); pages=[1, 2]
Failed import: ImportProgress(status=ERROR, files=1, totalLines=12, failedPage=2); pages=[1, 2]
```

The automated tests check the following scenarios:

| Scenario | Status | Files | Lines | Requested pages |
| --- | --- | ---: | ---: | --- |
| Normal import | DONE | 3 | 24 | 1, 2 |
| Page error | ERROR | 1 | 12 | 1, 2 |
| No matching files | DONE | 0 | 0 | 1, 2, 3 |
| Waiting for page 2 | RUNNING | 1 | 12 | 1, 2 |
| Cancelled on page 2 | CANCELLED | 1 | 12 | 1, 2 |
| Resumed after error | DONE | 3 | 24 | 1, 2, 2 |
| Restarted after interruption | DONE | 3 | 24 | 1, 2, 1, 2 |
| Only two matching files | DONE | 2 | 13 | 1, 2, 3 |

The tests also check that the Flow is cold and can be collected again.
Each collection starts a new sequence of page requests.

The cancellation tests use `CompletableDeferred` to wait for the second
page instead of relying on a fixed delay. This avoids guessing when the
import has reached the second page.

### Local test results

Both the Flow tests and the full project build passed successfully
using the project's configured dependency versions.

| Command | Result | Time |
| --- | --- | ---: |
| `:proof:test --tests "lab.proof.FileImportTest"` | BUILD SUCCESSFUL | 9s |
| `build` | BUILD SUCCESSFUL | 3s |

The full project build also runs the ordinary tests from the previous lab.

---

# Previous lab: Proving a Race Condition

This lab shows a race in a shared file indexer, fixes it and measures the time of both versions.
See the [assignment](ASSIGNMENT.md).

## Running the lab

Use JDK 25.

PowerShell:

```powershell
.\gradlew.bat build --console=plain
.\gradlew.bat :proof:raceProof "-Pkfd.target=given" --console=plain
.\gradlew.bat :proof:raceProof "-Pkfd.target=fixed" --console=plain
.\gradlew.bat :proof:throughput --console=plain
```

On Linux/macOS, use `bash ./gradlew` instead of `.\gradlew.bat`.
The ordinary build does not run the race proof or the benchmark. The given race proof is expected to fail.

## 1. Defect

- [Starter commit](https://github.com/nikitosion/coroutines/commit/4bbe314f11f3d436c413a2408f15fb03bcb64084)
- [Original indexer](given/src/main/kotlin/lab/given/Indexer.kt#L6-18)
- [Race test](proof/src/test/kotlin/lab/proof/RaceProofTest.kt)

Two threads share one indexer. Thread 1 records `A.kt` with 3 lines, and Thread 2 records `B.kt` with 5 lines.
The expected result is 8 lines and `{kt=2}`.

The problem is `totalLines += lines` at line 10 of the original indexer.
It reads the current value, adds the number of lines and writes the new value.
The map update is synchronized, but the line counter is not.

Lincheck reported this actual error:

```text
java.lang.AssertionError: INDEXER_STATS_MISMATCH expected totalLines=8, filesByExtension={kt=2}; actual totalLines=5, filesByExtension={kt=2}
```

The relevant events from the first observed counterexample are shown below.
This is a shortened version of the detailed trace from an earlier local run;
the read arrows are written as "read" for readability.

| Step | Thread 1 (A.kt) | Thread 2 (B.kt) | totalLines |
| --- | --- | --- | ---: |
| 1 | | Reads 0 (Indexer.kt:10) | 0 |
| 2 | Reads 0 (Indexer.kt:10) | Switches to Thread 1 | 0 |
| 3 | Writes 3 (Indexer.kt:10) | | 3 |
| 4 | Locks map, sets kt to 1, unlocks | | 3 |
| 5 | | Writes 5 (Indexer.kt:10) | 5 |
| 6 | | Locks map, sets kt to 2, unlocks | 5 |

After both joins, the main thread reads 5 lines and two Kotlin files.
Thread 2 used the old value 0 instead of 3, so Thread 1's update was lost.
The map is still correct because its updates use a lock. Joining the threads cannot recover the lost update.

## 2. Fix

The [fixed indexer](fixed/src/main/kotlin/lab/fixed/Indexer.kt#L6-23) uses one private lock for both updates in `record()` and for `snapshot()`.
Extension parsing stays outside the lock.

One thread must finish updating both fields before another thread can change them.
This prevents the lost update from the trace. The snapshot also uses the same lock,
so it cannot read the line count from one operation and the file counts from another unfinished operation.

The public methods and the original `given/` code are unchanged. See the [ADR](docs/adr-001-concurrency.md).

## 3. Verification

The same test runs 100 times for each target in one JVM.
Each Lincheck call starts with a fresh indexer, runs two threads, joins them and checks both fields.
The search limit in the repository is 100 invocations per call.
The test only counts a failure if Lincheck reports the expected statistics assertion and an interleaving.
Other exceptions stop the test.

The first counterexample is printed and saved in `proof/build/reports/race-proof/given-first-trace.txt`.
A separate [ordinary test](proof/src/test/kotlin/lab/proof/FixedIndexerTest.kt)
compares the fixed indexer with a sequential calculation on 1,000 records with several extensions.

Actual local results:

```text
RACE-PROOF: 100/100 runs failed on given/
RACE-PROOF: 0/100 runs failed on fixed/
```

| Command | Result |
| --- | --- |
| raceProof, given | BUILD FAILED (expected assertion), 2m 34s |
| raceProof, fixed | BUILD SUCCESSFUL, 3m 50s |
| build | BUILD SUCCESSFUL, 3s |
| throughput | BUILD SUCCESSFUL, 2s |

The successful run logs confirm the counts but do not print the inner Lincheck invocation limit.

GitHub Actions evidence: the successful [ci workflow](https://github.com/ID4rkSn0wI/coroutines/actions/runs/47169962246) and [race-proof workflow](https://github.com/ID4rkSn0wI/coroutines/actions/runs/47169979225).

## 4. Measurements

The [benchmark](proof/src/test/kotlin/lab/proof/ThroughputTest.kt) uses one list of 200,000 records, seed 42, split into eight chunks of 25,000.
The one-thread version processes the same full list.
Both fixed configurations are checked against the sequential result before warmup and after each run.

The timer covers creating the workers, recording the files, joining the workers and taking the snapshot.
Input generation, reference calculation, checks and printing are outside the timed section.

Environment:

- JDK: 25.0.4.1+1-LTS.
- OS: Windows 11.

| Configuration | Five measurements (ms) | Median (ms) | Min–max (ms) |
| --- | --- | ---: | --- |
| given/, 8 threads | 23.289, 25.078, 24.175, 23.638, 24.684 | 24.175 | 23.289–25.078 |
| fixed/, 8 threads | 22.211, 21.497, 21.234, 22.068, 21.363 | 21.497 | 21.234–22.211 |
| fixed/, 1 thread | 8.755, 9.168, 8.596, 9.265, 9.145 | 9.145 | 8.596–9.265 |

The sequential reference has 40,028,044 lines and extension counts
`{kts=39583, java=39822, json=39989, md=40246, kt=40360}`. Both fixed configurations matched the reference.
All five measured given results had correct extension counts but lost lines:

| Run | Actual lines | Lost lines |
| --- | ---: | ---: |
| 1 | 39,283,569 | 744,475 |
| 2 | 39,414,100 | 613,944 |
| 3 | 39,436,006 | 592,038 |
| 4 | 39,357,996 | 670,048 |
| 5 | 39,492,607 | 535,437 |

Time change: `(21.497 - 24.175) / 24.175 * 100% = -11.078%`.

In this run, fixed with eight threads took about 11.08% less time than given with eight threads.
This compares the same input but not equally correct output: given lost lines in every measured run.
The reason for the speed difference was not measured separately.

Fixed scaling: `9.145 / 21.497 = 0.425x`.

Eight threads were about 2.35 times slower than one thread. The work per file is small,
and all eight workers must use the same lock.
Thread creation and lock contention can cost more than parallel execution saves.
The results describe this machine and input, not every possible workload.