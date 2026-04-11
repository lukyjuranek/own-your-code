package com.github.lukyjuranek.ownyourcode.toolWindow

import com.github.lukyjuranek.ownyourcode.MyBundle
import com.github.lukyjuranek.ownyourcode.services.OpenAiService
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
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
 * "Build with AI" — chat-style prompt generator.
 *
 * Conversation flow rendered as message bubbles:
 *   User types intent -> AI asks clarifying questions (chips) -> User answers ->
 *   AI generates detailed prompt with typing animation -> Copy to clipboard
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

    data class QuestionDef(val id: String, val question: String, val options: List<String>)

    private var userIntent = ""
    private var questions: List<QuestionDef> = emptyList()
    private val answers = mutableMapOf<String, String>()
    private var generatedPrompt = ""

    // =====================================================================
    //  PALETTE
    // =====================================================================

    private class RoundedBorder(
        private val color: Color, private val radius: Int, private val thickness: Int = 1,
    ) : AbstractBorder() {
        override fun paintBorder(c: Component, g: Graphics, x: Int, y: Int, w: Int, h: Int) {
            val g2 = g.create() as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = color; g2.stroke = BasicStroke(thickness.toFloat())
            val i = thickness / 2.0
            g2.draw(RoundRectangle2D.Double(x + i, y + i, w - thickness.toDouble(), h - thickness.toDouble(), radius.toDouble(), radius.toDouble()))
            g2.dispose()
        }
        override fun getBorderInsets(c: Component) = JBUI.insets(thickness + 1)
        override fun getBorderInsets(c: Component, insets: Insets): Insets { val v = thickness + 1; insets.set(v, v, v, v); return insets }
    }

    private val claudeOrange       = JBColor(Color(0xDA, 0x7B, 0x56), Color(0xE0, 0x7A, 0x3A))
    private val claudeOrangeHover  = JBColor(Color(0xC8, 0x6E, 0x4A), Color(0xCC, 0x6E, 0x34))
    private val claudeOrangePressed = JBColor(Color(0xB5, 0x62, 0x3F), Color(0xB8, 0x62, 0x2E))

    private val panelBg     = JBColor(Color(0xF7, 0xF7, 0xF8), Color(0x1A, 0x1A, 0x1A))
    private val userBubbleBg = claudeOrange
    private val userBubbleFg = Color.WHITE
    private val aiBubbleBg   = JBColor(Color(0xE8, 0xE8, 0xEC), Color(0x2A, 0x2A, 0x2E))
    private val aiBubbleFg   = JBColor(Color(0x1A, 0x1A, 0x1A), Color(0xD8, 0xD8, 0xD8))
    private val inputBg      = JBColor(Color(0xFF, 0xFF, 0xFF), Color(0x28, 0x28, 0x28))
    private val borderCol    = JBColor(Color(0xD0, 0xD0, 0xD0), Color(0x3C, 0x3C, 0x3C))
    private val subtleText   = JBColor(Color(0x88, 0x88, 0x88), Color(0x70, 0x70, 0x70))
    private val chipBg       = JBColor(Color(0xE4, 0xE4, 0xE8), Color(0x33, 0x33, 0x38))
    private val chipBorder   = JBColor(Color(0xC8, 0xC8, 0xD0), Color(0x4A, 0x4A, 0x4E))

    // =====================================================================
    //  CHAT LOG  (vertically stacked bubbles)
    // =====================================================================

    private val chatLog = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        border = JBUI.Borders.empty(8, 4, 8, 4)
    }

    private val chatScroll = JBScrollPane(chatLog).apply {
        isOpaque = false
        viewport.isOpaque = false
        border = JBUI.Borders.empty()
        verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    }

    // =====================================================================
    //  COMPOSER (bottom input bar)
    // =====================================================================

    private val inputField = JBTextArea().apply {
        rows = 3; lineWrap = true; wrapStyleWord = true
        font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D + 0.5f)
        isOpaque = true
        try { emptyText.text = MyBundle.message("aiBuilder.intentHint") } catch (_: Exception) {}
    }

    init {
        isOpaque = true; background = panelBg
        border = JBUI.Borders.empty()

        inputField.background = inputBg
        inputField.foreground = aiBubbleFg
        inputField.caretColor = aiBubbleFg
        inputField.border = BorderFactory.createCompoundBorder(
            RoundedBorder(borderCol, JBUI.scale(12)),
            JBUI.Borders.empty(8, 12, 8, 12),
        )
        inputField.addFocusListener(object : java.awt.event.FocusAdapter() {
            override fun focusGained(e: java.awt.event.FocusEvent?) {
                inputField.border = BorderFactory.createCompoundBorder(
                    RoundedBorder(claudeOrange, JBUI.scale(12), 2),
                    JBUI.Borders.empty(8, 12, 8, 12),
                ); inputField.repaint()
            }
            override fun focusLost(e: java.awt.event.FocusEvent?) {
                inputField.border = BorderFactory.createCompoundBorder(
                    RoundedBorder(borderCol, JBUI.scale(12)),
                    JBUI.Borders.empty(8, 12, 8, 12),
                ); inputField.repaint()
            }
        })
        inputField.inputMap.put(KeyStroke.getKeyStroke("control ENTER"), "send")
        inputField.actionMap.put("send", object : AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent?) { onSend() }
        })

        val sendBtn = styledButton(MyBundle.message("aiBuilder.buildButton"), primary = true) { onSend() }

        val composer = JPanel(BorderLayout(0, JBUI.scale(4))).apply {
            isOpaque = false; border = JBUI.Borders.empty(6, 8, 8, 8)
        }
        val inputScroll = JBScrollPane(inputField).apply {
            isOpaque = false; viewport.isOpaque = false; border = null
            verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
            horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
        }
        composer.add(inputScroll, BorderLayout.CENTER)
        val btnRow = JPanel(FlowLayout(FlowLayout.RIGHT, 0, 0)).apply { isOpaque = false }
        btnRow.add(sendBtn)
        composer.add(btnRow, BorderLayout.SOUTH)

        // Welcome message
        addAiBubble("Describe what you want to build and I'll ask a few questions to craft a detailed prompt for you.")

        add(chatScroll, BorderLayout.CENTER)
        add(composer, BorderLayout.SOUTH)
        register(project, this)
    }

    fun receiveCode(selectedCode: String) {
        val prompt = MyBundle.message("aiBuilder.selectionPromptPrefix") + "\n\n$selectedCode"
        inputField.text = prompt
        inputField.requestFocusInWindow()
        ToolWindowManager.getInstance(project).getToolWindow("Build with AI")?.activate(null)
    }

    override fun removeNotify() { super.removeNotify(); unregister(project) }

    // =====================================================================
    //  BUBBLE BUILDERS
    // =====================================================================

    /** Right-aligned user bubble */
    private fun addUserBubble(text: String) {
        val bubble = makeTextBubble(text, userBubbleBg, userBubbleFg, FlowLayout.RIGHT)
        chatLog.add(bubble)
        chatLog.add(Box.createVerticalStrut(JBUI.scale(6)))
        scrollToBottom()
    }

    /** Left-aligned AI bubble */
    private fun addAiBubble(text: String) {
        val bubble = makeTextBubble(text, aiBubbleBg, aiBubbleFg, FlowLayout.LEFT)
        chatLog.add(bubble)
        chatLog.add(Box.createVerticalStrut(JBUI.scale(6)))
        scrollToBottom()
    }

    /** Left-aligned AI bubble with typing animation */
    private fun addAiBubbleAnimated(fullText: String, onDone: () -> Unit) {
        val label = JBLabel("<html><body style='width:220px'></body></html>").apply {
            foreground = aiBubbleFg
            font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D)
            setAllowAutoWrapping(true)
        }

        val bubbleInner = object : JPanel(BorderLayout()) {
            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = aiBubbleBg
                g2.fill(RoundRectangle2D.Double(0.0, 0.0, width.toDouble(), height.toDouble(), JBUI.scale(16).toDouble(), JBUI.scale(16).toDouble()))
                g2.dispose()
            }
        }.apply {
            isOpaque = false
            border = JBUI.Borders.empty(10, 14, 10, 14)
            add(label, BorderLayout.CENTER)
        }

        val row = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
            isOpaque = false; alignmentX = LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
            add(bubbleInner)
        }

        chatLog.add(row)
        chatLog.add(Box.createVerticalStrut(JBUI.scale(6)))
        scrollToBottom()

        // Typing animation: reveal word by word
        val words = fullText.split(" ")
        var index = 0
        val timer = Timer(35, null)
        timer.addActionListener {
            if (index < words.size) {
                val partial = words.subList(0, index + 1).joinToString(" ")
                label.text = "<html><body style='width:220px'>${htmlEscape(partial)}</body></html>"
                bubbleInner.revalidate()
                scrollToBottom()
                index++
            } else {
                timer.stop()
                // Final full text
                label.text = "<html><body style='width:220px'>${htmlEscape(fullText)}</body></html>"
                bubbleInner.revalidate()
                scrollToBottom()
                onDone()
            }
        }
        timer.start()
    }

    /** Spinner bubble (left-aligned, italic) */
    private fun addSpinnerBubble(text: String): JComponent {
        val label = JBLabel(text).apply {
            foreground = subtleText
            font = UIUtil.getLabelFont().deriveFont(Font.ITALIC, UIUtil.getLabelFont().size2D)
        }
        val bubbleInner = object : JPanel(BorderLayout()) {
            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = aiBubbleBg
                g2.fill(RoundRectangle2D.Double(0.0, 0.0, width.toDouble(), height.toDouble(), JBUI.scale(16).toDouble(), JBUI.scale(16).toDouble()))
                g2.dispose()
            }
        }.apply {
            isOpaque = false
            border = JBUI.Borders.empty(10, 14, 10, 14)
            add(label, BorderLayout.CENTER)
        }
        // Animate dots
        val baseText = text
        val dotTimer = Timer(400, null)
        var dotCount = 0
        dotTimer.addActionListener {
            dotCount = (dotCount + 1) % 4
            label.text = baseText + ".".repeat(dotCount)
        }
        dotTimer.start()
        bubbleInner.putClientProperty("dotTimer", dotTimer)

        val row = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
            isOpaque = false; alignmentX = LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
            add(bubbleInner)
        }
        chatLog.add(row)
        chatLog.add(Box.createVerticalStrut(JBUI.scale(6)))
        scrollToBottom()
        return row
    }

    private fun removeSpinner(spinner: JComponent?) {
        if (spinner == null) return
        // Stop dot animation
        for (comp in (spinner as JPanel).components) {
            if (comp is JPanel) {
                val timer = comp.getClientProperty("dotTimer") as? Timer
                timer?.stop()
            }
        }
        val idx = chatLog.components.indexOf(spinner)
        if (idx >= 0) {
            chatLog.remove(idx)
            // Remove the vertical strut after it too
            if (idx < chatLog.componentCount) chatLog.remove(idx)
        }
        chatLog.revalidate(); chatLog.repaint()
    }

    /** Add question chips as an AI bubble with clickable options */
    private fun addQuestionChips(q: QuestionDef) {
        val outer = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
        }

        val questionLabel = JBLabel("<html><body style='width:220px'><b>${htmlEscape(q.question)}</b></body></html>").apply {
            foreground = aiBubbleFg
            font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D)
            setAllowAutoWrapping(true)
            alignmentX = LEFT_ALIGNMENT
            border = JBUI.Borders.empty(0, 0, 6, 0)
        }
        outer.add(questionLabel)

        val chipRow = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), JBUI.scale(4))).apply {
            isOpaque = false; alignmentX = LEFT_ALIGNMENT
        }

        val customFieldHolder = JPanel(BorderLayout()).apply {
            isOpaque = false; alignmentX = LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(34))
            isVisible = false
        }
        val customField = JBTextField().apply {
            emptyText.text = MyBundle.message("aiBuilder.customHint")
            background = inputBg; foreground = aiBubbleFg; caretColor = aiBubbleFg
            border = BorderFactory.createCompoundBorder(
                RoundedBorder(borderCol, JBUI.scale(10)),
                JBUI.Borders.empty(4, 10, 4, 10),
            )
        }
        val confirmBtn = styledButton(MyBundle.message("aiBuilder.confirmCustom"), primary = true) {
            val typed = customField.text.trim()
            if (typed.isNotEmpty()) selectAnswer(q.id, typed, chipRow, customFieldHolder)
        }
        val cfInner = JPanel(BorderLayout(JBUI.scale(6), 0)).apply { isOpaque = false }
        cfInner.add(customField, BorderLayout.CENTER); cfInner.add(confirmBtn, BorderLayout.EAST)
        customFieldHolder.add(cfInner, BorderLayout.CENTER)
        customField.addActionListener { confirmBtn.doClick() }

        for (option in q.options) {
            val isCustom = option.endsWith("...")
            chipRow.add(optionChip(option) { _ ->
                if (isCustom) {
                    customFieldHolder.isVisible = true; customField.requestFocusInWindow()
                    outer.revalidate(); outer.repaint()
                } else {
                    selectAnswer(q.id, option, chipRow, customFieldHolder)
                }
            })
        }

        outer.add(chipRow)
        outer.add(customFieldHolder)

        // Wrap in a left-aligned bubble
        val bubbleInner = object : JPanel(BorderLayout()) {
            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = aiBubbleBg
                g2.fill(RoundRectangle2D.Double(0.0, 0.0, width.toDouble(), height.toDouble(), JBUI.scale(16).toDouble(), JBUI.scale(16).toDouble()))
                g2.dispose()
            }
        }.apply {
            isOpaque = false; border = JBUI.Borders.empty(10, 14, 10, 14)
            add(outer, BorderLayout.CENTER)
        }

        val row = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
            isOpaque = false; alignmentX = LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
            add(bubbleInner)
        }
        chatLog.add(row)
        chatLog.add(Box.createVerticalStrut(JBUI.scale(8)))
        scrollToBottom()
    }

    /** Add the "Anything else?" area + Generate Prompt button */
    private fun addFinalControls() {
        val outer = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            alignmentX = LEFT_ALIGNMENT
        }

        // "Anything else?" text area in an AI bubble
        val noteLabel = JBLabel("<html><body style='width:220px'><b>${MyBundle.message("aiBuilder.anythingElse")}</b></body></html>").apply {
            foreground = aiBubbleFg; setAllowAutoWrapping(true); alignmentX = LEFT_ALIGNMENT
            border = JBUI.Borders.empty(0, 0, 6, 0)
        }
        val noteField = JBTextArea().apply {
            rows = 2; lineWrap = true; wrapStyleWord = true
            font = UIUtil.getLabelFont(); isOpaque = true
            background = inputBg; foreground = aiBubbleFg; caretColor = aiBubbleFg
            border = BorderFactory.createCompoundBorder(
                RoundedBorder(borderCol, JBUI.scale(8)),
                JBUI.Borders.empty(6, 8, 6, 8),
            )
        }
        try { noteField.emptyText.text = MyBundle.message("aiBuilder.anythingElseHint") } catch (_: Exception) {}

        val noteInner = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS); isOpaque = false
            add(noteLabel); add(noteField)
        }

        val noteBubble = object : JPanel(BorderLayout()) {
            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = aiBubbleBg
                g2.fill(RoundRectangle2D.Double(0.0, 0.0, width.toDouble(), height.toDouble(), JBUI.scale(16).toDouble(), JBUI.scale(16).toDouble()))
                g2.dispose()
            }
        }.apply { isOpaque = false; border = JBUI.Borders.empty(10, 14, 10, 14); add(noteInner, BorderLayout.CENTER) }

        val noteRow = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
            isOpaque = false; alignmentX = LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
            add(noteBubble)
        }
        outer.add(noteRow)
        outer.add(Box.createVerticalStrut(JBUI.scale(10)))

        // Action buttons
        val genBtn = styledButton(MyBundle.message("aiBuilder.sendToAiAssistant"), primary = true) {
            val note = noteField.text.trim()
            if (note.isNotEmpty()) answers["additional_notes"] = note
            onGeneratePrompt()
        }
        val startOverBtn = styledButton(MyBundle.message("aiBuilder.startOver")) { resetToIdle() }
        val btnRow = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply {
            isOpaque = false; alignmentX = LEFT_ALIGNMENT
            add(genBtn); add(startOverBtn)
        }
        outer.add(btnRow)

        chatLog.add(outer)
        chatLog.add(Box.createVerticalStrut(JBUI.scale(6)))
        scrollToBottom()
    }

    /** Add copy + start over buttons after the prompt is shown */
    private fun addPromptActions() {
        val copyBtn = styledButton(MyBundle.message("aiBuilder.copyToClipboard"), primary = true) {
            copyToClipboard(generatedPrompt)
        }
        val copiedLabel = JBLabel("").apply {
            foreground = claudeOrange
            font = UIUtil.getLabelFont().deriveFont(Font.ITALIC, UIUtil.getLabelFont().size2D - 1f)
        }
        copyBtn.addActionListener {
            copiedLabel.text = MyBundle.message("aiBuilder.copiedFeedback")
            Timer(2000) { copiedLabel.text = "" }.apply { isRepeats = false; start() }
        }
        val startOverBtn = styledButton(MyBundle.message("aiBuilder.startOver")) { resetToIdle() }

        val row = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply {
            isOpaque = false; alignmentX = LEFT_ALIGNMENT
            add(copyBtn); add(startOverBtn); add(copiedLabel)
        }
        chatLog.add(row)
        chatLog.add(Box.createVerticalStrut(JBUI.scale(6)))
        scrollToBottom()
    }

    private fun makeTextBubble(text: String, bg: Color, fg: Color, alignment: Int): JPanel {
        val label = JBLabel("<html><body style='width:220px'>${htmlEscape(text)}</body></html>").apply {
            foreground = fg
            font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D)
            setAllowAutoWrapping(true)
        }
        val bubble = object : JPanel(BorderLayout()) {
            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = bg
                g2.fill(RoundRectangle2D.Double(0.0, 0.0, width.toDouble(), height.toDouble(), JBUI.scale(16).toDouble(), JBUI.scale(16).toDouble()))
                g2.dispose()
            }
        }.apply {
            isOpaque = false; border = JBUI.Borders.empty(10, 14, 10, 14)
            add(label, BorderLayout.CENTER)
        }

        return JPanel(FlowLayout(alignment, 0, 0)).apply {
            isOpaque = false; alignmentX = LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
            add(bubble)
        }
    }

    private fun scrollToBottom() {
        chatLog.revalidate(); chatLog.repaint()
        SwingUtilities.invokeLater {
            val sb = chatScroll.verticalScrollBar
            sb.value = sb.maximum
        }
    }

    // =====================================================================
    //  STYLED COMPONENTS
    // =====================================================================

    private fun styledButton(text: String, primary: Boolean = false, action: () -> Unit): JButton {
        val radius = JBUI.scale(18)
        val btnBg = if (primary) claudeOrange else JBColor(Color(0xDE, 0xDE, 0xDE), Color(0x2E, 0x2E, 0x2E))
        val btnFg = if (primary) Color.WHITE else aiBubbleFg
        val btnBorderCol = if (primary) claudeOrange else borderCol

        return object : JButton(text) {
            init {
                isOpaque = false; isFocusPainted = false; isContentAreaFilled = false
                foreground = btnFg
                font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                border = BorderFactory.createCompoundBorder(
                    RoundedBorder(btnBorderCol, radius), JBUI.Borders.empty(6, 16, 6, 16),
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
                g2.fill(RoundRectangle2D.Double(1.0, 1.0, (width - 2).toDouble(), (height - 2).toDouble(), radius.toDouble(), radius.toDouble()))
                g2.dispose()
                super.paintComponent(g)
            }
        }
    }

    private fun optionChip(text: String, action: (JButton) -> Unit): JButton {
        val radius = JBUI.scale(14)
        return object : JButton(text) {
            private var selected = false; private var locked = false
            init {
                isOpaque = false; isFocusPainted = false; isContentAreaFilled = false
                foreground = aiBubbleFg
                font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D - 1f)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                border = BorderFactory.createCompoundBorder(
                    RoundedBorder(chipBorder, radius), JBUI.Borders.empty(4, 12, 4, 12),
                )
                addActionListener { if (!locked) action(this) }
            }
            fun markSelected() { selected = true; locked = true; foreground = Color.WHITE; repaint() }
            fun markDimmed() { locked = true; foreground = subtleText; repaint() }
            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val bg = when {
                    selected -> claudeOrange
                    !locked && model.isPressed -> chipBg.darker()
                    !locked && model.isRollover -> chipBg.brighter()
                    else -> chipBg
                }
                g2.color = bg
                g2.fill(RoundRectangle2D.Double(1.0, 1.0, (width - 2).toDouble(), (height - 2).toDouble(), radius.toDouble(), radius.toDouble()))
                g2.dispose()
                super.paintComponent(g)
            }
        }
    }

    // =====================================================================
    //  ACTIONS
    // =====================================================================

    private fun onSend() {
        val text = inputField.text.trim()
        if (text.isEmpty()) return
        userIntent = text
        inputField.text = ""
        answers.clear()

        addUserBubble(userIntent)

        val spinner = addSpinnerBubble(MyBundle.message("aiBuilder.generatingQuestions"))

        ApplicationManager.getApplication().executeOnPooledThread {
            val systemPrompt = """
                You are a prompt-generation assistant for pycharm assistant AI. The user wants: "$userIntent".
                Generate 3-5 clarifying questions to gather specifics before writing the detailed prompt.
                Respond ONLY as a JSON array (no markdown fences, no explanation):
                [
                  { "id": "short_id", "question": "Your question?", "type": "buttons", "options": ["Opt1", "Opt2", "Custom..."] }
                ]
            """.trimIndent()

            val result = openAi.complete(systemPrompt, userIntent)
            ApplicationManager.getApplication().invokeLater {
                removeSpinner(spinner)
                result.fold(
                    onSuccess = { raw ->
                        val parsed = parseQuestions(raw)
                        if (parsed.isEmpty()) {
                            addAiBubble(MyBundle.message("aiBuilder.errorParseQuestions"))
                        } else {
                            questions = parsed
                            for (q in questions) addQuestionChips(q)
                            addFinalControls()
                        }
                    },
                    onFailure = { ex ->
                        log.warn("Question generation failed", ex)
                        addAiBubble("Something went wrong: ${ex.message ?: "Unknown error"}")
                    },
                )
            }
        }
    }

    private fun onGeneratePrompt() {
        addUserBubble("Generate my prompt")

        val spinner = addSpinnerBubble(MyBundle.message("aiBuilder.generatingPrompt"))

        val answersBlock = answers.entries.joinToString("\n") { "- ${it.key}: ${it.value}" }

        ApplicationManager.getApplication().executeOnPooledThread {
            val systemPrompt = """
                You are an expert prompt engineer. Your job is to take a user's goal and their
                answers to clarifying questions, and produce a single, highly detailed prompt
                that they can paste into an AI coding assistant (like PyCharm AI Assistant,
                ChatGPT, or Claude).

                The output prompt should:
                - Be written in natural language, as if the user is explaining exactly what they
                  need to a senior developer
                - Include all the specifics from the answers so nothing is lost
                - Be detailed enough that the AI receiving it can produce a complete solution
                  without asking follow-up questions
                - NOT contain any code — only a thorough description of what to build
                - Be well-structured with clear sections

                Respond with ONLY the final prompt text. No preamble, no explanation, no markdown
                fences wrapping the whole thing.
            """.trimIndent()

            val userMessage = """
                The user's goal: "$userIntent"

                Their answers to clarifying questions:
                $answersBlock

                Now generate the detailed prompt.
            """.trimIndent()

            val result = openAi.complete(systemPrompt, userMessage)
            ApplicationManager.getApplication().invokeLater {
                removeSpinner(spinner)
                result.fold(
                    onSuccess = { prompt ->
                        generatedPrompt = prompt.trim()
                        copyToClipboard(generatedPrompt)
                        addAiBubbleAnimated(generatedPrompt) {
                            addPromptActions()
                        }
                    },
                    onFailure = { ex ->
                        log.warn("Prompt generation failed", ex)
                        addAiBubble("Something went wrong: ${ex.message ?: "Unknown error"}")
                    },
                )
            }
        }
    }

    private fun selectAnswer(questionId: String, value: String, chipRow: JPanel, customFieldHolder: JPanel) {
        answers[questionId] = value
        customFieldHolder.isVisible = false
        for (comp in chipRow.components) {
            if (comp is JButton) {
                try {
                    if (comp.text == value) comp.javaClass.getMethod("markSelected").invoke(comp)
                    else comp.javaClass.getMethod("markDimmed").invoke(comp)
                } catch (_: Exception) { comp.isEnabled = false }
            }
        }
    }

    private fun resetToIdle() {
        userIntent = ""; questions = emptyList(); answers.clear()
        generatedPrompt = ""
        chatLog.removeAll()
        addAiBubble("Describe what you want to build and I'll ask a few questions to craft a detailed prompt for you.")
        chatLog.revalidate(); chatLog.repaint()
        inputField.text = ""
        inputField.requestFocusInWindow()
    }

    private fun copyToClipboard(text: String) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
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
        } catch (e: Exception) { log.warn("Failed to parse questions JSON", e) }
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
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>")
}
