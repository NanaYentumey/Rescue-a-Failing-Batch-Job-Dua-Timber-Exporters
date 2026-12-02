# Diagnosis: BatchTally gives wrong totals, crashes workers and leaks readers

This diagnosis was written against the starter code exactly as delivered (commit
`chore: add starter code and sample data`). No file under `src/` was changed before it.
Every figure below is quoted from a file in `evidence/`. Line numbers refer to
`src/main/java/BatchTally.java` in that starter commit.

The true answer for the 150 files in `data/` is in `data/EXPECTED.txt`:
grand total 191802923 kg, 251 overweight containers, 251 flags (150 vessels, one per file).

## 1. Symptoms in the baseline evidence

### Stress mode, one warm JVM

| File | Command | Summary line | Readers |
|------|---------|--------------|---------|
| [00-baseline-run1.txt](evidence/00-baseline-run1.txt) | `stress 200 16` | 200 wrong, 16 with a crashed worker, 0 correct | opened 30000, closed 0 |
| [00-baseline-run2.txt](evidence/00-baseline-run2.txt) | `stress 200 16` | 196 wrong, 9 with a crashed worker, 4 correct | opened 30000, closed 0 |
| [00-baseline-run3.txt](evidence/00-baseline-run3.txt) | `stress 200 16` | 198 wrong, 12 with a crashed worker, 2 correct | opened 30000, closed 0 |
| [00-baseline-run4.txt](evidence/00-baseline-run4.txt) | `stress 200 16` | 200 wrong, 20 with a crashed worker, 0 correct | opened 30000, closed 0 |
| [00-baseline-run5.txt](evidence/00-baseline-run5.txt) | `stress 200 16` | 200 wrong, 15 with a crashed worker, 0 correct | opened 30000, closed 0 |
| [00-baseline-8threads.txt](evidence/00-baseline-8threads.txt) | `stress 500 8` | 500 wrong, 19 with a crashed worker, 0 correct | opened 75000, closed 0 |

Counterexamples quoted from those files:

- `run1`, run 0: `grand 173917989 (expected 191802923), overweight containers 229 (expected 251),
  overweight flags 199 (expected 251), a worker thread crashed`
- `run1`, run 4: `grand 157739133 (expected 191802923), overweight containers 233 (expected 251),
  overweight flags 209 (expected 251), a worker thread crashed` (the largest shortfall printed in
  the stress files, 34063790 kg)
- `run5`, run 9 (no crash): `grand 165847672 (expected 191802923), overweight containers 251
  (expected 251), overweight flags 241 (expected 251)`. The total is short by 25955251 kg with no
  worker failure at all.
- `run2`, run 9 (no crash): `grand 190192451 ..., overweight containers 250 (expected 251),
  overweight flags 226 (expected 251)`
- `8threads`, run 7 (no crash): `grand 191802923 (expected 191802923), overweight containers 251
  (expected 251), overweight flags 235 (expected 251)`. Total and count are right, yet 16 flags
  are missing.

### Per-figure breakdown and exception types (CrashProbe)

From [00-baseline-crash-types.txt](evidence/00-baseline-crash-types.txt), 200 runs of `tally(16)`:

```
all runs (200): any figure wrong 200, wrong grand total 190, wrong overweight count 65,
  wrong flag count 192, wrong vessel count 174, with a crashed worker 23
runs without a crashed worker (177): any figure wrong 177, wrong grand total 167,
  wrong overweight count 43, wrong flag count 169, wrong vessel count 156, with a crashed worker 0
uncaught worker exceptions: 876
  513 x java.lang.NullPointerException (no frame in BatchTally or java.util)
  70 x java.lang.NullPointerException at BatchTally.addWarning:70
  293 x java.util.ConcurrentModificationException at java.util.ArrayList$Itr.checkForComodification:1095
```

(Lines wrapped here for width; the file has one line per figure group.)

### Single cold runs of `run`

