package com.github.lukyjuranek.ownyourcode.toolWindow

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.LineNumberConverter
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.ScalableIcon
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.icons.AllIcons
import com.intellij.ui.EditorTextField
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.content.ContentFactory
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.github.lukyjuranek.ownyourcode.MyBundle
import com.github.lukyjuranek.ownyourcode.code.CodeSectionEvent
import com.github.lukyjuranek.ownyourcode.code.CodeSectionNotifier
import com.github.lukyjuranek.ownyourcode.services.CodeSectionTrackerService
import com.github.lukyjuranek.ownyourcode.services.QuizUnderstandingService
import com.github.lukyjuranek.ownyourcode.services.PromptRepository
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.AlphaComposite
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.LinearGradientPaint
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.io.File
import java.nio.file.Paths
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JLayeredPane
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.BorderFactory
import javax.swing.JScrollPane
import javax.swing.ListSelectionModel
import javax.swing.ScrollPaneConstants
import javax.swing.Icon
import javax.swing.SwingConstants
import javax.swing.SwingUtilities

class OwnYourCodeFactory : ToolWindowFactory {

    init {
        thisLogger().warn("Don't forget to remove all non-needed sample code files with their corresponding registration entries in `plugin.xml`.")
    }

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val tracker = project.service<CodeSectionTrackerService>()
        val understandingStats = project.service<QuizUnderstandingService>()
        val listPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(0, 8, 8, 8)
            alignmentX = JPanel.LEFT_ALIGNMENT
            alignmentY = Component.TOP_ALIGNMENT
        }

        val defaultToolWindowIcon: Icon = AllIcons.Actions.Learn

        fun syncToolWindowBadgeIcon() {
            if (project.isDisposed) return
            val hasPending = tracker.blocks().isNotEmpty()
            // Always use the same wrapper type so stripe scaling matches; only the dot toggles.
            toolWindow.setIcon(ToolWindowIconWithBadge(defaultToolWindowIcon, hasPending))
        }

        val statsUnderstandingLabel = JBLabel().apply {
            setAllowAutoWrapping(true)
            alignmentX = Component.LEFT_ALIGNMENT
            foreground = UIUtil.getLabelForeground()
            font = font.deriveFont(Font.BOLD)
        }
        val statsQuestionsLabel = JBLabel().apply {
            setAllowAutoWrapping(true)
            alignmentX = Component.LEFT_ALIGNMENT
            foreground = UIUtil.getLabelForeground()
            border = JBUI.Borders.empty(JBUI.scale(4), 0, 0, 0)
        }
        val statsSection =
            object : JPanel() {
                init {
                    layout = BoxLayout(this, BoxLayout.Y_AXIS)
                    alignmentX = Component.LEFT_ALIGNMENT
                    alignmentY = Component.TOP_ALIGNMENT
                    border = BorderFactory.createCompoundBorder(
                        BorderFactory.createMatteBorder(
                            0,
                            0,
                            1,
                            0,
                            JBUI.CurrentTheme.CustomFrameDecorations.separatorForeground(),
                        ),
                        JBUI.Borders.empty(8, 8, 8, 8),
                    )
                    add(statsUnderstandingLabel)
                    add(statsQuestionsLabel)
                }

                override fun getMaximumSize(): Dimension {
                    val pref = preferredSize
                    return Dimension(Int.MAX_VALUE, pref.height)
                }
            }

        fun refreshStatsSection() {
            if (project.isDisposed) return
            val open = tracker.blocks().size
            val answered = understandingStats.answeredCount()
            val total = answered + open
            val pct = understandingStats.answeredOutOfAllPercent(open)
            if (pct == null) {
                statsUnderstandingLabel.text = MyBundle.message("statsNoActivityUnderstanding")
                statsQuestionsLabel.text = MyBundle.message("statsNoActivityQuestions")
            } else {
                statsUnderstandingLabel.text = MyBundle.message("statsUnderstandingLine", pct)
                statsQuestionsLabel.text = MyBundle.message("statsQuestionsLine", answered, total)
            }
            syncToolWindowBadgeIcon()
        }

        fun wrappingLabel(text: String) = JBLabel(text).apply {
            setAllowAutoWrapping(true)
        }

        fun blockTitle(section: CodeSectionEvent): String {
            val shortName = Paths.get(section.filePath).fileName?.toString() ?: section.filePath
            val base = if (section.startLine == section.endLine) {
                MyBundle.message("codeSectionBoxTitleOneLine", shortName, section.startLine)
            } else {
                MyBundle.message("codeSectionBoxTitleRange", shortName, section.startLine, section.endLine)
            }
            if (section.editedStartLine == section.startLine && section.editedEndLine == section.endLine) {
                return base
            }
            val suffix = if (section.editedStartLine == section.editedEndLine) {
                MyBundle.message("codeSectionEditedSuffixOne", section.editedStartLine)
            } else {
                MyBundle.message("codeSectionEditedSuffixRange", section.editedStartLine, section.editedEndLine)
            }
            return "$base $suffix"
        }

        fun textForSection(section: CodeSectionEvent): String {
            val vf = LocalFileSystem.getInstance().findFileByIoFile(File(section.filePath)) ?: return section.snippet
            val doc = FileDocumentManager.getInstance().getDocument(vf) ?: return section.snippet
            val start0 = section.startLine - 1
            val end0 = section.endLine - 1
            if (start0 < 0 || start0 >= doc.lineCount) return section.snippet
            val end0c = minOf(end0, doc.lineCount - 1)
            val range = TextRange.create(doc.getLineStartOffset(start0), doc.getLineEndOffset(end0c))
            return doc.getText(range).ifEmpty { section.snippet }
        }

        fun fileTypeForSection(section: CodeSectionEvent) =
            LocalFileSystem.getInstance().findFileByIoFile(File(section.filePath))?.fileType
                ?: FileTypeManager.getInstance().getFileTypeByFileName(
                    Paths.get(section.filePath).fileName?.toString() ?: "txt",
                )

        fun openSectionInEditor(section: CodeSectionEvent) {
            ApplicationManager.getApplication().invokeLater {
                if (project.isDisposed) return@invokeLater
                val vf = LocalFileSystem.getInstance().findFileByIoFile(File(section.filePath))
                    ?: return@invokeLater
                val line0 = (section.editedStartLine - 1).coerceAtLeast(0)
                OpenFileDescriptor(project, vf, line0, 0).navigate(true)
            }
        }

        fun disposeEditorsIn(container: Container) {
            for (i in container.componentCount - 1 downTo 0) {
                when (val c = container.getComponent(i)) {
                    is SnippetCollapseHost -> c.disposeEditors()
                    is SnippetEditorPanel -> {
                        val ed = c.snippetEditor
                        if (!ed.isDisposed) {
                            EditorFactory.getInstance().releaseEditor(ed)
                        }
                    }
                    is SnippetEditorTextFieldPanel -> {
                        val ed = c.editorTextField.editor
                        if (ed != null && !ed.isDisposed) {
                            EditorFactory.getInstance().releaseEditor(ed)
                        }
                    }
                    is Container -> disposeEditorsIn(c)
                }
            }
        }

        // ── Symbol extraction (Python-first) ─────────────────────────────
        fun extractSymbolName(snippet: String): String? {
            val defRegex   = Regex("""^\s*(?:async\s+)?def\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(""", RegexOption.MULTILINE)
            val classRegex = Regex("""^\s*class\s+([A-Za-z_][A-Za-z0-9_]*)\s*[:(]""",         RegexOption.MULTILINE)
            return defRegex.find(snippet)?.groupValues?.get(1)
                ?: classRegex.find(snippet)?.groupValues?.get(1)
        }

        // ── "Add to prompt" dialog ────────────────────────────────────────
        fun showAddToPromptDialog(section: CodeSectionEvent) {
            val repo    = PromptRepository.getInstance(project)
            val allRows = repo.findAll()          // newest first

            if (allRows.isEmpty()) {
                JOptionPane.showMessageDialog(
                    null,
                    "No saved prompts yet. Generate and save a prompt first.",
                    "No prompts",
                    JOptionPane.INFORMATION_MESSAGE,
                )
                return
            }

            // Split: without code first, then with code
            val withoutCode = allRows.filter { it.generatedCode.isNullOrBlank() }
            val withCode    = allRows.filter { !it.generatedCode.isNullOrBlank() }
            val ordered     = withoutCode + withCode

            // Build display labels
            fun formatDate(iso: String): String = try {
                val inst = java.time.Instant.parse(iso)
                val ldt  = java.time.LocalDateTime.ofInstant(inst, java.time.ZoneId.systemDefault())
                java.time.format.DateTimeFormatter.ofPattern("dd MMM HH:mm").format(ldt)
            } catch (_: Exception) { iso }

            val labels = ordered.map { row ->
                val preview = row.prompt.lines().first().take(60).let {
                    if (row.prompt.lines().first().length > 60) "$it…" else it
                }
                val codeFlag = if (!row.generatedCode.isNullOrBlank()) " [+code]" else ""
                "#${row.id}  ${formatDate(row.createdAt)}$codeFlag — $preview"
            }.toTypedArray()

            // Separator index between the two groups
            val separatorIdx = withoutCode.size

            val list = JList(labels).apply {
                selectionMode = ListSelectionModel.SINGLE_SELECTION
                selectedIndex = 0
                // Grey out items that already have code (still selectable)
                cellRenderer = javax.swing.DefaultListCellRenderer().let { base ->
                    javax.swing.ListCellRenderer<Any> { l, value, index, isSelected, cellHasFocus ->
                        base.getListCellRendererComponent(l, value, index, isSelected, cellHasFocus).also { comp ->
                            if (index >= separatorIdx && !isSelected) {
                                comp.foreground = java.awt.Color(0x99, 0x99, 0x99)
                            }
                        }
                    }
                }
            }

            // Section headers panel
            val panel = JPanel(java.awt.BorderLayout(0, JBUI.scale(6))).apply {
                border = JBUI.Borders.empty(4)
                val headerLabel = JBLabel("<html>" +
                    "<b>Without code</b> (${withoutCode.size})  →  shown first<br>" +
                    "<span style='color:gray'>With code (${withCode.size})  →  shown after</span>" +
                    "</html>")
                add(headerLabel, java.awt.BorderLayout.NORTH)
                add(JScrollPane(list).apply {
                    preferredSize = Dimension(JBUI.scale(480), JBUI.scale(260))
                }, java.awt.BorderLayout.CENTER)
            }

            val result = JOptionPane.showConfirmDialog(
                null,
                panel,
                "Add context to prompt",
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE,
            )
            if (result != JOptionPane.OK_OPTION) return

            val selectedIdx = list.selectedIndex
            if (selectedIdx < 0) return
            val selectedRow = ordered[selectedIdx]

            // Build the context line
            val fileName   = Paths.get(section.filePath).fileName?.toString() ?: section.filePath
            val symbolName = extractSymbolName(textForSection(section))
            val contextLine = if (symbolName != null) {
                "\n\n### Context\n`$symbolName` in `$fileName` (lines ${section.startLine}–${section.endLine})"
            } else {
                "\n\n### Context\n`$fileName` lines ${section.startLine}–${section.endLine}"
            }

            // Append to the prompt text and save back
            val updatedCode = (selectedRow.generatedCode?.trimEnd() ?: "") + contextLine
            repo.deleteById(selectedRow.id)
            val newId = repo.save(selectedRow.prompt, updatedCode)

            JOptionPane.showMessageDialog(
                null,
                "Context added to prompt #${selectedRow.id} → saved as #$newId.",
                "Done",
                JOptionPane.INFORMATION_MESSAGE,
            )
        }

        fun createBlockPanel(section: CodeSectionEvent, blockIndex: Int): JPanel {
            val text = textForSection(section)
            val lineCount = text.count { it == '\n' } + 1
            val factory = EditorFactory.getInstance()
            val document = factory.createDocument(text)
            val diskVirtualFile = LocalFileSystem.getInstance().findFileByIoFile(File(section.filePath))

            val lines = lineCount.coerceAtLeast(1)
            val padY = JBUI.scale(8)

            fun sizeSnippetHolder(lineHeightPx: Int, lineCountForHeight: Int): Int =
                lineHeightPx * lineCountForHeight + padY

            val editorHolder: JPanel = if (diskVirtualFile != null) {
                val editor = factory.createEditor(
                    document,
                    project,
                    diskVirtualFile,
                    true,
                    EditorKind.MAIN_EDITOR,
                )
                editor.settings.apply {
                    isUseSoftWraps = false
                    isCaretRowShown = false
                    isFoldingOutlineShown = false
                }
                configureSnippetEditorLineNumbers(editor, section.startLine, section.endLine)
                configureSnippetEditorNoVirtualTail(editor)
                editor.component.border = JBUI.Borders.empty()
                val lh = editor.lineHeight.coerceAtLeast(JBUI.scale(16))
                val h = sizeSnippetHolder(lh, lines)
                if (lineCount > SnippetCollapseHost.COLLAPSED_LINE_LIMIT) {
                    val scroll = JBScrollPane(editor.component).apply {
                        border = JBUI.Borders.empty(4, 8, 8, 8)
                        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
                        viewport.background = editor.contentComponent.background
                    }
                    SnippetCollapseHost(project, editor, null, scroll, lh, lineCount, padY, text).apply {
                        alignmentX = Component.LEFT_ALIGNMENT
                        alignmentY = Component.TOP_ALIGNMENT
                    }
                } else {
                    editor.component.border = JBUI.Borders.empty(4, 8, 8, 8)
                    SnippetEditorPanel(editor).apply {
                        preferredSize = Dimension(JBUI.scale(80), h)
                        maximumSize = Dimension(Int.MAX_VALUE, h)
                        minimumSize = Dimension(JBUI.scale(80), minOf(h, JBUI.scale(40)))
                        alignmentY = Component.TOP_ALIGNMENT
                    }
                }
            } else {
                val fileType = fileTypeForSection(section)
                val etf = EditorTextField(document, project, fileType, true, false).apply {
                    border = JBUI.Borders.empty(4, 8, 8, 8)
                    alignmentX = JPanel.LEFT_ALIGNMENT
                    addSettingsProvider { ed ->
                        ed.settings.isUseSoftWraps = false
                        ed.settings.isCaretRowShown = false
                        ed.settings.isFoldingOutlineShown = false
                        configureSnippetEditorLineNumbers(ed, section.startLine, section.endLine)
                        configureSnippetEditorNoVirtualTail(ed)
                    }
                }
                val lh = JBUI.scale(18)
                val h = sizeSnippetHolder(lh, lines)
                val innerScroll = JBScrollPane(
                    etf,
                    ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                    ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED,
                ).apply {
                    border = JBUI.Borders.empty()
                    viewport.background = UIUtil.getPanelBackground()
                    preferredSize = Dimension(JBUI.scale(80), h)
                    maximumSize = Dimension(Int.MAX_VALUE, h)
                    minimumSize = Dimension(JBUI.scale(80), minOf(h, JBUI.scale(40)))
                }
                if (lineCount > SnippetCollapseHost.COLLAPSED_LINE_LIMIT) {
                    SnippetCollapseHost(project, null, etf, innerScroll, lh, lineCount, padY, text).apply {
                        alignmentX = Component.LEFT_ALIGNMENT
                        alignmentY = Component.TOP_ALIGNMENT
                    }
                } else {
                    SnippetEditorTextFieldPanel(etf, innerScroll).apply {
                        preferredSize = Dimension(JBUI.scale(80), h)
                        maximumSize = Dimension(Int.MAX_VALUE, h)
                        minimumSize = Dimension(JBUI.scale(80), minOf(h, JBUI.scale(40)))
                        alignmentY = Component.TOP_ALIGNMENT
                    }
                }
            }

            // Clamp vertical max to preferred height so parent BoxLayout cannot stretch this row and
            // inflate BorderLayout.CENTER into empty space below the title/button line.
            val titleRow =
                object : JPanel(BorderLayout()) {
                    override fun getMaximumSize(): Dimension {
                        val pref = preferredSize
                        return Dimension(Int.MAX_VALUE, pref.height)
                    }
                }.apply {
                    border = JBUI.Borders.empty(8, 8, 4, 8)
                    alignmentX = Component.LEFT_ALIGNMENT
                    alignmentY = Component.TOP_ALIGNMENT
                    add(
                        wrappingLabel(blockTitle(section)).apply {
                            alignmentX = Component.LEFT_ALIGNMENT
                            verticalAlignment = SwingConstants.BOTTOM
                        },
                        BorderLayout.CENTER,
                    )
                    add(
                        JPanel(BorderLayout()).apply {
                            isOpaque = false
                            alignmentY = Component.TOP_ALIGNMENT
                            add(
                                JButton(MyBundle.message("goToSection")).apply {
                                    isEnabled = diskVirtualFile != null
                                    toolTipText = if (diskVirtualFile != null) {
                                        MyBundle.message("goToSection.tooltip")
                                    } else {
                                        MyBundle.message("goToSection.unavailable")
                                    }
                                    margin = JBUI.insets(2, 8, 2, 8)
                                    addActionListener { openSectionInEditor(section) }
                                },
                                BorderLayout.NORTH,
                            )
                        },
                        BorderLayout.EAST,
                    )
                }

            val sidePanel = createSnippetSidePanel(
                project,
                text,
                section.filePath,
                blockIndex,
                tracker,
                ::refreshStatsSection,
            )
            val contentRow = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                alignmentX = Component.LEFT_ALIGNMENT
                alignmentY = Component.TOP_ALIGNMENT
                add(editorHolder.apply { alignmentX = Component.LEFT_ALIGNMENT })
                add(Box.createVerticalStrut(JBUI.scale(12)))
                add(sidePanel.apply { alignmentX = Component.LEFT_ALIGNMENT })
                maximumSize = Dimension(Int.MAX_VALUE, stackHeight)
            }

            val buttonRow = JPanel(BorderLayout()).apply {
                border = JBUI.Borders.empty(4, 8, 0, 8)
                alignmentX = Component.LEFT_ALIGNMENT

                val addToPromptBtn = JButton("Add to prompt").apply {
                    addActionListener { showAddToPromptDialog(section) }
                }
                add(addToPromptBtn, BorderLayout.WEST)

                add(
                    editorHolder.apply {
                        alignmentX = Component.LEFT_ALIGNMENT
                        alignmentY = Component.TOP_ALIGNMENT
                    },
                )
                add(Box.createVerticalStrut(JBUI.scale(12)))
                add(
                    sidePanel.apply {
                        alignmentX = Component.LEFT_ALIGNMENT
                        alignmentY = Component.TOP_ALIGNMENT
                    },
                )
                // Do not cap height: side panel grows when AI description/quiz load; fixed max used to clip content.
                maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
            }

            return JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                alignmentX = Component.LEFT_ALIGNMENT
                alignmentY = Component.TOP_ALIGNMENT
                border = JBUI.Borders.empty(0, 0, JBUI.scale(4), 0)
                add(titleRow.apply { alignmentY = Component.TOP_ALIGNMENT })
                add(contentRow)
                maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
            }
        }

        fun rebuild(blocks: List<CodeSectionEvent>) {
            disposeEditorsIn(listPanel)
            listPanel.removeAll()
            if (blocks.isEmpty()) {
                listPanel.add(
                    wrappingLabel(MyBundle.message("editedBlocksEmpty")).apply {
                        border = JBUI.Borders.empty(12, 8, 8, 8)
                        alignmentX = JPanel.LEFT_ALIGNMENT
                        alignmentY = Component.TOP_ALIGNMENT
                        verticalAlignment = SwingConstants.TOP
                    },
                )
            } else {
                blocks.forEachIndexed { index, section ->
                    listPanel.add(
                        createBlockPanel(section, index).apply {
                            alignmentY = Component.TOP_ALIGNMENT
                        },
                    )
                    listPanel.add(Box.createVerticalStrut(JBUI.scale(12)))
                }
            }
            listPanel.revalidate()
            listPanel.repaint()
            refreshStatsSection()
        }

        rebuild(tracker.blocks())

        project.messageBus.connect(toolWindow.disposable).subscribe(
            CodeSectionNotifier.TOPIC,
            CodeSectionNotifier { blocks ->
                ApplicationManager.getApplication().invokeLater {
                    rebuild(blocks)
                }
            },
        )

        val scroll = JBScrollPane(
            listPanel,
            ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
            ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER,
        ).apply {
            border = JBUI.Borders.empty()
            viewport.background = UIUtil.getPanelBackground()
        }

        val panel = JPanel(BorderLayout()).apply {
            add(statsSection, BorderLayout.NORTH)
            add(scroll, BorderLayout.CENTER)
        }

        Disposer.register(
            toolWindow.disposable,
            object : Disposable {
                override fun dispose() {
                    disposeEditorsIn(listPanel)
                }
            },
        )

        val content = ContentFactory.getInstance().createContent(panel, "", false)
        toolWindow.contentManager.addContent(content)
    }

    override fun shouldBeAvailable(project: Project) = true
}

