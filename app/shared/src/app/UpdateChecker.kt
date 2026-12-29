package io.github.kineks0_0.luminaweave.app

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.local.settings.saveUpdates
import io.github.kineks0_0.luminaweave.data.remote.fetchRelease
import io.github.kineks0_0.luminaweave.domain.update.*
import kotlinx.coroutines.*
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

internal class UpdateChecker(
    private val store: ChatStore?,
    private val fetch: suspend (Boolean) -> Release? = ::fetchRelease
) {
    var preferences by mutableStateOf(UpdatePreferences())
        private set
    var prompt by mutableStateOf<Release?>(null)
        private set
    var checking by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set

    fun restore(saved: UpdatePreferences) { preferences = saved }

    private fun save(value: UpdatePreferences) {
        preferences = value
        store?.saveUpdates(value)
    }

    fun automatic(enabled: Boolean) = save(preferences.copy(automatic = enabled))

    fun prereleases(enabled: Boolean) {
        prompt = null
        status = ""
        save(preferences.copy(prereleases = enabled, checkedAt = 0))
    }

    fun dismiss(ignore: Boolean = false) {
        if (ignore) prompt?.let {
            save(preferences.copy(ignored = it.tag))
            status = ""
        }
        prompt = null
    }

    suspend fun monitor(current: String) {
        while (true) {
            check(current, manual = false)
            val elapsed = Clock.System.now().toEpochMilliseconds() - preferences.checkedAt
            delay((1.days.inWholeMilliseconds - elapsed).coerceAtLeast(1000L))
        }
    }

    suspend fun check(current: String, manual: Boolean, now: Long = Clock.System.now().toEpochMilliseconds()) {
        if (checking) return
        val prefs = preferences
        if (!manual && (!prefs.automatic || prefs.checkedAt != 0L && now - prefs.checkedAt in 0 until 1.days.inWholeMilliseconds)) return
        checking = true
        status = ""
        try {
            val installed = requireNotNull(Version.parse(current))
            val release = fetch(prefs.prereleases)
            if (prefs.prereleases != preferences.prereleases || !manual && !preferences.automatic) return
            if (release == null || requireNotNull(Version.parse(release.tag)) <= installed) {
                if (manual) status = if (release == null) "暂无发布版本" else "已是最新版本"
            } else if (manual || release.tag != preferences.ignored) {
                status = release.tag
                prompt = release
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (manual && prefs.prereleases == preferences.prereleases) status = "检查失败，请稍后重试"
        } finally {
            checking = false
        }
        if (prefs.prereleases == preferences.prereleases) save(preferences.copy(checkedAt = now))
    }
}