From [00-baseline-run-command-x20.txt](evidence/00-baseline-run-command-x20.txt): `run` (8 threads)
in 20 fresh JVMs on the clean data. Result line: `# matched: 0 of 20`. Every run reported between
151 and 161 vessels from 150 files, for example run 1: `161 vessels loaded, 153902667 kg in total.`
and `222 containers over their legal limit`. That is the largest shortfall in the baseline,
37900256 kg. Every one of the 20 runs printed between 9 and 30 `Exception in thread` lines on
stderr (444 in total, 411 of them visibly `java.util.ConcurrentModificationException`; the rest are
interleaved with other output so the type is not on the same line). Every run still exited with
code 0.

### Bad input and timeout

| File | Input | What happened |
|------|-------|---------------|
| [00-baseline-badinput-abc.txt](evidence/00-baseline-badinput-abc.txt) | `VESSEL_001,DUA001-61,EXPORT,abc` inserted as line 31 | `NumberFormatException` trace on stderr, then `1 vessels loaded, 612716 kg in total.` (the total of lines 1 to 30; clean total 1273381), exit code 0 |
| [00-baseline-badinput-transhipment.txt](evidence/00-baseline-badinput-transhipment.txt) | `VESSEL_001,DUA001-61,TRANSHIPMENT,9000` inserted as line 31 | No message. `1 vessels loaded, 1273381 kg in total.` The 9000 kg were left out (1282381 if counted), exit code 0 |
| [00-baseline-unreadable.txt](evidence/00-baseline-unreadable.txt) | Directory `data\bad.log` next to the clean file | `could not read data\bad.log: data\bad.log (Access is denied)` on stdout, then a normal report, exit code 0 |
| [00-baseline-timeout.txt](evidence/00-baseline-timeout.txt) | TimeoutProbe: `tally(1)`, last file delayed 65 s | `tally returned after 60 s with no error`, `vessels reported: 149 (files: 150)`, returned 190584915, expected 191802923, `difference: 1218008`, `last file true total (read separately): 1218008` |

### Preservation baseline (what must not change)

- [00-preservation-1thread.txt](evidence/00-preservation-1thread.txt): `stress 20 1` gives
  `20 runs on 1 threads: 0 wrong, 0 with a crashed worker, 20 correct`. With one thread nothing
  can collide, so the arithmetic and the limit rules are right; the defects are about sharing,
  resources and failure handling. The same file shows `log readers opened: 3000, closed: 0`, so
  the reader leak does not depend on threads.
- [00-preservation-run-output.txt](evidence/00-preservation-run-output.txt): one `run` capture.
  Its figures are wrong (`154 vessels loaded, 173140251 kg in total.`, `232 containers ...`) and
  it shows 25 `ConcurrentModificationException` traces from `addWarning` (line 69). Only the line
  formats are the baseline: `<n> vessels loaded, <kg> kg in total.`,
  `<n> containers over their legal limit, for example:` and up to five
  `  Overweight: <id> on <vessel>, <kg> kg (export limit 26000)` (or `domestic limit 28000`) lines.

## 2. Why it is intermittent

Every race below depends on two threads touching the same shared object inside the same few
nanoseconds. Whether that happens depends on how the OS schedules the threads, how fast each disk
read returns and how far the JIT has compiled the code. One thread (`stress 20 1`) never fails.

The evidence corrects the idea that "it mostly works in casual use": in one warm JVM 196 to 200 of
200 stress runs were wrong, and 0 of 20 single cold `run` invocations matched `EXPECTED.txt`.
Fewer threads did not help: `stress 500 8` was wrong in 500 of 500 runs.

What does vary is worker crashes. In the stress files most crashed runs are the first runs of the
JVM: in `run2` 9 of the first 10 runs crashed and no later run did (9 crashed in total), and in
`run1` 9 of the first 10 crashed against 16 in total. Every one of the 20 cold `run` invocations
had crashed workers. So crashes are most likely while the JVM is still cold; once it is warm, the
damage is mostly silent wrong figures. The reason for that difference was not measured.

## 3. Defects

### 1.1 Lost vessel totals (`HashMap` read-modify-write), and 1.4 map corruption

