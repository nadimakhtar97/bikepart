package com.nadim.bikepart.shop

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProductPhotoDraftTest {
    private val refs = "abcde".map { PhotoReference(it.toString().repeat(64), 1) }
    private val original = refs.take(3)
    private val draft = ProductPhotoDraft(original)

    @Test fun savedOrderAndIndependentChanges() = runBlocking {
        assertFalse(draft.changed)
        assertEquals(original, draft.resolve { error("Unexpected import") })
        val edited = draft.replace(1, "d").add(listOf("e", "e")).remove(2)
        assertEquals(listOf(refs[0], refs[3], refs[4]), edited.resolve { if (it == "d") refs[3] else refs[4] })
        assertEquals(original.drop(1), draft.remove(0).resolve { error("Unexpected import") })
        assertEquals(listOf(refs[3]) + original.drop(1), draft.replace(0, "d").resolve { refs[3] })
        assertFalse(draft.add(listOf("d")).remove(3).changed)
    }

    @Test fun removingLastPhotoAndRestoringMixedDraftAfterRecreation() {
        val empty = draft.remove(0).remove(0).remove(0)
        assertTrue(empty.items.isEmpty())
        assertTrue(empty.changed)
        val mixed = draft.remove(1).replace(0, "camera").add(listOf("gallery"))
        val bytes = java.io.ByteArrayOutputStream()
        java.io.ObjectOutputStream(bytes).use { it.writeObject(mixed) }
        val restored = java.io.ObjectInputStream(bytes.toByteArray().inputStream()).use { it.readObject() }
        assertEquals(mixed, restored)
    }

    @Test fun failedImportCanRetryOrDiscardWithoutChangingSavedPhotos() = runBlocking {
        val edit = draft.replace(1, "d").add(listOf("e"))
        assertTrue(runCatching { edit.resolve { if (it == "e") error("missing") else refs[3] } }.isFailure)
        assertEquals(original, draft.resolve { error("Unexpected import") })
        assertEquals(listOf(refs[0], refs[3], refs[2], refs[4]), edit.resolve { if (it == "d") refs[3] else refs[4] })
    }
}
