package com.github.lukyjuranek.ownyourcode.startup

import com.github.lukyjuranek.ownyourcode.ui.AiSuggestionsPanel
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.ui.JBSplitter
import com.intellij.ui.content.Content
import com.intellij.ui.content.ContentManagerEvent
import com.intellij.ui.content.ContentManagerListener
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Component
import javax.swing.JComponent
import javax.swing.JTree

class CommitTabActivity : ProjectActivity {
    override suspend fun execute(project: Project) {
        withContext(Dispatchers.EDT) {
            setupCommitTabInjection(project)
        }
    }

    private fun setupCommitTabInjection(project: Project) {
        val toolWindowManager = ToolWindowManager.getInstance(project)

        project.messageBus.connect().subscribe(ToolWindowManagerListener.TOPIC, object : ToolWindowManagerListener {
            override fun stateChanged(toolWindowManager: ToolWindowManager) {
                val tw = toolWindowManager.getToolWindow("Commit") ?: toolWindowManager.getToolWindow("Changes")
                if (tw?.isVisible == true) {
                    tw.contentManager.contents.forEach { injectIntoContent(it, project) }
                }
            }
        })

        val tw = toolWindowManager.getToolWindow("Commit") ?: toolWindowManager.getToolWindow("Changes") ?: return

        tw.contentManager.addContentManagerListener(object : ContentManagerListener {
            override fun contentAdded(event: ContentManagerEvent) {
                injectIntoContent(event.content, project)
            }
        })

        tw.contentManager.contents.forEach { injectIntoContent(it, project) }
    }

    private fun injectIntoContent(content: Content, project: Project) {
        if (content.displayName != "Commit") return

        val component = content.component as? JComponent ?: return

        ApplicationManager.getApplication().invokeLater {
            if (project.isDisposed) return@invokeLater

            val splitter = findMainSplitter(component)
            if (splitter != null) {
                // Check if already injected anywhere in the hierarchy
                if (UIUtil.findComponentOfType(component, AiSuggestionsPanel::class.java) != null) {
                    return@invokeLater
                }

                val originalSecond = splitter.secondComponent ?: return@invokeLater

                val aiPanel = AiSuggestionsPanel(project, content)

                // Vertical split: [ AI suggestions (top) | Commit Message (bottom) ]
                val innerSplitter = JBSplitter(true, 0.3f)
                innerSplitter.firstComponent = aiPanel
                innerSplitter.secondComponent = originalSecond as JComponent

                splitter.secondComponent = innerSplitter
                splitter.revalidate()
                splitter.repaint()
                thisLogger().info("Successfully injected AI Suggestions into Commit tab")
            }
        }
    }

    private fun findMainSplitter(container: JComponent): JBSplitter? {
        val splitters = UIUtil.findComponentsOfType(container, JBSplitter::class.java)
        if (splitters.isEmpty()) return null

        // In the non-modal commit UI, the vertical splitter separates the changes tree and the commit editor.
        // We look for a vertical splitter (isVertical = true) where the top part has a tree.
        return splitters.firstOrNull { s ->
            s.isVertical && s.firstComponent != null && hasTree(s.firstComponent)
        } ?: splitters.firstOrNull { it.isVertical } ?: splitters.firstOrNull()
    }

    private fun hasTree(component: Component?): Boolean {
        if (component == null) return false
        if (component is JTree) return true
        val jc = component as? JComponent ?: return false
        return UIUtil.findComponentOfType(jc, JTree::class.java) != null
    }
}
