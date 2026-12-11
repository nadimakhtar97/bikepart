package com.nadim.bikepart

import android.os.Bundle
import android.os.Parcel
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.nadim.bikepart.ui.Screen
import com.nadim.bikepart.ui.screenBackStackSaver
import com.nadim.bikepart.ui.screenSaver
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class LegacyRouteRestorationTest {
    @get:Rule val compose = createComposeRule()

    @Suppress("DEPRECATION")
    @Test fun restoredOldCatalogRouteRedirectsSafely() {
        val bundle = Bundle().apply { putSerializable("legacy-route", Screen.CatalogSync) }
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(bundle)
            parcel.setDataPosition(0)
            val restoredBundle = requireNotNull(parcel.readBundle(javaClass.classLoader))
            assertEquals(Screen.CatalogSync, restoredBundle.getSerializable("legacy-route"))
        } finally {
            parcel.recycle()
        }

        val restoration = StateRestorationTester(compose)
        var observedRoute: Screen = Screen.Home
        var observedBackStack: List<Screen> = listOf(Screen.Home)
        restoration.setContent {
            val backStack = rememberSaveable(saver = screenBackStackSaver) {
                mutableStateListOf<Screen>(Screen.Home)
            }
            var route by rememberSaveable(stateSaver = screenSaver) {
                mutableStateOf<Screen>(Screen.Home)
            }
            val currentRoute = route
            val currentBackStack = backStack.toList()
            SideEffect {
                observedRoute = currentRoute
                observedBackStack = currentBackStack
            }
            Button(
                onClick = {
                    route = Screen.CatalogSync
                    backStack.add(Screen.CatalogSync)
                },
                modifier = Modifier.testTag("save-legacy-route"),
            ) {
                Text("Save legacy route")
            }
        }

        compose.onNodeWithTag("save-legacy-route").performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(Screen.CatalogSync, observedRoute)
            assertEquals(listOf(Screen.Home, Screen.CatalogSync), observedBackStack)
        }

        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(Screen.SyncStatus, observedRoute)
            assertEquals(listOf(Screen.Home, Screen.SyncStatus), observedBackStack)
        }
    }
}
