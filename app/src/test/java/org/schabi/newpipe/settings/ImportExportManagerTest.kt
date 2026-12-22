package org.schabi.newpipe.settings

import android.content.SharedPreferences
import com.grack.nanojson.JsonParser
import java.io.File
import java.io.IOException
import java.io.ObjectInputStream
import java.nio.ByteBuffer
import java.nio.file.Paths
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.inputStream
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.Mockito.anyBoolean
import org.mockito.Mockito.anyInt
import org.mockito.Mockito.anyString
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.Mockito.withSettings
import org.mockito.junit.MockitoJUnitRunner
import org.schabi.newpipe.settings.export.BackupFileLocator
import org.schabi.newpipe.settings.export.ImportExportManager
import org.schabi.newpipe.streams.io.StoredFileHelper
import us.shandian.giga.io.FileStream

@RunWith(MockitoJUnitRunner::class)
class ImportExportManagerTest {

    companion object {
        private val classloader = ImportExportManager::class.java.classLoader!!
    }

    private lateinit var fileLocator: BackupFileLocator
    private lateinit var storedFileHelper: StoredFileHelper

    @Before
    fun setupFileLocator() {
        fileLocator = Mockito.mock(BackupFileLocator::class.java, withSettings().stubOnly())
        storedFileHelper = Mockito.mock(StoredFileHelper::class.java, withSettings().stubOnly())
    }

    @Test
    fun `The settings must be exported successfully in the correct format`() {
        val db = Paths.get(classloader.getResource("settings/newpipe.db")!!.toURI())
        `when`(fileLocator.db).thenReturn(db)

        val expectedPreferences = mapOf("such pref" to "much wow")
        val sharedPreferences =
            Mockito.mock(SharedPreferences::class.java, withSettings().stubOnly())
        `when`(sharedPreferences.all).thenReturn(expectedPreferences)

        val output = File.createTempFile("newpipe_", "")
        `when`(storedFileHelper.openAndTruncateStream()).thenReturn(FileStream(output))
        ImportExportManager(fileLocator).exportDatabase(sharedPreferences, storedFileHelper)

        val zipFile = ZipFile(output)
        val entries = zipFile.entries().toList()
        assertEquals(3, entries.size)

        zipFile.getInputStream(entries.first { it.name == "newpipe.db" }).use { actual ->
            db.inputStream().use { expected ->
                assertEquals(expected.reader().readText(), actual.reader().readText())
            }
        }

        zipFile.getInputStream(entries.first { it.name == "newpipe.settings" }).use { actual ->
            val actualPreferences = ObjectInputStream(actual).readObject()
            assertEquals(expectedPreferences, actualPreferences)
        }

        zipFile.getInputStream(entries.first { it.name == "preferences.json" }).use { actual ->
            val actualPreferences = JsonParser.`object`().from(actual)
            assertEquals(expectedPreferences, actualPreferences)
        }
    }

    @Test
    fun `Ensuring db directory existence must work`() {
        val path = createTempDirectory("newpipe_") / BackupFileLocator.FILE_NAME_DB
        Assume.assumeTrue(path.parent.deleteIfExists())
        `when`(fileLocator.db).thenReturn(path)

        ImportExportManager(fileLocator).ensureDbDirectoryExists()
        assertTrue(path.parent.exists())
    }

    @Test
    fun `Ensuring db directory existence must work when the directory already exists`() {
        val path = createTempDirectory("newpipe_") / BackupFileLocator.FILE_NAME_DB
        `when`(fileLocator.db).thenReturn(path)

        ImportExportManager(fileLocator).ensureDbDirectoryExists()
        assertTrue(path.parent.exists())
    }

    @Test
    fun `The database must be extracted from the zip file`() {
        val db = createTempFile("newpipe_", "")
        val dbJournal = createTempFile("newpipe_", "")
        val dbWal = createTempFile("newpipe_", "")
        val dbShm = createTempFile("newpipe_", "")
        `when`(fileLocator.db).thenReturn(db)
        `when`(fileLocator.dbJournal).thenReturn(dbJournal)
        `when`(fileLocator.dbShm).thenReturn(dbShm)
        `when`(fileLocator.dbWal).thenReturn(dbWal)

        val zip = File(classloader.getResource("settings/db_ser_json.zip")?.file!!)
        `when`(storedFileHelper.stream).thenReturn(FileStream(zip))
        val success = ImportExportManager(fileLocator).extractDb(storedFileHelper)

        assertTrue(success)
        assertFalse(dbJournal.exists())
        assertFalse(dbWal.exists())
        assertFalse(dbShm.exists())
        assertTrue("database file size is zero", db.fileSize() > 0)
    }

    @Test
    fun `Extracting the database from an empty zip must not work`() {
        val db = createTempFile("newpipe_", "")
        val dbJournal = createTempFile("newpipe_", "")
        val dbWal = createTempFile("newpipe_", "")
        val dbShm = createTempFile("newpipe_", "")
        `when`(fileLocator.db).thenReturn(db)

        val emptyZip = File(classloader.getResource("settings/nodb_noser_nojson.zip")?.file!!)
        `when`(storedFileHelper.stream).thenReturn(FileStream(emptyZip))
        val success = ImportExportManager(fileLocator).extractDb(storedFileHelper)

        assertFalse(success)
        assertTrue(dbJournal.exists())
        assertTrue(dbWal.exists())
        assertTrue(dbShm.exists())
        assertEquals(0, db.fileSize())
    }

