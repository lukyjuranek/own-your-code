package com.github.lukyjuranek.ownyourcode.services

import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange

/**
 * Expands edited line range to a surrounding logical chunk for Python-like code:
 * walks indentation to include the enclosing block (e.g. `def` / body), and falls back to
 * blank-line-bounded paragraphs when the edit sits at top level (indent 0).
 */
object PythonishContextExpander {

    private const val MAX_LINES = 120

    fun expand(doc: Document, startLine0: Int, endLine0: Int): Pair<Int, Int> {
        if (doc.lineCount == 0) return 0 to 0
        val s = startLine0.coerceIn(0, doc.lineCount - 1)
        val e = endLine0.coerceIn(s, doc.lineCount - 1)
        val refIndent = minNonBlankIndent(doc, s, e)

        val top: Int
        val bottom: Int
        if (refIndent == 0) {
            val p = expandByBlankLines(doc, s, e)
            top = p.first
            bottom = p.second
        } else {
            top = expandUp(doc, s, refIndent)
            bottom = expandDown(doc, e, refIndent)
        }

        return clampToMaxLines(doc, top, bottom, s, e, MAX_LINES)
    }

    private fun lineText(doc: Document, line0: Int): CharSequence {
        val start = doc.getLineStartOffset(line0)
        val end = doc.getLineEndOffset(line0)
        return doc.getText(TextRange.create(start, end))
    }

    private fun isBlankLine(doc: Document, line0: Int): Boolean = lineText(doc, line0).isBlank()

    /** Leading whitespace width (tabs count as one column each, same as simple editor models). */
    private fun indentDepth(doc: Document, line0: Int): Int {
        val t = lineText(doc, line0)
        var i = 0
        while (i < t.length && t[i].isWhitespace()) {
            i++
        }
        return i
    }

    private fun minNonBlankIndent(doc: Document, from: Int, to: Int): Int {
        var min = Int.MAX_VALUE
        for (l in from..to) {
            if (isBlankLine(doc, l)) continue
            min = minOf(min, indentDepth(doc, l))
        }
        return if (min == Int.MAX_VALUE) 0 else min
    }

    /**
     * Paragraph = lines between blank lines (PEP8-style separation), including the edited lines.
     */
    private fun expandByBlankLines(doc: Document, startLine0: Int, endLine0: Int): Pair<Int, Int> {
        var top = startLine0
        while (top > 0 && !isBlankLine(doc, top - 1)) {
            top--
        }
        var bottom = endLine0
        while (bottom + 1 < doc.lineCount && !isBlankLine(doc, bottom + 1)) {
            bottom++
        }
        return top to bottom
    }

    /** Include lines at same or deeper indent, then one less-indented header line (`def`, `class`, …). */
    private fun expandUp(doc: Document, startLine0: Int, refIndent: Int): Int {
        var top = startLine0
        while (top > 0) {
            val prev = top - 1
            when {
                isBlankLine(doc, prev) -> top = prev
                indentDepth(doc, prev) >= refIndent -> top = prev
                else -> {
                    top = prev
                    break
                }
            }
        }
        return top
    }

    private fun expandDown(doc: Document, endLine0: Int, refIndent: Int): Int {
        var bottom = endLine0
        while (bottom + 1 < doc.lineCount) {
            val next = bottom + 1
            when {
                isBlankLine(doc, next) -> bottom = next
                indentDepth(doc, next) >= refIndent -> bottom = next
                else -> break
            }
        }
        return bottom
    }

    private fun clampToMaxLines(
        doc: Document,
        top: Int,
        bottom: Int,
        editTop: Int,
        editBottom: Int,
        maxLines: Int,
    ): Pair<Int, Int> {
        val len = bottom - top + 1
        if (len <= maxLines) return top to bottom
        val center = (editTop + editBottom) / 2
        val half = maxLines / 2
        var t = maxOf(0, center - half)
        var b = minOf(doc.lineCount - 1, t + maxLines - 1)
        if (b - t + 1 < maxLines) {
            t = maxOf(0, b - maxLines + 1)
        }
        return t to b
    }
}
