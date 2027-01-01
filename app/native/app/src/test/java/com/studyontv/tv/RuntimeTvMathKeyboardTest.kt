package com.studyontv.tv

import com.studyontv.runtime.RuntimeTvMathKeyboard
import com.studyontv.runtime.RuntimeTvMathKeyboard.EditState
import com.studyontv.runtime.RuntimeTvMathKeyboard.KeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #256 单元测试：TV 端初中数学专用符号键盘的题干识别、括号光标自动定位、退格与方向键移位。
 */
class RuntimeTvMathKeyboardTest {

    @Test
    fun detectsMathPromptsWithoutMisclassifyingLanguageQuestions() {
        assertTrue(RuntimeTvMathKeyboard.looksLikeMathPrompt("已知 √(x+1) = 3，求 x 的值。"))
        assertTrue(RuntimeTvMathKeyboard.looksLikeMathPrompt("若 x² - 4 = 0，则 x = ____"))
        assertTrue(RuntimeTvMathKeyboard.looksLikeMathPrompt("在△ABC中，∠A=60°，求∠B的度数"))
        assertTrue(RuntimeTvMathKeyboard.looksLikeMathPrompt("写出答案", subject = "初中数学"))
        assertTrue(RuntimeTvMathKeyboard.looksLikeMathPrompt("计算 \\frac{1}{2} + \\frac{1}{3}"))

        assertFalse(RuntimeTvMathKeyboard.looksLikeMathPrompt("床前明月光，下一句是什么？", subject = "语文"))
        assertFalse(RuntimeTvMathKeyboard.looksLikeMathPrompt("Translate 'apple' into Chinese.", subject = "英语"))
        assertFalse(RuntimeTvMathKeyboard.looksLikeMathPrompt(""))
    }

    @Test
    fun supportsRadicalBracketInsertionCursorMoveAndBackspace() {
        var state = EditState("", 0, 0)
        // 输入 √() 自动把光标落在括号内
        state = RuntimeTvMathKeyboard.applyInsert(state, KeySpec("√()", "√()", -1))
        assertEquals("√()", state.text)
        assertEquals(2, state.selectionStart)

        // 在括号内连续输入 x+1
        state = RuntimeTvMathKeyboard.applyInsert(state, KeySpec("x"))
        state = RuntimeTvMathKeyboard.applyInsert(state, KeySpec("+"))
        state = RuntimeTvMathKeyboard.applyInsert(state, KeySpec("1"))
        assertEquals("√(x+1)", state.text)
        assertEquals(5, state.selectionStart)

        // 按 → 移出右括号，再输入 =3
        state = RuntimeTvMathKeyboard.applyMoveCursor(state, 1)
        assertEquals(6, state.selectionStart)
        state = RuntimeTvMathKeyboard.applyInsert(state, KeySpec("="))
        state = RuntimeTvMathKeyboard.applyInsert(state, KeySpec("3"))
        assertEquals("√(x+1)=3", state.text)
        assertEquals(8, state.selectionStart)

        // 退格删除 3，再左移并替换选区
        state = RuntimeTvMathKeyboard.applyBackspace(state)
        assertEquals("√(x+1)=", state.text)
        assertEquals(7, state.selectionStart)

        val replaced = RuntimeTvMathKeyboard.applyInsert(EditState("x=12", 2, 4), KeySpec("8"))
        assertEquals("x=8", replaced.text)
        assertEquals(3, replaced.selectionStart)
    }

    @Test
    fun coversAllJuniorHighMathTabsAndCoreSymbols() {
        assertEquals(listOf("常用", "根式", "分数", "幂次", "几何", "更多"), RuntimeTvMathKeyboard.TABS.map { it.title })
        val commonInserts = RuntimeTvMathKeyboard.TABS.first().rows.flatten().map { it.insert }.toSet()
        assertTrue("common tab must include comma for multi-root answers", "," in commonInserts)
        val allInserts = RuntimeTvMathKeyboard.TABS.flatMap { tab ->
            assertEquals(2, tab.rows.size)
            tab.rows.flatten().map { it.insert }
        }.toSet()
        for (required in listOf("√()", "∛()", "∜()", "²", "³", "ⁿ", "1/2", "1/3", "°", "∠", "π", "≤", "≥", "≠", "±", "×", "÷")) {
            assertTrue("missing math key: $required", required in allInserts)
        }
    }
}
