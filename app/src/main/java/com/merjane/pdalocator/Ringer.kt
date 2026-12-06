package com.merjane.pdalocator

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log

object BleProtocol {
    const val MANUFACTURER_ID = 0xFFFF
    val TRIGGER_PAYLOAD = byteArrayOf(77, 82, 1, -1)
}

object Ringer {
    private const val TAG = "Ringer"

    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private val handler = Handler(Looper.getMainLooper())
    private val stopRunnable = Runnable { stop() }

    val isRinging: Boolean get() = player != null

    fun start(context: Context, durationMs: Long = 10_000L) {
        handler.removeCallbacks(stopRunnable)

        // Already ringing: just extend the timer
        if (isRinging) {
            handler.postDelayed(stopRunnable, durationMs)
            return
        }

        val appContext = context.applicationContext

        try {
            player = MediaPlayer().apply {
                setDataSource(
                    appContext,
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                )
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                isLooping = true
                prepare()
                start()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Cannot play ring sound", e)
            player = null
        }

        vibrator = appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        val pattern = longArrayOf(0, 500, 500, 500)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator?.vibrate(VibrationEffect.createWaveform(pattern, 0))
        } else {
            @Suppress("DEPRECATION")
            vibrator?.vibrate(pattern, 0)
        }

        handler.postDelayed(stopRunnable, durationMs)
    }

    fun stop() {
        handler.removeCallbacks(stopRunnable)
        try {
            player?.stop()
            player?.release()
        } catch (e: Exception) {
            Log.e(TAG, "Cannot stop ring sound", e)
        }
        player = null
        vibrator?.cancel()
    }
}