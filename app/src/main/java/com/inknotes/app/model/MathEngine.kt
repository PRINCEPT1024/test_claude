package com.inknotes.app.model

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sqrt

/**
 * Maths for handwritten (recognised) expressions: arithmetic worked step by step, linear and
 * quadratic equations solved with the working shown, other equations solved numerically,
 * functions of x for graphing, and equations in x and y (rearranged for y when possible,
 * otherwise drawn as a curve).
 */
object MathEngine {

    // ------------------------------------------------------------------ syntax tree

    sealed class Node
    data class Num(val v: Double) : Node()
    data class Var(val name: String) : Node()
    data class Neg(val a: Node) : Node()
    data class Bin(val op: Char, val a: Node, val b: Node) : Node()
    data class Fn(val name: String, val a: Node) : Node()
    data class Fact(val a: Node) : Node()

    class ParseException(message: String) : Exception(message)

    private val FUNCTIONS = listOf("asin", "acos", "atan", "sqrt", "sin", "cos", "tan", "abs", "exp", "log", "ln")
    private val CONSTANTS = mapOf("pi" to Math.PI, "e" to Math.E)

    /** What handwriting recognition tends to produce, turned into plain maths syntax. */
    fun normalize(raw: String): String {
        var s = timesAsX(raw.trim())
        s = s.replace('×', '*').replace('·', '*').replace('∙', '*').replace('÷', '/')
            .replace('−', '-').replace('–', '-').replace('—', '-')
            .replace("²", "^2").replace("³", "^3").replace("√", "sqrt").replace("π", "pi")
            .replace('[', '(').replace(']', ')').replace('{', '(').replace('}', ')')
        s = s.replace("==", "=")
        // "3x4" or "3 X 4": an x between two numbers is a times sign.
        s = Regex("(?<=\\d)\\s*[xX]\\s*(?=\\d)").replace(s, "*")
        // Decimal commas: "2,5" -> "2.5".
        s = Regex("(?<=\\d),(?=\\d)").replace(s, ".")
        s = s.replace('X', 'x')
        // A trailing "=" or "= ?" asks for the value.
        s = Regex("=\\s*\\??\\s*$").replace(s, "")
        // Stray punctuation after the last term ("y = 2x + 5,").
        s = s.trimEnd().trimEnd(',', ';')
        return s.trim()
    }

    /**
     * Handwriting recognition often reads the letter x as a times sign ("2×+5", "×²", "y=×").
     * A × is only a times sign when there is something to multiply on both sides of it.
     */
    private fun timesAsX(s: String): String {
        if ('×' !in s) return s
        val sb = StringBuilder(s)
        for (i in s.indices) {
            if (s[i] != '×') continue
            val prev = s.substring(0, i).trimEnd().lastOrNull()
            val next = s.substring(i + 1).trimStart().firstOrNull()
            val operandBefore = prev != null && (prev.isLetterOrDigit() || prev in ").!²³π")
            val operandAfter = next != null && (next.isLetterOrDigit() || next in "(.√π")
            if (!operandBefore || !operandAfter) sb.setCharAt(i, 'x')
        }
        return sb.toString()
    }

    private sealed class Tok {
        data class N(val v: Double) : Tok()
        data class Id(val name: String) : Tok()
        data class Op(val c: Char) : Tok()
    }

