package app.linkpoint.viewer.security

import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialNoCreateOptionException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.CreateCredentialUnsupportedException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import app.linkpoint.core.login.Grid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginCredentialGatewayTest {

    @Test
    fun formatIdentifierQualifiesResidentNameWithNormalizedLowercaseGridKey() {
        assertEquals(
            "Jane Doe@agni",
            LoginCredentialCodec.formatIdentifier("  Jane Doe  ", "AGNI"),
        )
        assertEquals(
            "Alt Resident@osgrid",
            LoginCredentialCodec.formatIdentifier("Alt Resident", " OSgrid "),
        )
        assertEquals(
            "Builder@my-custom-grid",
            LoginCredentialCodec.formatIdentifier("Builder", "My-Custom-Grid"),
        )
    }

    @Test
    fun parseIdentifierExtractsPresetAndCustomGridsCaseInsensitively() {
        val customGrid = Grid(
            key = "custom-opensim",
            label = "Custom OpenSim",
            loginUrl = "https://grid.example.org:8002/",
        )

        val preset = LoginCredentialCodec.parseIdentifier(
            rawId = "Jane Doe@OSGRID",
            fallbackGridKey = Grid.AGNI.key,
            availableGrids = listOf(customGrid),
        )
        assertEquals("Jane Doe", preset.residentName)
        assertEquals(Grid.OSGRID.key, preset.gridKey)
        assertTrue(preset.matchedKnownGrid)

        val custom = LoginCredentialCodec.parseIdentifier(
            rawId = "Jane Doe@CUSTOM-OPENSIM",
            fallbackGridKey = Grid.AGNI.key,
            availableGrids = listOf(customGrid),
        )
        assertEquals("Jane Doe", custom.residentName)
        assertEquals("custom-opensim", custom.gridKey)
        assertTrue(custom.matchedKnownGrid)
    }

    @Test
    fun parseIdentifierFallsBackToActiveGridForPlainLegacyUsernames() {
        val resolved = LoginCredentialCodec.parseIdentifier(
            rawId = "Legacy Resident",
            fallbackGridKey = Grid.KITELY.key,
        )
        assertEquals("Legacy Resident", resolved.residentName)
        assertEquals(Grid.KITELY.key, resolved.gridKey)
        assertFalse(resolved.matchedKnownGrid)

        val malformed = LoginCredentialCodec.parseIdentifier(
            rawId = "@agni",
            fallbackGridKey = Grid.OSGRID.key,
        )
        assertEquals("@agni", malformed.residentName)
        assertEquals(Grid.OSGRID.key, malformed.gridKey)
        assertFalse(malformed.matchedKnownGrid)
    }

    @Test
    fun parseIdentifierFallsBackToActiveGridWhenGridKeyIsUnknown() {
        val resolved = LoginCredentialCodec.parseIdentifier(
            rawId = "Jane Doe@missing-opensim",
            fallbackGridKey = Grid.ADITI.key,
            availableGrids = emptyList(),
        )
        assertEquals("Jane Doe", resolved.residentName)
        assertEquals(Grid.ADITI.key, resolved.gridKey)
        assertFalse(resolved.matchedKnownGrid)
    }

    @Test
    fun exceptionMappersTreatCancellationNoCredentialAndUnsupportedAsBenignStates() {
        assertEquals(
            CredentialGetResult.Cancelled,
            LoginCredentialPolicy.mapGetCredentialException(GetCredentialCancellationException("cancelled")),
        )
        assertEquals(
            CredentialGetResult.NoCredential,
            LoginCredentialPolicy.mapGetCredentialException(NoCredentialException("none")),
        )
        assertEquals(
            CredentialGetResult.Unsupported,
            LoginCredentialPolicy.mapGetCredentialException(GetCredentialUnsupportedException("no gms")),
        )
        assertEquals(
            CredentialGetResult.Failed("transient"),
            LoginCredentialPolicy.mapGetCredentialException(GetCredentialUnknownException("transient")),
        )

        assertEquals(
            CredentialSaveResult.Cancelled,
            LoginCredentialPolicy.mapCreateCredentialException(CreateCredentialCancellationException("cancelled")),
        )
        assertEquals(
            CredentialSaveResult.Unsupported,
            LoginCredentialPolicy.mapCreateCredentialException(CreateCredentialUnsupportedException("unsupported")),
        )
        assertEquals(
            CredentialSaveResult.Unsupported,
            LoginCredentialPolicy.mapCreateCredentialException(CreateCredentialNoCreateOptionException("no provider")),
        )
        assertEquals(
            CredentialSaveResult.Failed("error"),
            LoginCredentialPolicy.mapCreateCredentialException(CreateCredentialUnknownException("error")),
        )
    }

    @Test
    fun shouldOfferSaveSuppressesLocalMockgridBlankPasswordNonManualEditsAndAutoReconnect() {
        assertTrue(
            LoginCredentialPolicy.shouldOfferSave(
                gridKey = Grid.AGNI.key,
                residentName = "Jane Doe",
                password = "secret-password",
                passwordEditedManually = true,
                isAutoReconnect = false,
            ),
        )
        assertFalse(
            "Local grid logins must never prompt to save to Credential Manager",
            LoginCredentialPolicy.shouldOfferSave(
                gridKey = Grid.LOCAL.key,
                residentName = "Jane Doe",
                password = "secret-password",
                passwordEditedManually = true,
            ),
        )
        assertFalse(
            "Legacy mock grid logins must never prompt to save to Credential Manager",
            LoginCredentialPolicy.shouldOfferSave(
                gridKey = Grid.LEGACY_MOCK_KEY,
                residentName = "Jane Doe",
                password = "secret-password",
                passwordEditedManually = true,
            ),
        )
        assertFalse(
            "Offline manifold worlds must never prompt to save to Credential Manager",
            LoginCredentialPolicy.shouldOfferSave(
                gridKey = Grid.MY_WORLD.key,
                residentName = "Jane Doe",
                password = "secret-password",
                passwordEditedManually = true,
            ),
        )
        assertFalse(
            "Empty passwords must not emit a Credential Manager save request",
            LoginCredentialPolicy.shouldOfferSave(
                gridKey = Grid.OSGRID.key,
                residentName = "Jane Doe",
                password = "",
                passwordEditedManually = true,
            ),
        )
        assertFalse(
            "Passwords that were not entered or edited manually must not re-prompt",
            LoginCredentialPolicy.shouldOfferSave(
                gridKey = Grid.OSGRID.key,
                residentName = "Jane Doe",
                password = "secret-password",
                passwordEditedManually = false,
            ),
        )
        assertFalse(
            "Auto-reconnect must not emit a Credential Manager save request",
            LoginCredentialPolicy.shouldOfferSave(
                gridKey = Grid.OSGRID.key,
                residentName = "Jane Doe",
                password = "secret-password",
                passwordEditedManually = true,
                isAutoReconnect = true,
            ),
        )
    }

    @Test
    fun shouldAutoPromptOnLaunchOnlyWhenNoSavedAccountsBlankPasswordAndNotDismissed() {
        assertTrue(
            LoginCredentialPolicy.shouldAutoPromptOnLaunch(
                savedAccountsEmpty = true,
                passwordBlank = true,
                isWorking = false,
                isLindenGrid = true,
                alreadyAttemptedThisSession = false,
                dismissedThisSession = false,
            ),
        )
        assertFalse(
            LoginCredentialPolicy.shouldAutoPromptOnLaunch(
                savedAccountsEmpty = false,
                passwordBlank = true,
                isWorking = false,
                isLindenGrid = true,
                alreadyAttemptedThisSession = false,
                dismissedThisSession = false,
            ),
        )
        assertFalse(
            LoginCredentialPolicy.shouldAutoPromptOnLaunch(
                savedAccountsEmpty = true,
                passwordBlank = false,
                isWorking = false,
                isLindenGrid = true,
                alreadyAttemptedThisSession = false,
                dismissedThisSession = false,
            ),
        )
        assertFalse(
            LoginCredentialPolicy.shouldAutoPromptOnLaunch(
                savedAccountsEmpty = true,
                passwordBlank = true,
                isWorking = false,
                isLindenGrid = true,
                alreadyAttemptedThisSession = true,
                dismissedThisSession = false,
            ),
        )
        assertFalse(
            LoginCredentialPolicy.shouldAutoPromptOnLaunch(
                savedAccountsEmpty = true,
                passwordBlank = true,
                isWorking = false,
                isLindenGrid = true,
                alreadyAttemptedThisSession = false,
                dismissedThisSession = true,
            ),
        )
    }
}
