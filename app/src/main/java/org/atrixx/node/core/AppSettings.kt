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

    companion object {
        private const val KEY_PLAYIT_SECRET = "playit_secret"
        private const val KEY_PLAYIT_AGENT = "playit_agent"
        private const val KEY_EULA = "eula"
    }
}
