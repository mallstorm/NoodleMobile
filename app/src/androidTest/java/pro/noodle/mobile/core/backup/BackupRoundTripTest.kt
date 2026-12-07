package pro.noodle.mobile.core.backup

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pro.noodle.mobile.core.settings.AppSettingsRepository
import pro.noodle.mobile.core.studio.StudioAiProvider
import pro.noodle.mobile.core.studio.StudioAiRouter
import java.io.File

@RunWith(AndroidJUnit4::class)
class BackupRoundTripTest {
    @Test fun exportedFileRestoresSettingsAndPortableStudioModel() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<android.content.Context>()
        val service = BackupService(app)
        val settings = AppSettingsRepository(app)
        val studio = StudioAiRouter(app)
        val initial = settings.settings.first().theme
        val initialModel = studio.selectedModel(StudioAiProvider.KILO)
        val password = "Only for backup tests".toCharArray()
        val target = File.createTempFile("backup-test-", ".noodlebackup", app.cacheDir)
        try {
            settings.setTheme("graphite")
            studio.selectModel(StudioAiProvider.KILO, "sample/model")
            val archive = service.prepare(password)
            try { assertTrue(service.save(Uri.fromFile(target), archive).ok) } finally { archive.file.delete() }
            assertTrue(target.length() > 0)
            assertTrue(service.isEncrypted(Uri.fromFile(target)))
            settings.setTheme("salad_sand")
            studio.selectModel(StudioAiProvider.KILO, "")
            assertFalse(service.restore(Uri.fromFile(target), "wrong test password".toCharArray()).ok)
            assertEquals("salad_sand", settings.settings.first().theme)
            assertTrue(service.restore(Uri.fromFile(target), password).ok)
            assertEquals("graphite", settings.settings.first().theme)
            assertEquals("sample/model", studio.selectedModel(StudioAiProvider.KILO))
        } finally {
            settings.setTheme(initial)
            studio.selectModel(StudioAiProvider.KILO, initialModel)
            target.delete()
            password.fill('\u0000')
        }
    }
}
