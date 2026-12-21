package com.example

import com.example.data.rust.LocalDirectoryLister
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LocalDirectoryListerTest {
    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("lister").toFile()
        File(root, "b.txt").writeText("hello")          // 5 bytes
        File(root, "A.jpg").writeBytes(ByteArray(300))
        File(root, ".hidden").writeText("x")
        File(root, "zeta").mkdir()
        File(root, "Alpha").mkdir()
        File(root, "Alpha/inner1").writeText("1")
        File(root, "Alpha/inner2").writeText("2")
        File(root, "Alpha/.inner3").writeText("3")
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun both(block: (useNio: Boolean) -> Unit) {
        block(true)
        block(false)
    }

    @Test
    fun listsTypeSizeAndMtimeFromEitherImplementation() = both { nio ->
        val entries = LocalDirectoryLister.read(root, includeHidden = false, useNio = nio)!!
            .associateBy { it.name }
        assertEquals(setOf("b.txt", "A.jpg", "zeta", "Alpha"), entries.keys)
        assertEquals(5L, entries.getValue("b.txt").sizeBytes)
        assertEquals(300L, entries.getValue("A.jpg").sizeBytes)
        assertTrue(entries.getValue("zeta").isDirectory)
        assertEquals(0L, entries.getValue("zeta").sizeBytes)
        // mtime within a second of what java.io reports
        val expected = File(root, "b.txt").lastModified()
        assertTrue(Math.abs(entries.getValue("b.txt").modifiedEpochMs - expected) < 1000)
    }

    @Test
    fun hiddenEntriesAreOnlyReturnedWhenRequested() = both { nio ->
        val without = LocalDirectoryLister.read(root, false, nio)!!.map { it.name }
        val with = LocalDirectoryLister.read(root, true, nio)!!.map { it.name }
        assertTrue(".hidden" !in without)
        assertTrue(".hidden" in with)
        assertEquals(without.toSet() + ".hidden", with.toSet())
    }

    @Test
    fun foldersSortFirstThenCaseInsensitiveName() = both { nio ->
        val sorted = LocalDirectoryLister.read(root, false, nio)!!
            .sortedWith(LocalDirectoryLister.folderFirstByName)
            .map { it.name }
        assertEquals(listOf("Alpha", "zeta", "A.jpg", "b.txt"), sorted)
    }

    @Test
    fun childCountIsABareReaddirIncludingHidden() = both { nio ->
        assertEquals(3, LocalDirectoryLister.countChildren(File(root, "Alpha"), nio))
        assertEquals(2, LocalDirectoryLister.countChildren(File(root, "Alpha"), nio, includeHidden = false))
        assertEquals(0, LocalDirectoryLister.countChildren(File(root, "zeta"), nio))
        assertNull(LocalDirectoryLister.countChildren(File(root, "missing"), nio))
        assertNull(LocalDirectoryLister.countChildren(File(root, "b.txt"), nio)) // a file, not a folder
    }

    @Test
    fun unreadableOrMissingFoldersReturnNullInsteadOfThrowing() = both { nio ->
        assertNull(LocalDirectoryLister.read(File(root, "nope"), false, nio))
        assertNull(LocalDirectoryLister.read(File(root, "b.txt"), false, nio))
    }

    @Test
    fun symlinkedFolderIsShownAsFolderAndDanglingLinkAsEmptyFile() {
        val link = File(root, "link-to-zeta")
        val dangling = File(root, "dangling")
        try {
            Files.createSymbolicLink(link.toPath(), File(root, "zeta").toPath())
            Files.createSymbolicLink(dangling.toPath(), File(root, "gone").toPath())
        } catch (e: Exception) {
            assumeTrue("symlinks unsupported here", false)
        }
        val entries = LocalDirectoryLister.read(root, false, true)!!.associateBy { it.name }
        assertTrue(entries.getValue("link-to-zeta").isDirectory)
        val d = entries.getValue("dangling")
        assertEquals(false, d.isDirectory)
        assertEquals(0L, d.sizeBytes)
    }

    @Test
    fun emptyFolderListsAsEmpty() = both { nio ->
        assertEquals(emptyList<String>(), LocalDirectoryLister.read(File(root, "zeta"), true, nio)!!.map { it.name })
        assertNotNull(LocalDirectoryLister.read(File(root, "zeta"), true, nio))
    }
}
