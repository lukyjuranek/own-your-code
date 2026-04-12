package com.github.lukyjuranek.ownyourcode.services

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

    /** Snippets cleared with a correct answer (wrong attempts do not increase this). */
    fun answeredCount(): Int = state.correctAnswers ?: 0

    /**
     * Share of questions answered correctly: [answeredCount] / ([answeredCount] + [openEdits]).
     * Each listed snippet is one open question until you answer correctly; wrong submits stay on the same question.
     * Null when there is nothing to count (no correct completions and no open edits).
     */
    fun answeredOutOfAllPercent(openEdits: Int): Int? {
        val answered = answeredCount()
        val total = answered + openEdits
        if (total == 0) return null
        return ((100.0 * answered) / total).roundToInt().coerceIn(0, 100)
    }

    companion object {
        fun getInstance(project: Project): QuizUnderstandingService = project.service()
    }
}
