# Design rationale: consignment model

## Why a sealed interface

A manifest line is either a domestic or an export consignment, and each type has its own legal
limit (28000 kg domestic, 26000 kg export). `Consignment` is a sealed interface that permits only
`Domestic` and `Export`, both records. Records are immutable, so a parsed line cannot change after
the parser has checked it.

Because the set of types is closed, the compiler knows every possible `Consignment`. A switch over
a `Consignment` that does not handle every permitted type does not compile.

## Why the limit switches have no `default`

`BatchTally.limitKg` and `BatchTally.limitLabel` switch on the record type and list `Domestic` and
`Export` with no `default`. If a new type is added to `permits`, both switches stop compiling, and
the error points at each place that needs a rule for the new type. The saved proof is
`evidence/08-sealed-compile-error.txt`: with a temporary `Transhipment` record added, `javac`
reports `the switch expression does not cover all possible input values` at both switches and the
build fails.

A `default` branch would make those switches compile anyway. The new type would silently get one of
the old limits and the old flag wording, which is the kind of wrong-but-quiet result this project
set out to remove.

## Why the parser's text switch still has a `default`

`BatchTally.parseLine` turns the type text from the file (`DOMESTIC`, `EXPORT`) into a record. The
text comes from outside the program and can be anything, so the compiler cannot check it. That
switch keeps a `default` that throws `ManifestException` naming the file, the line and the unknown
type. An unknown type such as `TRANSHIPMENT` therefore fails the run instead of being skipped.

Adding a consignment type takes two steps: add the record to `permits` (the compiler then lists the
limit switches to update), and add its text to the parser switch.
