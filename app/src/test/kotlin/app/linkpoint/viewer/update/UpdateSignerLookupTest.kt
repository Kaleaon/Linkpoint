package app.linkpoint.viewer.update

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class UpdateSignerLookupTest {

    @Test
    fun `returns false when downloaded apk file does not exist`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val missingApk = File(context.cacheDir, "does-not-exist.apk")
        assertFalse(UpdateSigner.apkMatchesInstalledSigner(context, missingApk))
    }

    @Test
    fun `returns false when downloaded apk file is unreadable or corrupt`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val corruptApk = File.createTempFile("corrupt-update-", ".apk", context.cacheDir).apply {
            writeText("not-a-valid-apk")
            deleteOnExit()
        }
        assertFalse(UpdateSigner.apkMatchesInstalledSigner(context, corruptApk))
    }

    @Test
    fun `returns false without throwing when installed package cannot be resolved`() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val unknownPackageContext = object : ContextWrapper(base) {
            override fun getPackageName(): String = "app.linkpoint.viewer.nonexistent.pkg"
        }
        val missingApk = File(base.cacheDir, "update.apk")
        assertFalse(UpdateSigner.apkMatchesInstalledSigner(unknownPackageContext, missingApk))
    }
}
