package com.github.lukyjuranek.ownyourcode.actions

import com.github.lukyjuranek.ownyourcode.services.AiCommitAnalyzerService
import com.github.lukyjuranek.ownyourcode.services.AiSuggestionsManager
import com.github.lukyjuranek.ownyourcode.services.DiffExtractorService
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.openapi.wm.ToolWindowManager

class SuggestAtomicCommitsAction : AnAction("Suggest Atomic Commits") {
    override fun getActionUpdateThread(): ActionUpdateThread {
        return ActionUpdateThread.BGT
    }

    override fun update(e: AnActionEvent) {
        val project = e.project
        if (project == null) {
            e.presentation.isEnabledAndVisible = false
            return
        }
        val changeListManager = ChangeListManager.getInstance(project)
        // Keep it visible so the user can see the button
        e.presentation.isVisible = true
        e.presentation.isEnabled = changeListManager.allChanges.isNotEmpty()
    }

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
        val manager = project.service<AiSuggestionsManager>()

        ProgressManager.getInstance().run(object : Task.Backgroundable(project, "Analyzing all local changes...") {
            override fun run(indicator: com.intellij.openapi.progress.ProgressIndicator) {
                val diffs = changes.joinToString("\n---\n") { diffExtractor.extractDiff(it) }
                val suggestions = aiAnalyzer.analyzeChanges(diffs)
                ApplicationManager.getApplication().invokeLater {
                    manager.updateSuggestions(suggestions, project)
                    val toolWindow = ToolWindowManager.getInstance(project).getToolWindow("Commit")
                        ?: ToolWindowManager.getInstance(project).getToolWindow("Changes")

                    toolWindow?.show()
                }
            }
        })
    }
}
