plugins {
    alias(libs.plugins.spotless) apply false
    alias(libs.plugins.shadow) apply false
    alias(libs.plugins.spotbugs) apply false
    alias(libs.plugins.dependency.check)
}

// RELEASE-PREP 5.1: known CVEs in dependencies. ./gradlew dependencyCheckAggregate
// Needs the NVD database: set NVD_API_KEY (never written to a file), or the first download takes
// hours. Fails on CVSS >= 7. Suppressions with a reason go in config/dependency-check-suppressions.xml.
dependencyCheck {
    failBuildOnCVSS = 7.0f
    formats = listOf("HTML", "SARIF", "JSON")
    scanConfigurations = listOf("runtimeClasspath")
    suppressionFile = "config/dependency-check-suppressions.xml"
    nvd.apiKey = System.getenv("NVD_API_KEY")
    analyzers.assemblyEnabled = false
    analyzers.ossIndex.enabled = false
}

val gjfVersion = libs.versions.google.java.format.get()

// SPEC-UPDATE 2.1: the version comes from the tag. -PappVersion=1.4.2 wins (CI passes the tag
// name), then GITHUB_REF_NAME on a tag build, then `git describe --tags --exact-match`; anything
// else is a dev build, 0.0.0-dev+<commit>, which never updates itself.
fun git(vararg args: String): String? =
    try {
        val p = ProcessBuilder(listOf("git") + args).directory(rootDir).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        if (p.waitFor() == 0 && out.isNotEmpty()) out else null
    } catch (e: Exception) {
        null
    }

val appCommit: String = git("rev-parse", "--short=12", "HEAD") ?: "unknown"
val appVersion: String =
    (findProperty("appVersion") as String?)?.removePrefix("v")
        ?: System.getenv("GITHUB_REF_NAME")
            ?.takeIf { System.getenv("GITHUB_REF_TYPE") == "tag" && it.startsWith("v") }
            ?.removePrefix("v")
        ?: git("describe", "--tags", "--exact-match")?.takeIf { it.startsWith("v") }?.removePrefix("v")
        ?: "0.0.0-dev+$appCommit"
extra["appVersion"] = appVersion
extra["appCommit"] = appCommit

subprojects {
    apply(plugin = "java")
    apply(plugin = "com.diffplug.spotless")

    group = "dev.homelabinv"
    version = appVersion

    repositories { mavenCentral() }

    extensions.configure<JavaPluginExtension> {
        toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
    }

    val catalog = rootProject.extensions.getByType<VersionCatalogsExtension>().named("libs")
    plugins.withId("java-test-fixtures") {
        dependencies {
            "testFixturesCompileOnly"(catalog.findLibrary("spotbugs-annotations").get())
            "testFixturesCompileOnly"(catalog.findLibrary("errorprone-annotations").get())
        }
    }
    dependencies {
        "compileOnly"(catalog.findLibrary("spotbugs-annotations").get())
        "testCompileOnly"(catalog.findLibrary("spotbugs-annotations").get())
        "compileOnly"(catalog.findLibrary("errorprone-annotations").get())
        "testCompileOnly"(catalog.findLibrary("errorprone-annotations").get())
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        // SPEC 16.2: fail the build on warnings for -Xlint:all except serial.
        options.compilerArgs.addAll(listOf("-Xlint:all,-serial", "-Werror"))
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        systemProperty("golden.update", System.getProperty("golden.update") ?: "false")
        testLogging { events("passed", "skipped", "failed"); showStandardStreams = false }
    }

    extensions.configure<com.diffplug.gradle.spotless.SpotlessExtension> {
        java {
            target("src/*/java/**/*.java")
            googleJavaFormat(gjfVersion)
        }
    }

    tasks.withType<Jar>().configureEach {
        manifest { attributes("Implementation-Version" to appVersion) }
    }

    tasks.named("check") { dependsOn("spotlessCheck") }

    // RELEASE-PREP 5.1: SpotBugs + FindSecBugs on main code. Report only for now (ignoreFailures);
    // reports in <module>/build/reports/spotbugs/. Known false positives: config/spotbugs-exclude.xml.
    apply(plugin = "com.github.spotbugs")
    extensions.configure<com.github.spotbugs.snom.SpotBugsExtension> {
        toolVersion.set(catalog.findVersion("spotbugs").get().requiredVersion)
        ignoreFailures.set(true)
        effort.set(com.github.spotbugs.snom.Effort.DEFAULT)
        reportLevel.set(com.github.spotbugs.snom.Confidence.MEDIUM)
        excludeFilter.set(rootProject.file("config/spotbugs-exclude.xml"))
    }
    dependencies { "spotbugsPlugins"(catalog.findLibrary("findsecbugs").get()) }
    tasks.withType<com.github.spotbugs.snom.SpotBugsTask>().configureEach {
        enabled = name == "spotbugsMain"
        reports.create("html") { required.set(true) }
        reports.create("xml") { required.set(true) }
    }
}

