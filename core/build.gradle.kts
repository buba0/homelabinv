import java.time.Instant

plugins {
    `java-library`
    `java-test-fixtures`
}

dependencies {
    api(libs.mysql.connector)
    api(libs.hikari)
    api(libs.jdbi.core)
    api(libs.jdbi.sqlobject)
    api(libs.flyway.core)
    implementation(libs.flyway.mysql)
    api(libs.jackson.databind)
    api(libs.jackson.jsr310)
    implementation(libs.jackson.toml)
    api(libs.uuid.creator)
    api(libs.password4j)
    api(libs.slf4j.api)
    api(libs.zxing.core)
    implementation(libs.pebble)
    api(libs.hid4java)
    api(libs.pdfbox)
    implementation(libs.json.schema)
    api(libs.jakarta.mail.api)
    implementation(libs.commonmark)
    implementation(libs.commonmark.tables)
    implementation(libs.commonmark.tasks)
    implementation(libs.thumbnailator)
    runtimeOnly(libs.angus.mail)
    api(libs.semver4j)
    implementation(libs.commons.compress)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    testImplementation(libs.assertj)
    testImplementation(libs.testcontainers.junit)
    testImplementation(libs.testcontainers.mysql)
    testImplementation(libs.greenmail)
    testRuntimeOnly(libs.logback.classic)

    testFixturesApi(libs.testcontainers.mysql)
    testFixturesApi(libs.testcontainers.junit)
    testFixturesApi(libs.assertj)

    // RELEASE-PREP 5.2: floors for vulnerable transitive versions (see CHANGELOG 1.2.0)
    constraints {
        api(libs.jackson3.core) { because("Flyway brings 3.1.4: GHSA-7hhh-6rmp-j9qf, GHSA-p6pp-m3f8-5c89") }
        api(libs.jackson3.databind) { because("Flyway brings 3.1.4: GHSA-cxp5-3px4-pw24, GHSA-wv8q-qhhj-9h54, GHSA-q4xh-88c3-wmh7") }
        api(libs.commons.lang3) { because("commons-compress brings 3.16.0: CVE-2025-48924") }
    }
}

// SPEC-UPDATE 2.1/6.1: version.properties (version, commit, built_at, schema_version,
// min_schema_version) read by AppVersion. schema_version = the highest V<n>__ migration.
val versionDir = layout.buildDirectory.dir("generated/version")
val writeVersionProperties by tasks.registering {
    // SQL and Java (src/main/java/db/migration) Flyway migrations both count
    val migrations =
        fileTree("src/main/resources/db/migration") { include("V*__*.sql") } +
            fileTree("src/main/java/db/migration") { include("V*__*.java") }
    val ver = rootProject.extra["appVersion"] as String
    val commit = rootProject.extra["appCommit"] as String
    val minSchema = (findProperty("minSchemaVersion") as String?)
    val builtAt = if (System.getenv("CI") != null) Instant.now().toString() else "dev"
    inputs.files(migrations)
    inputs.property("version", ver)
    inputs.property("commit", commit)
    inputs.property("builtAt", builtAt)
    inputs.property("minSchema", minSchema ?: "")
    outputs.dir(versionDir)
    doLast {
        val schema =
            migrations.files.maxOf { it.name.removePrefix("V").substringBefore("__").toInt() }
        val f = versionDir.get().file("version.properties").asFile
        f.parentFile.mkdirs()
        f.writeText(
            "version=$ver\ncommit=$commit\nbuilt_at=$builtAt\n" +
                "schema_version=$schema\nmin_schema_version=${minSchema ?: schema}\n"
        )
    }
}
sourceSets.main { resources.srcDir(writeVersionProperties) }
