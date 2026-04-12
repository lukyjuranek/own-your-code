package com.github.lukyjuranek.ownyourcode.toolWindow

import com.github.lukyjuranek.ownyourcode.services.PromptRepository
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.content.ContentFactory
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Insets
import java.awt.RenderingHints
import java.awt.datatransfer.StringSelection
import java.awt.geom.RoundRectangle2D
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JTextArea
import javax.swing.ScrollPaneConstants
import javax.swing.border.AbstractBorder
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * Tool window that shows all saved prompts as large cards.
 * Each card has:
 *   - Header: #id  ·  date  ·  [+ code] badge
 *   - Left sub-card:  prompt text (scrollable)
 *   - Right sub-card: generated_code / context reference (scrollable)
 *   - Footer: Copy prompt | Copy code | Delete buttons
 */
class SavedPromptsFactory : ToolWindowFactory {

    // ── Palette (mirrors AiBuilderPanel) ─────────────────────────────────

    private val sidePanelBg  = JBColor(Color(0xF2, 0xF2, 0xF2), Color(0x18, 0x18, 0x18))
    private val cardBg       = JBColor(Color(0xE8, 0xE8, 0xE8), Color(0x22, 0x22, 0x22))
    private val cardBgCode   = JBColor(Color(0xE6, 0xF4, 0xEA), Color(0x1E, 0x2D, 0x22))
    private val innerBg      = JBColor(Color(0xFF, 0xFF, 0xFF), Color(0x2A, 0x2A, 0x2A))
    private val borderColor  = JBColor(Color(0xC0, 0xC0, 0xC0), Color(0x3C, 0x3C, 0x3C))
    private val greenBorder  = JBColor(Color(0x81, 0xC9, 0x95), Color(0x3A, 0x6E, 0x4A))
    private val textColor    = JBColor(Color(0x1A, 0x1A, 0x1A), Color(0xD4, 0xD4, 0xD4))
    private val subtleText   = JBColor(Color(0x80, 0x80, 0x80), Color(0x70, 0x70, 0x70))
    private val claudeOrange = JBColor(Color(0xDA, 0x7B, 0x56), Color(0xE0, 0x7A, 0x3A))
    private val greenBadgeBg = JBColor(Color(0x2E, 0x7D, 0x42), Color(0x3A, 0xA8, 0x58))

    // ── Rounded border (same as AiBuilderPanel.RoundedBorder) ────────────

