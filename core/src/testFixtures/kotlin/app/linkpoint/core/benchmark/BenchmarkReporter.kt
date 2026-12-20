package app.linkpoint.core.benchmark

import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Lightweight, zero-dependency structured JSON benchmark reporter shared by `:core` and `:app`
 * JVM benchmark suites.
 *
 * Writes one JSON file per benchmark suite into the directory specified by the
 * `linkpoint.benchmark.reportDir` system property (defaulting to `build/reports/benchmarks`).
 * Each file contains a suite-level envelope with commit metadata and one record per benchmark
 * case (`suite`, `metric`, `unit`, `direction`, `sampleCount`, `median`, `p95`, `min`, `max`,
 * and `commit`).
 */
object BenchmarkReporter {
    const val REPORT_DIR_PROPERTY: String = "linkpoint.benchmark.reportDir"
    const val COMMIT_SHA_PROPERTY: String = "linkpoint.benchmark.commitSha"
    const val COMMIT_REF_PROPERTY: String = "linkpoint.benchmark.commitRef"
    const val SCHEMA_VERSION: Int = 1

    enum class Direction(val wireValue: String) {
        LOWER_IS_BETTER("lower_is_better"),
        HIGHER_IS_BETTER("higher_is_better"),
    }

    data class CommitMetadata(
        val sha: String,
        val ref: String,
        val timestampUtc: String,
    )

    data class BenchmarkRecord(
        val suite: String,
        val metric: String,
        val unit: String,
        val direction: Direction,
        val sampleCount: Int,
        val median: Double,
        val p95: Double,
        val min: Double,
        val max: Double,
        val commit: CommitMetadata,
    )

    private val lock = Any()
    private val suiteRecords = LinkedHashMap<String, LinkedHashMap<String, BenchmarkRecord>>()

    /**
     * Records a series of numeric samples (e.g., per-iteration timings in milliseconds or
     * microseconds), computes `median`, `p95`, `min`, and `max`, and writes the updated suite
     * JSON report to disk.
     */
    fun recordSamples(
        suite: String,
        metric: String,
        unit: String,
        samples: DoubleArray,
        direction: Direction = Direction.LOWER_IS_BETTER,
    ) {
        require(samples.isNotEmpty()) { "Benchmark samples for $suite::$metric must not be empty" }
        val sorted = samples.copyOf()
        sorted.sort()
        val median = computeMedian(sorted)
        val p95 = computePercentile(sorted, 95)
        recordInternal(
            suite = suite,
            metric = metric,
            unit = unit,
            direction = direction,
            sampleCount = sorted.size,
            median = median,
            p95 = p95,
            min = sorted.first(),
            max = sorted.last(),
        )
    }

    /**
     * Convenience overload accepting a list of [Double] samples.
     */
    fun recordSamples(
        suite: String,
        metric: String,
        unit: String,
        samples: List<Double>,
        direction: Direction = Direction.LOWER_IS_BETTER,
    ) {
        val arr = DoubleArray(samples.size) { idx -> samples[idx] }
        recordSamples(suite = suite, metric = metric, unit = unit, samples = arr, direction = direction)
    }

    /**
     * Convenience helper for nanosecond timing arrays, scaling each sample by [scaleDivisor]
     * (default `1_000_000.0` to convert nanoseconds to milliseconds).
     */
    fun recordNanos(
        suite: String,
        metric: String,
        samplesNanos: LongArray,
        unit: String = "ms",
        scaleDivisor: Double = 1_000_000.0,
        direction: Direction = Direction.LOWER_IS_BETTER,
    ) {
        require(scaleDivisor > 0.0) { "scaleDivisor must be positive, got $scaleDivisor" }
        val scaled = DoubleArray(samplesNanos.size) { idx -> samplesNanos[idx].toDouble() / scaleDivisor }
        recordSamples(suite = suite, metric = metric, unit = unit, samples = scaled, direction = direction)
    }

    /**
     * Convenience helper for a list of nanosecond timings.
     */
    fun recordNanos(
        suite: String,
        metric: String,
        samplesNanos: List<Long>,
        unit: String = "ms",
        scaleDivisor: Double = 1_000_000.0,
        direction: Direction = Direction.LOWER_IS_BETTER,
    ) {
        require(scaleDivisor > 0.0) { "scaleDivisor must be positive, got $scaleDivisor" }
        val scaled = DoubleArray(samplesNanos.size) { idx -> samplesNanos[idx].toDouble() / scaleDivisor }
        recordSamples(suite = suite, metric = metric, unit = unit, samples = scaled, direction = direction)
    }

    /**
     * Records a single aggregate measurement (such as a ratio, CPU percentage, or single-pass
     * wall-clock latency).
     */
    fun recordValue(
        suite: String,
        metric: String,
        unit: String,
        value: Double,
        sampleCount: Int = 1,
        p95: Double = value,
        min: Double = value,
        max: Double = value,
        direction: Direction = Direction.LOWER_IS_BETTER,
    ) {
        require(sampleCount >= 1) { "sampleCount must be >= 1, got $sampleCount" }
        recordInternal(
            suite = suite,
            metric = metric,
            unit = unit,
            direction = direction,
            sampleCount = sampleCount,
            median = value,
            p95 = p95,
            min = min,
            max = max,
        )
    }

    internal fun clearInMemoryState() {
        synchronized(lock) {
            suiteRecords.clear()
        }
    }

    internal fun computeMedian(sorted: DoubleArray): Double {
        require(sorted.isNotEmpty()) { "Cannot compute median of empty array" }
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }

