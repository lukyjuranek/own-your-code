package com.github.lukyjuranek.ownyourcode.toolWindow

import com.github.lukyjuranek.ownyourcode.MyBundle
import com.github.lukyjuranek.ownyourcode.services.AiSuggestionsManager
import com.github.lukyjuranek.ownyourcode.services.CodeSectionTrackerService
import com.github.lukyjuranek.ownyourcode.services.OpenAiDescriptionService
import com.github.lukyjuranek.ownyourcode.services.OpenAiQuizService
import com.github.lukyjuranek.ownyourcode.services.QuizUnderstandingService
import com.github.lukyjuranek.ownyourcode.services.SnippetQuiz
import com.github.lukyjuranek.ownyourcode.settings.OpenAiCredentials
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.ui.ColorUtil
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
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.JTextPane
import javax.swing.SwingConstants
import javax.swing.border.EmptyBorder
import javax.swing.border.LineBorder

private fun escapeForHtml(s: String): String =
    s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

private val descriptionBacktickCode = Regex("`([^`]+)`")

private fun buildDescriptionCodeStyle(): String {
    val bg = JBColor(Color(0xEE, 0xEE, 0xF6), Color(0x35, 0x35, 0x42))
    return (
        "font-family:JetBrains Mono,Consolas,monospace;font-size:90%;" +
            "background-color:${ColorUtil.toHtmlColor(bg)};" +
            "color:${ColorUtil.toHtmlColor(UIUtil.getLabelForeground())};" +
            "padding:1px ${JBUI.scale(5)}px;border-radius:${JBUI.scale(4)}px;"
        )
}

private fun wrapExplanationHtml(bodyInner: String): String =
    "<html><head></head><body style=\"margin:0;\">$bodyInner</body></html>"

private fun explanationPlainHtml(text: String): String =
    wrapExplanationHtml(escapeForHtml(text))

/** Renders paired `` `name` `` spans as inline code; other text is HTML-escaped. */
private fun explanationFormattedHtml(text: String): String {
    val sb = StringBuilder()
    var last = 0
    val style = buildDescriptionCodeStyle()
    for (m in descriptionBacktickCode.findAll(text)) {
        sb.append(escapeForHtml(text.substring(last, m.range.first)))
        sb.append("<code style=\"$style\">")
        sb.append(escapeForHtml(m.groupValues[1]))
        sb.append("</code>")
        last = m.range.last + 1
    }
    sb.append(escapeForHtml(text.substring(last)))
    return wrapExplanationHtml(sb.toString())
}

/**
 * Below the snippet: AI explanation, AI quiz, action buttons.
 */
