package dev.lavatuner

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.*
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.*

sealed class Input(val text: String) {
    object Off : Input("Microphone off")
    object Starting : Input("Starting microphone")
    object Muted : Input("Microphone muted or blocked")
    object Busy : Input("Microphone interrupted")
    object Denied : Input("Microphone access needed")
    object BuiltIn : Input("Built-in microphone")
    object Other : Input("External microphone")
    object Unknown : Input("Input not identified")
    val listening get() = this == BuiltIn || this == Other || this == Unknown
}

class Microphone(private val context: Context) {
    private val manager = context.getSystemService(AudioManager::class.java)

    fun allowed() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun open(): AudioRecord? {
        val raw = manager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val sources = if (raw) intArrayOf(MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.MIC)
                      else intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        for (rate in intArrayOf(48000, 44100)) {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            for (source in sources) {
                val record = try {
                    AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate / 4))
                } catch (_: IllegalArgumentException) { continue }
                if (record.state == AudioRecord.STATE_INITIALIZED) {
                    val builtIn = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                    if (builtIn != null) record.preferredDevice = builtIn
                    try {
                        record.startRecording()
                        if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) return record
                    } catch (_: IllegalStateException) {
                        // Some HALs advertise unprocessed capture but cannot start it.
                    } catch (e: SecurityException) {
                        record.release()
                        throw e
                    }
                }
                record.release()
            }
        }
        return null
    }

    private fun route(record: AudioRecord, empty: Int): Input {
        if (manager.isMicrophoneMute || empty >= 12 ||
            (Build.VERSION.SDK_INT >= 29 && record.activeRecordingConfiguration?.isClientSilenced == true)) return Input.Muted
        return when (record.routedDevice?.type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> Input.BuiltIn
            null -> Input.Unknown
            else -> Input.Other
        }
    }

    /** One IO worker owns open/read/release. Only immutable analysis results cross to the UI. */
    suspend fun listen(bass: Boolean, send: (Input, Frame?) -> Unit) = withContext(Dispatchers.IO) {
        while (isActive) {
            if (!allowed()) {
                withContext(Dispatchers.Main) { send(Input.Denied, null) }
                break
            }
            var record: AudioRecord? = null
            try {
                record = open()
                if (record != null) {
                    val pcm = ShortArray(record.sampleRate / 50)
                    var detector = PitchDetector(record.sampleRate)
                    var empty = 0
                    var input: Input = Input.Starting
                    var checkAt = 0L
                    while (isActive && record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        val count = record.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
                        if (count <= 0) break
                        val now = SystemClock.elapsedRealtime()
                        var i = 0
                        while (i < count && pcm[i].toInt() == 0) i++
                        empty = if (i == count) empty + 1 else 0
                        if (now >= checkAt || empty == 12) {
                            val next = route(record, empty)
                            if (next != input && input != Input.Starting) detector = PitchDetector(record.sampleRate)
                            input = next
                            checkAt = now + 250
                        }
                        val frame = if (input.listening) detector.analyze(pcm, count, now, bass) else null
                        withContext(Dispatchers.Main) { send(input, frame) }
                    }
                }
            } catch (_: SecurityException) {
                if (!allowed()) {
                    withContext(Dispatchers.Main) { send(Input.Denied, null) }
                    break
                }
            } finally {
                record?.release()
            }
            withContext(Dispatchers.Main) { send(Input.Busy, null) }
            delay(1000)
        }
    }
}
