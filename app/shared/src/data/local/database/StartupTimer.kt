package io.github.kineks0_0.luminaweave.data.local.database

import kotlin.time.TimeSource

/** 各阶段可并行执行，统一以创建存储实例的时间为起点。 */
internal class StartupTimer {
    private val start = TimeSource.Monotonic.markNow()

    fun mark(stage: String) {
        println("LWStartup $stage +${start.elapsedNow().inWholeMilliseconds}ms")
    }
}
