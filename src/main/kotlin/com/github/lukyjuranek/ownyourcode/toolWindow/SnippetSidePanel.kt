package com.github.lukyjuranek.ownyourcode.toolWindow

import com.github.lukyjuranek.ownyourcode.MyBundle
import com.github.lukyjuranek.ownyourcode.services.OpenAiDescriptionService
import com.github.lukyjuranek.ownyourcode.settings.OpenAiCredentials
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.JTextArea
import javax.swing.border.LineBorder

/**
 * Below the snippet: AI explanation, hard-coded quiz, action buttons.
 */
fun createSnippetSidePanel(project: Project, snippetText: String, filePath: String): JPanel {
    val sidebar = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        border = JBUI.Borders.empty(0, 0, 0, 0)
        alignmentX = Component.LEFT_ALIGNMENT
    }

    fun sectionHeader(text: String) = JBLabel(text).apply {
        font = font.deriveFont(Font.BOLD, (font.size2D - 1f).coerceAtLeast(10f))
        foreground = UIUtil.getLabelDisabledForeground()
        alignmentX = Component.LEFT_ALIGNMENT
        border = JBUI.Borders.empty(0, 0, JBUI.scale(6), 0)
    }

    val explanationCard = JPanel(BorderLayout()).apply {
        isOpaque = true
        background = UIUtil.getTextFieldBackground()
        border = BorderFactory.createCompoundBorder(
            LineBorder(JBUI.CurrentTheme.CustomFrameDecorations.separatorForeground(), 1, true),
            JBUI.Borders.empty(JBUI.scale(10)),
        )
        alignmentX = Component.LEFT_ALIGNMENT
        maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
    }

    val explanationBody = JTextArea().apply {
        lineWrap = true
        wrapStyleWord = true
        isEditable = false
        isOpaque = false
        foreground = UIUtil.getLabelForeground()
        font = UIUtil.getLabelFont()
        border = JBUI.Borders.empty(0, 0, 0, 0)
    }
    explanationCard.add(explanationBody, BorderLayout.CENTER)

    fun revalidateUpwards(from: Component) {
        var c: Component? = from
        while (c != null) {
            c.revalidate()
            c.repaint()
            c = c.parent
        }
    }

    if (OpenAiCredentials.getApiKey().isNullOrBlank()) {
        explanationBody.text = MyBundle.message("snippetDescriptionNoKey")
    } else {
        explanationBody.text = MyBundle.message("snippetDescriptionGenerating")
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = OpenAiDescriptionService.describe(filePath, snippetText)
            ApplicationManager.getApplication().invokeLater {
                if (project.isDisposed) return@invokeLater
                explanationBody.text = result.getOrElse { e ->
                    when (e.message) {
                        "missing_api_key" -> MyBundle.message("snippetDescriptionNoKey")
                        else ->
                            e.message?.trim()?.takeIf { it.isNotEmpty() }
                                ?: MyBundle.message("snippetDescriptionError")
                    }
                }
                revalidateUpwards(explanationCard)
            }
        }
    }

    // Light quiz card (stands out on dark theme)
    val quizSurface = JBColor(Color(0xF2, 0xEF, 0xFA), Color(0x2A, 0x28, 0x33))
    val quizBorder = JBColor(Color(0xD4, 0xCF, 0xE8), Color(0x4A, 0x46, 0x58))
    val quizFg = JBColor(Color(0x2D, 0x26, 0x40), Color(0xE0, 0xDC, 0xF0))

    val quizCard = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = true
        background = quizSurface
        border = BorderFactory.createCompoundBorder(
            LineBorder(quizBorder, 1, true),
            JBUI.Borders.empty(JBUI.scale(12)),
        )
        alignmentX = Component.LEFT_ALIGNMENT
        maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)

        add(
            JBLabel("<html><b>What happens if the user isn't found?</b></html>").apply {
                foreground = quizFg
                alignmentX = Component.LEFT_ALIGNMENT
                border = JBUI.Borders.empty(0, 0, JBUI.scale(10), 0)
            },
        )

        val answers = listOf(
            "Returns null",
            "Throws NotFoundException",
            "Returns an empty Optional",
        )
        for (label in answers) {
            add(
                JButton(label).apply {
                    alignmentX = Component.LEFT_ALIGNMENT
                    maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
                    margin = JBUI.insets(8, 12, 8, 12)
                    addActionListener { /* fake for now */ }
                },
            )
            add(Box.createVerticalStrut(JBUI.scale(6)))
        }
    }

    val actions = JPanel(FlowLayout(FlowLayout.TRAILING, JBUI.scale(8), 0)).apply {
        isOpaque = false
        maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(40))
        alignmentX = Component.LEFT_ALIGNMENT
        val skipQuiz = JButton("Skip quiz").apply { addActionListener { /* fake */ } }
        val accept = JButton("Accept + lock in").apply {
            putClientProperty("JButton.buttonType", "default")
            addActionListener { /* fake */ }
        }
        add(skipQuiz)
        add(accept)
    }

    sidebar.add(sectionHeader("WHAT THIS DOES"))
    sidebar.add(explanationCard)
    sidebar.add(Box.createVerticalStrut(JBUI.scale(14)))
    sidebar.add(sectionHeader("BEFORE YOU ACCEPT — QUICK CHECK"))
    sidebar.add(quizCard)
    sidebar.add(Box.createVerticalStrut(JBUI.scale(12)))
    sidebar.add(actions)

    return JPanel(BorderLayout()).apply {
        isOpaque = false
        add(sidebar, BorderLayout.NORTH)
    }
}
