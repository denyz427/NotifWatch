plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    // Never change namespace or applicationId: the installed app, its data and its granted
    // notification access belong to "com.example.notifwatch". A new id installs a second app.
    namespace = "com.example.notifwatch"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.example.notifwatch"
        minSdk = 26
        targetSdk = 37
        // Must go up with every build that is installed. Scheme: major * 10000 + minor * 100 + patch.
        versionCode = 20202
        versionName = "2.2.2"
    }

    buildTypes {
        release {
            // R8 stays off. See README "Release build" before enabling.
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.paho.mqttv3)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
