plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.multiplatform.library)
    `maven-publish`
}

group = providers.gradleProperty("group").getOrElse("com.github.ljwx.JdcrBleCommon")
version = providers.gradleProperty("version").getOrElse("1.0.0-SNAPSHOT")

kotlin {
    jvmToolchain(17)
    android {
        namespace = "com.jdcr.jdcrble.core"
        compileSdk { version = release(37) { minorApiLevel = 1 } }
        minSdk = 24
    }
    jvm()
    iosArm64()
    iosSimulatorArm64()
    sourceSets {
        commonMain.dependencies {
            api(libs.coroutines.core)
            implementation("org.jetbrains.kotlinx:atomicfu:0.32.1")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
        }
    }
}
