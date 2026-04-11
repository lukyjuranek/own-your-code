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

data class SnippetQuiz(
    val question: String,
    val answers: List<String>,
    val correctIndex: Int,
)

object OpenAiQuizService {

    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(30))
        .build()

    fun generate(filePath: String, snippetText: String): Result<SnippetQuiz> {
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
                    """
                    You write one multiple-choice question for an experienced developer who already sees the code.
                    Test concrete understanding: behavior, data flow, edge cases, types, or control flow. Keep the question and every answer option short; no tutorial tone or obvious setup.
                    Do not start the question with "The code", "This snippet", "Here", or similar—ask the thing directly.
                    Return ONLY a JSON object with keys: question (string), answers (array of exactly 3 distinct strings), correctIndex (integer 0, 1, or 2 — index of the correct answer in answers).
                    No markdown, no code fences, no extra keys, no explanation outside JSON.
                    """.trimIndent().replace("\n", " "),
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
            .put("response_format", JSONObject().put("type", "json_object"))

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

        val contentResult = extractMessageContent(responseBody)
        if (contentResult.isFailure) {
            return Result.failure(
                contentResult.exceptionOrNull() ?: IllegalStateException("empty_content"),
            )
        }
        val content = contentResult.getOrThrow()
        return parseQuizJson(content)
    }

    private fun parseErrorBody(body: String): Result<SnippetQuiz>? {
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

    private fun extractMessageContent(responseBody: String): Result<String> {
        return try {
            val json = JSONObject(responseBody)
            if (json.has("error")) {
                val err = json.optJSONObject("error")
                val msg = err?.optString("message")?.trim().orEmpty().ifEmpty { responseBody.take(500) }
                return Result.failure(IllegalStateException(msg))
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

    private fun parseQuizJson(raw: String): Result<SnippetQuiz> {
        return try {
            val json = JSONObject(stripJsonFences(raw))
            val question = json.optString("question").trim()
            if (question.isEmpty()) {
                return Result.failure(IllegalStateException("empty_question"))
            }
            val answersArray = json.optJSONArray("answers") ?: return Result.failure(
                IllegalStateException("no_answers"),
            )
            if (answersArray.length() != 3) {
                return Result.failure(IllegalStateException("answers_must_be_three"))
            }
            val answers = mutableListOf<String>()
            for (i in 0 until 3) {
                val a = answersArray.optString(i).trim()
                if (a.isEmpty()) {
                    return Result.failure(IllegalStateException("empty_answer"))
                }
                answers.add(a)
            }
            if (answers.distinct().size != 3) {
                return Result.failure(IllegalStateException("answers_not_distinct"))
            }
            val correctIndex = json.optInt("correctIndex", -1)
            if (correctIndex !in 0..2) {
                return Result.failure(IllegalStateException("invalid_correct_index"))
            }
            Result.success(SnippetQuiz(question, answers, correctIndex))
        } catch (e: Exception) {
            Result.failure(IllegalStateException("invalid_quiz_json: ${e.message}"))
        }
    }

    private fun stripJsonFences(content: String): String {
        var s = content.trim()
        if (!s.startsWith("```")) return s
        s = s.removePrefix("```").trim()
        if (s.startsWith("json")) {
            s = s.removePrefix("json").trim()
        }
        val fence = s.lastIndexOf("```")
        if (fence >= 0) {
            s = s.substring(0, fence).trim()
        }
        return s
    }
}
