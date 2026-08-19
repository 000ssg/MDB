// MDB Demos — usage examples and scenario demonstrations
// Excluded from Maven publish lifecycle; for reference only.

val javaRelease = "25"
val slf4jVersion = "2.0.16"

plugins { `java-library` }

group = "ssg"
version = rootProject.version

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.release.set(javaRelease.toInt())
}

tasks.withType<Test> {
    useJUnitPlatform()
}

afterEvaluate {
    plugins.withId("maven-publish") {
        // Remove the maven-publish plugin to exclude demos from publishing
    }
}

dependencies {
    api(project(":mdb-api"))
    api(project(":mdb-core"))
    api(project(":mdb-compression"))
    api(project(":mdb-tx"))
    api(project(":mdb-server-java"))

    implementation("org.slf4j:slf4j-api:$slf4jVersion")
    implementation("org.slf4j:slf4j-simple:$slf4jVersion")
}

tasks.register<JavaExec>("runAllDemos") {
    description = "Run all MDB demos"
    group = "verification"
    mainClass = "ssg.mdb.demo.DemoRunner"
    classpath = sourceSets["main"].runtimeClasspath
}
