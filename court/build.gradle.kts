import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidMultiplatformLibrary)
}

kotlin {
    iosArm64()
    iosSimulatorArm64()

    jvm()

    android {
        namespace = "com.emmanueldebrah.padelbuddy.court"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()

        compilerOptions {
            jvmTarget = JvmTarget.JVM_11
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(projects.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
    }
}

// Prints the camera placement tables for PAD-2 / ADR-002 as Markdown.
// Run: ./gradlew :court:geometryReport
tasks.register<JavaExec>("geometryReport") {
    group = "reporting"
    description = "Prints court visibility and resolution for each camera mount and lens."
    val main = kotlin.jvm().compilations.getByName("main")
    dependsOn(main.compileTaskProvider)
    classpath(main.output.allOutputs, main.runtimeDependencyFiles!!)
    mainClass.set("com.emmanueldebrah.padelbuddy.court.GeometryReportKt")
}
