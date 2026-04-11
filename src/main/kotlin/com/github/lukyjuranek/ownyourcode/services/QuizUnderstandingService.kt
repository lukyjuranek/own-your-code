package com.github.lukyjuranek.ownyourcode.services

import com.github.lukyjuranek.ownyourcode.MyBundle
import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import kotlin.math.roundToInt

@Service(Service.Level.PROJECT)
@State(name = "OwnYourCodeQuizStats", storages = [Storage("ownyourcode-quiz-stats.xml")])
class QuizUnderstandingService(@Suppress("UNUSED_PARAMETER") project: Project) :
    SimplePersistentStateComponent<QuizUnderstandingService.State>(State()) {

    class State : BaseState() {
        var correctAnswers by property(0)
        var wrongAnswers by property(0)
    }

    fun recordCorrect() {
        state.correctAnswers = (state.correctAnswers ?: 0) + 1
    }

    fun recordWrong() {
        state.wrongAnswers = (state.wrongAnswers ?: 0) + 1
    }

    /** Graded attempts (each Accept submit counts once). */
    fun answeredCount(): Int = (state.correctAnswers ?: 0) + (state.wrongAnswers ?: 0)

    /**
     * Understanding score among attempts: correct / (correct + wrong), as 0–100.
     * Null if there are no attempts yet.
     */
    fun understandingPercent(): Int? {
        val c = state.correctAnswers ?: 0
        val w = state.wrongAnswers ?: 0
        val total = c + w
        if (total == 0) return null
        return ((100.0 * c) / total).roundToInt().coerceIn(0, 100)
    }

    /**
     * [openEdits] = current number of snippet blocks still listed (unanswered challenges still visible).
     */
    fun formatHeaderLine(openEdits: Int): String {
        val pct = understandingPercent() ?: return MyBundle.message("understandingStatsNone", openEdits)
        val answered = answeredCount()
        return MyBundle.message("understandingStatsLine", pct, answered, openEdits)
    }

    companion object {
        fun getInstance(project: Project): QuizUnderstandingService = project.service()
    }
}
