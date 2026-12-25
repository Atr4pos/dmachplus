import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.gradle.api.artifacts.transform.InputArtifact
import org.gradle.api.artifacts.transform.TransformAction
import org.gradle.api.artifacts.transform.TransformOutputs
import org.gradle.api.artifacts.transform.TransformParameters
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.gradle.api.attributes.Attribute

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.cachefix)
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

hilt {
    enableAggregatingTask = true
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
    arg("room.generateKotlin", "true")
}

fun patchSources(optimized: Boolean) = copySpec {
    from("src/main/pd") {
        include("808_state.pd", "blocksize_in_ms.pd", "linear_pan~.pd", "pan_core~.pd")
    }
    from("src/main/pd") {
        include(
            "dmach.pd",
            "sequencer.pd",
            "perk-bass-synth.pd",
            "dmach-bass-voice.pd",
            "dmach-bass-tables.pd",
            "dmach-bass-output.pd",
            "dmach-stereo-balance~.pd",
            "dmach-adsr.pd",
            "dmach-polyvoice.pd",
            "dmach-resonance.pd",
            "dmach-poly-resonance.pd",
            "dmach-multimode-core~.pd",
            "dmach-pole-coefficients~.pd",
            "dmach-ladder~.pd",
            "dmach-performance.pd",
            "dmach-export-tail.pd",
            "dmach-gain-ramp.pd",
            "dmach-step.pd",
            "dmach-step-gain~.pd",
            "dmach-send.pd",
            "dmach-send-bus.pd",
            "dmach-fx-cut.pd",
            "perk-lowtom.pd",
            "perk-bassdrum.pd",
            "perk-snare.pd",
            "perk-clap.pd",
            "perk-cowbell.pd",
            "perk-hihat.pd"
        )
        if (optimized) exclude("perk-cowbell.pd", "dmach.pd")
    }
}

