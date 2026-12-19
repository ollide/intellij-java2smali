package org.ollide.java2smali

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.sdk.Document
import com.intellij.driver.sdk.invokeAction
import com.intellij.driver.sdk.openFile
import com.intellij.driver.sdk.setupOrDetectSdk
import com.intellij.driver.sdk.singleProject
import com.intellij.driver.sdk.ui.remote.Component
import com.intellij.driver.sdk.waitFor
import com.intellij.driver.sdk.waitForIndicators
import com.intellij.ide.starter.driver.engine.runIdeWithDriver
import com.intellij.ide.starter.ide.IdeProductProvider
import com.intellij.ide.starter.ide.installer.ExistingIdeInstaller
import com.intellij.ide.starter.models.TestCase
import com.intellij.ide.starter.project.LocalProjectInfo
import com.intellij.ide.starter.runner.Starter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Starts an installed Android Studio with the built plugin, converts a Java and a Kotlin file and checks the smali editor and its hover docs.
 * Run with `./gradlew testUi -PuiTestIde=<path to Android Studio.app>`; the IDE gets its own settings.
 * Android Studio's test driver lacks a library which the UI finder needs, so unlike [SmaliViewerUiTest] this test only makes remote calls.
 * The rendered docs are saved as PNG files in the test's log folder.
 */
class AndroidStudioUiTest {

    @TempDir
    lateinit var projectDir: Path

    @Test
    fun `convert java and kotlin files in android studio`() {
        val installed = System.getProperty("ui.test.ide")
        assumeTrue(installed != null, "runs with -PuiTestIde=<path>")
        createProject()
        val testCase = TestCase(IdeProductProvider.AI.copy(getInstaller = { ExistingIdeInstaller(Path.of(installed)) }), LocalProjectInfo(projectDir))
        val context = Starter.newContext("smaliAndroidStudio", testCase).apply {
            pluginConfigurator.installPluginFromPath(Path.of(checkNotNull(System.getProperty("path.to.build.plugin"))))
            applyVMOptionsPatch {
                addSystemProperty("idea.trust.all.projects", true)
                addSystemProperty("ide.show.tips.on.startup.default.value", false)
            }
        }
        val pictures = context.paths.testHome.resolve("log/docs").createDirectories()
        context.runIdeWithDriver().useDriverAndCloseIde {
            waitForIndicators(5.minutes)
            setupOrDetectSdk(singleProject(), "testJdk", "JavaSDK", System.getProperty("java.home"))
            waitForIndicators(5.minutes)

            // Java
            val javaSmali = convert("src/com/example/Hello.java", "Hello.smali")
            // Android Studio has a smali plugin of its own, the viewer must keep its file type
            assertEquals("java2smali", withContext(OnDispatcher.EDT) { javaSmali.getVirtualFile().getFileType().getName() })
            val greet = hover(javaSmali, "invoke-virtual", pictures.resolve("java-call.png"))
            assertTrue("name.length()" in greet || "StringBuilder" in greet, greet)

            // Kotlin
            val kotlinSmali = convert("src/com/example/Shop.kt", "Shop.smali")
            // Kotlin's metadata is folded
            val folds = withContext(OnDispatcher.EDT) {
                kotlinSmali.getFoldingModel().getAllFoldRegions().map { "${it.getPlaceholderText()}:${it.isExpanded()}" }
            }
            assertTrue("# Kotlin metadata …:false" in folds, folds.toString())
            val call = hover(kotlinSmali, "Lcom/example/Shop;->describe\$default(", pictures.resolve("kotlin-default-arguments.png"))
            assertTrue("describe(item, upper = true)" in call, call)
            val metadata = hover(kotlinSmali, ".annotation runtime Lkotlin/Metadata;", pictures.resolve("kotlin-metadata.png"),
                    after = ".class public final Lcom/example/Shop;")
            assertTrue("suspend" in metadata && "fun" in metadata, metadata)
        }
    }

