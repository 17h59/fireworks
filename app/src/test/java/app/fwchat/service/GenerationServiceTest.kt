package app.fwchat.service

import android.os.PowerManager
import app.fwchat.data.net.ChatEngineImpl
import app.fwchat.data.net.FakeChatApi
import app.fwchat.data.net.FakeChatRepository
import app.fwchat.data.net.FakeModelRepository
import app.fwchat.data.net.FakeSettings
import app.fwchat.domain.AsideAsk
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.Provider
import app.fwchat.domain.ProviderApis
import app.fwchat.domain.StreamEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPowerManager

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class GenerationServiceTest {

    @Test
    fun aSideQuestionAloneKeepsTheAppBusyUntilItEndsOrIsCancelled() = runTest {
        val id = "accounts/fireworks/models/m"
        val api = FakeChatApi()
        val engine = ChatEngineImpl(
            FakeChatRepository(), FakeModelRepository().apply { list.value = listOf(ModelInfo(id, "m", 100_000, false, true)) },
            FakeSettings(), ProviderApis(mapOf(Provider.FIREWORKS to api)), this,
        )
        val ask = AsideAsk(null, id, null, emptyList(), "?")
        assertFalse(engine.busy().first())
        api.handler = { flow { emit(StreamEvent.ContentDelta("x")); awaitCancellation() } }
        val job = launch { engine.aside(ask).collect { } }
        advanceTimeBy(100)
        assertTrue("generation /btw protegee", engine.busy().first())
        assertTrue(engine.generatingChats.value.isEmpty())
        job.cancel()
        runCurrent()
        assertFalse(engine.busy().first())
        api.handler = { flow { emit(StreamEvent.ContentDelta("y")); emit(StreamEvent.Finish("stop")) } }
        engine.aside(ask).last()
        assertFalse(engine.busy().first())
    }

    @Test
    fun aShortGapBetweenTwoAnswersDoesNotStopTheService() = runTest {
        val busy = MutableStateFlow(true)
        var idle = false
        backgroundScope.launch { awaitIdle(busy); idle = true }
        advanceTimeBy(60_000)
        busy.value = false
        advanceTimeBy(500)
        busy.value = true
        advanceTimeBy(60_000)
        assertFalse(idle)
        busy.value = false
        advanceTimeBy(1_600)
        assertTrue(idle)
    }

    @Test
    fun theServiceHoldsTheCpuAndReleasesItWhenDestroyed() {
        val service = Robolectric.buildService(GenerationService::class.java).create().startCommand(0, 1)
        assertEquals("notification de premier plan", 1, shadowOf(service.get()).lastForegroundNotificationId)
        val lock: PowerManager.WakeLock = ShadowPowerManager.getLatestWakeLock()
        assertTrue(lock.isHeld)
        service.startCommand(0, 2)
        service.destroy()
        assertFalse(lock.isHeld)
    }
}
