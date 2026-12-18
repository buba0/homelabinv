plugins {
    application
    alias(libs.plugins.shadow)
}

dependencies {
    implementation(project(":core"))
    implementation(libs.miglayout.swing)
    implementation(libs.java.diff.utils)
    implementation(libs.jfreechart)
    runtimeOnly(libs.logback.classic)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    testImplementation(libs.assertj)
    testImplementation(libs.assertj.swing)
    constraints {
        testImplementation(libs.junit4) { because("assertj-swing brings 4.12: CVE-2020-15250") }
    }
    testImplementation(testFixtures(project(":core")))
    testRuntimeOnly(libs.logback.classic)
}

// Help → What's New reads the bundled changelog (SPEC-MENUS 3.10)
tasks.processResources {
    from(rootProject.file("CHANGELOG.md"))
}

tasks.test {
    // the GUI smoke test needs a display (Xvfb in CI); it is skipped when headless
    environment("DISPLAY", System.getenv("DISPLAY") ?: "")
    // FIXES F-18b screenshot tour (ScreenshotTour): -Dhlinv.shots=before|after -Dhlinv.theme=dark -Dhlinv.fontSize=11|20
    for (p in listOf("hlinv.shots", "hlinv.theme", "hlinv.fontSize", "hlinv.shotsDir", "hlinv.size", "hlinv.grow", "hlinv.tips")) {
        System.getProperty(p)?.let { systemProperty(p, it) }
    }
    outputs.upToDateWhen { System.getProperty("hlinv.shots") == null }
    jvmArgs("--add-opens", "java.desktop/java.awt=ALL-UNNAMED", "--add-opens", "java.base/java.util=ALL-UNNAMED")
    systemProperty("hlinv.noExit", "true")
    // Fill mode's GUI test leaves Nimbus List styles cached in a way that makes DialogFitTest's
    // dark-theme check see stale selected-text colours (only in a shared JVM; the app's own
    // startup and live theme switch are fine). It runs in its own JVM: guiIsolatedTest.
    filter { excludeTestsMatching("*FillModePanelGuiTest") }
    finalizedBy("guiIsolatedTest")
}

val guiIsolatedTest by tasks.registering(Test::class) {
    description = "GUI tests that must not share a JVM with the others."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    environment("DISPLAY", System.getenv("DISPLAY") ?: "")
    jvmArgs("--add-opens", "java.desktop/java.awt=ALL-UNNAMED", "--add-opens", "java.base/java.util=ALL-UNNAMED")
    systemProperty("hlinv.noExit", "true")
    filter { includeTestsMatching("*FillModePanelGuiTest") }
}
tasks.check { dependsOn(guiIsolatedTest) }

application {
    mainClass.set("dev.homelabinv.desktop.App")
    applicationName = "homelabinv"
}

tasks.shadowJar {
    archiveBaseName.set("homelabinv-desktop")
    archiveClassifier.set("")
    archiveVersion.set("")
    mergeServiceFiles()
}

// SPEC 15.2: native installer with a jlink-trimmed runtime. jpackage can't cross-build, so this
// makes the installer for the OS it runs on: ./gradlew :desktop:jpackage [-PinstallerType=deb|rpm|msi|dmg]
val jlinkModules =
    listOf(
        "java.desktop", "java.sql", "java.naming", "java.net.http", "java.logging",
        "java.management", "java.security.sasl", "jdk.jfr", "jdk.charsets",
        "jdk.crypto.ec", "jdk.unsupported", "jdk.localedata",
    )

val jpackageInput = layout.buildDirectory.dir("jpackage/input")
val jpackageOut = layout.buildDirectory.dir("jpackage/out")

val jpackagePrepare by tasks.registering(Sync::class) {
    from(tasks.shadowJar)
    into(jpackageInput)
}

tasks.register<Exec>("jpackage") {
    group = "distribution"
    description = "Builds the native installer (deb/rpm on Linux, msi on Windows, dmg on macOS)."
    dependsOn(jpackagePrepare, "generateIcons")
    val os = System.getProperty("os.name").lowercase()
    val type =
        (findProperty("installerType") as String?)
            ?: when {
                os.contains("win") -> "msi"
                os.contains("mac") -> "dmg"
                else -> "deb"
            }
    val appVersion = project.version.toString().substringBefore('-')
    inputs.files(jpackagePrepare)
    outputs.dir(jpackageOut)
    doFirst { delete(jpackageOut) }
    val args =
        mutableListOf(
            "--type", type,
            "--name", "homelabinv",
            "--app-version", appVersion,
            "--vendor", "HomelabInv",
            "--description", "Homelab inventory (desktop app)",
            "--input", jpackageInput.get().asFile.path,
            "--main-jar", "homelabinv-desktop.jar",
            "--main-class", "dev.homelabinv.desktop.App",
            "--dest", jpackageOut.get().asFile.path,
            "--add-modules", jlinkModules.joinToString(","),
            "--jlink-options", "--strip-debug --no-header-files --no-man-pages --compress=zip-6",
            "--java-options", "-Xmx512m",
            "--java-options", "-Dfile.encoding=UTF-8",
            // SPEC-MENUS 4.1 (main() sets them too)
            "--java-options", "-Dapple.laf.useScreenMenuBar=true",
            "--java-options", "-Dapple.awt.application.name=HomelabInv",
        )
    when (type) {
        "deb", "rpm" ->
            args += listOf(
                "--install-dir", "/opt",
                "--linux-shortcut",
                "--linux-menu-group", "Utility",
                "--linux-app-category", "utils",
                "--linux-package-name", "homelabinv",
                "--linux-deb-maintainer", "homelabinv@localhost",
            )
        "msi" ->
            args += listOf(
                "--win-menu", "--win-menu-group", "HomelabInv",
                "--win-per-user-install", "--win-dir-chooser", "--win-shortcut",
                "--win-upgrade-uuid", "6b1f6a52-3c8e-4a7b-9d55-0c3f4c2b9e11",
            )
        "dmg" -> args += listOf("--mac-package-name", "HomelabInv")
    }
    // FIXES F-19: the app icon for the installer, its shortcuts and the Start Menu
    val icons = layout.buildDirectory.dir("icons").get().asFile
    args += listOf(
        "--icon",
        when {
            os.contains("win") -> icons.resolve("homelabinv.ico").path
            os.contains("mac") -> icons.resolve("homelabinv.icns").path
            else -> icons.resolve("png/homelabinv-512.png").path
        },
    )
    commandLine(listOf("jpackage") + args)
}

