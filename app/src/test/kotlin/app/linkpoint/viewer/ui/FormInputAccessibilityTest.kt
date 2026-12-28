package app.linkpoint.viewer.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import app.linkpoint.viewer.ui.components.linkpointAutofill
import app.linkpoint.viewer.ui.components.linkpointFieldError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneOffset
import java.util.UUID

class FormInputAccessibilityTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun loginCredentialAutofillSemanticsAndKeyboardOptionsMeetSc135() {
        val usernameCfg = (Modifier.linkpointAutofill(ContentType.Username) as SemanticsModifier).semanticsConfiguration
        assertEquals(ContentType.Username, usernameCfg[SemanticsProperties.ContentType])

        val passwordCfg = (Modifier.linkpointAutofill(ContentType.Password) as SemanticsModifier).semanticsConfiguration
        assertEquals(ContentType.Password, passwordCfg[SemanticsProperties.ContentType])

        val otpCfg = (Modifier.linkpointAutofill(ContentType.SmsOtpCode) as SemanticsModifier).semanticsConfiguration
        assertEquals(ContentType.SmsOtpCode, otpCfg[SemanticsProperties.ContentType])

        assertEquals(ImeAction.Next, LoginCredentialInputDefaults.usernameKeyboardOptions.imeAction)
        assertEquals(false, LoginCredentialInputDefaults.usernameKeyboardOptions.autoCorrectEnabled)

        val passwordWithMfa = LoginCredentialInputDefaults.passwordKeyboardOptions(hasMfaField = true)
        assertEquals(KeyboardType.Password, passwordWithMfa.keyboardType)
        assertEquals(false, passwordWithMfa.autoCorrectEnabled)
        assertEquals(ImeAction.Next, passwordWithMfa.imeAction)

        val passwordWithoutMfa = LoginCredentialInputDefaults.passwordKeyboardOptions(hasMfaField = false)
        assertEquals(KeyboardType.Password, passwordWithoutMfa.keyboardType)
        assertEquals(false, passwordWithoutMfa.autoCorrectEnabled)
        assertEquals(ImeAction.Done, passwordWithoutMfa.imeAction)

