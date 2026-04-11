package com.github.lukyjuranek.ownyourcode.toolWindow

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.EditorTextField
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
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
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
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants
import javax.swing.SwingConstants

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

        val understandingLabel = JBLabel().apply {
            setAllowAutoWrapping(true)
            border = JBUI.Borders.empty(8, 8, 4, 8)
            foreground = UIUtil.getLabelDisabledForeground()
            alignmentX = Component.LEFT_ALIGNMENT
            verticalAlignment = SwingConstants.TOP
        }

        fun refreshUnderstandingHeader() {
            if (project.isDisposed) return
            understandingLabel.text = understandingStats.formatHeaderLine(tracker.blocks().size)
        }

        fun wrappingLabel(text: String) = JBLabel(text).apply {
            setAllowAutoWrapping(true)
        }

        fun blockTitle(section: CodeSectionEvent): String {
            val shortName = Paths.get(section.filePath).fileName?.toString() ?: section.filePath
            return if (section.startLine == section.endLine) {
                MyBundle.message("codeSectionBoxTitleOneLine", shortName, section.startLine)
            } else {
                MyBundle.message("codeSectionBoxTitleRange", shortName, section.startLine, section.endLine)
            }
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
                val line0 = (section.startLine - 1).coerceAtLeast(0)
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
                    isLineNumbersShown = false
                    isFoldingOutlineShown = false
                }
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
                        ed.settings.isLineNumbersShown = false
                        ed.settings.isFoldingOutlineShown = false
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
                ::refreshUnderstandingHeader,
            )
            val contentRow = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                alignmentX = Component.LEFT_ALIGNMENT
                alignmentY = Component.TOP_ALIGNMENT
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

            val buttonRow =
                object : JPanel(BorderLayout()) {
                    override fun getMaximumSize(): Dimension {
                        val pref = preferredSize
                        return Dimension(Int.MAX_VALUE, pref.height)
                    }
                }.apply {
                    border = JBUI.Borders.empty(4, 8, 0, 8)
                    alignmentX = Component.LEFT_ALIGNMENT
                    alignmentY = Component.TOP_ALIGNMENT
                    add(
                        JPanel(BorderLayout()).apply {
                            isOpaque = false
                            alignmentY = Component.TOP_ALIGNMENT
                            add(
                                JButton(MyBundle.message("hideSnippet")).apply {
                                    addActionListener { tracker.removeAt(blockIndex) }
                                },
                                BorderLayout.NORTH,
                            )
                        },
                        BorderLayout.EAST,
                    )
                }

            return JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                alignmentX = Component.LEFT_ALIGNMENT
                alignmentY = Component.TOP_ALIGNMENT
                border = JBUI.Borders.empty(0, 0, JBUI.scale(4), 0)
                add(titleRow.apply { alignmentY = Component.TOP_ALIGNMENT })
                add(contentRow)
                add(buttonRow.apply { alignmentY = Component.TOP_ALIGNMENT })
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
            refreshUnderstandingHeader()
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
            add(understandingLabel, BorderLayout.NORTH)
            add(scroll, BorderLayout.CENTER)
            add(
                JPanel(FlowLayout(FlowLayout.CENTER, 0, JBUI.scale(6))).apply {
                    isOpaque = false
                    add(
                        JButton(MyBundle.message("hideSections")).apply {
                            addActionListener { tracker.hide() }
                        },
                    )
                },
                BorderLayout.SOUTH,
            )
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
 * Capped-height snippet area: [scrollPane] fills the box; expand/collapse sits on a bottom overlay
 * inside the same bounds (with an optional fade above the control when collapsed).
 */
