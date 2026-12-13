package com.smoothrec.app.capture

import android.os.Debug
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Samples process CPU and PSS off the service/main thread at a low rate. */
internal class ProcessMetricsMonitor {

    data class Sample(
        /** Process CPU use as a percentage of one logical core during the last interval. */
        val cpuPercentOneCore: Double,
        val cpuDeltaMs: Long,
        val pssKb: Long,
    )

    @Volatile
    var latest: Sample? = null
        private set

    private var executor: ScheduledExecutorService? = null
    @Volatile
    private var generation = 0L

    @Synchronized
    fun start() {
        if (executor != null) return
        generation += 1L
        val runGeneration = generation
        latest = null
        var previousElapsedMs = -1L
        var previousCpuMs = -1L
        executor = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "SmoothRecProcessMetrics").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY
            }
        }.also { sampler ->
            sampler.scheduleWithFixedDelay({
                try {
                    val elapsedMs = SystemClock.elapsedRealtime()
                    val cpuMs = Process.getElapsedCpuTime()
                    val pssKb = try {
                        Debug.getPss()
                    } catch (_: RuntimeException) {
                        -1L
                    }
                    val elapsedDelta = if (previousElapsedMs >= 0L) elapsedMs - previousElapsedMs else 0L
                    val cpuDelta = if (previousCpuMs >= 0L) cpuMs - previousCpuMs else 0L
                    val cpuPercent = if (elapsedDelta > 0L && previousCpuMs >= 0L) {
                        cpuDelta.coerceAtLeast(0L) * 100.0 / elapsedDelta
                    } else {
                        -1.0
                    }
                    if (generation == runGeneration) {
                        latest = Sample(cpuPercent, cpuDelta, pssKb)
                    }
                    previousElapsedMs = elapsedMs
                    previousCpuMs = cpuMs
                } catch (_: RuntimeException) {
                    if (generation == runGeneration) {
                        latest = Sample(-1.0, -1L, -1L)
                    }
                }
            }, 0L, SAMPLE_INTERVAL_SECONDS, TimeUnit.SECONDS)
        }
    }

    @Synchronized
    fun stop() {
        val active = executor ?: return
        executor = null
        generation += 1L
        latest = null
        active.shutdownNow()
    }

    private companion object {
        const val SAMPLE_INTERVAL_SECONDS = 10L
    }
}
