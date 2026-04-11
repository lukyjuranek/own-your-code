package com.github.lukyjuranek.ownyourcode.startup

import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.github.lukyjuranek.ownyourcode.services.DocumentListenerService

class MyProjectActivity : ProjectActivity {

    override suspend fun execute(project: Project) {
        project.service<DocumentListenerService>()
        thisLogger().warn("Don't forget to remove all non-needed sample code files with their corresponding registration entries in `plugin.xml`.")
    }
}