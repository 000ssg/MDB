rootProject.name = "mdb"

// Top-level Java modules (directory matches project name)
include(
    ":mdb-api",
    ":mdb-cache",
    ":mdb-compression",
    ":mdb-core",
    ":mdb-ipc",
    ":mdb-jni",
    ":mdb-server-java",
    ":mdb-shmem",
    ":mdb-tx"
)

// Aggregator projects (Maven pom-style, no Java sources)
include(":mdb-distributed")
include("mdb-sql")
project(":mdb-sql").projectDir = file("sql")
include(":mdb-stat")

// Nested sub-modules — give each a unique project name matching Maven artifactId
// and point to the correct physical directory.
val nestedModules = mapOf(
    "mdb-distributed-api"   to "mdb-distributed/api",
    "mdb-distributed-core"  to "mdb-distributed/core",
    "mdb-distributed-server" to "mdb-distributed/server",
    "mdb-sql-api"           to "sql/api",
    "mdb-sql-core"          to "sql/core",
    "mdb-sql-server"        to "sql/server",
    "mdb-stat-api"          to "mdb-stat/api",
    "mdb-stat-core"         to "mdb-stat/core",
)

for ((projectName, projectDir) in nestedModules) {
    include(projectName)
    project(":$projectName").projectDir = file(projectDir)
}
include("mdb-demos")
