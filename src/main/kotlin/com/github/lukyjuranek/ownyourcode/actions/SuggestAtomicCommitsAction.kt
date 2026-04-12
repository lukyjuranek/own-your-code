package com.github.lukyjuranek.ownyourcode.actions

import com.github.lukyjuranek.ownyourcode.services.AiCommitAnalyzerService
import com.github.lukyjuranek.ownyourcode.services.DiffExtractorService
import com.github.lukyjuranek.ownyourcode.services.SuggestedCommit
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.service
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.changes.ChangeListManager

class SuggestAtomicCommitsAction : AnAction("Suggest Atomic Commits") {

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val changeListManager = ChangeListManager.getInstance(project)
        val changes = changeListManager.allChanges

        if (changes.isEmpty()) {
            // Show a notification or just return
            com.intellij.notification.NotificationGroupManager.getInstance()
                .getNotificationGroup("own-your-code")
                .createNotification(
                    "No uncommitted changes found in the default changelist.",
                    com.intellij.notification.NotificationType.WARNING
                )
                .notify(project)
            return
        }

        val diffExtractor = project.service<DiffExtractorService>()
        val aiAnalyzer = project.service<AiCommitAnalyzerService>()

        ProgressManager.getInstance().run(object : Task.Backgroundable(project, "Analyzing uncommitted changes...") {
            override fun run(indicator: com.intellij.openapi.progress.ProgressIndicator) {
                val diffs = changes.joinToString("\n---\n") { diffExtractor.extractDiff(it) }
                val suggestions = aiAnalyzer.analyzeChanges(diffs)

                // Now we need to update the UI (changelists)
                // This must be done on the EDT (Event Dispatch Thread) or via InvokeLater
                com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater {
                    applySuggestions(project, suggestions, changeListManager)
                }
            }
        })
    }

    private fun applySuggestions(project: Project, suggestions: List<SuggestedCommit>, changeListManager: ChangeListManager) {
        val allChanges = changeListManager.allChanges
        var readyCount = 0
        var wipCount = 0

        // Ensure a single WIP changelist exists for all incomplete changes
        val wipListName = "Work In Progress (AI Identified)"
        val wipList = if (suggestions.any { !it.isReady }) {
            changeListManager.changeLists.find { it.name == wipListName }
                ?: changeListManager.addChangeList(wipListName, "Changes identified by AI as incomplete or unfinished.")
        } else null

        for (suggestion in suggestions) {
            val changesToMove = allChanges.filter { change -> 
                val filePath = change.virtualFile?.path ?: ""
                suggestion.files.any { suggestedFile -> filePath.endsWith(suggestedFile) }
            }

            if (changesToMove.isNotEmpty()) {
                if (suggestion.isReady) {
                    val newList = changeListManager.addChangeList(suggestion.message, "${suggestion.title}\n\n${suggestion.reasoning}")
                    changeListManager.moveChangesTo(newList, *changesToMove.toTypedArray())
                    readyCount += changesToMove.size
                } else {
                    changeListManager.moveChangesTo(wipList!!, *changesToMove.toTypedArray())
                    wipCount += changesToMove.size
                }
            }
        }

        val message = buildString {
            if (readyCount > 0) append("$readyCount changes organized into atomic commits. ")
            if (wipCount > 0) append("$wipCount changes moved to WIP (incomplete).")
        }.trim()

        if (message.isNotEmpty()) {
            com.intellij.notification.NotificationGroupManager.getInstance()
                .getNotificationGroup("own-your-code")
                .createNotification(message, com.intellij.notification.NotificationType.INFORMATION)
                .notify(project)
        }
    }
}
