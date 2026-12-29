package app.linkpoint.macrobenchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates an ART Baseline Profile covering Linkpoint's critical user journeys:
 * cold launch to login screen, local region login, 3D viewport initialization,
 * and active camera pan.
 *
 * Run on a connected Android 13+ (API 33+) device or rooted/ATD emulator:
 *   ./gradlew :macrobenchmark:connectedBenchmarkAndroidTest \
 *     -Pandroid.testInstrumentationRunnerArguments.class=app.linkpoint.macrobenchmark.BaselineProfileGenerator
 *
 * Copy the resulting `*-baseline-prof.txt` output into `app/src/main/baseline-prof.txt`
 * so `androidx.profileinstaller` installs it in `release` and `benchmark` builds.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun generateBaselineProfile() {
        baselineProfileRule.collect(
            packageName = BenchmarkConfig.TARGET_PACKAGE,
            includeInStartupProfile = true,
        ) {
            pressHome()
            startActivityAndWait()
            assertTrue(
                "Expected Linkpoint login screen during baseline profile collection",
                BenchmarkConfig.waitForLoginScreen(device),
            )
            assertTrue(
                "Expected Linkpoint local region viewport during baseline profile collection",
                BenchmarkConfig.loginToMockGridAndWaitForViewport(device),
            )
            BenchmarkConfig.performViewportCameraPan(device)
        }
    }
}
