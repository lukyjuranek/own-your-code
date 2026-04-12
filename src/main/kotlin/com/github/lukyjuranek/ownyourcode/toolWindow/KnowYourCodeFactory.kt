package com.github.lukyjuranek.ownyourcode.toolWindow

import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.content.ContentFactory
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants
import com.github.lukyjuranek.ownyourcode.services.PromptRepository

class KnowYourCodeFactory : ToolWindowFactory {

    data class Question(
        val id: String,
        val title: String,
        val options: List<String>,
        val multiSelect: Boolean = false,
    )

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val questions = listOf(
            Question(
                id = "goal",
                title = "What do you want the code to do?",
                options = listOf(
                    "Refactor",
                    "Write test",
                    "Add feature",
                    "Fix bug",
                    "Explain code",
                    "Optimize",
                ),
            ),
            Question(
                id = "scope",
                title = "What scope?",
                options = listOf(
                    "Current file",
                    "Selection",
                    "Module",
                    "Full project",
                ),
            ),
            Question(
                id = "constraints",
                title = "Constraints? (you can choose multiple)",
                options = listOf(
                    "Keep public API",
                    "No new deps",
                    "Maintain tests",
                    "Backward compatibility",
                ),
                multiSelect = true,
            ),
        )

        var currentQuestionIndex = -1
        val singleAnswers = linkedMapOf<String, String>()
        val multiAnswers = linkedMapOf<String, MutableSet<String>>()