- **Where**: field `totals` (line 19), updated in `processFile` at line 49 (DOMESTIC) and line 55
  (EXPORT): `totals.put(key, totals.getOrDefault(key, 0L) + value);`. Read in `tally` (line 82) and
  `runOnce` (line 88). The comment on line 18 assumes `final` makes the fields safe; `final` only
  fixes the reference, not the contents.
- **Mechanism**: `getOrDefault` then `put` is a read-modify-write with no lock, so two threads
  can read the same old value and one sum is lost. Each generated file holds one vessel, so two
  threads rarely share a key. The larger effect is structural: `HashMap` resizes as it grows, and
  a `put` from another thread during a resize can drop an entry or insert a key twice. One file
  inserts its key once and updates it 59 times, so one dropped or duplicated entry loses many
  records at once.
- **Evidence**: grand total wrong in 190 of 200 CrashProbe runs and in 167 of the 177 runs with
  no crashed worker, so most of the loss is not caused by crashes. Vessel count wrong in 174 of
  200 runs (156 without a crash), and cold `run` reported 151 to 161 vessels from 150 files.
  More keys than files can only come from a corrupted map.
- **Hypothesis check**: confirmed that the map is the main source of lost totals and that it is
  corrupted silently. Corrected on one point: requirement 1.4 allows that the map "can throw";
  CrashProbe recorded no exception with a frame in `HashMap`, so in this evidence the map never
  crashed a worker. All crashes with a frame came from `addWarning` (see 1.3). The design's
  estimate that totals fall "by up to a third" is not supported: the largest shortfall measured
  is 37900256 kg (about 20 percent, cold run 1); the largest in the stress files is 34063790 kg.
- **Planned fix (fix 1)**: each worker builds the totals for its file in a local map and returns
  an immutable `FileResult`. Workers hand results over through a `ConcurrentLinkedQueue` (one
  `add` per file, the only shared write). The calling thread merges them with
  `Map.merge(vessel, kg, Long::sum)` after the pool has finished. No lock, so the parallel reading
  stays parallel. Proof: `evidence/01-totals-run1.txt` to `01-totals-run5.txt` (grand total exact
  in every printed run without a crashed worker).

### 1.2 Lost overweight increments (plain `long`)

- **Where**: field `overweightContainers` (line 20), incremented at lines 51 and 57:
  `overweightContainers = overweightContainers + 1;`. Read in `runOnce` (line 89) and `stress`.
- **Mechanism**: the statement is load, add, store. Two threads that load the same value both
  store value + 1, so one increment disappears. Second contributor: a worker that crashes in
  `addWarning` abandons the rest of its file, so later overweight containers in that file are
  never counted.
- **Evidence**: count wrong in 65 of 200 CrashProbe runs; 43 of those had no crashed worker, so
  plain lost increments happen on their own. Example without a crash: `run2`, run 9,
  `overweight containers 250 (expected 251)`. The other 22 wrong-count runs had a crashed worker,
  which fits the second contributor.
- **Hypothesis check**: confirmed, with both contributors present. Collisions are rarer than for
  the map and the list (65 against 190 and 192), as expected for about 251 increments spread over
  150 files. The idea that the JIT keeps the non-`volatile` field in a register and writes back a
  stale value was not tested and remains unconfirmed.
- **Planned fix (fix 2)**: count overweight containers in a local variable in each file's
  `FileResult` and add the counts in the merge. Proof: `evidence/02-counter-run1.txt` to
  `02-counter-run5.txt` (count 251 in every printed run without a crashed worker).

### 1.3 Lost or corrupt flags, and worker crashes (`ArrayList` plus check-then-add)

- **Where**: field `warnings` (line 21) and `addWarning` (lines 67 to 73), called at lines 52 and
  58. The for-each scan is line 69, the `w.equals(msg)` test is line 70, the `add` is line 72.
- **Mechanism**: `ArrayList.add` is not thread-safe. Two threads can write the same slot (one flag
  lost) or bump the size past a slot nobody wrote (a `null` left in the list). The duplicate scan
  makes it worse: it iterates the list while other threads add to it, which throws
  `ConcurrentModificationException`, and it calls `equals` on a `null` slot, which throws
  `NullPointerException`. The scan also gets longer as the list grows, widening the window. An
  exception in a worker abandons the rest of that file.
