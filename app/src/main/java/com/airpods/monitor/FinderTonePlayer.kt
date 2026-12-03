package com.airpods.monitor

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import kotlin.math.PI
import kotlin.math.sin

/**
 * 耳外寻物音播放器：通过立体声 PCM 单独驱动左耳或右耳发声，
 * 播放前校验已连接蓝牙音频（拦截手机外放）、备份并拉满音量，结束或断连后自动恢复原音量。
 */
object FinderTonePlayer {

    enum class Channel(val label: String) {
        LEFT("左耳"),
        RIGHT("右耳")
    }

    private const val TAG = "FinderTonePlayer"
    private const val SAMPLE_RATE = 44100
    private const val DURATION_MS = 10_000L
    private const val PULSE_CYCLE_MS = 550
    private const val PULSE_ON_MS = 400
    private const val FADE_MS = 6

    @Volatile
    var isPlaying: Boolean = false
        private set

    @Volatile
    var activeChannel: Channel? = null
        private set

    @Volatile
    private var endElapsedMs: Long = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private var playThread: Thread? = null
    private var savedVolume: Int? = null
    private var mediaSession: MediaSession? = null
    private var deviceCallback: AudioDeviceCallback? = null
    private var stateListener: (() -> Unit)? = null

    fun setStateListener(listener: (() -> Unit)?) {
        stateListener = listener
    }

    fun remainingSeconds(): Int {
        if (!isPlaying) return 0
        val leftMs = (endElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        return ((leftMs + 999L) / 1000L).toInt()
    }

    fun hasConnectedBluetoothAudio(context: Context): Boolean {
        val am = context.getSystemService(AudioManager::class.java) ?: return false
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { isBluetoothHeadset(it) }
    }

    fun start(
        context: Context,
        channel: Channel,
        onError: ((String) -> Unit)? = null
    ) {
        val appContext = context.applicationContext
        if (!hasConnectedBluetoothAudio(appContext)) {
            onError?.invoke("未检测到已连接的蓝牙耳机，已拦截手机外放")
            return
        }

        stopInternal(appContext, restoreVol = false)

        val am = appContext.getSystemService(AudioManager::class.java)
        if (am == null) {
            onError?.invoke("无法访问系统音频服务")
            return
        }

        if (savedVolume == null) {
            savedVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        }
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, maxVol, 0)

        registerBluetoothDisconnectGuard(am, appContext)
        registerMediaSession(appContext)

        activeChannel = channel
        isPlaying = true
        endElapsedMs = SystemClock.elapsedRealtime() + DURATION_MS
        notifyUi()

        val worker = Thread({
            val self = Thread.currentThread()
            var track: AudioTrack? = null
            try {
                track = createStereoTrack()
                track.play()
                streamSweepPulses(track, channel)
            } catch (e: Exception) {
                Log.e(TAG, "播放寻物音异常: ${e.message}", e)
                mainHandler.post { onError?.invoke("播放寻物音失败：${e.message}") }
            } finally {
                try {
                    track?.stop()
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "停止 AudioTrack 时状态异常: ${e.message}")
                }
                track?.release()
                mainHandler.post {
                    // 仅当仍是当前这一次播放线程自然结束时才收尾，避免误关新启动的播放
                    if (playThread === self) {
                        stopInternal(appContext, restoreVol = true)
                    }
                }
            }
        }, "AirPodsFinderTone")

