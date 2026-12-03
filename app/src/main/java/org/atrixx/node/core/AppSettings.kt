package org.atrixx.node.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Small key/value settings in app-private SharedPreferences (not readable by other apps). */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("atrixx", Context.MODE_PRIVATE)

    private val _playitSecret = MutableStateFlow(prefs.getString(KEY_PLAYIT_SECRET, null))
    val playitSecret: StateFlow<String?> = _playitSecret.asStateFlow()

    var playitAgentId: String?
        get() = prefs.getString(KEY_PLAYIT_AGENT, null)
        set(v) = prefs.edit().putString(KEY_PLAYIT_AGENT, v).apply()

    fun setPlayitSecret(secret: String?) {
        prefs.edit().putString(KEY_PLAYIT_SECRET, secret).apply()
        if (secret == null) playitAgentId = null
        _playitSecret.value = secret
    }

    var eulaAccepted: Boolean
        get() = prefs.getBoolean(KEY_EULA, false)
        set(v) = prefs.edit().putBoolean(KEY_EULA, v).apply()

    private val _webConsole = MutableStateFlow(prefs.getBoolean(KEY_WEB, false))
    /** LAN web console on/off. */
    val webConsole: StateFlow<Boolean> = _webConsole.asStateFlow()
    fun setWebConsole(on: Boolean) { prefs.edit().putBoolean(KEY_WEB, on).apply(); _webConsole.value = on }

    private val _webFull = MutableStateFlow(prefs.getBoolean(KEY_WEB_FULL, false))
    /** Web console may manage files, settings, worlds, mods and create servers – not just the console. */
    val webFullAccess: StateFlow<Boolean> = _webFull.asStateFlow()
    fun setWebFullAccess(on: Boolean) { prefs.edit().putBoolean(KEY_WEB_FULL, on).apply(); _webFull.value = on }

    var webPort: Int
        get() = prefs.getInt(KEY_WEB_PORT, 8080)
        set(v) = prefs.edit().putInt(KEY_WEB_PORT, v).apply()

    /** 6-digit PIN for the web console, created on first use. */
    var webPin: String
        get() = prefs.getString(KEY_WEB_PIN, null) ?: newPin().also { webPin = it }
        set(v) = prefs.edit().putString(KEY_WEB_PIN, v).apply()

    fun newPin(): String = (java.security.SecureRandom().nextInt(900_000) + 100_000).toString()

    companion object {
        private const val KEY_WEB = "web_console"
        private const val KEY_WEB_PORT = "web_port"
        private const val KEY_WEB_FULL = "web_full"
        private const val KEY_WEB_PIN = "web_pin"
        private const val KEY_PLAYIT_SECRET = "playit_secret"
        private const val KEY_PLAYIT_AGENT = "playit_agent"
        private const val KEY_EULA = "eula"
    }
}
