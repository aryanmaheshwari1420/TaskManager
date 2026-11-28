package com.aryanmaheshwari.taskmanager.utils

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import java.io.File
import java.util.UUID

/**
 * Utility class for recording audio from the microphone.
 * Handles recording lifecycle, file management, duration cap, and error handling.
 */
class AudioRecorder(
    private val context: Context,
    private val outputDir: File = context.cacheDir
) {

    private var mediaRecorder: MediaRecorder? = null
    private var recordingFile: File? = null

    companion object {
        private const val TAG = "AudioRecorder"
        const val MAX_RECORDING_DURATION_MS = 60_000
        private const val SPEECH_BITRATE_BPS = 48_000
        private const val SPEECH_SAMPLE_RATE_HZ = 16_000
    }

    /**
     * Starts recording audio. Creates a temporary M4A file optimized for speech recognition.
     * Automatically caps recording at [MAX_RECORDING_DURATION_MS] to prevent OOM/payload overflows.
     * Must call [stopRecording] to finalize the file.
     *
     * @param onMaxDurationReached optional callback invoked if recording reaches the max duration
     * @return true if recording started successfully, false otherwise
     */
    fun startRecording(onMaxDurationReached: (() -> Unit)? = null): Boolean {
        return try {
            if (!outputDir.exists()) {
                outputDir.mkdirs()
            }
            // Using .m4a as it matches MPEG_4/AAC better than .mp3
            recordingFile = File(outputDir, "voice_${UUID.randomUUID()}.m4a")
            Log.d(TAG, "Starting recording to: ${recordingFile?.absolutePath}")

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context.applicationContext)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            mediaRecorder = recorder

            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioChannels(1)
                setAudioEncodingBitRate(SPEECH_BITRATE_BPS)
                setAudioSamplingRate(SPEECH_SAMPLE_RATE_HZ)
                setMaxDuration(MAX_RECORDING_DURATION_MS)
                setOnInfoListener { _, what, _ ->
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                        Log.d(TAG, "Max recording duration reached (${MAX_RECORDING_DURATION_MS}ms)")
                        onMaxDurationReached?.invoke()
                    }
                }
                setOutputFile(recordingFile?.absolutePath)
                prepare()
                start()
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start MediaRecorder", e)
            try {
                mediaRecorder?.release()
            } catch (_: Exception) {
                // Ignore release errors after failed startup
            }
            mediaRecorder = null
            recordingFile?.delete()
            recordingFile = null
            false
        }
    }

    /**
     * Stops recording and returns the audio file.
     *
     * @return the audio file if recording succeeded, null if recording failed
     */
    fun stopRecording(): File? {
        Log.d(TAG, "stopRecording() requested")
        return try {
            mediaRecorder?.apply {
                stop()
                release()
            }
            mediaRecorder = null
            Log.d(TAG, "Recording stopped successfully. File size: ${recordingFile?.length()} bytes")
            recordingFile
        } catch (e: Exception) {
            // This is often triggered if the recording was too short (< 1 sec)
            Log.e(TAG, "MediaRecorder.stop() failed. (Recording might be too short)", e)
            mediaRecorder?.release()
            mediaRecorder = null
            recordingFile?.delete()
            recordingFile = null
            null
        }
    }

    /**
     * Cancels recording and cleans up the file.
     */
    fun cancelRecording() {
        Log.d(TAG, "cancelRecording() requested")
        try {
            mediaRecorder?.apply {
                try {
                    stop()
                } catch (e: Exception) {
                    // Ignore if not started
                }
                release()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error while cancelling recording", e)
        }
        mediaRecorder = null
        recordingFile?.delete()
        recordingFile = null
    }

    /**
     * Cleans up a recording file (for example, after it's been sent to Gemini).
     */
    fun deleteRecordingFile(file: File?) {
        try {
            file?.delete()
        } catch (e: Exception) {
            Log.e(TAG, "Error deleting recording file", e)
        }
    }
}
