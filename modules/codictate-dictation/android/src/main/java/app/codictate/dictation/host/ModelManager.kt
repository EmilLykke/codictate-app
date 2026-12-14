package app.codictate.dictation.host

import android.content.Context
import android.os.SystemClock
import android.util.Log
import app.codictate.dictation.PinnedFile
import app.codictate.dictation.PunctuationModel
import app.codictate.dictation.SpeechModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** A failure whose message is the one to show, unchanged. */
class HostException(message: String) : Exception(message)

/**
 * Every Speech Model's files: where they live, whether they are installed, and the one
 * downloader in the process. The port of `targets/codictateapp/ModelManager.swift` plus
 * the read side of `AppGroupModelManager.swift`.
 *
 * Files live in the app's no-backup storage (`noBackupFilesDir/models/`), never shared
 * storage, and are kept out of Auto Backup. A download runs in the Host's process scope, so
 * it survives the JS screen that started it, and [DownloadKeepAlive] holds the process with
 * a progress notification while it runs, so it survives leaving the app too. It writes to
 * `models/.partial/`, resumes from
 * there with an HTTP Range request (guarded by `If-Range` on the server's ETag, so an
 * unpinned `main` file that changed restarts rather than splicing two versions), checks the
 * size and sha256 where iOS pins them, and only then renames the file into place.
 */
