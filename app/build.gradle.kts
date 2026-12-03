plugins {
    id("com.android.application")
}

/**
 * Version, in one place because the APK file name is built from it: a downloaded file should
 * say which build it is without anyone having to sha256 it.
 */
val appVersionCode = 38
val appVersionName = "1.0.37"

/**
 * Release signing comes from the environment (GitHub Actions secrets, or a local shell). It is
 * also used for debug builds when present: CI otherwise generates a fresh debug keystore on every
 * run, so consecutive CI debug APKs would not install over each other ("签名不一致"). With one
 * stable certificate for both variants, any CI build can replace the previous one.
 */
val releaseStorePath = System.getenv("RELEASE_STORE_FILE")
val releaseStorePasswordValue = System.getenv("RELEASE_STORE_PASSWORD")
val releaseKeyAliasValue = System.getenv("RELEASE_KEY_ALIAS")
val releaseKeyPasswordValue = System.getenv("RELEASE_KEY_PASSWORD")
val hasReleaseSigning = !releaseStorePath.isNullOrBlank()
        && !releaseStorePasswordValue.isNullOrBlank()
        && !releaseKeyAliasValue.isNullOrBlank()
        && !releaseKeyPasswordValue.isNullOrBlank()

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
            // Signing credentials are supplied by GitHub Actions secrets.
            if (!releaseStorePath.isNullOrBlank()) storeFile = rootProject.file(releaseStorePath)
            if (!releaseStorePasswordValue.isNullOrBlank()) {
                storePassword = releaseStorePasswordValue
            }
            if (!releaseKeyAliasValue.isNullOrBlank()) keyAlias = releaseKeyAliasValue
            if (!releaseKeyPasswordValue.isNullOrBlank()) keyPassword = releaseKeyPasswordValue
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
            // Same certificate as the release APK in CI, so updates install over each other.
            // A local build without the signing env vars keeps using the machine debug key.
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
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
    buildFeatures {
        viewBinding = true
        // Read the installed version for the update check (BuildConfig.VERSION_NAME).
        buildConfig = true
    }
    packaging {
        resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*")
        // PikafishEngine executes libpikafish.so as a child process out of
        // applicationInfo.nativeLibraryDir. AGP's default packaging leaves native libraries
        // inside the APK (android:extractNativeLibs="false"), so that directory holds no
        // engine binary and every analyse reports "寮曟搸鏂囦欢缂哄け". Legacy packaging extracts
        // the libraries to nativeLibraryDir at install time, which is what makes the
        // executable reachable.
        jniLibs {
            useLegacyPackaging = true
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            // The recognition tests read the captures and templates relative to the repository
            // root, the way the retired :verify module did.
            it.workingDir = rootProject.projectDir
            it.systemProperty("shot", project.findProperty("shot")?.toString() ?: "")
            // The recognition overlay used to be drawn with Java2D; the tests are still happy
            // (and explicit) about having no display.
            it.systemProperty("java.awt.headless", "true")
            it.maxHeapSize = "1g"
            it.testLogging {
                events("passed", "failed", "skipped")
                showStandardStreams = true
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            }
        }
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

/**
 * The unit tests run the shipping recognition code on a desktop JVM, so they link against the
 * desktop OpenCV build (`org.openpnp:opencv`) rather than the Android AAR. Both ship the same
 * `org.opencv.*` classes, and the native library the desktop build loads is registered against
 * its own bindings, so the Android classes must be kept off every test classpath.
 */
configurations.configureEach {
    if (name.startsWith("test")) {
        exclude(group = "org.opencv", module = "opencv")
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.lifecycle:lifecycle-runtime:2.8.7")
    implementation("androidx.exifinterface:exifinterface:1.3.7")

    // OpenCV Android SDK (AAR from Maven Central)
    implementation("org.opencv:opencv:4.10.0")

    testImplementation("junit:junit:4.13.2")
    // Desktop OpenCV with Windows/macOS/Linux natives bundled, for the JVM recognition tests.
    testImplementation("org.openpnp:opencv:4.9.0-0")
    // android.jar only carries org.json stubs (unitTests.isReturnDefaultValues makes them
    // return null instead of throwing), so the JVM tests need the real parser to read
    // templates.json the way the app does.
    testImplementation("org.json:json:20240303")
    // The opening book is built and validated off-device: the generator writes SQLite, and the
    // asset test opens the shipped file the same way to check its schema and moves.
}


