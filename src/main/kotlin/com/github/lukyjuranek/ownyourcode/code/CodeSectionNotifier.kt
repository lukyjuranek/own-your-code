package com.github.lukyjuranek.ownyourcode.code

import com.intellij.util.messages.Topic

fun interface CodeSectionNotifier {
    /** Full list of blocks shown until Hide (newest last, or empty after hide). */
    fun onBlocksChanged(blocks: List<CodeSectionEvent>)

    companion object {
        @JvmField
        val TOPIC: Topic<CodeSectionNotifier> =
            Topic.create("Own Your Code: edited blocks", CodeSectionNotifier::class.java)
    }
}
