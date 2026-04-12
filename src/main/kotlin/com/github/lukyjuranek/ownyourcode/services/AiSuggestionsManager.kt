package com.github.lukyjuranek.ownyourcode.services

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.util.messages.Topic

@Service(Service.Level.PROJECT)
class AiSuggestionsManager {
    var currentSuggestions: List<SuggestedCommit> = emptyList()
        private set

    fun updateSuggestions(suggestions: List<SuggestedCommit>, project: Project) {
        this.currentSuggestions = suggestions
        project.messageBus.syncPublisher(SUGGESTIONS_CHANGED).onSuggestionsChanged()
    }

    fun triggerCommitSuggestions(project: Project, showToolWindow: Boolean = false) {
        val changeListManager = ChangeListManager.getInstance(project)
        val changes = changeListManager.allChanges

        if (changes.isEmpty()) return

        val diffExtractor = project.service<DiffExtractorService>()
        val aiAnalyzer = project.service<AiCommitAnalyzerService>()

        ProgressManager.getInstance().run(object : Task.Backgroundable(project, "Analyzing all local changes...") {
            override fun run(indicator: ProgressIndicator) {
                val diffs = changes.joinToString("\n---\n") { diffExtractor.extractDiff(it) }
                val suggestions = aiAnalyzer.analyzeChanges(diffs)
                ApplicationManager.getApplication().invokeLater {
                    updateSuggestions(suggestions, project)

                    if (showToolWindow) {
                        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow("Commit")
                            ?: ToolWindowManager.getInstance(project).getToolWindow("Changes")

                        toolWindow?.show()
                    }

                    if (suggestions.any { it.isReady }) {
                        NotificationGroupManager.getInstance()
                            .getNotificationGroup("own-your-code")
                            .createNotification(
                                "AI found commit candidates ready for commit!",
                                NotificationType.INFORMATION
                            )
                            .notify(project)
                    }
                }
            }
        })
    }

    companion object {
        val SUGGESTIONS_CHANGED = Topic.create("AI Suggestions Changed", SuggestionsListener::class.java)
    }

    interface SuggestionsListener {
        fun onSuggestionsChanged()
    }
}
