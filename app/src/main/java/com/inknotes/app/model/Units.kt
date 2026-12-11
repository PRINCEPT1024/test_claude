package com.inknotes.app.model

/**
 * Unit conversions written like "5 km to miles", "72 °F in C" or "3.5 kg = ? lb".
 */
object Units {

    enum class Kind { LENGTH, MASS, VOLUME, TIME, SPEED, AREA, TEMPERATURE, DATA, ENERGY }

    /** [factor] converts one of this unit to the kind's base unit (temperature is special). */
    data class Unit(val symbol: String, val kind: Kind, val factor: Double)

    private val table = ArrayList<Pair<List<String>, Unit>>()

    private fun u(kind: Kind, factor: Double, symbol: String, vararg names: String) {
        table += (listOf(symbol) + names) to Unit(symbol, kind, factor)
    }

    init {
        val L = Kind.LENGTH
        u(L, 1e-9, "nm", "nanometer", "nanometers", "nanometre", "nanometres")
        u(L, 1e-6, "µm", "um", "micrometer", "micrometers", "micron", "microns")
        u(L, 1e-3, "mm", "millimeter", "millimeters", "millimetre", "millimetres")
        u(L, 1e-2, "cm", "centimeter", "centimeters", "centimetre", "centimetres")
        u(L, 1.0, "m", "meter", "meters", "metre", "metres")
        u(L, 1e3, "km", "kilometer", "kilometers", "kilometre", "kilometres")
        u(L, 0.0254, "in", "inch", "inches", "\"")
        u(L, 0.3048, "ft", "foot", "feet", "'")
        u(L, 0.9144, "yd", "yard", "yards")
        u(L, 1609.344, "mi", "mile", "miles")
        u(L, 1852.0, "nmi", "nautical mile", "nautical miles")

        val M = Kind.MASS
        u(M, 1e-6, "mg", "milligram", "milligrams")
        u(M, 1e-3, "g", "gram", "grams", "gm")
        u(M, 1.0, "kg", "kilogram", "kilograms", "kilo", "kilos")
        u(M, 1000.0, "t", "tonne", "tonnes", "metric ton", "metric tons")
        u(M, 0.028349523125, "oz", "ounce", "ounces")
        u(M, 0.45359237, "lb", "lbs", "pound", "pounds")
        u(M, 6.35029318, "st", "stone", "stones")

        val V = Kind.VOLUME
        u(V, 1e-3, "ml", "mL", "milliliter", "milliliters", "millilitre", "millilitres", "cc", "cm3")
        u(V, 1e-2, "cl", "centiliter", "centiliters", "centilitre", "centilitres")
        u(V, 1.0, "L", "l", "liter", "liters", "litre", "litres")
        u(V, 1000.0, "m³", "m3", "cubic meter", "cubic meters", "cubic metre", "cubic metres")
        u(V, 3.785411784, "gal", "gallon", "gallons")
        u(V, 0.946352946, "qt", "quart", "quarts")
        u(V, 0.473176473, "pt", "pint", "pints")
        u(V, 0.2365882365, "cup", "cups")
        u(V, 0.0295735295625, "fl oz", "floz", "fluid ounce", "fluid ounces")
        u(V, 0.01478676478125, "tbsp", "tablespoon", "tablespoons")
        u(V, 0.00492892159375, "tsp", "teaspoon", "teaspoons")

        val T = Kind.TIME
        u(T, 1e-3, "ms", "millisecond", "milliseconds")
        u(T, 1.0, "s", "sec", "secs", "second", "seconds")
        u(T, 60.0, "min", "mins", "minute", "minutes")
        u(T, 3600.0, "h", "hr", "hrs", "hour", "hours")
        u(T, 86400.0, "day", "days", "d")
        u(T, 604800.0, "week", "weeks", "wk")
        u(T, 31557600.0, "year", "years", "yr", "yrs")

        val S = Kind.SPEED
        u(S, 1.0, "m/s", "mps", "meters per second", "metres per second")
        u(S, 1 / 3.6, "km/h", "kmh", "kph", "kmph", "km per hour")
        u(S, 0.44704, "mph", "mi/h", "miles per hour")
        u(S, 0.3048, "ft/s", "fps", "feet per second")
        u(S, 1852.0 / 3600.0, "kn", "knot", "knots", "kt")

        val A = Kind.AREA
        u(A, 1e-6, "mm²", "mm2", "sq mm")
        u(A, 1e-4, "cm²", "cm2", "sq cm")
        u(A, 1.0, "m²", "m2", "sq m", "square meter", "square meters", "square metre", "square metres")
        u(A, 1e6, "km²", "km2", "sq km", "square kilometer", "square kilometers", "square kilometre", "square kilometres")
        u(A, 1e4, "ha", "hectare", "hectares")
        u(A, 4046.8564224, "acre", "acres", "ac")
        u(A, 0.09290304, "ft²", "ft2", "sq ft", "square foot", "square feet")
        u(A, 0.00064516, "in²", "in2", "sq in", "square inch", "square inches")
        u(A, 2589988.110336, "mi²", "mi2", "sq mi", "square mile", "square miles")

        val TE = Kind.TEMPERATURE
        u(TE, 0.0, "°C", "c", "°c", "celsius", "centigrade", "degc", "degrees c", "degrees celsius")
        u(TE, 0.0, "°F", "f", "°f", "fahrenheit", "degf", "degrees f", "degrees fahrenheit")
        u(TE, 0.0, "K", "k", "kelvin", "kelvins")

        val D = Kind.DATA
        u(D, 1.0, "B", "byte", "bytes")
        u(D, 1e3, "KB", "kb", "kilobyte", "kilobytes")
        u(D, 1e6, "MB", "mb", "megabyte", "megabytes")
        u(D, 1e9, "GB", "gb", "gigabyte", "gigabytes")
        u(D, 1e12, "TB", "tb", "terabyte", "terabytes")
        u(D, 1024.0, "KiB", "kib")
        u(D, 1048576.0, "MiB", "mib")
        u(D, 1073741824.0, "GiB", "gib")

        val E = Kind.ENERGY
        u(E, 1.0, "J", "joule", "joules")
        u(E, 1e3, "kJ", "kj", "kilojoule", "kilojoules")
        u(E, 4.184, "cal", "calorie", "calories")
        u(E, 4184.0, "kcal", "kilocalorie", "kilocalories", "Cal")
        u(E, 3600.0, "Wh", "wh", "watt hour", "watt hours")
        u(E, 3.6e6, "kWh", "kwh", "kilowatt hour", "kilowatt hours")
    }