- **Evidence**: flags were the most often wrong figure, 192 of 200 runs (169 of the 177 without a
  crash). Crash types: 293 `ConcurrentModificationException` from the scan (stack traces in
  `00-preservation-run-output.txt` show `BatchTally.addWarning(BatchTally.java:69)`), 70
  `NullPointerException at BatchTally.addWarning:70`, and 513 `NullPointerException` with no
  frame. `8threads` run 7 has the exact total and 251 overweight but 235 flags, so flag loss is
  independent of the counter.
- **Hypothesis check**: confirmed. Every crash with a recorded frame was in `addWarning`. The 513
  frameless `NullPointerException`s are most likely the same line with the stack trace dropped by
  the JVM for a frequently repeated exception (`-XX:+OmitStackTraceInFastThrow` is on by default).
  This was not verified; rerunning CrashProbe with `java -XX:-OmitStackTraceInFastThrow ...` would
  show it. The duplicate check is not needed: container ids are unique and `EXPECTED.txt` expects
  251 flags for 251 containers.
- **Planned fix (fix 3)**: build flags in a local list per file, carried in `FileResult`, and
  append the lists in the merge. Delete the duplicate scan. Flag wording stays the same. Proof:
  `evidence/03-warnings-run1.txt` to `03-warnings-run5.txt` (0 wrong and 0 with a crashed worker).

### 1.5 Readers never closed

- **Where**: `processFile` line 40, `BufferedReader r = openLog(f);`, with no `close()` anywhere
  and no try-with-resources. `openLog` (lines 93 to 100) counts opens and closes.
- **Mechanism**: the file handle is released only if the garbage collector finalises the
  underlying stream, so a short run looks fine and a long-lived process with many opens can run
  out of handles. The counted `close()` is never called.
- **Evidence**: `log readers opened: 30000, closed: 0` in all five `stress 200 16` files,
  `75000, closed: 0` in `00-baseline-8threads.txt`, and `3000, closed: 0` even with one thread in
  `00-preservation-1thread.txt`.
- **Hypothesis check**: confirmed. The leak is deterministic, not a race.
- **Planned fix (fix 4)**: `try (BufferedReader reader = openLog(file)) { ... }`, which closes on
  success and on every exception path. Proof: `evidence/04-readers-run1.txt` to
  `04-readers-run5.txt` (opened equals closed).

### 1.6 Malformed line kills the worker silently

- **Where**: `processFile` lines 43 to 47: `line.split(",")` then `p[0]` to `p[3]` and
  `Long.parseLong(p[3])`. Tasks are started with `pool.execute(...)` at line 78.
- **Mechanism**: a non-numeric weight throws `NumberFormatException`; fewer than four fields
  throws `ArrayIndexOutOfBoundsException` (`split(",")` also drops trailing empty fields). Neither
  is an `IOException`, so the catch at line 62 does not see it. With `execute()` the exception
  goes to the thread's uncaught handler, which prints it, and the caller is never told. The rest
  of the file is skipped.
- **Evidence**: `00-baseline-badinput-abc.txt`: the trace points to
  `BatchTally.processFile(BatchTally.java:47)`, the report shows `612716 kg`, exactly the total of
  lines 1 to 30, and the exit code is 0. A reader would see a normal-looking report.
- **Hypothesis check**: confirmed. The trace does reach stderr; the defect is that the run still
  reports success with partial totals.
- **Planned fix (fix 5)**: a strict `parseLine(file, lineNumber, line)` with `split(",", -1)`,
  exactly four fields and a `ManifestException` naming file and line, keeping the original
  exception as the cause. Tasks become `Callable<FileResult>` given to `submit()`, and the caller's
  `Future.get()` rethrows the failure. Proof: `evidence/05-submit-badinput-abc.txt` (error naming
  `VESSEL_001_manifest.log` and line 31 with a `NumberFormatException` cause, non-zero exit).

### 1.7 Unknown consignment type skipped silently

- **Where**: `processFile` lines 48 and 54: `if (type.equals("DOMESTIC")) ... else if
  (type.equals("EXPORT")) ...` with no final `else`.