/**
 * Wraps the stripe icon with stable [getIconWidth]/[getIconHeight] and [ScalableIcon] behavior.
 * When [showBadge] is true, draws a small dot inside the same bounds (no size change vs base-only).
 */
private class ToolWindowIconWithBadge(
    private val base: Icon,
    private val showBadge: Boolean,
) : Icon, ScalableIcon {
    override fun getScale(): Float = when (base) {
        is ScalableIcon -> base.getScale()
        else -> 1f
    }

    override fun scale(scaleFactor: Float): Icon {
        val scaledBase = when (base) {
            is ScalableIcon -> base.scale(scaleFactor)
            else -> base
        }
        return ToolWindowIconWithBadge(scaledBase, showBadge)
    }

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        base.paintIcon(c, g, x, y)
        if (!showBadge) return
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val d = JBUI.scale(5).coerceAtLeast(4)
            val inset = JBUI.scale(1)
            g2.color = JBColor(Color(0xE6, 0x5C, 0x00), Color(0xFF, 0xB7, 0x4D))
            val ox = (x + base.iconWidth - d - inset).coerceAtLeast(x)
            g2.fillOval(ox, y + inset, d, d)
        } finally {
            g2.dispose()
        }
    }

    override fun getIconWidth(): Int = base.iconWidth

    override fun getIconHeight(): Int = base.iconHeight
}

