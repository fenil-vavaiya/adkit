plugins {
    alias(libs.plugins.android.application)
}

// Firebase is optional: the demo must run with and without google-services.json.
if (file("google-services.json").exists()) {
    apply(plugin = libs.plugins.google.services.get().pluginId)
}

android {
    namespace = "com.roviora.adkit.demo"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.roviora.adkit.demo"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            // R8 check (Session 4): only AdKit's consumer-rules.pro protects the library; the demo
            // adds no keep rules of its own. Signed with the debug key so it installs locally.
            optimization {
                enable = true
            }
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents {
    // No automated tests in AdKit (CLAUDE.md section 1): drop the default test components.
    beforeVariants { variant ->
        (variant as? com.android.build.api.variant.HasHostTestsBuilder)?.hostTests?.values?.forEach { it.enable = false }
        (variant as? com.android.build.api.variant.HasDeviceTestsBuilder)?.deviceTests?.values?.forEach { it.enable = false }
    }
}

dependencies {
    implementation(project(":adkit"))
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.material)
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.leakcanary)
}
