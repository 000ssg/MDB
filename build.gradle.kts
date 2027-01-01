import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication

plugins {
    // The jacoco plugin on the root project puts the plugin classes on the
    // classpath for the subproject configuration below.
    id("jacoco")
}

val aggregatorNames = setOf("mdb-distributed", "mdb-sql", "mdb-stat")

subprojects {
    // Set group and version for all subprojects (including pom-style aggregators)
    group = "ssg"
    version = rootProject.version

    if (name in aggregatorNames) return@subprojects

    apply(plugin = "java-library")

    configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(project.findProperty("javaRelease").toString().toInt()))
        }
    }
    tasks.withType<JavaCompile> {
        options.release.set(project.findProperty("javaRelease").toString().toInt())
    }
    repositories {
        mavenLocal()
        mavenCentral()
    }
    dependencies {
        "testImplementation"("org.junit.jupiter:junit-jupiter:${project.findProperty("junitVersion")}")
        "testImplementation"("org.assertj:assertj-core:${project.findProperty("assertjVersion")}")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher:${project.findProperty("junitPlatformVersion")}")
    }

    // ── Test configuration ─────────────────────────────────────────────
    tasks.withType<Test> {
        useJUnitPlatform {
            // Exclude tag-gated integration tests from the normal (CI) run —
            // keeps the Maven/Gradle normal runs on the same test set
            // (Maven side: pom.xml surefire.excludedGroups + -Pintegration).
            // Gated run: ./gradlew test -PincludeIntegration=true
            if (rootProject.findProperty("includeIntegration")?.toString() != "true") {
                excludeTags("integration")
            }
        }
        // ── Disable parallel test execution within each module.
        //    Tests use shared native resources and IPC channels not safe for parallel execution.
        maxParallelForks = 1
        // Test JVM heap: the Gradle default 512m OOMs the gated CrmBenchmarkTest
        // in-memory suites, and they peak above 1g too; 2g is the default
        // (benchmarks are a local opt-in, never in the normal CI run; one
        // worker at a time, maxParallelForks = 1). Overridable per-run:
        // -PmdbTestHeap=4g. lego-flow caps CI workers at 1g — its suite fits.
        maxHeapSize = (findProperty("mdbTestHeap") as String?) ?: "2g"
        jvmArgs("-XX:+HeapDumpOnOutOfMemoryError", "-XX:HeapDumpPath=build/")
        dependsOn(tasks.named("jar"))
        // Allow MappedBufferCleaner to invoke DirectByteBuffer.cleaner() via reflection.
        // Required on Java 17+ where java.base/java.nio is not open to unnamed modules.
        // Forward gated-run opt-ins from Gradle properties into the test JVM,
        // mirroring Maven's -Dmdb.* flags (root AGENTS.md → Running Integration
        // Tests):  ./gradlew test -Pmdb.integration=true -Pmdb.native.path=...
        listOf("mdb.integration", "mdb.benchmark", "mdb.native.path", "mdb.server.path").forEach { prop ->
            project.findProperty(prop)?.toString()?.let { systemProperty(prop, it) }
        }
        // CI build-once design (lego-flow D-33/D-34, hardened): a Test
        // task's results are never stored in OR restored from the build
        // cache — every job (per-platform, coverage gate) runs the suite
        // live. lego-flow leaves Test tasks cacheable, so a warm-cache
        // run restores most results FROM-CACHE instead of running them
        // (its own 2026-12-04 CI note: "a normal cache-warm run restores
        // most test results FROM-CACHE"); this closes that gap by
        // construction. Compile outputs still restore FROM-CACHE from the
        // build-once job. Local UP-TO-DATE (no-clean) behavior is
        // unchanged.
        outputs.cacheIf { false }
    }

    // Helper to add an internal module dependency by name.
    // Uses `api` so that the dependency is transitively visible to consumers
    // (same behaviour as Maven compile scope).
    fun DependencyHandlerScope.mod(name: String) {
        "api"(project(":$name"))
    }

    when (this@subprojects.name) {
        // — flat top-level modules —
        "mdb-core" -> dependencies {
            mod("mdb-api")
            "implementation"("com.fasterxml.jackson.core:jackson-databind:${project.findProperty("jacksonVersion")}")
        }
        "mdb-shmem" -> dependencies { mod("mdb-api") }
        "mdb-compression" -> dependencies {
            mod("mdb-api")
            "implementation"("org.lz4:lz4-java:${project.findProperty("lz4Version")}")
            "implementation"("org.xerial.snappy:snappy-java:${project.findProperty("snappyVersion")}")
            "implementation"("com.github.luben:zstd-jni:${project.findProperty("zstdVersion")}")
        }
        "mdb-jni" -> dependencies {
            mod("mdb-api")
            mod("mdb-shmem")
            mod("mdb-compression")
            mod("mdb-core")
            mod("mdb-tx")
        }
        "mdb-ipc" -> dependencies {
            mod("mdb-api")
            mod("mdb-shmem")
            mod("mdb-compression")
            mod("mdb-core")
            mod("mdb-tx")
        }
        "mdb-tx" -> dependencies {
            mod("mdb-api")
            mod("mdb-core")
        }
        "mdb-cache" -> dependencies {
            mod("mdb-api")
            mod("mdb-compression")
            mod("mdb-tx")
        }
        "mdb-server-java" -> dependencies {
            mod("mdb-api")
            mod("mdb-core")
            mod("mdb-shmem")
            mod("mdb-compression")
            mod("mdb-tx")
            mod("mdb-cache")
            mod("mdb-ipc")
            "implementation"("com.fasterxml.jackson.core:jackson-databind:${project.findProperty("jacksonVersion")}")
        }

        // — mdb-distributed children —
        "mdb-distributed-api" -> dependencies { mod("mdb-api") }
        "mdb-distributed-core" -> dependencies {
            mod("mdb-distributed-api")
            mod("mdb-core")
            mod("mdb-server-java")
            mod("mdb-stat-api")
        }
        "mdb-distributed-server" -> dependencies {
            mod("mdb-distributed-core")
            mod("mdb-server-java")
            mod("mdb-stat-core")
        }

        // — sql children —
        "mdb-sql-api" -> dependencies { mod("mdb-api") }
        "mdb-sql-core" -> dependencies {
            mod("mdb-core")
            mod("mdb-sql-api")
            "implementation"("com.fasterxml.jackson.core:jackson-databind:${project.findProperty("jacksonVersion")}")
        }
        "mdb-sql-server" -> dependencies {
            mod("mdb-server-java")
            mod("mdb-sql-core")
        }

        // — mdb-stat children —
        "mdb-stat-api" -> dependencies { mod("mdb-api") }
        "mdb-stat-core" -> dependencies {
            mod("mdb-stat-api")
            mod("mdb-core")
        }
    }
}


