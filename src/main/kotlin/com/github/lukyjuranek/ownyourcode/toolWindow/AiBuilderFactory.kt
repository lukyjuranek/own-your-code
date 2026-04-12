package com.github.lukyjuranek.ownyourcode.toolWindow

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.components.JBLabel
import com.intellij.ui.content.ContentFactory
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import javax.swing.JPanel

/**
 * Registers the "Build with AI" tool window in PyCharm / IntelliJ.
 *
 * The tool window hosts an [AiBuilderPanel] — a wizard-style flow
 * that collects user intent, generates clarifying questions via the
 * OpenAI API, and then produces ready-to-run Python code or a prompt.
 */
class AiBuilderFactory : ToolWindowFactory {

    private val log = logger<AiBuilderFactory>()

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = try {
            AiBuilderPanel(project)
        } catch (e: Exception) {
            log.error("Failed to create Build with AI panel", e)
            // Show the error visually so the user sees something instead of "nothing to show"
            JPanel(BorderLayout()).apply {
                border = JBUI.Borders.empty(16)
                add(JBLabel("<html><b>Build with AI failed to load</b><br><br>${e.message}</html>").apply {
                    setAllowAutoWrapping(true)
                }, BorderLayout.NORTH)
            }
        }
        val content = ContentFactory.getInstance().createContent(panel, "", false)
        toolWindow.contentManager.addContent(content)
    }

    override fun shouldBeAvailable(project: Project) = true
}