    /** Opens [source], runs Show Smali in it and returns the editor of [smaliName]. */
    private fun Driver.convert(source: String, smaliName: String): EditorRef {
        openFile(source)
        val sourceName = source.substringAfterLast('/')
        val sourceEditor = waitFor("the editor of $sourceName", timeout = 30.seconds, getter = { textEditor(sourceName) }) { it != null }!!
        invokeAction("generateSmaliCode", now = false, component = withContext(OnDispatcher.EDT) { sourceEditor.getContentComponent() })
        return waitFor("the editor of $smaliName", timeout = 3.minutes, getter = { textEditor(smaliName) }) { it != null }!!
    }

    private fun Driver.textEditor(fileName: String): EditorRef? = withContext(OnDispatcher.EDT) {
        service(FileEditorManagerRef::class, singleProject()).getAllEditors()
                .filter { it.getFile()?.getName() == fileName }
                .firstNotNullOfOrNull { editor -> runCatching { cast(editor, TextEditorRef::class).getEditor() }.getOrNull() }
    }

    /**
     * Puts the caret on the first line which contains [text] (after a line which starts with [after]), opens the quick documentation,
     * saves the popup as [picture] and returns the text of the docs.
     */
    private fun Driver.hover(editor: EditorRef, text: String, picture: Path, after: String? = null): String {
        val lines = withContext(OnDispatcher.EDT) { editor.getDocument().getText() }.split('\n')
        val start = after?.let { prefix -> lines.indexOfFirst { it.trim().startsWith(prefix) } } ?: 0
        val index = (start until lines.size).first { text in lines[it] }
        val line = lines[index]
        val column = line.indexOf(line.trim().substringBefore(' '))
        withContext(OnDispatcher.EDT) { editor.getCaretModel().moveToOffset(lines.take(index).sumOf { it.length + 1 } + column + 1) }
        invokeAction("QuickJavaDoc", now = false, component = withContext(OnDispatcher.EDT) { editor.getContentComponent() })
        val popup = waitFor("the documentation popup", timeout = 20.seconds, getter = { popupWindow() }) { it != null }!!
        // the content loads and the popup resizes
        Thread.sleep(2500)
        return withContext(OnDispatcher.EDT) {
            val root = popup.getRootPane()
            val image = new(BufferedImageRef::class, root.getWidth() * 2, root.getHeight() * 2, 2)
            val graphics = image.createGraphics()
            graphics.scale(2.0, 2.0)
            root.printAll(graphics)
            graphics.dispose()
            utility(ImageIORef::class).write(image, "png", new(FileRef::class, picture.toString()))
            val html = editorPanes(root).joinToString("\n") { it.getText() }
            popup.dispose()
            html.replace(Regex("<[^>]+>"), "").replace("&gt;", ">").replace("&lt;", "<").replace("&amp;", "&")
        }
    }

    private fun Driver.popupWindow(): WindowRef? = withContext(OnDispatcher.EDT) {
        utility(WindowStatics::class).getWindows().lastOrNull { it.isVisible() && it.getClass().getName().endsWith("HeavyWeightWindow") }
    }

    private fun Driver.editorPanes(component: ContainerRef): List<EditorPaneRef> =
            if (component.getClass().getName().endsWith("EditorPane")) listOf(cast(component, EditorPaneRef::class))
            else component.getComponents().flatMap { editorPanes(it) }

