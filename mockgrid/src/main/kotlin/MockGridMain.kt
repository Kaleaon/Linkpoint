import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.mock.MockMultiRegionCatalog

/**
 * Runs the fake grid used by the tests so the Android app (or any viewer) can log in to it.
 *
 *   ./gradlew :mockgrid:run --args="10.0.2.2"                 # emulator host bridge (default 16 regions)
 *   ./gradlew :mockgrid:run --args="10.0.2.2 --regions=12"    # explicit deterministic region count
 *
 * Login URL: http://<host>:9000/login   Any avatar name and password are accepted.
 */
internal fun resolveAdvertisedHost(args: Array<String>): String = args
    .firstOrNull { !it.startsWith("--") && it.isNotBlank() }
    ?.trim()
    ?: "127.0.0.1"

internal fun resolveRegionCount(args: Array<String>): Int {
    val flagValue = args.firstOrNull { it.startsWith("--regions=") }
        ?.substringAfter("--regions=")
        ?.trim()
        ?.toIntOrNull()
    return (flagValue ?: MockMultiRegionCatalog.DEFAULT_REGION_COUNT).coerceAtLeast(1)
}

internal fun createMockGrid(
    host: String,
    httpPort: Int = 9000,
    simPort: Int = 9001,
    regionCount: Int = MockMultiRegionCatalog.DEFAULT_REGION_COUNT,
): MockGrid = MockGrid(
    httpPort = httpPort,
    simPort = simPort,
    advertisedHost = host,
    regionCount = regionCount,
)

fun main(args: Array<String>) {
    val host = resolveAdvertisedHost(args)
    val regionCount = resolveRegionCount(args)
    createMockGrid(host = host, regionCount = regionCount).start().use { grid ->
        println("Mock grid running.")
        println("  login URL : ${grid.loginUrl}")
        println("  region    : ${grid.regionName}")
        println("  regions   : ${grid.regionCatalog.regions.size} (${grid.regionCatalog.regions.take(4).joinToString { it.name }}...)")
        println("  press Ctrl-C to stop")
        Thread.currentThread().join()
    }
}
