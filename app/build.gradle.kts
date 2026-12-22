plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.lydiaperspective.lydslice"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.lydiaperspective.lydslice"
        minSdk = 28
        targetSdk = 36
        versionCode = providers.gradleProperty("versionCode").orElse("1").get().toInt()
        versionName = providers.gradleProperty("versionName").orElse("0.2.0-dev").get()
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    packaging { jniLibs.useLegacyPackaging = false }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("ANDROID_SIGNING_KEYSTORE") ?: "release-keystore.jks"
            storeFile = file(keystorePath)
            storePassword = System.getenv("ANDROID_SIGNING_STORE_PASSWORD")
            keyAlias = System.getenv("ANDROID_SIGNING_KEY_ALIAS")
            keyPassword = System.getenv("ANDROID_SIGNING_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.10.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.annotation:annotation:1.9.1")
    implementation("androidx.webkit:webkit:1.15.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.navigation:navigation-compose:2.9.5")
    implementation("com.github.mik3y:usb-serial-for-android:3.12.0")

    debugImplementation("androidx.compose.ui:ui-tooling")

    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
}

    val fetchOrcaEngine by tasks.registering(Exec::class) {
        group = "build setup"
        description = "Fetches the checksum-verified OrcaSlicer ARM64 native engine"
        commandLine("bash", rootProject.file("scripts/fetch-orca-mobile-engine.sh").absolutePath)
        inputs.property("orcaEngineArchiveSha256", "fdcf1b82e91a3897e6ec860cedc6e0cb79ed49cfd037a9f5274126edd2560388")
        outputs.files(
            layout.projectDirectory.file("src/main/jniLibs/arm64-v8a/libslic3r.so"),
            layout.projectDirectory.file("src/main/jniLibs/arm64-v8a/libgmp.so"),
            layout.projectDirectory.file("src/main/jniLibs/arm64-v8a/libgmpxx.so"),
            layout.projectDirectory.file("src/main/jniLibs/arm64-v8a/libmpfr.so"),
            layout.projectDirectory.file("src/main/jniLibs/arm64-v8a/libc++_shared.so"),
            layout.projectDirectory.file("src/main/jniLibs/arm64-v8a/.orca-mobile-engine.sha256")
        )
    }
    tasks.named("preBuild").configure { dependsOn(fetchOrcaEngine) }
