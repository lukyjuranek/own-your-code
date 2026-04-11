package com.github.lukyjuranek.ownyourcode.settings

import com.github.lukyjuranek.ownyourcode.MyBundle
import com.intellij.openapi.options.Configurable
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JPanel

class OpenAiConfigurable : Configurable {

    private var panel: JPanel? = null
    private lateinit var apiKeyField: JBPasswordField
    private lateinit var modelField: JBTextField
    private lateinit var baseUrlField: JBTextField

    private var initialModel: String = ""
    private var initialBaseUrl: String = ""

    override fun getDisplayName(): String = MyBundle.message("settings.openai.displayName")

    override fun createComponent(): JComponent {
        apiKeyField = JBPasswordField().apply {
            columns = 40
            toolTipText = MyBundle.message("settings.openai.apiKey.tooltip")
        }
        modelField = JBTextField()
        baseUrlField = JBTextField()
        val form = FormBuilder.createFormBuilder()
            .addLabeledComponent(JBLabel(MyBundle.message("settings.openai.apiKey")), apiKeyField, 1, false)
            .addLabeledComponent(JBLabel(MyBundle.message("settings.openai.model")), modelField, 1, false)
            .addLabeledComponent(JBLabel(MyBundle.message("settings.openai.baseUrl")), baseUrlField, 1, false)
            .addComponentFillVertically(JPanel(), 0)
            .panel
        panel = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(10)
            add(
                JBLabel("<html>${MyBundle.message("settings.openai.hint")}</html>").apply {
                    border = JBUI.Borders.empty(0, 0, 10, 0)
                },
                BorderLayout.NORTH,
            )
            add(form, BorderLayout.CENTER)
        }
        reset()
        return panel!!
    }

    override fun isModified(): Boolean {
        if (!::modelField.isInitialized) return false
        val pwd = String(apiKeyField.password).trim()
        val keyChanged = pwd.isNotEmpty()
        return keyChanged ||
            modelField.text.trim() != initialModel.trim() ||
            baseUrlField.text.trim() != initialBaseUrl.trim()
    }

    override fun apply() {
        val settings = OpenAiSettings.getInstance()
        settings.state.model = modelField.text.trim().ifEmpty { "gpt-4o-mini" }
        settings.state.baseUrl = baseUrlField.text.trim().ifEmpty { "https://api.openai.com/v1" }
        val pwd = String(apiKeyField.password).trim()
        if (pwd.isNotEmpty()) {
            OpenAiCredentials.setApiKey(pwd)
            apiKeyField.text = ""
        }
        initialModel = settings.state.model.orEmpty()
        initialBaseUrl = settings.state.baseUrl.orEmpty()
    }

    override fun reset() {
        val settings = OpenAiSettings.getInstance()
        initialModel = settings.state.model.orEmpty()
        initialBaseUrl = settings.state.baseUrl.orEmpty()
        if (::modelField.isInitialized) {
            modelField.text = initialModel
            baseUrlField.text = initialBaseUrl
            apiKeyField.text = ""
        }
    }

    override fun disposeUIResources() {
        panel = null
    }
}
