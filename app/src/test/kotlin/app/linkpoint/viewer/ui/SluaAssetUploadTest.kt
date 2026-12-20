package app.linkpoint.viewer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SluaAssetUploadTest {

    @Test
    fun detectsAndInspectsLuauAndSluaScriptsAsScriptsNotNotecards() {
        val sluaSource = "-- Greeter\nlocal function hi()\n    ll.Say(0, 'Hello')\nend\n".toByteArray(Charsets.UTF_8)

        assertEquals(
            UploadAssetKind.TEXT,
            AssetUploadLogic.detectKind("greeter.luau", sluaSource, UploadAssetKind.MESH),
        )
        assertEquals(
            UploadAssetKind.TEXT,
            AssetUploadLogic.detectKind("greeter.slua", sluaSource, UploadAssetKind.MESH),
        )

        val luauInspection = AssetUploadLogic.inspectText(sluaSource, "greeter.luau")
        assertTrue(luauInspection.isSluaScript)
        assertFalse(luauInspection.isLslScript)
        assertTrue(luauInspection.isScript)

        val sluaInspection = AssetUploadLogic.inspectText(sluaSource, "greeter.slua")
        assertTrue(sluaInspection.isSluaScript)
        assertFalse(sluaInspection.isLslScript)
        assertTrue(sluaInspection.isScript)

        val lslInspection = AssetUploadLogic.inspectText(
            "default { state_entry() { llSay(0, \"Hi\"); } }".toByteArray(Charsets.UTF_8),
            "door.lsl",
        )
        assertTrue(lslInspection.isLslScript)
        assertFalse(lslInspection.isSluaScript)
        assertTrue(lslInspection.isScript)

        val notecardInspection = AssetUploadLogic.inspectText(
            "Welcome to my shop!\nOpen daily.".toByteArray(Charsets.UTF_8),
            "readme.txt",
        )
        assertFalse(notecardInspection.isLslScript)
        assertFalse(notecardInspection.isSluaScript)
        assertFalse(notecardInspection.isScript)

        assertEquals(".txt, .lsl, .luau, .slua", UploadAssetKind.TEXT.extensionsLabel)
    }
}
