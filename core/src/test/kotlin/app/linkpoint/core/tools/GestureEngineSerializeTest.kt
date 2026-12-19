package app.linkpoint.core.tools

import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.GridPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class GestureEngineSerializeTest {

    @Test
    fun capsWantedIncludesUpdateGestureAgentInventoryForSecondLifeAndOpenSim() {
        assertTrue(
            "Caps.WANTED must request UpdateGestureAgentInventory",
            "UpdateGestureAgentInventory" in Caps.WANTED,
        )
        assertTrue(
            "Second Life capability list must include UpdateGestureAgentInventory",
            "UpdateGestureAgentInventory" in Caps.wantedFor(GridPlatform.SECOND_LIFE),
        )
        assertTrue(
            "OpenSim capability list must include UpdateGestureAgentInventory",
            "UpdateGestureAgentInventory" in Caps.wantedFor(GridPlatform.OPENSIM),
        )
    }

    @Test
    fun serializeAndParseRoundTripAllFourStepTypesFlagsAndHeaders() {
        val animStartId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val animStopId = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val soundId = UUID.fromString("33333333-3333-4333-8333-333333333333")
        val original = GestureAsset(
            version = 2,
            key = 113, // F2 key code preserved on round-trip
            mask = 3, // Shift + Ctrl modifier mask preserved on round-trip
            trigger = "/wave",
            replaceWith = "waves warmly",
            steps = listOf(
                GestureStep.Animation(name = "express_wave", assetId = animStartId, stop = false),
                GestureStep.Sound(name = "hello_chime", assetId = soundId),
                GestureStep.Wait(waitSeconds = 1.5f, waitForAnimations = true, waitForTime = true),
                GestureStep.Chat(text = "Hello everyone!"),
                GestureStep.Wait(waitSeconds = 0f, waitForAnimations = true, waitForTime = false),
                GestureStep.Wait(waitSeconds = 2.25f, waitForAnimations = false, waitForTime = true),
                GestureStep.Animation(name = "express_wave", assetId = animStopId, stop = true),
            ),
        )

        val serialized = GestureEngine.serializeAsset(original)
        val parsed = GestureEngine.parseAsset(serialized)
        assertNotNull("Serialized gesture must parse back cleanly", parsed)
        assertEquals(original, parsed)
    }

    @Test
    fun serializeEnforcesStepCapWaitClampAndSingleLineSanitization() {
        val animId = UUID.fromString("44444444-4444-4444-8444-444444444444")
        val soundId = UUID.fromString("55555555-5555-4555-8555-555555555555")
        val manySteps = buildList {
            add(GestureStep.Animation("line1\nline2", animId, stop = false))
            add(GestureStep.Sound("bell\r\nring", soundId))
            add(GestureStep.Chat("hello\nworld\r!"))
            add(GestureStep.Wait(waitSeconds = 99.5f, waitForAnimations = false, waitForTime = true))
            add(GestureStep.Wait(waitSeconds = -5f, waitForAnimations = false, waitForTime = true))
            for (i in 0 until 70) {
                add(GestureStep.Chat("step-$i"))
            }
        }
        val asset = GestureAsset(
            version = 2,
            key = 120,
            mask = 1,
            trigger = "/hi\nthere",
            replaceWith = "says\r\nhi",
            steps = manySteps,
        )

        val bytes = GestureEngine.serializeAsset(asset)
        val parsed = GestureEngine.parseAsset(bytes)
        assertNotNull(parsed)
        parsed!!

        assertEquals(2, parsed.version)
        assertEquals(120, parsed.key)
        assertEquals(1, parsed.mask)
        assertEquals("/hi there", parsed.trigger)
        assertEquals("says hi", parsed.replaceWith)
        assertEquals(GestureEngine.MAX_STEPS, parsed.steps.size)
        assertEquals(GestureStep.Animation("line1 line2", animId, stop = false), parsed.steps[0])
        assertEquals(GestureStep.Sound("bell ring", soundId), parsed.steps[1])
        assertEquals(GestureStep.Chat("hello world !"), parsed.steps[2])
        assertEquals(GestureStep.Wait(30f, waitForAnimations = false, waitForTime = true), parsed.steps[3])
        assertEquals(GestureStep.Wait(0f, waitForAnimations = false, waitForTime = true), parsed.steps[4])
    }
}
