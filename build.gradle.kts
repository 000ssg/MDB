import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication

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
            // Exclude integration tests (multi-process cluster tests) from CI.
            // They are flaky on shared runners and require native resources.
            excludeTags("integration")
        }
        // ── Disable parallel test execution within each module.
        //    Tests use shared native resources and IPC channels not safe for parallel execution.
        maxParallelForks = 1
        dependsOn(tasks.named("jar"))
        // Allow MappedBufferCleaner to invoke DirectByteBuffer.cleaner() via reflection.
        // Required on Java 17+ where java.base/java.nio is not open to unnamed modules.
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
