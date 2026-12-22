package com.repdf.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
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
        // "好，" cannot fit after "你" and the comma may not start a line,
        // so "好" is pushed to the next line with the comma instead of the
        // line being allowed to paint past the right edge.
        assertEquals(listOf(listOf(0), listOf(1, 2), listOf(3)), result.lines.map { it.tokenIndices })
        assertTrue(result.lines.all { it.endX <= 110f + 0.01f })
    }

    @Test
    fun `closing punctuation stays on the line when it fits`() {
        val tokens = listOf(token("你", 40f), token("好", 40f), token("，", 20f), token("世", 40f))
        val result = TokenFlowEngine.layout(tokens, maxWidthPx = 100f, lineHeightPx = 30f)
        assertEquals(listOf(listOf(0, 1, 2), listOf(3)), result.lines.map { it.tokenIndices })
        assertTrue(result.lines.all { it.endX <= 100f + 0.01f })
    }

    @Test
    fun `non-breakable latin tokens stay together when they can fit a line`() {
        val tokens = listOf(token("ab", 40f), token("cd", 40f, canBreak = false))
        val result = TokenFlowEngine.layout(tokens, maxWidthPx = 100f, lineHeightPx = 30f)
        assertEquals(1, result.lines.size)
        assertEquals(listOf(0, 1), result.lines[0].tokenIndices)
    }

    @Test
    fun `unbreakable run wraps instead of overflowing`() {
        val tokens = listOf(token("ab", 60f), token("cd", 60f, canBreak = false))
        val result = TokenFlowEngine.layout(tokens, maxWidthPx = 100f, lineHeightPx = 30f)
        assertEquals(listOf(listOf(0), listOf(1)), result.lines.map { it.tokenIndices })
        assertTrue(result.lines.all { it.endX <= 100f + 0.01f })
    }

    @Test
    fun `wide first-line indent is reduced for a wide token`() {
        val tokens = listOf(token("宽", 115f), token("字", 20f))
        val result = TokenFlowEngine.layout(
            tokens, maxWidthPx = 120f, lineHeightPx = 30f, firstLineIndentPx = 40f,
        )
        assertTrue(result.lines.all { it.endX <= 120f + 0.01f })
        assertEquals(listOf(listOf(0), listOf(1)), result.lines.map { it.tokenIndices })
    }

    @Test
    fun `spaces disappear at a wrap point`() {
        val tokens = listOf(
            token("A", 60f), token(" ", 20f, canBreak = false, space = true),
            token("B", 60f), token(" ", 20f, canBreak = false, space = true), token("C", 40f),
        )
        val result = TokenFlowEngine.layout(tokens, maxWidthPx = 100f, lineHeightPx = 30f)
        assertEquals(listOf(listOf(0), listOf(2), listOf(4)), result.lines.map { it.tokenIndices })
        assertEquals(0f, result.lines[1].startX, 0.01f)
        assertTrue(result.lines.all { it.endX <= 100f + 0.01f })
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
