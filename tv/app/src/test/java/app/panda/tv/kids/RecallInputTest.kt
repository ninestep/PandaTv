package app.panda.tv.kids

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecallInputTest {
    @Test fun preservesOrderAndRepeatedLettersUntilDeadline() {
        val answer = RecallInput(4, 1000)
        answer.delete(0)
        answer.choose("3", "g", 1)
        answer.choose("1", "o", 2)
        answer.choose("1", "o", 3)
        answer.choose("0", "x", 4)
        assertTrue(answer.complete)
        answer.delete(5)
        assertFalse(answer.complete)
        answer.choose("2", "d", 999)
        assertTrue(answer.complete)
        answer.choose("0", "x", 999)
        answer.delete(1000)
        assertEquals(listOf("3", "1", "1", "2"), answer.ids())
        assertEquals("g o o d morning", answer.fill("___ morning"))
    }

    @Test fun incompletePoemKeepsPunctuationAndRejectsLateInput() {
        val answer = RecallInput(5, 50)
        answer.choose("0", "粒", 49)
        answer.choose("0", "粒", 50)
        assertFalse(answer.complete)
        assertEquals("谁知盘中餐，粒 ＿ ＿ ＿ ＿。", answer.fill("谁知盘中餐，___。"))
        assertEquals(listOf("0"), answer.ids())
    }
}
