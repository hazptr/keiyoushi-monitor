package androidx.preference

// Preference screens are not supported (see README); the listener types exist so a source that keeps one in a property loads.
open class Preference {
    fun interface OnPreferenceChangeListener {
        fun onPreferenceChange(preference: Preference, newValue: Any?): Boolean
    }

    fun interface OnPreferenceClickListener {
        fun onPreferenceClick(preference: Preference): Boolean
    }
}
