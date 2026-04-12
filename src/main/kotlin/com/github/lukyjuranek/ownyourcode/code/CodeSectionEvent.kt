package com.github.lukyjuranek.ownyourcode.code

/**
 * One captured block: [startLine]–[endLine] is the shown snippet (often a whole function after splitting).
 * [editedStartLine]–[editedEndLine] is the subset that was actually modified (1-based, inclusive).
 */
data class CodeSectionEvent(
    val filePath: String,
    val startLine: Int,
    val endLine: Int,
    val snippet: String,
    val editedStartLine: Int,
    val editedEndLine: Int,
)
