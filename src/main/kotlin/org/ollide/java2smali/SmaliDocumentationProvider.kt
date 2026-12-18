package org.ollide.java2smali

import com.intellij.model.Pointer
import com.intellij.platform.backend.documentation.DocumentationResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.DocumentationTargetProvider
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.psi.PsiFile

/** Shows explanations of the smali code on hover and with Quick Documentation. */
class SmaliDocumentationProvider : DocumentationTargetProvider {

    override fun documentationTargets(file: PsiFile, offset: Int): List<DocumentationTarget> {
        val smali = file.viewProvider.virtualFile as? SmaliVirtualFile ?: return emptyList()
        val doc = SmaliDocs(smali.model, smali.sourceFile.name, smali.apiLevel).find(offset) ?: return emptyList()
        return listOf(SmaliDocumentationTarget(doc))
    }

    private class SmaliDocumentationTarget(private val doc: SmaliDocs.Doc) : DocumentationTarget {
        override fun createPointer(): Pointer<out DocumentationTarget> = Pointer.hardPointer(this)
        override fun computePresentation(): TargetPresentation = TargetPresentation.builder(doc.title).presentation()
        override fun computeDocumentation(): DocumentationResult = DocumentationResult.documentation(doc.toHtml())
    }
}
