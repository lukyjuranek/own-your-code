package com.github.lukyjuranek.ownyourcode.toolWindow

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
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
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.io.File
import java.nio.file.Paths
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants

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
        }

        val understandingLabel = JBLabel().apply {
            setAllowAutoWrapping(true)
            border = JBUI.Borders.empty(8, 8, 4, 8)
            foreground = UIUtil.getLabelDisabledForeground()
            alignmentX = Component.LEFT_ALIGNMENT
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

            fun sizeSnippetHolder(lineHeightPx: Int): Int = lineHeightPx * lines + padY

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
                editor.component.border = JBUI.Borders.empty(4, 8, 8, 8)
                val lh = editor.lineHeight.coerceAtLeast(JBUI.scale(16))
                val h = sizeSnippetHolder(lh)
                SnippetEditorPanel(editor).apply {
                    preferredSize = Dimension(JBUI.scale(80), h)
                    maximumSize = Dimension(Int.MAX_VALUE, h)
                    minimumSize = Dimension(JBUI.scale(80), minOf(h, JBUI.scale(40)))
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
                val h = sizeSnippetHolder(lh)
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
                SnippetEditorTextFieldPanel(etf, innerScroll).apply {
                    preferredSize = Dimension(JBUI.scale(80), h)
                    maximumSize = Dimension(Int.MAX_VALUE, h)
                    minimumSize = Dimension(JBUI.scale(80), minOf(h, JBUI.scale(40)))
                }
            }

            val titleRow = JPanel(BorderLayout()).apply {
                border = JBUI.Borders.empty(8, 8, 4, 8)
                alignmentX = Component.LEFT_ALIGNMENT
                maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
                add(
                    wrappingLabel(blockTitle(section)).apply {
                        alignmentX = Component.LEFT_ALIGNMENT
                    },
                    BorderLayout.CENTER,
                )
                // EAST in BorderLayout stretches children vertically; wrap so the button keeps preferred height.
                add(
                    JPanel(BorderLayout()).apply {
                        isOpaque = false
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
                add(editorHolder.apply { alignmentX = Component.LEFT_ALIGNMENT })
                add(Box.createVerticalStrut(JBUI.scale(12)))
                add(sidePanel.apply { alignmentX = Component.LEFT_ALIGNMENT })
                // Do not cap height: side panel grows when AI description/quiz load; fixed max used to clip content.
                maximumSize = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
            }

            val buttonRow = JPanel(BorderLayout()).apply {
                border = JBUI.Borders.empty(4, 8, 0, 8)
                alignmentX = Component.LEFT_ALIGNMENT
                add(
                    JButton(MyBundle.message("hideSnippet")).apply {
                        addActionListener { tracker.removeAt(blockIndex) }
                    },
                    BorderLayout.EAST,
                )
                maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(40))
            }

            return JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                alignmentX = Component.LEFT_ALIGNMENT
                border = JBUI.Borders.empty(0, 0, JBUI.scale(4), 0)
                add(titleRow)
                add(contentRow)
                add(buttonRow)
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
                    },
                )
            } else {
                blocks.forEachIndexed { index, section ->
                    listPanel.add(createBlockPanel(section, index))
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
                JButton(MyBundle.message("hideSections")).apply {
                    addActionListener { tracker.hide() }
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
