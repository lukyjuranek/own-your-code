package com.github.lukyjuranek.ownyourcode.toolWindow

import com.github.lukyjuranek.ownyourcode.MyBundle
import com.github.lukyjuranek.ownyourcode.services.PromptRepository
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
import com.intellij.openapi.util.IconLoader
import com.intellij.util.IconUtil
import java.awt.*
import java.awt.datatransfer.StringSelection
import java.awt.geom.RoundRectangle2D
import javax.swing.*
import javax.swing.border.AbstractBorder

/**
 * The main "Build with AI" wizard panel — prompt generator only.
 *
 * State machine:
 * IDLE -> GENERATING_QUESTIONS -> ANSWERING -> CHECKING_FOLLOWUP -> (ANSWERING or GENERATING_PROMPT) -> PROMPT_SENT
 * \-> ERROR (from any generating state)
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
    private enum class State { IDLE, GENERATING_QUESTIONS, ANSWERING, CHECKING_FOLLOWUP, GENERATING_PROMPT, PROMPT_SENT, ERROR }

    private var state = State.IDLE
    private var userIntent = ""
    private var questions: List<QuestionDef> = emptyList()
    private val answers = mutableMapOf<String, String>()
    private var generatedPrompt = ""
    private var errorMessage = ""

    data class QuestionDef(val id: String, val question: String, val options: List<String>, val multiSelect: Boolean = false)
    private var followUpRound = 0

    // =====================================================================
    //  STYLING HELPERS
    // =====================================================================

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
            val v = thickness + 1; insets.set(v, v, v, v); return insets
        }
    }

    // Claude orange
    private val claudeOrange = JBColor(Color(0xDA, 0x7B, 0x56), Color(0xE0, 0x7A, 0x3A))
    private val claudeOrangeHover = JBColor(Color(0xC8, 0x6E, 0x4A), Color(0xCC, 0x6E, 0x34))
    private val claudeOrangePressed = JBColor(Color(0xB5, 0x62, 0x3F), Color(0xB8, 0x62, 0x2E))

    // Dark side-panel palette (Cursor-style)
    private val sidePanelBg   = JBColor(Color(0xF2, 0xF2, 0xF2), Color(0x18, 0x18, 0x18))
    private val cardBg        = JBColor(Color(0xE8, 0xE8, 0xE8), Color(0x22, 0x22, 0x22))
    private val inputBg       = JBColor(Color(0xFF, 0xFF, 0xFF), Color(0x2A, 0x2A, 0x2A))
    private val borderColor   = JBColor(Color(0xC0, 0xC0, 0xC0), Color(0x3C, 0x3C, 0x3C))
    private val textColor     = JBColor(Color(0x1A, 0x1A, 0x1A), Color(0xD4, 0xD4, 0xD4))
    private val subtleText    = JBColor(Color(0x80, 0x80, 0x80), Color(0x70, 0x70, 0x70))

    // ---- UI refs ----
    private val cardPanel = JPanel(CardLayout()).apply {
        isOpaque = true
    }

    // VS Code / Cursor-style multi-line composer at the bottom
    private val intentField = JBTextArea().apply {
        rows = 5 // Increased from 4 to 5
        lineWrap = true
        wrapStyleWord = true
        font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D + 0.5f)
        isOpaque = true
        try { emptyText.text = MyBundle.message("aiBuilder.intentHint") } catch (_: Exception) { }

        addFocusListener(object : java.awt.event.FocusAdapter() {
            override fun focusGained(e: java.awt.event.FocusEvent?) {
                border = BorderFactory.createCompoundBorder(
                    RoundedBorder(claudeOrange, JBUI.scale(10), 2),
                    JBUI.Borders.empty(8, 12, 8, 12),
                )
                repaint()
            }
            override fun focusLost(e: java.awt.event.FocusEvent?) {
                border = BorderFactory.createCompoundBorder(
                    RoundedBorder(borderColor, JBUI.scale(10)),
                    JBUI.Borders.empty(8, 12, 8, 12),
                )
                repaint()
            }
        })

        inputMap.put(KeyStroke.getKeyStroke("control ENTER"), "sendPrompt")
        actionMap.put("sendPrompt", object : AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent?) { onBuildClicked() }
        })
    }

    init {
        isOpaque = true
        background = sidePanelBg
        border = JBUI.Borders.empty(12)

        cardPanel.background = sidePanelBg

        intentField.background = inputBg
        intentField.foreground = textColor
        intentField.caretColor = textColor
        intentField.border = BorderFactory.createCompoundBorder(
            RoundedBorder(borderColor, JBUI.scale(10)),
            JBUI.Borders.empty(8, 12, 8, 12),
        )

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

    private fun styledButton(
        text: String, 
        primary: Boolean = false, 
        radius: Int = 18, 
        vPad: Int = 6, 
        hPad: Int = 16, 
        customBorderColor: Color? = null,
        action: () -> Unit
    ): JButton {
        val scaledRadius = JBUI.scale(radius)
        val btnBg = if (primary) claudeOrange
                    else JBColor(Color(0xDE, 0xDE, 0xDE), Color(0x2E, 0x2E, 0x2E))
        val btnFg = if (primary) Color.WHITE else textColor
        
        val finalBorderColor = customBorderColor ?: if (primary) claudeOrange else borderColor

        return object : JButton(text) {
            init {
                isOpaque = false
                isFocusPainted = false
                isContentAreaFilled = false
                foreground = btnFg
                font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                border = BorderFactory.createCompoundBorder(
                    RoundedBorder(finalBorderColor, scaledRadius),
                    JBUI.Borders.empty(vPad, hPad, vPad, hPad),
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
                g2.fill(RoundRectangle2D.Double(1.0, 1.0, (width - 2).toDouble(), (height - 2).toDouble(), scaledRadius.toDouble(), scaledRadius.toDouble()))
                g2.dispose()
                super.paintComponent(g)
            }
        }
    }

    private fun optionChip(text: String, action: (JButton) -> Unit): JButton {
        val radius = JBUI.scale(14)
        val chipBg = JBColor(Color(0xE4, 0xE4, 0xE8), Color(0x2E, 0x2E, 0x2E))
        val chipBorderColor = JBColor(Color(0xC4, 0xC4, 0xCC), Color(0x48, 0x48, 0x48))
        val selectedBg = claudeOrange

        return object : JButton(text) {
            private var selected = false
            private var locked = false

            init {
                isOpaque = false
                isFocusPainted = false
                isContentAreaFilled = false
                foreground = textColor
                font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D - 1f)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                border = BorderFactory.createCompoundBorder(
                    RoundedBorder(chipBorderColor, radius),
                    JBUI.Borders.empty(4, 12, 4, 12),
                )
                addActionListener { if (!locked) action(this) }
            }

            fun markSelected() {
                selected = true
                foreground = Color.WHITE
                repaint()
            }

            fun markUnselected() {
                selected = false
                foreground = textColor
                repaint()
            }

            fun markDimmed() {
                locked = true
                foreground = subtleText
                repaint()
            }

            fun lockChip() {
                locked = true
            }

            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val bg = when {
                    selected -> selectedBg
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

    private fun sectionLabel(text: String) = JBLabel(text).apply {
        font = UIUtil.getLabelFont().deriveFont(Font.BOLD, UIUtil.getLabelFont().size2D + 1f)
        foreground = textColor
        alignmentX = LEFT_ALIGNMENT
        border = JBUI.Borders.empty(0, 0, 6, 0)
    }

    private fun subtitleLabel(text: String) = JBLabel(text).apply {
        setAllowAutoWrapping(true)
        foreground = subtleText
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
        cardPanel.add(buildSpinnerCard(MyBundle.message("aiBuilder.checkingFollowup")), "CHECKING_FOLLOWUP")
        cardPanel.add(buildSpinnerCard(MyBundle.message("aiBuilder.generatingPrompt")), "GENERATING_PROMPT")
    }

    private fun buildIdleCard(): JPanel = JPanel(BorderLayout()).apply {
        isOpaque = false

        // Centered hint when empty
        val centerArea = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            add(Box.createVerticalStrut(JBUI.scale(40))) // Replaced glue with a fixed strut
            add(JBLabel("<html><center>Describe what you want to build<br>and we'll ask a few questions<br>to generate a prompt for you.</center></html>").apply {
                foreground = subtleText
                font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D + 0.5f)
                horizontalAlignment = SwingConstants.CENTER
                alignmentX = CENTER_ALIGNMENT
            })
            add(Box.createVerticalGlue())
        }
        add(centerArea, BorderLayout.CENTER)

        // Composer anchored to the bottom — VS Code / Cursor style
        val composer = JPanel(BorderLayout(0, JBUI.scale(6))).apply {
            isOpaque = false
            border = JBUI.Borders.emptyTop(8)
        }

        val textScroll = JBScrollPane(intentField).apply {
            verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
            horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
            isOpaque = false
            viewport.isOpaque = false
            border = null
        }
        composer.add(textScroll, BorderLayout.CENTER)

        val sendBtn = styledButton(MyBundle.message("aiBuilder.buildButton"), primary = true, radius = 14, vPad = 5, hPad = 14) { onBuildClicked() }
        val savedBtn = styledButton("View saved", radius = 14, vPad = 5, hPad = 14) { showSavedPromptsDialog() }
        val btnRow = JPanel(FlowLayout(FlowLayout.RIGHT, 0, JBUI.scale(4))).apply { isOpaque = false }
        btnRow.add(savedBtn)
        btnRow.add(sendBtn)
        composer.add(btnRow, BorderLayout.SOUTH)

        add(composer, BorderLayout.SOUTH)
    }

    private fun buildSpinnerCard(message: String): JPanel = JPanel(BorderLayout()).apply {
        isOpaque = false
        add(JBLabel(message).apply {
            horizontalAlignment = SwingConstants.CENTER
            foreground = subtleText
            font = UIUtil.getLabelFont().deriveFont(Font.ITALIC)
        }, BorderLayout.CENTER)
    }

    private fun buildAnsweringCard(): JComponent {
        val outer = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            border = JBUI.Borders.empty(4)
        }

        outer.add(sectionLabel(htmlEscape(userIntent)))
        outer.add(Box.createVerticalStrut(JBUI.scale(6)))

        for (q in questions) {
            val card = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                isOpaque = true
                background = cardBg
                border = BorderFactory.createCompoundBorder(
                    RoundedBorder(borderColor, JBUI.scale(12)),
                    JBUI.Borders.empty(JBUI.scale(12)),
                )
                alignmentX = LEFT_ALIGNMENT
            }

            val typeHint = if (q.multiSelect) " (select all that apply)" else ""
            card.add(JBLabel("<html><b>${htmlEscape(q.question)}$typeHint</b></html>").apply {
                foreground = textColor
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
                background = inputBg
                foreground = textColor
                caretColor = textColor
                border = BorderFactory.createCompoundBorder(
                    RoundedBorder(borderColor, JBUI.scale(10)),
                    JBUI.Borders.empty(4, 10, 4, 10),
                )
            }

            if (q.multiSelect) {
                // --- MULTI-SELECT: chips toggle on/off, confirm button commits ---
                val selectedSet = mutableSetOf<String>()

                val confirmBtn = styledButton(MyBundle.message("aiBuilder.confirmCustom"), primary = true) {
                    val typed = customField.text.trim()
                    if (typed.isNotEmpty()) selectedSet.add(typed)
                    if (selectedSet.isNotEmpty()) {
                        answers[q.id] = selectedSet.joinToString(", ")
                        lockMultiSelectChips(chipRow, selectedSet)
                        customFieldHolder.isVisible = false
                    }
                }
                val cfInner = JPanel(BorderLayout(JBUI.scale(6), 0)).apply { isOpaque = false }
                cfInner.add(customField, BorderLayout.CENTER)
                cfInner.add(confirmBtn, BorderLayout.EAST)
                customFieldHolder.add(cfInner, BorderLayout.CENTER)
                customField.addActionListener { confirmBtn.doClick() }

                // Add a "Done" button that appears below the chips
                val doneHolder = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
                    isOpaque = false; alignmentX = LEFT_ALIGNMENT
                }
                val doneBtn = styledButton("Done", primary = true) {
                    if (selectedSet.isNotEmpty()) {
                        answers[q.id] = selectedSet.joinToString(", ")
                        lockMultiSelectChips(chipRow, selectedSet)
                        doneHolder.isVisible = false
                        customFieldHolder.isVisible = false
                    }
                }
                doneHolder.add(doneBtn)

                for (option in q.options) {
                    val isCustomTrigger = option.endsWith("...")
                    chipRow.add(optionChip(option) { btn ->
                        if (isCustomTrigger) {
                            customFieldHolder.isVisible = true
                            customField.requestFocusInWindow()
                            card.revalidate(); card.repaint()
                        } else {
                            // Toggle selection
                            if (option in selectedSet) {
                                selectedSet.remove(option)
                                try { btn.javaClass.getMethod("markUnselected").invoke(btn) } catch (_: Exception) {}
                            } else {
                                selectedSet.add(option)
                                try { btn.javaClass.getMethod("markSelected").invoke(btn) } catch (_: Exception) {}
                            }
                            doneHolder.isVisible = selectedSet.isNotEmpty()
                            card.revalidate(); card.repaint()
                        }
                    })
                }

                card.add(chipRow)
                card.add(customFieldHolder)
                card.add(doneHolder)
                doneHolder.isVisible = false
            } else {
                // --- SINGLE SELECT: original behavior ---
                val confirmBtn = styledButton(MyBundle.message("aiBuilder.confirmCustom"), primary = true) {
                    val typed = customField.text.trim()
                    if (typed.isNotEmpty()) selectAnswer(q.id, typed, chipRow, customFieldHolder)
                }
                val cfInner = JPanel(BorderLayout(JBUI.scale(6), 0)).apply { isOpaque = false }
                cfInner.add(customField, BorderLayout.CENTER)
                cfInner.add(confirmBtn, BorderLayout.EAST)
                customFieldHolder.add(cfInner, BorderLayout.CENTER)
                customField.addActionListener { confirmBtn.doClick() }

                for (option in q.options) {
                    val isCustomTrigger = option.endsWith("...")
                    chipRow.add(optionChip(option) { _ ->
                        if (isCustomTrigger) {
                            customFieldHolder.isVisible = true
                            customField.requestFocusInWindow()
                            card.revalidate(); card.repaint()
                        } else {
                            selectAnswer(q.id, option, chipRow, customFieldHolder)
                        }
                    })
                }

                card.add(chipRow)
                card.add(customFieldHolder)
            }

            outer.add(card)
            outer.add(Box.createVerticalStrut(JBUI.scale(10)))
        }

        // "Anything else?" — centered
        val extraCard = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = true
            background = cardBg
            border = BorderFactory.createCompoundBorder(
                RoundedBorder(borderColor, JBUI.scale(12)),
                JBUI.Borders.empty(JBUI.scale(12)),
            )
            alignmentX = LEFT_ALIGNMENT
        }
        extraCard.add(JBLabel("<html><b>${MyBundle.message("aiBuilder.anythingElse")}</b></html>").apply {
            foreground = textColor
            alignmentX = CENTER_ALIGNMENT
            border = JBUI.Borders.empty(0, 0, 8, 0)
        })
        val extraField = JBTextArea().apply {
            rows = 3
            lineWrap = true
            wrapStyleWord = true
            font = UIUtil.getLabelFont()
            isOpaque = true
            background = inputBg
            foreground = textColor
            caretColor = textColor
            border = BorderFactory.createCompoundBorder(
                RoundedBorder(borderColor, JBUI.scale(8)),
                JBUI.Borders.empty(6, 8, 6, 8),
            )
        }
        try { extraField.emptyText.text = MyBundle.message("aiBuilder.anythingElseHint") } catch (_: Exception) { }
        extraCard.add(extraField)
        extraCard.add(Box.createVerticalStrut(JBUI.scale(8)))
        val addNoteBtn = styledButton(MyBundle.message("aiBuilder.addNote")) {
            val note = extraField.text.trim()
            if (note.isNotEmpty()) {
                answers["additional_notes"] = note
                extraField.isEditable = false
                extraField.background = cardBg
            }
        }
        addNoteBtn.alignmentX = CENTER_ALIGNMENT
        extraCard.add(addNoteBtn)

        outer.add(extraCard)
        outer.add(Box.createVerticalStrut(JBUI.scale(12)))

        val continueBtn = styledButton(MyBundle.message("aiBuilder.sendToAiAssistant"), primary = true) { onContinue() }
        val startOverBtn = styledButton(MyBundle.message("aiBuilder.startOver")) { resetToIdle() }

        outer.add(buttonRow(continueBtn, startOverBtn))
        outer.add(Box.createVerticalGlue())

        return JBScrollPane(outer).apply {
            isOpaque = false
            viewport.isOpaque = false
            border = JBUI.Borders.empty()
            verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        }
    }

    private fun buildPromptSentCard(): JComponent {
        val outer = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            border = JBUI.Borders.empty(4)
        }

        outer.add(sectionLabel(MyBundle.message("aiBuilder.promptSentTitle")))
        outer.add(subtitleLabel(MyBundle.message("aiBuilder.promptSentHint")))

        // Render prompt as HTML for better readability (markdown → HTML)
        val promptPane = JEditorPane("text/html", markdownToHtml(generatedPrompt)).apply {
            isEditable = false
            isOpaque = true
            background = cardBg
            foreground = textColor
            border = BorderFactory.createCompoundBorder(
                RoundedBorder(borderColor, JBUI.scale(12), 2),
                JBUI.Borders.empty(14, 14, 14, 14),
            )
            putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
            font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D)
        }
        val scrollPrompt = JBScrollPane(promptPane).apply {
            alignmentX = LEFT_ALIGNMENT
            preferredSize = Dimension(0, JBUI.scale(300))
            maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(500))
            isOpaque = false
            viewport.isOpaque = false
            border = JBUI.Borders.empty()
        }
        outer.add(scrollPrompt)
        outer.add(Box.createVerticalStrut(JBUI.scale(14)))

        // Copy + feedback label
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

        val baseCrowIcon = IconLoader.getIcon("/icons/crow.svg", AiBuilderPanel::class.java)
        val crowIcon = IconUtil.scale(baseCrowIcon, this@AiBuilderPanel, 1.25f)
        val saveBtnGreenBorder = JBColor(Color(0x81, 0xC9, 0x95), Color(0x3A, 0x6E, 0x4A))

        val saveBtn = styledButton("Save prompt", customBorderColor = saveBtnGreenBorder) { showSaveDialog(generatedPrompt) }.apply {
            icon = crowIcon
            iconTextGap = JBUI.scale(6)
        }

        val startOverBtn = styledButton(MyBundle.message("aiBuilder.startOver")) { resetToIdle() }

        // Top row: full-width copy button
        val copyRow = JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
            isOpaque = false
            alignmentX = LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(40))
            add(copyBtn, BorderLayout.CENTER)
            add(copiedLabel, BorderLayout.EAST)
        }
        outer.add(copyRow)
        outer.add(Box.createVerticalStrut(JBUI.scale(8)))

        // Bottom row: Save prompt + Start over, equal width side by side
        val bottomRow = JPanel(java.awt.GridLayout(1, 2, JBUI.scale(8), 0)).apply {
            isOpaque = false
            alignmentX = LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(40))
            add(saveBtn)
            add(startOverBtn)
        }
        outer.add(bottomRow)
        outer.add(Box.createVerticalGlue())

        return JBScrollPane(outer).apply {
            isOpaque = false
            viewport.isOpaque = false
            border = JBUI.Borders.empty()
            verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        }
    }

    private fun buildErrorCard(): JPanel = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        border = JBUI.Borders.empty(4)

        add(JBLabel(MyBundle.message("aiBuilder.errorTitle")).apply {
            font = UIUtil.getLabelFont().deriveFont(Font.BOLD, UIUtil.getLabelFont().size2D + 1f)
            foreground = JBColor.RED
            alignmentX = LEFT_ALIGNMENT
            border = JBUI.Borders.empty(0, 0, 8, 0)
        })
        add(JBLabel("<html>${htmlEscape(errorMessage)}</html>").apply {
            setAllowAutoWrapping(true)
            foreground = textColor
            alignmentX = LEFT_ALIGNMENT
            border = JBUI.Borders.empty(0, 0, 12, 0)
        })

        val retryBtn = styledButton(MyBundle.message("aiBuilder.retry"), primary = true) { onBuildClicked() }
        val startOverBtn = styledButton(MyBundle.message("aiBuilder.startOver")) { resetToIdle() }
        add(buttonRow(retryBtn, startOverBtn))
        add(Box.createVerticalGlue())
    }

    // =====================================================================
    //  ACTIONS
    // =====================================================================

    private fun onBuildClicked() {
        val text = intentField.text.trim()
        if (text.isEmpty()) return
        userIntent = text
        answers.clear()
        followUpRound = 0
        transitionTo(State.GENERATING_QUESTIONS)

        ApplicationManager.getApplication().executeOnPooledThread {
            val systemPrompt = """
                You are a prompt-generation assistant for pycharm assistant AI. The user wants: "$userIntent".
                Generate 3-5 clarifying questions to gather specifics before writing the detailed prompt.

                Each question can be one of two types:
                - "buttons" — user picks exactly ONE option (use for either/or choices)
                - "multi_select" — user can pick MULTIPLE options (use for preferences, features, or anything where several choices make sense together)

                Always include "Custom..." as the last option so the user can type their own answer.

                Respond ONLY as a JSON array (no markdown fences, no explanation):
                [
                  { "id": "short_id", "question": "Your question?", "type": "buttons", "options": ["Opt1", "Opt2", "Custom..."] },
                  { "id": "another_id", "question": "Which features?", "type": "multi_select", "options": ["Feature A", "Feature B", "Feature C", "Custom..."] }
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

    private fun onContinue() {
        // After the first round, check if we need follow-up questions (max 2 follow-up rounds)
        if (followUpRound < 2) {
            transitionTo(State.CHECKING_FOLLOWUP)

            val answersBlock = answers.entries.joinToString("\n") { "- ${it.key}: ${it.value}" }

            ApplicationManager.getApplication().executeOnPooledThread {
                val systemPrompt = """
                    You are a prompt-generation assistant. The user wants: "$userIntent".
                    They have answered these clarifying questions so far:
                    $answersBlock

                    Decide if you have enough detail to write a thorough, detailed prompt, or if
                    you need 1-3 more follow-up questions to fill gaps.

                    If you have enough detail, respond with exactly: READY

                    If you need more questions, respond ONLY as a JSON array (same format as before,
                    no markdown fences, no explanation):
                    [
                      { "id": "short_id", "question": "Follow-up question?", "type": "buttons", "options": ["Opt1", "Opt2", "Custom..."] }
                    ]

                    Use "type": "multi_select" for questions where multiple answers apply (preferences, features).
                    Use "type": "buttons" for single-choice questions.
                    Always include "Custom..." as the last option.
                """.trimIndent()

                val result = openAi.complete(systemPrompt, "Check if follow-up questions are needed.")
                ApplicationManager.getApplication().invokeLater {
                    result.fold(
                        onSuccess = { raw ->
                            val trimmed = raw.trim()
                            if (trimmed.startsWith("READY") || trimmed == "READY") {
                                // Good enough — generate the prompt
                                onGeneratePrompt()
                            } else {
                                val parsed = parseQuestions(trimmed)
                                if (parsed.isEmpty()) {
                                    // Couldn't parse follow-ups, just generate
                                    onGeneratePrompt()
                                } else {
                                    followUpRound++
                                    questions = parsed
                                    transitionTo(State.ANSWERING)
                                }
                            }
                        },
                        onFailure = { _ ->
                            // If follow-up check fails, just generate the prompt
                            onGeneratePrompt()
                        },
                    )
                }
            }
        } else {
            // Already had 2 follow-up rounds, go straight to prompt generation
            onGeneratePrompt()
        }
    }

    private fun onGeneratePrompt() {
        transitionTo(State.GENERATING_PROMPT)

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
                result.fold(
                    onSuccess = { prompt ->
                        generatedPrompt = prompt.trim()
                        copyToClipboard(generatedPrompt)
                        transitionTo(State.PROMPT_SENT)
                    },
                    onFailure = { ex ->
                        log.warn("Prompt generation failed", ex)
                        errorMessage = ex.message ?: "Unknown error"
                        transitionTo(State.ERROR)
                    },
                )
            }
        }
    }


    // =====================================================================
    //  VIEW SAVED PROMPTS DIALOG
    // =====================================================================

    private fun showSavedPromptsDialog() {
        val repo = PromptRepository.getInstance(project)

        var allRows = repo.findAll()

        // Palette matching SavedPromptsFactory
        val greenBorder  = JBColor(Color(0x81, 0xC9, 0x95), Color(0x3A, 0x6E, 0x4A))
        val cardBgCode   = JBColor(Color(0xE6, 0xF4, 0xEA), Color(0x1E, 0x2D, 0x22))
        val greenBadgeBg = JBColor(Color(0x2E, 0x7D, 0x42), Color(0x3A, 0xA8, 0x58))

        val searchField = JBTextField().apply {
            emptyText.text = "Search in prompts\u2026"
            border = BorderFactory.createCompoundBorder(
                RoundedBorder(borderColor, JBUI.scale(8)),
                JBUI.Borders.empty(5, 10, 5, 10),
            )
            background = inputBg
            foreground = textColor
            caretColor = textColor
        }

        val listPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
        }

        fun formatDate(iso: String): String = try {
            val inst = java.time.Instant.parse(iso)
            val ldt  = java.time.LocalDateTime.ofInstant(inst, java.time.ZoneId.systemDefault())
            java.time.format.DateTimeFormatter.ofPattern("dd MMM yyyy  HH:mm").format(ldt)
        } catch (_: Exception) { iso }

        /** Sub-card for PROMPT or CODE / CONTEXT — matches SavedPromptsFactory style */
        fun subCard(title: String, content: String, accentColor: Color): JPanel {
            val area = JTextArea(content).apply {
                lineWrap = true
                wrapStyleWord = true
                isEditable = false
                isOpaque = false
                foreground = textColor
                font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D - 0.5f)
                border = JBUI.Borders.empty(6, 8, 6, 8)
            }
            val scroll = JBScrollPane(area).apply {
                border = JBUI.Borders.empty()
                isOpaque = false
                viewport.isOpaque = false
                verticalScrollBarPolicy   = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
                horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
                preferredSize = Dimension(0, JBUI.scale(120))
            }
            val titleLabel = JBLabel(title).apply {
                font = UIUtil.getLabelFont().deriveFont(Font.BOLD, UIUtil.getLabelFont().size2D - 1f)
                foreground = accentColor
                border = JBUI.Borders.empty(0, 0, 4, 0)
            }
            return JPanel(BorderLayout()).apply {
                isOpaque = true
                background = inputBg
                border = BorderFactory.createCompoundBorder(
                    RoundedBorder(borderColor, JBUI.scale(8)),
                    JBUI.Borders.empty(JBUI.scale(8)),
                )
                add(titleLabel, BorderLayout.NORTH)
                add(scroll, BorderLayout.CENTER)
            }
        }

        fun rebuildList(filter: String) {
            listPanel.removeAll()
            val rows = if (filter.isBlank()) allRows
                       else allRows.filter {
                           it.prompt.contains(filter, ignoreCase = true) ||
                           it.generatedCode?.contains(filter, ignoreCase = true) == true
                       }

            if (rows.isEmpty()) {
                listPanel.add(JBLabel(if (filter.isBlank()) "No saved prompts yet." else "No results for \"$filter\".").apply {
                    border = JBUI.Borders.empty(16, 4)
                    foreground = subtleText
                    alignmentX = LEFT_ALIGNMENT
                })
            }

            for (row in rows) {
                val hasCode = !row.generatedCode.isNullOrBlank()
                val outerBg  = if (hasCode) cardBgCode else cardBg
                val outerBdr = if (hasCode) greenBorder else borderColor

                // ── Outer card ────────────────────────────────────────────
                val card = JPanel().apply {
                    layout = BoxLayout(this, BoxLayout.Y_AXIS)
                    isOpaque = true
                    background = outerBg
                    border = BorderFactory.createCompoundBorder(
                        RoundedBorder(outerBdr, JBUI.scale(12), 2),
                        JBUI.Borders.empty(JBUI.scale(12)),
                    )
                    alignmentX = Component.LEFT_ALIGNMENT
                    maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
                }

                // ── Header row: #id · date · badge ────────────────────────
                val idLabel = JBLabel("#${row.id}").apply {
                    font = UIUtil.getLabelFont().deriveFont(Font.BOLD, UIUtil.getLabelFont().size2D + 2f)
                    foreground = claudeOrange
                }
                val dateLabel = JBLabel(formatDate(row.createdAt)).apply {
                    font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D - 1f)
                    foreground = subtleText
                }
                val badge = JBLabel(if (hasCode) "  + code  " else "  no code  ").apply {
                    font = UIUtil.getLabelFont().deriveFont(Font.BOLD, UIUtil.getLabelFont().size2D - 2f)
                    foreground = if (hasCode) Color.WHITE else subtleText
                    isOpaque = true
                    background = if (hasCode) greenBadgeBg
                                 else JBColor(Color(0xD8, 0xD8, 0xD8), Color(0x33, 0x33, 0x33))
                    border = JBUI.Borders.empty(2, 6, 2, 6)
                }

                val header = JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
                    isOpaque = false
                    alignmentX = Component.LEFT_ALIGNMENT
                    maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(28))
                    val left = JPanel().apply {
                        layout = BoxLayout(this, BoxLayout.X_AXIS)
                        isOpaque = false
                        add(idLabel)
                        add(Box.createHorizontalStrut(JBUI.scale(10)))
                        add(dateLabel)
                    }
                    add(left, BorderLayout.WEST)
                    add(badge, BorderLayout.EAST)
                }

                card.add(header)
                card.add(Box.createVerticalStrut(JBUI.scale(10)))

                // ── Two sub-cards stacked: PROMPT and CODE / CONTEXT ──────
                val promptCard = subCard("PROMPT", row.prompt, claudeOrange)
                val codeContent = row.generatedCode?.takeIf { it.isNotBlank() }
                    ?: "No code reference yet.\nUse \"Add to prompt\" in OwnYourCode to attach one."
                val codeCard = subCard("CODE / CONTEXT", codeContent,
                    if (hasCode) JBColor(Color(0x2E, 0x7D, 0x42), Color(0x3A, 0xA8, 0x58)) else subtleText)

                val splitRow = JPanel(java.awt.GridLayout(2, 1, 0, JBUI.scale(10))).apply {
                    isOpaque = false
                    alignmentX = Component.LEFT_ALIGNMENT
                    maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(300))
                    add(promptCard)
                    add(codeCard)
                }
                card.add(splitRow)
                card.add(Box.createVerticalStrut(JBUI.scale(10)))

                // ── Footer buttons: Copy prompt | Copy code | ... Delete ──
                val copyPromptBtn = styledButton("Copy prompt", primary = true) {
                    copyToClipboard(row.prompt)
                }
                val copyCodeBtn = styledButton("Copy code") {
                    copyToClipboard(row.generatedCode ?: "")
                }.apply { isEnabled = hasCode }

                val deleteBtn = styledButton("Delete") {
                    val confirm = JOptionPane.showConfirmDialog(
                        this@AiBuilderPanel,
                        "Delete prompt #${row.id}?",
                        "Confirm",
                        JOptionPane.YES_NO_OPTION,
                    )
                    if (confirm == JOptionPane.YES_OPTION) {
                        repo.deleteById(row.id)
                        allRows = repo.findAll()
                        rebuildList(searchField.text.trim())
                    }
                }

                val footer = JPanel().apply {
                    layout = BoxLayout(this, BoxLayout.X_AXIS)
                    isOpaque = false
                    alignmentX = Component.LEFT_ALIGNMENT
                    add(copyPromptBtn)
                    add(Box.createHorizontalStrut(JBUI.scale(8)))
                    add(copyCodeBtn)
                    add(Box.createHorizontalGlue())
                    add(deleteBtn)
                }
                card.add(footer)

                listPanel.add(card)
                listPanel.add(Box.createVerticalStrut(JBUI.scale(16)))
            }
            listPanel.revalidate()
            listPanel.repaint()
        }

        rebuildList("")

        searchField.document.addDocumentListener(object : javax.swing.event.DocumentListener {
            override fun insertUpdate(e: javax.swing.event.DocumentEvent?) = rebuildList(searchField.text.trim())
            override fun removeUpdate(e: javax.swing.event.DocumentEvent?) = rebuildList(searchField.text.trim())
            override fun changedUpdate(e: javax.swing.event.DocumentEvent?) = rebuildList(searchField.text.trim())
        })

        val scroll = JBScrollPane(listPanel).apply {
            border = JBUI.Borders.empty()
            isOpaque = false
            verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
            preferredSize = Dimension(JBUI.scale(560), JBUI.scale(500))
        }

        val content = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            isOpaque = true
            background = sidePanelBg
            border = JBUI.Borders.empty(12)
            add(searchField, BorderLayout.NORTH)
            add(scroll, BorderLayout.CENTER)
        }

        JOptionPane.showMessageDialog(
            this,
            content,
            "Saved prompts",
            JOptionPane.PLAIN_MESSAGE,
        )
    }

    // =====================================================================
    //  SAVE TO SQLITE
    // =====================================================================

    /**
     * Opens a small dialog that lets the user optionally paste the generated
     * code before saving the prompt to SQLite via [PromptRepository].
     */
    private fun showSaveDialog(prompt: String) {
        val codeArea = JBTextArea(8, 40).apply {
            lineWrap = true
            wrapStyleWord = true
            border = BorderFactory.createCompoundBorder(
                RoundedBorder(borderColor, JBUI.scale(8)),
                JBUI.Borders.empty(8, 10, 8, 10),
            )
            background = inputBg
            foreground = textColor
            caretColor = textColor
            emptyText.text = "Paste the code generated by the AI (optional)"
        }

        val dialogPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(12)
            add(JBLabel("<html><b>Generated code</b> (optional — leave blank if you don't have it yet)</html>").apply {
                alignmentX = LEFT_ALIGNMENT
                border = JBUI.Borders.empty(0, 0, 8, 0)
            })
            add(JBScrollPane(codeArea).apply {
                alignmentX = LEFT_ALIGNMENT
                verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
                horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
            })
        }

        val result = JOptionPane.showConfirmDialog(
            this,
            dialogPanel,
            "Save prompt",
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE,
        )

        if (result != JOptionPane.OK_OPTION) return

        val code = codeArea.text.trim().ifBlank { null }
        val repo  = PromptRepository.getInstance(project)
        val id    = repo.save(prompt = prompt, generatedCode = code)

        if (id >= 0) {
            JOptionPane.showMessageDialog(
                this,
                "Prompt saved (id = $id).",
                "Saved",
                JOptionPane.INFORMATION_MESSAGE,
            )
        } else {
            JOptionPane.showMessageDialog(
                this,
                "Could not save the prompt. Check the IDE log for details.",
                "Save failed",
                JOptionPane.ERROR_MESSAGE,
            )
        }
    }

    private fun copyToClipboard(text: String) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    }

    private fun selectAnswer(questionId: String, value: String, chipRow: JPanel, customFieldHolder: JPanel) {
        answers[questionId] = value
        customFieldHolder.isVisible = false
        for (comp in chipRow.components) {
            if (comp is JButton) {
                try {
                    if (comp.text == value) {
                        comp.javaClass.getMethod("markSelected").invoke(comp)
                    } else {
                        comp.javaClass.getMethod("markDimmed").invoke(comp)
                    }
                    comp.javaClass.getMethod("lockChip").invoke(comp)
                } catch (_: Exception) { comp.isEnabled = false }
            }
        }
    }

    /** Lock all chips in a multi-select row after the user clicks Done */
    private fun lockMultiSelectChips(chipRow: JPanel, selectedSet: Set<String>) {
        for (comp in chipRow.components) {
            if (comp is JButton) {
                try {
                    if (comp.text in selectedSet) comp.javaClass.getMethod("markSelected").invoke(comp)
                    else comp.javaClass.getMethod("markDimmed").invoke(comp)
                    comp.javaClass.getMethod("lockChip").invoke(comp)
                } catch (_: Exception) { comp.isEnabled = false }
            }
        }
    }

    private fun resetToIdle() {
        userIntent = ""
        intentField.text = ""
        questions = emptyList()
        answers.clear()
        followUpRound = 0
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
            State.CHECKING_FOLLOWUP -> showCard("CHECKING_FOLLOWUP")
            State.GENERATING_PROMPT -> showCard("GENERATING_PROMPT")
            State.ANSWERING -> { replaceCard("ANSWERING", buildAnsweringCard()); showCard("ANSWERING") }
            State.PROMPT_SENT -> { replaceCard("PROMPT_SENT", buildPromptSentCard()); showCard("PROMPT_SENT") }
            State.ERROR -> { replaceCard("ERROR", buildErrorCard()); showCard("ERROR") }
        }
    }

    private fun showCard(name: String) {
        (cardPanel.layout as CardLayout).show(cardPanel, name)
    }

    private fun replaceCard(name: String, panel: JComponent) {
        for (i in cardPanel.componentCount - 1 downTo 0) {
            if (cardPanel.getComponent(i).name == name) { cardPanel.remove(i); break }
        }
        panel.name = name
        cardPanel.add(panel, name)
    }

    // =====================================================================
    //  MARKDOWN → HTML  (simple converter for display)
    // =====================================================================

    private fun markdownToHtml(md: String): String {
        val sb = StringBuilder("<html><body style='font-family:sans-serif;margin:0;padding:0;'>")
        val lines = md.lines()
        var inCodeBlock = false
        for (line in lines) {
            when {
                line.startsWith("```") -> {
                    if (inCodeBlock) { sb.append("</pre>"); inCodeBlock = false }
                    else { sb.append("<pre style='background:#2a2a2a;color:#d4d4d4;padding:8px;border-radius:4px;white-space:pre-wrap;word-wrap:break-word;'>"); inCodeBlock = true }
                }
                inCodeBlock -> sb.append(htmlEscape(line)).append("\n")
                line.startsWith("### ") -> sb.append("<h4 style='margin:6px 0 2px'>${htmlEscape(line.drop(4))}</h4>")
                line.startsWith("## ")  -> sb.append("<h3 style='margin:8px 0 2px'>${htmlEscape(line.drop(3))}</h3>")
                line.startsWith("# ")   -> sb.append("<h2 style='margin:8px 0 2px'>${htmlEscape(line.drop(2))}</h2>")
                line.startsWith("- ")   -> sb.append("<li style='margin:1px 0'>${htmlEscape(line.drop(2))}</li>")
                line.isBlank() -> sb.append("<br>")
                else -> sb.append("<p style='margin:2px 0'>").append(htmlEscape(line)).append("</p>")
            }
        }
        if (inCodeBlock) sb.append("</pre>")
        sb.append("</body></html>")
        return sb.toString()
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
                val type = extractStringField(obj, "type") ?: "buttons"
                results.add(QuestionDef(id, question, options, multiSelect = type == "multi_select"))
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