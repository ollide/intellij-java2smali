package org.ollide.java2smali

import com.intellij.lang.Language
import com.intellij.lang.java.JavaLanguage
import com.intellij.model.Pointer
import com.intellij.openapi.editor.richcopy.HtmlSyntaxInfoUtil
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.backend.documentation.DocumentationResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.DocumentationTargetProvider
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.psi.PsiFile

/** Shows explanations of the smali code on hover and with Quick Documentation. */
class SmaliDocumentationProvider : DocumentationTargetProvider {

    override fun documentationTargets(file: PsiFile, offset: Int): List<DocumentationTarget> {
        val smali = file.viewProvider.virtualFile as? SmaliVirtualFile ?: return emptyList()
        val sourceLines = StringUtil.splitByLinesKeepSeparators(smali.sourceText).map { it.trimEnd('\r', '\n') }
        // for a Kotlin source, all code is shown as Kotlin
        val kotlin = if (smali.sourceFile.extension in KOTLIN_EXTENSIONS) smali.kotlinClasses else null
        val doc = SmaliDocs(smali.model, smali.sourceFile.name, sourceLines, smali.apiLevel, kotlin).find(offset) ?: return emptyList()
        val sourceLanguage = (smali.sourceFile.fileType as? LanguageFileType)?.language
        return listOf(SmaliDocumentationTarget(doc, file.project, sourceLanguage))
    }

    private class SmaliDocumentationTarget(
            private val doc: SmaliDocs.Doc,
            private val project: Project,
            private val sourceLanguage: Language?,
    ) : DocumentationTarget {
        override fun createPointer(): Pointer<out DocumentationTarget> = Pointer.hardPointer(this)
        override fun computePresentation(): TargetPresentation = TargetPresentation.builder(doc.title).presentation()

        override fun computeDocumentation(): DocumentationResult {
            val documentation = DocumentationResult.documentation(doc.toHtml(::highlight))
            return doc.url?.let { documentation.externalUrl(it) } ?: documentation
        }

        /** Highlights code like the editor, as the documentation of Java does. */
        private fun highlight(code: SmaliDocs.Code): String {
            val language = if (code.isSource) sourceLanguage ?: return SmaliDocs.Doc.escape(code.text) else JavaLanguage.INSTANCE
            return HtmlSyntaxInfoUtil.appendHighlightedByLexerAndEncodedAsHtmlCodeSnippet(StringBuilder(), project, language, code.text, 1f).toString()
        }
    }
}

private val KOTLIN_EXTENSIONS = setOf("kt", "kts")
