package com.github.lukyjuranek.ownyourcode.services

import com.github.lukyjuranek.ownyourcode.settings.OpenAiCredentials
import com.github.lukyjuranek.ownyourcode.settings.OpenAiSettings
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

object OpenAiDescriptionService {

    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(30))
        .build()

    fun describe(filePath: String, snippetText: String): Result<String> {
        val apiKey = OpenAiCredentials.getApiKey()
            ?: return Result.failure(IllegalStateException("missing_api_key"))

        val settings = OpenAiSettings.getInstance()
        val model = (settings.state.model ?: "").trim().ifEmpty { "gpt-4o-mini" }
        val base = (settings.state.baseUrl ?: "").trim().trimEnd('/').ifEmpty { "https://api.openai.com/v1" }
        val uri = try {
            URI.create("$base/chat/completions")
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("invalid_base_url", e))
        }

        val snippetForPrompt = if (snippetText.length > OpenAiSnippetLimits.MAX_SNIPPET_CHARS) {
            snippetText.take(OpenAiSnippetLimits.MAX_SNIPPET_CHARS) + "\n\n[truncated]"
        } else {
            snippetText
        }

        val messages = JSONArray().apply {
            put(
                JSONObject().put("role", "system").put(
                    "content",
                    "Audience: experienced developers. Answer in one or two sentences only—never more than two sentences. Cover behavior, side effects, and non-obvious details only. " +
                        "Be direct and dense—no filler, no setup, no restating the code. " +
                        "Do not begin with phrases like \"The code\", \"This snippet\", \"Here\", or \"This function\"; start with the substance (e.g. what it computes, enforces, or calls). " +
                        "Whenever you name a function, method, class, or other identifier from the snippet, wrap it in ASCII backticks (e.g. `add`, `UserService`).",
                ),
            )
            put(
                JSONObject().put("role", "user").put(
                    "content",
                    "File path: $filePath\n\nCode:\n```\n$snippetForPrompt\n```",
                ),
            )
        }

        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)

        val request = try {
            HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(120))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer $apiKey")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build()
        } catch (e: Exception) {
            return Result.failure(e)
        }

        val response = try {
            httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (e: Exception) {
            return Result.failure(e)
        }

        val status = response.statusCode()
        val responseBody = response.body()
        if (status !in 200..299) {
            return parseErrorBody(responseBody) ?: Result.failure(
                IllegalStateException("http_$status"),
            )
        }

        return parseSuccessBody(responseBody)
    }

    private fun parseErrorBody(body: String): Result<String>? {
        return try {
            val json = JSONObject(body)
            if (json.has("error")) {
                val err = json.optJSONObject("error")
                val msg = err?.optString("message")?.trim().orEmpty().ifEmpty { body }
                Result.failure(IllegalStateException(msg))
            } else {
                null
            }
        } catch (_: Exception) {
            Result.failure(IllegalStateException(body.take(500)))
        }
    }

    private fun parseSuccessBody(body: String): Result<String> {
        return try {
            val json = JSONObject(body)
            if (json.has("error")) {
                return parseErrorBody(body) ?: Result.failure(IllegalStateException(body.take(500)))
            }
            val choices = json.optJSONArray("choices") ?: return Result.failure(
                IllegalStateException("no_choices"),
            )
            val first = choices.optJSONObject(0) ?: return Result.failure(
                IllegalStateException("empty_choices"),
            )
            val message = first.optJSONObject("message") ?: return Result.failure(
                IllegalStateException("no_message"),
            )
            val content = message.optString("content").trim()
            if (content.isEmpty()) {
                Result.failure(IllegalStateException("empty_content"))
            } else {
                Result.success(content)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
