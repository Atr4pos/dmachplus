plugins {
    id("com.android.library")
}

val sources = file("archives")
val comparisons = providers.gradleProperty("dmachSourcePd").orNull == "true"

// Always validate the expanded sources before Gradle or Ninja can reuse them.
val preparePd57o by tasks.registering(Exec::class) {
    val archives = providers.gradleProperty("dmachPdArchives").orNull ?: sources.absolutePath
    workingDir(rootDir)
    commandLine("python", "scripts/prepare-pd57o.py", archives)
}

tasks.configureEach {
    if (name in setOf("prePd57oDebugBuild", "preDebugBuild", "preReleaseBuild", "preLimiterDebugBuild")) {
        dependsOn(preparePd57o)
    }
}

android {
    namespace = "net.simno.kortholt"
    compileSdk = libs.versions.compileSdk.get().toInt()
    ndkVersion = libs.versions.ndk.get()
    sourceSets.getByName("main") {
        manifest.srcFile("AndroidManifest.xml")
    }
    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        ndk.abiFilters.addAll(listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64"))
        externalNativeBuild.cmake {
            cppFlags("-std=c++14")
            arguments("-DANDROID_STL=c++_shared", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
            if (comparisons) {
                val evaluation = providers.gradleProperty("dmachPdEvaluation").getOrElse("build/pd-evaluation")
                arguments("-DDMACH_PD_EVALUATION=${rootProject.file(evaluation).invariantSeparatorsPath}")
            }
            targets += listOf("libpd", "pdnative", "kortholt", "limiter_tilde", "tanh_tilde", "z_tilde")
        }
    }
    buildTypes {
        // Copy the comparison variants before enabling the optimized engine on Debug.
        if (comparisons) {
            create("pd57oDebug") { initWith(getByName("debug")) }
            create("pd53Debug") { initWith(getByName("debug")) }
            for (version in listOf("56", "57")) {
                create("pd${version}Debug") {
                    initWith(getByName("debug"))
                    externalNativeBuild.cmake {
                        arguments("-DDMACH_PD$version=ON")
                    }
                }
            }
        }
        val requestedLimiter = providers.gradleProperty("dmachLimiter").orNull
        val optimized = listOf("debug", "release") + if (comparisons) listOf("pd57oDebug") else emptyList()
        for (variant in optimized) {
            val limiter =
                when (requestedLimiter) {
                    null -> if (variant == "pd57oDebug") "OFF" else "4x-cos36-r70"
                    "true" -> "ON"
                    "4x" -> "4x"
                    "4x-cos36" -> "4x-cos36"
                    "4x-cos36-r70" -> "4x-cos36-r70"
                    "false" -> "OFF"
                    else -> error(
                        "Invalid dmachLimiter '$requestedLimiter'. Expected false, true, 4x, 4x-cos36 or 4x-cos36-r70."
                    )
                }
            getByName(variant).externalNativeBuild.cmake {
                arguments("-DDMACH_PD57=ON", "-DDMACH_PD57_OPT=ON", "-DDMACH_LIMITER=$limiter")
            }
        }
        if (providers.gradleProperty("dmachLimiterCapture").orNull == "true") {
            create("limiterDebug") {
                initWith(getByName("debug"))
                externalNativeBuild.cmake {
                    arguments("-DDMACH_LIMITER_CAPTURE=ON")
                }
            }
        }
    }
    externalNativeBuild.cmake {
        path = file("CMakeLists.txt")
        version = "3.22.1"
    }
}