// ── JaCoCo coverage (unify_0_2_0 Phase 3 — lego-flow pattern) ────────
// The jacoco plugin attaches ONLY with -PenableCoverage=true (CI coverage
// runs + local measurement), so normal builds pay zero instrumentation cost.
// Local:  ./gradlew test -PenableCoverage=true jacocoTestReport jacocoCoverageGate
val enableCoverage = findProperty("enableCoverage")?.toString() == "true"

if (enableCoverage) {
    subprojects.forEach { subproject ->
        if (subproject.name in aggregatorNames) return@forEach
        subproject.apply(plugin = "jacoco")
        subproject.extensions.configure<org.gradle.testing.jacoco.plugins.JacocoPluginExtension> {
            toolVersion = "0.8.14"
        }
        subproject.tasks.withType<Test> {
            configure<org.gradle.testing.jacoco.plugins.JacocoTaskExtension> {
                includes = listOf("ssg.mdb.*")
                excludes = listOf("ssg.mdb.demo.*")
            }
        }
        subproject.tasks.withType<org.gradle.testing.jacoco.tasks.JacocoReport> {
            reports.xml.required = true
            classDirectories.setFrom(
                subproject.fileTree(subproject.layout.buildDirectory.dir("classes/java/main")) {
                    exclude("**/demo/**")
                }
            )
        }
        // CI warm-cache priming: the agent jar is resolved lazily at test
        // EXECUTION — build-once never runs tests, so resolve it here or
        // the first test-running job would download it on the Maven
        // Central 429 surface.
        subproject.tasks.register("primeJacocoAgent") {
            group = "build"
            description = "Resolve (download) this module's JaCoCo agent jar — CI warm-cache priming"
            val cfg = subproject.configurations.named("jacocoAgent")
            inputs.files(cfg)
            doLast {
                logger.lifecycle("primeJacocoAgent: ${subproject.path} -> ${cfg.get().files.size} artifact(s)")
            }
        }
    }
    tasks.register("primeJacocoAgent") {
        group = "build"
        description = "Resolve every module's JaCoCo agent jar — CI warm-cache priming"
        dependsOn(subprojects.filter { it.name !in aggregatorNames }.map { it.tasks.named("primeJacocoAgent") })
    }
}

