package uk.berrie.tv.data

import android.content.Context
import android.util.Base64
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore("tvproxy")

/** What the app remembers about the signed-in server. The token is encrypted. */
data class SavedSession(val server: String, val token: String, val email: String)

/** User settings (§14 of the design document). */
data class Settings(
    val showServerTime: Boolean = false,       // also show the household's time zone
    val preferQuality: String = "auto",        // auto | FHD | HD | SD
    val homeMode: String = "auto",             // auto | server | home
    val tvStartOnLive: Boolean = false,
    val lastChannelKey: String = "",
    val hiddenGroups: Set<String> = emptySet(),
)

class SessionStore(private val context: Context) {
    private val kServer = stringPreferencesKey("server")
    private val kToken = stringPreferencesKey("token_enc")
    private val kEmail = stringPreferencesKey("email")
    private val kServerTime = booleanPreferencesKey("show_server_time")
    private val kQuality = stringPreferencesKey("prefer_quality")
    private val kHome = stringPreferencesKey("home_mode")
    private val kTvLive = booleanPreferencesKey("tv_start_live")
    private val kLastChannel = stringPreferencesKey("last_channel")
    private val kHidden = stringPreferencesKey("hidden_groups")
    private val kUpdateCheck = longPreferencesKey("update_checked")

    // Tink AEAD; its keyset is wrapped by a key in the Android Keystore.
    private val aead: Aead by lazy {
        AeadConfig.register()
        AndroidKeysetManager.Builder()
            .withSharedPref(context, "tvproxy_keyset", "tvproxy_keys")
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri("android-keystore://tvproxy_master")
            .build()
            .keysetHandle
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    private val ad = "tvproxy-token".toByteArray()

    suspend fun load(): SavedSession? {
        val p = context.store.data.first()
        val server = p[kServer] ?: return null
        val enc = p[kToken] ?: return null
        val token = runCatching {
            String(aead.decrypt(Base64.decode(enc, Base64.NO_WRAP), ad))
        }.getOrNull() ?: return null
        return SavedSession(server, token, p[kEmail] ?: "")
    }

    suspend fun save(s: SavedSession) {
        val enc = Base64.encodeToString(aead.encrypt(s.token.toByteArray(), ad), Base64.NO_WRAP)
        context.store.edit {
            it[kServer] = s.server
            it[kToken] = enc
            it[kEmail] = s.email
        }
    }

    suspend fun clearToken() = context.store.edit { it.remove(kToken) }

    suspend fun lastServer(): String? = context.store.data.first()[kServer]
    suspend fun lastEmail(): String? = context.store.data.first()[kEmail]

    val settings = context.store.data.map { it.toSettings() }

    private fun Preferences.toSettings() = Settings(
        showServerTime = this[kServerTime] ?: false,
        preferQuality = this[kQuality] ?: "auto",
        homeMode = this[kHome] ?: "auto",
        tvStartOnLive = this[kTvLive] ?: false,
        lastChannelKey = this[kLastChannel] ?: "",
        hiddenGroups = (this[kHidden] ?: "").split('\n').filter { it.isNotBlank() }.toSet(),
    )

    suspend fun update(f: (Settings) -> Settings) {
        context.store.edit { p ->
            val s = f(p.toSettings())
            p[kServerTime] = s.showServerTime
            p[kQuality] = s.preferQuality
            p[kHome] = s.homeMode
            p[kTvLive] = s.tvStartOnLive
            p[kLastChannel] = s.lastChannelKey
            p[kHidden] = s.hiddenGroups.joinToString("\n")
        }
    }

    suspend fun updateCheckedAt(): Long = context.store.data.first()[kUpdateCheck] ?: 0L
    suspend fun setUpdateCheckedAt(t: Long) = context.store.edit { it[kUpdateCheck] = t }
}
