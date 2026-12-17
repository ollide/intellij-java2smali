package org.ollide.java2smali

import com.android.tools.r8.ArchiveClassFileProvider
import com.android.tools.r8.ByteDataView
import com.android.tools.r8.ClassFileResourceProvider
import com.android.tools.r8.CompilationFailedException
import com.android.tools.r8.CompilationMode
import com.android.tools.r8.D8
import com.android.tools.r8.D8Command
import com.android.tools.r8.DexIndexedConsumer
import com.android.tools.r8.Diagnostic
import com.android.tools.r8.DiagnosticsHandler
import com.android.tools.r8.DirectoryClassFileProvider
import com.android.tools.r8.JdkClassFileProvider
import com.android.tools.r8.ProgramResource
import com.intellij.openapi.diagnostic.Logger
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

object Class2DexHelper {

    /**
     * Minimum Android API level passed to D8. It determines which Java 8+ language features are desugared
     * (lambdas, default/static interface methods, try-with-resources, ...) and the resulting dex file version.
     */
    const val MIN_API_LEVEL = 21

    /**
     * Uses D8, the dexer of the Android build tools, to convert compiled java/kotlin files (.class) to dex.
     *
     * @param classFiles the .class files to convert
     * @param classpath directories and jars which D8 uses to resolve referenced classes
     * @return the content of the dex file
     */
    fun dexClassFiles(classFiles: List<Path>, classpath: List<Path>): ByteArray {
        val diagnostics = DiagnosticsCollector()
        val output = DexOutput()
        val providers = mutableListOf<ClassFileResourceProvider>()
        try {
            // D8 desugars against a library; the IDE's JDK is good enough to resolve java.* types.
            val jdk = JdkClassFileProvider.fromSystemJdk().also { providers += it }
            classpath.mapNotNullTo(providers) { createProvider(it) }

            val command = D8Command.builder(diagnostics)
                    .addProgramFiles(classFiles)
                    .addLibraryResourceProvider(jdk)
                    .addClasspathResourceProvider(FirstMatchProvider(providers - jdk))
                    .setMinApiLevel(MIN_API_LEVEL)
                    .setMode(CompilationMode.DEBUG)
                    .setProgramConsumer(output)
                    .build()
            D8.run(command)
        } catch (e: CompilationFailedException) {
            throw SmaliGenerationException("D8 failed: " + (diagnostics.firstError ?: e.message), e)
        } finally {
            providers.forEach { (it as? AutoCloseable)?.close() }
        }
        return output.dex ?: throw SmaliGenerationException("D8 did not create a dex file.")
    }

    private fun createProvider(path: Path): ClassFileResourceProvider? = try {
        when {
            Files.isDirectory(path) -> DirectoryClassFileProvider.fromDirectory(path)
            Files.isRegularFile(path) && path.toString().endsWith(".jar") -> ArchiveClassFileProvider(path)
            else -> null
        }
    } catch (e: IOException) {
        LOG.warn("Ignoring unreadable classpath entry $path", e)
        null
    }

    /** Like on a regular classpath, the first entry wins if a class exists more than once. */
    private class FirstMatchProvider(providers: List<ClassFileResourceProvider>) : ClassFileResourceProvider {
        private val providerByDescriptor = HashMap<String, ClassFileResourceProvider>().apply {
            providers.forEach { provider -> provider.classDescriptors.forEach { putIfAbsent(it, provider) } }
        }

        override fun getClassDescriptors(): Set<String> = providerByDescriptor.keys

        override fun getProgramResource(descriptor: String): ProgramResource? =
                providerByDescriptor[descriptor]?.getProgramResource(descriptor)
    }

    private class DexOutput : DexIndexedConsumer {
        var dex: ByteArray? = null
            private set

        override fun accept(fileIndex: Int, data: ByteDataView, descriptors: Set<String>, handler: DiagnosticsHandler) {
            // a single source file never exceeds the limits of one dex file
            check(fileIndex == 0) { "Unexpected additional dex file" }
            dex = data.copyByteData()
        }

        override fun finished(handler: DiagnosticsHandler) = Unit
    }

    private class DiagnosticsCollector : DiagnosticsHandler {
        @Volatile
        var firstError: String? = null
            private set

        override fun error(diagnostic: Diagnostic) {
            val message = format(diagnostic)
            LOG.warn("D8 error: $message")
            if (firstError == null) firstError = message
        }

        override fun warning(diagnostic: Diagnostic) = LOG.warn("D8: " + format(diagnostic))
        override fun info(diagnostic: Diagnostic) = LOG.info("D8: " + format(diagnostic))

        private fun format(diagnostic: Diagnostic): String {
            val origin = diagnostic.origin.toString()
            return if (origin.isBlank() || origin == "Unknown") diagnostic.diagnosticMessage
            else "$origin: ${diagnostic.diagnosticMessage}"
        }
    }

    private val LOG = Logger.getInstance(Class2DexHelper::class.java)

}
