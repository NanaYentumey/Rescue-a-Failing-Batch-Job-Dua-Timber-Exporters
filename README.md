# Dua Timber Exporters: Daily Manifest Tally

Starter repository for the **Java Advanced** applied lab. Read the lab brief
alongside this repository; it explains the business, what you must deliver, and how
your work is assessed.

## What this is

This is the tally that reads the port's manifests, one per vessel, totals the weight loaded on each vessel and flags every container over its legal limit. It passes casual use, but under load it is unreliable: the totals are
sometimes wrong, now and then it crashes, and it leaks resources the longer it runs.
Your job is to work out why, fix it properly, and prove it is fixed, without changing
what it reports.

## Prerequisites

- JDK 21 (`java -version`). Tested with Temurin 21.0.13.
- Maven 3.6.3 or newer for the tests (`mvn -v`). That is the minimum for the
  surefire 3.5.2 and compiler 3.13.0 plugins in `pom.xml`. Tested with Maven 3.10.1.

The program itself has no runtime dependencies, so `javac` alone is enough to build and run it.

## Running it

Sample data is already in `data/`. Run every command from the project root, so `data/` is found.

```bash
# build with javac (no Maven needed); with all warnings on it should print nothing
javac -Xlint:all -d target/classes src/main/java/*.java

# or build with Maven; this also runs the tests and writes the classes to the same folder.
# The Maven build compiles with -Xlint:all and fails on any compiler warning.
mvn -B package

# run the job once and print the vessel totals and the first five overweight flags
java -cp target/classes BatchTally run

# list the vessels with the most overweight containers (top five)
java -cp target/classes BatchTally summary

# stress [runs] [threads]: runs the job many times and compares each result
# with the known correct answer in data/EXPECTED.txt (default 200 runs on 16 threads)
java -cp target/classes BatchTally stress
java -cp target/classes BatchTally stress 500 8     # runs, then threads

# regenerate the sample data (optional; rewrites data/ and the expected answer).
# The seed is fixed (42), so it writes the same files every time.
java -cp target/classes BatchTally generate
```

The stress summary ends with a line such as
`--- 200 runs on 16 threads: 0 wrong, 0 with a crashed worker, 200 correct`.
On the fixed code a clean run shows 0 for "with a crashed worker". A number above 0 means
that many runs stopped with a manifest error. For each of those runs a `run <n>: failed`
line above the summary shows the file, the line and the cause (at most ten per-run lines are
printed in total).

### Errors and exit codes

| Exit code | When |
|-----------|------|
| 0 | The command finished normally |
| 1 | `run` or `summary` stopped because a manifest could not be used |
| 2 | `stress` was given an argument that is not a whole number of at least 1 |

A bad manifest line, an unknown consignment type, an unreadable file or a run that takes
longer than 60 seconds stops `run` and `summary` with no report. They print an error to
stderr naming the file (and line), followed by the cause chain, and exit with code 1:

```
error: data\VESSEL_001_manifest.log line 31: weight is not a number: abc
  caused by: java.lang.NumberFormatException: For input string: "abc"
```

Bad `stress` arguments print a usage line and the reason to stderr and exit with code 2:

```
usage: stress [runs] [threads]  (both whole numbers of at least 1)
not a whole number: abc
```

## Tests

The JUnit 5 suite needs Maven. It covers the legal limits, error reporting, totals,
repeated concurrent runs over `data/`, the run deadline, argument checks and reader closing.

```bash
mvn -B test
```

## Evidence

The diagnosis is in `DIAGNOSIS.md`. The captured outputs are in `evidence/`, and the full
index (one row per group, with the commit each was captured at) is section 6 of
[DIAGNOSIS.md](DIAGNOSIS.md#6-evidence-index). In short:

- `00-baseline-*`, `00-preservation-*`, `probes/`: the starter code before any fix.
- `01-*` to `06-*`: one group per fix, each showing that defect gone.
- `07-final-*`: all six fixes together.
- `08-*`: the sealed model's compile check. `09-*`: the `summary` command.
- `10-*`, `12-*`: test suite runs. `13-*`: the error output for bad input.
- `11-*`, `14-*`: earlier verification sets, replaced by `15-head-check-*`.
- `15-head-check-*`: verification of the current code (stress, `run` 20 times, tests,
  usage error).

## What to hand in

See the lab brief: DIAGNOSIS.md, committed before your first code change and using the
stress results as evidence; a corrected version that is right under load, with before and
after stress results; a short design rationale; and one improvement. You will talk
through your work in a live review.
