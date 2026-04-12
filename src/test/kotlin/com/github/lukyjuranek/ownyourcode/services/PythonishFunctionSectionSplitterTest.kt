package com.github.lukyjuranek.ownyourcode.services

import com.intellij.openapi.editor.EditorFactory
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class PythonishFunctionSectionSplitterTest : BasePlatformTestCase() {

    private fun doc(text: String) = EditorFactory.getInstance().createDocument(text.trimIndent())

    private fun splitAll(text: String): List<Pair<Int, Int>> {
        val d = doc(text)
        val lastLine = d.lineCount - 1
        return PythonishFunctionSectionSplitter.split(d, 0, lastLine)
    }

    fun testSingleDef_oneSegment() {
        val text = """
            def foo():
                pass
        """.trimIndent()
        assertEquals(listOf(0 to 1), splitAll(text))
    }

    fun testTwoDefs_twoSegments() {
        val text = """
            def a():
                pass
            def b():
                pass
        """.trimIndent()
        assertEquals(listOf(0 to 1, 2 to 3), splitAll(text))
    }

    fun testPrefixImportsAndTwoDefs_threeSegments() {
        val text = """
            import x

            def a():
                pass

            def b():
                pass
        """.trimIndent()
        val segs = splitAll(text)
        assertEquals(3, segs.size)
        assertEquals(0 to 1, segs[0])
        assertEquals(2 to 4, segs[1])
        assertEquals(5 to 6, segs[2])
    }

    fun testNestedInnerDef_notSplitFromOuter() {
        val text = """
            def outer():
                def inner():
                    pass
                x = 1
        """.trimIndent()
        assertEquals(listOf(0 to 3), splitAll(text))
    }

    fun testAsyncDefAndClass_splitAsUnits() {
        val text = """
            async def fetch():
                return 1

            class Box:
                v = 1
        """.trimIndent()
        assertEquals(listOf(0 to 2, 3 to 4), splitAll(text))
    }

    fun testNoHeaders_singleFullRange() {
        val text = """
            import os
            x = 1
        """.trimIndent()
        assertEquals(listOf(0 to 1), splitAll(text))
    }

    fun testSubsetRange_onlyOverlappingLines() {
        val d = doc(
            """
            def a():
                pass
            def b():
                pass
            """.trimIndent(),
        )
        /* Only lines for def b (0-based 2-3) */
        assertEquals(listOf(2 to 3), PythonishFunctionSectionSplitter.split(d, 2, 3))
    }
}