    private fun createProject() {
        fun write(path: String, text: String) = projectDir.resolve(path).apply { parent.createDirectories() }.writeText(text.trimIndent())
        val stdlib = Path.of(KotlinVersion::class.java.protectionDomain.codeSource.location.toURI())
        write(".idea/misc.xml", """
            <project version="4">
              <component name="ProjectRootManager" version="2" languageLevel="JDK_17" project-jdk-name="testJdk" project-jdk-type="JavaSDK">
                <output url="file://${'$'}PROJECT_DIR${'$'}/out" />
              </component>
            </project>
        """)
        write(".idea/modules.xml", """
            <project version="4">
              <component name="ProjectModuleManager">
                <modules>
                  <module fileurl="file://${'$'}PROJECT_DIR${'$'}/sample.iml" filepath="${'$'}PROJECT_DIR${'$'}/sample.iml" />
                </modules>
              </component>
            </project>
        """)
        write("sample.iml", """
            <module type="JAVA_MODULE" version="4">
              <component name="NewModuleRootManager" inherit-compiler-output="true">
                <exclude-output />
                <content url="file://${'$'}MODULE_DIR${'$'}">
                  <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/src" isTestSource="false" />
                </content>
                <orderEntry type="inheritedJdk" />
                <orderEntry type="sourceFolder" forTests="false" />
                <orderEntry type="module-library">
                  <library name="KotlinStdlib">
                    <CLASSES>
                      <root url="jar://$stdlib!/" />
                    </CLASSES>
                    <JAVADOC />
                    <SOURCES />
                  </library>
                </orderEntry>
              </component>
            </module>
        """)
        write("src/com/example/Hello.java", """
            package com.example;

            public class Hello {
                public String greet(String name) {
                    return "Hello " + name + " (" + name.length() + ")";
                }
            }
        """)
        write("src/com/example/Shop.kt", """
            package com.example

            import kotlin.coroutines.resume
            import kotlin.coroutines.suspendCoroutine

            class Shop(private val prefix: String = "#") {
                fun describe(item: String?, suffix: String = "!", upper: Boolean = false): String {
                    val text = "${'$'}prefix${'$'}{item ?: "none"}${'$'}suffix"
                    return if (upper) text.uppercase() else text
                }

                fun label(item: String): String = describe(item, upper = true)

                suspend fun load(id: Int): Int = suspendCoroutine { it.resume(id * 2) }
            }
        """)
    }
}

@Remote("com.intellij.openapi.fileEditor.FileEditorManager")
private interface FileEditorManagerRef {
    fun getAllEditors(): Array<FileEditorRef>
}

@Remote("com.intellij.openapi.fileEditor.FileEditor")
private interface FileEditorRef {
    fun getFile(): VirtualFileRef?
}

@Remote("com.intellij.openapi.fileEditor.TextEditor")
private interface TextEditorRef {
    fun getEditor(): EditorRef
}

@Remote("com.intellij.openapi.editor.Editor")
private interface EditorRef {
    fun getDocument(): Document
    fun getCaretModel(): CaretRef
    fun getContentComponent(): Component
    fun getVirtualFile(): VirtualFileRef
    fun getFoldingModel(): FoldingModelRef
}

@Remote("com.intellij.openapi.editor.FoldingModel")
private interface FoldingModelRef {
    fun getAllFoldRegions(): Array<FoldRegionRef>
}

@Remote("com.intellij.openapi.editor.FoldRegion")
private interface FoldRegionRef {
    fun getPlaceholderText(): String
    fun isExpanded(): Boolean
}

@Remote("com.intellij.openapi.editor.CaretModel")
private interface CaretRef {
    fun moveToOffset(offset: Int)
}

@Remote("com.intellij.openapi.vfs.VirtualFile")
private interface VirtualFileRef {
    fun getName(): String
    fun getFileType(): FileTypeRef
}

@Remote("com.intellij.openapi.fileTypes.FileType")
private interface FileTypeRef {
    fun getName(): String
}

@Remote("java.lang.Class")
private interface ClassRef {
    fun getName(): String
}

@Remote("java.awt.Window")
private interface WindowStatics {
    fun getWindows(): Array<WindowRef>
}

@Remote("javax.swing.JWindow")
private interface WindowRef {
    fun isVisible(): Boolean
    fun getClass(): ClassRef
    fun getRootPane(): ContainerRef
    fun dispose()
}

@Remote("java.awt.Container")
private interface ContainerRef {
    fun getClass(): ClassRef
    fun getComponents(): Array<ContainerRef>
    fun getWidth(): Int
    fun getHeight(): Int
    fun printAll(graphics: Graphics2DRef)
}

@Remote("javax.swing.JEditorPane")
private interface EditorPaneRef {
    fun getText(): String
}

@Remote("java.awt.image.BufferedImage")
private interface BufferedImageRef {
    fun createGraphics(): Graphics2DRef
}

@Remote("java.awt.Graphics2D")
private interface Graphics2DRef {
    fun scale(sx: Double, sy: Double)
    fun dispose()
}

@Remote("javax.imageio.ImageIO")
private interface ImageIORef {
    fun write(image: BufferedImageRef, format: String, output: FileRef): Boolean
}

@Remote("java.io.File")
private interface FileRef
