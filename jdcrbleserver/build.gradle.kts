plugins {
    `maven-publish`
    alias(libs.plugins.android.library)
}

android {
    publishing { singleVariant("release") }
    namespace = "com.jdcr.jdcrbleserver"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        minSdk = 24

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

}

dependencies {
    api(project(":jdcrble"))
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation("androidx.test:runner:1.5.2")
}

afterEvaluate {
    publishing.publications.create<MavenPublication>("release") {
        from(components["release"])
        groupId = providers.gradleProperty("group").getOrElse("com.github.jdcr")
        version = providers.gradleProperty("version").getOrElse("1.0.0-SNAPSHOT")
    }
}
