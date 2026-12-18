package org.schabi.newpipe.settings.export

import android.content.SharedPreferences
import com.grack.nanojson.JsonParser
import com.grack.nanojson.JsonParserException
import com.grack.nanojson.JsonWriter
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.ObjectOutputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.zip.ZipOutputStream
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteIfExists
import org.schabi.newpipe.streams.io.SharpOutputStream
import org.schabi.newpipe.streams.io.StoredFileHelper
import org.schabi.newpipe.util.ZipHelper

class ImportExportManager(private val fileLocator: BackupFileLocator) {
    companion object {
        /**
         * UMTTUBE security: keys that must never be taken from an (untrusted) backup file.
         * The download directories are device specific (SAF permissions do not transfer) and an
         * attacker supplied backup could otherwise redirect downloads to arbitrary locations.
         * The current values are kept instead.
         * Must match download_path_video_key / download_path_audio_key in settings_keys.xml.
         */
        private val DEVICE_SPECIFIC_KEYS = setOf("download_path", "download_path_audio")

        // a backup database bigger than this is rejected (protects against zip bombs)
        private const val MAX_IMPORTED_DB_SIZE = 1024L * 1024L * 1024L
        private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

        const val TAG = "ImportExportManager"
    }

    /**
     * Exports given [SharedPreferences] to the file in given outputPath.
     * It also creates the file.
     */
    @Throws(Exception::class)
    fun exportDatabase(preferences: SharedPreferences, file: StoredFileHelper) {
        // truncate the file before writing to it, otherwise if the new content is smaller than the
        // previous file size, the file will retain part of the previous content and be corrupted
        ZipOutputStream(SharpOutputStream(file.openAndTruncateStream()).buffered()).use { outZip ->
            // add the database
            val name = BackupFileLocator.FILE_NAME_DB
            ZipHelper.addFileToZip(outZip, name, fileLocator.db)

            // add the legacy vulnerable serialized preferences (will be removed in the future)
            ZipHelper.addFileToZip(
                outZip,
                BackupFileLocator.FILE_NAME_SERIALIZED_PREFS
            ) { byteOutput ->
                ObjectOutputStream(byteOutput).use { output ->
                    output.writeObject(preferences.all)
                    output.flush()
                }
            }

            // add the JSON preferences
            ZipHelper.addFileToZip(
                outZip,
                BackupFileLocator.FILE_NAME_JSON_PREFS
            ) { byteOutput ->
                JsonWriter
                    .indent("")
                    .on(byteOutput)
                    .`object`(preferences.all)
                    .done()
            }
        }
    }

    /**
     * Tries to create database directory if it does not exist.
     */
    @Throws(IOException::class)
    fun ensureDbDirectoryExists() {
        fileLocator.db.createParentDirectories()
    }

    /**
     * Extracts the database from the given file to the app's database directory.
     * The current app's database will be overwritten.
     * @param file the .zip file to extract the database from
     * @return true if the database was successfully extracted, false otherwise
     */
    fun extractDb(file: StoredFileHelper): Boolean {
        val name = BackupFileLocator.FILE_NAME_DB
        val db = fileLocator.db
        // UMTTUBE: extract to a temporary file first and validate it, so that a corrupt or
        // truncated backup (or a failure in the middle of the copy) can never destroy the
        // user's current database. Only a complete, valid SQLite file replaces it.
        val tmp = db.resolveSibling("${db.fileName}.import.tmp")
        try {
            val found = ZipHelper.extractFileFromZip(file, name) { input ->
                Files.newOutputStream(tmp).use { output -> copyLimited(input, output) }
            }
            if (!found) {
                return false
            }

            if (!hasSqliteHeader(tmp)) {
                throw IOException("The backup does not contain a valid database")
            }

            try {
                Files.move(
                    tmp,
                    db,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp, db, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            tmp.deleteIfExists()
        }

        fileLocator.dbJournal.deleteIfExists()
        fileLocator.dbWal.deleteIfExists()
        fileLocator.dbShm.deleteIfExists()
        return true
    }

    private fun copyLimited(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_IMPORTED_DB_SIZE) {
                throw IOException("The database in the backup is too big")
            }
            output.write(buffer, 0, read)
        }
    }

    private fun hasSqliteHeader(path: Path): Boolean {
        val header = ByteArray(SQLITE_HEADER.size)
        var read = 0
        Files.newInputStream(path).use { input ->
            // no readNBytes(): it needs API 33
            while (read < header.size) {
                val n = input.read(header, read, header.size - read)
                if (n < 0) break
                read += n
            }
        }
        return read == header.size && header.contentEquals(SQLITE_HEADER)
    }

    @Deprecated(
        "Serializing preferences with Java's ObjectOutputStream is vulnerable to injections",
        replaceWith = ReplaceWith("exportHasJsonPrefs")
    )
    fun exportHasSerializedPrefs(zipFile: StoredFileHelper): Boolean {
        return ZipHelper.zipContainsFile(zipFile, BackupFileLocator.FILE_NAME_SERIALIZED_PREFS)
    }

