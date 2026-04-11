package com.github.lukyjuranek.ownyourcode.services

import com.intellij.openapi.components.Service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.LocalFileSystem
import com.github.lukyjuranek.ownyourcode.code.CodeSectionEvent
import com.github.lukyjuranek.ownyourcode.code.CodeSectionNotifier
import java.io.File

@Service(Service.Level.PROJECT)
class CodeSectionTrackerService(private val project: Project) {

    private val blocks = mutableListOf<CodeSectionEvent>()

    fun record(section: CodeSectionEvent) {
        synchronized(this) {
            if (!tryMergeWithLast(section)) {
                blocks.add(section)
            }
        }
        publish()
    }

    fun blocks(): List<CodeSectionEvent> = synchronized(this) { blocks.toList() }

    fun hide() {
        synchronized(this) {
            blocks.clear()
        }
        publish()
    }

    fun removeAt(index: Int) {
        synchronized(this) {
            if (index in blocks.indices) {
                blocks.removeAt(index)
            }
        }
        publish()
    }

    /**
     * Merges into the last block if same file and line ranges touch or overlap (one continuous edit).
     */
    private fun tryMergeWithLast(newBlock: CodeSectionEvent): Boolean {
        val last = blocks.lastOrNull() ?: return false
        if (last.filePath != newBlock.filePath) return false
        if (newBlock.startLine > last.endLine + 1 || newBlock.endLine + 1 < last.startLine) {
            return false
        }
        val mergedStart = minOf(last.startLine, newBlock.startLine)
        val mergedEnd = maxOf(last.endLine, newBlock.endLine)
        val snippet = readLinesFromDisk(last.filePath, mergedStart, mergedEnd)
            ?: "${last.snippet}\n${newBlock.snippet}".take(MAX_SNIPPET_CHARS)
        blocks[blocks.size - 1] = CodeSectionEvent(
            filePath = last.filePath,
            startLine = mergedStart,
            endLine = mergedEnd,
            snippet = snippet,
        )
        return true
    }

    private fun readLinesFromDisk(filePath: String, startLine1: Int, endLine1: Int): String? {
        val vf = LocalFileSystem.getInstance().findFileByIoFile(File(filePath)) ?: return null
        val doc = FileDocumentManager.getInstance().getDocument(vf) ?: return null
        val start0 = startLine1 - 1
        val end0 = endLine1 - 1
        if (start0 < 0 || end0 < start0 || start0 >= doc.lineCount) return null
        val end0Clamped = minOf(end0, doc.lineCount - 1)
        val startOffset = doc.getLineStartOffset(start0)
        val endOffset = doc.getLineEndOffset(end0Clamped)
        var text = doc.getText(TextRange.create(startOffset, endOffset))
        if (text.length > MAX_SNIPPET_CHARS) {
            text = text.take(MAX_SNIPPET_CHARS) + "\n…"
        }
        return text
    }

    private fun publish() {
        val copy = synchronized(this) { blocks.toList() }
        project.messageBus.syncPublisher(CodeSectionNotifier.TOPIC).onBlocksChanged(copy)
    }

    companion object {
        private const val MAX_SNIPPET_CHARS = 12_000
    }
}
