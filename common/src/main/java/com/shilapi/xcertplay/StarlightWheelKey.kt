package com.shilapi.xcertplay

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.view.KeyEvent
import com.shilapi.xcertplay.airplay.CarPlayMediaButton
import com.shilapi.xcertplay.media.NavigationPlayback
import com.shilapi.xcertplay.orchestration.CarPlayCallTracker
import com.shilapi.xcertplay.orchestration.CarPlayController

/**
 * Wuling Starlight (Ling OS, MTK spm8666) steering-wheel phone/voice button (keyCode 347).
 * - Ringing call: short press answers the CarPlay call.
 * - Active or dialing call: short press hangs up the CarPlay call.
 * - No call: short press toggles CarPlay media play/pause.
 * Does not trigger Siri.
 */
internal object StarlightWheelKey {
    const val KEYCODE_PHONE_VOICE = 347

    enum class Action { PASS, CONSUME, PLAY_PAUSE, ANSWER, END }

    fun decide(
        keyCode: Int,
        action: Int,
        repeatCount: Int,
        call: com.shilapi.xcertplay.orchestration.CarPlayCallCard?,
        hasSession: Boolean,
    ): Action {
        if (keyCode != KEYCODE_PHONE_VOICE || !hasSession) return Action.PASS
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return Action.PASS
        if (action == KeyEvent.ACTION_DOWN) return Action.CONSUME
        if (repeatCount > 0) return Action.CONSUME
        return when {
            call == null -> Action.PLAY_PAUSE
            call.phase == com.shilapi.xcertplay.orchestration.CarPlayCallCard.Phase.RINGING -> Action.ANSWER
            else -> Action.END
        }
    }

    fun handle(
        event: KeyEvent,
        controller: CarPlayController?,
        onLog: (String) -> Unit = {},
    ): Boolean {
        val action = decide(
            keyCode = event.keyCode,
            action = event.action,
            repeatCount = event.repeatCount,
            call = CarPlayCallTracker.current(),
            hasSession = controller?.activeAirPlaySessionToken() != null,
        )
        return when (action) {
            Action.PASS -> false
            Action.CONSUME -> true
            Action.PLAY_PAUSE -> {
                val sent = controller?.sendMediaButton(CarPlayMediaButton.PLAY_PAUSE) == true
                onLog("Starlight wheel key 347 -> CarPlay play/pause sent=$sent")
                true
            }
            Action.ANSWER -> {
                val sent = controller?.answerCall() == true
                onLog("Starlight wheel key 347 -> CarPlay answer call sent=$sent")
                true
            }
            Action.END -> {
                val sent = controller?.endCall() == true
                onLog("Starlight wheel key 347 -> CarPlay end call sent=$sent")
                true
            }
        }
    }

    /**
     * Desay AudioService overrides `volControlStream=11` back to `STREAM_MUSIC` whenever
     * `isMusicActive == true`. While CarPlay navigation guidance is speaking, adjust
     * `STREAM_NAVIGATION` directly so the steering-wheel volume keys control guidance even
     * while music is playing.
     */
    fun handleNavigationVolume(
        context: Context,
        event: KeyEvent,
        onLog: (String) -> Unit = {},
    ): Boolean {
        if (Build.DEVICE != "spm8666p2_64_car") return false
        val direction = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> AudioManager.ADJUST_RAISE
            KeyEvent.KEYCODE_VOLUME_DOWN -> AudioManager.ADJUST_LOWER
            else -> return false
        }
        val snapshot = NavigationPlayback.snapshot()
        if (!snapshot.active || snapshot.priorityVoiceActive) return false
        val stream = snapshot.legacyStreamType ?: STREAM_NAVIGATION
        if (event.action == KeyEvent.ACTION_DOWN) {
            val audio = context.getSystemService(AudioManager::class.java) ?: return false
            runCatching {
                audio.adjustStreamVolume(stream, direction, AudioManager.FLAG_SHOW_UI)
                onLog("Starlight wheel volume -> STREAM_NAVIGATION($stream) dir=$direction")
            }
        }
        return true
    }

    private const val STREAM_NAVIGATION = 11
}