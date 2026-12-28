package io.github.kineks0_0.luminaweave.data.remote

import io.github.kineks0_0.luminaweave.domain.update.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

private val releaseClient by lazy { OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build() }

internal suspend fun fetchRelease(prereleases: Boolean): Release? = withContext(Dispatchers.IO) {
    val suffix = if (prereleases) "?per_page=100" else "/latest"
    val request = Request.Builder().url("https://api.github.com/repos/$Project/releases$suffix")
        .header("Accept", "application/vnd.github+json").header("User-Agent", "LuminaWeave").build()
    releaseClient.newCall(request).execute().use { response ->
        if (!prereleases && response.code == 404) return@withContext null
        check(response.isSuccessful)
        selectRelease(response.body.string(), prereleases)
    }
}

internal fun selectRelease(json: String, prereleases: Boolean): Release? {
    val data = Json.parseToJsonElement(json)
    val releases = if (data is JsonArray) data else listOf(data.jsonObject)
    return releases.mapNotNull { item ->
        val row = item.jsonObject
        if (row["draft"] == JsonPrimitive(true)) return@mapNotNull null
        val tag = row["tag_name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        val version = Version.parse(tag) ?: return@mapNotNull null
        if (!prereleases && (!version.stable || row["prerelease"] == JsonPrimitive(true))) return@mapNotNull null
        val notes = row["body"]?.jsonPrimitive?.contentOrNull.orEmpty().trim().replace("\r\n", "\n")
        val date = row["published_at"]?.jsonPrimitive?.contentOrNull.orEmpty().substringBefore('T')
        version to Release(tag, notes, date)
    }.maxByOrNull { it.first }?.second
}
