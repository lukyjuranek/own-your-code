package com.github.lukyjuranek.ownyourcode.toolWindow

import com.github.lukyjuranek.ownyourcode.MyBundle
import com.github.lukyjuranek.ownyourcode.services.OpenAiService
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.*
import java.awt.datatransfer.StringSelection
import java.awt.geom.RoundRectangle2D
import javax.swing.*
import javax.swing.border.AbstractBorder

/**
 * The main "Build with AI" wizard panel.
 *
 * State machine:
 *   IDLE -> GENERATING_QUESTIONS -> ANSWERING -> GENERATING_CODE -> DONE
 *                                            \-> PROMPT_SENT
 *         \-> ERROR (from any generating state)
 */
class AiBuilderPanel(private val project: Project) : JPanel(BorderLayout()) {

    companion object {
        private val registry = mutableMapOf<Project, AiBuilderPanel>()

        fun register(project: Project, panel: AiBuilderPanel) { registry[project] = panel }
        fun unregister(project: Project) { registry.remove(project) }

        fun sendToBuilder(project: Project, selectedCode: String) {
            val panel = registry[project] ?: return
            ApplicationManager.getApplication().invokeLater { panel.receiveCode(selectedCode) }
        }
    }

    private val log = logger<AiBuilderPanel>()
    private val openAi = OpenAiService()

    // ---- State ----
    private enum class State { IDLE, GENERATING_QUESTIONS, ANSWERING, GENERATING_CODE, DONE, PROMPT_SENT, ERROR }

    private var state = State.IDLE
    private var userIntent = ""
    private var questions: List<QuestionDef> = emptyList()
    private val answers = mutableMapOf<String, String>()
    private var generatedCode = ""
    private var generatedPrompt = ""
    private var errorMessage = ""

    data class QuestionDef(val id: String, val question: String, val options: List<String>)

    // =====================================================================
    //  STYLING HELPERS  (must be initialized before init{} calls buildCards)
    // =====================================================================

    /** Rounded border that respects dark/light themes. */
    private class RoundedBorder(
        private val color: Color,
        private val radius: Int,
        private val thickness: Int = 1,
    ) : AbstractBorder() {
        override fun paintBorder(c: Component, g: Graphics, x: Int, y: Int, w: Int, h: Int) {
            val g2 = g.create() as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = color
            g2.stroke = BasicStroke(thickness.toFloat())
            val inset = thickness / 2.0
            g2.draw(RoundRectangle2D.Double(
                x + inset, y + inset,
                w - thickness.toDouble(), h - thickness.toDouble(),
                radius.toDouble(), radius.toDouble(),
            ))
            g2.dispose()
        }

        override fun getBorderInsets(c: Component) = JBUI.insets(thickness + 1)
        override fun getBorderInsets(c: Component, insets: Insets): Insets {
            val v = thickness + 1
            insets.set(v, v, v, v)
            return insets
        }
    }

    // Claude orange palette
    private val claudeOrange = JBColor(Color(0xDA, 0x7B, 0x56), Color(0xE0, 0x7A, 0x3A))
    private val claudeOrangeHover = JBColor(Color(0xC8, 0x6E, 0x4A), Color(0xCC, 0x6E, 0x34))
    private val claudeOrangePressed = JBColor(Color(0xB5, 0x62, 0x3F), Color(0xB8, 0x62, 0x2E))

    // ---- UI refs ----
    private val cardPanel = JPanel(CardLayout())
    private val intentField = JBTextField().apply {
        emptyText.text = MyBundle.message("aiBuilder.intentHint")
    }

    init {
        border = JBUI.Borders.empty(14)
        buildCards()
        add(cardPanel, BorderLayout.CENTER)
        showCard("IDLE")
        register(project, this)
    }

    fun receiveCode(selectedCode: String) {
        resetToIdle()
        val prompt = MyBundle.message("aiBuilder.selectionPromptPrefix") + "\n\n```python\n$selectedCode\n```"
        intentField.text = prompt
        intentField.requestFocusInWindow()
        ToolWindowManager.getInstance(project).getToolWindow("Build with AI")?.activate(null)
    }

    override fun removeNotify() {
        super.removeNotify()
        unregister(project)
    }

