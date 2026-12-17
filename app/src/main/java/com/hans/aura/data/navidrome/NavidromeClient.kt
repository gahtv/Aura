package com.hans.aura.data.navidrome

import com.hans.aura.data.APP_NAME
import com.hans.aura.data.AuthStore
import com.hans.aura.data.ServerBackend
import com.hans.aura.data.Session
import com.hans.aura.data.jellyfinJson
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration

/**
 * Retrofit-backed Navidrome / OpenSubsonic client.
 *
 * Credentials are stored in [Session.accessToken] as `"<md5Token>:<salt>"` so
 * the plaintext password is never persisted. The Retrofit instance is keyed by
 * the current session's base URL and rebuilt whenever the server changes.
 */
class NavidromeClient(
    val auth: AuthStore,
    val deviceId: String
) {
    private val authInterceptor = Interceptor { chain ->
        val original = chain.request()
        val url = original.url
        val builder = url.newBuilder()
        if (url.queryParameter("v") == null) builder.addQueryParameter("v", API_VERSION)
        if (url.queryParameter("c") == null) builder.addQueryParameter("c", APP_NAME)
        if (url.queryParameter("f") == null) builder.addQueryParameter("f", FORMAT_JSON)
        if (url.queryParameter("u") == null || url.queryParameter("t") == null || url.queryParameter("s") == null) {
            val session = auth.session
            val creds = session?.let(::parseCredentials)
            if (session != null && creds != null) {
                if (url.queryParameter("u") == null) builder.addQueryParameter("u", session.userName)
                if (url.queryParameter("t") == null) builder.addQueryParameter("t", creds.token)
                if (url.queryParameter("s") == null) builder.addQueryParameter("s", creds.salt)
            }
        }
        chain.proceed(original.newBuilder().url(builder.build()).build())
    }

    private val http = OkHttpClient.Builder()
        .addInterceptor(authInterceptor)
        .connectTimeout(Duration.ofSeconds(10))
        .readTimeout(Duration.ofSeconds(60))
        .build()

    @Volatile
    private var apiCache: NavidromeApi? = null

    @Volatile
    private var apiBaseUrl: String? = null

    val api: NavidromeApi
        get() = apiFor(resolveBaseUrl() ?: "http://localhost/")

    fun apiForServer(serverUrlRaw: String): NavidromeApi =
        apiFor(normalizeBaseUrl(serverUrlRaw))

    private fun apiFor(base: String): NavidromeApi {
        apiCache?.let { if (apiBaseUrl == base) return it }
        synchronized(this) {
            apiCache?.let { if (apiBaseUrl == base) return it }
            val built = Retrofit.Builder()
                .baseUrl(base)
                .client(http)
                .addConverterFactory(jellyfinJson.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(NavidromeApi::class.java)
            apiCache = built
            apiBaseUrl = base
            return built
        }
    }

    private fun resolveBaseUrl(): String? =
        auth.session?.serverUrl?.takeIf { it.isNotBlank() }?.let(::normalizeBaseUrl)

    private fun normalizeBaseUrl(raw: String): String =
        raw.trim().trimEnd('/') + "/"

    /** Verifies credentials via `ping.view` and saves a Navidrome [Session]. */
    suspend fun signIn(serverUrlRaw: String, usernameRaw: String, password: String): Session {
        val serverUrl = serverUrlRaw.trim().trimEnd('/')
        val username = usernameRaw.trim()
        require(serverUrl.isNotBlank()) { "Server URL is required" }
        require(username.isNotBlank()) { "Username is required" }
        val salt = generateSalt()
        val token = md5Hex(password + salt)
        val envelope = apiForServer(serverUrl).ping(username = username, token = token, salt = salt)
        requireOk(envelope)
        val session = Session(
            serverUrl = serverUrl,
            userId = username,
            userName = username,
            accessToken = encodeCredentials(token, salt),
            deviceId = deviceId,
            backend = ServerBackend.NAVIDROME.id
        )
        auth.save(session)
        return session
    }

    /** Direct-play stream URL (`raw=true&format=raw` preserves the original file untouched). */
    fun streamUrl(itemId: String, serverUrl: String? = null): String {
        val session = auth.session
        val host = (serverUrl ?: session?.serverUrl).orEmpty().trim().trimEnd('/')
        val base = "$host/rest/stream.view".toHttpUrlOrNull() ?: return ""
        val creds = session?.let(::parseCredentials)
        return base.newBuilder()
            .addQueryParameter("id", itemId)
            .addQueryParameter("raw", "true")
            .addQueryParameter("format", "raw")
            .applyAuth(session?.userName, creds)
            .build()
            .toString()
    }

    /** Cover-art URL served by `rest/getCoverArt.view`. */
    fun coverArtUrl(coverArtId: String, maxWidth: Int? = null, serverUrl: String? = null): String? {
        if (coverArtId.isBlank()) return null
        val session = auth.session
        val host = (serverUrl ?: session?.serverUrl).orEmpty().trim().trimEnd('/')
        val base = "$host/rest/getCoverArt.view".toHttpUrlOrNull() ?: return null
        val creds = session?.let(::parseCredentials)
        return base.newBuilder()
            .addQueryParameter("id", coverArtId)
            .apply {
                if (maxWidth != null && maxWidth > 0) {
                    addQueryParameter("size", maxWidth.toString())
                }
            }
            .applyAuth(session?.userName, creds)
            .build()
            .toString()
    }

    private fun okhttp3.HttpUrl.Builder.applyAuth(
        username: String?,
        creds: Credentials?
    ): okhttp3.HttpUrl.Builder = apply {
        if (!username.isNullOrBlank() && creds != null) {
            addQueryParameter("u", username)
            addQueryParameter("t", creds.token)
            addQueryParameter("s", creds.salt)
        }
        addQueryParameter("v", API_VERSION)
        addQueryParameter("c", APP_NAME)
        addQueryParameter("f", FORMAT_JSON)
    }

    internal data class Credentials(val token: String, val salt: String)

    companion object {
        const val API_VERSION = "1.16.1"
        const val FORMAT_JSON = "json"
        private const val SALT_CHARS = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        private const val SALT_LENGTH = 16
        private val random = SecureRandom()

        internal fun generateSalt(length: Int = SALT_LENGTH): String =
            CharArray(length) { SALT_CHARS[random.nextInt(SALT_CHARS.length)] }.concatToString()

        internal fun md5Hex(input: String): String {
            val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
            return buildString(digest.size * 2) {
                for (b in digest) {
                    val v = b.toInt() and 0xFF
                    append(HEX_CHARS[v ushr 4])
                    append(HEX_CHARS[v and 0x0F])
                }
            }
        }

        internal fun encodeCredentials(token: String, salt: String): String = "$token:$salt"

        internal fun parseCredentials(session: Session): Credentials? {
            val raw = session.accessToken
            val sep = raw.indexOf(':')
            if (sep <= 0 || sep >= raw.lastIndex) return null
            return Credentials(
                token = raw.substring(0, sep),
                salt = raw.substring(sep + 1)
            )
        }

        /** Throws an exception (with "401" on auth failure) if the Subsonic envelope failed. */
        internal fun requireOk(envelope: SubsonicEnvelope): SubsonicResponse {
            val resp = envelope.response
            if (resp.isOk) return resp
            val code = resp.error?.code ?: -1
            val msg = resp.error?.message?.takeIf { it.isNotBlank() } ?: "Subsonic request failed"
            if (code == 40 || code == 41 || code == 50) {
                throw IllegalStateException("HTTP 401: $msg (code $code)")
            }
            throw IllegalStateException("$msg (code $code)")
        }

        private const val HEX_CHARS = "0123456789abcdef"
    }
}
