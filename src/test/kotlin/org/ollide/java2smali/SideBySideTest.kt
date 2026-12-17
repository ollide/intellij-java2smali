package org.ollide.java2smali

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.FileEditorManagerTestCase

/** Uses the real editor manager, as the one of other tests doesn't support splits. */
class SideBySideTest : FileEditorManagerTestCase() {

    fun `test smali is opened beside the source and reuses the split`() {
        val source = myFixture.addFileToProject("Foo.java", "class Foo {}").virtualFile
        manager!!.openFile(source, true)

        val first = smali(source)
        SmaliViewer.open(project, first)
        assertEquals(listOf(listOf(source), listOf(first)), windows())

        val second = smali(source)
        SmaliViewer.open(project, second)
        assertEquals(listOf(listOf(source), listOf(second)), windows())

        SmaliViewer.toggleSideBySide(project, second)
        val tab = manager!!.openFiles.filterIsInstance<SmaliVirtualFile>().single()
        assertEquals(listOf(listOf(source, tab)), windows())

        SmaliViewer.toggleSideBySide(project, tab)
        val split = manager!!.openFiles.filterIsInstance<SmaliVirtualFile>().single()
        assertEquals(listOf(listOf(source), listOf(split)), windows())
    }

    fun `test smali is opened in a tab and replaces the previous one`() {
        val source = myFixture.addFileToProject("Foo.java", "class Foo {}").virtualFile
        manager!!.openFile(source, true)
        SmaliViewer.isSideBySide = false

        SmaliViewer.open(project, smali(source))
        val second = smali(source)
        SmaliViewer.open(project, second)
        assertEquals(listOf(listOf(source, second)), windows())
    }

    fun `test smali of another source reuses the split`() {
        val foo = myFixture.addFileToProject("Foo.java", "class Foo {}").virtualFile
        val bar = myFixture.addFileToProject("Bar.java", "class Bar {}").virtualFile
        manager!!.openFile(foo, true)
        val fooSmali = smali(foo)
        SmaliViewer.open(project, fooSmali)
        manager!!.openFile(bar, true)
        val barSmali = smali(bar)
        SmaliViewer.open(project, barSmali)

        assertEquals(listOf(listOf(foo, bar), listOf(fooSmali, barSmali)), windows())
        assertEquals("focus stays in the source", bar, manager!!.currentFile)
        assertEquals(listOf(bar, barSmali), manager!!.windows.map { it.selectedFile })
    }

    private fun smali(source: VirtualFile) = SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", ".class LFoo;")))

    private fun windows(): List<List<VirtualFile>> = manager!!.windows.map { it.fileList }

    override fun tearDown() {
        try {
            SmaliViewer.isSideBySide = true
        } finally {
            super.tearDown()
        }
    }
}
