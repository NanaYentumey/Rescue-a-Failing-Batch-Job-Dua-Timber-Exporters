# Dua Timber Exporters: Daily Manifest Tally

Starter repository for the **Java Advanced** applied lab. Read the lab brief
alongside this repository; it explains the business, what you must deliver, and how
your work is assessed.

## What this is

This is the tally that reads the port's manifests, one per vessel, totals the weight loaded on each vessel and flags every container over its legal limit. It passes casual use, but under load it is unreliable: the totals are
sometimes wrong, now and then it crashes, and it leaks resources the longer it runs.
Your job is to work out why, fix it properly, and prove it is fixed, without changing
what it reports.

## Running it

Plain Java, no runtime dependencies. You need JDK 21. Sample data is already in `data/`.
Run every command from the project root, so `data/` is found.

```bash
# build
javac -d target/classes src/main/java/*.java

# run the job once and print the vessel totals and the first five overweight flags
java -cp target/classes BatchTally run

# list the vessels with the most overweight containers (top five)
java -cp target/classes BatchTally summary

# stress [runs] [threads]: runs the job many times and compares each result
# with the known correct answer in data/EXPECTED.txt (default 200 runs on 16 threads)
java -cp target/classes BatchTally stress
java -cp target/classes BatchTally stress 500 8     # runs, then threads
# on the fixed code "with a crashed worker" counts runs that failed with a manifest
# error; no worker thread dies silently any more

# regenerate the sample data (optional; rewrites data/ and the expected answer).
# The seed is fixed (42), so it writes the same files every time.
java -cp target/classes BatchTally generate
```

A bad manifest line, an unknown consignment type or an unreadable file stops the run with
an error naming the file (and line), and the command exits with a non-zero code.

## Tests

The JUnit 5 suite needs Maven. It covers the legal limits, error reporting, totals,
repeated concurrent runs over `data/` and reader closing.

```bash
mvn test
```

The diagnosis is in `DIAGNOSIS.md`, and the before and after stress results are in
`evidence/`.

## What to hand in

See the lab brief: DIAGNOSIS.md, committed before your first code change and using the
stress results as evidence; a corrected version that is right under load, with before and
after stress results; a short design rationale; and one improvement. You will talk
through your work in a live review.
