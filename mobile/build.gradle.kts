plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Clean checkouts can still build without a local accessory identity.
val localAuthenticationAssets = providers.environmentVariable("DIPLAY_AUTH_ASSETS_DIR")
    .orNull?.let { file(it).canonicalFile }
    ?: rootProject.file("asset").takeIf { it.resolve("offline-mfi").isDirectory }
val authenticationPaths = listOf("offline-mfi/identity.pk8", "offline-mfi/certificate.p7b")

// The repository's asset directory also contains artwork. Stage only the runtime pair.
val stagedAuthentication = layout.buildDirectory.dir("generated/authentication").get().asFile
val syncAuthentication by tasks.registering(Sync::class) {
    localAuthenticationAssets?.let { from(it) { include(authenticationPaths) } }
    into(stagedAuthentication)
}

android {
    namespace = "com.shilapi.xcertplay"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.shihab.diplay"
        minSdk = 24
        targetSdk = 37
        versionCode = 41
        versionName = "0.2.22"

    }


    if (localAuthenticationAssets != null) sourceSets.getByName("main").assets.directories.add(stagedAuthentication.path)

    signingConfigs {
        create("release") {
            storeFile = file(
                providers.environmentVariable("ANDROID_KEYSTORE_PATH")
                    .getOrElse("missing-release-keystore.jks"),
            )
            storePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").getOrElse("")
            keyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").getOrElse("")
            keyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").getOrElse("")
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".hudtest"
            versionNameSuffix = "-hud-test"
        }
        release {
            optimization {
                enable = false
            }
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(project(":common"))
    implementation(project(":shared"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.app.projected)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

// Reject unexpected credentials in the source assets as well as the selected input.
val credentialAssets = files((android.sourceSets.flatMap { it.assets.directories } +
    listOfNotNull(localAuthenticationAssets)).map { directory ->
    fileTree(directory) {
        include("**/offline-mfi/**", "**/*.pk8", "**/*.p7b", "**/*.key",
            "**/*.pem", "**/*.p12", "**/*.pfx", "**/*.jks", "**/*.keystore")
    }
})
val rejectBundledCredentials by tasks.registering {
    group = "verification"
    description = "Reject unexpected credential files in APK assets."
    dependsOn(syncAuthentication)
    val filesToCheck = credentialAssets
    val allowed = localAuthenticationAssets?.let { input ->
        listOf(input, stagedAuthentication).flatMap { dir ->
            authenticationPaths.map { dir.resolve(it).canonicalFile }
        }.toSet()
    }.orEmpty()
    inputs.files(filesToCheck)
    doLast {
        check(allowed.all { it.isFile && it.length() > 0 }) { "Local authentication files are missing or empty" }
        val unexpected = filesToCheck.files.filter { it.canonicalFile !in allowed }
        check(unexpected.isEmpty()) { "Unexpected credential files in APK assets" }
    }
}
tasks.named("preBuild") { dependsOn(rejectBundledCredentials) }

val verifyStandaloneAuthentication by tasks.registering {
    group = "verification"
    description = "Require runtime authentication for a standalone car-test APK."
    dependsOn(rejectBundledCredentials)
    val configured = localAuthenticationAssets != null
    doLast {
        check(configured) {
            "Provide asset/offline-mfi or set DIPLAY_AUTH_ASSETS_DIR for standalone car builds."
        }
    }
}
tasks.named("preBuild") { mustRunAfter(verifyStandaloneAuthentication) }
tasks.register("assembleStandaloneDebug") {
    group = "build"
    description = "Build a standalone car-test APK with local authentication."
    dependsOn(verifyStandaloneAuthentication, "assembleDebug")
}
