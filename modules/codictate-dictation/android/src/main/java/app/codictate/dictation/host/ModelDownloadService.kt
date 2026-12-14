package app.codictate.dictation.host

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi

/**
 * Keeps the Host's process running while a download is in flight, with a progress
 * notification, so leaving the screen or the app no longer stops it (on iOS a background
 * URLSession does this). Without it Android caches the backgrounded process within seconds,
 * freezes it and may kill it, and the download dies mid-stream.
 *
 * [ModelManager] calls [begin], [progress] and [end] around every download it runs, Speech
 * Models' and S1-mini's alike. While at least one is in flight the process holds:
 *
 * - on Android 14 and later, a user-initiated data transfer job ([ModelDownloadJobService]),
 *   the API Android recommends for a transfer the user started and follows;
 * - below Android 14, where that job does not exist, a foreground service
 *   ([ModelDownloadForegroundService]).
 *
 * Both are scheduled when the download starts, which is always from a tap in the app, while
 * it is visible. If Android refuses either, the download still runs, unprotected, as before.
 * The download itself always stays in [ModelManager]'s coroutine; the job or service only
 * holds the process and shows the notification. Everything here runs on the main thread.
 */
internal class DownloadKeepAlive(context: Context) {
  private val context = context.applicationContext
  private val main = Handler(Looper.getMainLooper())
  private val notifications = this.context.getSystemService(NotificationManager::class.java)

  private class Entry(val title: String, val bytes: Long, var fraction: Double)

  /** In start order. Only touched on the main thread. */
  private val entries = LinkedHashMap<String, Entry>()

  private var job: ModelDownloadJobService? = null
  private var jobParameters: JobParameters? = null
  private var jobScheduled = false
  private var service: ModelDownloadForegroundService? = null
  private var serviceStarted = false

  private var lastPercent = -1
  private var lastPostedAt = 0L

  /** A download named [title] (its user-facing name) of [bytes] bytes started. */
  fun begin(key: String, title: String, bytes: Long) = onMain {
    entries[key] = Entry(title, bytes, 0.0)
    hold()
    post(force = true)
  }

  /** Called for every progress value; the notification follows at most twice a second. */
  fun progress(key: String, fraction: Double) = onMain {
    val entry = entries[key] ?: return@onMain
    entry.fraction = fraction.coerceIn(0.0, 1.0)
    post(force = false)
  }

  fun end(key: String) = onMain {
    if (entries.remove(key) == null) return@onMain
    if (entries.isEmpty()) release() else post(force = true)
  }

  // MARK: Holding the process

