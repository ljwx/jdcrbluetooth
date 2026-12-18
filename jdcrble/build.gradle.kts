plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
}

android {
    publishing { singleVariant("release") }
    namespace = "com.jdcr.jdcrble"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        minSdk = 24

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    api(project(":ble-core"))

    api("com.github.ljwx:JdcrDevBase:0.4.5-SNAPSHOT")
    api("com.github.ljwx.jdcrlog:jdcrlog-android:1.3.5-SNAPSHOT")
    api("com.github.ljwx:JdcrPermissions:1.0.1")

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)

}

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"]) //release debug
                // JitPack 会自动填充 groupId 和 version，
                // 但为了本地测试，你可以保留这些：
                groupId = providers.gradleProperty("group").getOrElse("com.github.jdcr")
                artifactId = "bluetooth"
                version = providers.gradleProperty("version").getOrElse("1.0.0-SNAPSHOT")
            }
        }
    }
}
