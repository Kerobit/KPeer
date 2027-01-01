import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.vanniktech.mavenPublish)
}

group = "dev.kerobit"
version = "1.0.0"

base {
    archivesName.set("kpeer")
}

val jsModuleName = "kpeer"
val appleFrameworkName = "KerobitKPeer"

kotlin {
    applyDefaultHierarchyTemplate()

    jvm()
    android {
        namespace = "dev.kerobit.kpeer"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()

        withJava()
        withHostTestBuilder {}.configure {}
        withDeviceTestBuilder {
            sourceSetTreeName = "test"
        }

        compilerOptions {
            jvmTarget.set(
                JvmTarget.JVM_11
            )
        }
    }
    val iosTargets = listOf(
        iosX64(),
        iosArm64(),
        iosSimulatorArm64()
    )
    val macosArm64 = macosArm64()
    linuxX64()
    mingwX64()

    val xcf = XCFramework(appleFrameworkName)

    js(IR) {
        outputModuleName.set(jsModuleName)
        browser {
            commonWebpackConfig {
                outputFileName = "$jsModuleName.js"
                output?.libraryTarget = "umd"
                output?.library = jsModuleName
            }
        }
        binaries.executable()
    }

    // WebRTC for the Apple targets. Kotlin consumers of KPeer get it transitively.
    swiftPMDependencies {
        iosMinimumDeploymentTarget.set("17.0")
        macosMinimumDeploymentTarget.set("12.0")
        swiftPackage(
            url = url("https://github.com/webrtc-sdk/Specs.git"),
            version = exact("150.7871.10"),
            products = listOf(product("WebRTC")),
        )
    }

    (iosTargets + listOf(macosArm64)).forEach { target ->
        target.binaries.framework {
            baseName = appleFrameworkName
            isStatic = true
            xcf.add(this)
        }
    }

    targets.all {
        compilations.all {
            compileTaskProvider.configure {
                compilerOptions {
                    freeCompilerArgs.add("-Xexpect-actual-classes")
                }
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
        }

        androidMain.dependencies {
            implementation("io.getstream:stream-webrtc-android:1.3.10")
        }

        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

mavenPublishing {
    publishToMavenCentral()

    coordinates(group.toString(), "kpeer", version.toString())

    pom {
        name = "KPeer"
        description = "KPeer - simple WebRTC data channel peer for Kotlin Multiplatform"
        inceptionYear = "2025"
        licenses {
            license {
                name = "MPL2.0"
            }
        }
        developers {
            developer {
                id = "kerobit"
                name = "Kerobit Team"
            }
        }
    }
}
