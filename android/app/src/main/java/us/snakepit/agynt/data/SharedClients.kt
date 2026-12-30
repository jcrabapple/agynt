package us.snakepit.agynt.data

import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

/**
 * Shared immutable serialization and networking singletons so callers avoid
 * duplicating OkHttp ConnectionPool/Dispatcher thread pools and Json configs.
 * Derive customized OkHttpClient instances via `SharedClients.okHttp.newBuilder()`.
 */
object SharedClients {
    val json: Json = Json {
        ignoreUnknownKeys = true
    }

    val prettyJson: Json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    val okHttp: OkHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OkHttpClient()
    }
}
