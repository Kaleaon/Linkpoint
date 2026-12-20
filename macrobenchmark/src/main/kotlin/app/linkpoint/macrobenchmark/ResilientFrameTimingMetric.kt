package app.linkpoint.macrobenchmark

import android.util.Log
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.TraceMetric
import androidx.benchmark.perfetto.ExperimentalPerfettoTraceProcessorApi
import androidx.benchmark.perfetto.PerfettoTraceProcessor

/**
 * Frame-timing [TraceMetric] that mirrors AndroidX `FrameTimingMetric` (`frameDurationCpuMs`,
 * `frameOverrunMs`, and `frameCount`) while remaining functional on headless `aosp-atd`
 * emulators where SurfaceFlinger's `android.surfaceflinger.frametimeline` Perfetto data source
 * emits zero `expected_frame_timeline_slice` / `actual_frame_timeline_slice` rows.
 *
 * - When SurfaceFlinger FrameTimeline slices are present (physical devices and full Android
 *   API 31+ system images), frame durations and overruns are computed identically to AndroidX
 *   `FrameTimingQuery`:
 *   - `frameDurationCpuMs = (rtSlice.endTs - uiSlice.ts) / 1e6`
 *   - `frameOverrunMs = (max(actualSlice.endTs, rtSlice.endTs) - expectedSlice.endTs) / 1e6`
 * - When SurfaceFlinger FrameTimeline slices are absent (e.g. `aosp-atd` API 34), this metric
 *   still strictly requires both `Choreographer#doFrame` (UI thread) and `DrawFrame`
 *   (`RenderThread`) slices to be present, pairs them via frame ID or timestamp containment
 *   (matching AndroidX's pre-API-31 `FrameTimingQuery` path), and computes:
 *   - `frameDurationCpuMs = (max(uiSlice.endTs, rtSlice.endTs) - uiSlice.ts) / 1e6`
 *   - `frameOverrunMs = frameDurationCpuMs - 16.666667` (60 Hz vsync budget)
 */
@OptIn(ExperimentalMetricApi::class, ExperimentalPerfettoTraceProcessorApi::class)
internal class ResilientFrameTimingMetric : TraceMetric() {
    private data class TraceSlice(
        val name: String,
        val ts: Long,
        val dur: Long,
    ) {
        val endTs: Long
            get() = ts + dur

        fun contains(timestamp: Long): Boolean = timestamp in ts..endTs

        fun frameIdOrNull(): Long? = name.substringAfterLast(' ').toLongOrNull()
    }