- **Mechanism**: any other type falls through both branches. Its weight is not added and its
  limit is never checked.
- **Evidence**: `00-baseline-badinput-transhipment.txt`: no message, `1273381 kg`, the clean file
  total, so the 9000 kg line was dropped. Exit code 0.
- **Hypothesis check**: confirmed.
- **Planned fix (fix 5, then the sealed model)**: the parser's type `switch` has a `default` that
  throws `ManifestException` naming file and line. Later, consignments become a sealed interface
  with `Domestic` and `Export` records, and the limit rules use switches with no `default`, so a
  new type does not compile until every rule handles it. Proof:
  `evidence/05-submit-badinput-transhipment.txt` and `evidence/08-sealed-compile-error.txt`.

### 1.8 Unreadable file reported on stdout and ignored

- **Where**: `processFile` lines 62 to 64:
  `catch (IOException e) { System.out.println("could not read " + f + ": " + e.getMessage()); }`.
- **Mechanism**: the exception is turned into a line on stdout and discarded. The run carries on
  without that file and reports success.
- **Evidence**: `00-baseline-unreadable.txt`: `could not read data\bad.log: data\bad.log (Access
  is denied)`, then a normal report, exit code 0.
- **Hypothesis check**: confirmed.
- **Planned fix (fix 5)**: wrap the `IOException` in a `ManifestException` that names the file and
  keeps the `IOException` as the cause, and let `Future.get()` deliver it to the caller. Proof:
  `evidence/05-submit-unreadable.txt`.

### 1.9 Pool wait result and task failures ignored

- **Where**: `tally` lines 77 to 83. Line 78 uses `execute()`, so task failures are invisible to
  the caller. Line 80, `pool.awaitTermination(1, TimeUnit.MINUTES);`, returns `false` on timeout
  and the result is thrown away. Lines 81 to 83 then read the half-built totals.
- **Mechanism**: if the pool is not done within one minute, `tally` returns whatever has been
  added so far. Nothing marks the result as incomplete. Task failures (1.3, 1.6) are equally
  invisible.
- **Evidence**: `00-baseline-timeout.txt`: `tally returned after 60 s with no error`, 149 vessels
  from 150 files, short by 1218008 kg, which equals the last file's true total exactly. The 20
  cold runs all exited 0 despite 9 to 30 crashed workers each.
- **Hypothesis check**: confirmed. With one thread the shortfall is exactly the delayed file, so
  the result is deterministic.
- **Planned fix (fix 5 and fix 6)**: fix 5 makes task failures reach the caller through
  `Future.get()`. Fix 6 creates the pool in `try (ExecutorService pool = ...)`, bounds each
  `Future.get` with `TIMEOUT_SECONDS = 60`, and on timeout or failure calls `shutdownNow()` and
  rethrows with context. Proof: `evidence/06-pool-timeout.txt` (captured with a temporarily tiny
  timeout, stated in its header) and `evidence/06-pool-run1.txt` to `06-pool-run5.txt`.
- **Follow-up**: a separate limit on each `Future.get` lets a slow run wait up to one minute per
  file. Commit `ba4e934` replaced it with one deadline for the whole run, proven by the test
  `totalWaitIsBoundedAcrossFiles`.
- **Known limit**: the deadline relies on workers responding to an interrupt. On a timeout or
  failure, `shutdownNow()` interrupts the running workers, but a read blocked in the operating
  system (for example on a hung network drive) does not respond to an interrupt, and the pool's
  `close()` waits for running tasks to finish. Such a run would not end at the deadline; it would
  end only when the blocked read returns. This is a limit of the current design, not something
  it fixes. Not waiting for those tasks would let the run end on time, but the blocked reader
  would then be left open, which breaks the rule that every reader is closed (fix 4, see 1.5).

## 4. Summary of hypothesis checks