fun createSnippetSidePanel(
    project: Project,
    snippetText: String,
    filePath: String,
    blockIndex: Int,
    tracker: CodeSectionTrackerService,
    onUnderstandingHeaderRefresh: () -> Unit,
): JPanel {
    val understanding = QuizUnderstandingService.getInstance(project)

    val sidebar = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        border = JBUI.Borders.empty(0, 0, 0, 0)
        alignmentX = Component.LEFT_ALIGNMENT
        alignmentY = Component.TOP_ALIGNMENT
    }

    fun sectionHeader(text: String) = JBLabel(text).apply {
        font = font.deriveFont(Font.BOLD, (font.size2D - 1f).coerceAtLeast(10f))
        foreground = UIUtil.getLabelDisabledForeground()
        alignmentX = Component.LEFT_ALIGNMENT
        alignmentY = Component.TOP_ALIGNMENT
        verticalAlignment = SwingConstants.TOP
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
        alignmentY = Component.TOP_ALIGNMENT
        maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
    }

    val explanationBody = JTextPane().apply {
        contentType = "text/html"
        isEditable = false
        isOpaque = false
        putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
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

    val quizSurface = JBColor(Color(0xF2, 0xEF, 0xFA), Color(0x2A, 0x28, 0x33))
    val quizBorder = JBColor(Color(0xD4, 0xCF, 0xE8), Color(0x4A, 0x46, 0x58))
    val quizFg = JBColor(Color(0x2D, 0x26, 0x40), Color(0xE0, 0xDC, 0xF0))
    val answerSelectBorder = LineBorder(
        JBColor.namedColor("Link.activeForeground", Color(0x389FD6)),
        2,
        true,
    )
    val answerClearBorder = EmptyBorder(2, 2, 2, 2)

    val quizQuestionLabel = JBLabel().apply {
        foreground = quizFg
        alignmentX = Component.LEFT_ALIGNMENT
        alignmentY = Component.TOP_ALIGNMENT
        verticalAlignment = SwingConstants.TOP
        border = JBUI.Borders.empty(0, 0, JBUI.scale(10), 0)
    }

    /** Slight minimum so “Generating…” doesn’t collapse to a hairline; real questions still size normally. */
    val quizQuestionHost =
        object : JPanel(BorderLayout()) {
            init {
                isOpaque = false
                alignmentX = Component.LEFT_ALIGNMENT
                add(quizQuestionLabel, BorderLayout.NORTH)
            }

            private fun minQuestionHeight(): Int {
                val fm = quizQuestionLabel.getFontMetrics(quizQuestionLabel.font)
                return fm.height + JBUI.scale(4)
            }

            override fun getPreferredSize(): Dimension {
                val ps = super.getPreferredSize()
                return Dimension(ps.width, maxOf(ps.height, minQuestionHeight()))
            }

            override fun getMinimumSize(): Dimension {
                val ms = super.getMinimumSize()
                return Dimension(ms.width, maxOf(ms.height, minQuestionHeight()))
            }
        }

    val quizAnswersPanel = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        alignmentX = Component.LEFT_ALIGNMENT
        alignmentY = Component.TOP_ALIGNMENT
    }

    val quizFeedbackLabel = JBLabel(" ").apply {
        alignmentX = Component.LEFT_ALIGNMENT
        alignmentY = Component.TOP_ALIGNMENT
        verticalAlignment = SwingConstants.TOP
        border = JBUI.Borders.empty(JBUI.scale(8), 0, 0, 0)
        isVisible = false
    }

    val quizCard = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = true
        background = quizSurface
        border = BorderFactory.createCompoundBorder(
            LineBorder(quizBorder, 1, true),
            JBUI.Borders.empty(JBUI.scale(12)),
        )
        alignmentX = Component.LEFT_ALIGNMENT
        alignmentY = Component.TOP_ALIGNMENT
        maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)

        add(quizQuestionHost)
        add(quizAnswersPanel)
        add(quizFeedbackLabel)
    }

    var loadedQuiz: SnippetQuiz? = null
    var selectedAnswerIndex: Int? = null
    val answerButtons = mutableListOf<JButton>()

    fun clearQuizFeedback() {
        quizFeedbackLabel.text = " "
        quizFeedbackLabel.isVisible = false
    }

    fun showQuizError(message: String) {
        quizFeedbackLabel.foreground = UIUtil.getErrorForeground()
        quizFeedbackLabel.text = "<html>${escapeForHtml(message)}</html>"
        quizFeedbackLabel.isVisible = true
    }

    fun refreshAnswerSelection() {
        for ((i, btn) in answerButtons.withIndex()) {
            btn.border = if (i == selectedAnswerIndex) answerSelectBorder else answerClearBorder
        }
    }

    fun setQuizButtons(quiz: SnippetQuiz) {
        loadedQuiz = quiz
        selectedAnswerIndex = null
        clearQuizFeedback()
        quizAnswersPanel.removeAll()
        answerButtons.clear()
        for ((index, label) in quiz.answers.withIndex()) {
            val btn = JButton(label).apply {
                alignmentX = Component.LEFT_ALIGNMENT
                alignmentY = Component.TOP_ALIGNMENT
                maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
                margin = JBUI.insets(8, 12, 8, 12)
                border = answerClearBorder
                addActionListener {
                    if (project.isDisposed) return@addActionListener
                    selectedAnswerIndex = index
                    clearQuizFeedback()
                    refreshAnswerSelection()
                    revalidateUpwards(quizCard)
                }
            }
            answerButtons.add(btn)
            quizAnswersPanel.add(btn)
            quizAnswersPanel.add(Box.createVerticalStrut(JBUI.scale(6)))
        }
    }

    fun startDescriptionLoad() {
        explanationBody.text = explanationPlainHtml(MyBundle.message("snippetDescriptionGenerating"))
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = OpenAiDescriptionService.describe(filePath, snippetText)
            ApplicationManager.getApplication().invokeLater {
                if (project.isDisposed) return@invokeLater
                explanationBody.text = result.fold(
                    onSuccess = { explanationFormattedHtml(it) },
                    onFailure = { e ->
                        explanationPlainHtml(
                            when (e.message) {
                                "missing_api_key" -> MyBundle.message("snippetDescriptionNoKey")
                                else ->
                                    e.message?.trim()?.takeIf { it.isNotEmpty() }
                                        ?: MyBundle.message("snippetDescriptionError")
                            },
                        )
                    },
                )
                revalidateUpwards(explanationCard)
            }
        }
    }

    fun startQuizLoad() {
        quizQuestionLabel.text = "<html><b>${escapeForHtml(MyBundle.message("snippetQuizGenerating"))}</b></html>"
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = OpenAiQuizService.generate(filePath, snippetText)
            ApplicationManager.getApplication().invokeLater {
                if (project.isDisposed) return@invokeLater
                val quiz = result.getOrNull()
                if (quiz != null) {
                    quizQuestionLabel.text =
                        "<html><b>${escapeForHtml(quiz.question)}</b></html>"
                    setQuizButtons(quiz)
                } else {
                    loadedQuiz = null
                    val e = result.exceptionOrNull()
                    quizQuestionLabel.text = "<html><b>${escapeForHtml(
                        when (e?.message) {
                            "missing_api_key" -> MyBundle.message("snippetQuizNoKey")
                            else ->
                                e?.message?.trim()?.takeIf { it.isNotEmpty() }
                                    ?: MyBundle.message("snippetQuizError")
                        },
                    )}</b></html>"
                    quizAnswersPanel.removeAll()
                    answerButtons.clear()
                }
                revalidateUpwards(quizCard)
            }
        }
    }

    if (OpenAiCredentials.getApiKeyFromEnvironment() != null) {
        startDescriptionLoad()
        startQuizLoad()
    } else {
        explanationBody.text = explanationPlainHtml(MyBundle.message("snippetDescriptionGenerating"))
        quizQuestionLabel.text = "<html><b>${escapeForHtml(MyBundle.message("snippetQuizGenerating"))}</b></html>"
        ApplicationManager.getApplication().executeOnPooledThread {
            val key = OpenAiCredentials.getApiKey()
            ApplicationManager.getApplication().invokeLater {
                if (project.isDisposed) return@invokeLater
                if (key.isNullOrBlank()) {
                    explanationBody.text = explanationPlainHtml(MyBundle.message("snippetDescriptionNoKey"))
                    quizQuestionLabel.text = MyBundle.message("snippetQuizNoKey")
                    revalidateUpwards(explanationCard)
                    revalidateUpwards(quizCard)
                } else {
                    startDescriptionLoad()
                    startQuizLoad()
                }
            }
        }
    }

    val actions = JPanel(FlowLayout(FlowLayout.TRAILING, JBUI.scale(8), 0)).apply {
        isOpaque = false
        maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(40))
        alignmentX = Component.LEFT_ALIGNMENT
        alignmentY = Component.TOP_ALIGNMENT
        val skipQuiz = JButton(MyBundle.message("quizSkip")).apply {
            addActionListener {
                if (project.isDisposed) return@addActionListener
                tracker.removeAt(blockIndex)
                if (tracker.blocks().isEmpty()) {
                    project.service<AiSuggestionsManager>().triggerCommitSuggestions(project)
                }
            }
        }
        val accept = JButton(MyBundle.message("quizAccept")).apply {
            putClientProperty("JButton.buttonType", "default")
            addActionListener {
                if (project.isDisposed) return@addActionListener
                val q = loadedQuiz
                if (q == null) {
                    showQuizError(MyBundle.message("quizNoQuizLoaded"))
                    revalidateUpwards(quizCard)
                    return@addActionListener
                }
                val sel = selectedAnswerIndex
                if (sel == null) {
                    showQuizError(MyBundle.message("quizPickAnswer"))
                    revalidateUpwards(quizCard)
                    return@addActionListener
                }
                if (sel == q.correctIndex) {
                    understanding.recordCorrect()
                    onUnderstandingHeaderRefresh()
                    tracker.removeAt(blockIndex)
                    if (tracker.blocks().isEmpty()) {
                        project.service<AiSuggestionsManager>().triggerCommitSuggestions(project)
                    }
                } else {
                    understanding.recordWrong()
                    onUnderstandingHeaderRefresh()
                    showQuizError(MyBundle.message("quizWrongTryAgain"))
                    revalidateUpwards(quizCard)
                }
            }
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
    sidebar.add(
        JPanel(BorderLayout()).apply {
            isOpaque = false
            alignmentX = Component.LEFT_ALIGNMENT
            alignmentY = Component.TOP_ALIGNMENT
            add(actions, BorderLayout.NORTH)
        },
    )

    return JPanel(BorderLayout()).apply {
        isOpaque = false
        add(sidebar, BorderLayout.NORTH)
    }
}
