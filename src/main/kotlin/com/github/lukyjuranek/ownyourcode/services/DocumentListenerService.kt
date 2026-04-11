package com.github.lukyjuranek.ownyourcode.services

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.Alarm
import com.github.lukyjuranek.ownyourcode.code.CodeSectionEvent
import java.util.concurrent.ConcurrentHashMap

@Service(Service.Level.PROJECT)
class DocumentListenerService(private val project: Project) : Disposable {

    private val pendingByFile = ConcurrentHashMap<VirtualFile, PendingChunk>()
    private val alarmByFile = ConcurrentHashMap<VirtualFile, Alarm>()

    init {
        EditorFactory.getInstance().eventMulticaster.addDocumentListener(
            object : DocumentListener {
                override fun documentChanged(event: DocumentEvent) {
                    if (event.newLength <= 0 && event.oldLength <= 0) return

                    val virtualFile = FileDocumentManager.getInstance().getFile(event.document) ?: return
                    if (!ProjectFileIndex.getInstance(project).isInContent(virtualFile)) return

                    val rawStart = event.offset
                    val rawEnd = event.offset + maxOf(event.oldLength, event.newLength)
                    if (rawEnd <= rawStart) return

                    val doc = event.document

                    pendingByFile.compute(virtualFile) { _, existing ->
                        when {
                            existing == null -> PendingChunk(rawStart, rawEnd)
                            rawEnd < existing.start || rawStart > existing.end -> {
                                flushRange(virtualFile, doc, existing.start, existing.end)
                                PendingChunk(rawStart, rawEnd)
                            }
                            else -> {
                                existing.start = minOf(existing.start, rawStart)
                                existing.end = maxOf(existing.end, rawEnd)
                                existing
                            }
                        }
                    }

                    val alarm = alarmByFile.getOrPut(virtualFile) {
                        Alarm(Alarm.ThreadToUse.SWING_THREAD, this@DocumentListenerService)
                    }
                    alarm.cancelAllRequests()
                    alarm.addRequest({ flushPending(virtualFile) }, IDLE_FLUSH_MS)
                }
            },
            this,
        )
    }

    private fun flushPending(virtualFile: VirtualFile) {
        val pending = pendingByFile.remove(virtualFile) ?: return
        val doc = FileDocumentManager.getInstance().getDocument(virtualFile) ?: return
        flushRange(virtualFile, doc, pending.start, pending.end)
    }

    /**
     * Expands the changed character range to full lines, then widens with [PythonishContextExpander]
     * (indent + blank lines; Python-oriented, no brace matching), and records that block.
     */
    private fun flushRange(virtualFile: VirtualFile, doc: com.intellij.openapi.editor.Document, start: Int, end: Int) {
        if (!ProjectFileIndex.getInstance(project).isInContent(virtualFile)) return

        val safeEnd = minOf(end, doc.textLength)
        val safeStart = minOf(start, safeEnd).coerceAtLeast(0)
        if (safeEnd <= safeStart) return

        val startLine0 = doc.getLineNumber(safeStart)
        val anchorEnd = maxOf(safeStart, safeEnd - 1)
        val endLine0 = doc.getLineNumber(anchorEnd)

        val (ctxTop0, ctxBottom0) = PythonishContextExpander.expand(doc, startLine0, endLine0)
        val lineStart = doc.getLineStartOffset(ctxTop0)
        val lineEnd = doc.getLineEndOffset(ctxBottom0)

        var text = doc.getText(TextRange.create(lineStart, lineEnd))
        if (text.isEmpty()) return

        if (text.length > MAX_SNIPPET_CHARS) {
            text = text.take(MAX_SNIPPET_CHARS) + "\n…"
        }

        val startLine1 = ctxTop0 + 1
        val endLine1 = ctxBottom0 + 1
        val section = CodeSectionEvent(virtualFile.path, startLine1, endLine1, text)
        project.service<CodeSectionTrackerService>().record(section)
    }

    override fun dispose() {
        alarmByFile.values.forEach { it.dispose() }
        alarmByFile.clear()
        pendingByFile.clear()
    }

    private data class PendingChunk(var start: Int, var end: Int)

    companion object {
        private const val IDLE_FLUSH_MS = 450L
        private const val MAX_SNIPPET_CHARS = 12_000
    }
}