        playThread = worker
        worker.start()
    }

    fun stop(context: Context) {
        stopInternal(context.applicationContext, restoreVol = true)
    }

    @Synchronized
    private fun stopInternal(appContext: Context, restoreVol: Boolean) {
        val wasPlaying = isPlaying
        isPlaying = false
        activeChannel = null
        endElapsedMs = 0L

        val thread = playThread
        playThread = null
        thread?.interrupt()

        mediaSession?.let {
            it.isActive = false
            it.release()
        }
        mediaSession = null

        val am = appContext.getSystemService(AudioManager::class.java)
        deviceCallback?.let { cb ->
            am?.unregisterAudioDeviceCallback(cb)
        }
        deviceCallback = null

        if (restoreVol) {
            savedVolume?.let { prev ->
                am?.setStreamVolume(AudioManager.STREAM_MUSIC, prev, 0)
            }
            savedVolume = null
        }

        if (wasPlaying) {
            notifyUi()
        }
    }

    private fun registerBluetoothDisconnectGuard(am: AudioManager, appContext: Context) {
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (removedDevices.any { isBluetoothHeadset(it) } &&
                    !hasConnectedBluetoothAudio(appContext)
                ) {
                    // 耳机放回盒内或蓝牙断开时立刻静音并恢复原音量
                    stopInternal(appContext, restoreVol = true)
                }
            }
        }
        deviceCallback = cb
        am.registerAudioDeviceCallback(cb, mainHandler)
    }

    private fun registerMediaSession(appContext: Context) {
        val session = MediaSession(appContext, TAG).apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPause() = stopInternal(appContext, restoreVol = true)
                override fun onStop() = stopInternal(appContext, restoreVol = true)
                override fun onMediaButtonEvent(mediaButtonIntent: android.content.Intent): Boolean {
                    val keyEvent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        mediaButtonIntent.getParcelableExtra(
                            android.content.Intent.EXTRA_KEY_EVENT,
                            KeyEvent::class.java
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        mediaButtonIntent.getParcelableExtra(android.content.Intent.EXTRA_KEY_EVENT)
                    }
                    if (keyEvent?.action == KeyEvent.ACTION_DOWN) {
                        stopInternal(appContext, restoreVol = true)
                        return true
                    }
                    return super.onMediaButtonEvent(mediaButtonIntent)
                }
            }, mainHandler)
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PAUSE or
                            PlaybackState.ACTION_PLAY_PAUSE or
                            PlaybackState.ACTION_STOP
                    )
                    .setState(PlaybackState.STATE_PLAYING, 0L, 1f)
                    .build()
            )
            isActive = true
        }
        mediaSession = session
    }

    private fun createStereoTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(SAMPLE_RATE / 5 * 4)

        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun streamSweepPulses(track: AudioTrack, channel: Channel) {
        val totalSamples = (SAMPLE_RATE * (DURATION_MS / 1000.0)).toInt()
        val cycleSamples = SAMPLE_RATE * PULSE_CYCLE_MS / 1000
        val onSamples = SAMPLE_RATE * PULSE_ON_MS / 1000
        val fadeSamples = SAMPLE_RATE * FADE_MS / 1000
        val chunkFrames = 1024
        val pcm = ShortArray(chunkFrames * 2)

        var phase = 0.0
        var writtenFrames = 0

        while (writtenFrames < totalSamples && isPlaying && !Thread.currentThread().isInterrupted) {
            val frames = minOf(chunkFrames, totalSamples - writtenFrames)
            for (i in 0 until frames) {
                val sampleIdx = writtenFrames + i
                val posInCycle = sampleIdx % cycleSamples
                val sampleValue: Short = if (posInCycle < onSamples) {
                    val tSec = sampleIdx.toDouble() / SAMPLE_RATE
                    // 在 2200Hz ~ 3800Hz 间连续往返扫频，比单频更容易听声辨位
                    val freq = 3000.0 + 800.0 * sin(2.0 * PI * 3.0 * tSec)
                    phase += 2.0 * PI * freq / SAMPLE_RATE
                    if (phase > 2.0 * PI) phase -= 2.0 * PI

                    val envelope = when {
                        posInCycle < fadeSamples -> posInCycle.toDouble() / fadeSamples
                        posInCycle > onSamples - fadeSamples ->
                            (onSamples - posInCycle).toDouble() / fadeSamples
                        else -> 1.0
                    }
                    (sin(phase) * envelope * Short.MAX_VALUE * 0.90).toInt().toShort()
                } else {
                    0
                }

                val outIdx = i * 2
                pcm[outIdx] = if (channel == Channel.LEFT) sampleValue else 0
                pcm[outIdx + 1] = if (channel == Channel.RIGHT) sampleValue else 0
            }

            val result = track.write(pcm, 0, frames * 2)
            if (result < 0) break
            writtenFrames += frames
        }
    }

    private fun isBluetoothHeadset(device: AudioDeviceInfo): Boolean =
        device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            device.type == AudioDeviceInfo.TYPE_BLE_HEADSET

    private fun notifyUi() {
        mainHandler.post { stateListener?.invoke() }
    }
}
