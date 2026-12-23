package android.graphics

import java.awt.Font
import java.io.File

/**
 * Identity plus an optional AWT font. android.text.StaticLayout (the shim) draws with it: DEFAULT_BOLD
 * is bold, MONOSPACE/SERIF map to the AWT logical fonts, everything else is AWT's sans-serif.
 */
class Typeface private constructor(val awtFont: Font?) {
    companion object {
        const val NORMAL = 0
        const val BOLD = 1
        const val ITALIC = 2
        const val BOLD_ITALIC = 3

        // @JvmField: Android's Typeface.DEFAULT etc. are real static fields (getstatic in compiled
        // extensions), not a getter method; a plain `val` here would be a NoSuchFieldError.
        @JvmField val DEFAULT = Typeface(null)
        @JvmField val DEFAULT_BOLD = Typeface(null)
        @JvmField val MONOSPACE = Typeface(null)
        @JvmField val SANS_SERIF = Typeface(null)
        @JvmField val SERIF = Typeface(null)

        /** [family] in another style; android's style bits are AWT's. */
        @JvmStatic
        fun create(family: Typeface?, style: Int): Typeface {
            val base = family?.awtFont ?: when (family) {
                MONOSPACE -> Font(Font.MONOSPACED, Font.PLAIN, 1)
                SERIF -> Font(Font.SERIF, Font.PLAIN, 1)
                else -> Font(Font.SANS_SERIF, Font.PLAIN, 1)
            }
            return Typeface(base.deriveFont(style))
        }

        @JvmStatic
        fun create(familyName: String?, style: Int): Typeface = create(
            when (familyName) { "monospace" -> MONOSPACE; "serif" -> SERIF; else -> SANS_SERIF },
            style,
        )

        @JvmStatic
        fun createFromAsset(assetManager: Any?, path: String): Typeface = DEFAULT
        @JvmStatic
        fun createFromFile(path: String): Typeface = createFromFile(File(path))
        @JvmStatic
        fun createFromFile(file: File): Typeface = try {
            Typeface(Font.createFont(Font.TRUETYPE_FONT, file))
        } catch (_: Exception) {
            DEFAULT
        }
    }
}
