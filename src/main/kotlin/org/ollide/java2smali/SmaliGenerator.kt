package org.ollide.java2smali

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiClassOwner
import com.intellij.psi.PsiManager
import com.intellij.task.ProjectTaskManager
import java.nio.file.Path
import java.util.concurrent.Callable

/** An expected failure. The message is shown to the user. */
class SmaliGenerationException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Builds the module of a source file, converts the file's classes to smali and shows the result. */
class SmaliGenerator private constructor(
        private val project: Project,
        private val module: Module,
        private val sourceFile: VirtualFile,
        private val sourceText: String,
) {

    /**
     * Project structures and builds vary a lot (Android, Gradle, Maven, plain IDEA modules),
     * so instead of compiling the single file, we trigger a general build of its module.
     */
    private fun run() {
        val taskManager = ProjectTaskManager.getInstance(project)
        val buildTask = taskManager.createModulesBuildTask(module, true, true, true)

        taskManager.run(buildTask)
                .onSuccess { result ->
                    when {
                        result.hasErrors() -> notifyFailure("The module '${module.name}' has build errors. Fix them and try again.")
                        result.isAborted -> notifyFailure("The build of module '${module.name}' did not finish.")
                        else -> convertInBackground()
                    }
                }
                .onError { notifyFailure("The module '${module.name}' could not be built: ${it.message}") }
    }

    private fun convertInBackground() {
        object : Task.Backgroundable(project, "Converting ${sourceFile.name} to smali", true) {
            private lateinit var smaliClasses: List<SmaliClass>

            override fun run(indicator: ProgressIndicator) {
                smaliClasses = convert(indicator)
            }

            override fun onSuccess() = 
                    SmaliViewer.open(this@SmaliGenerator.project, SmaliVirtualFile(sourceFile, sourceText, smaliClasses))

            override fun onThrowable(error: Throwable) {
                if (error is SmaliGenerationException) {
                    LOG.warn(error)
                } else {
                    LOG.error("Failed to convert ${sourceFile.name} to smali", error)
                }
                notifyFailure(error.message ?: error.javaClass.simpleName)
            }
        }.queue()
    }

    private fun convert(indicator: ProgressIndicator): List<SmaliClass> {
        val input = ReadAction.nonBlocking(Callable { collectInput() })
                .inSmartMode(project)
                .expireWith(module)
                .wrapProgress(indicator)
                .executeSynchronously()
        LOG.debug("Classes: ${input.classNames}, output roots: ${input.outputRoots}")

        val classFiles = CompiledClassFinder.findClassFiles(input.classNames, input.outputRoots)
        indicator.checkCanceled()
        val dex = Class2DexHelper.dexClassFiles(classFiles, input.classpath)
        indicator.checkCanceled()
        return Dex2SmaliHelper.disassemble(dex, input.packageName)
    }

    private fun collectInput(): ConversionInput {
        val psiFile = (if (sourceFile.isValid) PsiManager.getInstance(project).findFile(sourceFile) else null) as? PsiClassOwner
                ?: throw SmaliGenerationException("${sourceFile.name} is not a Java or Kotlin file.")

        return ConversionInput(
                packageName = psiFile.packageName,
                classNames = CompiledClassFinder.getClassNames(psiFile),
                outputRoots = CompiledClassFinder.getOutputRoots(module, sourceFile),
                classpath = CompiledClassFinder.getClasspath(module),
        )
    }

    private fun notifyFailure(message: String) {
        NotificationGroupManager.getInstance()
                .getNotificationGroup(NOTIFICATION_GROUP)
                .createNotification("Could not compile ${sourceFile.name} to smali", message, NotificationType.ERROR)
                .notify(project)
    }

    private class ConversionInput(
            val packageName: String,
            val classNames: List<String>,
            val outputRoots: List<Path>,
            val classpath: List<Path>,
    )

    companion object {
        /** Does nothing if [sourceFile] doesn't belong to a module. Must be called on the UI thread. */
        fun generate(project: Project, sourceFile: VirtualFile) {
            val module = ProjectRootManager.getInstance(project).fileIndex.getModuleForFile(sourceFile) ?: return
            val document = FileDocumentManager.getInstance().getDocument(sourceFile) ?: return
            // the build saves the file as well, which may change its text, e.g. strip trailing spaces
            FileDocumentManager.getInstance().saveDocument(document)
            SmaliGenerator(project, module, sourceFile, document.text).run()
        }

        private val LOG = Logger.getInstance(SmaliGenerator::class.java)

        /** Declared in plugin.xml */
        private const val NOTIFICATION_GROUP = "java2smali"
    }
}
