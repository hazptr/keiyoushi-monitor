package android.os

import java.util.Locale

// Android's LocaleList; the device's language list is the JVM's default locale alone.
class LocaleList(vararg list: Locale) {
    private val locales: Array<Locale> = arrayOf(*list)

    init {
        require(locales.toSet().size == locales.size) { "list has repeated locales" }
    }

    fun size(): Int = locales.size

    fun isEmpty(): Boolean = locales.isEmpty()

    operator fun get(index: Int): Locale = locales[index]

    fun indexOf(locale: Locale?): Int = locales.indexOf(locale)

    /** The first of these whose language is also in [supportedLocales], else the first supported one. */
    fun getFirstMatch(supportedLocales: Array<String>): Locale? {
        val supported = supportedLocales.map(Locale::forLanguageTag)
        return locales.firstNotNullOfOrNull { l -> supported.firstOrNull { it == l } ?: supported.firstOrNull { it.language == l.language } }
            ?: supported.firstOrNull()
    }

    fun toLanguageTags(): String = locales.joinToString(",") { it.toLanguageTag() }

    override fun equals(other: Any?): Boolean = other is LocaleList && locales.contentEquals(other.locales)

    override fun hashCode(): Int = locales.contentHashCode()

    override fun toString(): String = locales.joinToString(",", "[", "]")

    companion object {
        private var default: LocaleList? = null

        @JvmStatic
        fun getDefault(): LocaleList = default ?: LocaleList(Locale.getDefault())

        @JvmStatic
        fun getAdjustedDefault(): LocaleList = getDefault()

        @JvmStatic
        fun setDefault(locales: LocaleList) {
            require(!locales.isEmpty()) { "locales is empty" }
            default = locales
            Locale.setDefault(locales[0])
        }

        @JvmStatic
        fun getEmptyLocaleList(): LocaleList = LocaleList()

        @JvmStatic
        fun forLanguageTags(list: String?): LocaleList =
            if (list.isNullOrEmpty()) LocaleList() else LocaleList(*list.split(',').map(Locale::forLanguageTag).toTypedArray())
    }
}
