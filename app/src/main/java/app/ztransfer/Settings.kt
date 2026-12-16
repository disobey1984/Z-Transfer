package app.ztransfer

import android.content.Context
import android.os.Build
import app.ztransfer.camera.CameraNames
import app.ztransfer.ptp.hexToBytes
import app.ztransfer.ptp.toHex
import java.security.SecureRandom

class Settings(ctx: Context) {
    private val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Our PTP/IP identity. The camera remembers it after pairing, so it must never change. */
    private var cachedGuid: ByteArray? = null

    val guid: ByteArray
        @Synchronized get() {
            cachedGuid?.let { return it.copyOf() }
            val s = sp.getString("guid", null)
            val g = if (s != null && s.length == 32) hexToBytes(s) else {
                val b = ByteArray(16)
                SecureRandom().nextBytes(b)
                sp.edit().putString("guid", b.toHex()).commit()
                b
            }
            cachedGuid = g
            return g.copyOf()
        }

    /** Name shown on the camera for this device (ASCII only). */
    val friendlyName: String
        get() {
            val model = (Build.MODEL ?: "Android").filter { it.code in 32..126 }
            return ("Z-Transfer " + model).take(32)
        }

    var ssid: String
        get() = sp.getString("ssid", "") ?: ""
        set(v) = sp.edit().putString("ssid", v.trim()).apply()

    var password: String
        get() = sp.getString("password", "") ?: ""
        set(v) = sp.edit().putString("password", v).apply()

    var host: String
        get() = sp.getString("host", DEFAULT_HOST)?.ifBlank { DEFAULT_HOST } ?: DEFAULT_HOST
        set(v) = sp.edit().putString("host", v.trim()).apply()

    var cameraFilter: Int
        get() = sp.getInt("camFilter", 0)
        set(v) = sp.edit().putInt("camFilter", v).apply()

    var onlyNew: Boolean
        get() = sp.getBoolean("onlyNew", false)
        set(v) = sp.edit().putBoolean("onlyNew", v).apply()

    var galleryFilter: Int
        get() = sp.getInt("galFilter", 0)
        set(v) = sp.edit().putInt("galFilter", v).apply()

    var helpShown: Boolean
        get() = sp.getBoolean("helpShown", false)
        set(v) = sp.edit().putBoolean("helpShown", v).apply()

    var permissionsAsked: Boolean
        get() = sp.getBoolean("permsAsked", false)
        set(v) = sp.edit().putBoolean("permsAsked", v).apply()

    /** 0 = follow the system, 1 = light, 2 = dark */
    var themeMode: Int
        get() = sp.getInt(KEY_THEME, 0)
        set(v) = sp.edit().putInt(KEY_THEME, v).apply()

    /** Pure black instead of dark gray whenever the app is dark (OLED). */
    var trueBlack: Boolean
        get() = sp.getBoolean("trueBlack", false)
        set(v) = sp.edit().putBoolean("trueBlack", v).apply()

    /** DCIM sub-folders this app has written to, one per camera model (always includes the pre-1.5 folder). */
    val folders: Set<String>
        @Synchronized get() {
            val s = HashSet<String>(sp.getStringSet("folders", null) ?: emptySet())
            s.add(CameraNames.LEGACY_FOLDER)
            return s
        }

    @Synchronized
    fun addFolder(folder: String) {
        val s = HashSet<String>(sp.getStringSet("folders", null) ?: emptySet())
        if (s.add(folder)) sp.edit().putStringSet("folders", s).apply()
    }

    fun isPaired(key: String): Boolean = sp.getBoolean("paired_$key", false)

    fun setPaired(key: String, paired: Boolean) {
        sp.edit().putBoolean("paired_$key", paired).apply()
    }

    fun clearPairings() {
        val e = sp.edit()
        for (k in sp.all.keys) if (k.startsWith("paired_")) e.remove(k)
        e.apply()
    }

    companion object {
        const val DEFAULT_HOST = "192.168.1.1"
        const val PREFS = "settings"
        const val KEY_THEME = "themeMode"
    }
}
