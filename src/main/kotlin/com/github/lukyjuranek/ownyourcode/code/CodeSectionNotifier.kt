package com.github.lukyjuranek.ownyourcode.code

import com.intellij.util.messages.Topic

fun interface CodeSectionNotifier {
    /** Full list of blocks currently shown (newest last, or empty after clear). */
    fun onBlocksChanged(blocks: List<CodeSectionEvent>)

    companion object {
        @JvmField
        val TOPIC: Topic<CodeSectionNotifier> =
            Topic.create("Own Your Code: edited blocks", CodeSectionNotifier::class.java)
    }
}
