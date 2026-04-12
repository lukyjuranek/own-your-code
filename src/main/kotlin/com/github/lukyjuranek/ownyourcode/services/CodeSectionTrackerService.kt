package com.github.lukyjuranek.ownyourcode.services

import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.github.lukyjuranek.ownyourcode.code.CodeSectionEvent
import com.github.lukyjuranek.ownyourcode.code.CodeSectionNotifier

@Service(Service.Level.PROJECT)
class CodeSectionTrackerService(private val project: Project) {

    private val blocks = mutableListOf<CodeSectionEvent>()

    fun record(section: CodeSectionEvent) {
        synchronized(this) {
            removeOverlappingSameFile(section)
            blocks.add(section)
        }
        publish()
    }

    /**
     * Replaces any existing blocks on the same file that overlap these line ranges, then appends each
     * section. Unlike merging unions into one range, this keeps one tool-window block per function chunk.
     */
    fun recordSplitGroup(sections: List<CodeSectionEvent>) {
        if (sections.isEmpty()) return
        synchronized(this) {
            for (s in sections) {
                removeOverlappingSameFile(s)
                blocks.add(s)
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

    private fun lineRangesOverlap(aStart: Int, aEnd: Int, bStart: Int, bEnd: Int): Boolean =
        !(aEnd < bStart || aStart > bEnd)

    private fun removeOverlappingSameFile(section: CodeSectionEvent) {
        blocks.removeIf { existing ->
            existing.filePath == section.filePath &&
                lineRangesOverlap(existing.startLine, existing.endLine, section.startLine, section.endLine)
        }
    }

    private fun publish() {
        val copy = synchronized(this) { blocks.toList() }
        project.messageBus.syncPublisher(CodeSectionNotifier.TOPIC).onBlocksChanged(copy)
    }
}
