import groovy.json.JsonSlurper
import java.security.KeyStore
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    id("com.google.gms.google-services")
}

val connectedStaging = providers.gradleProperty("connectedStaging").orNull?.toBooleanStrict() ?: false
val primaryCheckoutStaging = providers.gradleProperty("primaryCheckoutStaging").orNull?.toBooleanStrict() ?: false
val primaryCheckoutEmulator = providers.gradleProperty("primaryCheckoutEmulator").orNull?.toBooleanStrict() ?: false
val approvalHubStaging = providers.gradleProperty("approvalHubStaging").orNull?.toBooleanStrict() ?: false
check(!approvalHubStaging || (connectedStaging && primaryCheckoutStaging)) { "Approval Hub/IAM require explicit Primary Connected Staging opt-in" }
val approvalMessagingSourceCheck = providers.gradleProperty("approvalMessagingSourceCheck").orNull?.toBooleanStrict() ?: false
check(!approvalMessagingSourceCheck || !connectedStaging) { "Messaging source check is local compile only" }
check(!primaryCheckoutStaging || connectedStaging) { "Primary checkout requires explicit Connected Staging opt-in" }
check(!primaryCheckoutEmulator || !connectedStaging) { "Primary checkout emulator cannot be combined with Connected Staging" }
val managedPhotos = providers.gradleProperty("managedPhotos").orNull?.toBooleanStrict() ?: false
check(!managedPhotos || connectedStaging) { "Managed photos require explicit Connected Staging opt-in" }
val stagingConfig = layout.projectDirectory.file(
    if (connectedStaging) "src/connectedStaging/google-services.json" else "src/staging/google-services.json"
)
val stagingAppId = "1:202691708342:android:a3c876068a92a59cafad17"
val stagingKeyHash = "dfb475dc0900f9038a69710322bad7a344d7f04c944a58c0b1a6954f4dac9a97"
val stagingCertHash = "6cbacd7bf7857da3f26066139a0d6806525d556a07fbe9e9aacbb739ba3d4a05"

fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