/** File line indices in the gutter (buffer line 1 → [startLine1] in the project file). */
private fun configureSnippetEditorLineNumbers(editor: Editor, startLine1: Int, endLine1: Int) {
    val maxShown = maxOf(startLine1, endLine1)
    editor.gutter.setLineNumberConverter(
        object : LineNumberConverter {
            override fun convert(editor: Editor, lineNumber: Int): Int? =
                startLine1 + (lineNumber - 1)

            override fun getMaxLineNumber(editor: Editor): Int? = maxShown
        },
    )
    editor.settings.isLineNumbersShown = true
}

/** Disables IntelliJ’s extra scrollable area below/after the last line for snippet editors only. */
private fun configureSnippetEditorNoVirtualTail(editor: Editor) {
    editor.settings.apply {
        additionalLinesCount = 0
        additionalColumnsCount = 0
        isAdditionalPageAtBottom = false
    }
}

/**
 * Bottom Y of the last document line in [scrollPane]'s coordinates, for aligning overlays (e.g. fade).
 * Returns null if the editor is not yet in the scroll hierarchy or conversion fails.
 */
private fun textBottomYInScrollPane(editor: Editor, scrollPane: JBScrollPane): Int? {
    if (editor.isDisposed) return null
    val doc = editor.document
    if (doc.lineCount < 1) return null
    val lastLine0 = doc.lineCount - 1
    val p = editor.logicalPositionToXY(LogicalPosition(lastLine0, 0))
    val content = editor.contentComponent
    if (!content.isShowing) return null
    return try {
        val pt = SwingUtilities.convertPoint(content, 0, p.y + editor.lineHeight, scrollPane)
        pt.y.coerceAtLeast(0)
    } catch (_: IllegalArgumentException) {
        null
    }
}

