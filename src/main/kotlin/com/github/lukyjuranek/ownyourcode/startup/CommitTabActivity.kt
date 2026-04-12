package com.github.lukyjuranek.ownyourcode.startup

import com.github.lukyjuranek.ownyourcode.ui.AiSuggestionsPanel
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.ContentFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class CommitTabActivity : ProjectActivity {
    override suspend fun execute(project: Project) {
        withContext(Dispatchers.EDT) {
            val tw = ToolWindowManager.getInstance(project).getToolWindow("Commit")
                ?: ToolWindowManager.getInstance(project).getToolWindow("Changes")

            tw?.let { toolWindow ->
                val contentFactory = ContentFactory.getInstance()
                val panel = AiSuggestionsPanel(project)
                val content = contentFactory.createContent(panel, "AI Suggestions", false)
                toolWindow.contentManager.addContent(content)
            }
        }
    }
}
