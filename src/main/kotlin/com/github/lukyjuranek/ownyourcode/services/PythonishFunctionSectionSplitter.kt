package com.github.lukyjuranek.ownyourcode.services

import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange

/**
 * Partitions a line range into Python top-level units (`def` / `async def` / `class`) plus
 * prefix/trailing non-header lines, using indentation only (no brace matching).
 */
object PythonishFunctionSectionSplitter {

    /**
     * Inclusive 0-based line indices. Every line in [rangeTop0, rangeBottom0] appears in exactly one segment.
     */
    fun split(doc: Document, rangeTop0: Int, rangeBottom0: Int): List<Pair<Int, Int>> {
        if (doc.lineCount == 0) return emptyList()
        val top = rangeTop0.coerceIn(0, doc.lineCount - 1)
        val bottom = rangeBottom0.coerceIn(top, doc.lineCount - 1)
        if (top > bottom) return listOf(top to bottom)

        val segments = mutableListOf<Pair<Int, Int>>()
        var segStart = top
        var i = top

        while (i <= bottom) {
            if (isBlankLine(doc, i)) {
                i++
                continue
            }
            val trimmed = lineText(doc, i).trim().toString()
            if (isUnitHeader(trimmed)) {
                val headerIndent = indentDepth(doc, i)
                if (i > segStart) {
                    segments.add(segStart to i - 1)
                }
                var bodyEnd = i
                var j = i + 1
                while (j <= bottom) {
                    if (isBlankLine(doc, j)) {
                        bodyEnd = j
                        j++
                        continue
                    }
                    val dj = indentDepth(doc, j)
                    if (dj > headerIndent) {
                        bodyEnd = j
                        j++
                    } else {
                        break
                    }
                }
                segments.add(i to bodyEnd)
                segStart = bodyEnd + 1
                i = bodyEnd + 1
            } else {
                i++
            }
        }

        if (segStart <= bottom) {
            segments.add(segStart to bottom)
        }

        return if (segments.isEmpty()) listOf(top to bottom) else segments
    }

    fun isUnitHeader(trimmedLine: String): Boolean =
        trimmedLine.startsWith("async def ") ||
            trimmedLine.startsWith("def ") ||
            trimmedLine.startsWith("class ")

    private fun lineText(doc: Document, line0: Int): CharSequence {
        val start = doc.getLineStartOffset(line0)
        val end = doc.getLineEndOffset(line0)
        return doc.getText(TextRange.create(start, end))
    }

    private fun isBlankLine(doc: Document, line0: Int): Boolean = lineText(doc, line0).isBlank()

    private fun indentDepth(doc: Document, line0: Int): Int {
        val t = lineText(doc, line0)
        var i = 0
        while (i < t.length && t[i].isWhitespace()) {
            i++
        }
        return i
    }
}