private const val SNIPPET_COLLAPSED_LINES = 15

/**
 * Keeps the first [lineCount] lines (split on `\n`); drops everything from the start of line `lineCount + 1` onward.
 * If there are fewer than [lineCount] lines, returns [text] unchanged.
 */
private fun snippetHeadLines(text: String, lineCount: Int): String {
    if (lineCount <= 0) return ""
    var idx = 0
    repeat(lineCount) {
        val nl = text.indexOf('\n', idx)
        if (nl < 0) return text
        idx = nl + 1
    }
    return text.substring(0, idx)
}

/**
 * Capped-height snippet scroll: [scrollPane] fills a [JLayeredPane]; when [drawFade] is true, a gradient
 * strip is drawn along the bottom edge of that pane only (expand/collapse lives outside, below this host).
 */
private class SnippetEditorChromeHost(
    private val scrollPane: JBScrollPane,
    lineHeightPx: Int,
    private val baseColor: () -> Color,
) : JPanel(BorderLayout()) {

    var minWidthPx: Int = JBUI.scale(80)
    var capHeightPx: Int = JBUI.scale(40)
    var drawFade: Boolean = false

    /** Updated when the editor lays out (e.g. line numbers on) so fade height matches real rows. */
    var lineHeightForFade: Int = lineHeightPx

    /**
     * Bottom of the last text line in [scrollPane] coordinates; when non-null and [drawFade] is true,
     * the fade strip aligns its bottom to this value so the gradient sits on the last line instead
     * of on empty space below shorter documents.
     */
    var fadeContentBottomY: Int? = null

    private val layered = JLayeredPane().apply {
        isOpaque = false
        layout = null
        alignmentX = Component.LEFT_ALIGNMENT
    }

    private val fadeHeightPx: Int
        get() = (lineHeightForFade * 2.5f * 3f).toInt().coerceIn(JBUI.scale(48), JBUI.scale(168))

    private val fadeStrip = object : JPanel() {
        init {
            isOpaque = false
            layout = null
        }

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            if (!drawFade || width <= 0 || height <= 0) return
            val fh = height.coerceAtMost(fadeHeightPx)
            if (fh <= 0) return
            val base = baseColor()
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
                g2.setRenderingHint(
                    RenderingHints.KEY_ALPHA_INTERPOLATION,
                    RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY,
                )
                g2.composite = AlphaComposite.SrcOver
                val top = Color(base.red, base.green, base.blue, 0)
                val mid = Color(base.red, base.green, base.blue, 140)
                val bottom = Color(base.red, base.green, base.blue, 255)
                val paint = LinearGradientPaint(
                    0f,
                    0f,
                    0f,
                    fh.toFloat(),
                    floatArrayOf(0f, 0.35f, 1f),
                    arrayOf(top, mid, bottom),
                )
                g2.paint = paint
                g2.fillRect(0, 0, width, fh)
            } finally {
                g2.dispose()
            }
        }
    }

    init {
        isOpaque = false
        alignmentX = Component.LEFT_ALIGNMENT
        alignmentY = Component.TOP_ALIGNMENT
        layered.alignmentY = Component.TOP_ALIGNMENT
        layered.add(scrollPane, JLayeredPane.DEFAULT_LAYER)
        layered.add(fadeStrip, JLayeredPane.DRAG_LAYER)
        add(layered, BorderLayout.CENTER)
        layered.addComponentListener(
            object : ComponentAdapter() {
                override fun componentResized(e: ComponentEvent) {
                    layoutChrome()
                    fadeStrip.repaint()
                }
            },
        )
    }

    fun layoutChrome() {
        val w = layered.width
        val h = layered.height
        if (w <= 0 || h <= 0) return
        scrollPane.setBounds(0, 0, w, h)
        if (drawFade) {
            val fhMax = fadeHeightPx.coerceAtMost(h)
            if (fhMax > 0) {
                fadeStrip.isVisible = true
                val targetBottom = minOf(h, fadeContentBottomY ?: h).coerceAtLeast(0)
                var stripH = fhMax
                var y = targetBottom - stripH
                if (y < 0) {
                    stripH = targetBottom.coerceAtMost(fhMax).coerceAtLeast(0)
                    y = 0
                }
                fadeStrip.setBounds(0, y, w, stripH)
            } else {
                fadeStrip.isVisible = false
                fadeStrip.setBounds(0, 0, 0, 0)
            }
        } else {
            fadeStrip.isVisible = false
            fadeStrip.setBounds(0, 0, 0, 0)
        }
    }

    /** Position the fade strip after [capHeightPx] or parent layout changes. */
    fun syncChromeLayout() {
        layoutChrome()
        repaint()
        fadeStrip.repaint()
    }

    override fun getPreferredSize(): Dimension = Dimension(minWidthPx, capHeightPx)

    override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, capHeightPx)

    override fun getMinimumSize(): Dimension = Dimension(minWidthPx, minOf(capHeightPx, JBUI.scale(40)))
}