| Hypothesis | Result |
|------------|--------|
| `HashMap` races lose totals and corrupt the map (1.1, 1.4) | Confirmed; silent corruption only, no exception from the map recorded. Shortfall at most about 20 percent, not a third |
| Lost increments on the `long` counter (1.2) | Confirmed: 43 of 65 wrong counts had no crash; crashes add the rest. JIT register caching unconfirmed |
| `ArrayList` plus check-then-add loses flags and crashes workers (1.3) | Confirmed: 293 CME and 70 NPE in `addWarning`; 513 frameless NPE likely the same, unverified |
| Reader leak (1.5) | Confirmed: closed is 0 in every file |
| `execute()` hides failures (1.6, 1.8, 1.9) | Confirmed: every bad-input and cold run exits 0 |
| Ignored `awaitTermination` (1.9) | Confirmed: short by exactly 1218008 kg |
| Silent skip of unknown type (1.7) | Confirmed |
| The job "mostly works" in casual use | Corrected: 0 of 20 cold `run` invocations matched |
| Fewer threads lowers the odds | Not supported: 500 of 500 wrong at 8 threads |

## 5. How to reproduce

Build the starter (from the project root, Java 21):

```
javac -d target/classes src/main/java/*.java
java -cp target/classes BatchTally stress 200 16
java -cp target/classes BatchTally stress 500 8
java -cp target/classes BatchTally stress 20 1
java -cp target/classes BatchTally run
```

The probes in `evidence/probes/` are compiled against the unmodified starter. They use the
starter's `processFile` and fields, so they only compile against this commit, not after the fixes:

```
javac -cp target/classes -d target/probes evidence/probes/*.java
java -cp "target/classes;target/probes" CrashProbe 200 16
java -cp "target/classes;target/probes" TimeoutProbe
```

From any later commit, check the starter out into a temporary worktree, build it there and
compile the probes from the current checkout against it (PowerShell, from the project root):

```
$proj = (Get-Location).Path
$wt = Join-Path $env:TEMP "batchtally-starter"
git worktree add $wt 99cd405
Push-Location $wt
javac -d target/classes src/main/java/*.java
javac -cp target/classes -d target/probes "$proj/evidence/probes/*.java"
java -cp "target/classes;target/probes" CrashProbe 200 16
java -cp "target/classes;target/probes" TimeoutProbe
Pop-Location
git worktree remove --force $wt
```

`--force` is needed because the worktree now holds the build output. `git worktree list` should
then show only the main checkout. The probes run against the starter's `data/` in the worktree,
which is the same sample data.

`CrashProbe [runs] [threads]` (defaults 200 and 16) prints the per-figure breakdown and the
exception types. `TimeoutProbe` delays the last file by 65 seconds, runs `tally(1)` and takes about
one minute.

The commands are the same on the fixed code. There, `BatchTally` keeps the command dispatch,
parsing, the pool, merging, `run` and `summary`; the `stress` harness is in `StressRunner` and
`generate` is in `DataGenerator`. Line numbers in this document refer to the starter only.

Evidence files are plain ASCII. Each starts with a `# ` header stating the command and input and
ends with `# exit code: N`. In Windows PowerShell 5.1, capture through `cmd` so stdout and stderr
are kept as ASCII:

```
Set-Content -Encoding ascii evidence\<name>.txt "# <command and input>"
cmd /c "java -cp target\classes BatchTally stress 200 16 >> evidence\<name>.txt 2>&1"
Add-Content -Encoding ascii evidence\<name>.txt "# exit code: $LASTEXITCODE"
```

The bad-input demos use a temporary folder under `$env:TEMP` holding a `data` folder with only
`VESSEL_001_manifest.log`. Insert the bad line after line 30 (or create a directory named
`data\bad.log`), then run `java -cp <project>\target\classes BatchTally run` with that folder as
the working directory. Never change files in the project's `data/`.

## 6. Evidence index

One row per group of files in `evidence/`. "Code" is the commit whose code produced the files;
"Added in" is the commit that added them. Stress figures are from the `--- ... runs on ...` and
`--- log readers ...` summary lines in each file. `15-head-check-*` is the set for the current
code. `14-head-check-*` and `11-final-check-*` are replaced by it (captured before later review
fixes). In the Maven test captures, the absolute project folder is written as `<project>` and
the user's home folder as `<home>`; nothing else in those files was changed.
The later commit `chore: compile without warnings` changes no behaviour, so it adds no
evidence set: `mvn -B test`, `run`, `summary` and `stress 200 16` were rerun on it and gave
results identical to the captures before it (`stress 200 16` matches `15-head-check-run1.txt`).

