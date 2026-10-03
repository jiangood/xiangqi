plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/**
 * Version, in one place because the APK file name is built from it: a downloaded file should
 * say which build it is without anyone having to sha256 it.
 */
val appVersionCode = 8
val appVersionName = "1.0.7"

android {
    namespace = "com.happy.xiangqi"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.happy.xiangqi"
        minSdk = 24
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // arm64-v8a only. Every phone this runs on is arm64, and shipping the x86_64 and
        // universal APKs as well cost 58 MB of download for architectures nobody installed.
        // Pikafish and OpenCV both keep their other ABIs out of the APK.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file("release.jks")
            storePassword = "xiangqi2026"
            keyAlias = "xiangqi"
            keyPassword = "xiangqi2026"
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            isMinifyEnabled = false
        }
    }

    // One APK per variant now that only one ABI is packaged, so the ABI split machinery has
    // nothing to split. The name comes from the block below.
    splits {
        abi {
            isEnable = false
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
        viewBinding = true
    }
    packaging {
        resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*")
        // PikafishEngine executes libpikafish.so as a child process out of
        // applicationInfo.nativeLibraryDir. AGP's default packaging leaves native libraries
        // inside the APK (android:extractNativeLibs="false"), so that directory holds no
        // engine binary and every analyse reports "引擎文件缺失". Legacy packaging extracts
        // the libraries to nativeLibraryDir at install time, which is what makes the
        // executable reachable.
        jniLibs {
            useLegacyPackaging = true
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    // lintVitalRelease tries to reach the network to resolve check dependencies and fails
    // the build on a TLS-version mismatch. Lint is not a packaging requirement, so it is off.
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

/**
 * Name the APK after the version, so `xiangqi-1.0.4-release.apk` says what it is.
 *
 * AGP's own name is derived from the variant and the ABI, which is noise now that there is a
 * single ABI; the version is the part a person actually needs when deciding whether the file
 * they downloaded is the one they meant to install.
 *
 * The cast is needed because `outputFileName` is only on the implementation
 * (`VariantOutputImpl`), not on the public `VariantOutput` interface in AGP 8.7.
 */
androidComponents {
    onVariants(selector().all()) { variant ->
        variant.outputs.forEach { output ->
            (output as com.android.build.api.variant.impl.VariantOutputImpl)
                .outputFileName.set("xiangqi-$appVersionName-${variant.buildType}.apk")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // OpenCV Android SDK (AAR from Maven Central)
    implementation("org.opencv:opencv:4.10.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