// ── CI warm-cache priming: download every test-RUNTIME dependency ─────
// `classes testClasses` resolves only the COMPILE classpaths. The
// testRuntimeOnly dependencies (junit-platform-launcher) are not pulled
// by any compile task — the first job that RUNS tests would download
// them, in parallel across jobs, on the Maven Central HTTP 429 surface
// (lego-flow run 130410383915: the ssh-tests job 429'd three times on
// junit-platform-launcher while the warm cache held everything else).
// The build-once job runs the root resolveTestRuntime aggregator
// (serialized — a parallel multi-module resolve burst trips the limit)
// so the warm cache holds every test-time artifact before any test job
// starts.
subprojects {
    if (name in aggregatorNames) return@subprojects
    tasks.register("resolveTestRuntime") {
        group = "build"
        description = "Resolve (download) this module's test runtime classpath — CI warm-cache priming"
        val cfg = configurations.named("testRuntimeClasspath")
        inputs.files(cfg)
        doLast {
            logger.lifecycle("resolveTestRuntime: ${project.path} -> ${cfg.get().files.size} artifact(s)")
        }
    }
}
tasks.register("resolveTestRuntime") {
    group = "build"
    description = "Resolve every module's test runtime classpath — CI warm-cache priming"
    dependsOn(subprojects.filter { it.name !in aggregatorNames }.map { it.tasks.named("resolveTestRuntime") })
}

// Per-module LINE coverage floors. 80 % default; modules below 80 % in the
// unify_0_2_0 baseline get a ratcheted baseline floor (next lower 5 % step)
// that leaves room to climb toward the 80 % uniform target. Raise an entry
// here once the module's coverage climbs. Override any floor:
// -PcoverageFloorOverride=0.90
// Scope (D-2): Java modules only — `native/` (C++ GoogleTest) is outside the
// reactor; `mdb-demos` is out of scope (demo apps); integration/benchmark
// tagged tests are excluded from the normal run and therefore from the floor.
// History: doc/plans/coverage/WIP_COVERAGE.md.
val coverageFloors: Map<String, Double> = mapOf(
    "mdb-api" to 0.50,                        // baseline 50.00 %
    "mdb-compression" to 0.75,                // baseline 77.36 %
    "mdb-core" to 0.90,                        // 29.01 % → 96.9 % (validator / schema store / rank-prefix suite)
    "mdb-distributed/core" to 0.20,           // baseline 22.51 % (server tests are tag-gated)
    "mdb-server-java" to 0.55,                // baseline 56.78 %
    "mdb-shmem" to 0.70,                       // baseline 70.18 %
    "mdb-stat/core" to 0.45,                   // baseline 47.11 %
    "mdb-tx" to 0.40,                          // baseline 43.12 %
    "sql/core" to 0.55,                        // baseline 55.13 %
    "sql/server" to 0.05                       // baseline 8.11 %
)
// Aggregate floor ratcheted at the baseline (52.64 % over the 11 in-scope
// modules); raised to 0.55 once the mdb-core climb lifted the aggregate to
// 58.5 %; raise toward 0.80 as module floors climb (D-7 analogue).
val coverageAggregateFloor = 0.55
val coverageFloorOverride = findProperty("coverageFloorOverride")?.toString()?.toDoubleOrNull()