    private fun tokenize(s: String): List<Tok> {
        val out = ArrayList<Tok>()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c.isWhitespace() -> i++
                c.isDigit() || (c == '.' && i + 1 < s.length && s[i + 1].isDigit()) -> {
                    val start = i
                    while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
                    val text = s.substring(start, i)
                    out += Tok.N(text.toDoubleOrNull() ?: throw ParseException("Bad number $text"))
                }
                c.isLetter() -> {
                    val start = i
                    while (i < s.length && s[i].isLetter()) i++
                    out += splitWord(s.substring(start, i).lowercase())
                }
                c in "+-*/^()!=|" -> { out += Tok.Op(c); i++ }
                else -> throw ParseException("Unexpected '$c'")
            }
        }
        return out
    }

    /** "sinx" -> sin, x; "xy" -> x, y; "pi" stays whole. */
    private fun splitWord(w: String): List<Tok> {
        val out = ArrayList<Tok>()
        var i = 0
        while (i < w.length) {
            val name = (FUNCTIONS + CONSTANTS.keys).filter { w.startsWith(it, i) }.maxByOrNull { it.length }
            if (name != null) { out += Tok.Id(name); i += name.length }
            else { out += Tok.Id(w[i].toString()); i++ }
        }
        return out
    }

    private class Parser(val toks: List<Tok>) {
        var p = 0
        fun peek(): Tok? = toks.getOrNull(p)
        fun isOp(c: Char) = (peek() as? Tok.Op)?.c == c
        fun expect(c: Char) { if (!isOp(c)) throw ParseException("Expected '$c'"); p++ }

        fun parseAll(): Node {
            val n = sum()
            if (p != toks.size) throw ParseException("Unexpected input")
            return n
        }

        fun sum(): Node {
            var n = product()
            while (isOp('+') || isOp('-')) {
                val op = (toks[p++] as Tok.Op).c
                n = Bin(op, n, product())
            }
            return n
        }

        fun product(): Node {
            var n = unary()
            while (true) {
                val t = peek()
                n = when {
                    isOp('*') || isOp('/') -> { p++; Bin((t as Tok.Op).c, n, unary()) }
                    // Implicit multiplication: 2x, 3(x+1), (a)(b), 2 sin x.
                    t is Tok.N || t is Tok.Id || isOp('(') -> Bin('*', n, power())
                    else -> return n
                }
            }
        }

        fun unary(): Node = when {
            isOp('-') -> { p++; Neg(unary()) }
            isOp('+') -> { p++; unary() }
            else -> power()
        }

        fun power(): Node {
            val base = postfix()
            if (isOp('^')) { p++; return Bin('^', base, unary()) }
            return base
        }

        fun postfix(): Node {
            var n = primary()
            while (isOp('!')) { p++; n = Fact(n) }
            return n
        }

        fun primary(): Node {
            val t = peek() ?: throw ParseException("Expression ends too early")
            p++
            return when {
                t is Tok.N -> Num(t.v)
                t is Tok.Id && t.name in FUNCTIONS -> {
                    // sin(x) or sin x (applies to the next factor).
                    Fn(t.name, if (isOp('(')) { p++; val a = sum(); expect(')'); a } else power())
                }
                t is Tok.Id && t.name in CONSTANTS -> ConstNum(t.name, CONSTANTS.getValue(t.name))
                t is Tok.Id -> Var(t.name)
                t is Tok.Op && t.c == '(' -> { val a = sum(); expect(')'); a }
                t is Tok.Op && t.c == '|' -> { val a = sum(); expect('|'); Fn("abs", a) }
                else -> throw ParseException("Unexpected '${(t as? Tok.Op)?.c ?: '?'}'")
            }
        }
    }

    /** A named constant (shown as π / e, valued as a number). */
    data class ConstNum(val name: String, val v: Double) : Node()

    fun parse(text: String): Node = Parser(tokenize(text)).parseAll()

    /** "left = right", or a single expression (right null). */
    fun parseStatement(text: String): Pair<Node, Node?> {
        val parts = text.split('=')
        return when (parts.size) {
            1 -> parse(parts[0]) to null
            2 -> {
                if (parts[0].isBlank()) throw ParseException("Nothing before '='")
                if (parts[1].isBlank()) parse(parts[0]) to null else parse(parts[0]) to parse(parts[1])
            }
            else -> throw ParseException("Too many '='")
        }
    }

    // ------------------------------------------------------------------ values

    fun variables(n: Node, out: MutableSet<String> = sortedSetOf()): Set<String> {
        when (n) {
            is Var -> out += n.name
            is Neg -> variables(n.a, out)
            is Bin -> { variables(n.a, out); variables(n.b, out) }
            is Fn -> variables(n.a, out)
            is Fact -> variables(n.a, out)
            is Num, is ConstNum -> Unit
        }
        return out
    }

    fun eval(n: Node, env: Map<String, Double> = emptyMap(), degrees: Boolean = true): Double = when (n) {
        is Num -> n.v
        is ConstNum -> n.v
        is Var -> env[n.name] ?: Double.NaN
        is Neg -> -eval(n.a, env, degrees)
        is Fact -> factorial(eval(n.a, env, degrees))
        is Bin -> {
            val a = eval(n.a, env, degrees)
            val b = eval(n.b, env, degrees)
            when (n.op) {
                '+' -> a + b
                '-' -> a - b
                '*' -> a * b
                '/' -> a / b
                '^' -> a.pow(b)
                else -> Double.NaN
            }
        }
        is Fn -> {
            val a = eval(n.a, env, degrees)
            val toRad = if (degrees) Math.PI / 180.0 else 1.0
            when (n.name) {
                "sin" -> cleanTrig(kotlin.math.sin(a * toRad))
                "cos" -> cleanTrig(kotlin.math.cos(a * toRad))
                "tan" -> cleanTrig(kotlin.math.tan(a * toRad))
                "asin" -> kotlin.math.asin(a) / toRad
                "acos" -> kotlin.math.acos(a) / toRad
                "atan" -> kotlin.math.atan(a) / toRad
                "sqrt" -> sqrt(a)
                "abs" -> abs(a)
                "exp" -> kotlin.math.exp(a)
                "ln" -> kotlin.math.ln(a)
                "log" -> kotlin.math.log10(a)
                else -> Double.NaN
            }
        }
    }

    /** sin 30° is 0.5, not 0.49999999999999994. */
    private fun cleanTrig(v: Double): Double {
        val r = round(v * 1e12) / 1e12
        return if (abs(r - v) < 1e-12) r else v
    }

    private fun factorial(v: Double): Double {
        if (v < 0 || v != round(v) || v > 170) return Double.NaN
        var r = 1.0
        for (i in 2..v.toInt()) r *= i
        return r
    }

    // ------------------------------------------------------------------ printing

    fun show(n: Node): String = print(n, 0)

    private fun prec(n: Node): Int = when (n) {
        is Bin -> when (n.op) { '+', '-' -> 1; '*', '/' -> 2; else -> 4 }
        is Neg -> 3
        else -> 5
    }

    private fun print(n: Node, parent: Int, right: Boolean = false): String {
        val s = when (n) {
            is Num -> if (n.v < 0) "(" + fmt(n.v) + ")" else fmt(n.v)
            is ConstNum -> if (n.name == "pi") "π" else n.name
            is Var -> n.name
            is Neg -> "−" + print(n.a, 3)
            is Fact -> print(n.a, 5) + "!"
            is Fn -> when (n.name) {
                "sqrt" -> "√(" + print(n.a, 0) + ")"
                "abs" -> "|" + print(n.a, 0) + "|"
                else -> n.name + "(" + print(n.a, 0) + ")"
            }
            is Bin -> {
                val p = prec(n)
                val a = print(n.a, p)
                val b = print(n.b, if (n.op == '^') 3 else p, right = true)
                when (n.op) {
                    '+' -> "$a + $b"
                    '-' -> "$a − $b"
                    '*' -> if (implicit(n)) "$a$b" else "$a × $b"
                    '/' -> "$a ÷ $b"
                    else -> "$a^$b"
                }
            }
        }
        val mine = prec(n)
        val needs = mine < parent || (right && mine == parent && n is Bin && n.op in "-/+*" && parent != 4)
        return if (needs && n !is Num) "($s)" else s
    }

    /** 2x, 3π: number times a letter, written without a sign. */
    private fun implicit(n: Bin): Boolean =
        n.a is Num && (n.a as Num).v >= 0 && (n.b is Var || n.b is ConstNum || n.b is Fn)

    /** A number for people: whole numbers plain, otherwise up to 6 significant decimals. */
    fun fmt(v: Double): String {
        if (v.isNaN()) return "undefined"
        if (v.isInfinite()) return if (v > 0) "∞" else "−∞"
        val r = round(v)
        if (abs(v - r) < 1e-9 * max(1.0, abs(v)) && abs(r) < 1e15) return if (r == 0.0) "0" else String.format(Locale.ROOT, "%.0f", r).replace('-', '−')
        val text = if (abs(v) >= 1e-4 && abs(v) < 1e9) {
            String.format(Locale.ROOT, "%.6f", v).trimEnd('0').trimEnd('.')
        } else String.format(Locale.ROOT, "%.6g", v)
        return text.replace('-', '−')
    }

    /** 0.3333… as "1/3", when it is a simple fraction. */
    fun fraction(v: Double): String? {
        if (v.isNaN() || v.isInfinite() || abs(v - round(v)) < 1e-9) return null
        for (q in 2..100) {
            val pNum = round(v * q)
            if (abs(v - pNum / q) < 1e-9) {
                val g = gcd(abs(pNum.toLong()), q.toLong())
                return (if (pNum < 0) "−" else "") + "${abs(pNum.toLong()) / g}/${q / g}"
            }
        }
        return null
    }

    private fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)

    /** "1/3 ≈ 0.333333" or just the number. */
    fun answer(v: Double): String = fraction(v)?.let { "$it ≈ ${fmt(v)}" } ?: fmt(v)

    // ------------------------------------------------------------------ steps

    /** Arithmetic worked one operation at a time (innermost first, left to right). */
    fun arithmeticSteps(n: Node, degrees: Boolean, max: Int = 25): List<String> {
        val out = ArrayList<String>()
        var cur = n
        out += show(cur)
        repeat(max) {
            if (cur is Num) return out
            val next = reduceOne(cur, degrees) ?: return out
            cur = next
            out += show(cur)
        }
        return out
    }

    /** Replace the first operation whose operands are all numbers with its value. */
    private fun reduceOne(n: Node, degrees: Boolean): Node? {
        fun isValue(x: Node) = x is Num || x is ConstNum
        fun v(x: Node) = eval(x, emptyMap(), degrees)
        return when (n) {
            is Num, is Var -> null
            is ConstNum -> Num(n.v)
            is Neg -> if (isValue(n.a)) Num(-v(n.a)) else reduceOne(n.a, degrees)?.let { Neg(it) }
            is Fact -> if (isValue(n.a)) Num(v(n)) else reduceOne(n.a, degrees)?.let { Fact(it) }
            is Fn -> if (isValue(n.a)) Num(v(n)) else reduceOne(n.a, degrees)?.let { Fn(n.name, it) }
            is Bin -> when {
                // Constants stay symbolic until they meet a number.
                isValue(n.a) && isValue(n.b) -> Num(v(n))
                else -> reduceOne(n.a, degrees)?.let { Bin(n.op, it, n.b) }
                    ?: reduceOne(n.b, degrees)?.let { Bin(n.op, n.a, it) }
            }
        }
    }

    // ------------------------------------------------------------------ polynomials

    /** Coefficients by power (index = power), or null if [n] isn't a polynomial in [v]. */
    fun polynomial(n: Node, v: String, degrees: Boolean = true): DoubleArray? = when (n) {
        is Num -> doubleArrayOf(n.v)
        is ConstNum -> doubleArrayOf(n.v)
        is Var -> if (n.name == v) doubleArrayOf(0.0, 1.0) else null
        is Neg -> polynomial(n.a, v, degrees)?.map { -it }?.toDoubleArray()
        is Fn, is Fact -> if (variables(n).isEmpty()) doubleArrayOf(eval(n, emptyMap(), degrees)) else null
        is Bin -> {
            val a = polynomial(n.a, v, degrees)
            val b = polynomial(n.b, v, degrees)
            if (a == null || b == null) null else when (n.op) {
                '+' -> add(a, b, 1.0)
                '-' -> add(a, b, -1.0)
                '*' -> mul(a, b)
                '/' -> if (degreeOf(b) == 0 && b[0] != 0.0) a.map { it / b[0] }.toDoubleArray() else null
                '^' -> {
                    val e = if (degreeOf(b) == 0) b[0] else -1.0
                    if (e >= 0 && e == round(e) && e <= 12) {
                        var r = doubleArrayOf(1.0)
                        repeat(e.toInt()) { r = mul(r, a) }
                        r
                    } else null
                }
                else -> null
            }
        }
    }

    private fun add(a: DoubleArray, b: DoubleArray, sign: Double) =
        DoubleArray(max(a.size, b.size)) { (a.getOrElse(it) { 0.0 }) + sign * (b.getOrElse(it) { 0.0 }) }

    private fun mul(a: DoubleArray, b: DoubleArray): DoubleArray {
        val r = DoubleArray(a.size + b.size - 1)
        for (i in a.indices) for (j in b.indices) r[i + j] += a[i] * b[j]
        return r
    }

    fun degreeOf(p: DoubleArray): Int {
        for (i in p.indices.reversed()) if (abs(p[i]) > 1e-12) return i
        return 0
    }

    private val SUPERSCRIPT = "⁰¹²³⁴⁵⁶⁷⁸⁹"

    fun showPolynomial(p: DoubleArray, v: String, fractions: Boolean = false): String {
        val sb = StringBuilder()
        for (i in degreeOf(p) downTo 0) {
            val c = p.getOrElse(i) { 0.0 }
            if (abs(c) < 1e-12 && !(i == 0 && sb.isEmpty())) continue
            val neg = c < 0
            val mag = abs(c)
            if (sb.isEmpty()) { if (neg) sb.append("−") } else sb.append(if (neg) " − " else " + ")
            // Thirds and sevenths read better as fractions than as 0.333333.
            val frac = if (fractions && fmt(mag).substringAfter('.', "").length > 4) fraction(mag) else null
            val coef = when {
                i > 0 && abs(mag - 1.0) < 1e-12 -> ""
                frac != null -> if (i > 0) "($frac)" else frac
                else -> fmt(mag)
            }
            sb.append(coef)
            if (i >= 1) sb.append(v)
            if (i >= 2) i.toString().forEach { sb.append(SUPERSCRIPT[it - '0']) }
        }
        return sb.toString().ifEmpty { "0" }
    }

    // ------------------------------------------------------------------ results

    /** What a graph shows. */
    sealed class Plot {
        abstract val node: Node

        /** y = f(x), with [node] an expression in x. */
        data class Function(override val node: Node) : Plot()

        /** Every point where [node], an expression in x and y, is zero (circles, xy = 1, x = y²). */
        data class Curve(override val node: Node) : Plot()
    }

    class Result(
        /** The main answer, one line ("x = 4", "= 17"). */
        val answer: String,
        /** Working, one line each. */
        val steps: List<String>,
        /** What to write into the note. */
        val insertText: String,
        /** What to graph, when there is something to graph. */
        val graph: Plot? = null,
    )

    /** Work out [raw] (recognised handwriting or typed). Throws [ParseException] if unreadable. */
    fun solve(raw: String, degrees: Boolean = true): Result {
        val text = normalize(raw)
        if (text.isEmpty()) throw ParseException("Nothing to work out")
        // "f(x) = x² + 1" names a function: graph it.
        Regex("^[a-z]\\s*\\(\\s*x\\s*\\)\\s*=(.+)$").find(text)?.let { m ->
            val f = parse(m.groupValues[1])
            if (variables(f).all { it == "x" }) return functionResult(f, degrees, text.substringBefore('=').trim() + " = ")
        }
        val (left, right) = parseStatement(text)

        // "y = 2x + 1" or "f(x) = …": a function to graph.
        if (right != null && left is Var && left.name == "y" && variables(right).all { it == "x" }) {
            return functionResult(right, degrees, "y = ")
        }
        if (right == null) {
            val vars = variables(left)
            if (vars.isEmpty()) {
                val value = eval(left, emptyMap(), degrees)
                val steps = arithmeticSteps(left, degrees).map { "= $it" }.drop(1)
                val ans = "= " + answer(value)
                return Result(ans, listOf(show(left)) + steps.dropLast(1) + ans, show(left) + " " + ans)
            }
            if (vars.size == 1) return functionResult(left, degrees, "", vars.first())
            throw ParseException("Too many letters to work out")
        }

        val vars = variables(left) + variables(right)
        val diff = Bin('-', left, right)
        if (vars.isEmpty()) {
            val l = eval(left, emptyMap(), degrees)
            val r = eval(right, emptyMap(), degrees)
            val ok = abs(l - r) < 1e-9 * max(1.0, abs(l))
            val ans = if (ok) "True" else "False: ${fmt(l)} ≠ ${fmt(r)}"
            return Result(ans, listOf(show(left) + " = " + show(right), "${fmt(l)} " + (if (ok) "=" else "≠") + " ${fmt(r)}"), ans)
        }
        if (vars == setOf("x", "y")) return xyEquation(left, right, degrees)
        if (vars.size > 1) throw ParseException("Use one unknown (like x), or x and y for a graph")
        val v = vars.first()
        val start = show(left) + " = " + show(right)
        val poly = polynomial(diff, v, degrees)
        if (poly != null && degreeOf(poly) == 1) {
            val l = polynomial(left, v, degrees)
            val r = polynomial(right, v, degrees)
            if (l != null && r != null && degreeOf(l) <= 1 && degreeOf(r) <= 1) return linearSolution(l, r, v, start)
        }
        if (poly != null) return polynomialSolution(poly, v, start)
        return numericSolution(diff, v, degrees, start)
    }

    private fun functionResult(f: Node, degrees: Boolean, prefix: String, v: String = "x"): Result {
        val poly = polynomial(f, v, degrees)
        val simplified = poly?.let { showPolynomial(it, v) }
        val steps = ArrayList<String>()
        steps += prefix + show(f)
        if (simplified != null && simplified != show(f)) steps += prefix + simplified
        val graphable = if (v == "x") f else substitute(f, v, Var("x"))
        val ans = prefix + (simplified ?: show(f))
        return Result(ans, steps, ans, graph = Plot.Function(graphable))
    }

    /**
     * An equation in x and y. When y appears only as "a number times y" (2x + 3y = 6, 2x + 5 = y,
     * y − sin x = 1) it is rearranged for y, step by step, and graphed as a function; anything else
     * (x² + y² = 25, xy = 1) is graphed as the curve where both sides are equal.
     */
    private fun xyEquation(left: Node, right: Node, degrees: Boolean): Result {
        val start = show(left) + " = " + show(right)
        val diff = Bin('-', left, right)
        val lin = linearIn(diff, "y", degrees)
        if (lin == null || abs(lin.first) < 1e-12 || !lin.first.isFinite()) {
            val steps = listOf(start, "An equation in x and y: the graph shows every point where both sides are equal")
            return Result(start, steps, start, graph = Plot.Curve(diff))
        }
        // diff = c·y + rest = 0, so c·y = −rest and y = −rest ÷ c.
        val (c, rest) = lin
        val minusRest = simplify(rest?.let { Neg(it) } ?: Num(0.0))
        val f = simplify(if (abs(c - 1) < 1e-12) minusRest else Bin('/', minusRest, Num(c)))
        fun showX(n: Node) = polynomial(n, "x", degrees)?.let { showPolynomial(it, "x", fractions = true) } ?: show(n)
        val ans = "y = " + showX(f)
        val steps = arrayListOf(start)
        when {
            right is Var && variables(left).none { it == "y" } -> steps += "Swap the sides: $ans"
            abs(c - 1) < 1e-12 -> steps += "Get y on its own: $ans"
            else -> {
                steps += "Get the y term on its own: ${showPolynomial(doubleArrayOf(0.0, c), "y")} = ${showX(minusRest)}"
                steps += "Divide both sides by ${fmt(c)}: $ans"
            }
        }
        if (steps.size == 2 && steps[1].endsWith(start)) steps.removeAt(1)
        return Result(ans, steps, ans, graph = Plot.Function(f))
    }

    /**
     * [n] as c·[v] + rest, where c is a number and rest has no [v] (null when it is 0);
     * null when [v] appears any other way (v², x·v, sin v).
     */
    private fun linearIn(n: Node, v: String, degrees: Boolean): Pair<Double, Node?>? {
        if (v !in variables(n)) return 0.0 to n
        return when (n) {
            is Var -> 1.0 to null
            is Neg -> linearIn(n.a, v, degrees)?.let { (c, r) -> -c to r?.let { Neg(it) } }
            is Bin -> when (n.op) {
                '+', '-' -> {
                    val a = linearIn(n.a, v, degrees) ?: return null
                    val b = linearIn(n.b, v, degrees) ?: return null
                    val ra = a.second
                    val rb = b.second
                    val r = when {
                        rb == null -> ra
                        ra == null -> if (n.op == '+') rb else Neg(rb)
                        else -> Bin(n.op, ra, rb)
                    }
                    (if (n.op == '+') a.first + b.first else a.first - b.first) to r
                }
                '*' -> {
                    val aConst = variables(n.a).isEmpty()
                    if (!aConst && variables(n.b).isNotEmpty()) return null
                    val k = eval(if (aConst) n.a else n.b, emptyMap(), degrees)
                    val other = if (aConst) n.b else n.a
                    linearIn(other, v, degrees)?.let { (c, r) ->
                        k * c to r?.let { if (aConst) Bin('*', n.a, it) else Bin('*', it, n.b) }
                    }
                }
                '/' -> {
                    if (variables(n.b).isNotEmpty()) return null
                    val k = eval(n.b, emptyMap(), degrees)
                    linearIn(n.a, v, degrees)?.let { (c, r) -> c / k to r?.let { Bin('/', it, n.b) } }
                }
                else -> null
            }
            else -> null
        }
    }

    /** Tidy what rearranging leaves behind: −(−a), a − 0, 0 + a, a ÷ 1. */
    private fun simplify(n: Node): Node = when (n) {
        is Neg -> when (val a = simplify(n.a)) {
            is Neg -> a.a
            is Num -> Num(-a.v)
            is Bin -> if (a.op == '-') Bin('-', a.b, a.a) else Neg(a)
            else -> Neg(a)
        }
        is Bin -> {
            val a = simplify(n.a)
            val b = simplify(n.b)
            fun zero(x: Node) = x is Num && x.v == 0.0
            fun one(x: Node) = x is Num && x.v == 1.0
            when {
                n.op == '+' && zero(b) -> a
                n.op == '+' && zero(a) -> b
                n.op == '-' && zero(b) -> a
                n.op == '-' && zero(a) -> simplify(Neg(b))
                n.op == '+' && b is Neg -> Bin('-', a, b.a)
                n.op == '-' && b is Neg -> Bin('+', a, b.a)
                n.op == '*' && one(a) -> b
                (n.op == '*' || n.op == '/') && one(b) -> a
                else -> Bin(n.op, a, b)
            }
        }
        is Fn -> Fn(n.name, simplify(n.a))
        is Fact -> Fact(simplify(n.a))
        else -> n
    }

    private fun substitute(n: Node, from: String, to: Node): Node = when (n) {
        is Var -> if (n.name == from) to else n
        is Neg -> Neg(substitute(n.a, from, to))
        is Bin -> Bin(n.op, substitute(n.a, from, to), substitute(n.b, from, to))
        is Fn -> Fn(n.name, substitute(n.a, from, to))
        is Fact -> Fact(substitute(n.a, from, to))
        is Num, is ConstNum -> n
    }

    /** ax + b = cx + d, worked the way it is taught: unknowns left, numbers right, divide. */
    private fun linearSolution(l: DoubleArray, r: DoubleArray, v: String, start: String): Result {
        var a = l.getOrElse(1) { 0.0 }
        val b = l[0]
        val c = r.getOrElse(1) { 0.0 }
        var d = r[0]
        val steps = arrayListOf(start)
        fun side(p1: Double, p0: Double) = showPolynomial(doubleArrayOf(p0, p1), v)
        if (abs(c) > 1e-12) {
            val term = showPolynomial(doubleArrayOf(0.0, abs(c)), v)
            a -= c
            steps += "${if (c > 0) "Subtract" else "Add"} $term ${if (c > 0) "from" else "to"} both sides: ${side(a, b)} = ${fmt(d)}"
        }
        if (abs(b) > 1e-12) {
            d -= b
            steps += "${if (b > 0) "Subtract" else "Add"} ${fmt(abs(b))} ${if (b > 0) "from" else "to"} both sides: ${side(a, 0.0)} = ${fmt(d)}"
        }
        if (abs(a - 1) > 1e-12) steps += "Divide both sides by ${fmt(a)}: $v = ${fmt(d)} ÷ ${fmt(a)}"
        val ans = "$v = ${answer(d / a)}"
        steps += ans
        return Result(ans, steps, ans)
    }

    private fun polynomialSolution(p: DoubleArray, v: String, start: String): Result {
        val steps = ArrayList<String>()
        steps += start
        steps += "Move everything to one side: ${showPolynomial(p, v)} = 0"
        when (val deg = degreeOf(p)) {
            0 -> {
                val always = abs(p[0]) < 1e-12
                val ans = if (always) "Every $v works" else "No solution"
                steps += if (always) "0 = 0 is always true" else "${fmt(p[0])} = 0 is never true"
                return Result(ans, steps, ans)
            }
            1 -> {
                val a = p[1]; val b = p[0]
                if (abs(b) > 1e-12) steps += "${if (b > 0) "Subtract" else "Add"} ${fmt(abs(b))} on both sides: ${showPolynomial(doubleArrayOf(0.0, a), v)} = ${fmt(-b)}"
                if (abs(a - 1) > 1e-12) steps += "Divide both sides by ${fmt(a)}: $v = ${fmt(-b)} ÷ ${fmt(a)}"
                val x = -b / a
                val ans = "$v = ${answer(x)}"
                steps += ans
                return Result(ans, steps, ans)
            }
            2 -> {
                val a = p[2]; val b = p[1]; val c = p[0]
                steps += "a = ${fmt(a)}, b = ${fmt(b)}, c = ${fmt(c)}"
                val d = b * b - 4 * a * c
                steps += "Discriminant: b² − 4ac = ${fmt(b * b)} − ${fmt(4 * a * c)} = ${fmt(d)}"
                if (d < -1e-12) {
                    val re = -b / (2 * a); val im = sqrt(-d) / (2 * abs(a))
                    steps += "It is negative, so there are no real solutions"
                    val ans = "No real solution ($v = ${fmt(re)} ± ${fmt(im)}i)"
                    steps += ans
                    return Result(ans, steps, ans)
                }
                if (abs(d) <= 1e-12) {
                    val x = -b / (2 * a)
                    steps += "It is zero, so there is one solution: $v = −b ÷ 2a"
                    val ans = "$v = ${answer(x)}"
                    steps += ans
                    return Result(ans, steps, ans)
                }
                steps += "$v = (−b ± √(b² − 4ac)) ÷ 2a = (${fmt(-b)} ± √${fmt(d)}) ÷ ${fmt(2 * a)}"
                val r = sqrt(d)
                val x1 = (-b - r) / (2 * a)
                val x2 = (-b + r) / (2 * a)
                val (lo, hi) = if (x1 <= x2) x1 to x2 else x2 to x1
                val ans = "$v = ${answer(lo)} or $v = ${answer(hi)}"
                steps += ans
                return Result(ans, steps, ans)
            }
            else -> {
                val roots = polyRoots(p)
                steps += "A degree $deg equation: solved numerically"
                val ans = if (roots.isEmpty()) "No real solution" else roots.joinToString(" or ") { "$v ≈ ${fmt(it)}" }
                steps += ans
                return Result(ans, steps, ans)
            }
        }
    }

    private fun polyRoots(p: DoubleArray): List<Double> {
        val deg = degreeOf(p)
        val lead = p[deg]
        var bound = 1.0
        for (i in 0 until deg) bound = max(bound, 1 + abs(p[i] / lead))
        val f = { x: Double -> var r = 0.0; for (i in deg downTo 0) r = r * x + p[i]; r }
        return rootsIn(f, -bound, bound)
    }

    private fun numericSolution(diff: Node, v: String, degrees: Boolean, start: String): Result {
        val f = { x: Double -> eval(diff, mapOf(v to x), degrees) }
        val range = if (degrees && hasTrig(diff)) 360.0 else 100.0
        val roots = rootsIn(f, -range, range)
        val steps = listOf(start, "Found by narrowing in on where both sides are equal (between ${fmt(-range)} and ${fmt(range)})")
        val ans = if (roots.isEmpty()) "No solution found between ${fmt(-range)} and ${fmt(range)}"
        else roots.take(8).joinToString(" or ") { "$v ≈ ${fmt(it)}" } + if (roots.size > 8) " …" else ""
        return Result(ans, steps + ans, ans)
    }

    private fun hasTrig(n: Node): Boolean = when (n) {
        is Fn -> n.name in setOf("sin", "cos", "tan") || hasTrig(n.a)
        is Bin -> hasTrig(n.a) || hasTrig(n.b)
        is Neg -> hasTrig(n.a)
        is Fact -> hasTrig(n.a)
        else -> false
    }

    /** Roots of [f] in [lo, hi]: sign changes refined by bisection, plus touching zeros. */
    fun rootsIn(f: (Double) -> Double, lo: Double, hi: Double, samples: Int = 4000): List<Double> {
        val out = ArrayList<Double>()
        val step = (hi - lo) / samples
        var px = lo
        var py = f(px)
        fun addRoot(r: Double) {
            if (out.none { abs(it - r) < max(step, 1e-9) }) out += clean(r)
        }
        if (abs(py) < 1e-12) addRoot(px)
        for (i in 1..samples) {
            val x = lo + i * step
            val y = f(x)
            if (y.isFinite() && py.isFinite()) {
                if (abs(y) < 1e-12) addRoot(x)
                else if (py * y < 0) {
                    var a = px; var b = x; var fa = py
                    repeat(80) {
                        val m = (a + b) / 2; val fm = f(m)
                        if (fa * fm <= 0) b = m else { a = m; fa = fm }
                    }
                    val r = (a + b) / 2
                    // A sign change across a pole (like tan) isn't a root.
                    if (abs(f(r)) < 1e-6 * max(1.0, abs(py) + abs(y))) addRoot(r)
                }
            }
            px = x; py = y
        }
        return out.sorted()
    }

    /** 2.9999999999 -> 3. */
    private fun clean(v: Double): Double {
        val r = round(v * 1e9) / 1e9
        return if (abs(r - round(r)) < 1e-9) round(r) else r
    }

    // ------------------------------------------------------------------ graphs

    /** Points of y = f(x) across [x0, x1], split where the curve breaks (poles, gaps). */
    fun sample(f: Node, x0: Double, x1: Double, n: Int = 600, degrees: Boolean = false): List<List<Pair<Double, Double>>> {
        val segments = ArrayList<List<Pair<Double, Double>>>()
        var cur = ArrayList<Pair<Double, Double>>()
        var prev: Double? = null
        val span = x1 - x0
        for (i in 0..n) {
            val x = x0 + span * i / n
            val y = eval(f, mapOf("x" to x), degrees)
            if (!y.isFinite()) {
                if (cur.size > 1) segments += cur
                cur = ArrayList(); prev = null; continue
            }
            val p = prev
            if (p != null && abs(y - p) > span * 50) {
                if (cur.size > 1) segments += cur
                cur = ArrayList()
            }
            cur += x to y
            prev = y
        }
        if (cur.size > 1) segments += cur
        return segments
    }

    /** A y range showing the interesting part of the curve (ignores spikes near poles). */
    fun yRange(segments: List<List<Pair<Double, Double>>>): Pair<Double, Double> {
        val ys = segments.flatten().map { it.second }.sorted()
        if (ys.isEmpty()) return -10.0 to 10.0
        var lo = ys[(ys.size * 0.03).toInt()]
        var hi = ys[((ys.size - 1) * 0.97).toInt()]
        if (hi - lo < 1e-9) { lo -= 1; hi += 1 }
        val pad = (hi - lo) * 0.1
        lo -= pad; hi += pad
        // Keep the x axis in view when it is close.
        if (lo > 0 && lo < (hi - lo) * 0.5) lo = -(hi - lo) * 0.05
        if (hi < 0 && -hi < (hi - lo) * 0.5) hi = (hi - lo) * 0.05
        return lo to hi
    }

    /**
     * Line pieces (x1, y1, x2, y2) of the curve [f](x, y) = 0 inside the box, found cell by cell
     * (marching squares). Sign changes across a break in [f] (like 1/x at 0) are not drawn.
     */
    fun contour(
        f: Node, x0: Double, x1: Double, y0: Double, y1: Double,
        nx: Int = 240, ny: Int = 180, degrees: Boolean = false,
    ): List<DoubleArray> {
        fun px(i: Int) = x0 + (x1 - x0) * i / nx
        fun py(j: Int) = y0 + (y1 - y0) * j / ny
        fun value(x: Double, y: Double) = eval(f, mapOf("x" to x, "y" to y), degrees)
        val v = Array(ny + 1) { j -> DoubleArray(nx + 1) { i -> value(px(i), py(j)) } }
        val out = ArrayList<DoubleArray>()
        val pts = ArrayList<DoubleArray>(4)
        for (j in 0 until ny) for (i in 0 until nx) {
            // Corners: a bottom-left, b bottom-right, c top-right, d top-left.
            val a = v[j][i]; val b = v[j][i + 1]; val c = v[j + 1][i + 1]; val d = v[j + 1][i]
            if (!(a.isFinite() && b.isFinite() && c.isFinite() && d.isFinite())) continue
            pts.clear()
            fun edge(p: Double, q: Double, xa: Double, ya: Double, xb: Double, yb: Double) {
                if ((p > 0) == (q > 0)) return
                val t = p / (p - q)
                val x = xa + (xb - xa) * t
                val y = ya + (yb - ya) * t
                val at = value(x, y)
                if (!at.isFinite() || abs(at) > 0.5 * (abs(p) + abs(q))) return
                pts += doubleArrayOf(x, y)
            }
            val xl = px(i); val xr = px(i + 1); val yb = py(j); val yt = py(j + 1)
            edge(a, b, xl, yb, xr, yb) // bottom
            edge(b, c, xr, yb, xr, yt) // right
            edge(c, d, xr, yt, xl, yt) // top
            edge(d, a, xl, yt, xl, yb) // left
            when (pts.size) {
                2 -> out += doubleArrayOf(pts[0][0], pts[0][1], pts[1][0], pts[1][1])
                4 -> {
                    // A saddle: the centre decides which corners are joined.
                    val centre = value((xl + xr) / 2, (yb + yt) / 2)
                    val (p, q, r, s) = pts
                    if ((centre > 0) == (a > 0)) {
                        out += doubleArrayOf(p[0], p[1], q[0], q[1]) // cut off corner b
                        out += doubleArrayOf(r[0], r[1], s[0], s[1]) // cut off corner d
                    } else {
                        out += doubleArrayOf(p[0], p[1], s[0], s[1]) // cut off corner a
                        out += doubleArrayOf(q[0], q[1], r[0], r[1]) // cut off corner c
                    }
                }
            }
        }
        return out
    }

    /**
     * Half the width of a view, centred on the origin, that shows the curve [f] = 0 for a plot
     * [aspect] (height ÷ width) times as tall as it is wide: zoomed in around small closed curves,
     * out for large ones.
     */
    fun curveWindow(f: Node, aspect: Double, degrees: Boolean = false): Double {
        for (half in doubleArrayOf(10.0, 100.0, 1000.0, 1.0)) {
            val segs = contour(f, -half, half, -half * aspect, half * aspect, 120, 90, degrees)
            if (segs.isEmpty()) continue
            var mx = 0.0
            var my = 0.0
            for (s in segs) {
                mx = max(mx, max(abs(s[0]), abs(s[2])))
                my = max(my, max(abs(s[1]), abs(s[3])))
            }
            val needed = max(mx, my / aspect) * 1.25
            return if (needed >= half) half else max(needed, half / 50)
        }
        return 10.0
    }

    /** Round grid spacing (1, 2 or 5 × a power of ten) for about [count] lines over [span]. */
    fun niceStep(span: Double, count: Int = 8): Double {
        val raw = span / count
        val mag = 10.0.pow(kotlin.math.floor(kotlin.math.log10(raw)))
        val f = raw / mag
        return mag * when { f < 1.5 -> 1.0; f < 3.5 -> 2.0; f < 7.5 -> 5.0; else -> 10.0 }
    }
}
