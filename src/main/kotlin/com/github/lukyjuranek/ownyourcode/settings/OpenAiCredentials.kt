package com.github.lukyjuranek.ownyourcode.settings

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe

object OpenAiCredentials {

    private val credentialAttributes = CredentialAttributes(generateServiceName("OwnYourCode", "OpenAI API key"))

    fun getApiKey(): String? {
        val fromStore = PasswordSafe.instance.getPassword(credentialAttributes)?.trim().orEmpty()
        if (fromStore.isNotEmpty()) return fromStore
        val fromEnv = System.getenv("OPENAI_API_KEY")?.trim().orEmpty()
        return fromEnv.ifEmpty { null }
    }

    fun setApiKey(value: String?) {
        if (value.isNullOrBlank()) {
            PasswordSafe.instance.set(credentialAttributes, null)
        } else {
            PasswordSafe.instance.set(credentialAttributes, Credentials("", value))
        }
    }
}
