package app.codictate.dictation.host

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Records the microphone to a 16 kHz mono 16-bit PCM WAV file, the format every engine reads
 * (iOS records the same with `AVAudioRecorder`). One recording per instance: [start], then
 * [stop] or [discard].
 *
 * Captures from `VOICE_RECOGNITION` (tuned for speech, no automatic gain on most phones),
 * falling back to `MIC` where a phone does not offer it. Samples are written to the file as
 * they arrive on a dedicated thread; [stop] fills in the RIFF sizes.
 */
class WavRecorder(private val file: File) {
  private var record: AudioRecord? = null
  private var thread: Thread? = null
  @Volatile private var running = false
  @Volatile private var dataBytes = 0L
  @Volatile private var failure: String? = null

  /** Starts capturing. Returns null on success, or the message to show. Needs RECORD_AUDIO. */
  @SuppressLint("MissingPermission")
  fun start(): String? {
    val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING)
    if (minBuffer <= 0) return "Could not prepare the microphone for recording."
    val bufferBytes = maxOf(minBuffer * 2, SAMPLE_RATE * BYTES_PER_SAMPLE / 5)

    val audio = openAudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, bufferBytes)
      ?: openAudioRecord(MediaRecorder.AudioSource.MIC, bufferBytes)
      ?: return "Could not prepare the microphone for recording."

    val output = try {
      file.parentFile?.mkdirs()
      RandomAccessFile(file, "rw").apply {
        setLength(0)
        write(header(0))
      }
    } catch (error: Exception) {
      audio.release()
      return "Could not create the recording file: ${error.message}"
    }

    try {
      audio.startRecording()
    } catch (error: IllegalStateException) {
      audio.release()
      output.close()
      return "Could not start microphone recording in the app."
    }
    if (audio.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
      audio.release()
      output.close()
      return "Microphone did not enter recording state."
    }

    record = audio
    running = true
    dataBytes = 0
    thread = Thread({ capture(audio, output, bufferBytes) }, "CodictateWavRecorder").apply {
      priority = Thread.MAX_PRIORITY
      start()
    }
    return null
  }

  /**
   * Stops, finalizes the WAV header and returns the PCM byte count (0 means no audio). Throws
   * [HostException] when capture failed while recording.
   */
  fun stop(): Long {
    finish()
    failure?.let { throw HostException(it) }
    return dataBytes
  }

  /** Stops and deletes the file. */
  fun discard() {
    finish()
    file.delete()
  }

  private fun finish() {
    running = false
    try {
      record?.stop()
    } catch (_: IllegalStateException) {
    }
    thread?.join(JOIN_TIMEOUT_MS)
    thread = null
    record?.release()
    record = null
  }

  private fun capture(audio: AudioRecord, output: RandomAccessFile, bufferBytes: Int) {
    val buffer = ByteArray(bufferBytes)
    try {
      output.use { out ->
        while (running) {
          val count = audio.read(buffer, 0, buffer.size)
          if (count > 0) {
            out.write(buffer, 0, count)
            dataBytes += count
          } else if (count < 0) {
            if (running) failure = "Microphone recording failed (error $count)."
            break
          }
        }
        // Whatever the last read returned after stop() is already written.
        out.seek(0)
        out.write(header(dataBytes))
      }
    } catch (error: Exception) {
      Log.e(TAG, "Recording failed", error)
      failure = "Microphone recording failed: ${error.message}"
    }
  }

  @SuppressLint("MissingPermission")
  private fun openAudioRecord(source: Int, bufferBytes: Int): AudioRecord? = try {
    AudioRecord(source, SAMPLE_RATE, CHANNEL, ENCODING, bufferBytes).takeIf {
      if (it.state == AudioRecord.STATE_INITIALIZED) true else {
        it.release()
        false
      }
    }
  } catch (error: Exception) {
    Log.w(TAG, "AudioRecord source $source unavailable: ${error.message}")
    null
  }

  companion object {
    private const val TAG = "CodictateRecorder"
    const val SAMPLE_RATE = 16_000
    private const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
    private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
    private const val BYTES_PER_SAMPLE = 2
    private const val JOIN_TIMEOUT_MS = 2_000L

    /** The 44-byte canonical RIFF/WAVE header for [dataBytes] of 16 kHz mono PCM16. */
    fun header(dataBytes: Long): ByteArray {
      val byteRate = SAMPLE_RATE * BYTES_PER_SAMPLE
      return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray(Charsets.US_ASCII))
        putInt((36 + dataBytes).toInt())
        put("WAVE".toByteArray(Charsets.US_ASCII))
        put("fmt ".toByteArray(Charsets.US_ASCII))
        putInt(16) // PCM fmt chunk size
        putShort(1) // PCM
        putShort(1) // mono
        putInt(SAMPLE_RATE)
        putInt(byteRate)
        putShort(BYTES_PER_SAMPLE.toShort()) // block align
        putShort(16) // bits per sample
        put("data".toByteArray(Charsets.US_ASCII))
        putInt(dataBytes.toInt())
      }.array()
    }
  }
}