val packagePureData by tasks.registering(Zip::class) {
    with(patchSources(false))
    destinationDirectory.set(layout.buildDirectory.dir("generated/pureData/res/raw"))
    archiveFileName.set("dmach.zip")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// BassPatchTests reads the unmodified overlays even when the app uses pd57o.
tasks.withType<Test>().configureEach {
    inputs.file(packagePureData.flatMap { it.archiveFile })
}

val legacyPd = providers.gradleProperty("dmachLegacyPd").orNull == "true"
val comparisons = providers.gradleProperty("dmachSourcePd").orNull == "true"
val sourceEngines = if (comparisons) listOf("pd53", "pd56", "pd57", "pd57o") else emptyList()
val limiterCapture = providers.gradleProperty("dmachLimiterCapture").orNull == "true"
require(!limiterCapture || !legacyPd)
val standardVariants = buildList {
    addAll(listOf("debug", "release"))
    if (limiterCapture) add("limiterDebug")
}
val optimizedVariants = buildList {
    if (!legacyPd) addAll(standardVariants)
    if (comparisons) add("pd57oDebug")
}

android {
    namespace = "atrapos.dmach"
    compileSdk = libs.versions.compileSdk.get().toInt()
    ndkVersion = libs.versions.ndk.get()
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    defaultConfig {
        applicationId = "atrapos.dmach"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 30177
        versionName = "0.59.5"
        buildConfigField("boolean", "STARTUP_DIAGNOSTICS", "false")
        buildConfigField("boolean", "EXPORT_DIAGNOSTICS", "false")
        buildConfigField("boolean", "SEQUENCE_DIAGNOSTICS", "false")
        val factorySource = providers.fileContents(layout.projectDirectory.file("src/main/assets/main-presets.json"))
            .asText.get()
        val factoryHash = MessageDigest.getInstance("SHA-256").digest(factorySource.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        buildConfigField("String", "FACTORY_PRESETS_SHA256", "\"$factoryHash\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk.abiFilters.addAll(listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64"))
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_static"
            }
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            val startupDiagnostics = providers.gradleProperty("dmachStartupDiagnostics").orNull == "true"
            buildConfigField("boolean", "STARTUP_DIAGNOSTICS", startupDiagnostics.toString())
            val sequenceDiagnostics = providers.gradleProperty("dmachSequenceDiagnostics").orNull == "true"
            buildConfigField("boolean", "SEQUENCE_DIAGNOSTICS", sequenceDiagnostics.toString())
            val exportDiagnostics = providers.gradleProperty("dmachExportDiagnostics").orNull == "true"
            buildConfigField("boolean", "EXPORT_DIAGNOSTICS", exportDiagnostics.toString())
            versionNameSuffix = when {
                exportDiagnostics -> "-export-diagnostic"
                startupDiagnostics -> "-diagnostic"
                else -> "-debug"
            }
        }
        if (limiterCapture) {
            create("limiterDebug") {
                initWith(getByName("debug"))
                applicationIdSuffix = ".limiter"
                versionNameSuffix = "-limiter-debug"
            }
        }
        for (engine in sourceEngines) {
            create("${engine}Debug") {
                initWith(getByName("debug"))
                applicationIdSuffix = ".$engine"
                versionNameSuffix = "-$engine-debug"
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildTypes.configureEach {
        val stems = name in optimizedVariants && name != "limiterDebug"
        buildConfigField("boolean", "STEM_EXPORT", stems.toString())
    }
    buildFeatures {
        buildConfig = true
        compose = true
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        jniLibs.useLegacyPackaging = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
    sourceSets.getByName("androidTest") {
        assets.srcDir("$projectDir/schemas")
    }
    for (engine in sourceEngines) {
        sourceSets.getByName("${engine}Debug").java.srcDir(
            if (engine == "pd57o") {
                rootProject.file("build/prepared-pd57o/java")
            } else {
                val evaluation = providers.gradleProperty("dmachPdEvaluation").getOrElse("build/pd-evaluation")
                rootProject.file(evaluation).resolve(
                    "control/kortholt-a0f385db55bdb0b7e572e37a08820504d66768be/lib/src/main/java"
                )
            }
        )
    }
    if (!legacyPd) {
        for (variant in standardVariants) {
            sourceSets.getByName(variant).apply {
                java.srcDirs(rootProject.file("build/prepared-pd57o/java"), "src/pd57oDebug/java")
                manifest.srcFile("src/pd57oDebug/AndroidManifest.xml")
            }
        }
        for (tests in listOf("testDebug", "testRelease")) {
            sourceSets.getByName(tests).java.srcDir("src/testPd57oDebug/java")
        }
    }
    lint {
        warningsAsErrors = true
        abortOnError = true
    }
}

val allPdVariants = standardVariants + sourceEngines.map { "${it}Debug" }
for (variant in allPdVariants - optimizedVariants.toSet()) {
    android.sourceSets.getByName(variant).res.srcDir(layout.buildDirectory.dir("generated/pureData/res"))
    tasks.configureEach {
        if (name == "pre${variant.replaceFirstChar { it.uppercase() }}Build") dependsOn(packagePureData)
    }
}

if (optimizedVariants.isNotEmpty()) {
    val packagePd57o by tasks.registering(Zip::class) {
        dependsOn(":pd53:preparePd57o")
        with(patchSources(true))
        from(rootProject.file("build/prepared-pd57o/patches"))
        destinationDirectory.set(layout.buildDirectory.dir("generated/pd57o/res/raw"))
        archiveFileName.set("dmach.zip")
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }
    for (variant in optimizedVariants) {
        android.sourceSets.getByName(variant).res.srcDir(layout.buildDirectory.dir("generated/pd57o/res"))
        tasks.configureEach {
            if (name == "pre${variant.replaceFirstChar { it.uppercase() }}Build") dependsOn(packagePd57o)
        }
    }
}

// Only Kortholt requests this transform; its published dependency graph is retained.
val callbackAllocationFixed = Attribute.of("atrapos.dmach.callbackAllocationFixed", Boolean::class.javaObjectType)

dependencies {
    artifactTypes.maybeCreate("aar").attributes.attribute(callbackAllocationFixed, false)
    registerTransform(KortholtCallbackFix::class) {
        from.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "aar")
            .attribute(callbackAllocationFixed, false)
        to.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "aar")
            .attribute(callbackAllocationFixed, true)
    }
    implementation(platform(libs.coroutines.bom))
    implementation(libs.coroutines.android)
    implementation(libs.coroutines.core)
    implementation(libs.kotlin.collections)
    implementation(libs.kotlin.serialization)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.testmanifest)
    lintChecks(libs.compose.lint)
    ktlintRuleset(libs.ktlint.compose)

    implementation(libs.androidx.activity)
    implementation(libs.androidx.core)
    implementation(libs.androidx.datastore)
    ksp(libs.androidx.hilt.compiler)
    implementation(libs.androidx.hilt.viewmodel)
    implementation(libs.androidx.media)
    implementation(libs.androidx.navigation)

    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.zip4j)

    for (variant in standardVariants + sourceEngines.map { "${it}Debug" }) {
        val configuration = "${variant}Implementation"
        if (legacyPd && variant in standardVariants) {
            add(configuration, libs.dmach.externals)
            add(configuration, libs.kortholt.get().copy()) {
                attributes { attribute(callbackAllocationFixed, true) }
            }
            continue
        }
        add(configuration, project(":pd53"))
        add(configuration, "com.getkeepsafe.relinker:relinker:1.4.5")
        if (variant in standardVariants) continue
        add(configuration, libs.compose.ui.tooling)
        add(configuration, libs.compose.ui.testmanifest)
    }

    implementation(libs.leakcanary.plumber)

    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.truth)

    testImplementation(libs.compose.material.icons.reference)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.runner)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.androidx.test.truth)
    testImplementation(libs.mockito.core)
    testImplementation(libs.mockito.kotlin)
    testImplementation(libs.robolectric)
}

