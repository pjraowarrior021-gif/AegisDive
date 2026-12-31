plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// Built-in Gradle JaCoCo plugin (zero external runtime dependency) + Robolectric Maven mirror.
subprojects {
    apply(plugin = "jacoco")

    tasks.withType<Test>().configureEach {
        maxHeapSize = "1536m"
        // Point Robolectric runtime artifact downloads at Google's Maven Central mirror (avoids 429).
        systemProperty(
            "robolectric.dependency.repo.url",
            "https://maven-central.storage-download.googleapis.com/maven2/",
        )
        extensions.configure(org.gradle.testing.jacoco.plugins.JacocoTaskExtension::class.java) {
            isIncludeNoLocationClasses = true
            excludes = listOf("jdk.internal.*")
        }
    }

    tasks.register<org.gradle.testing.jacoco.tasks.JacocoReport>("jacocoTestDebugReport") {
        dependsOn("testDebugUnitTest")
        reports {
            xml.required.set(true)
            html.required.set(true)
            csv.required.set(false)
        }
        val fileFilter = listOf(
            "**/R.class", "**/R$*.class", "**/BuildConfig.*", "**/Manifest*.*",
            "**/*Test*.*", "**/ComposableSingletons*.*", "**/*$*$*.*",
        )
        val kotlinClasses = fileTree("${layout.buildDirectory.get()}/tmp/kotlin-classes/debug") {
            exclude(fileFilter)
        }
        sourceDirectories.setFrom(files("src/main/kotlin", "src/main/java"))
        classDirectories.setFrom(files(kotlinClasses))
        executionData.setFrom(
            fileTree(layout.buildDirectory) {
                include("outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec", "jacoco/testDebugUnitTest.exec")
            },
        )
    }
}
