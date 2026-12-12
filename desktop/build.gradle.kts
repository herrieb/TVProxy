import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.1.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.0"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.1.0"
    id("org.jetbrains.compose") version "1.7.3"
}

group = "uk.berrie.tv"
version = "2026.12.44"
val appVersion = version.toString()

kotlin { jvmToolchain(17) }

// The App API client, models and channel grouping are shared with the Android app.
val sharedSources = layout.buildDirectory.dir("shared")
val syncShared by tasks.registering(Sync::class) {
    from("../android/app/src/main/java") {
        include("uk/berrie/tv/data/Models.kt", "uk/berrie/tv/data/Channels.kt", "uk/berrie/tv/data/Api.kt", "uk/berrie/tv/data/TvLogic.kt",
                "uk/berrie/tv/data/I18n.kt", "uk/berrie/tv/data/I18nRows.kt", "uk/berrie/tv/data/Family.kt", "uk/berrie/tv/data/Assistant.kt", "uk/berrie/tv/data/Picks.kt", "uk/berrie/tv/data/Rate.kt", "uk/berrie/tv/data/Sport.kt", "uk/berrie/tv/data/Remote.kt", "uk/berrie/tv/data/Review.kt",
                "uk/berrie/tv/data/LiveMatch.kt", "uk/berrie/tv/data/Split.kt", "uk/berrie/tv/data/Themes.kt", "uk/berrie/tv/data/ServerWatch.kt", "uk/berrie/tv/data/Sources.kt",
                "uk/berrie/tv/ui/common/Format.kt", "uk/berrie/tv/ui/common/SplitUi.kt", "uk/berrie/tv/ui/common/SourceUi.kt")
    }
    into(sharedSources)
}
sourceSets.main { kotlin.srcDir(sharedSources) }
tasks.named("compileKotlin") { dependsOn(syncShared) }

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    implementation("net.java.dev.jna:jna-platform:5.15.0")
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }

// Writes the version into the app (shown in Settings, used by the updater).
val versionFile by tasks.registering {
    val out = layout.buildDirectory.file("generated/version/tvproxy-version.txt")
    outputs.file(out)
    doLast { out.get().asFile.apply { parentFile.mkdirs(); writeText(appVersion) } }
}
sourceSets.main { resources.srcDir(layout.buildDirectory.dir("generated/version")) }
tasks.named("processResources") { dependsOn(versionFile) }

compose.desktop {
    application {
        mainClass = "uk.berrie.tv.desktop.MainKt"
        jvmArgs += listOf("-Xmx768m", "-Dsun.java2d.uiScale.enabled=true")
        nativeDistributions {
            targetFormats(TargetFormat.Deb)
            packageName = "tvproxy"
            packageVersion = appVersion
            description = "Berrie TV: live TV, guide and recordings"
            vendor = "Berrie TV"
            modules("java.instrument", "java.management", "java.naming", "java.net.http", "java.prefs", "java.sql",
                    "jdk.crypto.ec", "jdk.unsupported", "jdk.accessibility")
            linux {
                packageName = "tvproxy"
                debMaintainer = "tvproxy@berrie.uk"
                menuGroup = "AudioVideo;Video;Player;TV"
                appCategory = "video"
                iconFile.set(project.file("packaging/icon.png"))
                shortcut = true
            }
        }
    }
}

// --- Windows: a jar with the Windows parts of Compose, built on Linux -----------------------
val windowsRuntime by configurations.creating {
    extendsFrom(configurations.implementation.get(), configurations.runtimeOnly.get())
    isCanBeResolved = true
    isCanBeConsumed = false
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
    }
    exclude(group = "org.jetbrains.skiko", module = "skiko-awt-runtime-linux-x64")
}
dependencies { windowsRuntime(compose.desktop.windows_x64) }

val windowsJar by tasks.registering(Jar::class) {
    archiveFileName.set("TVProxy.jar")
    destinationDirectory.set(layout.buildDirectory.dir("windows"))
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest { attributes("Main-Class" to "uk.berrie.tv.desktop.MainKt") }
    from(sourceSets.main.get().output)
    dependsOn(windowsRuntime)
    from({ windowsRuntime.filter { it.name.endsWith(".jar") }.map { zipTree(it) } }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/*.EC", "META-INF/versions/9/module-info.class", "module-info.class")
    }
}
