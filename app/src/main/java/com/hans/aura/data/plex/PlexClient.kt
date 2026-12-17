package com.hans.aura.data.plex

import com.hans.aura.data.APP_NAME
import com.hans.aura.data.APP_VERSION
import com.hans.aura.data.AuthStore
import com.hans.aura.data.LibraryRef
import com.hans.aura.data.ServerBackend
import com.hans.aura.data.Session
import com.hans.aura.data.jellyfinJson
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.security.MessageDigest
import java.time.Duration
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit

/**
 * Retrofit-backed Plex Media Server HTTP client.
 *
 * Every request carries `Accept: application/json`, Plex client identity headers,
 * and `X-Plex-Token` resolved live from the current [AuthStore] session.
 * Never logs token values.
 */
class PlexClient(
    val auth: AuthStore,
    val deviceId: String
) {
    private val headerInterceptor = Interceptor { chain ->
        val original = chain.request()
        val builder = original.newBuilder()
            .header(HEADER_ACCEPT, CONTENT_TYPE_JSON)
            .header(HEADER_CLIENT_ID, deviceId)
            .header(HEADER_PRODUCT, APP_NAME)
            .header(HEADER_PLATFORM, PLEX_PLATFORM)
            .header(HEADER_VERSION, APP_VERSION)
        if (original.header(HEADER_TOKEN) == null) {
            val session = auth.session
            val sessionHttpUrl = session?.serverUrl?.toHttpUrlOrNull()
            val sameOrigin = sessionHttpUrl != null &&
                original.url.host.equals(sessionHttpUrl.host, ignoreCase = true) &&
                original.url.port == sessionHttpUrl.port
            if (sameOrigin) {
                session?.accessToken?.takeIf { it.isNotBlank() }?.let { token ->
                    builder.header(HEADER_TOKEN, token)
                }
            }
        }
        chain.proceed(builder.build())
    }

    private val http: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(headerInterceptor)
        .connectTimeout(Duration.ofSeconds(10))
        .readTimeout(Duration.ofSeconds(60))
        .build()

    @Volatile
    private var apiCache: PlexApi? = null

    @Volatile
    private var apiBaseUrl: String? = null

    @Volatile
    var machineIdentifier: String? = null
        internal set

    val api: PlexApi
        get() = apiFor(resolveBaseUrl() ?: "http://localhost/")

    fun plexHeaders(token: String? = auth.session?.accessToken): Map<String, String> = buildMap {
        put(HEADER_CLIENT_ID, deviceId)
        put(HEADER_PRODUCT, APP_NAME)
        put(HEADER_PLATFORM, PLEX_PLATFORM)
        put(HEADER_VERSION, APP_VERSION)
        token?.takeIf { it.isNotBlank() }?.let { put(HEADER_TOKEN, it) }
    }

    private fun apiFor(baseUrl: String): PlexApi {
        apiCache?.let { if (apiBaseUrl == baseUrl) return it }
        synchronized(this) {
            apiCache?.let { if (apiBaseUrl == baseUrl) return it }
            val built = buildApi(baseUrl, http)
            apiCache = built
            apiBaseUrl = baseUrl
            return built
        }
    }

    private fun apiForServer(serverUrlRaw: String, token: String): PlexApi {
        val base = serverUrlRaw.trim().trimEnd('/') + "/"
        val tokenClient = http.newBuilder()
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header(HEADER_TOKEN, token)
                    .build()
                chain.proceed(req)
            }
            .build()
        return buildApi(base, tokenClient)
    }

    private fun buildApi(baseUrl: String, client: OkHttpClient): PlexApi =
        Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(jellyfinJson.asConverterFactory(CONTENT_TYPE_JSON.toMediaType()))
            .build()
            .create(PlexApi::class.java)

    private fun resolveBaseUrl(): String? =
        auth.session?.serverUrl?.trim()?.trimEnd('/')?.plus("/")

    /**
     * Verifies [serverUrlRaw] and [tokenRaw] against `GET /` and `GET /library/sections`,
     * discovers music sections, and persists the Plex [Session] to [auth].
     */
    suspend fun signIn(serverUrlRaw: String, tokenRaw: String): Session {
        val serverUrl = serverUrlRaw.trim().trimEnd('/')
        val token = tokenRaw.trim()
        require(serverUrl.isNotBlank()) { "Server URL is required" }
        require(token.isNotBlank()) { "Plex token is required" }

        val probeApi = apiForServer(serverUrl, token)
        val info = probeApi.serverInfo().mediaContainer
        val sections = probeApi.sections().mediaContainer.directory
            .filter { it.type.equals("artist", ignoreCase = true) }
            .map { LibraryRef(id = it.key, name = it.title, collectionType = "music") }

        val machineId = info.machineIdentifier?.takeIf { it.isNotBlank() }
        machineIdentifier = machineId

        val serverKey = machineId ?: "plex-${serverUrl.hashCode().toUInt()}"
        val accountKey = info.myPlexUsername?.takeIf { it.isNotBlank() } ?: tokenFingerprint(token)
        val userId = "$serverKey:$accountKey"
        val userName = info.myPlexUsername?.takeIf { it.isNotBlank() }
            ?: info.friendlyName?.takeIf { it.isNotBlank() }
            ?: ServerBackend.PLEX.displayName

        val session = Session(
            serverUrl = serverUrl,
            userId = userId,
            userName = userName,
            accessToken = token,
            deviceId = deviceId,
            backend = ServerBackend.PLEX.id
        )
        auth.save(session)
        // Rebind cached API cleanly for the new server URL.
        apiFor("$serverUrl/")
        android.util.Log.i(
            "AURA_PLEX",
            "signed in host=${AuthStore.host(serverUrl)} user=$userName musicSections=${sections.size}"
        )
        return session
    }

    suspend fun ensureMachineIdentifier(): String {
        machineIdentifier?.takeIf { it.isNotBlank() }?.let { return it }
        val info = api.serverInfo().mediaContainer
        val id = info.machineIdentifier?.takeIf { it.isNotBlank() }
            ?: auth.session?.userId?.substringBefore(':')?.takeIf { it.isNotBlank() }
            ?: "plex"
        machineIdentifier = id
        return id
    }

    private fun tokenFingerprint(token: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }

    fun clearSessionState() {
        machineIdentifier = null
    }

    companion object {
        const val HEADER_ACCEPT = "Accept"
        const val HEADER_TOKEN = "X-Plex-Token"
        const val HEADER_CLIENT_ID = "X-Plex-Client-Identifier"
        const val HEADER_PRODUCT = "X-Plex-Product"
        const val HEADER_PLATFORM = "X-Plex-Platform"
        const val HEADER_VERSION = "X-Plex-Version"
        const val PLEX_PLATFORM = "Android TV"
        private const val CONTENT_TYPE_JSON = "application/json"
    }
}
