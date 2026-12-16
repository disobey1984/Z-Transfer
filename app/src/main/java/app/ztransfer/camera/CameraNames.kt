package app.ztransfer.camera

import java.util.Locale

/**
 * Turns the camera's PTP identification (DeviceInfo manufacturer + model) into a display name and
 * the name of its download folder in DCIM. Pure Kotlin, unit-tested on the JVM.
 *
 *   "Nikon Corporation" + "Z50_2" -> display "Nikon Z50 II", folder "Nikon Z50II"
 *   "Nikon Corporation" + "Z 6_3" -> display "Nikon Z6 III", folder "Nikon Z6III"
 *   "Nikon Corporation" + "Z f"   -> display "Nikon Zf",     folder "Nikon Zf"
 */
object CameraNames {
    /** The folder every download went to before 1.5. The Z50 II maps to it, so nothing moves. */
    const val LEGACY_FOLDER = "Nikon Z50II"

    /** Used when the camera does not tell its name. */
    const val FALLBACK_FOLDER = "Z-Transfer"

    /** "Nikon Corporation" -> "Nikon", "NIKON" -> "Nikon". */
    fun maker(manufacturer: String): String {
        val w = manufacturer.trim().split(' ', ',').firstOrNull { it.isNotEmpty() } ?: return ""
        return w.substring(0, 1).uppercase(Locale.ROOT) + w.substring(1).lowercase(Locale.ROOT)
    }

    /** Model without the maker and spaces, plus the roman numeral of a "_2"/"_3" suffix. */
    private fun split(model: String, maker: String): Pair<String, String> {
        var m = model.trim()
        if (maker.isNotEmpty() && m.startsWith(maker, ignoreCase = true)) m = m.substring(maker.length)
        m = m.replace(" ", "")
        var roman = ""
        if (m.length >= 3 && m[m.length - 2] == '_' && m.last() in '2'..'9') {
            roman = ROMAN[m.last() - '0']
            m = m.substring(0, m.length - 2)
        }
        return Pair(clean(m.replace("_", "")), roman)
    }

    fun display(manufacturer: String, model: String): String {
        val maker = maker(manufacturer)
        val (base, roman) = split(model, maker)
        if (base.isEmpty()) return clean(maker)
        return clean(listOf(maker, base, roman).filter { it.isNotEmpty() }.joinToString(" "))
    }

    fun folder(manufacturer: String, model: String): String {
        val maker = maker(manufacturer)
        val (base, roman) = split(model, maker)
        val name = clean(listOf(maker, base + roman).filter { it.isNotEmpty() }.joinToString(" "))
        return if (base.isEmpty() || name.isEmpty()) FALLBACK_FOLDER else name.take(40).trim()
    }

    /**
     * Keeps letters, digits, spaces and "-" "." "(" ")": nothing that breaks a folder name or
     * acts as a wildcard in MediaStore queries ("%" and "_").
     */
    private fun clean(s: String): String {
        val b = StringBuilder()
        for (ch in s) {
            if (Character.isLetterOrDigit(ch) || ch == ' ' || ch == '-' || ch == '.' || ch == '(' || ch == ')') b.append(ch)
        }
        return b.toString().replace(Regex(" +"), " ").trim().trimStart('.')
    }

    private val ROMAN = arrayOf("", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX")
}