    private inner class RoundedBorder(
        private val color: Color,
        private val radius: Int,
        private val thickness: Int = 1,
    ) : AbstractBorder() {
        override fun paintBorder(c: Component, g: Graphics, x: Int, y: Int, w: Int, h: Int) {
            val g2 = g.create() as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = color
            g2.stroke = java.awt.BasicStroke(thickness.toFloat())
            val inset = thickness / 2.0
            g2.draw(
                RoundRectangle2D.Double(
                    x + inset, y + inset,
                    w - thickness.toDouble(), h - thickness.toDouble(),
                    radius.toDouble(), radius.toDouble(),
                )
            )
            g2.dispose()
        }
        override fun getBorderInsets(c: Component): Insets = JBUI.insets(thickness + 1)
        override fun getBorderInsets(c: Component, insets: Insets): Insets {
            val v = thickness + 1; insets.set(v, v, v, v); return insets
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    private fun formatDate(iso: String): String = try {
        val ldt = LocalDateTime.ofInstant(Instant.parse(iso), ZoneId.systemDefault())
        DateTimeFormatter.ofPattern("dd MMM yyyy  HH:mm").format(ldt)
    } catch (_: Exception) { iso }

    private fun copyToClipboard(text: String) {
        java.awt.Toolkit.getDefaultToolkit().systemClipboard
            .setContents(StringSelection(text), null)
    }

    private fun styledButton(text: String, primary: Boolean = false, action: () -> Unit): JButton {
        val radius   = JBUI.scale(14)
        val btnBg    = if (primary) claudeOrange
                       else JBColor(Color(0xDE, 0xDE, 0xDE), Color(0x2E, 0x2E, 0x2E))
        val btnFg    = if (primary) Color.WHITE else textColor
        val btnBorder = if (primary) claudeOrange else borderColor

        return object : JButton(text) {
            init {
                isOpaque = false; isFocusPainted = false; isContentAreaFilled = false
                foreground = btnFg
                font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D)
                border = BorderFactory.createCompoundBorder(
                    RoundedBorder(btnBorder, radius),
                    JBUI.Borders.empty(5, 14, 5, 14),
                )
                addActionListener { action() }
            }
            override fun paintComponent(g: Graphics) {
                val g2 = g.create() as Graphics2D
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val bg = if (primary) {
                    when { model.isPressed -> btnBg.darker(); model.isRollover -> btnBg.brighter(); else -> btnBg }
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

    // ── Tool window entry point ───────────────────────────────────────────

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val repo = PromptRepository.getInstance(project)

        // Root scroll container
        val listPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = true
            background = sidePanelBg
            border = JBUI.Borders.empty(12, 12, 12, 12)
        }

        // ── Search bar ────────────────────────────────────────────────────
        val searchField = JBTextField().apply {
            emptyText.text = "Search in prompts…"
            background = innerBg
            foreground = textColor
            caretColor = textColor
            border = BorderFactory.createCompoundBorder(
                RoundedBorder(borderColor, JBUI.scale(8)),
                JBUI.Borders.empty(5, 10, 5, 10),
            )
        }

        // ── Card builder ──────────────────────────────────────────────────
        fun buildCard(row: PromptRepository.SavedPrompt, onDelete: () -> Unit): JPanel {
            val hasCode  = !row.generatedCode.isNullOrBlank()
            val outerBg  = if (hasCode) cardBgCode else cardBg
            val outerBdr = if (hasCode) greenBorder else borderColor

            // ── Outer card ────────────────────────────────────────────────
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

            // ── Header row: #id · date · badge ───────────────────────────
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

            // ── Two sub-cards side by side ────────────────────────────────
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
                    preferredSize = Dimension(0, JBUI.scale(160))
                }
                val titleLabel = JBLabel(title).apply {
                    font = UIUtil.getLabelFont().deriveFont(Font.BOLD, UIUtil.getLabelFont().size2D - 1f)
                    foreground = accentColor
                    border = JBUI.Borders.empty(0, 0, 4, 0)
                }
                return JPanel(BorderLayout()).apply {
                    isOpaque = true
                    background = innerBg
                    border = BorderFactory.createCompoundBorder(
                        RoundedBorder(borderColor, JBUI.scale(8)),
                        JBUI.Borders.empty(JBUI.scale(8)),
                    )
                    add(titleLabel, BorderLayout.NORTH)
                    add(scroll, BorderLayout.CENTER)
                }
            }

            val promptCard = subCard("PROMPT", row.prompt, claudeOrange)
            val codeContent = row.generatedCode?.takeIf { it.isNotBlank() }
                ?: "No code reference yet.\nUse \"Add to prompt\" in OwnYourCode to attach one."
            val codeCard = subCard("CODE / CONTEXT", codeContent,
                if (hasCode) JBColor(Color(0x2E, 0x7D, 0x42), Color(0x3A, 0xA8, 0x58)) else subtleText)

            // Split panel: prompt left, code right
            val splitRow = JPanel(java.awt.GridLayout(2, 1, 0, JBUI.scale(10))).apply {
    isOpaque = false
    alignmentX = Component.LEFT_ALIGNMENT
    maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(360))
                add(promptCard)
                add(codeCard)
            }
            card.add(splitRow)
            card.add(Box.createVerticalStrut(JBUI.scale(10)))

            // ── Footer buttons ────────────────────────────────────────────
            val copyPromptBtn = styledButton("Copy prompt", primary = true) {
                copyToClipboard(row.prompt)
            }
            val copyCodeBtn = styledButton("Copy code") {
                copyToClipboard(row.generatedCode ?: "")
            }.apply { isEnabled = hasCode }

            val deleteBtn = styledButton("Delete") {
                val confirm = JOptionPane.showConfirmDialog(
                    null,
                    "Delete prompt #${row.id}?",
                    "Confirm",
                    JOptionPane.YES_NO_OPTION,
                )
                if (confirm == JOptionPane.YES_OPTION) onDelete()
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

            return card
        }

        // ── Rebuild list ──────────────────────────────────────────────────
        var allRows = repo.findAll()

        fun rebuild(filter: String) {
            listPanel.removeAll()

            val rows = if (filter.isBlank()) allRows
                       else allRows.filter {
                           it.prompt.contains(filter, ignoreCase = true) ||
                           it.generatedCode?.contains(filter, ignoreCase = true) == true
                       }

            if (rows.isEmpty()) {
                listPanel.add(
                    JBLabel(if (filter.isBlank()) "No saved prompts yet." else "No results for \"$filter\".").apply {
                        border = JBUI.Borders.empty(16, 4)
                        foreground = subtleText
                        alignmentX = Component.LEFT_ALIGNMENT
                    }
                )
            } else {
                for (row in rows) {
                    listPanel.add(
                        buildCard(row) {
                            repo.deleteById(row.id)
                            allRows = repo.findAll()
                            rebuild(searchField.text.trim())
                        }
                    )
                    listPanel.add(Box.createVerticalStrut(JBUI.scale(16)))
                }
            }

            listPanel.revalidate()
            listPanel.repaint()
        }

        rebuild("")

        // Live search
        searchField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = rebuild(searchField.text.trim())
            override fun removeUpdate(e: DocumentEvent?) = rebuild(searchField.text.trim())
            override fun changedUpdate(e: DocumentEvent?) = rebuild(searchField.text.trim())
        })

        // ── Assemble root panel ───────────────────────────────────────────
        val scroll = JBScrollPane(listPanel).apply {
            border = JBUI.Borders.empty()
            isOpaque = false
            viewport.background = sidePanelBg
            verticalScrollBarPolicy   = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        }

        val refreshBtn = styledButton("↻ Refresh") {
            allRows = repo.findAll()
            rebuild(searchField.text.trim())
        }

        val topBar = JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
            isOpaque = false
            add(searchField, BorderLayout.CENTER)
            add(refreshBtn, BorderLayout.EAST)
        }

        val root = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            isOpaque = true
            background = sidePanelBg
            border = JBUI.Borders.empty(8)
            add(topBar, BorderLayout.NORTH)
            add(scroll, BorderLayout.CENTER)
        }

        // Auto-refresh when the tool window becomes visible
        root.addHierarchyListener { e ->
            if (e.changeFlags and java.awt.event.HierarchyEvent.SHOWING_CHANGED.toLong() != 0L && root.isShowing) {
                allRows = repo.findAll()
                rebuild(searchField.text.trim())
            }
        }

        val content = ContentFactory.getInstance().createContent(root, "", false)
        toolWindow.contentManager.addContent(content)
    }

    override fun shouldBeAvailable(project: Project) = true
}