| Group | What it shows | Code | Added in |
|-------|---------------|------|----------|
| [00-baseline-*](evidence/00-baseline-run1.txt) | Starter: 196 to 200 of 200 stress runs wrong, readers closed 0, `run` matched 0 of 20, bad input and timeout exit 0 | `99cd405` | `79d6596` |
| [00-preservation-*](evidence/00-preservation-1thread.txt) | Starter, one thread: 20 of 20 correct; `run` line formats | `99cd405` | `79d6596` |
| [probes/](evidence/probes/CrashProbe.java) | CrashProbe and TimeoutProbe sources (compile against the starter only) | `99cd405` | `79d6596` |
| [01-totals-*](evidence/01-totals-run1.txt) | Fix 1: 149 to 195 of 200 still wrong (shared counter and flag list remain); grand total exact in every printed run without a crash | `09f20c7` | `09f20c7` |
| [02-counter-*](evidence/02-counter-run1.txt) | Fix 2: 148 to 200 of 200 still wrong (shared flag list remains); count 251 in every printed run without a crash | `63fcab4` | `63fcab4` |
| [03-warnings-*](evidence/03-warnings-run1.txt) | Fix 3: 0 wrong, 0 crashed in all five; readers still closed 0 | `fbe2442` | `fbe2442` |
| [04-readers-*](evidence/04-readers-run1.txt) | Fix 4: readers opened 30000, closed 30000 | `75bffe2` | `75bffe2` |
| [05-submit-*](evidence/05-submit-badinput-abc.txt) | Fix 5: bad input fails with file, line and cause, exit 1; clean stress 0 wrong | `b5fc5b9` | `b5fc5b9` |
| [06-pool-*](evidence/06-pool-timeout.txt) | Fix 6: timeout 0 s fails with a `TimeoutException` cause, exit 1; clean stress 0 wrong | `42fc45b` | `42fc45b` |
| [07-final-*](evidence/07-final-run1.txt) | All six fixes: 0 wrong, `stress 500 8` 0 wrong, `run` matched 20 of 20, bad input exit 1 | `42fc45b` | `18b1f3a` |
| [08-sealed-*](evidence/08-sealed-compile-error.txt) | Sealed model: adding a type fails to compile at both limit switches; stress 0 wrong | `1b555fd` | `1b555fd` |
| [09-summary-*](evidence/09-summary-output.txt) | `summary` output, top five vessels (VESSEL_025: 7 first) | `384a9d1` | `384a9d1` |
| [10-tests.txt](evidence/10-tests.txt) | JUnit suite: 18 tests, 0 failures | `b1b238e` | `b1b238e` |
| [11-final-check-*](evidence/11-final-check-run1.txt) | Replaced by `14-head-check-*`. Stress 0 wrong, 0 crashed, opened equals closed | `ecf3124` | `81365b0` |
| [12-review-tests.txt](evidence/12-review-tests.txt) | JUnit suite after the deadline and short-line changes: 22 tests, 0 failures | `d2ab197` | `d2ab197` |
| [13-error-*](evidence/13-error-badinput-abc.txt) | `error:` and `caused by:` lines instead of a stack trace, exit 1 | `e328e68` | `e328e68` |
| [14-head-check-*](evidence/14-head-check-run1.txt) | Replaced by `15-head-check-*`. 0 wrong in all five `stress 200 16` and in `stress 500 8`, `stress 20 1` 20 correct, `run` matched 20 of 20, 23 tests pass | `e328e68` | `d4ab33b` |
| [15-head-check-*](evidence/15-head-check-run1.txt) | Current code: 0 wrong, 0 crashed and readers opened equal closed in all five identical `stress 200 16` and in `stress 500 8`, `stress 20 1` 20 correct, `run` matched 20 of 20, 32 tests pass, `stress abc` prints the usage error and exits 2 | `db273af` | commit `docs: update README and refresh verification evidence` |
