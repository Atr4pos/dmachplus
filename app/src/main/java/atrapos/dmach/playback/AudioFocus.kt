package atrapos.dmach.playback

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import atrapos.dmach.settings.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

class AudioFocus(
    private val audioManager: AudioManager,
    private val settingsRepository: SettingsRepository
) {
    private enum class SystemFocus { NONE, WAITING, GRANTED, INTERRUPTED, DENIED }

    private val attributes = AudioAttributes.Builder()
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .setUsage(AudioAttributes.USAGE_GAME)
        .build()

    private val focusLock = Any()

    // A replacement touch can reacquire focus before the collector observes loss.
    @Volatile
    internal var permanentLosses = 0L
        private set

    private var requested = false
    private var systemFocus = SystemFocus.NONE
    private var activeRequest: AudioFocusRequest? = null
    private var ignoreFocus: Boolean? = null
    private var delayedTouch: DelayedTouch? = null

    // Wake collectors on user actions and system callbacks, including explicit retries.
    private val changes = MutableStateFlow(0L)

    val audioFocus: Flow<Boolean> = combine(
        changes,
        settingsRepository.ignoreAudioFocus.distinctUntilChanged()
    ) { revision, ignoreAudioFocus ->
        synchronized(focusLock) {
            ignoreFocus = ignoreAudioFocus
            val granted = evaluateFocus(ignoreAudioFocus)
            // A loss and a replacement grant may be conflated. Play waiting for the
            // new request must still see that grant, even after an earlier true.
            val decision = if (granted || !requested || systemFocus == SystemFocus.DENIED) revision else null
            Triple(granted, delayedTouch.takeIf { granted }, decision to permanentLosses)
        }
    }.distinctUntilChanged().map { it.first }

    internal class DelayedTouch {
        @Volatile
        var granted = false
    }

    internal data class TouchFocus(
        val granted: Boolean,
        val delayed: DelayedTouch? = null
    )

    // A one-shot drum hit needs the platform's initial decision on the timing of the press.
    // A sustained pitched note may wait for this specific request to gain focus.
    internal suspend fun requestTouchFocus(): TouchFocus {
        val ignore = synchronized(focusLock) { ignoreFocus } ?: settingsRepository.ignoreAudioFocus.first()
        return synchronized(focusLock) {
            requestAudioFocus()
            val granted = evaluateFocus(ignoreFocus ?: ignore)
            TouchFocus(granted, delayedTouch.takeIf { systemFocus == SystemFocus.WAITING })
        }
    }

    internal fun isOutdated(granted: Boolean): Boolean = synchronized(focusLock) {
        granted != (requested && (ignoreFocus == true || systemFocus == SystemFocus.GRANTED))
    }

    internal fun transportRequestEnded(): Boolean = synchronized(focusLock) {
        !requested || systemFocus == SystemFocus.DENIED
    }

    internal fun denied(): Boolean = synchronized(focusLock) { systemFocus == SystemFocus.DENIED }

    internal fun focusState(): String = synchronized(focusLock) { systemFocus.name }

    private fun evaluateFocus(ignore: Boolean): Boolean {
        if (ignore) {
            // Ignore is a logical grant for the current request. The processor
            // still owns note lifetimes and drops releases before delivery.
            releaseSystemFocus(grantPendingTouch = requested)
            return requested
        }
        if (requested && systemFocus == SystemFocus.NONE) acquireSystemFocus()
        return systemFocus == SystemFocus.GRANTED
    }

    fun requestAudioFocus() {
        synchronized(focusLock) {
            if (requested && systemFocus != SystemFocus.DENIED && systemFocus != SystemFocus.INTERRUPTED) return
            releaseSystemFocus()
            requested = true
            changes.value++
        }
    }

    fun abandonAudioFocus() {
        synchronized(focusLock) {
            requested = false
            releaseSystemFocus()
            changes.value++
        }
    }

    // Caller holds focusLock. Each registration has its own listener, so an
    // already queued callback from a released request cannot affect its successor.
    private fun acquireSystemFocus() {
        // A new registration must not inherit a logical grant from Ignore.
        invalidateDelayedTouch()
        lateinit var request: AudioFocusRequest
        request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener { change -> onFocusChange(request, change) }
            .build()
        val result = audioManager.requestAudioFocus(request)
        when (result) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> systemFocus = SystemFocus.GRANTED
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                systemFocus = SystemFocus.WAITING
                delayedTouch = DelayedTouch()
            }
            else -> {
                systemFocus = SystemFocus.DENIED
                return
            }
        }
        activeRequest = request
    }

    private fun onFocusChange(request: AudioFocusRequest, change: Int) {
        synchronized(focusLock) {
            if (activeRequest !== request) return
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    systemFocus = SystemFocus.GRANTED
                    delayedTouch?.granted = true
                }
                AudioManager.AUDIOFOCUS_LOSS -> {
                    permanentLosses++
                    requested = false
                    releaseSystemFocus()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    systemFocus = SystemFocus.INTERRUPTED
                    invalidateDelayedTouch()
                }
                else -> return
            }
            changes.value++
        }
    }

    private fun releaseSystemFocus(grantPendingTouch: Boolean = false) {
        if (grantPendingTouch) delayedTouch?.granted = true else invalidateDelayedTouch()
        val request = activeRequest
        activeRequest = null
        systemFocus = SystemFocus.NONE
        if (request != null) audioManager.abandonAudioFocusRequest(request)
    }

    private fun invalidateDelayedTouch() {
        delayedTouch?.granted = false
        delayedTouch = null
    }
}
