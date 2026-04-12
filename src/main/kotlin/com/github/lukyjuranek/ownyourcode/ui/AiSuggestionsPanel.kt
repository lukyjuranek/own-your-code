package com.github.lukyjuranek.ownyourcode.ui

import com.github.lukyjuranek.ownyourcode.services.AiSuggestionsManager
import com.github.lukyjuranek.ownyourcode.services.SuggestedCommit
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JPanel

class AiSuggestionsPanel(private val project: Project, parentDisposable: Disposable) : JPanel(BorderLayout()) {
    private val contentPanel = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }

    init {
        add(JBScrollPane(contentPanel), BorderLayout.CENTER)
        project.messageBus.connect(parentDisposable).subscribe(AiSuggestionsManager.SUGGESTIONS_CHANGED, object : AiSuggestionsManager.SuggestionsListener {
            override fun onSuggestionsChanged() { refreshSuggestions() }
        })
        refreshSuggestions()
    }

    private fun refreshSuggestions() {
        contentPanel.removeAll()
        val suggestions = project.service<AiSuggestionsManager>().currentSuggestions
        if (suggestions.isEmpty()) {
            contentPanel.add(JBLabel("No AI suggestions yet. Run 'Suggest Atomic Commits' to start.").apply {
                border = JBUI.Borders.empty(20)
                foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
            })
        } else {
            suggestions.forEach { suggestion -> contentPanel.add(createSuggestionCard(suggestion)) }
            contentPanel.add(javax.swing.Box.createVerticalGlue())
        }
        revalidate(); repaint()
    }

    private fun createSuggestionCard(suggestion: SuggestedCommit) = JPanel(BorderLayout()).apply {
        border = JBUI.Borders.compound(JBUI.Borders.empty(5), JBUI.Borders.customLine(JBUI.CurrentTheme.ToolWindow.headerBackground(), 1))
        val header = JPanel(BorderLayout()).apply {
            val titleText = suggestion.title.ifBlank { suggestion.message }
            add(JBLabel("<html><b>$titleText</b> ${if (suggestion.isReady) "" else "<i>(WIP)</i>"}</html>"), BorderLayout.WEST)
            add(JButton("Apply").apply {
                addActionListener {
                    applySuggestion(suggestion)
                    text = "Applied"
                    isEnabled = false
                }
            }, BorderLayout.EAST)
        }
        add(header, BorderLayout.NORTH)
        val filesText = suggestion.files.joinToString("<br>") { "&nbsp;&nbsp;• $it" }
        val reasoningHtml = if (suggestion.reasoning.isNotBlank()) "<br><br><i>Reasoning:</i><br>${suggestion.reasoning}" else ""
        add(JBLabel("<html>$filesText$reasoningHtml</html>").apply { border = JBUI.Borders.empty(5, 10) }, BorderLayout.CENTER)

        maximumSize = java.awt.Dimension(Int.MAX_VALUE, preferredSize.height)
    }

    private fun applySuggestion(suggestion: SuggestedCommit) {
        val clm = ChangeListManager.getInstance(project)
        val name = if (suggestion.isReady) suggestion.message else "Work In Progress (AI Identified)"
        val description = buildString {
            append(suggestion.title)
            if (suggestion.reasoning.isNotBlank()) {
                append("\n\n")
                append(suggestion.reasoning)
            }
        }.trim()
        val list = clm.findChangeList(name) ?: clm.addChangeList(name, description)
        val changes = clm.allChanges.filter { ch -> suggestion.files.any { ch.virtualFile?.path?.endsWith(it) == true } }
        if (changes.isNotEmpty()) clm.moveChangesTo(list, *changes.toTypedArray())
    }
}
