/*
 * SPDX-FileCopyrightText: 2017-2025 NewPipe contributors <https://newpipe.net>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.util

import android.content.Context
import androidx.preference.PreferenceManager
import java.util.regex.Matcher
import org.schabi.newpipe.R
import org.schabi.newpipe.ktx.getStringSafe

object FilenameUtils {
    private const val CHARSET_MOST_SPECIAL = "[\\n\\r|?*<\":\\\\>/']+"
    private const val CHARSET_ONLY_LETTERS_AND_DIGITS = "[^\\w\\d]+"

    // UMTTUBE security: always removed, whatever (possibly imported) charset or replacement
    // character is configured: path separators, NUL and other control characters
    private val ALWAYS_INVALID = Regex("[/\\\\\\u0000-\\u001F\\u007F]")

    // in UTF-8 bytes: leaves room for the extension and suffixes within the 255 byte limit
    private const val MAX_FILENAME_BYTES = 200
    private val SIMPLE_CHARSET = Regex("""^\[\^?[^\]]{1,64}]\+?$""")
    private const val FALLBACK_FILENAME = "download"

    /**
     * #143 #44 #42 #22: make sure that the filename does not contain illegal chars.
     *
     * @param context the context to retrieve strings and preferences from
     * @param title the title to create a filename from
     * @return the filename
     */
    @JvmStatic
    fun createFilename(context: Context, title: String): String {
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)

        val charsetLd = context.getString(R.string.charset_letters_and_digits_value)
        val charsetMs = context.getString(R.string.charset_most_special_value)
        val defaultCharset = context.getString(R.string.default_file_charset_value)

        val replacementChar = sharedPreferences.getStringSafe(
            context.getString(R.string.settings_file_replacement_character_key),
            "_"
        )
        val selectedCharset = sharedPreferences.getStringSafe(
            context.getString(R.string.settings_file_charset_key),
            ""
        ).ifEmpty { defaultCharset }

        val charset = when (selectedCharset) {
            charsetLd -> CHARSET_ONLY_LETTERS_AND_DIGITS
            charsetMs -> CHARSET_MOST_SPECIAL
            else -> selectedCharset // Is the user using a custom charset?
        }

        return createFilename(title, charset, Matcher.quoteReplacement(replacementChar))
    }

    /**
     * Create a valid filename.
     *
     * @param title the title to create a filename from
     * @param invalidCharacters patter matching invalid characters
     * @param replacementChar the replacement
     * @return the filename
     */
    private fun createFilename(
        title: String,
        invalidCharacters: String,
        replacementChar: String
    ): String {
        // a custom charset may come from an imported (untrusted) settings backup: an invalid
        // regex must not crash every download dialog, so fall back to the default charset
        // Only a single character class (like the built-in charsets) is accepted, so that a
        // backup cannot inject a catastrophically backtracking pattern (ReDoS) either.
        val regex = invalidCharacters.takeIf { SIMPLE_CHARSET.matches(it) }
            ?.let { runCatching { it.toRegex() }.getOrNull() }
            ?: CHARSET_MOST_SPECIAL.toRegex()
        val cleaned = title.replace(regex, replacementChar)
            .replace(ALWAYS_INVALID, "_")
        // truncate first, then trim: a cut must never leave a trailing dot or space
        val name = truncateUtf8(cleaned, MAX_FILENAME_BYTES)
            .trim()
            // no hidden files and no "." / ".." (directory traversal)
            .trimStart('.')
            .trimEnd('.', ' ')
        return name.ifEmpty { FALLBACK_FILENAME }
    }

    /**
     * Cut [text] to at most [maxBytes] UTF-8 bytes (file systems limit names to 255 bytes, not
     * characters) without splitting a surrogate pair.
     */
    private fun truncateUtf8(text: String, maxBytes: Int): String {
        var bytes = 0
        var end = 0
        while (end < text.length) {
            val codePoint = text.codePointAt(end)
            val size = when {
                codePoint < 0x80 -> 1
                codePoint < 0x800 -> 2
                codePoint < 0x10000 -> 3
                else -> 4
            }
            if (bytes + size > maxBytes) break
            bytes += size
            end += Character.charCount(codePoint)
        }
        return text.substring(0, end)
    }
}
