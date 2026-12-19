package org.ollide.java2smali

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.sdk.ui.remote.Component
import com.intellij.driver.sdk.invokeAction
import com.intellij.driver.sdk.openFile
import com.intellij.driver.sdk.setupOrDetectSdk
import com.intellij.driver.sdk.singleProject
import com.intellij.driver.sdk.ui.Finder
import com.intellij.driver.sdk.ui.ui
import com.intellij.driver.sdk.ui.components.JEditorUiComponent
import com.intellij.driver.sdk.ui.components.JListUiComponent
import com.intellij.driver.sdk.ui.components.ideFrame
import com.intellij.driver.sdk.waitFor
import com.intellij.driver.sdk.waitForIndicators
import com.intellij.ide.starter.driver.engine.runIdeWithDriver
import com.intellij.ide.starter.ide.IdeProductProvider
import com.intellij.ide.starter.models.TestCase
import com.intellij.ide.starter.project.LocalProjectInfo
import com.intellij.ide.starter.runner.Starter
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readLines
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Starts a real IDE with the built plugin, converts a Java file and checks the smali viewer:
 * the side-by-side editor, the banner and its menu, hover docs, navigation, the structure popup, changing the API level and comparing,
 * that the module is only built again after the source has changed, and the history.
 * Run with `./gradlew testUi`. The detailed behavior is tested in the headless tests.
 * With `-PuiTestIde=<path>`, [AndroidStudioUiTest] runs instead.
 */
class SmaliViewerUiTest {

    @TempDir
    lateinit var projectDir: Path

    @Test
    fun `convert a java file and use the smali viewer`() {
        assumeTrue(System.getProperty("ui.test.ide") == null, "runs in IntelliJ IDEA")
        createProject()
        val context = Starter.newContext("smaliViewer", TestCase(IdeProductProvider.IC, LocalProjectInfo(projectDir))
                .withVersion(checkNotNull(System.getProperty("ide.test.version")) { "run with ./gradlew testUi" }))
                .apply {
                    pluginConfigurator.installPluginFromPath(Path.of(checkNotNull(System.getProperty("path.to.build.plugin"))))
                    applyVMOptionsPatch {
                        addSystemProperty("idea.trust.all.projects", true)
                        addSystemProperty("ide.show.tips.on.startup.default.value", false)
                    }
                }
        val log = context.paths.testHome.resolve("log/idea.log")
        fun buildsSoFar() = log.readLines().count { "Building module 'sample' for Hello.java" in it }
        context.runIdeWithDriver()
                .useDriverAndCloseIde {
                    waitForIndicators(5.minutes)
                    setupOrDetectSdk(singleProject(), "testJdk", "JavaSDK", System.getProperty("java.home"))
                    waitForIndicators(5.minutes)
                    openFile("src/com/example/Hello.java")

                    ideFrame {
                        val source = editor("Hello.java")
                        // the log is kept between runs
                        val earlierBuilds = buildsSoFar()
                        fun builds() = buildsSoFar() - earlierBuilds
                        invokeAction("generateSmaliCode", component = source.component)

                        // the smali code opens read-only beside the source
                        val smali = waitFor("the smali editor", timeout = 2.minutes, getter = { editors().find { it.fileName == "Hello.smali" } }) { it != null }!!
                        assertTrue(smali.text.startsWith(".class public Lcom/example/Hello;"), smali.text)
                        assertTrue(smali.text.contains(".method public greet(Ljava/lang/String;)Ljava/lang/String;"), smali.text)
                        assertTrue(!cast(smali.editor.getVirtualFile(), WritableFile::class).isWritable(), "the smali file is read-only")
                        assertTrue(editor("Hello.java").isVisible(), "the source stays visible")
                        waitContainsText("API 24", timeout = 15.seconds)
                        // the IDE's reader mode is for read-only code you might want to edit, not for generated code
                        assertTrue(!hasSubtext("Reader Mode"), "the smali editor is not in reader mode")

                        // hover docs explain an instruction
                        smali.moveCaretToOffset(smali.text.indexOf("return-object") + 2)
                        invokeAction("QuickJavaDoc", component = smali.component)
                        waitForPopup("Returns")

                        // a label jumps to its definition
                        val text = smali.text
                        val label = Regex(":cond_\\d+").find(text)!!.value
                        smali.moveCaretToOffset(text.indexOf(label) + 1)
                        invokeAction("GotoDeclaration", component = smali.component)
                        val definition = text.indexOf(label, text.indexOf(label) + 1)
                        waitFor("the caret at the label definition", timeout = 15.seconds) {
                            smali.editor.getCaretModel().getLogicalPosition().getLine() == lineOf(text, definition)
                        }

                        // a method reference jumps to the source
                        smali.moveCaretToOffset(text.indexOf("greet(") + 1)
                        invokeAction("GotoDeclaration", component = smali.component)
                        // not checking the focus, which depends on the OS, e.g. when another window is active
                        waitFor("the caret in the source method", timeout = 15.seconds) {
                            editor("Hello.java").editor.getCaretModel().getLogicalPosition().getLine() == 5
                        }

                        // the structure popup lists the members
                        invokeAction("FileStructurePopup", component = smali.component)
                        waitForPopup("greet")

                        // another API level regenerates the code
                        clickDropDownLink("API 24")
                        chooseApiLevel("Minimum API Level", 21)
                        waitFor("the code for API 21", timeout = 2.minutes) { x { byVisibleText("API 21") }.present() }
                        assertTrue(builds() == 1, "the unchanged source is not built again")

                        // two API levels are compared in the diff view; the action of the banner's "⋮" menu and the context menu,
                        // run directly, as the icon of the menu only reacts to the mouse
                        invokeAction("java2smali.CompareApiLevels", component = editor("Hello.smali").component)
                        chooseApiLevel("Compare with", 24)
                        waitForDiffWindow("Hello.smali: API 21 vs API 24", "API 21 · Android 5.0", "API 24 · Android 7.0")

                        // after a change of the source, the banner offers to regenerate the code
                        openFile("src/com/example/Hello.java")
                        val java = editor("Hello.java")
                        java.text = java.text.replace("\"Hello \"", "\"Hi \"")
                        clickLink("Regenerate")
                        waitFor("the regenerated code", timeout = 2.minutes) {
                            editors().filter { it.fileName == "Hello.smali" }.any { "const-string v1, \"Hi \"" in it.text }
                        }
                        assertTrue(builds() == 2, "the changed source is built")

                        // the history lists what each change did, newest first
                        invokeAction("java2smali.History", component = editor("Hello.smali").component)
                        chooseItem("Changes of Hello.smali") { 0 }
                        waitForDiffWindow("Hello.smali: greet(): +1 −1", "· API 21")
                    }
                }
    }

