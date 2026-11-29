package pl.ninozaur.audiobooks

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * The app's language: English or Polish. Chosen once, on first start, from the phone's language
 * (Polish phones get Polish, everything else English), then only changed in Settings.
 *
 * On Android 13 and newer it's the system's per-app language (so it also shows, and can be
 * changed, in the phone's app settings); on older phones the app applies it to its own contexts.
 */
object AppLanguage {
  /** Language tags with their names in their own language, as the choice shows them. */
  val CHOICES = listOf("en" to "English", "pl" to "Polski")

  private const val KEY = "language"

  private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

  /** The chosen language; on first start, chosen from the phone's language and saved. */
  fun current(context: Context): String {
    // Changed in the phone's app settings (Android 13+): that wins, and is remembered.
    if (Build.VERSION.SDK_INT >= 33) {
      val system = context.getSystemService(LocaleManager::class.java)?.applicationLocales
      val tag = system?.takeIf { !it.isEmpty }?.get(0)?.language?.let(::supported)
      if (tag != null) {
        if (prefs(context).getString(KEY, null) != tag) prefs(context).edit().putString(KEY, tag).apply()
        return tag
      }
    }
    prefs(context).getString(KEY, null)?.let { return it }
    val phone = Resources.getSystem().configuration.locales[0].language
    val chosen = supported(phone) ?: "en"
    prefs(context).edit().putString(KEY, chosen).apply()
    return chosen
  }

  private fun supported(tag: String) = CHOICES.firstOrNull { it.first == tag }?.first

  /** Makes sure the app runs in the chosen language; at start. */
  fun apply(context: Context) {
    val tag = current(context)
    if (Build.VERSION.SDK_INT >= 33) {
      val lm = context.getSystemService(LocaleManager::class.java) ?: return
      if (lm.applicationLocales.toLanguageTags() != tag) lm.applicationLocales = LocaleList.forLanguageTags(tag)
    } else {
      Locale.setDefault(Locale.forLanguageTag(tag))
    }
  }

  /** Changes the language; the screen is shown again in it. */
  fun set(activity: Activity, tag: String) {
    prefs(activity).edit().putString(KEY, tag).commit()
    if (Build.VERSION.SDK_INT >= 33) {
      // The system recreates the app's screens itself.
      activity.getSystemService(LocaleManager::class.java)?.applicationLocales = LocaleList.forLanguageTags(tag)
    } else {
      Locale.setDefault(Locale.forLanguageTag(tag))
      activity.recreate()
    }
  }

  /** For attachBaseContext on Android 12 and older: a context in the chosen language. */
  fun wrap(base: Context): Context {
    if (Build.VERSION.SDK_INT >= 33) return base
    val locale = Locale.forLanguageTag(current(base))
    val config = Configuration(base.resources.configuration).apply { setLocale(locale) }
    return base.createConfigurationContext(config)
  }
}
