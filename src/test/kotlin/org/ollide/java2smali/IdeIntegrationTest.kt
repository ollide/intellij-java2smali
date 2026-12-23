package org.ollide.java2smali

import com.intellij.codeInsight.folding.CodeFoldingManager
import com.intellij.diff.contents.DocumentContent
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.ide.util.treeView.smartTree.TreeElement
import com.intellij.lang.LanguageStructureViewBuilder
import com.intellij.lang.Language
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.openapi.roots.CompilerModuleExtension
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassOwner
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiMethod
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.HyperlinkLabel
import com.intellij.ui.components.DropDownLink
import com.intellij.util.ui.UIUtil
import java.awt.Font
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.LocalTime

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
        // the facade, which CompiledClassFinder completes with the part of the file
        assertEquals(
                listOf("com.example.Texts"),
                classNames("Strings.kt", "@file:JvmMultifileClass\n@file:JvmName(\"Texts\")\npackage com.example\nfun e() {}"))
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

    fun `test module without output root`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        val output = myFixture.tempDirFixture.findOrCreateDir("out")
        ModuleRootModificationUtil.updateModel(module) { model ->
            model.getModuleExtension(CompilerModuleExtension::class.java).apply {
                inheritCompilerOutputPath(false)
                setCompilerOutputPath(null as String?)
                setCompilerOutputPathForTests(null as String?)
            }
        }
        try {
            val error = org.junit.Assert.assertThrows(SmaliGenerationException::class.java) { CompiledClassFinder.getOutputRoots(module, source) }
            assertTrue(error.message, error.message!!.startsWith("The module '${module.name}' has no output directory"))
        } finally {
            PsiTestUtil.setCompilerOutputPath(module, output.url, false)
        }
    }

    fun `test a change on disk the IDE has not noticed is compiled`() {
        val path = Files.createTempFile("Changed", ".java").toRealPath()
        VfsRootAccess.allowRootAccess(testRootDisposable, path.parent.toString())
        try {
            Files.writeString(path, "class Changed {}")
            val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
            assertEquals("class Changed {}", FileDocumentManager.getInstance().getDocument(file)!!.text)
            // e.g. by git, without an event of the file watcher
            Files.writeString(path, "class Changed { int x; }")
            Files.setLastModifiedTime(path, FileTime.fromMillis(System.currentTimeMillis() + 2000))
            assertEquals("class Changed { int x; }", SmaliGenerator.savedDocument(file)!!.text)
        } finally {
            Files.delete(path)
        }
    }

    fun `test action is in the view menu and the context menus`() {
        val actionManager = ActionManager.getInstance()
        val action = actionManager.getAction("generateSmaliCode")
        assertEquals("Show Smali", action.templateText)
        // the groups may contain stubs of the actions, so compare the ids
        fun ids(groupId: String) = (actionManager.getAction(groupId) as DefaultActionGroup).getChildActionsOrStubs().map { actionManager.getId(it) }
        for (groupId in listOf("QuickActions", "EditorPopupMenu", "ProjectViewPopupMenu")) {
            assertTrue("$groupId: ${ids(groupId)}", "generateSmaliCode" in ids(groupId))
        }
        assertTrue("the actions of the smali editor", "java2smali.SmaliEditorActions" in ids("EditorPopupMenu"))
    }

    fun `test viewer is read-only and has a banner`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        val smali = SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", "first"), SmaliClass("Foo\$Bar", "second")))

        assertEquals("Foo.smali", smali.name)
        assertEquals("# Foo (1 of 2)\nfirst\n\n# Foo\$Bar (2 of 2)\nsecond", VfsUtil.loadText(smali))
        assertFalse(smali.isWritable)
        assertNotNull(SmaliNotificationProvider().collectNotificationData(project, smali))
        assertNull(SmaliNotificationProvider().collectNotificationData(project, source))
    }

    fun `test banner shows the origin of the code`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        val smali = SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", "first"), SmaliClass("Foo\$Bar", "second")), 24)

        val banner = banner(smali)
        assertEquals("Generated from Foo.java (2 classes)", banner.text)
        assertEquals(listOf("API 24"), links(banner))
        assertNotNull("the menu", banner.moreActionsLabel)
    }

    fun `test banner of changed source offers to regenerate`() {
        val source = myFixture.configureByText("Foo.java", "class Foo { int a; }").virtualFile
        val smali = SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", "first")), 24)

        val banner = banner(smali)
        assertEquals("Foo.java has changed", banner.text)
        assertEquals(listOf("Regenerate"), links(banner))
        assertNotNull("the menu", banner.moreActionsLabel)
    }

    fun `test comparison shows both versions`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        val left = SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", "left")), 21)
        val right = SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", "right")), 24)

        val request = SmaliCompare.createRequest(project, "Foo.smali: API 21 vs API 24", left to "API 21", right to "API 24")
        assertEquals("Foo.smali: API 21 vs API 24", request.title)
        assertEquals(listOf("API 21", "API 24"), request.contentTitles)
        assertEquals(listOf("left", "right"), request.contents.map { (it as DocumentContent).document.text })
        assertEquals(left.fileType, (request.contents.first() as DocumentContent).contentType)
    }

    fun `test history keeps each different version`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        val history = SmaliHistory.getInstance(project)
        fun smali(sourceText: String, code: String, apiLevel: Int = 24) = SmaliVirtualFile(source, sourceText, listOf(SmaliClass("Foo", code)), apiLevel)

        history.record(smali("class Foo {}", "first"))
        history.record(smali("class Foo {}", "first"))
        assertEquals("the same code is kept once", 1, history.versions(source).size)

        history.record(smali("class Foo {}", "first", 21))
        history.record(smali("class Foo { int a; }", "second", 21))
        assertEquals(listOf("first", "first", "second"), history.versions(source).map { it.file.model.text })

        repeat(SmaliHistory.LIMIT) { history.record(smali("class Foo {}", "more $it")) }
        assertEquals(SmaliHistory.LIMIT, history.versions(source).size)
        assertEquals("more ${SmaliHistory.LIMIT - 1}", history.versions(source).last().file.model.text)
    }

    fun `test history describes the changes of the smali code`() {
        fun model(vararg classes: Pair<String, String>) = SmaliModel(classes.map { SmaliClass(it.first, it.second.trimIndent()) }, "Foo.java", 20)
        val foo = """
            .class LFoo;
            .super Ljava/lang/Object;
            .field private count:I
            .method public greet()V
                .registers 1
                .line 3
                return-void
            .end method
            """.trimIndent()
        val changed = foo.replace(".line 3\n    return-void", ".line 4\n    const/4 v0, 0x1\n    return-void")
        fun describe(old: SmaliModel, new: SmaliModel) = SmaliChanges.describe(old, new)

        assertEquals(listOf("greet(): +1"), describe(model("Foo" to foo), model("Foo" to changed)))
        assertEquals("a shifted source line", listOf("only .line numbers"), describe(model("Foo" to foo), model("Foo" to foo.replace(".line 3", ".line 5"))))
        assertEquals(listOf("new class Foo\$Bar"), describe(model("Foo" to foo), model("Foo" to foo, "Foo\$Bar" to ".class LFoo\$Bar;")))
        assertEquals(listOf("removed class Foo\$Bar"), describe(model("Foo" to foo, "Foo\$Bar" to ".class LFoo\$Bar;"), model("Foo" to foo)))
        assertEquals(listOf("new method other()", "removed field count"), describe(model("Foo" to foo),
                model("Foo" to foo.replace(".field private count:I", ".method other()V\n.end method"))))
        assertEquals(listOf("Foo changed"), describe(model("Foo" to foo), model("Foo" to foo.replace("Ljava/lang/Object;", "LBase;"))))

        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        fun version(apiLevel: Int, code: String) =
                SmaliHistory.Version(SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", code.trimIndent())), apiLevel), LocalTime.of(14, 5, 9))
        assertEquals("greet(): +1", SmaliHistory.describe(version(24, foo), version(24, changed)))
        assertEquals("API 24 → API 21: greet(): +1", SmaliHistory.describe(version(24, foo), version(21, changed)))
        assertEquals("API 24 → API 21: same code", SmaliHistory.describe(version(24, foo), version(21, foo)))
        val many = foo.replace(".field private count:I", (1..5).joinToString("\n") { ".field f$it:I" })
        assertEquals("new field f1, new field f2, new field f3 +3 more", SmaliHistory.describe(version(24, foo), version(24, many)))
        assertEquals("14:05:09 · API 24", version(24, foo).label)
    }

    fun `test editor actions depend on the state of the code`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        fun presentation(actionId: String, file: VirtualFile): Presentation {
            val action = ActionManager.getInstance().getAction(actionId)
            val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(CommonDataKeys.VIRTUAL_FILE, file).build()
            return TestActionEvent.createTestEvent(action, context).also { action.update(it) }.presentation
        }
        val first = SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", "first")), 24)
        SmaliHistory.getInstance(project).record(first)
        assertFalse("a single version has no history", presentation("java2smali.History", first).isEnabled)
        assertTrue(presentation("java2smali.CompareApiLevels", first).isEnabled)
        assertEquals("Show in Tab", presentation("java2smali.ToggleSideBySide", first).text)

        val second = SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", "second")), 21)
        SmaliHistory.getInstance(project).record(second)
        assertTrue(presentation("java2smali.History", second).isEnabled)

        // comparing with another API level would mix up both changes
        val stale = SmaliVirtualFile(source, "class Foo { int a; }", listOf(SmaliClass("Foo", "stale")), 24)
        assertFalse(presentation("java2smali.CompareApiLevels", stale).isEnabled)

        assertFalse("only for smali code", presentation("java2smali.SaveToDirectory", source).isVisible)
    }

    fun `test history diff has a step per change`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        val versions = listOf(24 to "first", 21 to "second", 21 to "third").mapIndexed { i, (apiLevel, code) ->
            SmaliHistory.Version(SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", code)), apiLevel), LocalTime.of(14, 0, i))
        }

        val requests = SmaliCompare.createHistoryRequests(project, versions)
        assertEquals(listOf("Foo.smali: API 24 → API 21: Foo changed", "Foo.smali: Foo changed"), requests.map { it.title })
        assertEquals(listOf("14:00:01 · API 21", "14:00:02 · API 21"), requests[1].contentTitles)
        assertEquals(listOf("second", "third"), requests[1].contents.map { (it as DocumentContent).document.text })
    }

    private fun banner(smali: SmaliVirtualFile): SmaliBanner {
        myFixture.openFileInEditor(smali)
        try {
            return SmaliNotificationProvider().collectNotificationData(project, smali)!!
                    .apply(FileEditorManager.getInstance(project).getSelectedEditor(smali)!!) as SmaliBanner
        } finally {
            FileEditorManager.getInstance(project).closeFile(smali)
        }
    }

    private fun links(banner: EditorNotificationPanel) = UIUtil.findComponentsOfType(banner, HyperlinkLabel::class.java).map { it.text } +
            UIUtil.findComponentsOfType(banner, DropDownLink::class.java).map { it.text }

    fun `test classes are separated and collapsible`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        val smali = SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", "first\n"), SmaliClass("Foo\$Bar", "second\n")))
        myFixture.openFileInEditor(smali)
        val editor = myFixture.editor

        fun foldedTexts() = editor.foldingModel.allFoldRegions.map { editor.document.getText(it.textRange) }
        assertEquals(listOf("\nfirst", "\nsecond"), foldedTexts())
        assertEquals(1, editor.markupModel.allHighlighters.count { it.lineSeparatorColor != null })
        val boldTexts = editor.markupModel.allHighlighters.filter { it.getTextAttributes(editor.colorsScheme)?.fontType == Font.BOLD }
                .map { editor.document.getText(it.textRange) }
        assertEquals(setOf("Foo", "Foo\$Bar"), boldTexts.toSet())

        // the IDE's own folding and highlighting must not remove the regions
        CodeFoldingManager.getInstance(project).updateFoldRegions(editor)
        myFixture.doHighlighting()
        assertEquals(listOf("\nfirst", "\nsecond"), foldedTexts())
    }

    fun `test caret highlights the matching code until the source changes`() {
        val text = "class Foo {\n  int a = 1;\n  int b = 2;\n}"
        val source = myFixture.configureByText("Foo.java", text).virtualFile
        val sourceEditor = myFixture.editor
        val smali = SmaliVirtualFile(source, text, listOf(SmaliClass("Foo", """
            .class LFoo;
            .source "Foo.java"
            .method a()V
                .line 2
                nop
                .line 3
                return-void
            .end method
            """.trimIndent())))
        myFixture.openFileInEditor(smali)
        val smaliEditor = myFixture.editor

        fun highlightedLines(editor: Editor) = editor.markupModel.allHighlighters
                .filter { it.textAttributesKey == EditorColors.IDENTIFIER_UNDER_CARET_ATTRIBUTES }
                .map { editor.document.getLineNumber(it.startOffset)..editor.document.getLineNumber(it.endOffset) }

        sourceEditor.caretModel.moveToLogicalPosition(LogicalPosition(2, 0))
        assertEquals(listOf(5..6), highlightedLines(smaliEditor))
        assertEquals(listOf(2..2), highlightedLines(sourceEditor))

        smaliEditor.caretModel.moveToLogicalPosition(LogicalPosition(4, 0))
        assertEquals(listOf(3..4), highlightedLines(smaliEditor))
        assertEquals(listOf(1..1), highlightedLines(sourceEditor))

        assertFalse(smali.isStale)
        WriteCommandAction.runWriteCommandAction(project) { sourceEditor.document.insertString(0, "\n") }
        assertTrue(smali.isStale)
        sourceEditor.caretModel.moveToLogicalPosition(LogicalPosition(1, 0))
        assertEmpty(highlightedLines(smaliEditor))
        assertEmpty(highlightedLines(sourceEditor))

        WriteCommandAction.runWriteCommandAction(project) { sourceEditor.document.deleteString(0, 1) }
        assertFalse(smali.isStale)
        sourceEditor.caretModel.moveToLogicalPosition(LogicalPosition(2, 0))
        assertEquals(listOf(5..6), highlightedLines(smaliEditor))
        FileEditorManager.getInstance(project).closeFile(smali)
    }

    fun `test helper classes and metadata are collapsed`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        val main = ".class LFoo;\n.source \"Foo.java\"\n.annotation runtime Lkotlin/Metadata;\n.end annotation"
        val helper = ".class LFoo\$0;\n.source \"D8\$\$SyntheticClass\""
        myFixture.openFileInEditor(SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", main), SmaliClass("Foo\$0", helper))))
        CodeFoldingManager.getInstance(project).updateFoldRegions(myFixture.editor)

        assertEquals(listOf(true, false, false), myFixture.editor.foldingModel.allFoldRegions.map { it.isExpanded })
    }

    fun `test smali is highlighted`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        myFixture.openFileInEditor(SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", ".class LFoo;\n"))))

        val tokens = myFixture.editor.highlighter.createIterator(0)
        assertEquals(SmaliTokenType.DIRECTIVE, tokens.tokenType)
        assertTrue(SmaliTokenType.DIRECTIVE.color in tokens.textAttributesKeys)
        // .smali files in general are left to other plugins
        assertTrue(FileTypeManager.getInstance().getFileTypeByFileName("Foo.smali") is UnknownFileType)
    }

    fun `test hover shows the explanation`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        myFixture.openFileInEditor(SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", ".class LFoo;\n.method a()V\n    return-void\n.end method"))))
        val offset = myFixture.editor.document.text.indexOf("return-void") + 2

        val targets = IdeDocumentationTargetProvider.getInstance(project).documentationTargets(myFixture.editor, myFixture.file, offset)
        // the text itself is tested in SmaliDocsTest, the documentation result has no getter for it
        assertEquals("return-void", targets.single().computePresentation().presentableText)
        assertNotNull(targets.single().computeDocumentation())
    }

    fun `test navigation to the project and within the smali code`() {
        myFixture.addFileToProject("com/example/Other.java", "package com.example; public class Other { int count; void run(int i) {} void run(String s, int i) {} }")
        val source = myFixture.configureByText("Foo.java", "package com.example; class Foo { void greet() {} }").virtualFile
        val smali = """
            .class Lcom/example/Foo;
            .source "Foo.java"

            .method greet()V
                .registers 2
                if-eqz p0, :cond_0
                iget v0, p1, Lcom/example/Other;->count:I
                invoke-virtual {p1, v0}, Lcom/example/Other;->run(Ljava/lang/String;I)V
                :cond_0
                return-void
            .end method
        """.trimIndent()
        myFixture.openFileInEditor(SmaliVirtualFile(source, "package com.example; class Foo { void greet() {} }", listOf(SmaliClass("Foo", smali))))
        val text = myFixture.editor.document.text

        fun targets(token: String, occurrence: Int = 0): List<PsiElement> {
            var offset = -1
            repeat(occurrence + 1) { offset = text.indexOf(token, offset + 1) }
            return SmaliGotoDeclarationHandler().getGotoDeclarationTargets(null, offset + 1, myFixture.editor)?.toList() ?: emptyList()
        }

        val run = targets("run").single() as PsiMethod
        assertEquals("run(String s, int i)", run.name + run.parameterList.text)
        assertEquals("count", (targets("count").single() as PsiField).name)
        assertEquals("Other", (targets("Lcom/example/Other;").single() as PsiClass).name)
        assertEquals("greet", (targets("greet").single() as PsiMethod).name)

        myFixture.editor.caretModel.moveToOffset(text.indexOf(":cond_0") + 1)
        myFixture.performEditorAction(IdeActions.ACTION_GOTO_DECLARATION)
        assertEquals(text.indexOf(":cond_0", text.indexOf(":cond_0") + 1), myFixture.editor.caretModel.offset)

        // the IDE knows the range of the token, e.g. to underline it on Ctrl/Cmd+hover
        assertEquals("count", myFixture.file.findElementAt(text.indexOf("count") + 1)!!.text)
    }

    fun `test navigation from R fields to their resources`() {
        myFixture.addFileToProject("res/values/strings.xml", """
            <resources>
                <string name="total">Total</string>
                <style name="Theme.App" />
                <declare-styleable name="Hello"><attr name="size" format="dimension" /></declare-styleable>
                <item type="id" name="spare" />
            </resources>
        """.trimIndent())
        myFixture.addFileToProject("res/values-de/strings.xml", "<resources><string name=\"total\">Summe</string></resources>")
        val layout = "<LinearLayout xmlns:android=\"http://schemas.android.com/apk/res/android\"><TextView android:id=\"@+id/total\" /></LinearLayout>"
        myFixture.addFileToProject("res/layout/activity_main.xml", layout)
        myFixture.addFileToProject("res/layout-land/activity_main.xml", "<LinearLayout />")
        // not in a folder of resources
        myFixture.addFileToProject("docs/activity_main.xml", "<doc><string name=\"total\" /></doc>")
        val source = myFixture.configureByText("Foo.java", "package com.example; class Foo {}").virtualFile
        val smali = """
            .class Lcom/example/Foo;
            .method static a()V
                .registers 1
                sget v0, Lcom/example/R${'$'}string;->total:I
                sget v0, Lcom/example/R${'$'}layout;->activity_main:I
                sget v0, Lcom/example/R${'$'}id;->total:I
                sget v0, Lcom/example/R${'$'}id;->spare:I
                sget v0, Lcom/example/R${'$'}style;->Theme_App:I
                sget-object v0, Lcom/example/R${'$'}styleable;->Hello:[I
                sget v0, Lcom/example/R${'$'}string;->missing:I
                return-void
            .end method
        """.trimIndent()
        myFixture.openFileInEditor(SmaliVirtualFile(source, "package com.example; class Foo {}", listOf(SmaliClass("Foo", smali))))
        val text = myFixture.editor.document.text

        /** Where each target is: its folder and the text of the element, or the file name for a file. */
        fun targets(line: String): List<String> {
            val offset = text.indexOf(line) + line.lastIndexOf("->") + 3
            val targets = SmaliGotoDeclarationHandler().getGotoDeclarationTargets(null, offset, myFixture.editor)?.toList() ?: emptyList()
            return targets.map { target ->
                val file = target.containingFile.virtualFile
                file.parent.name + "/" + if (target is PsiFile) file.name else target.text
            }.sorted()
        }

        assertEquals(listOf("values-de/\"total\"", "values/\"total\""), targets("sget v0, Lcom/example/R\$string;->total:I"))
        assertEquals(listOf("layout-land/activity_main.xml", "layout/activity_main.xml"), targets("sget v0, Lcom/example/R\$layout;->activity_main:I"))
        assertEquals(listOf("layout/\"@+id/total\""), targets("sget v0, Lcom/example/R\$id;->total:I"))
        assertEquals(listOf("values/\"spare\""), targets("sget v0, Lcom/example/R\$id;->spare:I"))
        assertEquals(listOf("values/\"Theme.App\""), targets("sget v0, Lcom/example/R\$style;->Theme_App:I"))
        assertEquals(listOf("values/\"Hello\""), targets("sget-object v0, Lcom/example/R\$styleable;->Hello:[I"))
        // neither a resource nor a class of the project
        assertEquals(emptyList<String>(), targets("sget v0, Lcom/example/R\$string;->missing:I"))
    }

    fun `test register occurrences are highlighted`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        val smali = ".class LFoo;\n.method static a(I)V\n    .registers 2\n    move v0, p0\n    return v1\n.end method"
        myFixture.openFileInEditor(SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", smali))))
        myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf("p0") + 1)

        val highlighted = myFixture.editor.markupModel.allHighlighters
                .filter { it.textAttributesKey == EditorColors.SEARCH_RESULT_ATTRIBUTES }
                .map { myFixture.editor.document.getText(it.textRange) }
        assertEquals(listOf("p0", "v1"), highlighted.sorted())
    }

    fun `test structure view`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        val main = ".class LFoo;\n.field private count:I\n.method public greet(Ljava/lang/String;[I)Ljava/util/List;\n    return-void\n.end method"
        val helper = ".class LFoo\$0;\n.source \"D8\$\$SyntheticClass\""
        val smali = SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", main), SmaliClass("Foo\$0", helper)))
        myFixture.openFileInEditor(smali)

        val builder = LanguageStructureViewBuilder.getInstance().getStructureViewBuilder(myFixture.file) as TreeBasedStructureViewBuilder
        val model = builder.createStructureViewModel(myFixture.editor)
        fun TreeElement.texts(): List<String> = children.map { child ->
            val presentation = child.presentation
            presentation.presentableText + (presentation.locationString?.let { " ($it)" } ?: "") +
                    child.texts().let { if (it.isEmpty()) "" else " $it" }
        }
        assertEquals(listOf("Foo [count: int, greet(String, int[]): List]", "Foo\$0 (generated by D8)"), model.root.texts())

        myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf("return-void"))
        assertEquals("greet(String, int[]): List", (model.currentEditorElement as TreeElement).presentation.presentableText)
        Disposer.dispose(model)
    }

    fun `test single class has no header`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        val smali = SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", "only\n")))
        myFixture.openFileInEditor(smali)

        assertEquals("only", VfsUtil.loadText(smali))
        assertEmpty(myFixture.editor.foldingModel.allFoldRegions)
    }

    fun `test save creates one file per class`() {
        val source = myFixture.configureByText("Foo.java", "class Foo {}").virtualFile
        val directory: VirtualFile = myFixture.tempDirFixture.findOrCreateDir("smali")
        SmaliVirtualFile(source, "class Foo {}", listOf(SmaliClass("Foo", "first"), SmaliClass("Foo\$Bar", "second"))).saveTo(directory)

        assertEquals(
                mapOf("Foo.smali" to "first", "Foo\$Bar.smali" to "second"),
                directory.children.associate { it.name to VfsUtil.loadText(it) })
    }

    fun `test kotlin modifiers and annotations are colored in the docs`() {
        val kotlin = Language.findLanguageByID("kotlin")!!
        val styles = Regex("<span style=\"([^\"]*)\">([^<]*)</span>")
                .findAll(SourceHighlighting.toHtml(project, kotlin, "@Throws(IOException::class)\nprivate suspend fun load(data: Int): Int"))
                .associate { it.groupValues[2] to it.groupValues[1] }
        val keyword = styles.getValue("fun")
        assertTrue(keyword, keyword.isNotEmpty())
        assertEquals(keyword, styles["private"])
        assertEquals(keyword, styles["suspend"])
        assertFalse(keyword == styles["data"])
        assertFalse(keyword == styles["Throws"] || styles["Throws"].isNullOrEmpty())
        // line breaks and spaces survive in the documentation
        val lines = SourceHighlighting.toHtml(project, kotlin, "class A {\n    fun b()\n}")
        assertTrue(lines, "<br>&#32;&#32;&#32;&#32;" in lines && '\n' !in lines)
    }

    private fun classNames(fileName: String, text: String): List<String> =
            CompiledClassFinder.getClassNames(myFixture.configureByText(fileName, text) as PsiClassOwner)
}