    override fun getMeasurements(
        captureInfo: CaptureInfo,
        traceSession: PerfettoTraceProcessor.Session,
    ): List<Measurement> {
        val pkg = captureInfo.targetPackageName
        val rawSlices = traceSession
            .query(buildQuery(pkg))
            .map { row ->
                TraceSlice(
                    name = row.string("name"),
                    ts = row.long("ts"),
                    dur = row.long("dur"),
                )
            }
            .filter { it.dur > 0L }
            .toList()

        val uiSlices = ArrayList<TraceSlice>()
        val rtSlices = ArrayList<TraceSlice>()
        val actualSlices = ArrayList<TraceSlice>()
        val expectedSlices = ArrayList<TraceSlice>()

        for (slice in rawSlices) {
            when {
                slice.name.startsWith(PREFIX_UI) -> {
                    val _ = uiSlices.add(slice)
                }

                slice.name.startsWith(PREFIX_RT) -> {
                    val _ = rtSlices.add(slice)
                }

                slice.name.startsWith(PREFIX_ACTUAL) -> {
                    val _ = actualSlices.add(slice)
                }

                slice.name.startsWith(PREFIX_EXPECTED) -> {
                    val _ = expectedSlices.add(slice)
                }
            }
        }

        check(uiSlices.isNotEmpty()) {
            "Observed no Choreographer#doFrame slices in trace for $pkg — " +
                "verify that the target activity is in the foreground and actively redrawing."
        }
        check(rtSlices.isNotEmpty()) {
            "Observed no RenderThread DrawFrame slices in trace for $pkg — " +
                "verify that the benchmark is redrawing and hardware accelerated."
        }

        val cpuDurationsMs = ArrayList<Double>()
        val overrunsMs = ArrayList<Double>()

        if (captureInfo.apiLevel >= 31 && actualSlices.isNotEmpty() && expectedSlices.isNotEmpty()) {
            val actualById = HashMap<Long, TraceSlice>(actualSlices.size)
            for (slice in actualSlices) {
                val id = slice.frameIdOrNull() ?: continue
                val _ = actualById.put(id, slice)
            }
            val expectedById = HashMap<Long, TraceSlice>(expectedSlices.size)
            for (slice in expectedSlices) {
                val id = slice.frameIdOrNull() ?: continue
                val _ = expectedById.put(id, slice)
            }
            val uiById = HashMap<Long, TraceSlice>(uiSlices.size)
            for (slice in uiSlices) {
                val id = slice.frameIdOrNull() ?: continue
                val _ = uiById.put(id, slice)
            }

            for (rtSlice in rtSlices) {
                val frameId = rtSlice.frameIdOrNull() ?: continue
                val uiSlice = uiById[frameId] ?: uiSlices.firstOrNull { it.contains(rtSlice.ts) } ?: continue
                val actualSlice = actualById[frameId] ?: continue
                val expectedSlice = expectedById[frameId] ?: continue

                val cpuNs = maxOf(uiSlice.endTs, rtSlice.endTs) - uiSlice.ts
                val overrunNs = maxOf(actualSlice.endTs, rtSlice.endTs) - expectedSlice.endTs
                val _ = cpuDurationsMs.add(cpuNs / NS_PER_MS)
                val _ = overrunsMs.add(overrunNs / NS_PER_MS)
            }
        }

        if (cpuDurationsMs.isEmpty()) {
            Log.w(
                TAG,
                "SurfaceFlinger FrameTimeline slices unavailable for $pkg on API ${captureInfo.apiLevel} " +
                    "(ui=${uiSlices.size}, rt=${rtSlices.size}, actual=${actualSlices.size}, " +
                    "expected=${expectedSlices.size}); falling back to Choreographer+RenderThread pairing.",
            )
            val uiById = HashMap<Long, TraceSlice>(uiSlices.size)
            for (slice in uiSlices) {
                val id = slice.frameIdOrNull() ?: continue
                val _ = uiById.put(id, slice)
            }
            for (rtSlice in rtSlices) {
                val frameId = rtSlice.frameIdOrNull()
                val uiSlice =
                    (if (frameId != null) uiById[frameId] else null)
                        ?: uiSlices.firstOrNull { it.contains(rtSlice.ts) }
                        ?: continue
                val cpuMs = (maxOf(uiSlice.endTs, rtSlice.endTs) - uiSlice.ts) / NS_PER_MS
                val overrunMs = cpuMs - DEFAULT_VSYNC_BUDGET_MS
                val _ = cpuDurationsMs.add(cpuMs)
                val _ = overrunsMs.add(overrunMs)
            }
        }

        check(cpuDurationsMs.isNotEmpty()) {
            "Observed ui=${uiSlices.size} and rt=${rtSlices.size} slices for $pkg, " +
                "but could not pair any Choreographer#doFrame and DrawFrame slices."
        }

        return listOf(
            Measurement("frameDurationCpuMs", cpuDurationsMs),
            Measurement("frameOverrunMs", overrunsMs),
            Measurement("frameCount", cpuDurationsMs.size.toDouble()),
        )
    }

    companion object {
        private const val TAG = "ResilientFrameTiming"
        private const val PREFIX_UI = "Choreographer#doFrame"
        private const val PREFIX_RT = "DrawFrame"
        private const val PREFIX_ACTUAL = "actual "
        private const val PREFIX_EXPECTED = "expected "
        private const val NS_PER_MS = 1_000_000.0
        private const val DEFAULT_VSYNC_BUDGET_MS = 1_000.0 / 60.0

        private fun processNameLikePkg(pkg: String): String = "(process.name LIKE \"$pkg\" OR process.name LIKE \"$pkg:%\")"

        private fun buildQuery(pkg: String): String {
            val pkgPredicate = processNameLikePkg(pkg)
            return """
                SELECT
                    slice.name as name,
                    slice.ts as ts,
                    slice.dur as dur
                FROM slice
                    INNER JOIN thread_track on slice.track_id = thread_track.id
                    INNER JOIN thread USING(utid)
                    INNER JOIN process USING(upid)
                WHERE (
                    ( slice.name LIKE "Choreographer#doFrame%" AND process.pid LIKE thread.tid AND slice.parent_stack_id = 0 ) OR
                    ( slice.name LIKE "DrawFrame%" AND thread.name LIKE "RenderThread" )
                ) AND $pkgPredicate
                UNION
                SELECT
                    "actual " || actual_frame_timeline_slice.name as name,
                    actual_frame_timeline_slice.ts as ts,
                    actual_frame_timeline_slice.dur as dur
                FROM actual_frame_timeline_slice
                    INNER JOIN process USING(upid)
                WHERE $pkgPredicate
                UNION
                SELECT
                    "expected " || expected_frame_timeline_slice.name as name,
                    expected_frame_timeline_slice.ts as ts,
                    expected_frame_timeline_slice.dur as dur
                FROM expected_frame_timeline_slice
                    INNER JOIN process USING(upid)
                WHERE $pkgPredicate
                ORDER BY ts ASC
            """.trimIndent()
        }
    }
}
