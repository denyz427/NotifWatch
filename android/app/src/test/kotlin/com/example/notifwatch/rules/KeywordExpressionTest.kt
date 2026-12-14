package com.example.notifwatch.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeywordExpressionTest {

    private fun matches(expression: String, text: String, wholeWord: Boolean = false) =
        KeywordExpression.compile(expression, wholeWord).matches(text.lowercase())

    @Test
    fun operators_followProgrammingPrecedence() {
        assertTrue(matches("a || b", "only b here"))
        assertFalse(matches("a && b", "only a here"))
        assertTrue(matches("a && b", "a and b"))
        // && binds tighter than ||: "a || b && c" is "a || (b && c)".
        assertTrue(matches("a || b && c", "just a"))
        assertFalse(matches("a || b && c", "just b"))
        assertFalse(matches("(a || b) && c", "just a"))
        assertTrue(matches("(a || b) && c", "b and c"))
    }

    @Test
    fun not_excludesAndBindsTightest() {
        assertTrue(matches("a && !b", "a only"))
        assertFalse(matches("a && !b", "a with b"))
        assertTrue(matches("(gold || silver) && !demo", "SILVER up"))
        assertFalse(matches("(gold || silver) && !demo", "Demo GOLD"))
        assertTrue(matches("!!a", "a"))
    }

    @Test
    fun commaMeansOr_forVersion1WordLists() {
        assertTrue(matches("gold, silver, copper", "COPPER RALLY"))
        assertFalse(matches("gold, silver", "copper"))
    }

    @Test
    fun phrasesWithSpaces_areOneKeyword() {
        assertTrue(matches("price limit && upper", "Price Limit Upper at 248"))
        assertFalse(matches("price limit", "price something limit"))
    }

    @Test
    fun wholeWord_respectsWordBoundariesAlsoForNonAsciiLetters() {
        assertTrue(matches("gold", "buy golden", wholeWord = false))
        assertFalse(matches("gold", "buy golden", wholeWord = true))
        assertTrue(matches("gold", "buy gold.", wholeWord = true))
        // "é" is a letter, so "caf" is not a whole word inside "café"; "café" itself is.
        assertTrue(matches("caf", "un café noir", wholeWord = false))
        assertFalse(matches("caf", "un café noir", wholeWord = true))
        assertTrue(matches("café", "un café noir", wholeWord = true))
        // Terms that start or end with a symbol still match as whole words (\b would fail here).
        assertTrue(matches("+2.4%", "up +2.4% today", wholeWord = true))
    }

    @Test
    fun brokenExpressions_neverCrashAndNeverMatchEverything() {
        for (broken in listOf("", "!", "&&", "||", "(", ")", "((a", "a &&", "! ()", "()",
            "!(gold && )", "!(a ||)", "!(,)", "!(a && (b ||))", "x || !(b &&)", "!(a (b))", "!(a !b)")) {
            val node = KeywordExpression.compile(broken, wholeWord = false)
            // "zzz" shares no letter with the keyword "a" used above.
            assertFalse("'$broken' matched unrelated text", node.matches("zzz 123"))
        }
        assertTrue(matches("(a || b", "b"))
        // A broken negation at the end drops out on its own; the rest of the expression still works.
        assertTrue(matches("a || !(b &&)", "a"))
        assertTrue(matches("a && !b", "a"))
    }

    @Test
    fun findProblem_explainsMistakes() {
        assertNull(KeywordExpression.findProblem("(a || b) && !c"))
        assertNull(KeywordExpression.findProblem(""))
        assertEquals(KeywordExpression.Problem.UNCLOSED_PARENTHESIS, KeywordExpression.findProblem("(a || b"))
        assertEquals(KeywordExpression.Problem.UNOPENED_PARENTHESIS, KeywordExpression.findProblem("a)"))
        assertEquals(KeywordExpression.Problem.MISSING_KEYWORD, KeywordExpression.findProblem("a &&"))
        assertEquals(KeywordExpression.Problem.MISSING_KEYWORD, KeywordExpression.findProblem("a, b,"))
        assertEquals(KeywordExpression.Problem.MISSING_OPERATOR, KeywordExpression.findProblem("a !b"))
        assertEquals(KeywordExpression.Problem.MISSING_OPERATOR, KeywordExpression.findProblem("(a) b"))
    }
}
