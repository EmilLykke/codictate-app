package app.codictate.dictation.keyboard

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.inputmethod.InputMethodManager

/**
 * Whether the Codictate keyboard is set up, and the two system screens that set it up: the
 * app's keyboard section reads and opens these through the Expo module.
 */
object KeyboardStatus {
  private fun component(context: Context) = ComponentName(context, CodictateKeyboardService::class.java)

  /** Turned on in Settings > System > Keyboard (on-screen keyboards). */
  fun isEnabled(context: Context): Boolean {
    val manager = context.getSystemService(InputMethodManager::class.java) ?: return false
    val ours = component(context)
    return manager.enabledInputMethodList.any { it.component == ours }
  }

  /** The keyboard text fields open with now. */
  fun isSelected(context: Context): Boolean {
    val current = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
      ?: return false
    return ComponentName.unflattenFromString(current) == component(context)
  }

  /** The system's list of on-screen keyboards, where the user turns Codictate on. */
  fun openSettings(context: Context) {
    context.startActivity(
      Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
  }

  /** The system's keyboard picker. Shows only while the calling app has a focused window. */
  fun showPicker(context: Context) {
    context.getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
  }
}
