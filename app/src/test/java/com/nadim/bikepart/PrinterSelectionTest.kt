package com.nadim.bikepart

import com.nadim.bikepart.printing.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrinterSelectionTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun explicitSelectionSurvivesRestartButDoesNotFollowRestoreOrWorkspace() {
        fun store(scope: String) = PrinterSelection(directory.root, scope)
        assertEquals(SelectionState.Missing, store("a").read())
        store("a").select()
        assertEquals(SelectionState.Selected, store("a").read())
        assertEquals(SelectionState.Missing, store("b").read())
        assertEquals(SelectionState.Missing, store("a-restored").read())
        val file = directory.root.listFiles()!!.single()
        val saved = file.readText()
        file.writeText(saved.replace("te244-usb-tspl", "unknown"))
        assertEquals(SelectionState.Invalid, store("a").read())
        store("a").select()
        assertEquals(saved, file.readText())
        file.writeText("2|unknown")
        assertEquals(SelectionState.Newer, store("a").read())
        assertThrows(IllegalStateException::class.java) { store("a").select() }
        assertEquals("2|unknown", file.readText())
    }

    @Test fun countLimitAppliesToBothDefaultsAndDispatch() {
        assertTrue(validLabelCopies(1))
        assertTrue(validLabelCopies(100))
        for (bad in listOf(-1L, 0L, 101L, Long.MAX_VALUE)) assertFalse(validLabelCopies(bad))
    }
}
