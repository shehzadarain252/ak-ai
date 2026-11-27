plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.akai.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.akai.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "1.0.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    // Release signing: the release keystore is NEVER committed. CI creates
    // keystore.properties from GitHub secrets (KEYSTORE_BASE64,
    // KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD) before building; local
    // builds read the same file from the project root. Without
    // keystore.properties the release build is left unsigned.
    // NOTE: the file is read with plain Kotlin stdlib (readLines /
    // associate) — java.util.Properties and java.io.FileInputStream do NOT
    // resolve in this Kotlin DSL script.
    val keystorePropsFile = rootProject.file("keystore.properties")
    val keystoreProps: Map<String, String> = if (keystorePropsFile.exists()) {
        keystorePropsFile.readLines()
            .filter { it.contains("=") }
            .associate { line ->
                val parts = line.split("=", limit = 2)
                parts[0].trim() to parts[1].trim()
            }
    } else {
        emptyMap()
    }

    signingConfigs {
        // Debug signing: a COMMITTED debug keystore, so every CI build is
        // signed with the same debug key and installs as an UPDATE over
        // the previous debug APK. (A debug keystore is not a secret —
        // these are the standard Android debug credentials — and the
        // release keystore is never committed; see above.)
        getByName("debug") {
            storeFile = rootProject.file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            keystoreProps["storeFile"]?.let { storeFile = file(it) }
            keystoreProps["storePassword"]?.let { storePassword = it }
            keystoreProps["keyAlias"]?.let { keyAlias = it }
            keystoreProps["keyPassword"]?.let { keyPassword = it }
        }
    }

    buildTypes {
        release {
            if (keystorePropsFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
            // Minify is OFF for v1.0.0 on purpose: Gson + Retrofit
            // reflection breaks under R8 unless extra keep-rules are
            // added and verified. Turn it on only after a release
            // build has been tested with it enabled.
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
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
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = "2024.09.00"
    implementation(platform("androidx.compose:compose-bom:$composeBom"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.5")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Material Components — provides the Theme.Material3.DayNight.NoActionBar
    // XML theme used as the Activity theme parent in res/values/themes.xml.
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.navigation:navigation-compose:2.7.7")

    // Networking (Retrofit + OkHttp + Gson) — Open-Meteo weather (keyless)
    // and the optional Gemini backend proxy (see backend/).
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-gson:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")

    // DataStore (settings + reminders: language, voice, backend URL,
    // toggles, reminder list).
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
