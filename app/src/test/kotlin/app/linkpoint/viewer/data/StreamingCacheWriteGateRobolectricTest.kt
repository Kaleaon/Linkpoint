package app.linkpoint.viewer.data

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSpec
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class StreamingCacheWriteGateRobolectricTest {

    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("linkpoint-streaming-gate-robo").toFile()
    }

    @After
    fun tearDown() {
        val _ = tempRoot.deleteRecursively()
    }

    @OptIn(UnstableApi::class)
    @Test
    fun writeGatedDataSinkSkipsSimpleCacheWritesUnderDiskPressureAndReportsBytesWhenHealthy() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val cacheRoot = File(tempRoot, "streaming-write-gate").apply { mkdirs() }
        val pressureActive = AtomicBoolean(false)
        val reportedBytes = AtomicLong(0L)
        val controller = StreamingCacheController(
            context = context,
            initialRootDir = cacheRoot,
            initialStreamingLimitBytes = 16L * 1024L * 1024L,
            initialDownloadsLimitBytes = 12L * 1024L * 1024L,
            initialStreamingEnabled = true,
            initialDownloadsEnabled = true,
            isDiskPressureActive = { pressureActive.get() },
            onExternalBytesWritten = { bytes -> reportedBytes.addAndGet(bytes) },
        )
        try {
            val sinkOpens = AtomicInteger(0)
            val sinkBytesWritten = AtomicLong(0L)
            val sinkCloses = AtomicInteger(0)
            val fakeDelegateFactory = DataSink.Factory {
                object : DataSink {
                    override fun open(dataSpec: DataSpec) {
                        sinkOpens.incrementAndGet()
                    }

                    override fun write(buffer: ByteArray, offset: Int, length: Int) {
                        sinkBytesWritten.addAndGet(length.toLong())
                    }

                    override fun close() {
                        sinkCloses.incrementAndGet()
                    }
                }
            }
            val gatedFactory = controller.createWriteGatedDataSinkFactory(fakeDelegateFactory)
            val spec = DataSpec(Uri.parse("https://stream.example/parcel-audio.mp3"))
            val payload = ByteArray(4096) { 0x33 }

            // Healthy disk: writes flow to SimpleCache delegate and report written bytes.
            val sink1 = gatedFactory.createDataSink()
            sink1.open(spec)
            sink1.write(payload, 0, payload.size)
            sink1.close()
            assertEquals(1, sinkOpens.get())
            assertEquals(4096L, sinkBytesWritten.get())
            assertEquals(1, sinkCloses.get())
            assertEquals(4096L, reportedBytes.get())

            // Disk pressure active: SimpleCache delegate is bypassed completely and zero bytes are written.
            pressureActive.set(true)
            val sink2 = gatedFactory.createDataSink()
            sink2.open(spec)
            sink2.write(payload, 0, payload.size)
            sink2.close()
            assertEquals("Delegate sink must not be opened during disk pressure", 1, sinkOpens.get())
            assertEquals("Zero bytes must be written during disk pressure", 4096L, sinkBytesWritten.get())
            assertEquals(1, sinkCloses.get())
            assertEquals("onExternalBytesWritten must not fire during bypassed writes", 4096L, reportedBytes.get())
        } finally {
            controller.release()
        }
    }
}
