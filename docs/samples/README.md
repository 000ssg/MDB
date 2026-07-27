# MDB Sample Programs

Standalone programs that demonstrate MDB from simplest to most complex usage.
Each file has a `main()` method and inline comments; no JUnit required.

## Build

```bash
cd /path/to/MDB
mvn package -DskipTests -q
CP=mdb-server-java/target/mdb-server-java-*-jar-with-dependencies.jar
```

## Run Level 1 — Plain fragments

```bash
javac -cp $CP docs/samples/Level1_PlainFragments.java -d /tmp/mdb_samples
java  -cp $CP:/tmp/mdb_samples Level1_PlainFragments
```

Demonstrates: in-process server startup, shmem save/load, TCP save/load, delete, exists.

## Run Level 2 — Structured fragments

```bash
javac -cp $CP docs/samples/Level2_StructuredFragments.java -d /tmp/mdb_samples
java  -cp $CP:/tmp/mdb_samples Level2_StructuredFragments
```

Demonstrates: `StructuredFragmentMeta` with min/max values, `FragmentSearchOp.CONTAINING`
and `IN_RANGE` searches.

## Run Level 3 — Transactions

```bash
javac -cp $CP docs/samples/Level3_Transactions.java -d /tmp/mdb_samples
java  -cp $CP:/tmp/mdb_samples Level3_Transactions
```

Demonstrates: `ShmemServerTransactionManager`, commit, conflict detection, rollback.

## Run Level 4 — Typed columns

```bash
javac -cp $CP docs/samples/Level4_TypedColumns.java -d /tmp/mdb_samples
java  -cp $CP:/tmp/mdb_samples Level4_TypedColumns
```

Demonstrates: `TableDescriptor` with `ColumnDescriptor` types (LONG, TEXT, REFERENCE),
saving the schema, and saving valid typed fragments.

## Run Level 5 — Full CRM database

Level 5 requires `CrmDataGenerator` and `CrmSchemaBuilder` from the test jar:

```bash
mvn package -DskipTests -q
CP=mdb-server-java/target/mdb-server-java-*-jar-with-dependencies.jar
CP_TEST=mdb-server-java/target/mdb-server-java-*-tests.jar

javac -cp $CP:$CP_TEST docs/samples/Level5_CrmDatabase.java -d /tmp/mdb_samples
java  -cp $CP:$CP_TEST:/tmp/mdb_samples Level5_CrmDatabase
```

Demonstrates: 8-table CRM schema, bulk data load, 2-writer concurrent updates,
structured fragment range query, summary statistics.

## Notes

- All samples create temporary directories under the system temp folder and clean up on exit.
- Default JVM heap (512 MB) is sufficient for all samples.
- To use the C++ server instead of the Java server, start `native/build/mdb-server` separately
  with the matching `--shmem` path and replace `JavaMdbServer` with `ShmemServerProcess`.
