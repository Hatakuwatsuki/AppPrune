package local.appreclaim

import android.content.Context
import androidx.annotation.StringRes

enum class Mode(@get:StringRes val titleRes: Int, @get:StringRes val summaryRes: Int) {
    NORMAL(R.string.mode_normal, R.string.normal_summary),
    SHIZUKU(R.string.mode_shizuku, R.string.shizuku_summary),
    ROOT(R.string.mode_root, R.string.root_summary);

    companion object {
        fun of(name: String?): Mode = entries.firstOrNull { it.name == name } ?: NORMAL
    }
}

/** Persisted user choice. First launch has no stored value and asks once. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var mode: Mode
        get() = Mode.of(prefs.getString("mode", null))
        set(value) { prefs.edit().putString("mode", value.name).apply() }

    val hasMode: Boolean get() = prefs.contains("mode")
}
