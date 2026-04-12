package com.github.lukyjuranek.ownyourcode.settings

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe

object OpenAiCredentials {

    private val credentialAttributes = CredentialAttributes(generateServiceName("OwnYourCode", "OpenAI API key"))

    /**
     * Environment variable only — safe on the EDT. Does not touch [PasswordSafe].
     */
    fun getApiKeyFromEnvironment(): String? {
        val fromEnv = System.getenv("OPENAI_API_KEY")?.trim().orEmpty()
        return fromEnv.ifEmpty { null }
    }

    /**
     * Environment first, then password safe. Do **not** call from the EDT when the env var is unset.
     */
    fun getApiKey(): String? {
        getApiKeyFromEnvironment()?.let { return it }
        val fromStore = PasswordSafe.instance.getPassword(credentialAttributes)?.trim().orEmpty()
        return fromStore.ifEmpty { null }
    }

    fun setApiKey(value: String?) {
        if (value.isNullOrBlank()) {
            PasswordSafe.instance.set(credentialAttributes, null)
        } else {
            PasswordSafe.instance.set(credentialAttributes, Credentials("", value))
        }
    }
}
