package app.codictate.dictation.host

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import app.codictate.dictation.R

/**
 * The recording notification, Android's stand-in for iOS's Live Activity, and the
 * `microphone` foreground service that holds it (ADR-0005). It follows the in-app (`host`)
 * and Quick Settings tile (`intent`) Dictation turns: Recording with the elapsed time and a
 * Stop action, then Transcribing (with the Long-recording caution when the wait will be
 * long), then a failure notice if it failed. The service keeps the microphone open and the process running when the user leaves
 * the app mid-turn; without it Android silences a backgrounded app's microphone.
 *
 * Keyboard turns (and any other source) have none: the shown input method holds the
 * microphone by itself, and hiding it discards the turn.
 *
 * A tile turn starts here, through [startTileTurn], so the service is in the foreground
 * before the microphone opens. An in-app turn starts in the app, which is visible, and the
 * service follows when it records. Everything runs on the main thread.
 */
internal class RecordingNotification private constructor(context: Context) : HostListener {
  private val context = context.applicationContext
  private val notifications = this.context.getSystemService(NotificationManager::class.java)
  private val host by lazy { CodictateHost.get(this.context) }

  private var service: DictationForegroundService? = null
  private var serviceRequested = false
  /** The turn the notification follows, its source and when it started recording. */
  private var turnSource: String? = null
  private var recordingSince = 0L

  // MARK: Entry points

  /**
   * The tile's tap: starts the service, which starts the turn once it is in the foreground.
   * Returns false when Android refused the service, so the tile can tell the user.
   */
  fun startTileTurn(): Boolean = startService(ACTION_START_TILE_TURN)

  /** The service started; [action] is its intent's. */
  fun attach(running: DictationForegroundService, action: String?) {
    service = running
    when (action) {
      ACTION_STOP -> {
        // Sent by the notification's Stop: a plain start, which owes no foreground.
        Log.i(TAG, "Stop from the recording notification")
        host.recorder.stop()
        if (turnSource == null) release()
      }
      ACTION_START_TILE_TURN -> {
        turnSource = DictationSource.INTENT
        recordingSince = System.currentTimeMillis()
        if (!enterForeground(running, recordingNotification())) {
          // Android refused the microphone service: the turn would record silence.
          turnSource = null
          release()
          showEnded(DictationSource.INTENT, failure = "Codictate could not use the microphone from Quick Settings. Open the app and try again.")
          return
        }
        host.recorder.start(DictationSource.INTENT)
      }
      else -> {
        // An in-app turn already recording. A service started for the foreground must enter
        // it before it stops, or Android ends the process, so it does even when the turn
        // ended meanwhile.
        val held = enterForeground(running, currentNotification())
        if (!held || turnSource == null) release()
      }
    }
  }

  // MARK: HostListener

  override fun onDictationStateChange(phase: String, error: String?, source: String?) {
    if (source != DictationSource.HOST && source != DictationSource.INTENT) return
    when (phase) {
      DictationPhase.RECORDING.id -> {
        turnSource = source
        recordingSince = System.currentTimeMillis()
        if (service == null && !serviceRequested) startService(ACTION_HOLD) else update(recordingNotification())
      }
      DictationPhase.STOP_REQUESTED.id, DictationPhase.PROCESSING.id ->
        if (turnSource == source) update(transcribingNotification())
      DictationPhase.READY.id -> if (turnSource == source) finish(source, failure = null)
      // Cancelled, a tile turn copied to the clipboard (its onTranscript came first), or no words.
      DictationPhase.IDLE.id -> if (turnSource == source) {
        turnSource = null
        release()
      }
      DictationPhase.FAILED.id -> {
        // A blocked tile turn fails before it records, so it may not be followed yet.
        if (turnSource == source || (source == DictationSource.INTENT && serviceRequested)) {
          finish(source, failure = error ?: "Dictation failed.")
        }
      }
    }
  }

  override fun onTranscript(transcript: String, source: String) {
    if (source != turnSource || transcript.isEmpty()) return
    finish(source, failure = null)
  }

  // MARK: Service

