package org.ollide.java2smali

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiClassOwner
import com.intellij.psi.PsiManager
import com.intellij.task.ProjectTaskManager
import java.nio.file.Path
import java.util.concurrent.Callable

/** An expected failure. The message is shown to the user. */
class SmaliGenerationException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Converts the classes of a source file to smali and shows the result.
 * Uses the class files of the last build if they are newer than the source, otherwise builds the module first.
 */
class SmaliGenerator private constructor(
        private val project: Project,
        private val module: Module,
        private val sourceFile: VirtualFile,
        private val sourceText: String,
        private val apiLevel: Int,
        private val onResult: (SmaliVirtualFile) -> Unit,
) {

    /**
     * Project structures and builds vary a lot (Android, Gradle, Maven, plain IDEA modules),
     * so instead of compiling the single file, we trigger a general build of its module.
     */
    private fun build() {
        LOG.info("Building module '${module.name}' for ${sourceFile.name}")
        val taskManager = ProjectTaskManager.getInstance(project)
        val buildTask = taskManager.createModulesBuildTask(module, true, true, true)

        taskManager.run(buildTask)
                .onSuccess { result ->
                    when {
                        result.hasErrors() -> notifyFailure("The module '${module.name}' has build errors. Fix them and try again.")
                        result.isAborted -> notifyFailure("The build of module '${module.name}' did not finish.")
                        else -> convertInBackground(buildIfOutdated = false)
                    }
                }
                .onError { notifyFailure("The module '${module.name}' could not be built: ${it.message}") }
    }

    /** @param buildIfOutdated builds the module instead if the class files are missing or older than the source */
    private fun convertInBackground(buildIfOutdated: Boolean) {
        object : Task.Backgroundable(project, "Converting ${sourceFile.name} to smali", true) {
            private var result: Pair<List<SmaliClass>, List<Path>>? = null

            override fun run(indicator: ProgressIndicator) {
                result = convert(indicator, buildIfOutdated)
            }

            override fun onSuccess() {
                val (classes, classpath) = result ?: return build()
                onResult(SmaliVirtualFile(sourceFile, sourceText, classes, apiLevel, classpath))
            }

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

    /**
     * The smali classes and the classpath, which the explanations use to read Kotlin's metadata of library classes
     * and the names of Android resource IDs.
     * Returns null if [buildIfOutdated] and the class files are missing or outdated.
     */
    private fun convert(indicator: ProgressIndicator, buildIfOutdated: Boolean): Pair<List<SmaliClass>, List<Path>>? {
        val input = ReadAction.nonBlocking(Callable { collectInput() })
                .inSmartMode(project)
                .expireWith(module)
                .wrapProgress(indicator)
                .executeSynchronously()
        LOG.debug("Classes: ${input.classNames}, output roots: ${input.outputRoots}")

        val classFiles = if (buildIfOutdated) {
            CompiledClassFinder.findUpToDateClassFiles(input.classNames, input.outputRoots, sourceFile.toNioPath()) ?: return null
        } else {
            CompiledClassFinder.findClassFiles(input.classNames, input.outputRoots, sourceFile.name)
        }
        indicator.checkCanceled()
        val dex = Class2DexHelper.dexClassFiles(classFiles, input.classpath, apiLevel)
        indicator.checkCanceled()
        // a file of a Kotlin multi-file class shows the part with its code before the facade
        val parts = input.classNames.map { CompiledClassFinder.multifileClassPart(it, sourceFile.name) }
        return Dex2SmaliHelper.disassemble(dex, input.packageName, apiLevel, first = parts) to input.outputRoots + input.classpath + input.sdkClasses
    }

    private fun collectInput(): ConversionInput {
        val psiFile = (if (sourceFile.isValid) PsiManager.getInstance(project).findFile(sourceFile) else null) as? PsiClassOwner
                ?: throw SmaliGenerationException("${sourceFile.name} is not a Java or Kotlin file.")

        return ConversionInput(
                packageName = psiFile.packageName,
                classNames = CompiledClassFinder.getClassNames(psiFile),
                outputRoots = CompiledClassFinder.getOutputRoots(module, sourceFile),
                classpath = CompiledClassFinder.getClasspath(module),
                sdkClasses = CompiledClassFinder.getSdkClasses(module),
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
            /** Not for D8, which takes the JDK as its library */
            val sdkClasses: List<Path>,
    )

    companion object {
        /**
         * Does nothing if [sourceFile] doesn't belong to a module. Must be called on the UI thread.
         *
         * @param build builds the module even if the class files of the last build are up to date,
         *              e.g. because a change of another file affects them
         * @param onResult called on the UI thread, shows the code by default
         */
        fun generate(project: Project, sourceFile: VirtualFile, apiLevel: Int = ApiLevels.selected, build: Boolean = false,
                     onResult: (SmaliVirtualFile) -> Unit = { SmaliViewer.open(project, it) }) {
            val module = ProjectRootManager.getInstance(project).fileIndex.getModuleForFile(sourceFile) ?: return
            val document = savedDocument(sourceFile) ?: return
            val generator = SmaliGenerator(project, module, sourceFile, document.text, apiLevel, onResult)
            if (build) generator.build() else generator.convertInBackground(buildIfOutdated = true)
        }

        /**
         * The document of [sourceFile] with the text the build compiles. Must be called on the UI thread, outside of a read action.
         *
         * The file is refreshed first: a change on disk the IDE hasn't noticed yet, e.g. by git or another editor, outdates the class files,
         * but a build by the IDE itself only compiles the changes it knows of. Then saving makes unsaved changes outdate the class files,
         * and the build would save the file anyway, which may change its text, e.g. strip trailing spaces.
         */
        internal fun savedDocument(sourceFile: VirtualFile): Document? {
            VfsUtil.markDirtyAndRefresh(false, false, false, sourceFile)
            val document = FileDocumentManager.getInstance().getDocument(sourceFile) ?: return null
            FileDocumentManager.getInstance().saveDocument(document)
            return document
        }

        private val LOG = Logger.getInstance(SmaliGenerator::class.java)

        /** Declared in plugin.xml */
        private const val NOTIFICATION_GROUP = "java2smali"
    }
}
