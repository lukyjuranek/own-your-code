package com.github.lukyjuranek.ownyourcode.actions

import com.github.lukyjuranek.ownyourcode.MyBundle
import com.github.lukyjuranek.ownyourcode.toolWindow.AiBuilderPanel
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys

/**
 * Editor context menu action: "Send to Build with AI".
 *
 * Appears in the right-click menu when text is selected in the editor.
 * Pushes the selected code into the [AiBuilderPanel] so the user can
 * ask the AI to refactor, extend, or explain it.
 */
class SendToAiBuilderAction : AnAction(
    MyBundle.message("aiBuilder.sendToBuilderAction"),
) {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR)
        val hasSelection = editor?.selectionModel?.hasSelection() == true
        e.presentation.isEnabledAndVisible = hasSelection
    }

    override fun actionPerformed(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val project = e.project ?: return
        val selectedText = editor.selectionModel.selectedText ?: return
        AiBuilderPanel.sendToBuilder(project, selectedText)
    }
}