        assertEquals(KeyboardType.NumberPassword, LoginCredentialInputDefaults.mfaKeyboardOptions.keyboardType)
        assertEquals(false, LoginCredentialInputDefaults.mfaKeyboardOptions.autoCorrectEnabled)
        assertEquals(ImeAction.Done, LoginCredentialInputDefaults.mfaKeyboardOptions.imeAction)
    }

    @Test
    fun loginScreenWiresAutofillContentTypesAndCustomGridFieldErrors() {
        val src = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt").readText() +
            "\n" + resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/AddCustomGridDialog.kt").readText()
        assertTrue(src.contains(".linkpointAutofill(ContentType.Username)"))
        assertTrue(src.contains(".linkpointAutofill(ContentType.Password)"))
        assertTrue(src.contains(".linkpointAutofill(ContentType.SmsOtpCode)"))
        assertTrue(src.contains("LoginCredentialInputDefaults.usernameKeyboardOptions"))
        assertTrue(src.contains("LoginCredentialInputDefaults.passwordKeyboardOptions(showMfaField)"))
        assertTrue(src.contains("LoginCredentialInputDefaults.mfaKeyboardOptions"))
        assertTrue(src.contains(".linkpointFieldError(mfaError)"))
        assertTrue(src.contains(".linkpointFieldError(customStartError)"))
        assertTrue(src.contains(".linkpointFieldError(errorMessage)"))
    }

    @Test
    fun worldChatBarRetainsChannelLabelAndDescriptionBeforeAndDuringTyping() {
        // Before typing (empty input)
        assertEquals("Ch 0", resolveWorldChatChannelLabel("", LocalChatRange.SAY))
        assertEquals(
            "Local chat message on channel 0 (Say)",
            resolveWorldChatInputDescription("", LocalChatRange.SAY),
        )
        assertEquals("Ch 0", resolveWorldChatChannelLabel("", LocalChatRange.SHOUT))
        assertEquals(
            "Local chat message on channel 0 (Shout)",
            resolveWorldChatInputDescription("", LocalChatRange.SHOUT),
        )

        // While typing plain text
        assertEquals("Ch 0", resolveWorldChatChannelLabel("Hello world", LocalChatRange.WHISPER))
        assertEquals(
            "Local chat message on channel 0 (Whisper)",
            resolveWorldChatInputDescription("Hello world", LocalChatRange.WHISPER),
        )

        // While typing channel-prefixed messages
        assertEquals("Ch 1", resolveWorldChatChannelLabel("/1 dance", LocalChatRange.SAY))
        assertEquals(
            "Local chat message on channel 1 (Say)",
            resolveWorldChatInputDescription("/1 dance", LocalChatRange.SAY),
        )
        assertEquals("Ch -42", resolveWorldChatChannelLabel("/-42 reset", LocalChatRange.SHOUT))
        assertEquals(
            "Local chat message on channel -42 (Shout)",
            resolveWorldChatInputDescription("/-42 reset", LocalChatRange.SHOUT),
        )

        // Slash range overrides and non-numeric slash commands
        assertEquals("Ch 0", resolveWorldChatChannelLabel("/tp 128 128 30", LocalChatRange.SAY))
        assertEquals(
            "Local chat message on channel 0 (Say)",
            resolveWorldChatInputDescription("/tp 128 128 30", LocalChatRange.SAY),
        )
        assertEquals(
            "Local chat message on channel 0 (Shout)",
            resolveWorldChatInputDescription("/shout hi", LocalChatRange.SAY),
        )
        assertEquals(
            "Local chat message on channel 0 (Whisper)",
            resolveWorldChatInputDescription("/whisper psst", LocalChatRange.SAY),
        )
        assertEquals(
            "Local chat message on channel 0 (Say)",
            resolveWorldChatInputDescription("/say hi", LocalChatRange.SHOUT),
        )
        assertEquals(Int.MIN_VALUE, resolveActiveChatChannel("/-2147483648 reset"))
        assertEquals("Ch -2147483648", resolveWorldChatChannelLabel("/-2147483648 reset", LocalChatRange.SAY))
        assertEquals(
            "Local chat message on channel -2147483648 (Say)",
            resolveWorldChatInputDescription("/-2147483648 reset", LocalChatRange.SAY),
        )

        // Malformed slash command errors
        assertNotNull(validateSlashCommandError("/tp"))
        assertNotNull(validateSlashCommandError("/follow"))
        assertNotNull(validateSlashCommandError("/1"))
        assertNotNull(validateSlashCommandError("/shout"))
        assertNull(validateSlashCommandError("Hello world"))
        assertNull(validateSlashCommandError("/tp 128 128 30"))
        assertNull(validateSlashCommandError("/1 dance"))

        val chatBarSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/WorldChatBar.kt").readText()
        assertTrue(chatBarSrc.contains("world_chat_channel_label"))
        assertTrue(chatBarSrc.contains("contentDescription = activeInputDescription"))
        assertTrue(chatBarSrc.contains("commandError?.let { error(it) }"))
    }

    @Test
    fun fieldErrorSemanticsModifierExposesSemanticsPropertiesError() {
        val invalidMod = Modifier.linkpointFieldError("Enter an event title.") as SemanticsModifier
        val cfg = invalidMod.semanticsConfiguration
        assertEquals("Enter an event title.", cfg[SemanticsProperties.Error])

        val validMod = Modifier.linkpointFieldError(null)
        assertFalse(validMod is SemanticsModifier)
        val blankMod = Modifier.linkpointFieldError("   ")
        assertFalse(blankMod is SemanticsModifier)
    }

    @Test
    fun parcelAdminValidationIdentifiesExactInvalidFieldAndExposesErrorSemantics() {
        val noSelection = validateParcelAccessInput(
            selectedResident = null,
            showUuidFallback = false,
            uuidText = "",
        )
        assertNull(noSelection.agentId)
        assertNotNull(noSelection.searchError)
        assertNull(noSelection.uuidError)
        assertTrue(noSelection.searchError is UiText.StringResource)

        val badUuid = validateParcelAccessInput(
            selectedResident = null,
            showUuidFallback = true,
            uuidText = "not-a-uuid",
        )
        assertNull(badUuid.agentId)
        assertNull(badUuid.searchError)
        assertNotNull(badUuid.uuidError)
        assertTrue(badUuid.uuidError is UiText.StringResource)

        val validId = UUID.randomUUID()
        val validUuid = validateParcelAccessInput(
            selectedResident = null,
            showUuidFallback = true,
            uuidText = validId.toString(),
        )
        assertEquals(validId, validUuid.agentId)
        assertNull(validUuid.searchError)
        assertNull(validUuid.uuidError)

        val src = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ParcelAdminScreen.kt").readText()
        assertTrue(src.contains(".linkpointFieldError(residentSearchError)"))
        assertTrue(src.contains(".linkpointFieldError(addUuidError)"))
        assertTrue(src.contains("parcel_resident_uuid_input"))
    }

    @Test
    fun calendarScreenValidationIdentifiesInvalidFieldsAndExposesErrorSemantics() {
        val allInvalid = validateCalendarForm(
            title = "   ",
            start = "not-a-date",
            minutes = "0",
            zoneId = ZoneOffset.UTC,
        )
        assertFalse(allInvalid.isValid)
        assertTrue(allInvalid.titleError is UiText.StringResource)
        assertTrue(allInvalid.startError is UiText.StringResource)
        assertTrue(allInvalid.minutesError is UiText.StringResource)

        val valid = validateCalendarForm(
            title = "Grid Meetup",
            start = "2026-11-05 19:30",
            minutes = "60",
            zoneId = ZoneOffset.UTC,
        )
        assertTrue(valid.isValid)
        assertNull(valid.titleError)
        assertNull(valid.startError)
        assertNull(valid.minutesError)
        assertEquals(60L, valid.durationMinutes)

        val moreSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/CalendarScreen.kt").readText() +
            "\n" + resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/BlockedListScreen.kt").readText()
        assertTrue(moreSrc.contains(".linkpointFieldError(titleError)"))
        assertTrue(moreSrc.contains(".linkpointFieldError(startError)"))
        assertTrue(moreSrc.contains(".linkpointFieldError(minutesError)"))
        assertTrue(moreSrc.contains(".linkpointFieldError(nameError)"))
        assertTrue(moreSrc.contains(".linkpointFieldError(uuidError)"))
    }

    @Test
    fun secondaryFormsBindSupportingTextAndFieldErrorSemantics() {
        val mapSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/MapScreen.kt").readText()
        assertTrue(mapSrc.contains(".linkpointFieldError(destinationError)"))
        assertTrue(mapSrc.contains("supportingText ="))

        val paySrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LindenPaymentModal.kt").readText()
        assertTrue(paySrc.contains(".linkpointFieldError(customAmountError)"))
        assertTrue(paySrc.contains("supportingText = customAmountError?.let"))

        val profileSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ProfileExtrasDialog.kt").readText()
        assertTrue(profileSrc.contains(".linkpointFieldError(slImageUuidError)"))
        assertTrue(profileSrc.contains(".linkpointFieldError(flImageUuidError)"))
        assertTrue(profileSrc.contains(".linkpointFieldError(adFeeError)"))

        val chatSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt").readText()
        assertTrue(chatSrc.contains(".linkpointFieldError(errorMessage)"))

        val lslSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LslScriptEditorDialog.kt").readText()
        assertTrue(lslSrc.contains("contentDescription = lslSourceCd"))
    }
}
