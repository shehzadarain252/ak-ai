package com.akai.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import java.util.concurrent.TimeUnit

// ---------------------------------------------------------------------------
// Optional Gemini backend proxy (see backend/). The app never talks to
// Google AI directly and never contains an API key. If the user has not
// entered a backend URL in Settings, this repository is never used and
// the assistant answers only from its offline engine.
// ---------------------------------------------------------------------------

data class BackendHistoryItem(val role: String, val text: String)
data class BackendChatRequest(val message: String, val history: List<BackendHistoryItem> = emptyList())
data class BackendChatResponse(val answer: String?)
data class BackendHealthResponse(val status: String?, val aiConfigured: Boolean?)

interface BackendService {
    @POST("api/chat")
    suspend fun chat(@Body request: BackendChatRequest): BackendChatResponse

    @GET("health")
    suspend fun health(): BackendHealthResponse
}

class BackendRepository {

    private fun buildService(baseUrl: String): BackendService {
        var url = baseUrl.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "https://$url"
        }
        if (!url.endsWith("/")) url += "/"
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
        return Retrofit.Builder()
            .baseUrl(url)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(BackendService::class.java)
    }

    /** Ask the Gemini backend. Returns Result with the answer text. */
    suspend fun ask(
        baseUrl: String,
        message: String,
        history: List<ChatMessage>
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val service = buildService(baseUrl)
            val past = history.takeLast(10).map {
                BackendHistoryItem(role = it.role, text = it.text)
            }
            val response = service.chat(BackendChatRequest(message = message, history = past))
            val answer = response.answer?.trim().orEmpty()
            if (answer.isEmpty()) throw IllegalStateException("The backend returned an empty answer.")
            answer
        }
    }

    /** Check a backend URL from Settings ("Test" button). */
    suspend fun test(baseUrl: String): Result<BackendHealthResponse> = withContext(Dispatchers.IO) {
        runCatching { buildService(baseUrl).health() }
    }
}