// SPEC-UPDATE 2.2/4.2: the self-updating install is the jpackage app-image, packed as
// homelabinv-desktop-<version>-<os>-<arch>.tar.gz (Linux) or .zip (Windows, macOS) with the app
// folder named app/ (HomelabInv.app/ on macOS) and the install script next to it.
val hostOs =
    System.getProperty("os.name").lowercase().let {
        when {
            it.contains("win") -> "windows"
            it.contains("mac") -> "macos"
            else -> "linux"
        }
    }
val hostArch =
    when (System.getProperty("os.arch").lowercase()) {
        "amd64", "x86_64", "x64" -> "x64"
        "aarch64", "arm64" -> "aarch64"
        else -> System.getProperty("os.arch").lowercase()
    }
val imageOut = layout.buildDirectory.dir("jpackage/image")

// FIXES F-19: the app icon set (PNGs 16–1024, .ico, .icns) rendered by AppIcon, the same artwork as
// packaging/icons/homelabinv.svg; jpackage gets the format of the host OS
val iconsDir = layout.buildDirectory.dir("icons")
val generateIcons by tasks.registering(JavaExec::class) {
    group = "build"
    description = "Renders the app icon set into build/icons."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("dev.homelabinv.desktop.ui.AppIcon")
    jvmArgs("-Djava.awt.headless=true")
    args(iconsDir.get().asFile.path)
    inputs.files(sourceSets.main.get().output)
    inputs.file(rootProject.file("packaging/icons/homelabinv.svg"))
    outputs.dir(iconsDir)
}
tasks.assemble { dependsOn(generateIcons) }

fun hostIcon(): String {
    val d = iconsDir.get().asFile
    return when {
        System.getProperty("os.name").lowercase().contains("win") -> d.resolve("homelabinv.ico").path
        System.getProperty("os.name").lowercase().contains("mac") -> d.resolve("homelabinv.icns").path
        else -> d.resolve("png/homelabinv-512.png").path
    }
}
val appVersionNumeric = project.version.toString().substringBefore('-').substringBefore('+')

val appImage by tasks.registering(Exec::class) {
    group = "distribution"
    description = "jpackage app-image named HomelabInv (the self-updating desktop app)."
    dependsOn(jpackagePrepare, generateIcons)
    inputs.files(jpackagePrepare)
    outputs.dir(imageOut)
    doFirst { delete(imageOut) }
    commandLine(
        "jpackage", "--type", "app-image", "--name", "HomelabInv", "--icon", hostIcon(),
        "--app-version", appVersionNumeric, "--vendor", "HomelabInv",
        "--input", jpackageInput.get().asFile.path,
        "--main-jar", "homelabinv-desktop.jar",
        "--main-class", "dev.homelabinv.desktop.App",
        "--dest", imageOut.get().asFile.path,
        "--add-modules", jlinkModules.joinToString(","),
        "--jlink-options", "--strip-debug --no-header-files --no-man-pages --compress=zip-6",
        "--java-options", "-Xmx512m", "--java-options", "-Dfile.encoding=UTF-8",
        "--java-options", "-Dapple.laf.useScreenMenuBar=true",
        "--java-options", "-Dapple.awt.application.name=HomelabInv",
    )
}

val archiveBase = "homelabinv-desktop-${project.version}-$hostOs-$hostArch"
val desktopArchiveDir = layout.buildDirectory.dir("dist")

val appImageTar by tasks.registering(Tar::class) {
    group = "distribution"
    description = "Linux app-image as tar.gz (keeps file modes)."
    dependsOn(appImage)
    archiveFileName.set("$archiveBase.tar.gz")
    destinationDirectory.set(desktopArchiveDir)
    compression = Compression.GZIP
    from(imageOut.map { it.dir("HomelabInv") }) { into("app") }
    from(iconsDir.map { it.dir("png") }) { into("icons") }
    from(rootProject.file("packaging/desktop/install.sh"))
}

val appImageZip by tasks.registering(Zip::class) {
    group = "distribution"
    description = "Windows/macOS app-image as zip."
    dependsOn(appImage)
    archiveFileName.set("$archiveBase.zip")
    destinationDirectory.set(desktopArchiveDir)
    if (hostOs == "macos") {
        from(imageOut) { include("HomelabInv.app/**") }
        from(rootProject.file("packaging/desktop/install-macos.sh"))
    } else {
        from(imageOut.map { it.dir("HomelabInv") }) { into("app") }
        from(rootProject.file("packaging/desktop/install.ps1"))
    }
}

tasks.register("desktopArchive") {
    group = "distribution"
    description = "The self-updating desktop archive for this OS (tar.gz on Linux, zip elsewhere)."
    dependsOn(if (hostOs == "linux") appImageTar else appImageZip)
}
