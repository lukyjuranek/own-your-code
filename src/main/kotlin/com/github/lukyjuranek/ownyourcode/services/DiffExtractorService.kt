package com.github.lukyjuranek.ownyourcode.services

import com.intellij.openapi.components.Service
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.ContentRevision

@Service(Service.Level.PROJECT)
class DiffExtractorService {

    fun extractDiff(change: Change): String {
        val before = change.beforeRevision?.content ?: ""
        val after = change.afterRevision?.content ?: ""
        val fileName = change.virtualFile?.name ?: "unknown"

        return "File: $fileName\n--- BEFORE ---\n$before\n--- AFTER ---\n$after\n"
    }

    private val ContentRevision.content: String?
        get() = try { this.getContent() } catch (e: Exception) { null }
}
