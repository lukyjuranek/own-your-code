package com.github.lukyjuranek.ownyourcode.services

import com.github.lukyjuranek.ownyourcode.MyBundle
import com.intellij.openapi.diagnostic.logger
import com.intellij.util.io.HttpRequests
import org.jetbrains.annotations.VisibleForTesting
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

/**
 * Thin wrapper around the OpenAI Chat Completions API.
 *
 * Uses [HttpRequests] (bundled with IntelliJ) so we don't need
 * an extra OkHttp / Retrofit dependency.
 *
 * The API key is read from the existing `settings.openai.apiKey`
 * bundle property so that the team can share it via the committed
 * properties file.
 *
 * Registered as an application-level service in plugin.xml.
 */
class OpenAiService {

    private val log = logger<OpenAiService>()

    /** Model to use — can be overridden via bundle later. */
    private val model: String = "gpt-4o-mini"

    /** Base URL for the completions endpoint. */
    private val baseUrl: String = "https://api.openai.com/v1/chat/completions"

    /**
     * Send a chat-completion request and return the assistant's reply text.
     *
     * @param systemPrompt  The system message setting context.
     * @param userPrompt    The user message with the actual request.
     * @return The assistant response content, or an error description.
     */
    fun complete(systemPrompt: String, userPrompt: String): Result<String> = runCatching {
        val apiKey = MyBundle.message("settings.openai.apiKey").trim()
        require(apiKey.isNotEmpty()) { "OpenAI API key is not configured." }

        val requestBody = buildJsonBody(systemPrompt, userPrompt)

        val response = HttpRequests.post(baseUrl, "application/json")
            .tuner { connection ->
                connection.setRequestProperty("Authorization", "Bearer $apiKey")
            }
            .connect { request ->
                request.connection.doOutput = true
                OutputStreamWriter(request.connection.outputStream, StandardCharsets.UTF_8).use { writer ->
                    writer.write(requestBody)
                    writer.flush()
                }
                request.readString()
            }

        extractContent(response)
    }

    // ---- JSON helpers (hand-rolled to avoid adding a Gson/Jackson dep) ----

    @VisibleForTesting
    internal fun buildJsonBody(systemPrompt: String, userPrompt: String): String {
        return """
        {
          "model": "${escapeJson(model)}",
          "temperature": 0.3,
          "messages": [
            {"role": "system", "content": "${escapeJson(systemPrompt)}"},
            {"role": "user",   "content": "${escapeJson(userPrompt)}"}
          ]
        }
        """.trimIndent()
    }

    @VisibleForTesting
    internal fun extractContent(rawJson: String): String {
        // Minimal extraction: find "content":" ... " in the first choice.
        // We look for the pattern in the "choices" array.
        val marker = "\"content\""
        val idx = rawJson.indexOf(marker)
        if (idx == -1) {
            log.warn("No 'content' field found in OpenAI response: ${rawJson.take(300)}")
            error("Unexpected API response format.")
        }

        // Walk forward past `"content" : "` allowing whitespace and colon.
        var pos = idx + marker.length
        while (pos < rawJson.length && rawJson[pos] in listOf(' ', ':', '\t', '\n', '\r')) pos++
        if (pos >= rawJson.length || rawJson[pos] != '"') {
            error("Unexpected API response format.")
        }
        pos++ // skip opening quote

        val sb = StringBuilder()
        while (pos < rawJson.length) {
            val ch = rawJson[pos]
            if (ch == '\\' && pos + 1 < rawJson.length) {
                val next = rawJson[pos + 1]
                when (next) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    '/' -> sb.append('/')
                    else -> { sb.append('\\'); sb.append(next) }
                }
                pos += 2
            } else if (ch == '"') {
                break
            } else {
                sb.append(ch)
                pos++
            }
        }
        return sb.toString()
    }

    private fun escapeJson(value: String): String =
        value.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
}
