package com.keepplus.app.media

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import java.io.File

/** Records one voice note to a temporary file. */
class VoiceRecorder(context: Context) {
    private val file = File.createTempFile("voice", ".m4a", context.cacheDir)
    @Suppress("DEPRECATION")
    private val recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()

    /** False if the microphone is not available. */
    fun start(): Boolean = runCatching {
        recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        recorder.setAudioEncodingBitRate(96_000)
        recorder.setAudioSamplingRate(44_100)
        recorder.setOutputFile(file)
        recorder.prepare()
        recorder.start()
    }.onFailure { recorder.release(); file.delete() }.isSuccess

    /** The recording, or null if it was too short to hold any sound. */
    fun stop(): File? {
        val ok = runCatching { recorder.stop() }.isSuccess
        recorder.release()
        if (!ok) file.delete()
        return file.takeIf { ok }
    }
}

/** Plays one voice note at a time. */
class VoicePlayer(private val onStop: () -> Unit) {
    private var player: MediaPlayer? = null
    val position: Int get() = player?.currentPosition ?: 0

    fun play(file: File, from: Int = 0): Boolean {
        stop()
        val next = MediaPlayer()
        return runCatching {
            next.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            next.setDataSource(file.path)
            next.setOnCompletionListener { stop(); onStop() }
            next.prepare()
            next.seekTo(from)
            next.start()
            player = next
        }.onFailure { next.release() }.isSuccess
    }

    fun stop() {
        player?.release()
        player = null
    }
}
