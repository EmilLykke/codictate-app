package app.codictate.dictation.tile

import android.app.Activity
import android.app.KeyguardManager
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import androidx.annotation.RequiresApi
import app.codictate.dictation.R
import app.codictate.dictation.SpeechModel
import app.codictate.dictation.host.CodictateHost
import app.codictate.dictation.host.DictationBlockedReason
import app.codictate.dictation.host.DictationPhase
import app.codictate.dictation.host.DictationReadinessState
import app.codictate.dictation.host.EngineFactory
import app.codictate.dictation.host.HostEvents
import app.codictate.dictation.host.HostListener
import app.codictate.dictation.host.RecordingNotification
import app.codictate.dictation.keyboard.SpeechModelNames
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/**
 * The Quick Settings tile: Android's stand-in for iOS's Action Button dictation. A tap
 * starts a Dictation turn with source `intent` (iOS's Action Button source), another stops
 * it; the transcript goes to the clipboard, never the app's draft, as on iOS. While it
 * records, the recording notification ([RecordingNotification]) shows it, with Stop.
 *
 * An active tile: Android binds it only for a tap and when [DictationTile] asks, on every
 * change of the Host's turn or Dictation Readiness, so it mirrors the Host without being
 * bound each time Quick Settings opens. A blocked Dictation Readiness shows its reason on
 * the tile, and a tap opens the app to fix it instead of failing silently.
 */
class DictationTileService : TileService() {
  private val host by lazy { CodictateHost.get(this) }

  override fun onTileAdded() {
    super.onTileAdded()
    render()
  }

  override fun onStartListening() {
    super.onStartListening()
    DictationTile.listening = this
    render()
  }

  override fun onStopListening() {
    if (DictationTile.listening === this) DictationTile.listening = null
    super.onStopListening()
  }

  override fun onClick() {
    super.onClick()
    val snapshot = host.recorder.snapshot()
    when (snapshot.phase) {
      // Any recording turn, as iOS's keyboard can stop an Action Button turn and back.
      DictationPhase.START, DictationPhase.RECORDING -> {
        Log.i(TAG, "Tile: stop (${snapshot.source})")
        host.recorder.stop()
      }
      DictationPhase.STOP_REQUESTED, DictationPhase.PROCESSING -> Log.i(TAG, "Tile: tap while transcribing, ignored")
      DictationPhase.IDLE, DictationPhase.READY, DictationPhase.FAILED -> start()
    }
    render()
  }

  private fun start() {
    val readiness = host.readiness.publish()
    if (readiness.blocked) {
      Log.i(TAG, "Tile: blocked (${readiness.reason?.id}); opening the app")
      openApp()
      return
    }
    // Not from here: the tile's process is in the background, and Android 14 and later refuse
    // a microphone foreground service it starts (below 14 it would record silence). A
    // transparent Activity starts it while visible, an exemption-free path.
    val startTurn = { collapseInto(Intent(this, TileTurnActivity::class.java)) }
    // Never record from the lock screen: behind a PIN, pattern or password the user unlocks
    // first and the turn starts after. A swipe-only lock screen starts it directly.
    if (isLocked && isSecure) {
      Log.i(TAG, "Tile: locked; asking to unlock before the turn")
      unlockAndRun(startTurn)
    } else {
      Log.i(TAG, "Tile: start through TileTurnActivity")
      startTurn()
    }
  }

  private fun openApp() {
    val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return
    val open = { collapseInto(launch) }
    if (isLocked) unlockAndRun(open) else open()
  }

  private fun collapseInto(intent: Intent) {
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    } else {
      @Suppress("DEPRECATION")
      startActivityAndCollapse(intent)
    }
  }

  internal fun render() {
    val tile = qsTile ?: return
    val phase = host.recorder.snapshot().phase
    val readiness = host.readiness.current()
    val (state, subtitle) = when (phase) {
      DictationPhase.START, DictationPhase.RECORDING -> Tile.STATE_ACTIVE to "Recording"
      DictationPhase.STOP_REQUESTED, DictationPhase.PROCESSING -> Tile.STATE_ACTIVE to "Transcribing"
      DictationPhase.IDLE, DictationPhase.READY, DictationPhase.FAILED ->
        Tile.STATE_INACTIVE to (if (readiness.blocked) blockedSubtitle(readiness, host.settings.preferredModel) else null)
    }
    tile.state = state
    tile.label = getString(R.string.codictate_qs_label)
    tile.icon = Icon.createWithResource(this, R.drawable.codictate_qs_mic)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = subtitle
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      tile.stateDescription = subtitle ?: if (state == Tile.STATE_ACTIVE) "On" else "Off"
    }
    tile.updateTile()
  }

  /** One short line per reason, like the keyboard's strip. */
  private fun blockedSubtitle(readiness: DictationReadinessState, model: SpeechModel): String = when (readiness.reason) {
    DictationBlockedReason.MIC_PERMISSION_MISSING -> "Allow the microphone"
    DictationBlockedReason.LANGUAGE_UNSUPPORTED_BY_MODEL -> "Change the language"
    DictationBlockedReason.DOWNLOAD_IN_PROGRESS -> "Downloading"
    DictationBlockedReason.WEIGHTS_MISSING ->
      if (EngineFactory.supports(model)) "${SpeechModelNames.shortName(model)} not downloaded" else "Not on Android yet"
    null -> "Open Codictate"
  }

  private companion object {
    const val TAG = "CodictateTile"
  }
}