tasks.register("jacocoCoverageGate") {
    group = "verification"
    description = "Fail if any module's line coverage is below its per-module floor"
    if (enableCoverage) {
        dependsOn(subprojects.filter { it.name !in aggregatorNames }.map { it.tasks.named("jacocoTestReport") })
    }
    doLast {
        val lineCounter = Regex("<counter type=\"LINE\" missed=\"(\\d+)\" covered=\"(\\d+)\"")
        var totalM = 0L
        var totalC = 0L
        var analyzed = 0
        val failures = mutableListOf<String>()
        // Out of scope: mdb-demos (demo apps, excluded from instrumentation).
        // Tag-gated-only modules: every test is @Tag("integration")/
        // @Tag("benchmark") or @EnabledIfSystemProperty-gated, so none runs in
        // the normal (CI) run — a floor here would depend on a gated run
        // (working rule 6). Skip the floor in the normal run; measure them in
        // the gated run (doc/plans/coverage/WIP_COVERAGE.md).
        val outOfScope = setOf("mdb-demos")
        val tagGatedOnly = setOf("mdb-ipc", "mdb-jni", "mdb-distributed/server")
        val missing = mutableListOf<String>()
        logger.lifecycle("Per-module line coverage (floors; 80 % default, baseline floors in coverageFloors):")
        subprojects.filter { it.name !in aggregatorNames }.sortedBy { it.path }.forEach { p ->
            if (p.name in outOfScope) return@forEach
            val relDirEarly = rootProject.projectDir.toPath().relativize(p.projectDir.toPath()).toString().replace('\\', '/')
            if (relDirEarly in tagGatedOnly) {
                logger.lifecycle("${p.path.padEnd(40)}  SKIPPED — tag-gated tests only (measured in the gated run)")
                return@forEach
            }
            val xml = p.layout.buildDirectory.file("reports/jacoco/test/jacocoTestReport.xml").get().asFile
            if (!xml.exists()) {
                // No in-module tests at all (contract-only module: no exec file,
                // no test results) — skip like a 0/0 module. A missing report
                // WITH test results means the exec wiring broke — hard-fail.
                val resultsDir = p.layout.buildDirectory.file("test-results/test").get().asFile
                val anyResults = resultsDir.listFiles()?.any { f -> f.name.startsWith("TEST-") } ?: false
                if (!anyResults) {
                    logger.lifecycle("${p.path.padEnd(40)}  SKIPPED — no in-module tests (contract-only module)")
                    return@forEach
                }
                missing.add(p.path)
                logger.lifecycle("${p.path.padEnd(40)}  NO REPORT — exec data missing")
                return@forEach
            }
            // the LAST LINE counter in the document is the root (module total)
            var root: MatchResult? = null
            for (m in lineCounter.findAll(xml.readText())) root = m
            if (root == null) return@forEach
            val missed = root.groupValues[1].toLong()
            val covered = root.groupValues[2].toLong()
            if (missed + covered == 0L) return@forEach
            val rate = covered.toDouble() / (missed + covered)
            val floor = coverageFloorOverride ?: (coverageFloors[relDirEarly] ?: 0.80)
            totalM += missed
            totalC += covered
            analyzed++
            val ok = rate + 1e-9 >= floor
            if (!ok) failures.add("${p.path} (${String.format("%.1f", rate * 100)} % < floor ${String.format("%.0f", floor * 100)} %)")
            logger.lifecycle("${p.path.padEnd(40)}  ${String.format("%6.1f", rate * 100)} %   floor ${String.format("%3.0f", floor * 100)} %   ${if (ok) "ok" else "BELOW"}")
        }
        val inScope = subprojects.filter { p ->
            p.name !in aggregatorNames && p.name !in outOfScope &&
            rootProject.projectDir.toPath().relativize(p.projectDir.toPath()).toString().replace('\\', '/') !in tagGatedOnly
        }.size
        val aggRate = if (totalM + totalC > 0) totalC.toDouble() / (totalM + totalC) else 0.0
        val aggFloor = coverageFloorOverride ?: coverageAggregateFloor
        logger.lifecycle("${"AGGREGATE (${analyzed} of $inScope modules)".padEnd(40)}  ${String.format("%6.1f", aggRate * 100)} %   floor ${String.format("%3.0f", aggFloor * 100)} %   ${if (aggRate + 1e-9 >= aggFloor) "ok" else "BELOW"}")
        if (analyzed == 0) throw GradleException("coverage-gate: no module reports found — run with -PenableCoverage=true and exec files in place")
        if (missing.isNotEmpty()) {
            throw GradleException("coverage-gate: exec data missing for ${missing.size} module(s): " + missing.joinToString(", "))
        }
        if (failures.isNotEmpty() || aggRate + 1e-9 < aggFloor) {
            throw GradleException("coverage gate failed: " + failures.joinToString("; ") + if (aggRate + 1e-9 < aggFloor) " aggregate ${String.format("%.1f", aggRate * 100)} % < ${String.format("%.0f", aggFloor * 100)} %" else "")
        }
        logger.lifecycle("coverage-gate: PASS")
    }
}

