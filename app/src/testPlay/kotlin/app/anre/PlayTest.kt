package app.anre

import android.content.pm.PackageManager
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import app.anre.ui.SettingsPart
import app.anre.ui.findOptions
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Сборка для Google Play не должна содержать того, что запрещают его правила. */
@Config(qualifiers = "ru-w393dp-h873dp-xxhdpi")
class PlayTest : UiTest() {
    @Test fun cannotInstallPackages() {
        val info = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS or PackageManager.GET_RECEIVERS)
        assertEquals(emptyList(), info.requestedPermissions.orEmpty().filter { "INSTALL" in it || "UPDATE_PACKAGES" in it || "MANAGE_EXTERNAL_STORAGE" in it })
        assertTrue(info.receivers.orEmpty().none { "Update" in it.name })
        assertTrue(BuildConfig.PLAY)
    }

    @Test fun hasNoGplDictionary() = runBlocking<Unit> {
        assertEquals(listOf("ru"), app.dictionaries.list().map { it.id })
        assertTrue(app.assets.list("licenses").orEmpty().none { "GPL" in app.assets.open("licenses/$it").bufferedReader().readText() })
    }

    @Test fun hasNoGifts() = runBlocking<Unit> {
        app.addGifts()
        assertEquals(emptyList(), app.dao.allBooks())
    }

    @Test fun searchDoesNotFindUpdates() {
        assertTrue(findOptions("обновлять автоматически") { app.getString(it) }.none { it.part == SettingsPart.UPDATES })
    }

    @Test fun optionsOfferNeitherUpdatesNorDonations() {
        ActivityScenario.launch(MainActivity::class.java).use {
            await("Опции")
            rule.onNodeWithText("Опции").performClick(); await("Оформление")
            assertFalse(shown("Обновление AnRe"))
            seek("Политика конфиденциальности")
            seek("Разработчик")
            assertFalse(shown("Поблагодарить"))
        }
    }
}
