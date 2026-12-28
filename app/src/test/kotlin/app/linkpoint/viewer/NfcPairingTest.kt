package app.linkpoint.viewer

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Parcelable
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.tools.PairingPayload
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.qr.QrPairingSheet
import app.linkpoint.viewer.ui.qr.QrSummaryRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNfcAdapter
import org.robolectric.util.ReflectionHelpers
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w420dp-h900dp", application = TestLinkpointApp::class)
class NfcPairingTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun manifestDeclaresNfcPermissionOptionalFeatureAndNdefDiscoveredFilter() {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).first(File::exists)
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)

        var hasNfcPermission = false
        val permissions = doc.getElementsByTagName("uses-permission")
        for (i in 0 until permissions.length) {
            val name = permissions.item(i).attributes?.getNamedItem("android:name")?.nodeValue
            if (name == "android.permission.NFC") {
                hasNfcPermission = true
            }
        }
        assertTrue("AndroidManifest.xml must declare android.permission.NFC", hasNfcPermission)

        var hasOptionalNfcFeature = false
        val features = doc.getElementsByTagName("uses-feature")
        for (i in 0 until features.length) {
            val attrs = features.item(i).attributes ?: continue
            val name = attrs.getNamedItem("android:name")?.nodeValue
            val required = attrs.getNamedItem("android:required")?.nodeValue
            if (name == "android.hardware.nfc" && required == "false") {
                hasOptionalNfcFeature = true
            }
        }
        assertTrue(
            "AndroidManifest.xml must declare android.hardware.nfc with android:required=\"false\"",
            hasOptionalNfcFeature,
        )

        var hasLinkpointPairNdefFilter = false
        var hasLinkpointRoutineNdefFilter = false
        val filters = doc.getElementsByTagName("intent-filter")
        for (i in 0 until filters.length) {
            val filter = filters.item(i)
            var hasNdefAction = false
            var hasDefaultCategory = false
            var hasLinkpointPairData = false
            var hasLinkpointRoutineData = false
            val children = filter.childNodes
            for (j in 0 until children.length) {
                val node = children.item(j)
                val attrs = node.attributes ?: continue
                when (node.nodeName) {
                    "action" -> if (attrs.getNamedItem("android:name")?.nodeValue == NfcAdapter.ACTION_NDEF_DISCOVERED) {
                        hasNdefAction = true
                    }

                    "category" -> if (attrs.getNamedItem("android:name")?.nodeValue == Intent.CATEGORY_DEFAULT) {
                        hasDefaultCategory = true
                    }

                    "data" -> {
                        val scheme = attrs.getNamedItem("android:scheme")?.nodeValue
                        val host = attrs.getNamedItem("android:host")?.nodeValue
                        val pathPrefix = attrs.getNamedItem("android:pathPrefix")?.nodeValue
                        if (scheme == "linkpoint" && host == "pair" && pathPrefix == "/") {
                            hasLinkpointPairData = true
                        }
                        if (scheme == "linkpoint" && host == "routine" && pathPrefix == "/") {
                            hasLinkpointRoutineData = true
                        }
                    }
                }
            }
            if (hasNdefAction && hasDefaultCategory && hasLinkpointPairData) {
                hasLinkpointPairNdefFilter = true
            }
            if (hasNdefAction && hasDefaultCategory && hasLinkpointRoutineData) {
                hasLinkpointRoutineNdefFilter = true
            }
        }
        assertTrue(
            "MainActivity must declare ACTION_NDEF_DISCOVERED intent filter for linkpoint://pair/",
            hasLinkpointPairNdefFilter,
        )
        assertTrue(
            "MainActivity must declare ACTION_NDEF_DISCOVERED intent filter for linkpoint://routine/",
            hasLinkpointRoutineNdefFilter,
        )
    }

    @Test
    fun ndefMessageRoundTripsLocalRegionAndSlurlPairingPayloads() {
        val localRegionUri = PairingPayloadCodec.encodeLocalRegion(
            loginUrl = "http://192.168.1.42:9000/login",
            inviteCode = "48291037",
            label = "Event Grid",
        )!!
        val slurlUri = PairingPayloadCodec.encodeSlurl("Ahern", 128, 64, 25)!!

        val localRegionMsg = NfcPairingHelper.createUriNdefMessage(localRegionUri)
        assertNotNull(localRegionMsg)
        val localRegionIntent = Intent(NfcAdapter.ACTION_NDEF_DISCOVERED).apply {
            putExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, arrayOf(localRegionMsg!!))
        }
        assertEquals(localRegionUri, NfcPairingHelper.extractUriFromNdefIntent(localRegionIntent))

        val slurlMsg = NfcPairingHelper.createUriNdefMessage(slurlUri)
        assertNotNull(slurlMsg)
        val slurlIntent = Intent(NfcAdapter.ACTION_NDEF_DISCOVERED).apply {
            putExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, arrayOf(slurlMsg!!))
        }
        assertEquals(slurlUri, NfcPairingHelper.extractUriFromNdefIntent(slurlIntent))

        // Routine trigger URI round-trips cleanly through NDEF message and intent extraction.
        val routineUri = PairingPayloadCodec.encodeRoutineTrigger("photo_studio")!!
        val routineMsg = NfcPairingHelper.createUriNdefMessage(routineUri)
        assertNotNull(routineMsg)
        val routineIntent = Intent(NfcAdapter.ACTION_NDEF_DISCOVERED).apply {
            putExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, arrayOf(routineMsg!!))
        }
        assertEquals(routineUri, NfcPairingHelper.extractUriFromNdefIntent(routineIntent))

        // Invalid routine URI (query/traversal) and invalid payload must not produce an NDEF message.
        assertNull(NfcPairingHelper.createUriNdefMessage("linkpoint://routine/photo_studio?token=1"))
        assertNull(NfcPairingHelper.createUriNdefMessage("linkpoint://routine/../bad"))
        assertNull(NfcPairingHelper.createUriNdefMessage("javascript:alert(1)"))
    }

    @Test
    fun extractUriFromNdefIntentReadsParcelableArrayExtrasOnApi33() {
        val localRegionUri = PairingPayloadCodec.encodeLocalRegion(
            loginUrl = "http://192.168.1.42:9000/login",
            inviteCode = "48291037",
            label = "Event Grid",
        )!!
        val slurlUri = PairingPayloadCodec.encodeSlurl("Ahern", 128, 64, 25)!!

        // On Android 13 (API 33), AOSP b/232589966 causes typed Intent.getParcelableArrayExtra
        // to return null for Parcelable[] extras delivered by the NFC framework. IntentCompat
        // avoids the typed overload on API 33 and falls back to the untyped overload instead.
        fun api33NdefIntent(
            extras: Array<Parcelable>,
            dataUri: Uri? = null,
        ): Intent = object : Intent(NfcAdapter.ACTION_NDEF_DISCOVERED, dataUri) {
            override fun <T : Any> getParcelableArrayExtra(name: String?, clazz: Class<T>): Array<T>? {
                if (name == NfcAdapter.EXTRA_NDEF_MESSAGES) return null
                return super.getParcelableArrayExtra(name, clazz)
            }
        }.apply {
            putExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, extras)
        }

        val singleRecordMsg = NdefMessage(arrayOf(NdefRecord.createUri(localRegionUri)))
        val multiRecordMsg = NdefMessage(
            arrayOf(
                NdefRecord.createTextRecord("en", "Linkpoint NFC Tag"),
                NdefRecord.createApplicationRecord("app.linkpoint.viewer"),
                NdefRecord.createUri(slurlUri),
            ),
        )
        val nonPairingMsg = NdefMessage(arrayOf(NdefRecord.createTextRecord("en", "Hello")))

        val originalSdkInt = Build.VERSION.SDK_INT
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", Build.VERSION_CODES.TIRAMISU)
        try {
            // Single-record NDEF message delivered as Parcelable[] without intent.dataString.
            val singleRecordIntent = api33NdefIntent(arrayOf<Parcelable>(singleRecordMsg))
            assertNull(singleRecordIntent.dataString)
            assertEquals(localRegionUri, NfcPairingHelper.extractUriFromNdefIntent(singleRecordIntent))

            // Multi-record NDEF message delivered as Parcelable[] without intent.dataString.
            val multiRecordIntent = api33NdefIntent(arrayOf<Parcelable>(multiRecordMsg))
            assertNull(multiRecordIntent.dataString)
            assertEquals(slurlUri, NfcPairingHelper.extractUriFromNdefIntent(multiRecordIntent))

            // Mixed Parcelable[] entries (non-NdefMessage alongside a valid NdefMessage) must not throw.
            val mixedIntent = api33NdefIntent(arrayOf<Parcelable>(Uri.parse("https://example.com"), singleRecordMsg))
            assertEquals(localRegionUri, NfcPairingHelper.extractUriFromNdefIntent(mixedIntent))

            // Fallback to intent.dataString when EXTRA_NDEF_MESSAGES has only non-pairing records.
            val fallbackIntent = api33NdefIntent(
                extras = arrayOf<Parcelable>(nonPairingMsg),
                dataUri = Uri.parse(slurlUri),
            )
            assertEquals(slurlUri, NfcPairingHelper.extractUriFromNdefIntent(fallbackIntent))
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", originalSdkInt)
        }

        // Also verify standard Parcelable[] extras on API 35 (typed IntentCompat branch).
        val api35MultiRecordIntent = Intent(NfcAdapter.ACTION_NDEF_DISCOVERED).apply {
            putExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, arrayOf<Parcelable>(multiRecordMsg))
        }
        assertNull(api35MultiRecordIntent.dataString)
        assertEquals(slurlUri, NfcPairingHelper.extractUriFromNdefIntent(api35MultiRecordIntent))
    }

    @Test
    fun mainActivityRoutesActionNdefDiscoveredLocalRegionAndSlurlThroughViewerUriRouter() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val localRegionUri = PairingPayloadCodec.encodeLocalRegion(
            loginUrl = "http://192.168.1.42:9000/login",
            inviteCode = "48291037",
            label = "Meetup Grid",
        )!!
        val ndefMessage = NdefMessage(arrayOf(NdefRecord.createUri(localRegionUri)))
        val ndefIntent = Intent(app, MainActivity::class.java).apply {
            action = NfcAdapter.ACTION_NDEF_DISCOVERED
            putExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, arrayOf(ndefMessage))
        }

        ActivityScenario.launch<MainActivity>(ndefIntent).use {
            assertEquals(
                PairingPayload.LocalRegion(
                    loginUrl = "http://192.168.1.42:9000/login",
                    inviteCode = "48291037",
                    label = "Meetup Grid",
                ),
                app.host.pendingLocalRegionPairing.value,
            )
            app.host.dismissLocalRegionPairing()
        }

        val slurlNdef = NdefMessage(arrayOf(NdefRecord.createUri("secondlife://Ahern/128/64/25")))
        val slurlIntent = Intent(app, MainActivity::class.java).apply {
            action = NfcAdapter.ACTION_NDEF_DISCOVERED
            putExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, arrayOf(slurlNdef))
        }
        ActivityScenario.launch<MainActivity>(slurlIntent).use {
            assertEquals("uri:Ahern&128&64&25", Prefs(app).startLocation)
        }
    }

    @Test
    fun qrPairingSheetHidesNfcButtonWhenNfcHardwareIsAbsent() {
        val payload = PairingPayloadCodec.encodeLocalRegion("http://192.168.1.42:9000/login", "48291037")!!

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first { !it.light }) {
                QrPairingSheet(
                    title = "Share Local Region",
                    qrPayload = payload,
                    summaryRows = listOf(QrSummaryRow("Login URL", "http://192.168.1.42:9000/login")),
                    isSensitive = true,
                    copyActionLabel = "Copy Invite",
                    onCopyClick = {},
                    onDismiss = {},
                    nfcAvailabilityChecker = NfcAvailabilityChecker { false },
                )
            }
        }

        composeRule.onNodeWithTag("qr_sheet_write_nfc_button").assertDoesNotExist()
    }

    @Test
    fun qrPairingSheetShowsNfcButtonAndWaitingCardWhenNfcHardwareIsAvailable() {
        NfcAdapter.getDefaultAdapter(composeRule.activity)?.let { adapter ->
            org.robolectric.Shadows.shadowOf(adapter).setEnabled(true)
        }
        val payload = PairingPayloadCodec.encodeSlurl("Ahern", 128, 128, 25)!!

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first { !it.light }) {
                QrPairingSheet(
                    title = "Share Destination",
                    qrPayload = payload,
                    summaryRows = listOf(QrSummaryRow("SLurl", payload)),
                    isSensitive = false,
                    copyActionLabel = "Copy SLurl",
                    onCopyClick = {},
                    onDismiss = {},
                    nfcAvailabilityChecker = NfcAvailabilityChecker { true },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("qr_sheet_write_nfc_button").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("qr_sheet_write_nfc_button").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("qr_nfc_waiting_card").performScrollTo().assertIsDisplayed()

        val _ = composeRule.onNodeWithTag("qr_nfc_waiting_cancel").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("qr_sheet_write_nfc_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun qrPairingSheetEnablesReaderModeOnlyWhenLifecycleIsResumed() {
        val shadowAdapter = requireEnabledShadowNfcAdapter()
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED)
        val payload = PairingPayloadCodec.encodeSlurl("Ahern", 128, 128, 25)!!

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first { !it.light }) {
                    QrPairingSheet(
                        title = "Share Destination",
                        qrPayload = payload,
                        summaryRows = listOf(QrSummaryRow("SLurl", payload)),
                        isSensitive = false,
                        copyActionLabel = "Copy SLurl",
                        onCopyClick = {},
                        onDismiss = {},
                        nfcAvailabilityChecker = NfcAvailabilityChecker { true },
                    )
                }
            }
        }

        assertFalse("Reader mode should stay disabled until user initiates NFC write", shadowAdapter.isInReaderMode)

        val _ = composeRule.onNodeWithTag("qr_sheet_write_nfc_button")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("qr_nfc_waiting_card").performScrollTo().assertIsDisplayed()
        assertTrue("Reader mode must enable when lifecycle is RESUMED", shadowAdapter.isInReaderMode)
    }

    @Test
    fun qrPairingSheetDoesNotEnableReaderModeWhileLifecycleIsStarted() {
        val shadowAdapter = requireEnabledShadowNfcAdapter()
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        val payload = PairingPayloadCodec.encodeSlurl("Ahern", 128, 128, 25)!!

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first { !it.light }) {
                    QrPairingSheet(
                        title = "Share Destination",
                        qrPayload = payload,
                        summaryRows = listOf(QrSummaryRow("SLurl", payload)),
                        isSensitive = false,
                        copyActionLabel = "Copy SLurl",
                        onCopyClick = {},
                        onDismiss = {},
                        nfcAvailabilityChecker = NfcAvailabilityChecker { true },
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("qr_sheet_write_nfc_button")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("qr_nfc_waiting_card").performScrollTo().assertIsDisplayed()
        assertFalse("Reader mode must not enable while lifecycle is only STARTED", shadowAdapter.isInReaderMode)

        composeRule.runOnUiThread {
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        assertTrue("Reader mode must enable once lifecycle transitions to RESUMED", shadowAdapter.isInReaderMode)
    }

    @Test
    fun qrPairingSheetDisablesReaderModeOnPauseAndReEnablesOnResume() {
        val shadowAdapter = requireEnabledShadowNfcAdapter()
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED)
        val payload = PairingPayloadCodec.encodeSlurl("Ahern", 128, 128, 25)!!

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first { !it.light }) {
                    QrPairingSheet(
                        title = "Share Destination",
                        qrPayload = payload,
                        summaryRows = listOf(QrSummaryRow("SLurl", payload)),
                        isSensitive = false,
                        copyActionLabel = "Copy SLurl",
                        onCopyClick = {},
                        onDismiss = {},
                        nfcAvailabilityChecker = NfcAvailabilityChecker { true },
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("qr_sheet_write_nfc_button")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(shadowAdapter.isInReaderMode)

        composeRule.runOnUiThread {
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        composeRule.waitForIdle()

        assertFalse("Reader mode must disable immediately on ON_PAUSE", shadowAdapter.isInReaderMode)
        val _ = composeRule.onNodeWithTag("qr_nfc_waiting_card").performScrollTo().assertIsDisplayed()

        composeRule.runOnUiThread {
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        assertTrue("Reader mode must re-enable on ON_RESUME while still waiting for tag", shadowAdapter.isInReaderMode)
    }

    @Test
    fun qrPairingSheetDisablesReaderModeOnCancelAndOnDisposal() {
        val shadowAdapter = requireEnabledShadowNfcAdapter()
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED)
        val payload = PairingPayloadCodec.encodeSlurl("Ahern", 128, 128, 25)!!
        var showSheet by mutableStateOf(true)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first { !it.light }) {
                    if (showSheet) {
                        QrPairingSheet(
                            title = "Share Destination",
                            qrPayload = payload,
                            summaryRows = listOf(QrSummaryRow("SLurl", payload)),
                            isSensitive = false,
                            copyActionLabel = "Copy SLurl",
                            onCopyClick = {},
                            onDismiss = { showSheet = false },
                            nfcAvailabilityChecker = NfcAvailabilityChecker { true },
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("qr_sheet_write_nfc_button")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(shadowAdapter.isInReaderMode)

        val _ = composeRule.onNodeWithTag("qr_nfc_waiting_cancel")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse("Reader mode must disable when NFC write is cancelled", shadowAdapter.isInReaderMode)

        val _ = composeRule.onNodeWithTag("qr_sheet_write_nfc_button")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(shadowAdapter.isInReaderMode)

        composeRule.runOnUiThread {
            showSheet = false
        }
        composeRule.waitForIdle()
        assertFalse("Reader mode must disable when QrPairingSheet is disposed", shadowAdapter.isInReaderMode)
    }

    private fun requireEnabledShadowNfcAdapter(): ShadowNfcAdapter {
        Shadows.shadowOf(composeRule.activity.packageManager)
            .setSystemFeature(PackageManager.FEATURE_NFC, true)
        ShadowNfcAdapter.setNfcHardwareExists(true)
        val adapter = NfcAdapter.getDefaultAdapter(composeRule.activity)
        assertNotNull("Robolectric should expose a default NfcAdapter", adapter)
        val shadowAdapter = Shadows.shadowOf(adapter!!)
        shadowAdapter.setEnabled(true)
        return shadowAdapter
    }

    private class TestLifecycleOwner(initialState: Lifecycle.State) : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply {
            currentState = initialState
        }

        override val lifecycle: Lifecycle get() = registry
    }
}
