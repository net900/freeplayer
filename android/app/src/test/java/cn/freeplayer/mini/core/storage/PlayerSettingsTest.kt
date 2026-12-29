package cn.freeplayer.mini.core.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SettingsTestApp::class)
class PlayerSettingsTest {

    private lateinit var context: Context

    @Before
    fun clearPreferences() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("fp_settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun playerPreferencesPersistAcrossStoreInstances() {
        val first = SettingsStore(context)
        first.update {
            it.copy(
                autoPip = true,
                playerAspect = "zoom",
                seekStepSec = 30,
                defaultSpeed = 1.5f,
                audioBoost = 2,
            )
        }

        val reloaded = SettingsStore(context).settings.value
        assertTrue(reloaded.autoPip)
        assertEquals("zoom", reloaded.playerAspect)
        assertEquals(30, reloaded.seekStepSec)
        assertEquals(1.5f, reloaded.defaultSpeed, 0.001f)
        assertEquals(2, reloaded.audioBoost)
    }

    @Test
    fun feedStartsWithVisibleActionsAndRemembersExplicitCleanMode() {
        val store = SettingsStore(context)
        assertEquals(false, store.settings.value.feedAutoClean)
        assertTrue(store.settings.value.feedCleanProgress)

        store.update { it.copy(feedAutoClean = false) }
        val disabled = SettingsStore(context)
        assertEquals(false, disabled.settings.value.feedAutoClean)
        assertTrue(disabled.settings.value.feedCleanProgress)

        disabled.update { it.copy(feedAutoClean = true, feedCleanProgress = false) }
        val reloaded = SettingsStore(context).settings.value
        assertTrue(reloaded.feedAutoClean)
        assertEquals(false, reloaded.feedCleanProgress)
    }

    @Test
    fun audioBoostIsClampedAndFirstRunIsNotMarkedChosen() {
        val store = SettingsStore(context)
        assertEquals(-1, store.settings.value.audioBoost)
        assertEquals(false, store.settings.value.sourceChosen)
        store.update { it.copy(audioBoost = 9) }
        assertEquals(2, SettingsStore(context).settings.value.audioBoost)
        store.update { it.copy(audioBoost = -9) }
        assertEquals(-1, SettingsStore(context).settings.value.audioBoost)
    }

    @Test
    fun hiddenAdvancedModePersistsUntilTurnedOff() {
        val store = SettingsStore(context)
        assertEquals(false, store.settings.value.hiddenAdvancedMode)
        store.setHiddenAdvancedMode(true)
        assertTrue(SettingsStore(context).settings.value.hiddenAdvancedMode)
        store.setHiddenAdvancedMode(false)
        assertEquals(false, SettingsStore(context).settings.value.hiddenAdvancedMode)
    }

    @Test
    fun explicitSourceChoiceSurvivesRecreation() {
        SettingsStore(context).setChosenSource("hongguo")
        val reloaded = SettingsStore(context).settings.value
        assertEquals("hongguo", reloaded.activeSourceId)
        assertTrue(reloaded.sourceChosen)
    }

    @Test
    fun dataSaverManualChoiceIsSticky() {
        val store = SettingsStore(context)
        assertEquals(false, store.settings.value.dataSaver)
        assertEquals(false, store.settings.value.dataSaverUserSet)

        store.setDataSaver(false)
        val manualOff = SettingsStore(context).settings.value
        assertEquals(false, manualOff.dataSaver)
        assertTrue(manualOff.dataSaverUserSet)

        store.setDataSaver(true)
        val manualOn = SettingsStore(context).settings.value
        assertTrue(manualOn.dataSaver)
        assertTrue(manualOn.dataSaverUserSet)
    }

    @Test
    fun mobileDownloadNoticeIsShownOnlyOnce() {
        val store = SettingsStore(context)
        assertEquals(false, store.settings.value.mobileDownloadNoticeSeen)
        store.markMobileDownloadNoticeSeen()
        assertTrue(SettingsStore(context).settings.value.mobileDownloadNoticeSeen)
    }

    @Test
    fun seekStepAndSpeedAreClampedToSafeRanges() {
        val store = SettingsStore(context)
        store.update { it.copy(seekStepSec = 120, defaultSpeed = 9f) }
        assertEquals(120, store.settings.value.seekStepSec)
        assertEquals(
            120,
            context.getSharedPreferences("fp_settings", Context.MODE_PRIVATE)
                .getInt("seek_step_sec", -1),
        )
        val reloaded = SettingsStore(context).settings.value
        assertEquals(30, reloaded.seekStepSec)
        assertEquals(5f, reloaded.defaultSpeed, 0.001f)
    }

    @Test
    fun concurrentUpdatesDoNotDropEachOthersFields() {
        val store = SettingsStore(context)
        val start = CountDownLatch(1)
        val workers = listOf(
            Thread {
                start.await(5, TimeUnit.SECONDS)
                repeat(60) { store.update { it.copy(autoNext = it.autoNext.not()) } }
            },
            Thread {
                start.await(5, TimeUnit.SECONDS)
                repeat(60) { store.update { it.copy(danmakuOpacity = 20 + (it.danmakuOpacity + 1) % 81) } }
            },
            Thread {
                start.await(5, TimeUnit.SECONDS)
                repeat(60) { store.update { it.copy(activeSourceId = "src-${it.activeSourceId.length % 7}") } }
            },
        )
        workers.forEach(Thread::start)
        start.countDown()
        workers.forEach { it.join(10_000) }
        val state = store.settings.value
        val reloaded = SettingsStore(context).settings.value
        assertEquals(state.activeSourceId, reloaded.activeSourceId)
        assertEquals(state.danmakuOpacity, reloaded.danmakuOpacity)
        assertEquals(state.autoNext, reloaded.autoNext)
        assertTrue(state.activeSourceId.startsWith("src-"))
    }
}

/** No AppContainer: avoids SourceRegistry.init() clobbering settings in tests. */
class SettingsTestApp : android.app.Application()
