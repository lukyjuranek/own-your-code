package com.github.lukyjuranek.ownyourcode.actions

import com.github.lukyjuranek.ownyourcode.services.AiSuggestionsManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.service
import com.intellij.openapi.vcs.changes.ChangeListManager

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

        project.service<AiSuggestionsManager>().triggerCommitSuggestions(project, showToolWindow = true)
    }
}
