package com.example.notifwatch.rules

/**
 * Compiled keyword expression. [matches] expects text that is already lower-cased with
 * [String.lowercase] (locale independent), which the caller of [RuleMatcher] does once per event.
 */
fun interface KeywordNode {
    fun matches(textLower: String): Boolean
}

/**
 * Parses keyword expressions such as `(gold || silver) && !demo`. `||` or `,` means OR, `&&` means
 * AND, `!` means NOT, parentheses group; `!` binds tightest, then `&&`, then `||`. A keyword is the
 * text between operators and may contain spaces (`price limit` is one phrase). Matching ignores case.
 *
 * Parsing is lenient: a broken expression never throws, and a missing part counts as "no match", so
 * that a typo makes a rule fire less often rather than on every notification. For the same reason
 * `!` over a part with something missing is "no match" too. [findProblem] tells the editor what
 * looks wrong.
 */
object KeywordExpression {

    /** What the editor warns about. The expression still compiles, leniently. */
    enum class Problem { UNCLOSED_PARENTHESIS, UNOPENED_PARENTHESIS, MISSING_KEYWORD, MISSING_OPERATOR }

    /** Compiles [expression] once; matching then needs no parsing or regex compilation. */
    fun compile(expression: String, wholeWord: Boolean): KeywordNode =
        Parser(tokenize(expression), wholeWord).parse()

    /** Matcher for one keyword or phrase, used for exclusions too. Blank terms never match. */
    fun term(raw: String, wholeWord: Boolean): KeywordNode {
        val term = raw.trim().lowercase()
        if (term.isEmpty()) return NEVER
        if (!wholeWord) return KeywordNode { text -> text.contains(term) }
        // Letters and digits of any script count as word characters; \b would only know ASCII.
        val regex = Regex("(?<![\\p{L}\\p{N}_])" + Regex.escape(term) + "(?![\\p{L}\\p{N}_])")
        return KeywordNode { text -> regex.containsMatchIn(text) }
    }

    /** The first thing that looks wrong in [expression], or null when it is well formed. */
    fun findProblem(expression: String): Problem? {
        var depth = 0
        var expectOperand = true          // at the start, after an operator and after "("
        for (token in tokenize(expression)) {
            when (token.type) {
                TokenType.OPEN -> {
                    if (!expectOperand) return Problem.MISSING_OPERATOR
                    depth++
                    expectOperand = true
                }
                TokenType.CLOSE -> {
                    if (depth == 0) return Problem.UNOPENED_PARENTHESIS
                    if (expectOperand) return Problem.MISSING_KEYWORD
                    depth--
                }
                TokenType.TERM -> {
                    if (!expectOperand) return Problem.MISSING_OPERATOR
                    expectOperand = false
                }
                TokenType.NOT -> if (!expectOperand) return Problem.MISSING_OPERATOR
                TokenType.AND, TokenType.OR -> {
                    if (expectOperand) return Problem.MISSING_KEYWORD
                    expectOperand = true
                }
            }
        }
        return when {
            depth > 0 -> Problem.UNCLOSED_PARENTHESIS
            expectOperand && expression.isNotBlank() -> Problem.MISSING_KEYWORD
            else -> null
        }
    }

    private val NEVER = KeywordNode { false }

    private enum class TokenType { OR, AND, NOT, OPEN, CLOSE, TERM }

    private class Token(val type: TokenType, val text: String = "")

    private fun tokenize(source: String): List<Token> {
        val tokens = ArrayList<Token>()
        val word = StringBuilder()
        fun flushWord() {
            val text = word.toString().trim()
            if (text.isNotEmpty()) tokens.add(Token(TokenType.TERM, text))
            word.setLength(0)
        }
        var i = 0
        while (i < source.length) {
            val c = source[i]
            val next = source.getOrNull(i + 1)
            when {
                c == '|' && next == '|' -> { flushWord(); tokens.add(Token(TokenType.OR)); i += 2 }
                c == '&' && next == '&' -> { flushWord(); tokens.add(Token(TokenType.AND)); i += 2 }
                // A comma is OR, so version 1.0 word lists ("a, b, c") keep their meaning.
                c == ',' -> { flushWord(); tokens.add(Token(TokenType.OR)); i++ }
                c == '!' -> { flushWord(); tokens.add(Token(TokenType.NOT)); i++ }
                c == '(' -> { flushWord(); tokens.add(Token(TokenType.OPEN)); i++ }
                c == ')' -> { flushWord(); tokens.add(Token(TokenType.CLOSE)); i++ }
                else -> { word.append(c); i++ }
            }
        }
        flushWord()
        return tokens
    }

    /** A parsed part of an expression; [broken] when something is missing inside it. */
    private class Part(val node: KeywordNode, val broken: Boolean)

    private val MISSING = Part(NEVER, broken = true)

    /** Recursive-descent parser: or := and ("||" and)*, and := not ("&&" not)*, not := "!" not | atom. */
    private class Parser(private val tokens: List<Token>, private val wholeWord: Boolean) {
        private var position = 0

        fun parse(): KeywordNode = if (tokens.isEmpty()) NEVER else parseOr().node

        private fun peek(): TokenType? = tokens.getOrNull(position)?.type

        private fun parseOr(): Part {
            var left = parseAnd()
            while (peek() == TokenType.OR) {
                position++
                val a = left.node
                val b = parseAnd()
                val bNode = b.node
                left = Part(KeywordNode { text -> a.matches(text) || bNode.matches(text) }, left.broken || b.broken)
            }
            return left
        }

        private fun parseAnd(): Part {
            var left = parseNot()
            while (peek() == TokenType.AND) {
                position++
                val a = left.node
                val b = parseNot()
                val bNode = b.node
                left = Part(KeywordNode { text -> a.matches(text) && bNode.matches(text) }, left.broken || b.broken)
            }
            return left
        }

        private fun parseNot(): Part {
            if (peek() != TokenType.NOT) return parseAtom()
            position++
            val operand = parseNot()
            // "Not (something broken)" would match almost everything, as "!" alone would match all.
            if (operand.broken) return MISSING
            val inner = operand.node
            return Part(KeywordNode { text -> !inner.matches(text) }, broken = false)
        }

        private fun parseAtom(): Part {
            val token = tokens.getOrNull(position) ?: return MISSING
            position++
            return when (token.type) {
                TokenType.OPEN -> {
                    val inner = parseOr()
                    when (peek()) {
                        TokenType.CLOSE -> { position++; inner }
                        null -> inner     // unclosed: as if closed at the end
                        else -> Part(inner.node, broken = true)     // an operator is missing; the rest is dropped
                    }
                }
                TokenType.TERM -> Part(term(token.text, wholeWord), broken = false)
                else -> MISSING     // a dangling operator or ")" is skipped
            }
        }
    }
}
