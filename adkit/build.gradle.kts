plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
}

// JitPack exports the git tag as VERSION; local builds publish the current release version.
val adkitVersion: String = providers.environmentVariable("VERSION").orElse("1.0.0").get()
group = "com.github.fenil-vavaiya"
version = adkitVersion

android {
    namespace = "com.roviora.adkit"
    compileSdk {
        version = release(37)
    }
    resourcePrefix = "adkit_"

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        targetSdk = 37
    }
    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

kotlin {
    explicitApi()
}

androidComponents {
    // No automated tests in AdKit (CLAUDE.md section 1): drop the default test components.
    beforeVariants { variant ->
        (variant as? com.android.build.api.variant.HasHostTestsBuilder)?.hostTests?.values?.forEach { it.enable = false }
        (variant as? com.android.build.api.variant.HasDeviceTestsBuilder)?.deviceTests?.values?.forEach { it.enable = false }
    }
}

// Google's Next-Gen mediation guide: the legacy GMA SDK must never be on the classpath.
// Declared on the adapter dependency itself so the exclusion is published in the POM/.module
// and every host app inherits it.
fun ExternalModuleDependency.excludeLegacyGma() {
    exclude(group = "com.google.android.gms", module = "play-services-ads")
    exclude(group = "com.google.android.gms", module = "play-services-ads-lite")
}

configurations.configureEach {
    exclude(group = "com.google.android.gms", module = "play-services-ads")
    exclude(group = "com.google.android.gms", module = "play-services-ads-lite")
}

dependencies {
    implementation(libs.gma.nextgen) { excludeLegacyGma() }
    implementation(libs.gma.mediation.meta) { excludeLegacyGma() }

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.config)
    implementation(libs.firebase.analytics)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.lifecycle.process)
    api(libs.androidx.lifecycle.runtime.ktx) // LifecycleOwner in the public API
    api(libs.kotlinx.coroutines.android) // Flow / StateFlow in the public API
}

publishing {
    publications {
        register<MavenPublication>("release") {
            groupId = "com.github.fenil-vavaiya"
            artifactId = "adkit"
            version = adkitVersion
            afterEvaluate {
                from(components["release"])
            }
        }
    }
}
