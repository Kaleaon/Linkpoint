package app.linkpoint.viewer.ui

import app.linkpoint.core.login.Grid
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.viewer.data.SavedAccountProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginSavedAccountRemovalTest {

    private fun sampleState(
        gridKey: String = Grid.AGNI.key,
        name: String = "Alice Resident",
        unlockedAccountKey: String? = "${Grid.AGNI.key}|Alice Resident",
    ): LoginSavedAccountFormState = LoginSavedAccountFormState(
        gridKey = gridKey,
        name = name,
        password = "secret-password",
        passwordVisible = true,
        passwordEditedManually = true,
        mfa = "123456",
        start = "uri:Ahern&128&128&30",
        customStartMode = true,
        customStartInput = "Ahern/128/128/30",
        selectedFavoriteName = "Home Base",
        selectedDest = SlurlDestination(region = "Ahern", x = 128, y = 128, z = 30),
        unlockedAccountKey = unlockedAccountKey,
        hasSavedPasswordForAccount = true,
        biometricUnlockError = "Biometric prompt cancelled",
    )

    @Test
    fun removingActiveAccountClearsFormCredentialsBiometricStateAndRememberedName() {
        val state = sampleState(name = "  alice resident  ")
        val removed = SavedAccountProfile(
            gridKey = Grid.AGNI.key.uppercase(),
            gridLabel = Grid.AGNI.label,
            residentName = "Alice Resident",
            startLocation = "uri:Ahern&128&128&30",
        )

        val result = LoginSavedAccountRemovalLogic.applyRemoval(
            state = state,
            removedProfile = removed,
            prefsGridKey = Grid.AGNI.key,
            prefsRememberedName = "Alice Resident",
        )

        assertTrue(result.matchedActiveForm)
        assertTrue(result.shouldClearRememberedName)
        assertTrue(result.shouldClearLoginFormDraft)
        assertTrue(result.shouldClearLoginPrompt)
        assertEquals(Grid.AGNI.key, result.formState.gridKey)
        assertEquals("", result.formState.name)
        assertEquals("", result.formState.password)
        assertFalse(result.formState.passwordVisible)
        assertFalse(result.formState.passwordEditedManually)
        assertEquals("", result.formState.mfa)
        assertEquals("last", result.formState.start)
        assertFalse(result.formState.customStartMode)
        assertEquals("", result.formState.customStartInput)
        assertNull(result.formState.selectedFavoriteName)
        assertNull(result.formState.selectedDest)
        assertNull(result.formState.unlockedAccountKey)
        assertFalse(result.formState.hasSavedPasswordForAccount)
        assertNull(result.formState.biometricUnlockError)
    }

    @Test
    fun removingNonActiveAccountPreservesActiveFormAndUnlockedState() {
        val state = sampleState()
        val removedDifferentUser = SavedAccountProfile(
            gridKey = Grid.AGNI.key,
            gridLabel = Grid.AGNI.label,
            residentName = "Bob Builder",
        )
        val removedDifferentGrid = SavedAccountProfile(
            gridKey = Grid.OSGRID.key,
            gridLabel = Grid.OSGRID.label,
            residentName = "Alice Resident",
        )

        for (removed in listOf(removedDifferentUser, removedDifferentGrid)) {
            val result = LoginSavedAccountRemovalLogic.applyRemoval(
                state = state,
                removedProfile = removed,
                prefsGridKey = Grid.AGNI.key,
                prefsRememberedName = "Alice Resident",
            )

            assertFalse(result.matchedActiveForm)
            assertFalse(result.shouldClearRememberedName)
            assertFalse(result.shouldClearLoginFormDraft)
            assertFalse(result.shouldClearLoginPrompt)
            assertEquals(state, result.formState)
        }
    }

    @Test
    fun removingAccountResetsMatchingBiometricUnlockKeyEvenWhenFormShowsAnotherAccount() {
        val state = sampleState(
            gridKey = Grid.AGNI.key,
            name = "Alice Resident",
            unlockedAccountKey = "${Grid.OSGRID.key}|Bob Builder",
        )
        val removed = SavedAccountProfile(
            gridKey = Grid.OSGRID.key,
            gridLabel = Grid.OSGRID.label,
            residentName = "bob builder",
        )

        val result = LoginSavedAccountRemovalLogic.applyRemoval(
            state = state,
            removedProfile = removed,
            prefsGridKey = Grid.AGNI.key,
            prefsRememberedName = "Alice Resident",
        )

        assertFalse(result.matchedActiveForm)
        assertFalse(result.shouldClearRememberedName)
        assertFalse(result.shouldClearLoginFormDraft)
        assertFalse(result.shouldClearLoginPrompt)
        assertNull(result.formState.unlockedAccountKey)
        assertEquals(state.copy(unlockedAccountKey = null), result.formState)
    }

    @Test
    fun removingAccountClearsPersistedRememberedNameWhenPrefsMatchRemovedProfile() {
        val state = sampleState(
            gridKey = Grid.AGNI.key,
            name = "Charlie New",
            unlockedAccountKey = null,
        )
        val removed = SavedAccountProfile(
            gridKey = Grid.AGNI.key,
            gridLabel = Grid.AGNI.label,
            residentName = "Bob Builder",
        )

        val result = LoginSavedAccountRemovalLogic.applyRemoval(
            state = state,
            removedProfile = removed,
            prefsGridKey = Grid.AGNI.key,
            prefsRememberedName = "bob builder",
        )

        assertFalse(result.matchedActiveForm)
        assertTrue(result.shouldClearRememberedName)
        assertFalse(result.shouldClearLoginFormDraft)
        assertFalse(result.shouldClearLoginPrompt)
        assertEquals(state, result.formState)
    }
}
