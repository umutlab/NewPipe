package us.shandian.giga.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.schabi.newpipe.streams.io.StoredFileHelper;

import java.io.File;
import java.io.IOException;

import us.shandian.giga.get.DownloadMission;
import us.shandian.giga.util.Utility;

public class DownloadManagerTest {
    private static final String MISSION = "1234.giga";

    private Context context;
    private File privateDir;
    private File externalDir;
    private File marker;
    private File download;

    @Before
    public void setup() throws IOException {
        context = ApplicationProvider.getApplicationContext();
        privateDir = new File(context.getFilesDir(), "pending_downloads");
        externalDir = context.getExternalFilesDir("pending_downloads");
        assertNotNull(externalDir);
        marker = new File(context.getFilesDir(), "pending_downloads.migrated");
        download = new File(context.getExternalFilesDir(null), "download.mp4");
        cleanUp();
        assertTrue(download.createNewFile());
    }

    @After
    public void cleanUp() {
        new File(privateDir, MISSION).delete();
        new File(externalDir, MISSION).delete();
        marker.delete();
        download.delete();
    }

    private DownloadManager createManager() {
        return new DownloadManager(context, new Handler(Looper.getMainLooper()), null, null);
    }

    private void writeExternalMission(final File target) throws IOException {
        final StoredFileHelper storage = new StoredFileHelper(context, null,
                Uri.fromFile(target), DownloadManager.TAG_VIDEO);
        final DownloadMission mission = new DownloadMission(
                new String[]{"https://example.com/video"}, storage, 'v', null);
        Utility.writeToFile(new File(externalDir, MISSION), mission);
        assertTrue(new File(externalDir, MISSION).exists());
    }

    @Test
    public void missionsAreMovedToPrivateStorage() throws IOException {
        writeExternalMission(download);

        createManager();

        assertTrue(marker.exists());
        assertFalse(new File(externalDir, MISSION).exists());
        final DownloadMission mission = Utility.readFromFile(new File(privateDir, MISSION));
        assertNotNull(mission);
        assertEquals("https://example.com/video", mission.urls[0]);
        assertTrue(download.exists());
    }

    @Test
    public void missionsPointingToPrivateFilesAreIgnored() throws IOException {
        final File secret = new File(context.getFilesDir(), "secret");
        assertTrue(secret.exists() || secret.createNewFile());
        try {
            writeExternalMission(secret);

            createManager();

            assertFalse(new File(privateDir, MISSION).exists());
            assertTrue(secret.exists());
        } finally {
            secret.delete();
        }
    }

    @Test
    public void externalMissionsAreIgnoredAfterTheMigration() throws IOException {
        createManager();
        assertTrue(marker.exists());
        writeExternalMission(download);

        createManager();

        assertFalse(new File(privateDir, MISSION).exists());
    }
}