  private fun hold() {
    ensureChannel()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) scheduleJob() else startService()
  }

  @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
  private fun scheduleJob() {
    if (jobScheduled) {
      // A download joined a running job: tell Android the transfer grew.
      val running = job
      val parameters = jobParameters
      if (running != null && parameters != null) {
        running.updateEstimatedNetworkBytes(parameters, remainingBytes(), 0)
      }
      return
    }
    val scheduler = context.getSystemService(JobScheduler::class.java)
    val info = JobInfo.Builder(JOB_ID, ComponentName(context, ModelDownloadJobService::class.java))
      .setUserInitiated(true)
      .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
      .setEstimatedNetworkBytes(remainingBytes(), 0)
      .build()
    val result = try {
      scheduler.schedule(info)
    } catch (error: RuntimeException) {
      Log.w(TAG, "Could not schedule the download job; downloading without it", error)
      JobScheduler.RESULT_FAILURE
    }
    jobScheduled = result == JobScheduler.RESULT_SUCCESS
    Log.i(TAG, if (jobScheduled) "Download job scheduled" else "Download job refused; downloading without it")
  }

  private fun startService() {
    if (serviceStarted) return
    val intent = Intent(context, ModelDownloadForegroundService::class.java)
    serviceStarted = try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent) else context.startService(intent)
      true
    } catch (error: RuntimeException) {
      // ForegroundServiceStartNotAllowedException, an IllegalStateException, from the background.
      Log.w(TAG, "Could not start the download service; downloading without it", error)
      false
    }
  }

  private fun release() {
    lastPercent = -1
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      val running = job
      val parameters = jobParameters
      job = null
      jobParameters = null
      if (jobScheduled) {
        jobScheduled = false
        if (running != null && parameters != null) {
          running.jobFinished(parameters, false)
        } else {
          context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
        }
      }
      Log.i(TAG, "Download job finished")
    } else {
      val running = service
      service = null
      serviceStarted = false
      running?.finish()
    }
  }

  // MARK: Called by the job and the service

  /** The job started. False when every download already ended, so it ends at once. */
  @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
  fun attach(running: ModelDownloadJobService, parameters: JobParameters): Boolean {
    if (entries.isEmpty()) {
      jobScheduled = false
      return false
    }
    job = running
    jobParameters = parameters
    running.setNotification(parameters, NOTIFICATION_ID, notification(), JobService.JOB_END_NOTIFICATION_POLICY_REMOVE)
    Log.i(TAG, "Download job running")
    return true
  }

  /** Android stopped the job early; the downloads go on without it, as they can. */
  @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
  fun detach(parameters: JobParameters) {
    if (jobParameters !== parameters) return
    Log.w(TAG, "Download job stopped by the system (reason ${parameters.stopReason})")
    job = null
    jobParameters = null
    jobScheduled = false
  }

  /** The service started: it must be in the foreground now, even if it then stops. */
  fun attach(running: ModelDownloadForegroundService) {
    running.startForeground(NOTIFICATION_ID, notification())
    if (entries.isEmpty()) {
      serviceStarted = false
      running.finish()
      return
    }
    service = running
    Log.i(TAG, "Download service running")
  }

  // MARK: The notification

  private fun post(force: Boolean) {
    if (entries.isEmpty()) return
    val percent = percent()
    val now = SystemClock.elapsedRealtime()
    if (!force && (percent == lastPercent || now - lastPostedAt < UPDATE_INTERVAL_MS)) return
    lastPercent = percent
    lastPostedAt = now
    val notification = notification()
    val running = job
    val parameters = jobParameters
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && running != null && parameters != null) {
      running.setNotification(parameters, NOTIFICATION_ID, notification, JobService.JOB_END_NOTIFICATION_POLICY_REMOVE)
    } else if (service != null) {
      notifications.notify(NOTIFICATION_ID, notification)
    }
  }

  private fun remainingBytes(): Long = entries.values.sumOf { (it.bytes * (1 - it.fraction)).toLong() }

  private fun percent(): Int {
    val total = entries.values.sumOf { it.bytes }.coerceAtLeast(1)
    val done = entries.values.sumOf { it.bytes * it.fraction }
    return (done * 100 / total).toInt().coerceIn(0, 100)
  }

  private fun notification(): Notification {
    val title = entries.values.singleOrNull()?.let { "Downloading ${it.title}" }
      ?: "Downloading ${entries.size} models"
    val percent = percent()
    val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      Notification.Builder(context, CHANNEL_ID)
    } else {
      @Suppress("DEPRECATION")
      Notification.Builder(context).setPriority(Notification.PRIORITY_LOW)
    }
    builder
      .setSmallIcon(android.R.drawable.stat_sys_download)
      .setContentTitle(title)
      .setContentText(if (entries.size > 1) "$percent%, ${entries.values.joinToString(", ") { it.title }}" else "$percent%")
      .setProgress(100, percent, false)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setShowWhen(false)
      .setCategory(Notification.CATEGORY_PROGRESS)
    openAppIntent()?.let { builder.setContentIntent(it) }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
    }
    return builder.build()
  }

  private fun openAppIntent(): PendingIntent? {
    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
    return PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
  }

  private fun ensureChannel() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    if (notifications.getNotificationChannel(CHANNEL_ID) != null) return
    // Default importance, so it shows with the other notifications and in the status bar (a
    // low one folds into the silent row on some phones), but without sound or vibration.
    val channel = NotificationChannel(CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_DEFAULT).apply {
      description = "Progress of Speech Model and S1-mini downloads"
      setSound(null, null)
      enableVibration(false)
      setShowBadge(false)
    }
    notifications.createNotificationChannel(channel)
  }

  private fun onMain(block: () -> Unit) {
    if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
  }

  companion object {
    private const val TAG = "CodictateModels"
    private const val CHANNEL_ID = "downloads"
    private const val NOTIFICATION_ID = 4101
    private const val JOB_ID = 4101
    private const val UPDATE_INTERVAL_MS = 500L

    @Volatile private var instance: DownloadKeepAlive? = null

    fun get(context: Context): DownloadKeepAlive =
      instance ?: synchronized(this) {
        instance ?: DownloadKeepAlive(context).also { instance = it }
      }
  }
}

/** Android 14 and later: the user-initiated data transfer job that holds [DownloadKeepAlive]'s downloads. */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class ModelDownloadJobService : JobService() {
  override fun onStartJob(params: JobParameters): Boolean = DownloadKeepAlive.get(this).attach(this, params)

  /** Not rescheduled: the downloads run in the Host, and a retry is the user's tap, which resumes. */
  override fun onStopJob(params: JobParameters): Boolean {
    DownloadKeepAlive.get(this).detach(params)
    return false
  }
}

/**
 * Below Android 14: the foreground service that holds [DownloadKeepAlive]'s downloads. It
 * declares no foreground service type, which only Android 14 and later require, and it is
 * never started there.
 */
class ModelDownloadForegroundService : Service() {
  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    DownloadKeepAlive.get(this).attach(this)
    return START_NOT_STICKY
  }

  internal fun finish() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      stopForeground(STOP_FOREGROUND_REMOVE)
    } else {
      @Suppress("DEPRECATION")
      stopForeground(true)
    }
    stopSelf()
  }
}
