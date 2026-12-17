package org.ollide.java2smali

import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.SeparatorPlacement
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.ui.JBColor

/** Separates the classes in the smali editor: highlights their headers and makes every class collapsible. */
class SmaliEditorDecorator : EditorFactoryListener {

    override fun editorCreated(event: EditorFactoryEvent) {
        val editor = event.editor
        val file = FileDocumentManager.getInstance().getFile(editor.document) as? SmaliVirtualFile ?: return

        file.sections.forEachIndexed { index, section ->
            val header = editor.markupModel.addRangeHighlighter(
                    DefaultLanguageHighlighterColors.KEYWORD, section.start, section.headerEnd,
                    HighlighterLayer.ADDITIONAL_SYNTAX, HighlighterTargetArea.EXACT_RANGE)
            if (index > 0) {
                header.lineSeparatorColor = editor.colorsScheme.getColor(CodeInsightColors.METHOD_SEPARATORS_COLOR) ?: JBColor.border()
                header.lineSeparatorPlacement = SeparatorPlacement.TOP
            }
        }
        editor.foldingModel.runBatchFoldingOperation {
            file.sections.forEach { editor.foldingModel.addFoldRegion(it.headerEnd, it.end, " …") }
        }
    }
}