    internal fun computePercentile(sorted: DoubleArray, percentile: Int): Double {
        require(sorted.isNotEmpty()) { "Cannot compute percentile of empty array" }
        require(percentile in 0..100) { "Percentile must be in 0..100, got $percentile" }
        if (sorted.size == 1) return sorted[0]
        val rank = ((percentile * sorted.size) + 99) / 100
        val idx = (rank - 1).coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    internal fun resolveReportDir(): File {
        val configured = System.getProperty(REPORT_DIR_PROPERTY)?.trim().orEmpty()
        return if (configured.isNotEmpty()) {
            File(configured)
        } else {
            File("build/reports/benchmarks")
        }
    }

    internal fun resolveCommitMetadata(): CommitMetadata {
        val sha = System.getProperty(COMMIT_SHA_PROPERTY)?.trim()?.takeIf { it.isNotEmpty() }
            ?: System.getenv("GITHUB_SHA")?.trim()?.takeIf { it.isNotEmpty() }
            ?: "local"
        val ref = System.getProperty(COMMIT_REF_PROPERTY)?.trim()?.takeIf { it.isNotEmpty() }
            ?: System.getenv("GITHUB_REF_NAME")?.trim()?.takeIf { it.isNotEmpty() }
            ?: System.getenv("GITHUB_REF")?.trim()?.takeIf { it.isNotEmpty() }
            ?: "local"
        val timestampUtc = DateTimeFormatter.ISO_INSTANT.format(Instant.now())
        return CommitMetadata(sha = sha, ref = ref, timestampUtc = timestampUtc)
    }

    private fun recordInternal(
        suite: String,
        metric: String,
        unit: String,
        direction: Direction,
        sampleCount: Int,
        median: Double,
        p95: Double,
        min: Double,
        max: Double,
    ) {
        require(suite.isNotBlank()) { "suite must not be blank" }
        require(metric.isNotBlank()) { "metric must not be blank" }
        require(unit.isNotBlank()) { "unit must not be blank" }
        require(median.isFinite() && p95.isFinite() && min.isFinite() && max.isFinite()) {
            "Benchmark values for $suite::$metric must be finite"
        }

        val commit = resolveCommitMetadata()
        val record = BenchmarkRecord(
            suite = suite,
            metric = metric,
            unit = unit,
            direction = direction,
            sampleCount = sampleCount,
            median = median,
            p95 = p95,
            min = min,
            max = max,
            commit = commit,
        )

        synchronized(lock) {
            val cases = suiteRecords.getOrPut(suite) { LinkedHashMap() }
            cases[metric] = record
            val snapshot = cases.values.toList()
            writeSuiteReport(suite = suite, commit = commit, records = snapshot)
        }
    }

    private fun writeSuiteReport(
        suite: String,
        commit: CommitMetadata,
        records: List<BenchmarkRecord>,
    ) {
        val dir = resolveReportDir()
        if (!dir.exists()) {
            val _ = dir.mkdirs()
        }
        val safeName = suite.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val outFile = File(dir, "$safeName.json")
        outFile.writeText(formatSuiteJson(suite, commit, records), Charsets.UTF_8)
    }

    internal fun formatSuiteJson(
        suite: String,
        commit: CommitMetadata,
        records: List<BenchmarkRecord>,
    ): String = buildString {
        append("{\n")
        append("  \"schemaVersion\": ").append(SCHEMA_VERSION).append(",\n")
        append("  \"suite\": ").append(jsonString(suite)).append(",\n")
        append("  \"commit\": ").append(formatCommitJson(commit, indent = "  ")).append(",\n")
        append("  \"cases\": [\n")
        records.forEachIndexed { idx, rec ->
            append("    {\n")
            append("      \"suite\": ").append(jsonString(rec.suite)).append(",\n")
            append("      \"metric\": ").append(jsonString(rec.metric)).append(",\n")
            append("      \"unit\": ").append(jsonString(rec.unit)).append(",\n")
            append("      \"direction\": ").append(jsonString(rec.direction.wireValue)).append(",\n")
            append("      \"sampleCount\": ").append(rec.sampleCount).append(",\n")
            append("      \"median\": ").append(formatNumber(rec.median)).append(",\n")
            append("      \"p95\": ").append(formatNumber(rec.p95)).append(",\n")
            append("      \"min\": ").append(formatNumber(rec.min)).append(",\n")
            append("      \"max\": ").append(formatNumber(rec.max)).append(",\n")
            append("      \"commit\": ").append(formatCommitJson(rec.commit, indent = "      ")).append("\n")
            append("    }")
            if (idx < records.lastIndex) append(",")
            append("\n")
        }
        append("  ]\n")
        append("}\n")
    }

    private fun formatCommitJson(commit: CommitMetadata, indent: String): String = buildString {
        append("{\n")
        append(indent).append("  \"sha\": ").append(jsonString(commit.sha)).append(",\n")
        append(indent).append("  \"ref\": ").append(jsonString(commit.ref)).append(",\n")
        append(indent).append("  \"timestampUtc\": ").append(jsonString(commit.timestampUtc)).append("\n")
        append(indent).append("}")
    }

    internal fun formatNumber(value: Double): String {
        if (!value.isFinite()) return "0.0"
        return String.format(Locale.US, "%.6f", value)
    }

    internal fun jsonString(value: String): String = buildString(value.length + 2) {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")

                '"' -> append("\\\"")

                '\b' -> append("\\b")

                '\u000C' -> append("\\f")

                '\n' -> append("\\n")

                '\r' -> append("\\r")

                '\t' -> append("\\t")

                else -> if (ch.code < 0x20) {
                    append(String.format(Locale.US, "\\u%04x", ch.code))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }
}