/**
 * Refreshes the tile whenever the Host's turn or Dictation Readiness changes. Installed by
 * the Host as it is created, so turns from the app and the keyboard show too, and a new
 * process corrects what the tile showed when the last one ended.
 */
internal object DictationTile : HostListener {
  @Volatile private var context: Context? = null
  private val main = Handler(Looper.getMainLooper())

  /**
   * The tile while Android has it listening, updated in place: asking for listening again
   * then does nothing, so a turn's later phases would never show.
   */
  var listening: DictationTileService? = null

  fun install(context: Context, events: HostEvents) {
    this.context = context.applicationContext
    events.addListener(this)
    refresh()
  }

  override fun onDictationStateChange(phase: String, error: String?, source: String?) = refresh()

  override fun onReadinessChange(readiness: DictationReadinessState) = refresh()

  /**
   * Always posted, never inline: the Host reports while it is being created (its first
   * Dictation Readiness), possibly for the tile's own first render, which reads it.
   */
  private fun refresh() {
    main.post { refreshNow() }
  }

  private fun refreshNow() {
    listening?.let {
      it.render()
      return
    }
    val context = context ?: return
    try {
      TileService.requestListeningState(context, ComponentName(context, DictationTileService::class.java))
    } catch (error: RuntimeException) {
      Log.w("CodictateTile", "Could not refresh the tile", error)
    }
  }

  /**
   * Android 13 and later: the system's prompt to add the tile to Quick Settings. Returns
   * `added`, `alreadyAdded`, `notAdded`, or `unsupported` below Android 13 and on errors.
   * The app must be in the foreground.
   */
  suspend fun requestAdd(context: Context): String {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return "unsupported"
    return requestAddOn33(context)
  }

  @RequiresApi(Build.VERSION_CODES.TIRAMISU)
  private suspend fun requestAddOn33(context: Context): String = suspendCoroutine { continuation ->
    val statusBar = context.getSystemService(StatusBarManager::class.java)
    val direct = Executor { it.run() }
    try {
      statusBar.requestAddTileService(
        ComponentName(context, DictationTileService::class.java),
        context.getString(R.string.codictate_qs_label),
        Icon.createWithResource(context, R.drawable.codictate_qs_mic),
        direct,
      ) { result ->
        Log.i("CodictateTile", "Add tile request: $result")
        continuation.resume(
          when (result) {
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "added"
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "alreadyAdded"
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "notAdded"
            else -> "unsupported"
          },
        )
      }
    } catch (error: RuntimeException) {
      Log.w("CodictateTile", "Add tile request failed", error)
      continuation.resume("unsupported")
    }
  }
}

/**
 * Transparent and gone at once: starts a tile turn's microphone foreground service while it
 * is visible, which Android requires (the tile itself counts as background). It may show
 * over a swipe-only lock screen, but never starts a turn while a secure one is up: the tile
 * asks to unlock first ([TileService.unlockAndRun]), and this refuses anything that slips past.
 */
class TileTurnActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (CodictateHost.get(this).recorder.snapshot().phase.let { it == DictationPhase.START || it == DictationPhase.RECORDING }) {
      finish()
      return
    }
    val keyguard: KeyguardManager? = getSystemService(KeyguardManager::class.java)
    if (keyguard == null || !keyguard.isDeviceLocked) {
      startTurn()
      return
    }
    // Still locked (the keyguard may not be gone yet right after unlockAndRun): ask again and
    // start only once it is.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
      Log.w("CodictateTile", "TileTurnActivity: device locked; no turn")
      finish()
      return
    }
    Log.i("CodictateTile", "TileTurnActivity: device locked; asking to unlock")
    keyguard.requestDismissKeyguard(
      this,
      object : KeyguardManager.KeyguardDismissCallback() {
        override fun onDismissSucceeded() = startTurn()
        override fun onDismissCancelled() = finish()
        override fun onDismissError() = finish()
      },
    )
  }

  private fun startTurn() {
    RecordingNotification.get(this).startTileTurn()
    finish()
  }
}