    /** Find a unit by symbol or name (exact case first, so "B" bytes and "Cal" kcal work). */
    fun find(name: String): Unit? {
        val n = name.trim().replace(Regex("\\s+"), " ")
        if (n.isEmpty()) return null
        table.firstOrNull { (names, _) -> n in names }?.let { return it.second }
        val lower = n.lowercase()
        return table.firstOrNull { (names, _) -> names.any { it.lowercase() == lower } }?.second
    }

    class Conversion(val value: Double, val from: Unit, val to: Unit, val result: Double, val steps: List<String>) {
        val answer: String get() = "${MathEngine.fmt(value)} ${from.symbol} = ${MathEngine.fmt(result)} ${to.symbol}"
    }

    private val NUMBER = Regex("^\\s*(-?\\d+(?:[.,]\\d+)?)\\s*(.+)$")
    private val SEPARATOR = Regex("\\s+(?:to|in|into|as)\\s+|\\s*(?:->|→|=)\\s*", RegexOption.IGNORE_CASE)

    /** "5 km to mi" -> a conversion, or null if [text] isn't one. */
    fun parse(text: String): Conversion? {
        val m = NUMBER.find(text.replace('−', '-')) ?: return null
        val value = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val rest = m.groupValues[2].trim { it == '?' || it == '=' || it.isWhitespace() }
        // Try each separator: "12 in to cm" splits at "to", not at the unit "in".
        for (sep in SEPARATOR.findAll(rest)) {
            val from = find(rest.substring(0, sep.range.first)) ?: continue
            val to = find(rest.substring(sep.range.last + 1).trim { it == '?' || it == '=' || it.isWhitespace() }) ?: continue
            if (from.kind != to.kind) continue
            return convert(value, from, to)
        }
        return null
    }

    fun convert(value: Double, from: Unit, to: Unit): Conversion {
        val fmt = MathEngine::fmt
        if (from.kind == Kind.TEMPERATURE) {
            val c = when (from.symbol) { "°F" -> (value - 32) * 5 / 9; "K" -> value - 273.15; else -> value }
            val r = when (to.symbol) { "°F" -> c * 9 / 5 + 32; "K" -> c + 273.15; else -> c }
            val steps = ArrayList<String>()
            if (from.symbol == "°F") steps += "°C = (°F − 32) × 5/9 = (${fmt(value)} − 32) × 5/9 = ${fmt(c)} °C"
            if (from.symbol == "K") steps += "°C = K − 273.15 = ${fmt(value)} − 273.15 = ${fmt(c)} °C"
            if (to.symbol == "°F") steps += "°F = °C × 9/5 + 32 = ${fmt(c)} × 9/5 + 32 = ${fmt(r)} °F"
            if (to.symbol == "K") steps += "K = °C + 273.15 = ${fmt(c)} + 273.15 = ${fmt(r)} K"
            return Conversion(value, from, to, r, steps)
        }
        val ratio = from.factor / to.factor
        val r = value * ratio
        val steps = listOf(
            "1 ${from.symbol} = ${fmt(ratio)} ${to.symbol}",
            "${fmt(value)} × ${fmt(ratio)} = ${fmt(r)} ${to.symbol}",
        )
        return Conversion(value, from, to, r, steps)
    }
}
