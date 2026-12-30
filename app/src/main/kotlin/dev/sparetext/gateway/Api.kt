package dev.sparetext.gateway

import android.os.Build
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class ApiException(val status: Int, val code: String, message: String) : IOException(message)

/** Two calls carry everything: pair once, then sync. */
class Api {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun pair(server: String, code: String): PairResponse {
        val request = PairRequest(
            code = code.trim().uppercase(),
            name = Build.MODEL,
            model = "${Build.MANUFACTURER} ${Build.MODEL}",
            os = "Android ${Build.VERSION.RELEASE}",
            appVersion = BuildConfig.VERSION_NAME,
        )
        return wire.decodeFromString(post(server, "/api/v1/device/pair", null, wire.encodeToString(request)))
    }

    suspend fun sync(server: String, token: String, request: SyncRequest): SyncResponse =
        wire.decodeFromString(post(server, "/api/v1/device/sync", token, wire.encodeToString(request)))

    suspend fun unpair(server: String, token: String) {
        post(server, "/api/v1/device/unpair", token, "{}")
    }

    private suspend fun post(server: String, path: String, token: String?, json: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(server + path)
            .header("user-agent", "sparetext-gateway/${BuildConfig.VERSION_NAME}")
            .apply { if (token != null) header("authorization", "Bearer $token") }
            .post(json.toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) {
                val error = runCatching { wire.decodeFromString<ErrorBody>(body).error }.getOrNull()
                throw ApiException(response.code, error?.code.orEmpty(), error?.message ?: "The server answered ${response.code}.")
            }
            body
        }
    }
}
