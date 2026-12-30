package com.flowcam.core.database

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OutputCleanupTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun sweepKeepsReferencedSourcesAndUnrelatedFiles() {
        val dir = folder.newFolder()
        val keep = File(dir, "keep.jpg").apply { writeText("keep") }
        File(dir, "lost.jpg").writeText("orphan")
        File(dir, "pending.tmp").writeText("tmp")
        File(dir, "nested.jpg").mkdir()
        assertEquals(0, PrivatePrints.sweep(dir, setOf(keep.absolutePath)))
        assertEquals(setOf("keep.jpg", "pending.tmp", "nested.jpg"), dir.list()!!.toSet())
        assertEquals("keep", keep.readText())
    }

    @Test fun allOutputsAreDistinctAndPrimaryIsLast() {
        val calls = mutableListOf<String>()
        val failed = PhotoOutputs.deleteCopies("paper", listOf("paper", "film", "original", "film")) {
            calls.add(it)
        }
        assertEquals(listOf("film", "original", "paper"), calls)
        assertTrue(failed.isEmpty())
    }

    @Test fun partialFailureKeepsPrimaryForRetry() {
        val calls = mutableListOf<String>()
        val failed = PhotoOutputs.deleteCopies("paper", listOf("film", "original")) {
            calls.add(it)
            it != "film"
        }
        assertEquals(listOf("film"), failed)
        assertEquals(listOf("film", "original"), calls)
    }
}