private class SnippetEditorChromeHost(
    private val scrollPane: JBScrollPane,
    private val lineHeightPx: Int,
    private val baseColor: () -> Color,
    private val toggle: JButton,
) : JPanel(BorderLayout()) {

    var minWidthPx: Int = JBUI.scale(80)
    var capHeightPx: Int = JBUI.scale(40)
    var drawFade: Boolean = false

    private val layered = JLayeredPane().apply {
        isOpaque = false
        layout = null
        alignmentX = Component.LEFT_ALIGNMENT
    }

    private val fadeHeightPx: Int
        get() = (lineHeightPx * 2.5f).toInt().coerceIn(JBUI.scale(16), JBUI.scale(56))

    private val overlay = object : JPanel() {
        init {
            isOpaque = false
            layout = null
        }

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            if (!drawFade || width <= 0 || height <= 0) return
            val fh = fadeHeightPx.coerceAtMost(height)
            if (fh <= 0) return
            val base = baseColor()
            val g2 = g.create() as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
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
            g2.dispose()
        }
    }

    init {
        isOpaque = false
        alignmentX = Component.LEFT_ALIGNMENT
        alignmentY = Component.TOP_ALIGNMENT
        layered.alignmentY = Component.TOP_ALIGNMENT
        overlay.add(toggle)
        layered.add(scrollPane, JLayeredPane.DEFAULT_LAYER)
        layered.add(overlay, JLayeredPane.DRAG_LAYER)
        add(layered, BorderLayout.CENTER)
        layered.addComponentListener(
            object : ComponentAdapter() {
                override fun componentResized(e: ComponentEvent) = layoutChrome()
            },
        )
    }

    fun layoutChrome() {
        val w = layered.width
        val h = layered.height
        if (w <= 0 || h <= 0) return
        scrollPane.setBounds(0, 0, w, h)
        toggle.setSize(toggle.preferredSize.width, toggle.preferredSize.height)
        val th = toggle.height
        val tw = toggle.width
        val barH = (th + JBUI.scale(6)).coerceAtLeast(JBUI.scale(22))
        val overlayH = if (drawFade) {
            (fadeHeightPx + barH).coerceAtMost(h)
        } else {
            barH.coerceAtMost(h)
        }
        val y = h - overlayH
        overlay.setBounds(0, y, w, overlayH)
        val inset = JBUI.scale(8)
        toggle.setLocation((w - tw - inset).coerceAtLeast(inset), overlayH - barH + (barH - th) / 2)
    }

    override fun getPreferredSize(): Dimension = Dimension(minWidthPx, capHeightPx)

    override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, capHeightPx)

    override fun getMinimumSize(): Dimension = Dimension(minWidthPx, minOf(capHeightPx, JBUI.scale(40)))
}

/**
 * Long snippets: collapsed preview loads only the first [COLLAPSED_LINE_LIMIT] lines into the editor;
 * the full text is kept in [fullSnippetText]. Expand restores the full document so scrolling works.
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
        isFocusable = false
        isOpaque = false
        isBorderPainted = false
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
        toggle,
    )

    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        alignmentX = Component.LEFT_ALIGNMENT
        alignmentY = Component.TOP_ALIGNMENT
        add(
            chromeHost.apply {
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

    private fun heightForVisibleLines(visibleLines: Int): Int = lineHeightPx * visibleLines + padY

    private fun applyDocumentForCollapse(collapsed: Boolean) {
        if (project.isDisposed) return
        val doc = diskEditor?.document ?: editorTextField?.document ?: return
        val desired =
            if (collapsed) snippetHeadLines(fullSnippetText, COLLAPSED_LINE_LIMIT) else fullSnippetText
        if (doc.charsSequence.contentEquals(desired)) return
        WriteCommandAction.runWriteCommandAction(project) {
            if (!project.isDisposed) {
                doc.setText(desired)
            }
        }
    }

    private fun applyState() {
        val collapsed = !expanded && totalLines > COLLAPSED_LINE_LIMIT
        val visibleLines = if (collapsed) COLLAPSED_LINE_LIMIT else totalLines
        val snippetH = heightForVisibleLines(visibleLines)

        applyDocumentForCollapse(collapsed)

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
        chromeHost.repaint()
        chromeHost.layoutChrome()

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
        outerPrefH = snippetH

        revalidate()
        parent?.revalidate()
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
        const val COLLAPSED_LINE_LIMIT = SNIPPET_COLLAPSED_LINES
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
