package com.github.lukyjuranek.ownyourcode.services

import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic

@Service(Service.Level.PROJECT)
class AiSuggestionsManager {
    var currentSuggestions: List<SuggestedCommit> = emptyList()
        private set

    fun updateSuggestions(suggestions: List<SuggestedCommit>, project: Project) {
        this.currentSuggestions = suggestions
        project.messageBus.syncPublisher(SUGGESTIONS_CHANGED).onSuggestionsChanged()
    }

    companion object {
        val SUGGESTIONS_CHANGED = Topic.create("AI Suggestions Changed", SuggestionsListener::class.java)
    }

    interface SuggestionsListener {
        fun onSuggestionsChanged()
    }
}
