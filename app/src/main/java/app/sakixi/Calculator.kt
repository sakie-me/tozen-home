package app.sakixi

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * Search calculator: "12*4", "3,5 x 2", "(10+5)/3", "2^10", "15%".
 * Returns null when the text is not a calculation, so the search stays normal.
 */
object Calculator {
    private val allowed = Regex("^[0-9+\\-*/×x÷^%(),. ]+$")

    fun evaluate(text: String): String? {
        val t = text.trim().lowercase(Locale.ROOT)
        if (t.isEmpty() || !allowed.matches(t) || t.none { it.isDigit() }) return null
        if (t.none { it in "+-*/×x÷^%" } || t.trimStart('-').none { it in "+-*/×x÷^%" }) return null
        val e = t.replace('×', '*').replace('x', '*').replace('÷', '/').replace(',', '.').replace(" ", "")
        val v = runCatching { Parser(e).parseAll() }.getOrNull() ?: return null
        if (v.isNaN() || v.isInfinite()) return null
        val f = DecimalFormat("#,##0.########", DecimalFormatSymbols(Locale.getDefault()))
        return f.format(v)
    }

    /** Recursive descent: sum > product > power > unary (and %) > atom. */
    private class Parser(val s: String) {
        var i = 0
        fun parseAll(): Double { val v = sum(); require(i == s.length); return v }
        fun sum(): Double {
            var v = product()
            while (i < s.length && (s[i] == '+' || s[i] == '-')) { val op = s[i++]; val d = product(); v = if (op == '+') v + d else v - d }
            return v
        }
        fun product(): Double {
            var v = power()
            while (i < s.length && (s[i] == '*' || s[i] == '/')) { val op = s[i++]; val d = power(); v = if (op == '*') v * d else v / d }
            return v
        }
        fun power(): Double {
            val b = unary()
            if (i < s.length && s[i] == '^') { i++; return Math.pow(b, power()) }
            return b
        }
        fun unary(): Double {
            if (i < s.length && s[i] == '-') { i++; return -unary() }
            if (i < s.length && s[i] == '+') { i++; return unary() }
            var v = atom()
            while (i < s.length && s[i] == '%') { i++; v /= 100.0 }
            return v
        }
        fun atom(): Double {
            if (i < s.length && s[i] == '(') { i++; val v = sum(); require(i < s.length && s[i] == ')'); i++; return v }
            val d = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            require(i > d)
            return s.substring(d, i).toDouble()
        }
    }
}
