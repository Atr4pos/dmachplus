package atrapos.dmach.playback

import android.app.Application
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import androidx.core.content.getSystemService
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import atrapos.dmach.settings.Settings
import atrapos.dmach.settings.SettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.P])
class AudioFocusTests {

    private val audioManager = ApplicationProvider.getApplicationContext<Application>()
        .getSystemService<AudioManager>()!!

    @Mock
    private lateinit var settingsRepository: SettingsRepository

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
    }

    @Test
    fun requestAudioFocusGranted() = runBlocking {
        val shadowAudioManager = Shadows.shadowOf(audioManager)
        shadowAudioManager.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)

        whenever(settingsRepository.settings)
            .doReturn(flowOf(Settings(ignoreAudioFocus = false)))

        val audioFocus = AudioFocus(audioManager, settingsRepository)

        audioFocus.requestAudioFocus()
        val expected = listOf(true)
        val actual = audioFocus.audioFocus.take(expected.size).toList()
        assertThat(actual).isEqualTo(expected)
    }

    @Test
    fun requestAudioFocusDelayed() = runBlocking {
        val shadowAudioManager = Shadows.shadowOf(audioManager)
        shadowAudioManager.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_DELAYED)

        whenever(settingsRepository.settings)
            .doReturn(flowOf(Settings(ignoreAudioFocus = false)))

        val audioFocus = AudioFocus(audioManager, settingsRepository)

        audioFocus.requestAudioFocus()
        val expected = listOf(false)
        val actual = audioFocus.audioFocus.take(expected.size).toList()
        assertThat(actual).isEqualTo(expected)
    }

    @Test
    fun touchFocusDistinguishesDenialDelayGainAndLossBeforeTheNextPress(): Unit = runBlocking {
        val manager = mock<AudioManager>()
        whenever(manager.requestAudioFocus(any<AudioFocusRequest>())).thenReturn(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED,
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        )
        whenever(settingsRepository.settings).thenReturn(flowOf(Settings(ignoreAudioFocus = false)))
        val focus = AudioFocus(manager, settingsRepository)
        assertThat(focus.requestTouchFocus()).isEqualTo(AudioFocus.TouchFocus(false))
        val waiting = focus.requestTouchFocus()
        val delayed = checkNotNull(waiting.delayed)
        assertThat(waiting.granted).isFalse()
        val requests = argumentCaptor<AudioFocusRequest>()
        verify(manager, times(2)).requestAudioFocus(requests.capture())
        val listener = ReflectionHelpers.callInstanceMethod<AudioManager.OnAudioFocusChangeListener>(
            requests.lastValue,
            "getOnAudioFocusChangeListener"
        )
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertThat(delayed.granted).isTrue()
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertThat(delayed.granted).isFalse()
        assertThat(focus.requestTouchFocus()).isEqualTo(AudioFocus.TouchFocus(true))
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertThat(delayed.granted).isFalse()
    }

    @Test
    fun immediateReplacementGrantSurvivesConflatedTransientLoss(): Unit = runBlocking {
        val manager = mock<AudioManager>()
        whenever(manager.requestAudioFocus(any<AudioFocusRequest>()))
            .thenReturn(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        whenever(settingsRepository.settings).thenReturn(flowOf(Settings(ignoreAudioFocus = false)))
        val focus = AudioFocus(manager, settingsRepository)
        focus.requestAudioFocus()
        var replace = true
        val decisions = withTimeout(5000) {
            focus.audioFocus.onEach {
                if (replace) {
                    replace = false
                    val requests = argumentCaptor<AudioFocusRequest>()
                    verify(manager).requestAudioFocus(requests.capture())
                    val listener = ReflectionHelpers.callInstanceMethod<AudioManager.OnAudioFocusChangeListener>(
                        requests.firstValue,
                        "getOnAudioFocusChangeListener"
                    )
                    listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                    focus.requestAudioFocus()
                    assertThat(focus.isOutdated(true)).isTrue()
                }
            }.take(2).toList()
        }
        assertThat(decisions).containsExactly(true, true).inOrder()
        assertThat(focus.isOutdated(true)).isFalse()
    }

    @Test
    fun requestAudioFocusFailed() = runBlocking {
        val shadowAudioManager = Shadows.shadowOf(audioManager)
        shadowAudioManager.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        whenever(settingsRepository.settings)
            .doReturn(flowOf(Settings(ignoreAudioFocus = false)))

        val audioFocus = AudioFocus(audioManager, settingsRepository)

        audioFocus.requestAudioFocus()
        val expected = listOf(false)
        val actual = audioFocus.audioFocus.take(expected.size).toList()
        assertThat(actual).isEqualTo(expected)
    }

    @Test
    fun explicitRequestRetriesAfterDenialWithTheSameCollector() = runBlocking {
        val manager = Shadows.shadowOf(audioManager)
        manager.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        whenever(settingsRepository.settings).doReturn(flowOf(Settings(ignoreAudioFocus = false)))
        val audioFocus = AudioFocus(audioManager, settingsRepository)

        audioFocus.requestAudioFocus()
        val events = withTimeout(5000) {
            audioFocus.audioFocus.onEach { granted ->
                if (!granted) {
                    manager.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                    audioFocus.requestAudioFocus()
                }
            }.take(2).toList()
        }
        assertThat(events).containsExactly(false, true).inOrder()
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun abandonAudioFocus() = runBlocking {
        val shadowAudioManager = Shadows.shadowOf(audioManager)
        shadowAudioManager.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)

        whenever(settingsRepository.settings)
            .doReturn(flowOf(Settings(ignoreAudioFocus = false)))

        val audioFocus = AudioFocus(audioManager, settingsRepository)

        val expected = listOf(true, false)
        val actual = listOf(
            async {
                audioFocus.audioFocus.take(expected.size).toList()
            },
            async {
                audioFocus.requestAudioFocus()
                delay(10L)
                audioFocus.abandonAudioFocus()
            }
        ).awaitAll().first() as List<Boolean>

        assertThat(actual).isEqualTo(expected)
    }

    @Test
    fun switchingToIgnoreModeReleasesGrantedFocus() = checkIgnoreTransition(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)

    @Test
    fun switchingToIgnoreModeGrantsTheDelayedTouchAndReleasesSystemFocus() =
        checkIgnoreTransition(AudioManager.AUDIOFOCUS_REQUEST_DELAYED)

    @Test
    fun ignoreModeCannotReviveAnAbandonedDelayedTouch(): Unit = runBlocking {
        val manager = mock<AudioManager>()
        whenever(manager.requestAudioFocus(any<AudioFocusRequest>()))
            .thenReturn(AudioManager.AUDIOFOCUS_REQUEST_DELAYED)
        val settings = MutableStateFlow(Settings(ignoreAudioFocus = false))
        whenever(settingsRepository.settings).thenReturn(settings)
        val focus = AudioFocus(manager, settingsRepository)
        val abandoned = checkNotNull(focus.requestTouchFocus().delayed)
        focus.abandonAudioFocus()
        settings.value = Settings(ignoreAudioFocus = true)
        focus.requestAudioFocus()
        assertThat(focus.audioFocus.first()).isTrue()
        assertThat(abandoned.granted).isFalse()
    }

    private fun checkIgnoreTransition(firstResponse: Int) = runBlocking {
        val manager = mock<AudioManager>()
        whenever(manager.requestAudioFocus(any<AudioFocusRequest>()))
            .thenReturn(firstResponse, AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        val settings = MutableStateFlow(Settings(ignoreAudioFocus = false))
        whenever(settingsRepository.settings).thenReturn(settings)
        val focus = AudioFocus(manager, settingsRepository)
        val requests = argumentCaptor<AudioFocusRequest>()

        focus.requestAudioFocus()
        assertThat(focus.audioFocus.first()).isEqualTo(firstResponse == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        val pending = if (firstResponse == AudioManager.AUDIOFOCUS_REQUEST_DELAYED) {
            checkNotNull(focus.requestTouchFocus().delayed).also { assertThat(it.granted).isFalse() }
        } else {
            null
        }
        verify(manager).requestAudioFocus(requests.capture())
        val oldRequest = requests.firstValue
        val oldListener = ReflectionHelpers.callInstanceMethod<AudioManager.OnAudioFocusChangeListener>(
            oldRequest,
            "getOnAudioFocusChangeListener"
        )
        settings.value = Settings(ignoreAudioFocus = true)
        assertThat(focus.audioFocus.first()).isTrue()
        pending?.let { assertThat(it.granted).isTrue() }
        verify(manager).abandonAudioFocusRequest(oldRequest)
        oldListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertThat(focus.audioFocus.first()).isTrue()
        pending?.let { assertThat(it.granted).isTrue() }

        settings.value = Settings(ignoreAudioFocus = false)
        assertThat(focus.audioFocus.first()).isTrue()
        pending?.let { assertThat(it.granted).isFalse() }
        verify(manager, times(2)).requestAudioFocus(requests.capture())
        assertThat(requests.lastValue).isNotSameInstanceAs(oldRequest)
        oldListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertThat(focus.audioFocus.first()).isTrue()
    }

    @Test
    fun ignoreAudioFocus() = runBlocking {
        val shadowAudioManager = Shadows.shadowOf(audioManager)
        shadowAudioManager.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        whenever(settingsRepository.settings)
            .doReturn(flowOf(Settings(ignoreAudioFocus = true)))

        val audioFocus = AudioFocus(audioManager, settingsRepository)

        audioFocus.requestAudioFocus()
        val expected = listOf(true)
        val actual = audioFocus.audioFocus.take(expected.size).toList()
        assertThat(actual).isEqualTo(expected)

        assertThat(shadowAudioManager.lastAudioFocusRequest).isNull()
    }
}
