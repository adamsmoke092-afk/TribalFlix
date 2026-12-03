plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.tribalflix.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.tribalflix.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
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

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1,}.txt"
        }
    }
}

dependencies {
    // OkHttp
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Media3 1.3.1
    implementation("androidx.media3:media3-exoplayer:1.3.1")
    // Required for DASH: DefaultMediaSourceFactory resolves the MPD source
    // factory reflectively and throws if this module is absent.
    implementation("androidx.media3:media3-exoplayer-dash:1.3.1")
    implementation("androidx.media3:media3-session:1.3.1")
    implementation("androidx.media3:media3-ui:1.3.1")

    // Lifecycle 2.7.0
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.7.0")
    implementation("androidx.lifecycle:lifecycle-service:2.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")

    // Coroutines 1.8.0
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.0")

    // Coil 2.6.0
    implementation("io.coil-kt:coil-compose:2.6.0")

    // Compose BOM pins every Compose artifact below
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.core:core-ktx:1.13.1")

    // Room
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // Unit tests
    testImplementation("junit:junit:4.13.2")
    // Test-only: lets the download lifecycle tests drive coroutines with a
    // controlled scheduler. Matches the coroutines version above.
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.0")
    // Test-only: Android's org.json is a platform stub that throws
    // "not mocked" in a JVM unit test, so the parser and resolver tests
    // need a real implementation on the test classpath. The app's runtime
    // org.json is unchanged — it still comes from the platform.
    testImplementation("org.json:json:20240303")
}

// Room exports the schema JSON here so a migration can be checked against
// the schema it was written for. The directory must exist for the export to
// land in it.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