    private fun Finder.editors() = xx(JEditorUiComponent::class.java) { byType("com.intellij.openapi.editor.impl.EditorComponentImpl") }.list()

    private fun Finder.editor(fileName: String) =
            waitFor("the editor of $fileName", timeout = 15.seconds, getter = { editors().find { it.fileName == fileName } }) { it != null }!!

    private fun Finder.waitForPopup(text: String) = waitFor("a popup containing '$text'", timeout = 15.seconds,
            getter = { xx("//div[@class='HeavyWeightWindow']").list().find { it.hasSubtext(text) } }) { it != null }!!

    /** Mouse and keyboard input needs the Accessibility permission on macOS, so links and lists are used directly. */
    private fun Finder.onEdt(code: Driver.() -> Unit) = driver.withContext(OnDispatcher.EDT) { code() }

    /**
     * The diff is shown in a window of its own. The IDE puts the name of the project in front of the title.
     * The main window is excluded, as its title contains the diff's title if the diff is shown in a tab.
     */
    private fun Finder.waitForDiffWindow(title: String, vararg texts: String) {
        val window = driver.ui.x { and(contains(byTitle(title)), not(byJavaClass("com.intellij.openapi.wm.impl.IdeFrameImpl"))) }
        waitFor("the window '$title' with ${texts.toList()}", timeout = 2.minutes) { window.present() && texts.all { window.hasSubtext(it) } }
    }

    private fun Finder.clickLink(text: String) {
        val link = x { byVisibleText(text) }
        waitFor("the link '$text'", timeout = 15.seconds) { link.present() }
        onEdt { cast(link.component, HyperlinkLabelRef::class).doClick() }
    }

    private fun Finder.clickDropDownLink(text: String) {
        val link = x { byVisibleText(text) }
        waitFor("the drop-down link '$text'", timeout = 15.seconds) { link.present() }
        onEdt { cast(link.component, ButtonRef::class).doClick() }
    }

    // the driver reads the items cut off, e.g. "API 24 · Android ..."
    private fun Finder.chooseApiLevel(popupTitle: String, level: Int) = chooseItem(popupTitle) { items -> items.indexOfFirst { it.startsWith("API $level ") } }

    private fun Finder.chooseItem(popupTitle: String, index: (List<String>) -> Int) {
        val list = waitForPopup(popupTitle).x(JListUiComponent::class.java) { byType("com.intellij.ui.components.JBList") }
        val items = list.items
        val chosen = index(items)
        assertTrue(chosen in items.indices, "the item to choose in $items")
        onEdt {
            cast(list.component, JListRef::class).setSelectedIndex(chosen)
            utility(PopupUtilRef::class).getPopupContainerFor(list.component).handleSelect(true)
        }
    }

    private val JEditorUiComponent.fileName get() = editor.getVirtualFile().getName()

    private fun lineOf(text: String, offset: Int) = text.substring(0, offset).count { it == '\n' }

    private fun assertTrue(condition: Boolean, message: String) = check(condition) { message }

    /** A plain IDEA project with one module, so no build tool needs to be downloaded. */
    private fun createProject() {
        fun write(path: String, text: String) = projectDir.resolve(path).apply { parent.createDirectories() }.writeText(text.trimIndent())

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
              </component>
            </module>
        """)
        write("src/com/example/Hello.java", """
            package com.example;

            public class Hello {
                private int count;

                public String greet(String name) {
                    if (name == null) {
                        return "nobody";
                    }
                    count++;
                    return "Hello " + name;
                }
            }
        """)
    }
}

@Remote("com.intellij.openapi.vfs.VirtualFile")
private interface WritableFile {
    fun isWritable(): Boolean
}

@Remote("com.intellij.ui.HyperlinkLabel")
private interface HyperlinkLabelRef {
    fun doClick()
}

@Remote("javax.swing.AbstractButton")
private interface ButtonRef {
    fun doClick()
}

@Remote("javax.swing.JList")
private interface JListRef {
    fun setSelectedIndex(index: Int)
}

@Remote("com.intellij.openapi.ui.popup.util.PopupUtil")
private interface PopupUtilRef {
    /** The popup of the API levels is a list popup. */
    fun getPopupContainerFor(component: Component): ListPopupRef
}

@Remote("com.intellij.ui.popup.list.ListPopupImpl")
private interface ListPopupRef {
    fun handleSelect(handleFinalChoices: Boolean)
}