class ModelManager internal constructor(
  context: Context,
  private val settings: HostSettings,
  private val events: HostEvents,
  private val scope: CoroutineScope,
) {
  /** Called whenever a Speech Model's installed or downloading state may have changed. */
  internal var onInstallStateChange: () -> Unit = {}

  val modelsDirectory = File(context.noBackupFilesDir, "models")
  val punctuationModelDirectory = File(modelsDirectory, PunctuationModel.DIRECTORY_NAME)
  private val partialDirectory = File(modelsDirectory, ".partial")

  private class Download(val job: Job, val result: CompletableDeferred<String>)

  private val lock = Any()
  private val downloads = mutableMapOf<SpeechModel, Download>()
  private val progress = ConcurrentHashMap<SpeechModel, Double>()
  private val keepAlive = DownloadKeepAlive.get(context)

  // MARK: Reading

  fun weightsFile(model: SpeechModel): File = File(modelsDirectory, model.filename)

  /** The weights are on disk at their `minBytes` floor. */
  fun weightsArePresent(model: SpeechModel): Boolean = weightsFile(model).length() >= model.minBytes

  /** Every ekko-pnc runtime file is on disk at its pinned size. */
  val punctuationModelIsInstalled: Boolean
    get() = PunctuationModel.runtimeFiles.all {
      File(punctuationModelDirectory, it.path).length() == it.pinned.bytes
    }

  /** ekko is ready only with its Punctuation Model too, as on iOS. */
  fun isReady(model: SpeechModel): Boolean = when (model) {
    SpeechModel.EKKO -> weightsArePresent(model) && punctuationModelIsInstalled
    else -> weightsArePresent(model)
  }

  /** The installed weights' path, or null when the Speech Model is not ready. */
  fun installedPath(model: SpeechModel): String? =
    if (isReady(model)) weightsFile(model).absolutePath else null

  /** Bytes on disk, counting ekko-pnc's runtime files for ekko, which downloads them. */
  fun installedBytes(model: SpeechModel): Long {
    var bytes = weightsFile(model).length()
    if (model == SpeechModel.EKKO) {
      bytes += PunctuationModel.runtimeFiles.sumOf { File(punctuationModelDirectory, it.path).length() }
    }
    return bytes
  }

  fun isDownloading(model: SpeechModel): Boolean = synchronized(lock) { downloads.containsKey(model) }

  /** The last progress of a download in flight, so a screen opened mid-download shows it. */
  fun downloadProgress(model: SpeechModel): Double? = if (isDownloading(model)) progress[model] ?: 0.0 else null

  // MARK: Downloading

  /**
   * Makes a Speech Model's files present and returns the weights' path. Joins a download
   * already running for it. Rejects a Speech Model whose engine is not on Android yet.
   * Progress goes to every [HostListener] as `onModelProgress`, whoever asked.
   */
  suspend fun ensure(model: SpeechModel): String {
    if (!EngineFactory.supports(model)) {
      throw HostException("Downloading ${model.label} is not available on Android yet.")
    }
    installedPath(model)?.let { return it }
    val download = synchronized(lock) { downloads[model] ?: startDownload(model) }
    return download.result.await()
  }

  /** Under [lock]. */
  private fun startDownload(model: SpeechModel): Download {
    val result = CompletableDeferred<String>()
    var failure: String? = null
    val job = scope.launch(start = CoroutineStart.LAZY) {
      try {
        result.complete(runDownload(model))
      } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
      } catch (error: Throwable) {
        // Answered here, never rethrown: an uncaught failure in the Host's scope would
        // crash the process.
        Log.w(TAG, "${model.id} download failed", error)
        val answer = asHostException(model, error)
        failure = answer.message
        result.completeExceptionally(answer)
      }
    }
    val download = Download(job, result)
    downloads[model] = download
    job.invokeOnCompletion { cause ->
      if (cause != null && !result.isCompleted) {
        result.completeExceptionally(asHostException(model, cause))
      }
      synchronized(lock) {
        if (downloads[model] === download) downloads.remove(model)
      }
      Log.i(TAG, "${model.id} download ended (${cause?.message ?: failure ?: "installed"})")
      events.emit { it.onModelDownloadEnded(model) }
      onInstallStateChange()
    }
    job.start()
    // In flight now: Dictation Readiness turns `weightsMissing` into `downloadInProgress`.
    scope.launch { onInstallStateChange() }
    return download
  }

  private class Part(val url: String, val destination: File, val pinned: PinnedFile?, val minBytes: Long) {
    val expectedBytes: Long get() = pinned?.bytes ?: minBytes
  }

  /** What is still missing: ekko is its GGUF plus ekko-pnc's runtime files, one progress value. */
  private fun missingParts(model: SpeechModel): List<Part> {
    val parts = mutableListOf<Part>()
    if (!weightsArePresent(model)) {
      parts += Part(model.url, weightsFile(model), model.pinnedFile, model.minBytes)
    }
    if (model == SpeechModel.EKKO) {
      for (file in PunctuationModel.runtimeFiles) {
        val destination = File(punctuationModelDirectory, file.path)
        if (destination.length() != file.pinned.bytes) {
          parts += Part(file.url, destination, file.pinned, file.pinned.bytes)
        }
      }
    }
    return parts
  }

  private suspend fun runDownload(model: SpeechModel): String {
    val parts = missingParts(model)
    val totalBytes = parts.sumOf { it.expectedBytes }
    val key = "speech:${model.id}"
    val reporter = ProgressReporter { fraction ->
      progress[model] = fraction
      keepAlive.progress(key, fraction)
      events.emit { it.onModelProgress(model, fraction) }
    }
    keepAlive.begin(key, model.label, totalBytes)
    try {
      reporter.report(0.0, force = true)
      var doneBytes = 0.0
      for (part in parts) {
        downloadFile(part) { fraction ->
          reporter.report((doneBytes + fraction * part.expectedBytes) / totalBytes.coerceAtLeast(1))
        }
        doneBytes += part.expectedBytes
        if (part.destination == weightsFile(model)) {
          settings.recordVerifiedSha256(model, part.pinned?.sha256)
          removeRetiredWeights(model)
        }
      }
      reporter.report(1.0, force = true)
    } finally {
      keepAlive.end(key)
      progress.remove(model)
    }

    return installedPath(model) ?: throw HostException("${model.label} download is incomplete.")
  }

  /** One file: resume or start, verify, then rename into place. */
  private suspend fun downloadFile(part: Part, onFraction: (Double) -> Unit) {
    partialDirectory.mkdirs()
    val name = part.destination.name
    val partial = File(partialDirectory, "$name.part")
    val etagFile = File(partialDirectory, "$name.etag")

    fetch(part, partial, etagFile, onFraction)

    // Verify before installing: a file that does not match never becomes the Speech Model.
    val size = partial.length()
    val pinned = part.pinned
    if (pinned != null) {
      if (size != pinned.bytes) {
        discard(partial, etagFile)
        throw HostException("$name download has the wrong size.")
      }
      if (sha256(partial) != pinned.sha256) {
        discard(partial, etagFile)
        throw HostException("$name download failed integrity verification.")
      }
    } else if (size < part.minBytes) {
      discard(partial, etagFile)
      throw HostException("$name download has the wrong size.")
    }

    part.destination.parentFile?.mkdirs()
    if (part.destination.exists() && !part.destination.delete()) {
      throw HostException("Could not replace $name.")
    }
    if (!partial.renameTo(part.destination)) {
      throw HostException("Could not install $name.")
    }
    etagFile.delete()
    Log.i(TAG, "Installed $name ($size bytes)")
  }

  /**
   * One pinned file that is not a Speech Model's (S1-mini, the Formatting Model), with the same
   * resume, size and sha256 checks, install step and keep-alive notification, which names it
   * [title]. The caller keeps it single-flight.
   */
  internal suspend fun downloadPinnedFile(
    url: String,
    destination: File,
    pinned: PinnedFile,
    title: String,
    onFraction: (Double) -> Unit,
  ) {
    val key = "file:${destination.name}"
    keepAlive.begin(key, title, pinned.bytes)
    try {
      downloadFile(Part(url, destination, pinned, pinned.bytes)) { fraction ->
        keepAlive.progress(key, fraction)
        onFraction(fraction)
      }
    } finally {
      keepAlive.end(key)
    }
  }

  /** Removes a [downloadPinnedFile] file and its partial download. */
  internal fun deletePinnedFile(destination: File) {
    destination.delete()
    File(partialDirectory, "${destination.name}.part").delete()
    File(partialDirectory, "${destination.name}.etag").delete()
  }

  private suspend fun fetch(part: Part, partial: File, etagFile: File, onFraction: (Double) -> Unit) {
    var existing = if (partial.exists()) partial.length() else 0L
    val etag = etagFile.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
    val connection = open(part.url, existing, etag)
    try {
      val code = connection.responseCode
      val append: Boolean
      val total: Long
      when (code) {
        HttpURLConnection.HTTP_PARTIAL -> {
          append = true
          total = contentRangeTotal(connection) ?: (existing + connection.contentLengthLong)
        }
        HttpURLConnection.HTTP_OK -> {
          append = false
          existing = 0
          total = connection.contentLengthLong
        }
        RANGE_NOT_SATISFIABLE -> {
          // The partial file already holds every byte; verification decides.
          if (existing > 0) return
          throw HostException("Model download failed with HTTP $code.")
        }
        else -> throw HostException("Model download failed with HTTP $code.")
      }
      connection.getHeaderField("ETag")?.let { etagFile.writeText(it) } ?: etagFile.delete()

      var written = existing
      connection.inputStream.use { input ->
        FileOutputStream(partial, append).use { output ->
          val buffer = ByteArray(BUFFER_BYTES)
          while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
            written += count
            if (total > 0) onFraction(written.toDouble() / total)
          }
        }
      }
      if (total > 0 && written != total) {
        // Kept for the next attempt to resume from.
        throw HostException("Model download was interrupted. Try again to resume it.")
      }
    } finally {
      connection.disconnect()
    }
  }

  /**
   * Follows redirects by hand (Hugging Face answers 302 to its CDN, sometimes with a relative
   * Location) so the Range and If-Range headers go to every hop.
   */
  private fun open(url: String, resumeFrom: Long, etag: String?): HttpURLConnection {
    var current = URL(url)
    repeat(MAX_REDIRECTS) {
      val connection = (current.openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = CONNECT_TIMEOUT_MS
        readTimeout = READ_TIMEOUT_MS
        setRequestProperty("User-Agent", "Codictate-Android")
        setRequestProperty("Accept-Encoding", "identity")
        if (resumeFrom > 0) {
          setRequestProperty("Range", "bytes=$resumeFrom-")
          if (etag != null) setRequestProperty("If-Range", etag)
        }
      }
      val code = connection.responseCode
      val location = connection.getHeaderField("Location")
      if (code in 300..399 && location != null) {
        connection.disconnect()
        current = URL(current, location)
      } else {
        return connection
      }
    }
    throw HostException("Model download was redirected too many times.")
  }

  private fun contentRangeTotal(connection: HttpURLConnection): Long? =
    connection.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()

  private fun discard(partial: File, etagFile: File) {
    partial.delete()
    etagFile.delete()
  }

  private fun asHostException(model: SpeechModel, error: Throwable): Throwable = when (error) {
    is HostException -> error
    is kotlinx.coroutines.CancellationException -> HostException("${model.label} download was cancelled.")
    is IOException -> HostException(
      "${model.label} download failed: ${error.message ?: "network error"}. Check your connection and try again.",
    )
    else -> HostException("${model.label} download failed: ${error.message ?: error.javaClass.simpleName}")
  }

  // MARK: Deleting

  /**
   * Deletes the [SpeechModel.retiredFilenames] of every Speech Model whose current weights
   * are installed, so a phone never keeps both. Runs at launch ([CodictateHost]) and after
   * each download. A retired file whose replacement is not installed yet stays until it is,
   * but it never counts as installed.
   */
  fun removeRetiredWeights() {
    for (model in SpeechModel.entries) removeRetiredWeights(model)
  }

  private fun removeRetiredWeights(model: SpeechModel) {
    if (model.retiredFilenames.isEmpty() || !weightsArePresent(model)) return
    deleteRetiredWeights(model)
  }

  private fun deleteRetiredWeights(model: SpeechModel) {
    for (name in model.retiredFilenames) {
      val file = File(modelsDirectory, name)
      if (file.exists() && file.delete()) Log.i(TAG, "Deleted retired $name")
      File(partialDirectory, "$name.part").delete()
      File(partialDirectory, "$name.etag").delete()
    }
  }

  /**
   * Removes a Speech Model's files, its partial download and its verified-sha256 record. A
   * download in flight for it is cancelled and its waiters are answered "X was deleted.".
   * Deleting ekko removes ekko-pnc too, as on iOS. The caller releases any engine first
   * ([CodictateHost.deleteModel]); on Linux a file an engine still maps stays readable to it.
   */
  fun delete(model: SpeechModel) {
    synchronized(lock) { downloads[model] }?.let { download ->
      download.result.completeExceptionally(HostException("${model.label} was deleted."))
      download.job.cancel()
    }
    settings.recordVerifiedSha256(model, null)
    weightsFile(model).delete()
    File(partialDirectory, "${model.filename}.part").delete()
    File(partialDirectory, "${model.filename}.etag").delete()
    deleteRetiredWeights(model)
    if (model == SpeechModel.EKKO) {
      punctuationModelDirectory.deleteRecursively()
      for (file in PunctuationModel.runtimeFiles) {
        File(partialDirectory, "${file.path}.part").delete()
        File(partialDirectory, "${file.path}.etag").delete()
      }
    }
    onInstallStateChange()
  }

  /** Throttles progress to about one event per 100 ms or half a percent. */
  private class ProgressReporter(private val send: (Double) -> Unit) {
    private var lastFraction = -1.0
    private var lastAt = 0L

    fun report(fraction: Double, force: Boolean = false) {
      val clamped = fraction.coerceIn(0.0, 1.0)
      val now = SystemClock.elapsedRealtime()
      if (!force && clamped - lastFraction < 0.005 && now - lastAt < 100) return
      if (!force && clamped <= lastFraction) return
      lastFraction = clamped
      lastAt = now
      send(clamped)
    }
  }

  private companion object {
    const val TAG = "CodictateModels"
    const val BUFFER_BYTES = 256 * 1024
    const val MAX_REDIRECTS = 10
    const val CONNECT_TIMEOUT_MS = 15_000
    const val READ_TIMEOUT_MS = 30_000
    const val RANGE_NOT_SATISFIABLE = 416

    fun sha256(file: File): String {
      val digest = MessageDigest.getInstance("SHA-256")
      file.inputStream().use { input ->
        val buffer = ByteArray(1024 * 1024)
        while (true) {
          val count = input.read(buffer)
          if (count < 0) break
          digest.update(buffer, 0, count)
        }
      }
      return digest.digest().joinToString("") { "%02x".format(it) }
    }
  }
}
