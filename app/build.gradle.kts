plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.aurora.mobile"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.aurora.mobile"
        minSdk = 26
        // targetSdk 28 intentionally: Android 10+ blocks execve() of files in
        // app data dirs for apps targeting 29+. The proot rootfs needs to
        // execute binaries inside filesDir (same approach as Termux).
        targetSdk = 28
        versionCode = 1
        versionName = (System.getenv("APP_VERSION") ?: "1.0.0")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Sign release with the debug key so sideload works out of the box.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.8"
    }
    packaging {
        resources.excludes += "META-INF/*"
    }
    lint {
        // targetSdk 28 (intentional, see defaultConfig) trips release lint
        // vital checks; sideload distribution doesn't need them.
        checkReleaseBuilds = false
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.02.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("org.apache.commons:commons-compress:1.26.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