/**
 * Long snippets: collapsed preview loads the first [COLLAPSED_DOCUMENT_LINES] lines into the editor
 * inside a viewport sized for [COLLAPSED_LINE_LIMIT] rows. The full text is kept in [fullSnippetText];
 * expand restores the full document so scrolling works.
 */
private class SnippetCollapseHost(
    private val project: Project,
    private val diskEditor: Editor?,
    private val editorTextField: EditorTextField?,
    private val scrollPane: JBScrollPane,
    private val lineHeightPx: Int,
    private val totalLines: Int,
    private val padY: Int,
    private val fullSnippetText: String,
) : JPanel() {

    private var outerPrefW = JBUI.scale(80)
    private var outerPrefH = JBUI.scale(40)

    private var expanded = false

    private val toggle = JButton().apply {
        horizontalAlignment = SwingConstants.TRAILING
        border = JBUI.Borders.empty(0, 0, 0, 0)
        margin = JBUI.insets(4, 10, 4, 10)
        isFocusable = false
        isOpaque = false
        isBorderPainted = false
    }

    private val expandCollapseRow =
        object : JPanel(FlowLayout(FlowLayout.TRAILING, 0, 0)) {
            init {
                isOpaque = false
                alignmentX = Component.LEFT_ALIGNMENT
                border = JBUI.Borders.empty(JBUI.scale(4), JBUI.scale(8), 0, JBUI.scale(8))
                add(toggle)
            }

            override fun getMaximumSize(): Dimension {
                val p = preferredSize
                return Dimension(Int.MAX_VALUE, p.height)
            }
        }

    private val chromeHost = SnippetEditorChromeHost(
        scrollPane,
        lineHeightPx,
        {
            diskEditor?.contentComponent?.background
                ?: editorTextField?.editor?.contentComponent?.background
                ?: scrollPane.viewport?.background
                ?: UIUtil.getPanelBackground()
        },
    )

    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        alignmentX = Component.LEFT_ALIGNMENT
        alignmentY = Component.TOP_ALIGNMENT
        add(
            chromeHost.apply {
                alignmentX = Component.LEFT_ALIGNMENT
                alignmentY = Component.TOP_ALIGNMENT
            },
        )
        add(
            expandCollapseRow.apply {
                alignmentX = Component.LEFT_ALIGNMENT
                alignmentY = Component.TOP_ALIGNMENT
            },
        )
        toggle.addActionListener {
            expanded = !expanded
            applyState()
        }
        applyState()
    }

    override fun getPreferredSize(): Dimension = Dimension(outerPrefW, outerPrefH)

    override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, outerPrefH)

    override fun getMinimumSize(): Dimension = Dimension(outerPrefW, minOf(outerPrefH, JBUI.scale(40)))

    /** Line rows × height + small slack (uses [lineHeightPx] from construction). */
    private fun heightForVisibleLines(lineHeight: Int, visibleLines: Int): Int =
        lineHeight * visibleLines + padY

    private fun applyDocumentForCollapse(collapsed: Boolean) {
        if (project.isDisposed) return
        val doc = diskEditor?.document ?: editorTextField?.document ?: return
        val desired =
            if (collapsed) {
                snippetHeadLines(fullSnippetText, COLLAPSED_DOCUMENT_LINES)
            } else {
                fullSnippetText
            }
        if (doc.charsSequence.contentEquals(desired)) return
        WriteCommandAction.runWriteCommandAction(project) {
            if (!project.isDisposed) {
                doc.setText(desired)
            }
        }
    }

    private fun applyState() {
        val collapsed = !expanded && totalLines > COLLAPSED_LINE_LIMIT
        applyDocumentForCollapse(collapsed)

        val ed = diskEditor ?: editorTextField?.editor
        val lhLive = ed?.lineHeight?.coerceAtLeast(JBUI.scale(16)) ?: lineHeightPx
        chromeHost.lineHeightForFade = lhLive

        val visibleLines =
            when {
                !collapsed -> totalLines
                else -> COLLAPSED_LINE_LIMIT
            }
        val snippetH = heightForVisibleLines(lhLive, visibleLines)

        scrollPane.verticalScrollBarPolicy = if (collapsed) {
            ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER
        } else {
            ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
        }
        scrollPane.horizontalScrollBarPolicy = if (collapsed) {
            ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        } else {
            ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED
        }
        if (collapsed) {
            scrollPane.verticalScrollBar.value = 0
            scrollPane.horizontalScrollBar.value = 0
        }

        toggle.text = if (collapsed) {
            MyBundle.message("snippetExpand")
        } else {
            MyBundle.message("snippetCollapse")
        }

        val minW = JBUI.scale(80)
        chromeHost.minWidthPx = minW
        chromeHost.capHeightPx = snippetH
        chromeHost.drawFade = collapsed
        chromeHost.fadeContentBottomY =
            if (collapsed) {
                ed?.let { textBottomYInScrollPane(it, scrollPane) }
            } else {
                null
            }
        chromeHost.syncChromeLayout()

        scrollPane.preferredSize = Dimension(minW, snippetH)
        scrollPane.maximumSize = Dimension(Int.MAX_VALUE, snippetH)
        scrollPane.minimumSize = Dimension(minW, minOf(snippetH, JBUI.scale(40)))

        scrollPane.viewport?.let { vp ->
            if (collapsed) {
                val ins = scrollPane.insets
                val innerH = (snippetH - ins.top - ins.bottom).coerceAtLeast(JBUI.scale(8))
                vp.preferredSize = Dimension(minW, innerH)
            } else {
                vp.preferredSize = null
            }
        }

        outerPrefW = minW
        expandCollapseRow.invalidate()
        outerPrefH = snippetH + expandCollapseRow.preferredSize.height

        revalidate()
        parent?.revalidate()
        chromeHost.syncChromeLayout()

        if (collapsed) {
            SwingUtilities.invokeLater {
                if (project.isDisposed) return@invokeLater
                if (!expanded && totalLines > COLLAPSED_LINE_LIMIT) {
                    val ed2 = diskEditor ?: editorTextField?.editor
                    chromeHost.fadeContentBottomY = ed2?.let { textBottomYInScrollPane(it, scrollPane) }
                    chromeHost.syncChromeLayout()
                }
            }
        }
        if (collapsed && editorTextField != null && ed == null) {
            SwingUtilities.invokeLater {
                if (project.isDisposed) return@invokeLater
                if (editorTextField?.editor != null) applyState()
            }
        }
    }

    fun disposeEditors() {
        diskEditor?.let { ed ->
            if (!ed.isDisposed) {
                EditorFactory.getInstance().releaseEditor(ed)
            }
        }
        editorTextField?.editor?.let { ed ->
            if (!ed.isDisposed) {
                EditorFactory.getInstance().releaseEditor(ed)
            }
        }
    }

    companion object {
        /** When to offer expand/collapse; viewport height uses this many rows when collapsed. */
        const val COLLAPSED_LINE_LIMIT = SNIPPET_COLLAPSED_LINES

        /**
         * Lines of source loaded in collapsed mode — one fewer than [COLLAPSED_LINE_LIMIT] so the
         * document never occupies an extra logical line (e.g. trailing newline) beyond the fixed viewport.
         */
        const val COLLAPSED_DOCUMENT_LINES = SNIPPET_COLLAPSED_LINES - 1
    }
}

/** Read-only [Editor] from [EditorFactory.createEditor] when the snippet file exists on disk. */
private class SnippetEditorPanel(val snippetEditor: Editor) : JPanel(BorderLayout()) {
    init {
        // NORTH avoids vertical stretch inside the parent; height comes from outer preferred/max size.
        add(snippetEditor.component, BorderLayout.NORTH)
    }
}

/** [EditorTextField] fallback when there is no on-disk [VirtualFile] (no [LightVirtualFile] on compile classpath). */
private class SnippetEditorTextFieldPanel(
    val editorTextField: EditorTextField,
    scroll: JBScrollPane,
) : JPanel(BorderLayout()) {
    init {
        add(scroll, BorderLayout.NORTH)
    }
}