// Check the same single client that the Google Services task will package, before signing.
val stagingWebClient = if (connectedStaging) {
    val json = providers.fileContents(stagingConfig).asText.orNull
        ?: error("Connected Staging requires its own google-services.json")
    val config = JsonSlurper().parseText(json) as Map<*, *>
    val project = config["project_info"] as? Map<*, *>
    check(project?.get("project_id") == "bikepart-staging-97" && project["project_number"] == "202691708342") {
        "Unexpected Staging project"
    }
    val client = (config["client"] as? List<*>)?.singleOrNull() as? Map<*, *>
        ?: error("Expected one Staging client")
    val info = client["client_info"] as? Map<*, *>
    val androidClient = info?.get("android_client_info") as? Map<*, *>
    check(androidClient?.get("package_name") == "com.nadim.bikepart.staging" &&
        info["mobilesdk_app_id"] == stagingAppId) { "Unexpected Staging app" }
    val key = (client["api_key"] as? List<*>)?.singleOrNull() as? Map<*, *>
    check(digest((key?.get("current_key") as? String).orEmpty().toByteArray()) == stagingKeyHash) {
        "Unexpected Staging API key"
    }
    val webClients = (client["oauth_client"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
        .filter { it["client_type"] == 3 }
    check(webClients.size <= 1)
    webClients.singleOrNull()?.let {
        val id = it["client_id"] as String
        check(id.startsWith("202691708342-") && id.endsWith(".apps.googleusercontent.com"))
        id
    }
} else null

android {
    namespace = "com.nadim.bikepart"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.nadim.bikepart"
        minSdk = 33
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        buildConfigField("boolean", "CONNECTED_STAGING", "false")
        buildConfigField("boolean", "MANAGED_PHOTO_SYNC", "false")
        buildConfigField("boolean", "PRIMARY_CHECKOUT_RUNTIME", "false")
        buildConfigField("boolean", "APPROVAL_HUB_STAGING", "false")
        buildConfigField("boolean", "PRODUCT_TEMPLATES_ENABLED", "false")
        buildConfigField("String", "STAGING_APP_ID", "\"\"")
        testInstrumentationRunner = "com.nadim.bikepart.ShopTestRunner"
    }

    sourceSets.getByName("androidTest").assets.directories.add("$projectDir/schemas")
    sourceSets.getByName("main").assets.directories.add("$projectDir/schemas")

    if (connectedStaging) {
        signingConfigs.create("stagingTest") {
            storeFile = file(providers.environmentVariable("BIKEPART_STAGING_STORE").get())
            storePassword = providers.environmentVariable("BIKEPART_STAGING_PASSWORD").get()
            keyAlias = "staging"
            keyPassword = storePassword
            val store = KeyStore.getInstance("PKCS12")
            checkNotNull(storeFile).inputStream().use { store.load(it, storePassword!!.toCharArray()) }
            check(digest(store.getCertificate("staging").encoded) == stagingCertHash) {
                "Unexpected Staging signing certificate"
            }
        }
    }

    val releaseStoreFile = providers.environmentVariable("ANDROID_KEYSTORE_PATH").orNull
    if (releaseStoreFile != null) {
        signingConfigs {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").get()
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("boolean", "PRIMARY_CHECKOUT_RUNTIME", primaryCheckoutEmulator.toString())
            // Explicit synthetic regression testing only; regular builds keep templates off.
            buildConfigField("boolean", "PRODUCT_TEMPLATES_ENABLED",
                (providers.gradleProperty("bikepartTestProductTemplates").orNull == "true").toString())
        }

        create("staging") {
            initWith(getByName("debug"))
            buildConfigField("boolean", "PRIMARY_CHECKOUT_RUNTIME", (connectedStaging && primaryCheckoutStaging).toString())
            buildConfigField("boolean", "APPROVAL_HUB_STAGING", approvalHubStaging.toString())
            buildConfigField("boolean", "PRODUCT_TEMPLATES_ENABLED", "false")
            applicationIdSuffix = ".staging"
            versionNameSuffix = "-staging"
            if (connectedStaging) {
                signingConfig = signingConfigs.getByName("stagingTest")
                buildConfigField("boolean", "CONNECTED_STAGING", "true")
                buildConfigField("boolean", "MANAGED_PHOTO_SYNC", managedPhotos.toString())
                buildConfigField("String", "STAGING_APP_ID", "\"$stagingAppId\"")
                buildConfigField("String", "STAGING_CERT_SHA256", "\"$stagingCertHash\"")
                buildConfigField("String", "STAGING_KEY_SHA256", "\"$stagingKeyHash\"")
            }
            matchingFallbacks += listOf("debug")
        }
        release {
            if (releaseStoreFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    for (type in listOf("debug", "staging")) {
        val path = if ((type == "debug" && approvalMessagingSourceCheck) || (type == "staging" && approvalHubStaging))
            "src/release/java/com/nadim/bikepart/notifications" else "src/nonRelease/java"
        sourceSets.getByName(type).kotlin.directories.add(path)
    }
    if (connectedStaging) {
        sourceSets.getByName("staging") {
            manifest.srcFile(if (approvalHubStaging) "src/connectedApprovalStaging/AndroidManifest.xml" else "src/connectedStaging/AndroidManifest.xml")
            kotlin.directories.add("src/connectedStaging/java")
            if (stagingWebClient == null) res.directories.add("src/stagingNoOAuth/res")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

val debugFirebase = layout.projectDirectory.file("src/debug/google-services.json")
val verifyDebugFirebase = tasks.register("verifyDebugFirebase") {
    val expected = rootProject.layout.projectDirectory.file("tools/ci/firebase-debug-fixture.json")
    val supplied = debugFirebase.asFile
    doLast {
        check(supplied.isFile && supplied.readLines() == expected.asFile.readLines()) {
            "Debug requires the checked-in emulator fixture. See SETUP.md."
        }
    }
}
tasks.withType<com.google.gms.googleservices.GoogleServicesTask>().configureEach {
    if (name == "processDebugGoogleServices") {
        // Never search other source sets or the module root for a fallback.
        googleServicesJsonFiles.set(listOf(debugFirebase.asFile))
        dependsOn(verifyDebugFirebase)
    }
}

// Keep the first staging build offline and tied to the synthetic fixture.
// Other build types do not require a staging configuration.
val verifyOfflineStagingFirebase = tasks.register("verifyOfflineStagingFirebase") {
    val expected = rootProject.layout.projectDirectory.file("tools/ci/firebase-staging-fixture.json")
    val supplied = layout.projectDirectory.file("src/staging/google-services.json")
    doLast {
        check(supplied.asFile.isFile && supplied.asFile.readText().lines() == expected.asFile.readText().lines()) {
            "The offline staging build requires the checked-in synthetic fixture. See SETUP.md."
        }
    }
}
// Register after the plugin configures its search paths. An earlier configureEach is overwritten.
androidComponents.onVariants(androidComponents.selector().withBuildType("staging")) {
    tasks.named<com.google.gms.googleservices.GoogleServicesTask>("processStagingGoogleServices") {
        googleServicesJsonFiles.set(listOf(stagingConfig.asFile))
        googleServicesJsonFiles.disallowChanges()
        if (!connectedStaging) dependsOn(verifyOfflineStagingFirebase)
    }
}

// Production uses its own explicit Firebase identity; a matching package alone
// cannot establish that a config belongs to the intended production project.
val releaseFirebase = layout.projectDirectory.file("src/release/google-services.json")
val verifyReleaseFirebase = tasks.register("verifyReleaseFirebase") {
    val supplied = releaseFirebase.asFile
    doLast {
        check(supplied.isFile) { "Release requires app/src/release/google-services.json" }
        // Do not propagate parsing exceptions containing the configuration itself.
        val valid = runCatching {
            val config = JsonSlurper().parseText(supplied.readText()) as Map<*, *>
            val project = config["project_info"] as Map<*, *>
            val number = project["project_number"] as String
            check(project["project_id"] == "bikepart-e0528" && Regex("[1-9][0-9]*").matches(number))
            val clients = config["client"] as List<*>
            val client = clients.filterIsInstance<Map<*, *>>().single {
                val info = it["client_info"] as? Map<*, *>
                val androidClient = info?.get("android_client_info") as? Map<*, *>
                androidClient?.get("package_name") == "com.nadim.bikepart"
            }
            val info = client["client_info"] as Map<*, *>
            check(Regex("1:$number:android:[a-fA-F0-9]+").matches(info["mobilesdk_app_id"] as String))
            val key = (client["api_key"] as List<*>).single() as Map<*, *>
            check((key["current_key"] as String).isNotBlank())
            // Google sign-in consumes default_web_client_id from this selected client.
            val web = (client["oauth_client"] as List<*>).filterIsInstance<Map<*, *>>()
                .single { it["client_type"] == 3 }
            check(Regex("$number-[A-Za-z0-9_-]+[.]apps[.]googleusercontent[.]com")
                .matches(web["client_id"] as String))
            true
        }.getOrDefault(false)
        check(valid) { "Invalid Release Firebase configuration: expected Production project, app and Google sign-in client" }
    }
}
androidComponents.onVariants(androidComponents.selector().withBuildType("release")) {
    tasks.named<com.google.gms.googleservices.GoogleServicesTask>("processReleaseGoogleServices") {
        googleServicesJsonFiles.set(listOf(releaseFirebase.asFile))
        googleServicesJsonFiles.disallowChanges()
        dependsOn(verifyReleaseFirebase)
    }
}

// PR test CI uses an increasing build sequence only for the Debug APK.
val prTestVersion = providers.gradleProperty("prTestVersionCode").orNull
val prTestName = providers.gradleProperty("prTestVersionName").orNull
check((prTestVersion == null) == (prTestName == null)) { "PR test version code and name must be supplied together" }
if (prTestVersion != null && prTestName != null) {
    val code = prTestVersion.toInt()
    check(Regex("1[.]0-pr-[1-9][0-9]{0,8}-[0-9a-f]{12}").matches(prTestName)) { "Invalid PR test version name" }
    check(code in 2..2_100_000_000) { "Invalid PR test build sequence" }
    androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
        variant.outputs.forEach { output ->
            output.versionCode.set(code)
            output.versionName.set(prTestName)
        }
    }
}

dependencies {
    constraints {
        // Firestore gRPC brings Guava transitively. Require the patched Android edition.
        implementation("com.google.guava:guava:33.7.2-android") {
            because("CVE-2026-102554: prevent excessive allocation during native deserialization")
        }
    }
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.retrofit)
    implementation(libs.timber)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    implementation(platform("com.google.firebase:firebase-bom:35.2.0"))
    implementation("com.google.firebase:firebase-auth") {
        // Auth 25.0.0 uses Kotlin 2.4 metadata. The app currently compiles with Kotlin 2.2.
        version { strictly("24.0.1") }
    }
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("com.google.firebase:firebase-firestore")
    releaseImplementation("com.google.firebase:firebase-messaging")
    if (approvalMessagingSourceCheck) debugImplementation("com.google.firebase:firebase-messaging")
    if (approvalHubStaging) add("stagingImplementation", "com.google.firebase:firebase-messaging")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation(libs.google.play.services.auth)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.mlkit.barcode)
    implementation(libs.zxing.core)
    implementation(libs.icu4j)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.runtime.livedata)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    testImplementation(libs.junit)
    androidTestImplementation(libs.hilt.testing)
    kspAndroidTest(libs.hilt.compiler)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.espresso.intents)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

// Compile the real Messaging adapter against a synthetic Debug classpath
// without reading Production config. Never create/install a test APK with it.
if (approvalMessagingSourceCheck) tasks.configureEach {
    if (name in setOf("packageDebug", "packageDebugAndroidTest", "bundleDebug", "installDebug", "installDebugAndroidTest")) doFirst {
        error("Approval messaging source check is compile-only; do not package or install")
    }
}