    @Test
    fun `Contains setting must return true if a settings file exists in the zip`() {
        val zip = File(classloader.getResource("settings/db_ser_json.zip")?.file!!)
        `when`(storedFileHelper.stream).thenReturn(FileStream(zip))
        assertTrue(ImportExportManager(fileLocator).exportHasSerializedPrefs(storedFileHelper))
    }

    @Test
    fun `Contains setting must return false if no settings file exists in the zip`() {
        val emptyZip = File(classloader.getResource("settings/nodb_noser_nojson.zip")?.file!!)
        `when`(storedFileHelper.stream).thenReturn(FileStream(emptyZip))
        assertFalse(ImportExportManager(fileLocator).exportHasSerializedPrefs(storedFileHelper))
    }

    @Test
    fun `Preferences must be set from the settings file`() {
        val zip = File(classloader.getResource("settings/db_ser_json.zip")?.file!!)
        `when`(storedFileHelper.stream).thenReturn(FileStream(zip))

        val preferences = Mockito.mock(SharedPreferences::class.java, withSettings().stubOnly())
        val editor = Mockito.mock(SharedPreferences.Editor::class.java)
        `when`(preferences.edit()).thenReturn(editor)
        `when`(editor.commit()).thenReturn(true)

        ImportExportManager(fileLocator).loadSerializedPrefs(storedFileHelper, preferences)

        verify(editor, atLeastOnce()).putBoolean(anyString(), anyBoolean())
        verify(editor, atLeastOnce()).putString(anyString(), anyString())
        verify(editor, atLeastOnce()).putInt(anyString(), anyInt())
    }

    @Test
    fun `Importing preferences with a serialization injected class should fail`() {
        val emptyZip = File(classloader.getResource("settings/db_vulnser_json.zip")?.file!!)
        `when`(storedFileHelper.stream).thenReturn(FileStream(emptyZip))

        val preferences = Mockito.mock(SharedPreferences::class.java, withSettings().stubOnly())

        assertThrows(ClassNotFoundException::class.java) {
            ImportExportManager(fileLocator).loadSerializedPrefs(storedFileHelper, preferences)
        }
    }

    @Test
    fun `The reCAPTCHA cookies must not be exported`() {
        val db = Paths.get(classloader.getResource("settings/newpipe.db")!!.toURI())
        `when`(fileLocator.db).thenReturn(db)
        val sharedPreferences =
            Mockito.mock(SharedPreferences::class.java, withSettings().stubOnly())
        `when`(sharedPreferences.all)
            .thenReturn(mapOf("such pref" to "much wow", "recaptcha_cookies_key" to "secret"))

        val output = File.createTempFile("newpipe_", "")
        `when`(storedFileHelper.openAndTruncateStream()).thenReturn(FileStream(output))
        ImportExportManager(fileLocator).exportDatabase(sharedPreferences, storedFileHelper)

        ZipFile(output).use { zip ->
            val expected = mapOf("such pref" to "much wow")
            zip.getInputStream(zip.getEntry("newpipe.settings")).use {
                assertEquals(expected, ObjectInputStream(it).readObject())
            }
            zip.getInputStream(zip.getEntry("preferences.json")).use {
                assertEquals(expected, JsonParser.`object`().from(it))
            }
        }
    }

    @Test
    fun `Imported cookies must be ignored and long preferences must stay long`() {
        val json = """{"recaptcha_cookies_key":"planted","update_expiry_key":0,"other":0}"""
        val zip = createZip("preferences.json", json.toByteArray())
        `when`(storedFileHelper.stream).thenReturn(FileStream(zip))

        val preferences = Mockito.mock(SharedPreferences::class.java, withSettings().stubOnly())
        val editor = Mockito.mock(SharedPreferences.Editor::class.java)
        `when`(preferences.edit()).thenReturn(editor)
        `when`(editor.commit()).thenReturn(true)

        ImportExportManager(fileLocator).loadJsonPrefs(storedFileHelper, preferences)

        verify(editor, never()).putString(anyString(), anyString())
        verify(editor).putLong("update_expiry_key", 0L)
        verify(editor).putInt("other", 0)
    }

    @Test
    fun `A database of a newer app version must be rejected`() {
        val bytes = validDatabase()
        ByteBuffer.wrap(bytes).putInt(60, 1000) // user_version
        assertDatabaseRejected(bytes)
    }

    @Test
    fun `A truncated database must be rejected`() {
        val bytes = validDatabase()
        assertDatabaseRejected(bytes.copyOf(bytes.size / 2))
    }

    @Test
    fun `A file which is not a database must be rejected`() {
        assertDatabaseRejected(ByteArray(4096))
    }

    private fun validDatabase(): ByteArray {
        val zip = File(classloader.getResource("settings/db_ser_json.zip")?.file!!)
        return ZipFile(zip).use { it.getInputStream(it.getEntry("newpipe.db")).readBytes() }
    }

    /** The current database must be left untouched when the backup is not usable. */
    private fun assertDatabaseRejected(bytes: ByteArray) {
        val db = createTempFile("newpipe_", "")
        db.writeText("current")
        `when`(fileLocator.db).thenReturn(db)
        `when`(storedFileHelper.stream).thenReturn(FileStream(createZip("newpipe.db", bytes)))

        assertThrows(IOException::class.java) {
            ImportExportManager(fileLocator).extractDb(storedFileHelper)
        }
        assertEquals("current", db.readText())
    }

    private fun createZip(entryName: String, content: ByteArray): File {
        val file = File.createTempFile("newpipe_", ".zip")
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry(entryName))
            it.write(content)
            it.closeEntry()
        }
        return file
    }
}
