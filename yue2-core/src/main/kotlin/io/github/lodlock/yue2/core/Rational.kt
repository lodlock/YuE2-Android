package io.github.lodlock.yue2.core

import kotlin.math.abs

/**
 * An exact rational number. ABC timing is measured in exact fractions of a quarter note, like
 * Python's `fractions.Fraction` in the upstream tools, so nothing is ever rounded.
 */
public class Rational private constructor(public val num: Long, public val den: Long) : Comparable<Rational> {

    public operator fun plus(o: Rational): Rational =
        of(Math.addExact(Math.multiplyExact(num, o.den), Math.multiplyExact(o.num, den)), Math.multiplyExact(den, o.den))

    public operator fun minus(o: Rational): Rational = this + of(-o.num, o.den)

    public operator fun times(o: Rational): Rational =
        of(Math.multiplyExact(num, o.num), Math.multiplyExact(den, o.den))

    public operator fun times(k: Long): Rational = of(Math.multiplyExact(num, k), den)

    public operator fun times(k: Int): Rational = times(k.toLong())

    public operator fun div(o: Rational): Rational {
        require(o.num != 0L) { "division by zero" }
        return of(Math.multiplyExact(num, o.den), Math.multiplyExact(den, o.num))
    }

    public operator fun div(k: Long): Rational = div(of(k))

    override fun compareTo(other: Rational): Int =
        Math.multiplyExact(num, other.den).compareTo(Math.multiplyExact(other.num, den))

    public fun toDouble(): Double = num.toDouble() / den.toDouble()

    override fun equals(other: Any?): Boolean = other is Rational && other.num == num && other.den == den

    override fun hashCode(): Int = 31 * num.hashCode() + den.hashCode()

    /** Same text as Python's `str(Fraction)`: "3" or "3/2". */
    override fun toString(): String = if (den == 1L) "$num" else "$num/$den"

    public companion object {
        public val ZERO: Rational = Rational(0, 1)
        public val ONE: Rational = Rational(1, 1)

        public fun of(n: Long, d: Long = 1): Rational {
            require(d != 0L) { "zero denominator" }
            if (n == 0L) return ZERO
            val g = gcd(abs(n), abs(d))
            val sign = if (d < 0) -1 else 1
            return Rational(sign * n / g, sign * d / g)
        }

        public fun of(n: Int, d: Int = 1): Rational = of(n.toLong(), d.toLong())

        private tailrec fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)
    }
}