// Offline workaround for Kortholt 3.4.0's new float[0] in renderAudio(). Replace
// only that allocation call with a null pointer, valid for its zero input channels.
// Keep the upstream cache intact and refuse any unreviewed dependency binary.
// Source replacement can supersede this when matching upstream source is available.
abstract class KortholtCallbackFix : TransformAction<TransformParameters.None> {
    @get:InputArtifact
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val inputArtifact: Provider<FileSystemLocation>

    override fun transform(outputs: TransformOutputs) {
        val input = inputArtifact.get().asFile
        check(sha256(input.readBytes()) == "85232bff290158bc0b465c12a176e49d894d7af4a6508db695bdd7b3ce065a3a") {
            "Kortholt callback fix requires the reviewed 3.4.0 AAR; review new binaries before updating pins"
        }
        val fixes = mapOf(
            "arm64-v8a" to Fix(
                "5f055bc0e4ae01637c929849c64717bed58d5e0140a222a039d01acd9dffd5ae",
                0x2d4a0,
                "70820094",
                "e0031faa"
            ),
            "armeabi-v7a" to Fix(
                "3a515ecc3f429aa21c18a54c83e91232da688567e2cc8607b25e9295688a9d3a",
                0x1d748,
                "14f0a2ef",
                "002000bf"
            ),
            "x86" to Fix(
                "bb62cb4e699a500f60fc58eb3b60fbe05f431228a85368d9e5f674ad6ec2230a",
                0x25643,
                "e8582d0200",
                "31c0909090"
            ),
            "x86_64" to Fix(
                "3fe1e94c68c2d0df133e0297f76631abccd312898e64547d2deccde32216a92b",
                0x2b4a0,
                "e8bb040200",
                "31c0909090"
            )
        ).mapKeys { (abi, _) -> "jni/$abi/libkortholt.so" }
        val patched = mutableSetOf<String>()
        ZipFile(input).use { source ->
            ZipOutputStream(outputs.file("kortholt-3.4.0-callback-fixed.aar").outputStream()).use { destination ->
                source.entries().asSequence().forEach { entry ->
                    val bytes = source.getInputStream(entry).use { it.readBytes() }
                    fixes[entry.name]?.let { fix ->
                        check(sha256(bytes) == fix.hash) { "Unexpected Kortholt binary: ${entry.name}" }
                        val before = decodeHex(fix.before)
                        val after = decodeHex(fix.after)
                        check(before.size == after.size)
                        check(bytes.copyOfRange(fix.offset, fix.offset + before.size).contentEquals(before)) {
                            "Unexpected allocation instruction: ${entry.name}"
                        }
                        after.copyInto(bytes, fix.offset)
                        patched.add(entry.name)
                    }
                    destination.putNextEntry(ZipEntry(entry.name).apply { time = 0L })
                    destination.write(bytes)
                    destination.closeEntry()
                }
            }
        }
        check(patched == fixes.keys) { "Missing Kortholt ABI binaries: ${fixes.keys - patched}" }
    }

    private data class Fix(
        val hash: String,
        val offset: Int,
        val before: String,
        val after: String
    )

    private fun decodeHex(value: String): ByteArray = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun sha256(value: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(value)
        .joinToString("") { "%02x".format(it) }
}
