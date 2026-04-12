package com.github.lukyjuranek.ownyourcode.services

import com.intellij.openapi.components.Service
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

@Serializable
data class SuggestedCommit(
    val message: String,
    val isReady: Boolean = true,
    val files: List<String>,
    val title: String = " ",
    val reasoning: String = " "

)

@Service(Service.Level.PROJECT)
class AiCommitAnalyzerService {

    private val json = Json { ignoreUnknownKeys = true }
    private val httpClient = HttpClient.newBuilder().build()

    fun analyzeChanges(diffs: String): List<SuggestedCommit> {
        val apiKey = System.getenv("OPENAI_API_KEY")
        if (apiKey.isNullOrEmpty()) {
            return listOf(SuggestedCommit("Error: OPENAI_API_KEY not found", false, emptyList()))
        }

        return try {
            callOpenAiApi(diffs, apiKey)
        } catch (e: Exception) {
            listOf(SuggestedCommit("Error: ${e.message}", false, emptyList()))
        }
    }

    private fun callOpenAiApi(diffs: String, apiKey: String): List<SuggestedCommit> {
        val prompt = """
            Analyze these code diffs and suggest logical atomic commits.
            Group the files into cohesive units and provide a short, descriptive commit message for each group.

            CRITICAL: Identify incomplete changes.
            If a change looks like a partial refactor, a debug print, or unfinished logic, set "isReady" to false.

            RULES:
            1. You MUST return a JSON object with a "suggestions" key containing an array of objects.
            2. Each object in the array MUST have: "message" (string), "isReady" (boolean), "files" (array of strings), "title" (string) and "reasoning" (string).
            3. "title" has to follow the conventional commits format e.g feat: allow provided config object to extend other configs
           
            
            Example Format:
            {
              "suggestions": [
                { "message": "Refactor auth logic", "isReady": true, "files": ["auth.py"], "title": "refactor(auth): consolidate login logic","reasoning": "Consolidates duplicated auth logic into a single reusable function." },
                { "message": "Work in progress: incomplete API", "isReady": false, "files": ["api.py"], "title": "wip(api): incomplete endpoint", "reasoning": "API endpoint is missing error handling and returns null in all cases." }
              ]
            }

            DIFFS TO ANALYZE:
            $diffs
        """.trimIndent()

        val requestBody = """
            {
                "model": "gpt-4o",
                "messages": [
                    {"role": "system", "content": "You are a senior developer. You only output valid JSON in the requested format. Never include markdown blocks."},
                    {"role": "user", "content": ${Json.encodeToString(prompt)}}
                ],
                "response_format": { "type": "json_object" }
            }
        """.trimIndent()

        val request = HttpRequest.newBuilder()
            .uri(URI.create("https://api.openai.com/v1/chat/completions"))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $apiKey")
            .POST(HttpRequest.BodyPublishers.ofString(requestBody))
            .build()

        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())

        if (response.statusCode() != 200) {
            throw Exception("OpenAI API error: ${response.body()}")
        }

        val root = json.parseToJsonElement(response.body())
        val content = root.asObject()["choices"]?.asArray()?.get(0)?.asObject()?.get("message")?.asObject()?.get("content")?.asString()
            ?: throw Exception("Invalid response structure from OpenAI")

        val contentElement = json.parseToJsonElement(content)

        // Find the "suggestions" array or any array that contains objects
        val jsonArray = if (contentElement is JsonObject) {
            contentElement["suggestions"] as? JsonArray
                ?: contentElement.values.firstOrNull { it is JsonArray } as? JsonArray
        } else if (contentElement is JsonArray) {
            contentElement
        } else null

        if (jsonArray == null) {
            throw Exception("AI response did not contain a valid 'suggestions' array. Raw response: $content")
        }

        // Filter out any elements that aren't objects to prevent "Expected JsonObject" errors
        val validObjects = JsonArray(jsonArray.filterIsInstance<JsonObject>())

        return json.decodeFromJsonElement<List<SuggestedCommit>>(validObjects)
    }

    private fun JsonElement.asObject() = this as JsonObject
    private fun JsonElement.asArray() = this as JsonArray
    private fun JsonElement.asString() = (this as JsonPrimitive).content
}