        val root = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(8)
            alignmentX = Component.LEFT_ALIGNMENT
        }

        fun fullWidth(component: JPanel): JPanel = component.apply {
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, component.preferredSize.height)
        }

        val titleLabel = JBLabel("KnowYourCode").apply {
            border = JBUI.Borders.empty(0, 0, 8, 0)
            alignmentX = Component.LEFT_ALIGNMENT
        }

        val introLabel = JBLabel("Describe briefly what you need before answering the questions.").apply {
            border = JBUI.Borders.empty(0, 0, 8, 0)
            alignmentX = Component.LEFT_ALIGNMENT
        }

        val initialInput = JBTextArea(4, 20).apply {
            lineWrap = true
            wrapStyleWord = true
            emptyText.text = "Example: I want help improving this service method."
            border = JBUI.Borders.empty(8)
        }

        val inputScroll = JBScrollPane(
            initialInput,
            ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
            ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER,
        ).apply {
            alignmentX = Component.LEFT_ALIGNMENT
            preferredSize = Dimension(JBUI.scale(200), JBUI.scale(100))
            maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(120))
        }

        val statusLabel = JBLabel("Press Start to begin.").apply {
            border = JBUI.Borders.empty(8, 0, 8, 0)
            alignmentX = Component.LEFT_ALIGNMENT
        }

        val questionLabel = JBLabel("").apply {
            border = JBUI.Borders.empty(8, 0, 8, 0)
            alignmentX = Component.LEFT_ALIGNMENT
            isVisible = false
        }

        val answersPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            alignmentX = Component.LEFT_ALIGNMENT
            isVisible = false
        }

        val resultLabel = JBLabel("Generated prompt").apply {
            border = JBUI.Borders.empty(12, 0, 8, 0)
            alignmentX = Component.LEFT_ALIGNMENT
            isVisible = false
        }

        val resultArea = JBTextArea(8, 20).apply {
            lineWrap = true
            wrapStyleWord = true
            isEditable = false
            border = JBUI.Borders.empty(8)
            isVisible = false
        }

        val resultScroll = JBScrollPane(
            resultArea,
            ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
            ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER,
        ).apply {
            alignmentX = Component.LEFT_ALIGNMENT
            preferredSize = Dimension(JBUI.scale(200), JBUI.scale(180))
            maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(240))
            isVisible = false
        }

        lateinit var startButton: JButton
        lateinit var nextButton: JButton
        lateinit var restartButton: JButton
        lateinit var goToNextQuestion: () -> Unit

        fun updateResult() {
            val initialText = initialInput.text.trim().ifBlank { "(No initial instruction provided)" }

            val constraintsText = multiAnswers["constraints"]
                ?.takeIf { it.isNotEmpty() }
                ?.joinToString(", ")
                ?: "None specified"

            resultArea.text = """
                You are helping with a coding task.

                Initial request:
                $initialText

                Goal:
                ${singleAnswers["goal"] ?: "Not specified"}

                Scope:
                ${singleAnswers["scope"] ?: "Not specified"}

                Constraints:
                $constraintsText

                Please produce a concrete and safe response for this task.
            """.trimIndent()
        }

        fun refreshAnswers(question: Question) {
            answersPanel.removeAll()

            if (question.multiSelect) {
                val selected = multiAnswers.getOrPut(question.id) { linkedSetOf() }

                question.options.forEach { option ->
                    val isSelected = option in selected
                    val buttonText = if (isSelected) "✓ $option" else option

                    val button = JButton(buttonText).apply {
                        alignmentX = Component.LEFT_ALIGNMENT
                        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
                        margin = JBUI.insets(8, 12, 8, 12)

                        addActionListener {
                            if (option in selected) {
                                selected.remove(option)
                            } else {
                                selected.add(option)
                            }
                            refreshAnswers(question)
                        }
                    }

                    answersPanel.add(button)
                    answersPanel.add(Box.createVerticalStrut(JBUI.scale(6)))
                }
            } else {
                question.options.forEach { option ->
                    val button = JButton(option).apply {
                        alignmentX = Component.LEFT_ALIGNMENT
                        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
                        margin = JBUI.insets(8, 12, 8, 12)

                        addActionListener {
                            singleAnswers[question.id] = option
                            goToNextQuestion()
                        }
                    }

                    answersPanel.add(button)
                    answersPanel.add(Box.createVerticalStrut(JBUI.scale(6)))
                }
            }

            answersPanel.revalidate()
            answersPanel.repaint()
        }

        fun showFinalPrompt() {
            questionLabel.isVisible = false
            answersPanel.isVisible = false
            nextButton.isVisible = false

            updateResult()

            resultLabel.isVisible = true
            resultArea.isVisible = true
            resultScroll.isVisible = true
            restartButton.isVisible = true

            statusLabel.text = "Done. Review the generated prompt below."
        }

        fun showQuestion(index: Int) {
            val question = questions[index]
            currentQuestionIndex = index

            questionLabel.text = question.title
            questionLabel.isVisible = true
            answersPanel.isVisible = true

            if (question.multiSelect) {
                nextButton.isVisible = true
                statusLabel.text = "Select one or more options, then press Next."
            } else {
                nextButton.isVisible = false
                statusLabel.text = "Choose one option."
            }

            refreshAnswers(question)
        }

        fun startFlow() {
            singleAnswers.clear()
            multiAnswers.clear()
            currentQuestionIndex = -1

            resultLabel.isVisible = false
            resultArea.isVisible = false
            resultScroll.isVisible = false
            restartButton.isVisible = false

            if (initialInput.text.trim().isEmpty()) {
                statusLabel.text = "You can continue without text, but adding context helps."
            }

            showQuestion(0)
        }

        goToNextQuestion = {
            val nextIndex = currentQuestionIndex + 1
            if (nextIndex < questions.size) {
                showQuestion(nextIndex)
            } else {
                showFinalPrompt()
            }
        }

        startButton = JButton("Start").apply {
            alignmentX = Component.LEFT_ALIGNMENT
            addActionListener { startFlow() }
        }

        nextButton = JButton("Next").apply {
            alignmentX = Component.LEFT_ALIGNMENT
            isVisible = false
            addActionListener { goToNextQuestion() }
        }

        restartButton = JButton("Restart").apply {
            alignmentX = Component.LEFT_ALIGNMENT
            isVisible = false
            addActionListener { startFlow() }
        }

        val actionRow = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.X_AXIS)
            alignmentX = Component.LEFT_ALIGNMENT
            add(startButton)
            add(Box.createHorizontalStrut(JBUI.scale(8)))
            add(nextButton)
            add(Box.createHorizontalStrut(JBUI.scale(8)))
            add(restartButton)
            maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
        }

        root.add(titleLabel)
        root.add(introLabel)
        root.add(inputScroll)
        root.add(Box.createVerticalStrut(JBUI.scale(8)))
        root.add(statusLabel)
        root.add(questionLabel)
        root.add(answersPanel)
        root.add(Box.createVerticalStrut(JBUI.scale(8)))
        root.add(actionRow)
        root.add(resultLabel)
        root.add(resultScroll)

        val container = JPanel(BorderLayout()).apply {
            add(
                JBScrollPane(
                    root,
                    ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                    ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER,
                ).apply {
                    border = JBUI.Borders.empty()
                },
                BorderLayout.CENTER,
            )
        }

        val content = ContentFactory.getInstance().createContent(container, "", false)
        toolWindow.contentManager.addContent(content)
    }

    override fun shouldBeAvailable(project: Project) = true
}