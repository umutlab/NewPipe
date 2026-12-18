package org.schabi.newpipe.util.urlfinder

import java.util.regex.Pattern

class UrlFinder {
    companion object {
        private const val MAX_INPUT_LENGTH = 8192

        private val WEB_URL_WITH_PROTOCOL = Pattern.compile(PatternsCompat.WEB_URL_WITH_PROTOCOL)

        /**
         * @return the first url found in the input, null otherwise.
         */
        @JvmStatic
        fun firstUrlFromInput(input: String?): String? {
            if (input.isNullOrEmpty()) {
                return null
            }

            // bound the work done on (untrusted) shared text, which runs on the main thread
            val matcher = WEB_URL_WITH_PROTOCOL.matcher(input.take(MAX_INPUT_LENGTH))

            if (matcher.find()) {
                return matcher.group()
            }

            return null
        }
    }
}