  private fun startService(action: String): Boolean {
    ensureChannel()
    val intent = Intent(context, DictationForegroundService::class.java).setAction(action)
    serviceRequested = try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent) else context.startService(intent)
      true
    } catch (error: RuntimeException) {
      // ForegroundServiceStartNotAllowedException (an IllegalStateException) from the background.
      Log.w(TAG, "Could not start the recording service ($action)", error)
      false
    }
    return serviceRequested
  }

  private fun enterForeground(running: DictationForegroundService, notification: Notification): Boolean = try {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      running.startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
    } else {
      running.startForeground(NOTIFICATION_ID, notification)
    }
    Log.i(TAG, "Recording service in the foreground for a $turnSource turn")
    true
  } catch (error: RuntimeException) {
    // SecurityException: Android 14 and later refuse a microphone service started while the
    // app is in the background, unless an exemption applies.
    val refused = error is SecurityException ||
      (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && error is ForegroundServiceStartNotAllowedException)
    Log.w(TAG, "Recording service refused the foreground (refused=$refused)", error)
    false
  }

  private fun finish(source: String, failure: String?) {
    turnSource = null
    release()
    showEnded(source, failure)
    // The notification showed the tile turn's failure; the app's foreground flush must not.
    if (source == DictationSource.INTENT && failure != null) host.recorder.acknowledge(DictationSource.INTENT)
  }

  private fun release() {
    val running = service
    service = null
    serviceRequested = false
    running?.finish()
  }

  // MARK: Notifications

  private fun update(notification: Notification) {
    if (service == null) return
    try {
      notifications.notify(NOTIFICATION_ID, notification)
    } catch (error: RuntimeException) {
      Log.w(TAG, "Could not update the recording notification", error)
    }
  }

  private fun currentNotification(): Notification {
    val phase = host.recorder.snapshot().phase
    return if (phase == DictationPhase.RECORDING || phase == DictationPhase.START) recordingNotification() else transcribingNotification()
  }

  private fun recordingNotification(): Notification = builder()
    .setContentTitle("Recording")
    .setContentText(if (turnSource == DictationSource.INTENT) "Tap Stop to copy the text" else "Tap Stop to add the text to your draft")
    .setWhen(recordingSince)
    .setShowWhen(true)
    .setUsesChronometer(true)
    .setOngoing(true)
    .addAction(Notification.Action.Builder(null, "Stop", serviceIntent(ACTION_STOP)).build())
    .build()

  /** With the Long-recording caution when the wait will be long. */
  private fun transcribingNotification(): Notification = builder()
    .setContentTitle("Transcribing")
    .setContentText(LongRecordingCaution.current(host))
    .setProgress(0, 0, true)
    .setShowWhen(false)
    .setOngoing(true)
    .build()

  /**
   * The turn's outcome, after the service has stopped; dismisses itself. A failure always
   * shows. A delivered in-app turn shows nothing: its text is in the app. A tile turn shows
   * "Copied to clipboard" only below Android 13, which shows its own copy confirmation
   * (developer.android.com, "Copy and paste": avoid duplicate notifications).
   */
  private fun showEnded(source: String, failure: String?) {
    val builder = builder().setShowWhen(false).setAutoCancel(true)
    when {
      failure != null -> builder.setContentTitle("Dictation failed").setContentText(failure)
        .setStyle(Notification.BigTextStyle().bigText(failure))
        .setTimeoutAfter(FAILURE_VISIBLE_MS)
      source == DictationSource.INTENT && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ->
        builder.setContentTitle("Copied to clipboard").setTimeoutAfter(DONE_VISIBLE_MS)
      else -> return
    }
    try {
      notifications.notify(ENDED_NOTIFICATION_ID, builder.build())
    } catch (error: RuntimeException) {
      Log.w(TAG, "Could not show the dictation's outcome", error)
    }
  }

  private fun builder(): Notification.Builder {
    val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      Notification.Builder(context, CHANNEL_ID)
    } else {
      @Suppress("DEPRECATION")
      Notification.Builder(context).setPriority(Notification.PRIORITY_DEFAULT)
    }
    builder
      .setSmallIcon(R.drawable.codictate_qs_mic)
      .setOnlyAlertOnce(true)
      .setCategory(Notification.CATEGORY_SERVICE)
      .setVisibility(Notification.VISIBILITY_PUBLIC)
    openAppIntent()?.let { builder.setContentIntent(it) }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
    }
    return builder
  }

  private fun serviceIntent(action: String): PendingIntent {
    val intent = Intent(context, DictationForegroundService::class.java).setAction(action)
    return PendingIntent.getService(context, action.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
  }

  private fun openAppIntent(): PendingIntent? {
    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
    return PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
  }

  private fun ensureChannel() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    if (notifications.getNotificationChannel(CHANNEL_ID) != null) return
    // Default importance, so it shows in the status bar, but silent, like the downloads'.
    val channel = NotificationChannel(CHANNEL_ID, "Dictation", NotificationManager.IMPORTANCE_DEFAULT).apply {
      description = "Recording and transcribing a dictation"
      setSound(null, null)
      enableVibration(false)
      setShowBadge(false)
    }
    notifications.createNotificationChannel(channel)
  }

  companion object {
    private const val TAG = "CodictateHost"
    private const val CHANNEL_ID = "dictation"
    private const val NOTIFICATION_ID = 4201
    private const val ENDED_NOTIFICATION_ID = 4202
    private const val DONE_VISIBLE_MS = 2_000L
    private const val FAILURE_VISIBLE_MS = 8_000L

    const val ACTION_START_TILE_TURN = "app.codictate.dictation.action.START_TILE_TURN"
    const val ACTION_HOLD = "app.codictate.dictation.action.HOLD_TURN"
    const val ACTION_STOP = "app.codictate.dictation.action.STOP_TURN"

    @Volatile private var instance: RecordingNotification? = null

    fun get(context: Context): RecordingNotification =
      instance ?: synchronized(this) {
        instance ?: RecordingNotification(context).also { instance = it }
      }

    /** Called once by the Host as it is created, so every turn is followed. */
    fun install(context: Context, events: HostEvents) {
      events.addListener(get(context))
    }
  }
}

/**
 * The `microphone` foreground service behind [RecordingNotification]. It only holds the
 * process and the notification; the turn stays the Host's.
 */
class DictationForegroundService : Service() {
  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    RecordingNotification.get(this).attach(this, intent?.action)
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
