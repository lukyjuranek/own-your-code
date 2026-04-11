package com.github.lukyjuranek.ownyourcode.toolWindow

import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.components.JBTextField
import com.intellij.ui.content.ContentFactory
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel

class KnowYourCodeFactory : ToolWindowFactory {

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val textField = JBTextField().apply {
            emptyText.text = "Escribe algo..."
        }

        val button = JButton("Probar").apply {
            addActionListener {
                println("Texto: ${textField.text}")
            }
        }

        val panel = JPanel(BorderLayout(JBUI.scale(8), JBUI.scale(8))).apply {
            border = JBUI.Borders.empty(8)
            add(JLabel("KnowYourCode"), BorderLayout.NORTH)

            add(
                JPanel().apply {
                    layout = BorderLayout(JBUI.scale(8), JBUI.scale(8))
                    add(textField, BorderLayout.CENTER)
                    add(button, BorderLayout.SOUTH)
                },
                BorderLayout.CENTER
            )
        }

        val content = ContentFactory.getInstance().createContent(panel, "", false)
        toolWindow.contentManager.addContent(content)
    }

    override fun shouldBeAvailable(project: Project) = true
}