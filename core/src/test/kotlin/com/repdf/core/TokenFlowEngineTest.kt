package com.repdf.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TokenFlowEngineTest {

    private fun token(text: String, width: Float, canBreak: Boolean = true, space: Boolean = false) =
        FlowToken(text, width, isSpace = space, canBreakBefore = canBreak)

    @Test
    fun `greedy wrap breaks at token boundary`() {
        val tokens = listOf(
            token("A", 40f), token("B", 40f), token("C", 40f),
        )
        val result = TokenFlowEngine.layout(tokens, maxWidthPx = 100f, lineHeightPx = 30f)
        assertEquals(2, result.lines.size)
        assertEquals(listOf(0, 1), result.lines[0].tokenIndices)
        assertEquals(listOf(2), result.lines[1].tokenIndices)
        assertEquals(60f, result.heightPx, 0.01f)
    }

    @Test
    fun `first line indent reduces first line capacity`() {
        val tokens = (1..9).map { token("字", 20f) }
        val result = TokenFlowEngine.layout(tokens, maxWidthPx = 100f, lineHeightPx = 30f, firstLineIndentPx = 20f)
        assertEquals(4, result.lines[0].tokenIndices.size)
        assertEquals(5, result.lines[1].tokenIndices.size)
    }

    @Test
    fun `closing punctuation never starts a line`() {
        val tokens = listOf(token("你", 50f), token("好", 50f), token("，", 50f), token("世", 50f))
        val result = TokenFlowEngine.layout(tokens, maxWidthPx = 110f, lineHeightPx = 30f)
        assertEquals(listOf(0, 1, 2), result.lines[0].tokenIndices)
        assertEquals(listOf(3), result.lines[1].tokenIndices)
    }

    @Test
    fun `non-breakable latin tokens stay on same line`() {
        val tokens = listOf(token("ab", 60f), token("cd", 60f, canBreak = false))
        val result = TokenFlowEngine.layout(tokens, maxWidthPx = 100f, lineHeightPx = 30f)
        assertEquals(1, result.lines.size)
        assertEquals(listOf(0, 1), result.lines[0].tokenIndices)
    }

    @Test
    fun `centered alignment centers each line`() {
        val tokens = listOf(token("A", 40f), token("B", 40f))
        val result = TokenFlowEngine.layout(tokens, maxWidthPx = 200f, lineHeightPx = 30f, alignment = TextAlignment.CENTER)
        assertEquals(1, result.lines.size)
        assertEquals(60f, result.lines[0].startX, 0.01f)
        assertEquals(140f, result.lines[0].endX, 0.01f)
    }
}