// SPEC-UPDATE 2.3/2.5: ./gradlew generateUpdateManifest -PreleaseDir=out
// Hashes every release file in releaseDir and writes update-manifest.json, SHA256SUMS and
// notes.md (the CHANGELOG.md section for this version). Signing happens in CI (openssl).
tasks.register("generateUpdateManifest") {
    group = "distribution"
    description = "Writes update-manifest.json + SHA256SUMS + notes.md for the files in -PreleaseDir."
    doLast {
        val dir = file(findProperty("releaseDir") as String? ?: error("pass -PreleaseDir=<folder>"))
        val ver = appVersion
        require(!ver.startsWith("0.0.0-dev")) { "a release needs a version tag (got $ver)" }
        fun sha(f: File): String {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            f.inputStream().use { i ->
                val b = ByteArray(1 shl 16)
                while (true) {
                    val n = i.read(b)
                    if (n <= 0) break
                    md.update(b, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
        fun esc(s: String) =
            buildString {
                for (c in s) {
                    when {
                        c == '"' -> append("\\\"")
                        c == '\\' -> append("\\\\")
                        c == '\n' -> append("\\n")
                        c == '\r' -> {}
                        c == '\t' -> append("\\t")
                        c < ' ' -> append("\\u%04x".format(c.code))
                        else -> append(c)
                    }
                }
            }
        val desktop = Regex("""homelabinv-desktop-${Regex.escape(ver)}-(linux|windows|macos)-(x64|aarch64)\.(tar\.gz|zip)""")
        val files =
            dir.listFiles()!!.filter { it.isFile && !it.name.startsWith("update-manifest") && it.name != "SHA256SUMS" && it.name != "notes.md" }
                .sortedBy { it.name }
        val assets =
            files.mapNotNull { f ->
                val m = desktop.matchEntire(f.name)
                val (kind, os, arch) =
                    when {
                        m != null -> Triple("desktop_image", m.groupValues[1], m.groupValues[2])
                        f.name == "homelabinv-cli-$ver.jar" -> Triple("cli_jar", "any", "any")
                        f.name.endsWith(".msi") -> Triple("installer", "windows", "x64")
                        f.name.endsWith(".dmg") -> Triple("installer", "macos", "any")
                        f.name.endsWith(".deb") -> Triple("installer", "linux", "x64")
                        f.name.endsWith(".zip") && f.name.startsWith("homelabinv-cli") -> Triple("cli_zip", "any", "any")
                        else -> return@mapNotNull null
                    }
                """    {"name": "${esc(f.name)}", "kind": "$kind", "os": "$os", "arch": "$arch", "size": ${f.length()}, "sha256": "${sha(f)}"}"""
            }
        val schema =
            (fileTree("core/src/main/resources/db/migration").matching { include("V*__*.sql") }.files +
                fileTree("core/src/main/java/db/migration").matching { include("V*__*.java") }.files)
                .maxOf { it.name.removePrefix("V").substringBefore("__").toInt() }
        val minSchema = (findProperty("minSchemaVersion") as String?)?.toInt() ?: schema
        val changelog = rootProject.file("CHANGELOG.md").takeIf { it.exists() }?.readText() ?: ""
        val section =
            Regex("""(?ms)^## \[?v?${Regex.escape(ver)}\]?[^\n]*\n(.*?)(?=^## |\z)""").find(changelog)?.groupValues?.get(1)?.trim()
                ?: "See the release page."
        val pre = ver.contains('-')
        val json =
            """
            |{
            |  "format": 1,
            |  "version": "$ver",
            |  "channel": "${if (pre) "beta" else "stable"}",
            |  "released_at": "${java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)}",
            |  "schema_version": $schema,
            |  "min_schema_version": $minSchema,
            |  "min_update_from": "${findProperty("minUpdateFrom") ?: "0.1.0"}",
            |  "critical": ${findProperty("critical") == "true"},
            |  "agent_auto_update": ${findProperty("agentAutoUpdate") != "false"},
            |  "notes_markdown": "${esc(section)}",
            |  "assets": [
            |${assets.joinToString(",\n")}
            |  ]
            |}
            |""".trimMargin()
        dir.resolve("update-manifest.json").writeText(json)
        dir.resolve("notes.md").writeText(section + "\n")
        dir.resolve("SHA256SUMS").writeText(
            (files + dir.resolve("update-manifest.json")).joinToString("") { "${sha(it)}  ${it.name}\n" }
        )
        println("update-manifest.json: $ver, ${assets.size} assets, schema $schema")
    }
}
