package com.studyontv.tv

import com.studyontv.tv.LearningEngine.Companion.collapseCjkSpaces
import com.studyontv.tv.LearningEngine.Companion.matchesTextAnswer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ST-606：语音输入 / 简答填空题判分排除标点符号回归测试。
 */
class TextAnswerMatchTest {

    @Test
    fun matchesChineseVoiceInputWithPunctuation() {
        assertTrue(matchesTextAnswer("床前明月光。", "床前明月光"))
        assertTrue(matchesTextAnswer("床前，明月光！", "床前明月光"))
        assertTrue(matchesTextAnswer("床前明月光", "床前，明月光。"))
        assertTrue(matchesTextAnswer("“春眠不觉晓”！", "春眠不觉晓"))
        assertFalse(matchesTextAnswer("床前明月光。", "疑是地上霜"))
    }

    @Test
    fun matchesEnglishVoiceInputWithPunctuationAndCase() {
        assertTrue(matchesTextAnswer("Apple.", "apple"))
        assertTrue(matchesTextAnswer("Hello, world!", "hello world"))
        assertTrue(matchesTextAnswer("Don't!", "don't"))
        assertFalse(matchesTextAnswer("Hello world.", "hello earth"))
    }

    @Test
    fun preservesMathSemanticsWhileStrippingTrailingPunctuation() {
        assertTrue(matchesTextAnswer("3.14。", "3.14"))
        assertTrue(matchesTextAnswer("3.14.", "3.14"))
        assertFalse(matchesTextAnswer("3.14", "314"))

        assertTrue(matchesTextAnswer("-5。", "-5"))
        assertFalse(matchesTextAnswer("-5", "5"))

        assertTrue(matchesTextAnswer("1/2。", "1/2"))
        assertFalse(matchesTextAnswer("1/2", "12"))

        assertTrue(matchesTextAnswer("50%。", "50%"))
        assertFalse(matchesTextAnswer("50%", "50"))
    }

    @Test
    fun matchesJuniorHighMathSymbolsAndPreservesSemantics() {
        // 幂次与上标等价，且绝不把 x² 误判为 x2
        assertTrue(matchesTextAnswer("x²+1", "x^2 + 1"))
        assertTrue(matchesTextAnswer("x³ - 2x", "x^3-2x"))
        assertTrue(matchesTextAnswer("x⁻¹", "x^-1"))
        assertFalse(matchesTextAnswer("x²", "x2"))
        assertFalse(matchesTextAnswer("10³", "103"))

        // 根式括号：单原子 √(2) 等价 √2，但复合式 √(x+1) 必须与 √x+1 区分
        assertTrue(matchesTextAnswer("√(2)", "√2"))
        assertTrue(matchesTextAnswer("2√(3)", "2 √3"))
        assertTrue(matchesTextAnswer("∛(27)", "∛27"))
        assertTrue(matchesTextAnswer("√(x + 1) = 3", "√(x+1)=3"))
        assertFalse(matchesTextAnswer("√(x+1)", "√x+1"))

        // 分数、方程、不等式、乘除与几何度分秒
        assertTrue(matchesTextAnswer("½", "1/2"))
        assertTrue(matchesTextAnswer("x = 8", "x=8"))
        assertTrue(matchesTextAnswer("a≤b", "a <= b"))
        assertTrue(matchesTextAnswer("a≥b", "a>=b"))
        assertTrue(matchesTextAnswer("a≠0", "a != 0"))
        assertTrue(matchesTextAnswer("2×3", "2*3"))
        assertTrue(matchesTextAnswer("6÷2", "6/2"))
        assertTrue(matchesTextAnswer("∠ABC = 60°", "∠abc=60°"))
        assertTrue(matchesTextAnswer("30°15′", "30° 15'"))
        assertTrue(matchesTextAnswer("±√(5)", "±√5"))
        assertFalse(matchesTextAnswer("30°15′", "30°15"))
        assertFalse(matchesTextAnswer("hello world", "helloworld"))
    }

    @Test
    fun handlesEmptyAndPurePunctuationSafely() {
        assertFalse(matchesTextAnswer("", "答案"))
        assertFalse(matchesTextAnswer("。。。", "答案"))
        assertFalse(matchesTextAnswer("。。。", ""))
        // 若题目答案本身就是纯标点，精确匹配兜底仍能通过
        assertTrue(matchesTextAnswer("？", "?"))
    }

    @Test
    fun collapseCjkSpacesRemovesSpacesOnlyBetweenCjkCharacters() {
        // ST-608：纯字符区间实现，替代 OpenJDK 专属 \p{IsHan} 正则
        assertEquals("", collapseCjkSpaces(""))
        assertEquals("床前明月光", collapseCjkSpaces("床前 明月光"))
        assertEquals("床前明月光", collapseCjkSpaces("床前   \t 明月光"))
        assertEquals("hello world", collapseCjkSpaces("hello world"))
        assertEquals("中文 English 混合 123", collapseCjkSpaces("中 文 English 混 合 123"))
        // CJK Extension A (\u3400..\u4DBF) 与兼容汉字 (\uF900..\uFAFF)
        assertEquals("\u3400\u4E00", collapseCjkSpaces("\u3400 \u4E00"))
        assertEquals("\uF900\u4E2D", collapseCjkSpaces("\uF900   \u4E2D"))
    }
}