    /** A pill-shaped button with rounded corners, proper padding, and a clean look. */
    private fun styledButton(
        text: String,
        primary: Boolean = false,
        action: () -> Unit,
    ): JButton {
        val radius = JBUI.scale(18)
        val btnBg = if (primary) claudeOrange else UIUtil.getPanelBackground()
        val btnFg = if (primary) Color.WHITE else UIUtil.getLabelForeground()
        val borderColor = if (primary) claudeOrange else {
            JBColor(Color(0xC0, 0xC0, 0xC0), Color(0x55, 0x55, 0x55))
        }

        return object : JButton(text) {
            init {
                isOpaque = false
                isFocusPainted = false
                isContentAreaFilled = false
                foreground = btnFg
                font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                border = BorderFactory.createCompoundBorder(
                    RoundedBorder(borderColor, radius),
                    JBUI.Borders.empty(6, 16, 6, 16),
                )
                addActionListener { action() }
            }

            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val bg = if (primary) {
                    when { model.isPressed -> claudeOrangePressed; model.isRollover -> claudeOrangeHover; else -> btnBg }
                } else {
                    when { model.isPressed -> btnBg.darker(); model.isRollover -> btnBg.brighter(); else -> btnBg }
                }
                g2.color = bg
                g2.fill(RoundRectangle2D.Double(
                    1.0, 1.0,
                    (width - 2).toDouble(), (height - 2).toDouble(),
                    radius.toDouble(), radius.toDouble(),
                ))
                g2.dispose()
                super.paintComponent(g)
            }
        }
    }

    /** Smaller option chip for question answers. */
    private fun optionChip(text: String, action: (JButton) -> Unit): JButton {
        val radius = JBUI.scale(14)
        val chipBg = JBColor(Color(0xF0, 0xF0, 0xF5), Color(0x3C, 0x3F, 0x41))
        val chipBorder = JBColor(Color(0xD0, 0xD0, 0xD8), Color(0x55, 0x57, 0x59))
        val selectedBg = claudeOrange

        return object : JButton(text) {
            private var selected = false

            init {
                isOpaque = false
                isFocusPainted = false
                isContentAreaFilled = false
                foreground = UIUtil.getLabelForeground()
                font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D - 1f)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                border = BorderFactory.createCompoundBorder(
                    RoundedBorder(chipBorder, radius),
                    JBUI.Borders.empty(4, 12, 4, 12),
                )
                addActionListener { action(this) }
            }

            fun markSelected() {
                selected = true
                foreground = Color.WHITE
                repaint()
            }

            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val bg = when {
                    selected -> selectedBg
                    model.isPressed -> chipBg.darker()
                    model.isRollover -> chipBg.brighter()
                    else -> chipBg
                }
                g2.color = bg
                g2.fill(RoundRectangle2D.Double(
                    1.0, 1.0,
                    (width - 2).toDouble(), (height - 2).toDouble(),
                    radius.toDouble(), radius.toDouble(),
                ))
                g2.dispose()
                super.paintComponent(g)
            }
        }
    }

    private fun sectionLabel(text: String) = JBLabel(text).apply {
        font = UIUtil.getLabelFont().deriveFont(Font.BOLD, UIUtil.getLabelFont().size2D + 1f)
        alignmentX = LEFT_ALIGNMENT
        border = JBUI.Borders.empty(0, 0, 6, 0)
    }

    private fun subtitleLabel(text: String) = JBLabel(text).apply {
        setAllowAutoWrapping(true)
        foreground = UIUtil.getLabelDisabledForeground()
        alignmentX = LEFT_ALIGNMENT
        border = JBUI.Borders.empty(0, 0, 10, 0)
    }

    private fun buttonRow(vararg buttons: JButton) = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply {
        isOpaque = false
        alignmentX = LEFT_ALIGNMENT
        for (btn in buttons) add(btn)
    }

    // =====================================================================
    //  CARD BUILDERS
    // =====================================================================

    private fun buildCards() {
        cardPanel.add(buildIdleCard(), "IDLE")
        cardPanel.add(buildSpinnerCard(MyBundle.message("aiBuilder.generatingQuestions")), "GENERATING_QUESTIONS")
        cardPanel.add(buildSpinnerCard(MyBundle.message("aiBuilder.generatingCode")), "GENERATING_CODE")
    }

    private fun buildIdleCard(): JPanel = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = JBUI.Borders.empty(4)

        add(sectionLabel(MyBundle.message("aiBuilder.title")))
        add(subtitleLabel(MyBundle.message("aiBuilder.description")))
        add(Box.createVerticalStrut(JBUI.scale(4)))

        intentField.apply {
            alignmentX = LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(34))
            border = BorderFactory.createCompoundBorder(
                RoundedBorder(JBColor(Color(0xC0, 0xC0, 0xC0), Color(0x55, 0x55, 0x55)), JBUI.scale(10)),
                JBUI.Borders.empty(4, 10, 4, 10),
            )
        }
        add(intentField)
        add(Box.createVerticalStrut(JBUI.scale(14)))

        val buildBtn = styledButton(MyBundle.message("aiBuilder.buildButton"), primary = true) { onBuildClicked() }
        buildBtn.alignmentX = LEFT_ALIGNMENT
        add(buildBtn)

        intentField.addActionListener { onBuildClicked() }
        add(Box.createVerticalGlue())
    }

    private fun buildSpinnerCard(message: String): JPanel = JPanel(BorderLayout()).apply {
        add(JBLabel(message).apply {
            horizontalAlignment = SwingConstants.CENTER
            foreground = UIUtil.getLabelDisabledForeground()
            font = UIUtil.getLabelFont().deriveFont(Font.ITALIC)
        }, BorderLayout.CENTER)
    }

    private fun buildAnsweringCard(): JComponent {
        val outer = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(4)
        }

        outer.add(sectionLabel(htmlEscape(userIntent)))
        outer.add(Box.createVerticalStrut(JBUI.scale(6)))

        val cardBg = UIUtil.getTextFieldBackground()
        val cardBorderColor = JBColor(Color(0xD8, 0xD8, 0xDE), Color(0x44, 0x46, 0x48))

        for (q in questions) {
            val card = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                isOpaque = true
                background = cardBg
                border = BorderFactory.createCompoundBorder(
                    RoundedBorder(cardBorderColor, JBUI.scale(12)),
                    JBUI.Borders.empty(JBUI.scale(12)),
                )
                alignmentX = LEFT_ALIGNMENT
                maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
            }

            card.add(JBLabel("<html><b>${htmlEscape(q.question)}</b></html>").apply {
                alignmentX = LEFT_ALIGNMENT
                border = JBUI.Borders.empty(0, 0, 8, 0)
            })

            val chipRow = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), JBUI.scale(4))).apply {
                isOpaque = false
                alignmentX = LEFT_ALIGNMENT
            }

            val customFieldHolder = JPanel(BorderLayout()).apply {
                isOpaque = false
                alignmentX = LEFT_ALIGNMENT
                maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(34))
                isVisible = false
            }

            val customField = JBTextField().apply {
                emptyText.text = MyBundle.message("aiBuilder.customHint")
                border = BorderFactory.createCompoundBorder(
                    RoundedBorder(cardBorderColor, JBUI.scale(10)),
                    JBUI.Borders.empty(4, 10, 4, 10),
                )
            }
            val confirmBtn = styledButton(MyBundle.message("aiBuilder.confirmCustom"), primary = true) {
                val typed = customField.text.trim()
                if (typed.isNotEmpty()) {
                    selectAnswer(q.id, typed, chipRow, customFieldHolder)
                }
            }
            val cfInner = JPanel(BorderLayout(JBUI.scale(6), 0)).apply { isOpaque = false }
            cfInner.add(customField, BorderLayout.CENTER)
            cfInner.add(confirmBtn, BorderLayout.EAST)
            customFieldHolder.add(cfInner, BorderLayout.CENTER)

            customField.addActionListener { confirmBtn.doClick() }

            for (option in q.options) {
                val isCustomTrigger = option.endsWith("...")
                val chip = optionChip(option) { btn ->
                    if (isCustomTrigger) {
                        customFieldHolder.isVisible = true
                        customField.requestFocusInWindow()
                        card.revalidate()
                        card.repaint()
                    } else {
                        selectAnswer(q.id, option, chipRow, customFieldHolder)
                    }
                }
                chipRow.add(chip)
            }

            card.add(chipRow)
            card.add(customFieldHolder)
            outer.add(card)
            outer.add(Box.createVerticalStrut(JBUI.scale(10)))
        }

        // "Anything else?" — free-form area to add notes or ask for more questions
        val extraCard = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = true
            background = cardBg
            border = BorderFactory.createCompoundBorder(
                RoundedBorder(cardBorderColor, JBUI.scale(12)),
                JBUI.Borders.empty(JBUI.scale(12)),
            )
            alignmentX = LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
        }
        extraCard.add(JBLabel("<html><b>${MyBundle.message("aiBuilder.anythingElse")}</b></html>").apply {
            alignmentX = LEFT_ALIGNMENT
            border = JBUI.Borders.empty(0, 0, 8, 0)
        })
        val extraField = JBTextArea().apply {
            rows = 3
            lineWrap = true
            wrapStyleWord = true
            font = UIUtil.getLabelFont()
            border = BorderFactory.createCompoundBorder(
                RoundedBorder(cardBorderColor, JBUI.scale(8)),
                JBUI.Borders.empty(6, 8, 6, 8),
            )
        }
        try { extraField.emptyText.text = MyBundle.message("aiBuilder.anythingElseHint") }
        catch (_: Exception) { /* JBTextArea may not support emptyText in all versions */ }
        extraCard.add(extraField)
        extraCard.add(Box.createVerticalStrut(JBUI.scale(8)))
        val addNoteBtn = styledButton(MyBundle.message("aiBuilder.addNote")) {
            val note = extraField.text.trim()
            if (note.isNotEmpty()) {
                answers["additional_notes"] = note
                extraField.isEditable = false
                extraField.background = UIUtil.getPanelBackground()
            }
        }
        addNoteBtn.alignmentX = LEFT_ALIGNMENT
        extraCard.add(addNoteBtn)

        outer.add(extraCard)
        outer.add(Box.createVerticalStrut(JBUI.scale(12)))

        // Action buttons
        val generateBtn = styledButton(MyBundle.message("aiBuilder.generateCodeButton"), primary = true) { onGenerateCode() }
        val promptBtn = styledButton(MyBundle.message("aiBuilder.sendToAiAssistant")) { onGeneratePrompt() }
        val startOverBtn = styledButton(MyBundle.message("aiBuilder.startOver")) { resetToIdle() }

        generateBtn.alignmentX = LEFT_ALIGNMENT
        promptBtn.alignmentX = LEFT_ALIGNMENT
        startOverBtn.alignmentX = LEFT_ALIGNMENT

        outer.add(buttonRow(generateBtn, promptBtn, startOverBtn))
        outer.add(Box.createVerticalGlue())

        return JBScrollPane(outer).apply {
            border = JBUI.Borders.empty()
            verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        }
    }

    private fun buildDoneCard(): JComponent {
        val outer = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(4)
        }

        outer.add(sectionLabel(MyBundle.message("aiBuilder.codeReady")))
        outer.add(subtitleLabel(MyBundle.message("aiBuilder.codeInserted")))

        val codeArea = JBTextArea(generatedCode).apply {
            isEditable = true
            font = Font(Font.MONOSPACED, Font.PLAIN, UIUtil.getLabelFont().size)
            lineWrap = false
            border = BorderFactory.createCompoundBorder(
                RoundedBorder(
                    JBColor(Color(0xD0, 0xD0, 0xD8), Color(0x44, 0x46, 0x48)),
                    JBUI.scale(10),
                ),
                JBUI.Borders.empty(10),
            )
        }
        val scrollCode = JBScrollPane(codeArea).apply {
            alignmentX = LEFT_ALIGNMENT
            preferredSize = Dimension(Int.MAX_VALUE, JBUI.scale(250))
            maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(400))
            border = JBUI.Borders.empty()
        }
        outer.add(scrollCode)
        outer.add(Box.createVerticalStrut(JBUI.scale(12)))

        val insertBtn = styledButton(MyBundle.message("aiBuilder.reInsertAtCursor")) { insertCodeAtCursor(codeArea.text) }
        val copyBtn = styledButton(MyBundle.message("aiBuilder.copyToClipboard")) { copyToClipboard(codeArea.text) }
        val startOverBtn = styledButton(MyBundle.message("aiBuilder.startOver")) { resetToIdle() }

        insertBtn.alignmentX = LEFT_ALIGNMENT
        copyBtn.alignmentX = LEFT_ALIGNMENT
        startOverBtn.alignmentX = LEFT_ALIGNMENT

        outer.add(buttonRow(insertBtn, copyBtn, startOverBtn))
        outer.add(Box.createVerticalGlue())

        return JBScrollPane(outer).apply {
            border = JBUI.Borders.empty()
            verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        }
    }

    private fun buildPromptSentCard(): JComponent {
        val outer = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(4)
        }

        outer.add(sectionLabel(MyBundle.message("aiBuilder.promptSentTitle")))
        outer.add(subtitleLabel(MyBundle.message("aiBuilder.promptSentHint")))

        // Prompt display — readable body font, not monospace
        val promptArea = JBTextArea(generatedPrompt).apply {
            isEditable = false
            font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D)
            lineWrap = true
            wrapStyleWord = true
            foreground = UIUtil.getLabelForeground()
            isOpaque = true
            background = UIUtil.getTextFieldBackground()
            border = BorderFactory.createCompoundBorder(
                RoundedBorder(
                    JBColor(Color(0xD8, 0xD8, 0xDE), Color(0x44, 0x46, 0x48)),
                    JBUI.scale(12),
                ),
                JBUI.Borders.empty(14, 14, 14, 14),
            )
        }
        val scrollPrompt = JBScrollPane(promptArea).apply {
            alignmentX = LEFT_ALIGNMENT
            preferredSize = Dimension(Int.MAX_VALUE, JBUI.scale(220))
            maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(400))
            border = JBUI.Borders.empty()
        }
        outer.add(scrollPrompt)
        outer.add(Box.createVerticalStrut(JBUI.scale(14)))

        // Copy button with visual feedback
        val copyBtn = styledButton(MyBundle.message("aiBuilder.copyToClipboard"), primary = true) {
            copyToClipboard(generatedPrompt)
        }
        // Wrap copy button to add feedback label
        val copyRow = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply {
            isOpaque = false
            alignmentX = LEFT_ALIGNMENT
        }
        val copiedLabel = JBLabel("").apply {
            foreground = claudeOrange
            font = UIUtil.getLabelFont().deriveFont(Font.ITALIC, UIUtil.getLabelFont().size2D - 1f)
        }
        copyBtn.addActionListener {
            copiedLabel.text = MyBundle.message("aiBuilder.copiedFeedback")
            Timer(2000) { copiedLabel.text = "" }.apply { isRepeats = false; start() }
        }
        copyRow.add(copyBtn)
        copyRow.add(copiedLabel)
        outer.add(copyRow)
        outer.add(Box.createVerticalStrut(JBUI.scale(10)))

        // Secondary actions
        val regenerateBtn = styledButton(MyBundle.message("aiBuilder.regeneratePrompt")) { onGeneratePrompt() }
        val startOverBtn = styledButton(MyBundle.message("aiBuilder.startOver")) { resetToIdle() }
        regenerateBtn.alignmentX = LEFT_ALIGNMENT
        startOverBtn.alignmentX = LEFT_ALIGNMENT

        outer.add(buttonRow(regenerateBtn, startOverBtn))
        outer.add(Box.createVerticalGlue())

        return JBScrollPane(outer).apply {
            border = JBUI.Borders.empty()
            verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        }
    }

    private fun buildErrorCard(): JPanel = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = JBUI.Borders.empty(4)

        add(JBLabel(MyBundle.message("aiBuilder.errorTitle")).apply {
            font = UIUtil.getLabelFont().deriveFont(Font.BOLD, UIUtil.getLabelFont().size2D + 1f)
            foreground = JBColor.RED
            alignmentX = LEFT_ALIGNMENT
            border = JBUI.Borders.empty(0, 0, 8, 0)
        })

        add(JBLabel("<html>${htmlEscape(errorMessage)}</html>").apply {
            setAllowAutoWrapping(true)
            alignmentX = LEFT_ALIGNMENT
            border = JBUI.Borders.empty(0, 0, 12, 0)
        })

        val retryBtn = styledButton(MyBundle.message("aiBuilder.retry"), primary = true) { onBuildClicked() }
        val startOverBtn = styledButton(MyBundle.message("aiBuilder.startOver")) { resetToIdle() }
        retryBtn.alignmentX = LEFT_ALIGNMENT
        startOverBtn.alignmentX = LEFT_ALIGNMENT
        add(buttonRow(retryBtn, startOverBtn))
        add(Box.createVerticalGlue())
    }

    // =====================================================================
    //  EDITOR CONTEXT
    // =====================================================================

    data class EditorContext(
        val fileName: String,
        val filePath: String,
        val fullText: String,
        val cursorLine: Int,
        val cursorOffset: Int,
        val beforeCursor: String,
        val afterCursor: String,
        val selectedText: String?,
    )

    private fun gatherEditorContext(): EditorContext? {
        val editor = FileEditorManager.getInstance(project).selectedTextEditor ?: return null
        val document = editor.document
        val offset = editor.caretModel.offset
        val caretLine = document.getLineNumber(offset)
        val totalLines = document.lineCount
        val fullText = document.text

        val contextBefore = run {
            val startLine = (caretLine - 40).coerceAtLeast(0)
            val startOff = document.getLineStartOffset(startLine)
            val endOff = if (caretLine < totalLines) document.getLineStartOffset(caretLine) else fullText.length
            fullText.substring(startOff, endOff)
        }
        val contextAfter = run {
            val endLine = (caretLine + 20).coerceAtMost(totalLines - 1)
            val startOff = document.getLineEndOffset(caretLine).coerceAtMost(fullText.length)
            val endOff = document.getLineEndOffset(endLine).coerceAtMost(fullText.length)
            fullText.substring(startOff, endOff)
        }

        val vf = com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().getFile(document)

        return EditorContext(
            fileName = vf?.name ?: "untitled.py",
            filePath = vf?.path ?: "",
            fullText = fullText,
            cursorLine = caretLine,
            cursorOffset = offset,
            beforeCursor = contextBefore,
            afterCursor = contextAfter,
            selectedText = editor.selectionModel.selectedText,
        )
    }

    // =====================================================================
    //  PROMPT CRAFTING
    // =====================================================================

    private fun craftPrompt(): String {
        val sb = StringBuilder()
        sb.appendLine("I need help writing Python code.")
        sb.appendLine()
        sb.appendLine("## Goal")
        sb.appendLine(userIntent)
        sb.appendLine()

        if (answers.isNotEmpty()) {
            sb.appendLine("## Requirements")
            for ((key, value) in answers) sb.appendLine("- $key: $value")
            sb.appendLine()
        }

        val ctx = gatherEditorContext()
        if (ctx != null) {
            sb.appendLine("## Current file: ${ctx.fileName}")
            sb.appendLine("Cursor is at line ${ctx.cursorLine + 1}.")
            sb.appendLine()

            if (ctx.selectedText != null) {
                sb.appendLine("### Selected code")
                sb.appendLine("```python")
                sb.appendLine(ctx.selectedText)
                sb.appendLine("```")
                sb.appendLine()
            }
            sb.appendLine("### Code before cursor (context)")
            sb.appendLine("```python")
            sb.appendLine(ctx.beforeCursor.trimEnd())
            sb.appendLine("```")
            sb.appendLine()
            if (ctx.afterCursor.isNotBlank()) {
                sb.appendLine("### Code after cursor (context)")
                sb.appendLine("```python")
                sb.appendLine(ctx.afterCursor.trimStart())
                sb.appendLine("```")
                sb.appendLine()
            }
        }

        sb.appendLine("Please generate clean, ready-to-use Python code that fits at the cursor position in this file.")
        return sb.toString()
    }

    // =====================================================================
    //  ACTIONS
    // =====================================================================

    private fun onBuildClicked() {
        val text = intentField.text.trim()
        if (text.isEmpty()) return
        userIntent = text
        answers.clear()
        transitionTo(State.GENERATING_QUESTIONS)

        ApplicationManager.getApplication().executeOnPooledThread {
            val systemPrompt = """
                You are a code-generation assistant. The user wants: "$userIntent".
                Generate 3-5 clarifying questions to gather specifics before writing Python code.
                Respond ONLY as a JSON array (no markdown fences, no explanation):
                [
                  { "id": "short_id", "question": "Your question?", "type": "buttons", "options": ["Opt1", "Opt2", "Custom..."] }
                ]
            """.trimIndent()

            val result = openAi.complete(systemPrompt, userIntent)
            ApplicationManager.getApplication().invokeLater {
                result.fold(
                    onSuccess = { raw ->
                        val parsed = parseQuestions(raw)
                        if (parsed.isEmpty()) {
                            errorMessage = MyBundle.message("aiBuilder.errorParseQuestions")
                            transitionTo(State.ERROR)
                        } else {
                            questions = parsed
                            transitionTo(State.ANSWERING)
                        }
                    },
                    onFailure = { ex ->
                        log.warn("Question generation failed", ex)
                        errorMessage = ex.message ?: "Unknown error"
                        transitionTo(State.ERROR)
                    },
                )
            }
        }
    }

    private fun onGenerateCode() {
        transitionTo(State.GENERATING_CODE)
        val answersBlock = answers.entries.joinToString("\n") { "- ${it.key}: ${it.value}" }
        val ctx = gatherEditorContext()

        ApplicationManager.getApplication().executeOnPooledThread {
            val contextBlock = if (ctx != null) """

                The code will be inserted at line ${ctx.cursorLine + 1} in file "${ctx.fileName}".
                Code BEFORE the cursor (for context):
                ```python
                ${ctx.beforeCursor.trimEnd()}
                ```
                Code AFTER the cursor (for context):
                ```python
                ${ctx.afterCursor.trimStart()}
                ```
                Generate code that fits naturally at the cursor position.
                Match the existing indentation, style, and variable names.
                Do NOT repeat code that already exists before or after the cursor.
            """.trimIndent() else ""

            val systemPrompt = """
                Generate Python code for: "$userIntent"
                Answers to clarifying questions:
                $answersBlock
                $contextBlock
                Write clean, minimal, ready-to-run Python code. No explanation, just code.
                Do not wrap in markdown code fences.
            """.trimIndent()

            val result = openAi.complete(systemPrompt, "Generate the code now.")
            ApplicationManager.getApplication().invokeLater {
                result.fold(
                    onSuccess = { code ->
                        generatedCode = stripCodeFences(code)
                        insertCodeAtCursor(generatedCode)
                        transitionTo(State.DONE)
                    },
                    onFailure = { ex ->
                        log.warn("Code generation failed", ex)
                        errorMessage = ex.message ?: "Unknown error"
                        transitionTo(State.ERROR)
                    },
                )
            }
        }
    }

    private fun onGeneratePrompt() {
        generatedPrompt = craftPrompt()
        copyToClipboard(generatedPrompt)
        transitionTo(State.PROMPT_SENT)
    }

    private fun insertCodeAtCursor(code: String) {
        val editor = FileEditorManager.getInstance(project).selectedTextEditor
        if (editor == null) {
            copyToClipboard(code)
            return
        }
        val offset = editor.caretModel.offset
        WriteCommandAction.runWriteCommandAction(project, MyBundle.message("aiBuilder.insertCommandName"), null, {
            editor.document.insertString(offset, code)
        })
    }

    private fun copyToClipboard(text: String) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    }

    private fun selectAnswer(
        questionId: String,
        value: String,
        chipRow: JPanel,
        customFieldHolder: JPanel,
    ) {
        answers[questionId] = value
        customFieldHolder.isVisible = false
        // Disable all chips, visually mark the selected one
        for (comp in chipRow.components) {
            if (comp is JButton) {
                if (comp.text == value || comp.text.endsWith("...")) {
                    comp.isEnabled = false
                    // If the chip has our markSelected method, call it
                    try {
                        val m = comp.javaClass.getMethod("markSelected")
                        if (comp.text == value) m.invoke(comp)
                    } catch (_: Exception) { /* not our chip type */ }
                }
                if (comp.text != value) comp.isEnabled = false
            }
        }
    }

    private fun resetToIdle() {
        userIntent = ""
        intentField.text = ""
        questions = emptyList()
        answers.clear()
        generatedCode = ""
        generatedPrompt = ""
        errorMessage = ""
        transitionTo(State.IDLE)
    }

    // =====================================================================
    //  STATE MACHINE
    // =====================================================================

    private fun transitionTo(newState: State) {
        state = newState
        when (newState) {
            State.IDLE -> showCard("IDLE")
            State.GENERATING_QUESTIONS -> showCard("GENERATING_QUESTIONS")
            State.ANSWERING -> { replaceCard("ANSWERING", buildAnsweringCard()); showCard("ANSWERING") }
            State.GENERATING_CODE -> showCard("GENERATING_CODE")
            State.DONE -> { replaceCard("DONE", buildDoneCard()); showCard("DONE") }
            State.PROMPT_SENT -> { replaceCard("PROMPT_SENT", buildPromptSentCard()); showCard("PROMPT_SENT") }
            State.ERROR -> { replaceCard("ERROR", buildErrorCard()); showCard("ERROR") }
        }
    }

    private fun showCard(name: String) {
        (cardPanel.layout as CardLayout).show(cardPanel, name)
    }

    private fun replaceCard(name: String, panel: JComponent) {
        for (i in cardPanel.componentCount - 1 downTo 0) {
            if (cardPanel.getComponent(i).name == name) {
                cardPanel.remove(i)
                break
            }
        }
        panel.name = name
        cardPanel.add(panel, name)
    }

    // =====================================================================
    //  JSON PARSING (no external library)
    // =====================================================================

    internal fun parseQuestions(raw: String): List<QuestionDef> {
        val cleaned = stripCodeFences(raw).trim()
        val results = mutableListOf<QuestionDef>()
        try {
            val arrStart = cleaned.indexOf('[')
            val arrEnd = cleaned.lastIndexOf(']')
            if (arrStart == -1 || arrEnd == -1) return emptyList()
            val objects = splitJsonObjects(cleaned.substring(arrStart + 1, arrEnd))
            for (obj in objects) {
                val id = extractStringField(obj, "id") ?: continue
                val question = extractStringField(obj, "question") ?: continue
                val options = extractStringArray(obj, "options")
                if (options.isEmpty()) continue
                results.add(QuestionDef(id, question, options))
            }
        } catch (e: Exception) {
            log.warn("Failed to parse questions JSON", e)
        }
        return results
    }

    private fun splitJsonObjects(arrayBody: String): List<String> {
        val objects = mutableListOf<String>()
        var depth = 0; var start = -1
        for (i in arrayBody.indices) {
            when (arrayBody[i]) {
                '{' -> { if (depth == 0) start = i; depth++ }
                '}' -> { depth--; if (depth == 0 && start >= 0) { objects.add(arrayBody.substring(start, i + 1)); start = -1 } }
            }
        }
        return objects
    }

    private fun extractStringField(json: String, field: String): String? {
        val pattern = "\"$field\"\\s*:\\s*\"".toRegex()
        val match = pattern.find(json) ?: return null
        val sb = StringBuilder()
        var i = match.range.last + 1
        while (i < json.length) {
            val ch = json[i]
            if (ch == '\\' && i + 1 < json.length) { sb.append(json[i + 1]); i += 2 }
            else if (ch == '"') break
            else { sb.append(ch); i++ }
        }
        return sb.toString()
    }

    private fun extractStringArray(json: String, field: String): List<String> {
        val pattern = "\"$field\"\\s*:\\s*\\[".toRegex()
        val match = pattern.find(json) ?: return emptyList()
        val end = json.indexOf(']', match.range.last + 1)
        if (end == -1) return emptyList()
        val items = mutableListOf<String>()
        val strPattern = "\"((?:[^\"\\\\]|\\\\.)*)\"".toRegex()
        for (m in strPattern.findAll(json.substring(match.range.last + 1, end))) {
            items.add(m.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\"))
        }
        return items
    }

    private fun stripCodeFences(text: String): String {
        var s = text.trim()
        if (s.startsWith("```")) { val nl = s.indexOf('\n'); if (nl != -1) s = s.substring(nl + 1) }
        if (s.endsWith("```")) s = s.substring(0, s.length - 3)
        return s.trim()
    }

    private fun htmlEscape(text: String) =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
