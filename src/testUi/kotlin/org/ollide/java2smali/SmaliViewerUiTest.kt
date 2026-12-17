package org.ollide.java2smali

import com.intellij.driver.client.Remote
import com.intellij.driver.sdk.invokeAction
import com.intellij.driver.sdk.openFile
import com.intellij.driver.sdk.setupOrDetectSdk
import com.intellij.driver.sdk.singleProject
import com.intellij.driver.sdk.ui.Finder
import com.intellij.driver.sdk.ui.components.JEditorUiComponent
import com.intellij.driver.sdk.ui.components.ideFrame
import com.intellij.driver.sdk.waitFor
import com.intellij.driver.sdk.waitForIndicators
import com.intellij.ide.starter.driver.engine.runIdeWithDriver
import com.intellij.ide.starter.ide.IdeProductProvider
import com.intellij.ide.starter.models.TestCase
import com.intellij.ide.starter.project.LocalProjectInfo
import com.intellij.ide.starter.runner.Starter
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Starts a real IDE with the built plugin, converts a Java file and checks the smali viewer:
 * the side-by-side editor, the banner, hover docs, navigation and the structure popup.
 * Run with `./gradlew testUi`. The detailed behavior is tested in the headless tests.
 */
class SmaliViewerUiTest {

    @TempDir
    lateinit var projectDir: Path

    @Test
    fun `convert a java file and use the smali viewer`() {
        createProject()
        Starter.newContext("smaliViewer", TestCase(IdeProductProvider.IC, LocalProjectInfo(projectDir))
                .withVersion(checkNotNull(System.getProperty("ide.test.version")) { "run with ./gradlew testUi" }))
                .apply {
                    pluginConfigurator.installPluginFromPath(Path.of(checkNotNull(System.getProperty("path.to.build.plugin"))))
                    applyVMOptionsPatch {
                        addSystemProperty("idea.trust.all.projects", true)
                        addSystemProperty("ide.show.tips.on.startup.default.value", false)
                    }
                }
                .runIdeWithDriver()
                .useDriverAndCloseIde {
                    waitForIndicators(5.minutes)
                    setupOrDetectSdk(singleProject(), "testJdk", "JavaSDK", System.getProperty("java.home"))
                    waitForIndicators(5.minutes)
                    openFile("src/com/example/Hello.java")

                    ideFrame {
                        val source = editor("Hello.java")
                        invokeAction("generateSmaliCode", component = source.component)

                        // the smali code opens read-only beside the source
                        val smali = waitFor("the smali editor", timeout = 2.minutes, getter = { editors().find { it.fileName == "Hello.smali" } }) { it != null }!!
                        assertTrue(smali.text.startsWith(".class public Lcom/example/Hello;"), smali.text)
                        assertTrue(smali.text.contains(".method public greet(Ljava/lang/String;)Ljava/lang/String;"), smali.text)
                        assertTrue(!cast(smali.editor.getVirtualFile(), WritableFile::class).isWritable(), "the smali file is read-only")
                        assertTrue(editor("Hello.java").isVisible(), "the source stays visible")
                        waitContainsText("Save to directory…", timeout = 15.seconds)
                        // the IDE's reader mode is for read-only code you might want to edit, not for generated code
                        assertTrue(!hasSubtext("Reader Mode"), "the smali editor is not in reader mode")

                        // hover docs explain an instruction
                        smali.moveCaretToOffset(smali.text.indexOf("return-object") + 2)
                        invokeAction("QuickJavaDoc", component = smali.component)
                        waitForPopup("Returns")
                        smali.keyboard { escape() }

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
                        waitFor("the caret in the source method", timeout = 15.seconds) {
                            val java = editor("Hello.java")
                            java.hasFocus() && java.editor.getCaretModel().getLogicalPosition().getLine() == 5
                        }

                        // the structure popup lists the members
                        invokeAction("FileStructurePopup", component = smali.component)
                        waitForPopup("greet")
                        smali.keyboard { escape() }
                    }
                }
    }

    private fun Finder.editors() = xx(JEditorUiComponent::class.java) { byType("com.intellij.openapi.editor.impl.EditorComponentImpl") }.list()

    private fun Finder.editor(fileName: String) =
            waitFor("the editor of $fileName", timeout = 15.seconds, getter = { editors().find { it.fileName == fileName } }) { it != null }!!

    private fun Finder.waitForPopup(text: String) = waitFor("a popup containing '$text'", timeout = 15.seconds) {
        xx("//div[@class='HeavyWeightWindow']").list().any { it.hasSubtext(text) }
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
