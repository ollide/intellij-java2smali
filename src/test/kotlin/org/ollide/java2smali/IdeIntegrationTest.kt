package org.ollide.java2smali

import com.intellij.codeInsight.folding.CodeFoldingManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiClassOwner
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Path

class IdeIntegrationTest : BasePlatformTestCase() {

    fun `test class names of java file`() {
        assertEquals(
                listOf("com.example.First", "com.example.Second"),
                classNames("First.java", "package com.example; public class First { class Inner {} } class Second {}"))
    }

    fun `test class names of kotlin file`() {
        assertEquals(listOf("com.example.MainKt"), classNames("Main.kt", "package com.example\nfun main() {}"))
        assertEquals(
                listOf("com.example.A", "com.example.MixedKt"),
                classNames("Mixed.kt", "package com.example\nclass A\nfun b() {}").sorted())
        assertEquals(
                listOf("com.example.Renamed"),
                classNames("Other.kt", "@file:JvmName(\"Renamed\")\npackage com.example\nfun c() {}"))
        assertEquals(listOf("DefaultPackageKt"), classNames("DefaultPackage.kt", "fun d() {}"))
    }

    fun `test output root of module`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        val output = myFixture.tempDirFixture.findOrCreateDir("out")
        PsiTestUtil.setCompilerOutputPath(module, "file:///java2smali/out", false)
        try {
            assertEquals(listOf(Path.of("/java2smali/out")), CompiledClassFinder.getOutputRoots(module, source))
        } finally {
            PsiTestUtil.setCompilerOutputPath(module, output.url, false)
        }
    }

    fun `test viewer is read-only and reuses its tab`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        SmaliViewer.open(project, source, listOf(SmaliClass("Foo", "old")))
        SmaliViewer.open(project, source, listOf(SmaliClass("Foo", "first"), SmaliClass("Foo\$Bar", "second")))

        val smali = FileEditorManager.getInstance(project).openFiles.filterIsInstance<SmaliVirtualFile>().single()
        assertEquals("Foo.smali", smali.name)
        assertEquals("# Foo (1 of 2)\nfirst\n\n# Foo\$Bar (2 of 2)\nsecond", VfsUtil.loadText(smali))
        assertFalse(smali.isWritable)
        assertNotNull(SmaliNotificationProvider().collectNotificationData(project, smali))
        assertNull(SmaliNotificationProvider().collectNotificationData(project, source))
        FileEditorManager.getInstance(project).closeFile(smali)
    }

    fun `test classes are separated and collapsible`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        val smali = SmaliVirtualFile(source, listOf(SmaliClass("Foo", "first\n"), SmaliClass("Foo\$Bar", "second\n")))
        myFixture.openFileInEditor(smali)
        val editor = myFixture.editor

        fun foldedTexts() = editor.foldingModel.allFoldRegions.map { editor.document.getText(it.textRange) }
        assertEquals(listOf("\nfirst", "\nsecond"), foldedTexts())
        assertEquals(1, editor.markupModel.allHighlighters.count { it.lineSeparatorColor != null })

        // the IDE's own folding and highlighting must not remove the regions
        CodeFoldingManager.getInstance(project).updateFoldRegions(editor)
        myFixture.doHighlighting()
        assertEquals(listOf("\nfirst", "\nsecond"), foldedTexts())
    }

    fun `test smali is highlighted`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        myFixture.openFileInEditor(SmaliVirtualFile(source, listOf(SmaliClass("Foo", ".class LFoo;\n"))))

        val tokens = myFixture.editor.highlighter.createIterator(0)
        assertEquals(SmaliTokenType.DIRECTIVE, tokens.tokenType)
        assertTrue(SmaliTokenType.DIRECTIVE.color in tokens.textAttributesKeys)
        // .smali files in general are left to other plugins
        assertTrue(FileTypeManager.getInstance().getFileTypeByFileName("Foo.smali") is UnknownFileType)
    }

    fun `test single class has no header`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        val smali = SmaliVirtualFile(source, listOf(SmaliClass("Foo", "only\n")))
        myFixture.openFileInEditor(smali)

        assertEquals("only\n", VfsUtil.loadText(smali))
        assertEmpty(myFixture.editor.foldingModel.allFoldRegions)
    }

    fun `test save creates one file per class`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        val directory: VirtualFile = myFixture.tempDirFixture.findOrCreateDir("smali")
        SmaliVirtualFile(source, listOf(SmaliClass("Foo", "first"), SmaliClass("Foo\$Bar", "second"))).saveTo(directory)

        assertEquals(
                mapOf("Foo.smali" to "first", "Foo\$Bar.smali" to "second"),
                directory.children.associate { it.name to VfsUtil.loadText(it) })
    }

    private fun classNames(fileName: String, text: String): List<String> =
            CompiledClassFinder.getClassNames(myFixture.configureByText(fileName, text) as PsiClassOwner)
}
