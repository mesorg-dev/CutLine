package com.cutline.app.logging

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CutlineLoggerTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = createTempDirectory("cutline_logger_test").toFile()
    }

    @After
    fun tearDown() {
        CutlineLogger.clearAllLogs()
        tempDir.deleteRecursively()
    }

    @Test
    fun initWithApplicationContextCreatesLogsAndShareableFile() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        CutlineLogger.init(app)
        CutlineLogger.i("RoboTest", "Application context logger check")

        val shareFile = CutlineLogger.createShareableLogFile(crashTab = false)
        assertNotNull(shareFile)
        assertTrue(shareFile!!.exists())
        assertTrue(shareFile.readText().contains("Application context logger check"))
    }

    @Test
    fun writesSessionLogAndRotatesWhenExceedingMaxSize() {
        CutlineLogger.initForTest(
            directory = tempDir,
            maxBytes = 512L,
            installCrashHandler = false,
            appVersion = "0.1.0-test",
            coreVer = "0.1.0",
        )

        repeat(25) { idx ->
            CutlineLogger.i("TestTag", "Log entry number $idx with enough payload to trigger rotation")
        }

        val sessionFile = File(tempDir, "session.log")
        val backupFile = File(tempDir, "session.prev.log")
        assertTrue("session.log should exist", sessionFile.exists())
        assertTrue("session.prev.log should exist after rotation", backupFile.exists())
        assertTrue("rotated session.log should stay bounded", sessionFile.length() <= 768L)
        assertTrue(CutlineLogger.readSessionLog().contains("Log entry number 24"))
    }

    @Test
    fun recordsCrashReportWithTailAndMarksUnread() {
        CutlineLogger.initForTest(
            directory = tempDir,
            maxBytes = 64L * 1024L,
            installCrashHandler = false,
            appVersion = "0.1.0-test",
            coreVer = "0.1.0",
        )

        CutlineLogger.i("Editor", "Opened project abc")
        CutlineLogger.w("ExoPlayer", "Decoder warning sample")

        val crashFile = CutlineLogger.recordCrash(
            threadName = "main",
            throwable = IllegalStateException("Simulated GPU error"),
            coreVersionOverride = "0.1.0-test",
        )

        assertNotNull(crashFile)
        assertTrue(crashFile!!.exists())
        assertTrue(CutlineLogger.hasUnreadCrash())

        val report = CutlineLogger.readLatestCrash()
        assertTrue(report.contains("CUTLINE CRASH REPORT"))
        assertTrue(report.contains("IllegalStateException: Simulated GPU error"))
        assertTrue(report.contains("Core Version: 0.1.0-test"))
        assertTrue(report.contains("Opened project abc"))
        assertTrue(report.contains("Decoder warning sample"))

        CutlineLogger.markCrashAsRead()
        assertFalse(CutlineLogger.hasUnreadCrash())
        assertTrue(CutlineLogger.readLatestCrash().isNotBlank())
    }
}
