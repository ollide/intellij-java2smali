package org.ollide.java2smali

import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.OrderEnumerator
import com.intellij.openapi.roots.OrderRootsEnumerator
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiClassOwner
import com.intellij.psi.util.ClassUtil
import com.intellij.util.io.URLUtil
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.name

/** Finds the .class files which belong to a source file. */
object CompiledClassFinder {

    /**
     * Returns the binary names of all top-level classes [file] is compiled to. This includes the classes Kotlin
     * generates for top-level functions and properties, e.g. `MainKt`. Requires a read action.
     */
    fun getClassNames(file: PsiClassOwner): List<String> =
            file.classes.mapNotNull { ClassUtil.getJVMClassName(it) }.distinct()

    /**
     * Returns the directories [module] is compiled to. Requires a read action.
     * Throws if there are none, e.g. if a Gradle or Maven project isn't synced yet and the file belongs to a module without output.
     */
    fun getOutputRoots(module: Module, sourceFile: VirtualFile): List<Path> {
        val isTest = ProjectRootManager.getInstance(module.project).fileIndex.isInTestSourceContent(sourceFile)
        val entries = OrderEnumerator.orderEntries(module).withoutSdk().withoutLibraries().withoutDepModules()
        return (if (isTest) entries else entries.productionOnly()).classes().toPaths().ifEmpty {
            throw SmaliGenerationException("The module '${module.name}' has no output directory for compiled classes. " +
                    "Sync the project if it is built with Gradle or Maven, or set the output directory in the project structure.")
        }
    }

    /** Returns the classes of the SDK of [module] in jars, e.g. `android.jar`, but not the modules of a JDK. Requires a read action. */
    fun getSdkClasses(module: Module): List<Path> = OrderEnumerator.orderEntries(module).sdkOnly().classes().toPaths()

    /** Returns the output directories and libraries [module] is compiled against. Requires a read action. */
    fun getClasspath(module: Module): List<Path> =
            OrderEnumerator.orderEntries(module).recursively().withoutSdk().classes().toPaths()

    /** Uses the URLs, as the roots would not contain directories the VFS doesn't know yet, e.g. after the first build. */
    private fun OrderRootsEnumerator.toPaths(): List<Path> = urls
            .filter { VirtualFileManager.extractProtocol(it) in LOCAL_PROTOCOLS }
            .map { Path.of(VirtualFileManager.extractPath(it).removeSuffix(URLUtil.JAR_SEPARATOR)) }

    /**
     * Returns the .class files of the top-level classes [classNames] and all of their nested, local and anonymous classes.
     * For a Kotlin file with `@file:JvmMultifileClass`, whose class name is the shared facade, the part with the code of the file
     * [sourceFileName] comes first.
     */
    fun findClassFiles(classNames: List<String>, outputRoots: List<Path>, sourceFileName: String? = null): List<Path> {
        if (classNames.isEmpty()) {
            throw SmaliGenerationException("The file does not contain any classes or functions.")
        }
        val classFiles = classNames.flatMap { className ->
            val part = sourceFileName?.let { findClassFiles(multifileClassPart(className, it), outputRoots) }.orEmpty()
            part + findClassFiles(className, outputRoots)
        }
        if (classFiles.isEmpty()) {
            throw SmaliGenerationException("No compiled classes found for ${classNames.joinToString()}.")
        }
        return classFiles
    }

    /**
     * The class Kotlin compiles the code of [sourceFileName] to if the file belongs to the multi-file class [facade],
     * e.g. `Texts__StringsKt` for `Strings.kt` (like `PackagePartClassUtils` and `JvmFileClassUtil` of the Kotlin compiler).
     */
    internal fun multifileClassPart(facade: String, sourceFileName: String): String {
        val name = sourceFileName.substringBeforeLast('.').replace(Regex("[^\\p{L}\\p{Digit}]"), "_")
        val fileClass = when {
            name.isEmpty() -> "_"
            Character.isJavaIdentifierStart(name[0]) -> name.substring(0, 1).uppercase(Locale.ENGLISH) + name.substring(1)
            else -> "_$name"
        } + "Kt"
        return "${facade}__$fileClass"
    }

    private fun findClassFiles(className: String, outputRoots: List<Path>): List<Path> {
        val classFile = outputRoots
                .map { it.resolve(className.replace('.', '/') + CLASS_EXTENSION) }
                .firstOrNull { Files.isRegularFile(it) }
                ?: return emptyList()

        val nestedPrefix = className.substringAfterLast('.') + "$"
        val nestedClassFiles = Files.list(classFile.parent).use { files ->
            files.filter { it.name.startsWith(nestedPrefix) && it.name.endsWith(CLASS_EXTENSION) }.sorted().toList()
        }
        return listOf(classFile) + nestedClassFiles
    }

    /**
     * Returns the .class files like [findClassFiles] if all of them were written after [sourceFile] was last saved, otherwise null.
     * Doesn't notice changes of other files the classes depend on, e.g. constants or resource ids.
     */
    fun findUpToDateClassFiles(classNames: List<String>, outputRoots: List<Path>, sourceFile: Path): List<Path>? {
        val classFiles = try {
            findClassFiles(classNames, outputRoots, sourceFile.name)
        } catch (_: SmaliGenerationException) {
            return null
        }
        val sourceModified = Files.getLastModifiedTime(sourceFile)
        return classFiles.takeIf { files -> files.all { Files.getLastModifiedTime(it) > sourceModified } }
    }

    private const val CLASS_EXTENSION = ".class"
    private val LOCAL_PROTOCOLS = setOf(URLUtil.FILE_PROTOCOL, URLUtil.JAR_PROTOCOL)
}