    fun exportHasJsonPrefs(zipFile: StoredFileHelper): Boolean {
        return ZipHelper.zipContainsFile(zipFile, BackupFileLocator.FILE_NAME_JSON_PREFS)
    }

    /**
     * Remove all shared preferences from the app and load the preferences supplied to the manager.
     */
    @Deprecated(
        "Serializing preferences with Java's ObjectOutputStream is vulnerable to injections",
        replaceWith = ReplaceWith("loadJsonPrefs")
    )
    @Throws(IOException::class, ClassNotFoundException::class)
    fun loadSerializedPrefs(zipFile: StoredFileHelper, preferences: SharedPreferences) {
        ZipHelper.extractFileFromZip(zipFile, BackupFileLocator.FILE_NAME_SERIALIZED_PREFS) {
            PreferencesObjectInputStream(it).use { input ->
                // never trust the shape of the deserialized object: non-String keys are dropped
                val map = input.readObject() as? Map<*, *>
                    ?: throw IOException("Serialized preferences are not a map")
                val entries = map
                    .entries.mapNotNull { (key, value) -> (key as? String)?.let { it to value } }

                val editor = preferences.edit()
                val current = currentValues(preferences)
                val kept = deviceSpecificValues(preferences)
                editor.clear()
                kept.forEach { (key, value) -> editor.putString(key, value) }

                for ((key, value) in entries) {
                    if (key in DEVICE_SPECIFIC_KEYS) continue
                    putTyped(editor, key, value, current[key])
                }

                if (!editor.commit()) {
                    throw IOException("Unable to commit loadSerializedPrefs")
                }
            }
        }.let { fileExists ->
            if (!fileExists) {
                throw FileNotFoundException(BackupFileLocator.FILE_NAME_SERIALIZED_PREFS)
            }
        }
    }

    /**
     * Remove all shared preferences from the app and load the preferences supplied to the manager.
     */
    @Throws(IOException::class, JsonParserException::class)
    fun loadJsonPrefs(zipFile: StoredFileHelper, preferences: SharedPreferences) {
        ZipHelper.extractFileFromZip(zipFile, BackupFileLocator.FILE_NAME_JSON_PREFS) {
            val jsonObject = JsonParser.`object`().from(it)

            val editor = preferences.edit()
            val current = currentValues(preferences)
            val kept = deviceSpecificValues(preferences)
            editor.clear()
            kept.forEach { (key, value) -> editor.putString(key, value) }

            for ((key, value) in jsonObject) {
                if (key in DEVICE_SPECIFIC_KEYS) continue
                putTyped(editor, key, value, current[key])
            }

            if (!editor.commit()) {
                throw IOException("Unable to commit loadJsonPrefs")
            }
        }.let { fileExists ->
            if (!fileExists) {
                throw FileNotFoundException(BackupFileLocator.FILE_NAME_JSON_PREFS)
            }
        }
    }

    private fun currentValues(preferences: SharedPreferences): Map<String, Any?> = runCatching { preferences.all }.getOrNull().orEmpty()

    /**
     * UMTTUBE security: write an imported value only with a type compatible with the value the
     * app currently stores under that key. The app reads every key with a typed getter
     * (getInt, getString...), so a backup putting e.g. a String where an Int is expected would
     * otherwise crash the app on every start (ClassCastException) until its data is cleared.
     * Keys unknown to this installation are written with the backup's own type.
     */
    private fun putTyped(
        editor: SharedPreferences.Editor,
        key: String,
        value: Any?,
        current: Any?
    ) {
        when (current) {
            null -> when (value) {
                is Boolean -> editor.putBoolean(key, value)

                is Int -> editor.putInt(key, value)

                is Long -> editor.putLong(key, value)

                // nanojson parses decimal numbers as Double: float prefs were dropped before
                is Float, is Double -> editor.putFloat(key, (value as Number).toFloat())

                is String -> editor.putString(key, value)

                is Iterable<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            }

            is Boolean -> if (value is Boolean) editor.putBoolean(key, value)

            is Int -> if (value is Int) editor.putInt(key, value)

            is Long -> if (value is Int || value is Long) {
                editor.putLong(key, (value as Number).toLong())
            }

            is Float -> if (value is Number) editor.putFloat(key, value.toFloat())

            is String -> if (value is String) editor.putString(key, value)

            is Set<*> -> if (value is Iterable<*>) {
                editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
    }

    private fun deviceSpecificValues(preferences: SharedPreferences): List<Pair<String, String>> = DEVICE_SPECIFIC_KEYS.mapNotNull { key ->
        runCatching { preferences.getString(key, null) }.getOrNull()?.let { key to it }
    }
}
