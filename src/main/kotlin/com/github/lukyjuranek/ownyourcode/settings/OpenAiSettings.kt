package com.github.lukyjuranek.ownyourcode.settings

import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service

@Service(Service.Level.APP)
@State(name = "OwnYourCodeOpenAiSettings", storages = [Storage("ownyourcode-openai.xml")])
class OpenAiSettings : SimplePersistentStateComponent<OpenAiSettings.State>(State()) {

    class State : BaseState() {
        var model by string("gpt-4o-mini")
        var baseUrl by string("https://api.openai.com/v1")
    }

    companion object {
        fun getInstance(): OpenAiSettings = service()
    }
}
