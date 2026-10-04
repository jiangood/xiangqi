plugins {
    java
}

dependencies {
    // Desktop OpenCV with Windows natives bundled. The Java API is the same one the
    // Android module compiles against, so the recognition code under test is byte
    // for byte the code that ships in the app.
    implementation("org.openpnp:opencv:4.9.0-0")
    testImplementation("junit:junit:4.13.2")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

sourceSets {
    main {
        java {
            // Reuse the app's real sources rather than a copy, so a regression in the app is
            // caught here. The Android-specific pieces in those packages are excluded; this
            // module has no Android SDK, so anything touching Bitmap/Canvas/Context cannot
            // compile.
            srcDirs(
                "src/main/java",
                "../app/src/main/java/com/happy/xiangqi/vision",
                "../app/src/main/java/com/happy/xiangqi/engine"
            )
            exclude("**/AndroidTemplateSource.java")
            exclude("**/BoardRenderer.java")
            exclude("**/PikafishEngine.java")
        }
    }
}

tasks.test {
    useJUnit()
    // The tests read fixtures relative to the repository root.
    workingDir = rootDir
    systemProperty("shot", project.findProperty("shot") ?: "")
    // The recognition overlay is drawn with Java2D and written with ImageIO, both of which
    // are happy headless. Be explicit, so a build machine with no display is not a factor.
    systemProperty("java.awt.headless", "true")
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    maxHeapSize = "1g"
}
