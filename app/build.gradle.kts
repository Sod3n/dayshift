plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Single source of truth for version: appVersion=major.minor.patch in gradle.properties
val appVersion = project.property("appVersion").toString()
val versionParts = appVersion.split('.').map { it.toInt() }

base {
    archivesName.set("dayshift-$appVersion")
}

val releaseStore: String? = System.getenv("DAYSHIFT_RELEASE_STORE")?.takeIf { it.isNotEmpty() }

android {
    namespace = "app.dayshift"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.dayshift"
        minSdk = 29
        targetSdk = 34
        versionCode = versionParts[0] * 10000 + versionParts[1] * 100 + versionParts[2]
        versionName = appVersion
    }

    signingConfigs {
        create("release") {
            if (releaseStore != null) {
                storeFile = file(releaseStore)
                storePassword = System.getenv("DAYSHIFT_RELEASE_PASSWORD")
                keyAlias = System.getenv("DAYSHIFT_RELEASE_ALIAS")?.takeIf { it.isNotEmpty() } ?: "dayshift"
                keyPassword = System.getenv("DAYSHIFT_RELEASE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (releaseStore != null) {
                signingConfigs.getByName("release")
            } else {
                null
            }
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.json)
    testImplementation(libs.coroutines.test)
}

afterEvaluate {
    tasks.named("assembleRelease") {
        dependsOn("lintRelease")
    }
}