// ── Maven Publish — for publishing to local repo or GitHub Packages ──
val aggregatorNamesPub = setOf("mdb-distributed", "mdb-sql", "mdb-stat")

// Non-published modules: built and tested in the reactor, but never deployed
// to GitHub Packages. mdb-demos = usage examples (demo scope).
val nonPublishedProjects = setOf("mdb-demos")

subprojects.forEach { subproject ->
    if (subproject.name in nonPublishedProjects) return@forEach
    subproject.plugins.apply("maven-publish")
    
    subproject.configure<PublishingExtension> {
        publications.create("maven", MavenPublication::class.java) {
            // For aggregator (pom-style) projects, publish as POM
            if (subproject.name in aggregatorNames) {
                pom {
                    packaging = "pom"
                }
            } else {
                from(subproject.components.getByName("java"))
            }
            
            groupId = subproject.group.toString()
            artifactId = subproject.name
            version = subproject.version.toString()
            
            pom {
                name.set(subproject.name)
                description.set(subproject.description ?: "MDB ${subproject.name} module")
                url.set("https://github.com/000ssg/MDB")
                
                licenses {
                    license {
                        name.set("MIT")
                        url.set("https://opensource.org/licenses/MIT")
                    }
                }
                developers {
                    developer {
                        id.set("000ssg")
                        name.set("Sergey Sidorov")
                    }
                }
                scm {
                    connection.set("scm:git:git@github.com:000ssg/MDB.git")
                    developerConnection.set("scm:git:git@github.com:000ssg/MDB.git")
                    url.set("https://github.com/000ssg/MDB")
                }
            }
        }
        
        repositories {
            maven {
                name = "GitHubPackages"
                url = uri("https://maven.pkg.github.com/000ssg/MDB")
                credentials {
                    username = project.findProperty("gpr.user") as String? ?: System.getenv("GITHUB_ACTOR") ?: "000ssg"
                    password = project.findProperty("gpr.key") as String? ?: System.getenv("PACKAGE_PAT") ?: System.getenv("GITHUB_TOKEN")
                }
            }
        }
    }
}
