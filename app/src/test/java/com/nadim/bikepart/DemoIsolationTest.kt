package com.nadim.bikepart

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class DemoIsolationTest {
    private val src = File("src").takeIf { it.resolve("main/AndroidManifest.xml").exists() } ?: File("app/src")

    @Test fun onlyDebugMayLaunchTheDemo() {
        val manifest = src.resolve("debug/AndroidManifest.xml").readText()
        assertTrue(manifest.contains(".DemoLauncherActivity"))
        assertTrue(manifest.contains("android.intent.category.LAUNCHER"))
        assertTrue(manifest.contains("DebugFirebaseInitializer"))
        for (variant in listOf("main", "nonRelease", "release", "staging", "connectedStaging")) {
            src.resolve(variant).walkTopDown().filter { it.extension in setOf("xml", "kt") }.forEach {
                assertFalse(it.path, it.readText().contains("DemoLauncherActivity"))
            }
        }
    }

    @Test fun adminToolsStayLocalAndNeverOpenDeviceMedia() {
        val demo = src.resolve("debug/java/com/nadim/bikepart/demo")
        val code = demo.walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        for (route in listOf("CreateProductRoute", "EditProductRoute", "CategoryDetailRoute", "FindingLookupsRoute",
            "ArrivalRoute", "CorrectionRoute", "createFromCatalog(", "editProduct(", "receiveStock(", "correctStock(")) {
            assertTrue(route, code.contains(route))
        }
        assertTrue(code.contains("check(admin)"))
        assertTrue(code.contains("input.photoUris.isEmpty()"))
        for (name in listOf("contentResolver", "PickVisualMedia", "TakePicture", "PhotoChange.Import",
            "photoActorUid", "actorUid =", "DeveloperOptionRoute(")) {
            assertFalse(name, code.contains(name))
        }
    }

    @Test fun demoHasNoRemoteOrAuthenticatedShopDependencies() {
        val demo = src.resolve("debug/java/com/nadim/bikepart/demo")
        val code = demo.walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        assertTrue(code.contains("addDummyData()"))
        assertTrue(code.contains("checkoutNew("))
        assertTrue(code.contains("app.noBackupFilesDir"))
        assertTrue(code.contains("Shop.open(app, file.absolutePath, primarySharedRuntime = false)"))
        assertTrue(code.contains("SQLiteDatabase.deleteDatabase"))
        assertTrue(code.contains("ShopRole.Staff"))
        for (name in listOf("com.google.firebase", "ShopRepository", "ShopSession", "ShopViewModel",
            "Status.Verified", "PhoneSetup", "ShopRole.Admin", "DriveBackup", "shop.db")) {
            assertFalse(name, code.contains(name))
        }
    }
}
