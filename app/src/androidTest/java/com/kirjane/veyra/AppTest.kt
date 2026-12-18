package com.kirjane.veyra

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kirjane.veyra.storage.LocalStore
import com.kirjane.veyra.storage.Television
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Test fun manualLookupAndRemoteNavigation() {
        compose.onNodeWithText("Scan it. Know it.\nControl it.").assertIsDisplayed()
        compose.onAllNodesWithText("Scanner").onLast().performClick()
        compose.onNodeWithText("Barcode or model").performTextInput("Example Model X")
        compose.onNodeWithText("Look up product").performClick()
        compose.waitUntil(8000) { compose.onAllNodesWithText("Search Philippine prices").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Search Philippine prices").assertExists()
        compose.onAllNodesWithText("Remote").onLast().performClick()
        compose.onNodeWithText("Find Roku devices").assertIsDisplayed()
        compose.onNodeWithText("Local TV IP address").performTextInput("8.8.8.8")
        compose.onNodeWithText("Check and save device").performClick()
        compose.waitUntil(8000) { compose.onAllNodesWithText("Enter a private IPv4 address, e.g. 192.168.1.20.").fetchSemanticsNodes().isNotEmpty() }
    }
    @Test fun persistenceAndHistoryClear() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = LocalStore(context)
        val id = "instrumentation-test"
        store.addScan(id)
        assertTrue(LocalStore(context).history().any { it.identifier == id })
        store.clearHistory()
        assertTrue(LocalStore(context).history().isEmpty())
        val device = Television("192.168.1.254", "Test device")
        store.saveDevice(device)
        assertTrue(LocalStore(context).devices().contains(device))
        store.removeDevice(device.address)
        assertFalse(LocalStore(context).devices().contains(device))
    }
}
