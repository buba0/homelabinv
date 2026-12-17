plugins {
    application
    alias(libs.plugins.shadow)
}

dependencies {
    implementation(project(":core"))
    implementation(libs.picocli)
    runtimeOnly(libs.logback.classic)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    testImplementation(libs.assertj)
    testImplementation(libs.testcontainers.junit)
    testImplementation(libs.testcontainers.mysql)
    testImplementation(libs.password4j)
    testImplementation(testFixtures(project(":core")))
}

application {
    mainClass.set("dev.homelabinv.cli.Inv")
    applicationName = "inv"
}

tasks.shadowJar {
    archiveBaseName.set("homelabinv-cli")
    archiveClassifier.set("")
    archiveVersion.set("")
    mergeServiceFiles()
}
