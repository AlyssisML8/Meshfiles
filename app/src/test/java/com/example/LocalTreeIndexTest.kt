package com.example

import com.example.data.rust.LocalDirectoryLister
import com.example.data.rust.LocalTreeIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalTreeIndexTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun File.newDir(name: String) = File(this, name).apply { check(mkdir()) }
    private fun File.newEmptyFile(name: String) = File(this, name).apply { check(createNewFile()) }
    private fun mtime(dir: File) = LocalDirectoryLister.modifiedMs(dir, true)
    private fun walk(max: Int = 1000) = LocalTreeIndex.walk(listOf("main" to tmp.root), max, useNio = true)

    @Test
    fun countsIncludeHiddenAndMatchTheValuesBrowsingSees() {
        val photos = tmp.root.newDir("photos")
        photos.newEmptyFile("a.jpg")
        photos.newEmptyFile(".hidden")
        val empty = photos.newDir("empty")

        val tree = walk()

        // Browsing gets a subfolder's mtime from listing its parent.
        val listed = LocalDirectoryLister.read(tmp.root, false, true)!!.single { it.name == "photos" }
        assertEquals(3, tree.counts.lookup(photos.absolutePath, listed.modifiedEpochMs))
        assertEquals(LocalDirectoryLister.countChildren(photos, true), tree.counts.lookup(photos.absolutePath, mtime(photos)))
        assertEquals(0, tree.counts.lookup(empty.absolutePath, mtime(empty)))
        assertEquals(1, tree.counts.lookup(tmp.root.absolutePath, mtime(tmp.root)))
    }

    @Test
    fun eachFolderIsReadExactlyOnce() {
        tmp.root.newDir("a").newDir("b")
        tmp.root.newDir("c")
        val reads = ArrayList<String>()

        LocalTreeIndex.walk(listOf("main" to tmp.root), 1000, useNio = true) { dir ->
            reads.add(dir.name)
            LocalDirectoryLister.read(dir, true, true)
        }

        assertEquals(4, reads.size)
        assertEquals(4, reads.toSet().size)
    }

    @Test
    fun changedFolderMtimeRejectsTheStoredCount() {
        val dir = tmp.root.newDir("docs")
        dir.newEmptyFile("one")
        val tree = walk()
        val before = mtime(dir)

        dir.newEmptyFile("two")
        check(dir.setLastModified(before + 10_000)) // independent of filesystem timestamp granularity

        assertNull(tree.counts.lookup(dir.absolutePath, mtime(dir)))
    }

    @Test
    fun entryCapKeepsOnlyCountsFromCompleteReads() {
        val folders = listOf("a", "b").map { name ->
            tmp.root.newDir(name).also { d -> repeat(3) { d.newEmptyFile("f$it") } }
        }

        val tree = walk(max = 3) // both folders, then one file from whichever is read first

        assertEquals(3, tree.nodes.size)
        val counts = folders.map { tree.counts.lookup(it.absolutePath, mtime(it)) }
        assertEquals(1, counts.count { it == 3 }) // partly indexed, but fully read
        assertEquals(1, counts.count { it == null }) // never read
    }

    @Test
    fun unreadableAndAndroidFoldersGetNoCount() {
        val locked = tmp.root.newDir("locked")
        val android = tmp.root.newDir("Android")
        android.newEmptyFile("x")

        val tree = LocalTreeIndex.walk(listOf("main" to tmp.root), 1000, useNio = true) { dir ->
            if (dir.name == "locked") null else LocalDirectoryLister.read(dir, true, true)
        }

        assertNull(tree.counts.lookup(locked.absolutePath, mtime(locked)))
        assertNull(tree.counts.lookup(android.absolutePath, mtime(android)))
        assertEquals(2, tree.counts.lookup(tmp.root.absolutePath, mtime(tmp.root)))
    }
}
