package com.openminis.app.util

import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

/**
 * Strict accessors for optional typed values in a JSON object.
 *
 * An absent property returns null. A present property with the wrong type or an
 * invalid value throws [IllegalArgumentException], so callers cannot silently
 * coerce malformed input to a default. Integer-valued JSON numbers are accepted
 * only when they are whole and fit in a signed [Int].
 */
object StrictJsonValues {
    /**
     * Returns an optional whole, in-range Int. Numeric strings and fractional or
     * out-of-range numbers are rejected rather than coerced or truncated.
     */
    fun optionalInt(obj: JSONObject, key: String): Int? {
        if (!obj.has(key)) return null

        val value = obj.get(key)
        if (value !is Number) {
            throw IllegalArgumentException("'$key' must be a JSON integer")
        }

        return try {
            when (value) {
                is BigInteger -> value.intValueExact()
                is BigDecimal -> value.intValueExact()
                else -> BigDecimal(value.toString()).intValueExact()
            }
        } catch (_: ArithmeticException) {
            throw IllegalArgumentException("'$key' must be a whole number in Int range")
        } catch (_: NumberFormatException) {
            throw IllegalArgumentException("'$key' must be a whole number in Int range")
        }
    }

    /** Parses a canonical base-10 integer string used by command-line options. */
    fun parseIntegerText(key: String, value: String): Int {
        if (!INTEGER_TEXT.matches(value)) {
            throw IllegalArgumentException("'$key' must be a base-10 integer")
        }
        return value.toIntOrNull()
            ?: throw IllegalArgumentException("'$key' must be an integer in Int range")
    }

    /** Returns an optional actual JSON Boolean; strings and numbers are rejected. */
    fun optionalBoolean(obj: JSONObject, key: String): Boolean? {
        if (!obj.has(key)) return null

        return obj.get(key) as? Boolean
            ?: throw IllegalArgumentException("'$key' must be a JSON boolean")
    }

    private val INTEGER_TEXT = Regex("-?(?:0|[1-9][0-9]*)")
}
