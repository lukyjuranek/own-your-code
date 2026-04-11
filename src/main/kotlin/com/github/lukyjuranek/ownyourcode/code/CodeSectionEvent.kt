package com.github.lukyjuranek.ownyourcode.code

/** One captured block: full lines that were edited (1-based line numbers, inclusive). */
data class CodeSectionEvent(
    val filePath: String,
    val startLine: Int,
    val endLine: Int,
    val snippet: String,
)
