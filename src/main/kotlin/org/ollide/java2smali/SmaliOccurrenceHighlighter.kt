package org.ollide.java2smali

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.Disposable

/**
 * Highlights the register or label under the caret within its method. Uses the color of search results,
 * as the color of identifiers under the caret is already used to highlight the lines of the source sync.
 */
class SmaliOccurrenceHighlighter private constructor(private val editor: Editor, private val file: SmaliVirtualFile) :
        CaretListener, Disposable {

    private val highlighters = mutableListOf<RangeHighlighter>()

    override fun caretPositionChanged(event: CaretEvent) {
        clear()
        if (event.caret != editor.caretModel.primaryCaret) return
        val offset = editor.caretModel.offset
        // the caret may be directly behind the register
        val ranges = SmaliNavigation.findOccurrences(file.model, offset).ifEmpty {
            if (offset > 0) SmaliNavigation.findOccurrences(file.model, offset - 1) else emptyList()
        }
        ranges.forEach {
            highlighters += editor.markupModel.addRangeHighlighter(EditorColors.SEARCH_RESULT_ATTRIBUTES,
                    it.startOffset, it.endOffset, HighlighterLayer.SELECTION - 1, HighlighterTargetArea.EXACT_RANGE)
        }
    }

    override fun dispose() = clear()

    private fun clear() {
        highlighters.forEach { if (it.isValid) it.dispose() }
        highlighters.clear()
    }

    companion object {
        fun install(editor: Editor, file: SmaliVirtualFile) {
            val highlighter = SmaliOccurrenceHighlighter(editor, file)
            EditorUtil.disposeWithEditor(editor, highlighter)
            editor.caretModel.addCaretListener(highlighter, highlighter)
        }
    }
}
