package com.axolut.otop.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Adresse du serveur O'TOP (Cloudflare) et du site web. */
object Config {
    const val API = "https://otop-api.infosaxolut.workers.dev"
    const val WEB = "https://otop.axolut.net"
}

class ApiError(val code: String, val status: Int) : Exception(code)

/** Réglages gardés sur le téléphone. */
object Prefs {
    private lateinit var p: SharedPreferences
    fun init(c: Context) { p = c.getSharedPreferences("otop", Context.MODE_PRIVATE) }
    var token: String?
        get() = p.getString("token", null)
        set(v) = p.edit().apply { if (v == null) remove("token") else putString("token", v) }.apply()
    var me: JSONObject?
        get() = p.getString("me", null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        set(v) = p.edit().putString("me", v?.toString()).apply()
    var pin: String?
        get() = p.getString("pin", null)
        set(v) = p.edit().apply { if (v == null) remove("pin") else putString("pin", v) }.apply()
    var biometric: Boolean
        get() = p.getBoolean("bio", false)
        set(v) = p.edit().putBoolean("bio", v).apply()
    var googleClientId: String
        get() = p.getString("gid", "") ?: ""
        set(v) = p.edit().putString("gid", v).apply()
    var pendingJoin: String?
        get() = p.getString("join", null)
        set(v) = p.edit().apply { if (v == null) remove("join") else putString("join", v) }.apply()
    /** Rappels déjà envoyés (pour ne pas répéter la même notification). */
    fun notified(key: String): Boolean = p.getBoolean("n.$key", false)
    fun markNotified(key: String) = p.edit().putBoolean("n.$key", true).apply()
}

fun sha(x: String): String = MessageDigest.getInstance("SHA-256").digest(x.toByteArray()).joinToString("") { "%02x".format(it) }

/** Appels au serveur. Les lectures sont gardées en copie pour être consultées sans connexion. */
object Api {
    private lateinit var cacheDir: File
    fun init(c: Context) { cacheDir = File(c.filesDir, "cache").apply { mkdirs() } }

    @Volatile var offline = false
        private set

    suspend fun call(path: String, body: JSONObject = JSONObject(), cache: String? = null): JSONObject = withContext(Dispatchers.IO) {
        try {
            val c = URL(Config.API + path).openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.connectTimeout = 15000
            c.readTimeout = 30000
            c.doOutput = true
            c.setRequestProperty("content-type", "application/json")
            Prefs.token?.let { c.setRequestProperty("authorization", "Bearer $it") }
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: "{}"
            val j = runCatching { JSONObject(text) }.getOrElse { JSONObject().put("error", "server") }
            if (code == 401) { Prefs.token = null; throw ApiError("auth", 401) }
            if (code >= 400) throw ApiError(j.optString("error", "server"), code)
            offline = false
            if (cache != null) runCatching { File(cacheDir, "$cache.json").writeText(text) }
            j
        } catch (e: ApiError) {
            throw e
        } catch (e: Exception) {
            val f = cache?.let { File(cacheDir, "$it.json") }
            if (f != null && f.exists()) { offline = true; JSONObject(f.readText()) } else throw ApiError("network", 0)
        }
    }

    fun cached(name: String): JSONObject? = runCatching { JSONObject(File(cacheDir, "$name.json").readText()) }.getOrNull()
    fun clearCache() { cacheDir.listFiles()?.forEach { it.delete() } }

    suspend fun get(path: String): JSONObject = withContext(Dispatchers.IO) {
        try {
            val c = URL(Config.API + path).openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } catch (e: Exception) { throw ApiError("network", 0) }
    }
}

/** Petits raccourcis pour lire le JSON du serveur. */
fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
fun JSONObject.arr(k: String): List<JSONObject> = optJSONArray(k)?.objects() ?: emptyList()
fun JSONObject.str(k: String): String = if (isNull(k)) "" else optString(k, "")
fun JSONObject.intOrNull(k: String): Int? = if (has(k) && !isNull(k)) optInt(k) else null
fun json(vararg pairs: Pair<String, Any?>): JSONObject = JSONObject().apply { pairs.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } }
