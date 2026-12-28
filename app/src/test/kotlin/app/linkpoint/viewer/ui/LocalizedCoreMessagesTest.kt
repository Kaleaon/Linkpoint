package app.linkpoint.viewer.ui

import android.app.Application
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.AvatarHealthActionResult
import app.linkpoint.core.AvatarHealthOutcome
import app.linkpoint.core.chat.AutoReplaceImportFailureReason
import app.linkpoint.core.inventory.InventoryFetchException
import app.linkpoint.core.inventory.LinkBulkFailureKind
import app.linkpoint.core.inventory.LinkBulkOperationError
import app.linkpoint.core.login.LoginFailureReason
import app.linkpoint.core.model.AppearanceBakeStage
import app.linkpoint.core.model.AppearanceSyncFailureReason
import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.AppearanceSyncSuccessReason
import app.linkpoint.core.model.AppearanceUploadStage
import app.linkpoint.core.model.BuyObjectResult
import app.linkpoint.core.model.CapabilityResourceResult
import app.linkpoint.core.model.CofSyncFailureKind
import app.linkpoint.core.model.CurrentOutfitItemAction
import app.linkpoint.core.model.DisconnectReason
import app.linkpoint.core.model.EditableInventoryItemIssue
import app.linkpoint.core.model.EditableInventoryItemKind
import app.linkpoint.core.model.InvalidObjectSaleReason
import app.linkpoint.core.model.InventoryCreationKind
import app.linkpoint.core.model.InventoryMutationOp
import app.linkpoint.core.model.LibraryItemAction
import app.linkpoint.core.model.OutfitFolderAction
import app.linkpoint.core.model.SaveOutfitResult
import app.linkpoint.core.model.SessionNoticeReason
import app.linkpoint.core.model.TrashBlockedAction
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WorldObjectAction
import app.linkpoint.core.net.AutoReconnectState
import app.linkpoint.core.net.RecoveryErrorCode
import app.linkpoint.core.tools.LinkResult
import app.linkpoint.core.tools.LinkValidationError
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class LocalizedCoreMessagesTest {

    private val context: Application
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun allLoginFailureReasonsFormatWithoutMissingPlaceholders() {
        val cases = listOf(
            LoginFailureReason.MfaChallenge(null),
            LoginFailureReason.MfaChallenge("Enter TOTP"),
            LoginFailureReason.BadCredentials,
            LoginFailureReason.AlreadyLoggedIn,
            LoginFailureReason.TermsOfServiceRequired,
            LoginFailureReason.TermsOfServiceNotAccepted("Second Life"),
            LoginFailureReason.UpdateRequired,
            LoginFailureReason.CriticalMessage(null),
            LoginFailureReason.CriticalMessage("Maintenance window"),
            LoginFailureReason.AccountDisabled,
            LoginFailureReason.MfaFailed(null),
            LoginFailureReason.MfaFailed("Code expired"),
            LoginFailureReason.XmlRpcFault("500 internal"),
            LoginFailureReason.TooManyRedirects,
            LoginFailureReason.GridRefused(null),
            LoginFailureReason.GridRefused("Grid busy"),
            LoginFailureReason.MissingAvatarName,
            LoginFailureReason.InvalidAvatarNameCharacters,
            LoginFailureReason.InvalidStartLocation,
            LoginFailureReason.MissingPassword,
            LoginFailureReason.InvalidInput,
            LoginFailureReason.RedirectInvalidInitialUrl,
            LoginFailureReason.RedirectInvalidTarget,
            LoginFailureReason.RedirectHttpsDowngrade,
            LoginFailureReason.RedirectCrossDomain("evil.example"),
            LoginFailureReason.RedirectDisallowedTarget("127.0.0.1"),
            LoginFailureReason.ResponseTooLarge(2 * 1024 * 1024),
            LoginFailureReason.HttpStatus(503),
            LoginFailureReason.Timeout(60),
            LoginFailureReason.ConnectionError("DNS failed"),
            LoginFailureReason.LocalGridFailed("Port busy"),
        )

        for (reason in cases) {
            val rendered = reason.formatLocalized(context)
            assertTrue("Expected non-blank text for $reason", rendered.isNotBlank())
            assertFalse("Unformatted placeholder in $reason -> $rendered", rendered.contains("%1$"))
        }

        assertTrue(LoginFailureReason.HttpStatus(503).formatLocalized(context).contains("503"))
        assertTrue(LoginFailureReason.Timeout(60).formatLocalized(context).contains("60"))
        assertTrue(LoginFailureReason.RedirectCrossDomain("evil.example").formatLocalized(context).contains("evil.example"))
        assertTrue(LoginFailureReason.CriticalMessage("Maintenance window").formatLocalized(context).contains("Maintenance window"))
    }

    @Test
    fun recoveryErrorCodesFormatExpectedValues() {
        val exhausted = RecoveryErrorCode.RetriesExhausted(3).formatLocalized(context)
        assertTrue(exhausted.contains("3"))

        val custom = RecoveryErrorCode.Custom("CAPS_FETCH", 5).formatLocalized(context)
        assertTrue(custom.contains("CAPS_FETCH"))
        assertTrue(custom.contains("5"))
    }

    @Test
    fun allDisconnectReasonsFormatWithAndWithoutRegion() {
        val reasons = listOf(
            DisconnectReason.SimulatorUnresponsive,
            DisconnectReason.EventQueueExpired,
            DisconnectReason.CapabilitiesExpired,
            DisconnectReason.CapabilitiesUnreachable(null),
            DisconnectReason.CapabilitiesUnreachable("HTTP 502"),
            DisconnectReason.EventQueueUnresponsive,
            DisconnectReason.KickedByGrid("You were disconnected by the simulator"),
            DisconnectReason.KickedByGrid("Region restarting in 1 minute"),
            DisconnectReason.Other("Custom network drop"),
            DisconnectReason.Other(""),
        )

        for (reason in reasons) {
            val plain = reason.formatLocalized(context)
            val withRegion = reason.formatLocalized(context, regionName = "Ahern")
            assertTrue("Expected non-blank plain message for $reason", plain.isNotBlank())
            assertTrue("Expected region name in message for $reason -> $withRegion", withRegion.contains("Ahern"))
        }
    }

    @Test
    fun allSessionNoticeReasonsFormatCleanly() {
        val reasons = buildList {
            add(SessionNoticeReason.NotConnected)
            add(SessionNoticeReason.RlvaEnvironmentRestricted)
            add(SessionNoticeReason.RlvaPublicChatRestricted)
            add(SessionNoticeReason.RlvaTeleportLocationRestricted)
            add(SessionNoticeReason.RlvaTeleportHomeRestricted)
            add(SessionNoticeReason.RlvaTeleportLandmarkRestricted)
            add(SessionNoticeReason.RlvaTeleportSeatedRestricted)
            add(SessionNoticeReason.RlvaTeleportLureRestricted)
            add(SessionNoticeReason.RlvaFlyingRestricted)
            add(SessionNoticeReason.RlvaSittingRestricted)
            add(SessionNoticeReason.RlvaGroundSittingRestricted)
            add(SessionNoticeReason.RlvaStandingUpRestricted)
            add(SessionNoticeReason.RlvaAlwaysRunRestricted)
            add(SessionNoticeReason.RlvaOutfitRestricted)
            add(SessionNoticeReason.RlvaShapeRestricted)
            add(SessionNoticeReason.RlvaTouchDistanceExceeded(1.5f))
            add(SessionNoticeReason.RlvaSitDistanceExceeded(2.0f))
            add(SessionNoticeReason.RlvaRemoveWearableRestricted(WearableType.SHIRT))
            add(SessionNoticeReason.RlvaReorderWearableRestricted(WearableType.JACKET))
            add(SessionNoticeReason.RlvaAllClothingRestricted(1))
            add(SessionNoticeReason.RlvaAllClothingRestricted(3))
            add(SessionNoticeReason.RlvaAllOutfitItemsRestricted("Nightwear", 1))
            add(SessionNoticeReason.RlvaAllOutfitItemsRestricted("Nightwear", 4))
            add(SessionNoticeReason.RlvaAllAttachmentsRestricted(1))
            add(SessionNoticeReason.RlvaAllAttachmentsRestricted(2))
            add(SessionNoticeReason.RlvaAttachDefaultPointRestricted)
            add(SessionNoticeReason.RlvaAttachObjectsRestricted)
            add(SessionNoticeReason.RlvaAttachPointRestricted("Right Hand"))
            add(SessionNoticeReason.RlvaReplaceAttachmentsRestricted)
            add(SessionNoticeReason.RlvaReplaceAttachmentOnPointRestricted("Chest"))
            add(SessionNoticeReason.RlvaReplaceLockedAttachmentOnPointRestricted("Skull"))
            add(SessionNoticeReason.RlvaReplaceDefaultPointRestricted)
            add(SessionNoticeReason.RlvaDetachRestricted)
            add(SessionNoticeReason.RlvaDetachLockedAttachmentRestricted)
            add(SessionNoticeReason.RlvaDetachPointRestricted("Left Hand"))
            add(SessionNoticeReason.RlvaAttachSharedFolderRestricted("Outfits/Casual"))
            add(SessionNoticeReason.RlvaDetachSharedFolderRestricted("Outfits/Casual"))
            add(SessionNoticeReason.RlvaRezRestricted)
            add(SessionNoticeReason.RlvaShareRestricted)
            add(SessionNoticeReason.TeleportTimedOut)
            add(SessionNoticeReason.TeleportFailed(null))
            add(SessionNoticeReason.TeleportFailed("Destination full"))
            add(SessionNoticeReason.CircuitRequestUnanswered)
            add(SessionNoticeReason.EventQueueGone)
            add(SessionNoticeReason.EventQueueError("502 Bad Gateway"))
            add(SessionNoticeReason.CapabilitiesExpiredRestoring)
            add(SessionNoticeReason.CapabilitiesUnreachable(null))
            add(SessionNoticeReason.CapabilitiesUnreachable("Timeout"))
            add(SessionNoticeReason.RegionCrossingFailed(null))
            add(SessionNoticeReason.RegionCrossingFailed("Neighbor offline"))
            add(SessionNoticeReason.RegionRestartCancelled(null))
            add(SessionNoticeReason.RegionRestartCancelled("Ahern"))
            add(SessionNoticeReason.StandUpBeforeFlying)
            add(SessionNoticeReason.UnableToSitOnObject)
            add(SessionNoticeReason.ResidentNotInRegion)
            add(SessionNoticeReason.ResidentNotNearbyToFollow)
            add(SessionNoticeReason.ParcelDetailsUnavailableForTeleport)
            add(SessionNoticeReason.DestinationCoordinatesUnavailable("Sandbox"))
            add(SessionNoticeReason.GroupEjectFailed)
            add(SessionNoticeReason.GroupJoinFailed)
            add(SessionNoticeReason.GroupLeaveFailed)
            add(SessionNoticeReason.GroupBanRequestHttpFailed(403))
            add(SessionNoticeReason.GroupBanRequestFailed(null))
            add(SessionNoticeReason.GroupBanRequestFailed("Forbidden"))
            add(SessionNoticeReason.GroupServerMessage("Group limit reached"))
            add(SessionNoticeReason.GroupLandContributionNegative)
            add(SessionNoticeReason.PaymentFailed(null))
            add(SessionNoticeReason.PaymentFailed("Transaction declined"))
            add(SessionNoticeReason.InsufficientLindenBalance(500, 120))
            WorldObjectAction.entries.forEach { action ->
                add(SessionNoticeReason.CannotTargetAvatar(action))
                add(SessionNoticeReason.CannotTargetWornAttachment(action))
            }
            add(SessionNoticeReason.NoModifyPermissionForObject)
            add(SessionNoticeReason.NoModifyPermissionForScript)
            add(SessionNoticeReason.LibraryFolderReadOnly(null))
            add(SessionNoticeReason.LibraryFolderReadOnly("Objects"))
            add(SessionNoticeReason.LibraryFolderCannotEmpty("Objects"))
            add(SessionNoticeReason.SystemFolderProtected("Clothing"))
            add(SessionNoticeReason.SystemFolderCannotEmpty("Clothing"))
            add(SessionNoticeReason.CurrentOutfitFoldersProtected)
            InventoryCreationKind.entries.forEach { kind ->
                add(SessionNoticeReason.CannotCreateInLibrary(kind))
                add(SessionNoticeReason.CannotCreateInTrash(kind))
            }
            add(SessionNoticeReason.CannotCreateInCurrentOutfit)
            LibraryItemAction.entries.forEach { add(SessionNoticeReason.LibraryItemReadOnly(it)) }
            CurrentOutfitItemAction.entries.forEach { add(SessionNoticeReason.CurrentOutfitItemProtected(it)) }
            EditableInventoryItemIssue.entries.forEach {
                add(SessionNoticeReason.EditableInventoryItemError(EditableInventoryItemKind.NOTECARD, it))
            }
            add(SessionNoticeReason.DestinationFolderNotFound)
            add(SessionNoticeReason.CannotPlaceInLibrary)
            add(SessionNoticeReason.CannotPlaceInCurrentOutfit)
            add(SessionNoticeReason.UseMoveToTrashForTrash)
            add(SessionNoticeReason.CannotMoveFolderIntoSelf(null))
            add(SessionNoticeReason.CannotMoveFolderIntoSelf("Closet"))
            TrashBlockedAction.entries.forEach { add(SessionNoticeReason.ItemInTrashBeforeAction("Item", it)) }
            add(SessionNoticeReason.CannotCopyInventoryLink("My Link"))
            add(SessionNoticeReason.NoCopyPermission("Rare Coat"))
            InventoryMutationOp.entries.forEach { add(SessionNoticeReason.InventoryMutationFailed(it)) }
            add(SessionNoticeReason.PersonalInventoryNotReady)
            add(SessionNoticeReason.InventoryRootUnavailable)
            add(SessionNoticeReason.CopyToMyInventoryFailed("Hat"))
            add(SessionNoticeReason.CopySkippedItems(1, "Library"))
            add(SessionNoticeReason.CopySkippedItems(5, "Library"))
            add(SessionNoticeReason.CreatePersonalFolderFailed("Props"))
            add(SessionNoticeReason.ItemCannotBeRezzed("Notecard"))
            add(SessionNoticeReason.RezLinkOpenOriginalFolderFirst("Chair"))
            add(SessionNoticeReason.ItemAlreadyBeingRezzed("Chair"))
            add(SessionNoticeReason.OutfitOperationInProgress)
            add(SessionNoticeReason.BrokenOutfitLinksSkipped(1))
            add(SessionNoticeReason.BrokenOutfitLinksSkipped(3))
            add(SessionNoticeReason.LinkedItemLoadFailed("Boots"))
            add(SessionNoticeReason.WearablesSyncingFromServer)
            add(SessionNoticeReason.MaxWornWearablesExceeded(60))
            add(SessionNoticeReason.CannotRemoveRequiredBodyPart(null))
            add(SessionNoticeReason.CannotRemoveRequiredBodyPart(WearableType.SHAPE))
            OutfitFolderAction.entries.forEach { action ->
                add(SessionNoticeReason.CurrentOutfitFolderActionDisallowed(action))
                add(SessionNoticeReason.FolderInTrashBeforeOutfitAction(action))
            }
            add(SessionNoticeReason.OutfitFolderLoadFailed())
            add(SessionNoticeReason.CofLoadFailedBeforeSave)
            add(SessionNoticeReason.CofLoadFailedBeforeUpdate)
            add(SessionNoticeReason.CreateOutfitFolderFailed("Evening"))
            add(SessionNoticeReason.SaveOutfitAllLinksFailed("Evening", 4))
            add(SessionNoticeReason.SaveOutfitPartiallySaved("Evening", 2, 1))
            add(SessionNoticeReason.UpdateOutfitPartiallyUpdated(3, 1))
            add(SessionNoticeReason.UpdateOutfitLinksFailed())
            add(SessionNoticeReason.UpdateOutfitLayerOrderFailed())
            add(SessionNoticeReason.RemoveStaleOutfitLinksFailed())
            add(SessionNoticeReason.SomeStaleOutfitLinksNotRemoved)
            add(SessionNoticeReason.OutfitUpdatedRefreshFailed("Evening"))
            add(SessionNoticeReason.SaveShapeFailed(isNewShape = false))
            add(SessionNoticeReason.SaveShapeFailed(isNewShape = true))
            CofSyncFailureKind.entries.forEach { add(SessionNoticeReason.CofSyncFailed(it)) }
            add(SessionNoticeReason.GesturesDisabled)
            add(SessionNoticeReason.Generic("Simulator message"))
        }

        for (reason in reasons) {
            val rendered = reason.formatLocalized(context)
            assertTrue("Expected non-blank text for $reason", rendered.isNotBlank())
            assertFalse("Unformatted placeholder in $reason -> $rendered", rendered.contains("%1$"))
            assertFalse("Unformatted placeholder in $reason -> $rendered", rendered.contains("%2$"))
            assertFalse("Unformatted placeholder in $reason -> $rendered", rendered.contains("%3$"))
        }

        assertTrue(SessionNoticeReason.DestinationCoordinatesUnavailable("Sandbox").formatLocalized(context).contains("Sandbox"))
        assertTrue(SessionNoticeReason.TeleportFailed("Destination full").formatLocalized(context).contains("Destination full"))
        assertTrue(SessionNoticeReason.RegionRestartCancelled("Ahern").formatLocalized(context).contains("Ahern"))
        val oneBroken = SessionNoticeReason.BrokenOutfitLinksSkipped(1).formatLocalized(context)
        val threeBroken = SessionNoticeReason.BrokenOutfitLinksSkipped(3).formatLocalized(context)
        assertTrue(oneBroken.contains("1"))
        assertTrue(threeBroken.contains("3"))
        assertNotEquals(oneBroken, threeBroken)
    }

    @Test
    fun allLinkBulkOperationErrorsFormatCleanly() {
        val folderId = UUID.randomUUID()
        for (kind in LinkBulkFailureKind.entries) {
            val withName = LinkBulkOperationError(
                kind = kind,
                folderId = folderId,
                folderName = "Winter Outfit",
                detail = "Raw debug message",
            ).formatLocalized(context)
            assertTrue("Expected non-blank for $kind", withName.isNotBlank())
            assertFalse("Unformatted placeholder for $kind -> $withName", withName.contains("%1$"))

            val withoutName = LinkBulkOperationError(
                kind = kind,
                folderId = null,
                folderName = null,
                detail = "Raw debug message",
            ).formatLocalized(context)
            assertTrue("Expected non-blank fallback for $kind", withoutName.isNotBlank())
            assertFalse("Unformatted placeholder for $kind -> $withoutName", withoutName.contains("%1$"))
        }
    }

    @Test
    fun allAutoReplaceImportFailureReasonsFormatCleanly() {
        val reasons = listOf(
            AutoReplaceImportFailureReason.EmptyInput,
            AutoReplaceImportFailureReason.MalformedXml,
            AutoReplaceImportFailureReason.RootElementNotMap,
            AutoReplaceImportFailureReason.MissingExpectedKeys,
            AutoReplaceImportFailureReason.NoValidLists,
        )
        for (reason in reasons) {
            val rendered = reason.formatLocalized(context)
            assertTrue("Expected non-blank text for $reason", rendered.isNotBlank())
            assertFalse("Unformatted placeholder in $reason -> $rendered", rendered.contains("%1$"))
        }
    }

    @Test
    fun nonEnglishLocaleFormatsTypedReasonsWithoutEnglishFallback() {
        val deConfig = Configuration(context.resources.configuration).apply {
            setLocale(Locale.GERMAN)
        }
        val deContext = context.createConfigurationContext(deConfig)

        val enBroken = SessionNoticeReason.BrokenOutfitLinksSkipped(2).formatLocalized(context)
        val deBroken = SessionNoticeReason.BrokenOutfitLinksSkipped(2).formatLocalized(deContext)
        assertNotEquals(enBroken, deBroken)
        assertTrue(deBroken.contains("2"))

        val enLinkErr = LinkBulkOperationError(
            kind = LinkBulkFailureKind.DELETE_FAILED,
            folderName = "Closet",
            detail = "Failed to delete link in Closet",
        ).formatLocalized(context)
        val deLinkErr = LinkBulkOperationError(
            kind = LinkBulkFailureKind.DELETE_FAILED,
            folderName = "Closet",
            detail = "Failed to delete link in Closet",
        ).formatLocalized(deContext)
        assertNotEquals(enLinkErr, deLinkErr)
        assertTrue(deLinkErr.contains("Closet"))

        val enXmlErr = AutoReplaceImportFailureReason.MalformedXml.formatLocalized(context)
        val deXmlErr = AutoReplaceImportFailureReason.MalformedXml.formatLocalized(deContext)
        assertNotEquals(enXmlErr, deXmlErr)
    }

    @Test
    fun uploadValidationIssuesQuoteFailuresAndAssetKindsFormatCleanly() {
        val issues = listOf(
            UploadValidationIssue.SoundUnsupportedSampleRate(48000),
            UploadValidationIssue.SoundZeroDuration,
            UploadValidationIssue.SoundTooLong(42.5f),
            UploadValidationIssue.SoundInvalidOgg(null),
            UploadValidationIssue.SoundInvalidOgg("corrupt page"),
            UploadValidationIssue.SoundNonPcmWav(3),
            UploadValidationIssue.SoundUnrecognizedHeader,
            UploadValidationIssue.AnimationBvhEncodeFailed(null),
            UploadValidationIssue.AnimationBvhEncodeFailed("missing MOTION"),
            UploadValidationIssue.AnimationInvalidBinaryHeader,
            UploadValidationIssue.AnimationTooSmall,
            UploadValidationIssue.Custom("Transcoder error"),
        )
        for (issue in issues) {
            val rendered = issue.formatLocalized(context)
            assertTrue("Expected non-blank text for $issue", rendered.isNotBlank())
            assertFalse("Unformatted placeholder in $issue -> $rendered", rendered.contains("%1$"))
        }

        val quoteReasons = listOf(
            UploadQuoteFailureReason.QuoteFetchFailed(null),
            UploadQuoteFailureReason.QuoteFetchFailed("HTTP 500"),
            UploadQuoteFailureReason.QuoteExpired(null),
            UploadQuoteFailureReason.QuoteExpired("410 Gone"),
            UploadQuoteFailureReason.UploadFailed(null),
            UploadQuoteFailureReason.UploadFailed("Timeout"),
        )
        for (qr in quoteReasons) {
            val rendered = qr.formatLocalized(context)
            assertTrue("Expected non-blank text for $qr", rendered.isNotBlank())
            assertFalse("Unformatted placeholder in $qr -> $rendered", rendered.contains("%1$"))
        }

        for (kind in UploadAssetKind.entries) {
            assertTrue(kind.shortLabelLocalized(context).isNotBlank())
            assertTrue(kind.titleLocalized(context).isNotBlank())
            assertTrue(kind.hintLocalized(context).isNotBlank())
            assertTrue(kind.defaultFolderLabelLocalized(context).isNotBlank())
        }
    }

    @Test
    fun autoReconnectStatesFormatLocalizedStatus() {
        assertNull(AutoReconnectState.Idle.formatStatusLocalized(context))
        assertNull(AutoReconnectState.Exhausted(5).formatStatusLocalized(context))
        assertTrue(AutoReconnectState.WaitingForNetwork(attempt = 1, maxAttempts = 5).formatStatusLocalized(context)!!.isNotBlank())
        val scheduled = AutoReconnectState.Scheduled(attempt = 2, maxAttempts = 5, delayMs = 4000L)
            .formatStatusLocalized(context)!!
        assertTrue(scheduled.contains("2"))
        assertTrue(scheduled.contains("5"))
        val attempting = AutoReconnectState.Attempting(attempt = 3, maxAttempts = 5)
            .formatStatusLocalized(context)!!
        assertTrue(attempting.contains("3"))
        assertTrue(attempting.contains("5"))
    }

    @Test
    fun throwableToUserFacingErrorClassifiesCommonFailuresWithoutLeakingInternals() {
        val timeoutMsg = SocketTimeoutException("Read timed out after 30000ms on cap FetchInventory2")
            .toUserFacingError(context)
        assertEquals(context.getString(R.string.core_error_timeout), timeoutMsg)
        assertFalse(timeoutMsg.contains("FetchInventory2"))
        assertFalse(timeoutMsg.contains("30000ms"))

        val offlineDns = UnknownHostException("sim1234.agni.lindenlab.com")
            .toUserFacingError(context)
        assertEquals(context.getString(R.string.core_error_offline), offlineDns)
        assertFalse(offlineDns.contains("agni.lindenlab.com"))

        val offlineConnect = ConnectException("Failed to connect to /10.0.0.1:443")
            .toUserFacingError(context)
        assertEquals(context.getString(R.string.core_error_offline), offlineConnect)

        val httpFailure = IOException("HTTP 503 Service Unavailable for 11111111-2222-3333-4444-555555555555")
            .toUserFacingError(context)
        assertEquals(context.getString(R.string.core_error_server_request_failed), httpFailure)
        assertFalse(httpFailure.contains("503"))
        assertFalse(httpFailure.contains("11111111-2222-3333-4444-555555555555"))

        val missingCap = IOException("ViewerAsset capability not available for asset 11111111-2222-3333-4444-555555555555")
            .toUserFacingError(context)
        assertEquals(context.getString(R.string.core_error_capability_unavailable), missingCap)
        assertFalse(missingCap.contains("ViewerAsset"))
        assertFalse(missingCap.contains("11111111-2222-3333-4444-555555555555"))

        val invFetchCapMissing = InventoryFetchException(
            message = "FetchInventoryDescendents2 capability is not available.",
        ).toUserFacingError(context)
        assertEquals(context.getString(R.string.core_error_capability_unavailable), invFetchCapMissing)
        assertFalse(invFetchCapMissing.contains("FetchInventoryDescendents2"))

        val invFetchHttp = InventoryFetchException(
            message = "Inventory service answered HTTP 502",
            statusCode = 502,
        ).toUserFacingError(context)
        assertEquals(context.getString(R.string.core_error_server_request_failed), invFetchHttp)
        assertFalse(invFetchHttp.contains("502"))

        val wrappedTimeout = RuntimeException(
            "Wrapper message",
            SocketTimeoutException("connect timed out"),
        ).toUserFacingError(context)
        assertEquals(context.getString(R.string.core_error_timeout), wrappedTimeout)

        val unknown = IllegalArgumentException("Internal stack detail: bad pcode=47")
            .toUserFacingError(context)
        assertEquals(context.getString(R.string.core_error_generic), unknown)
        assertFalse(unknown.contains("pcode=47"))

        val deConfig = Configuration(context.resources.configuration).apply {
            setLocale(Locale.GERMAN)
        }
        val deContext = context.createConfigurationContext(deConfig)
        val deTimeout = SocketTimeoutException("timed out").toUserFacingError(deContext)
        assertNotEquals(timeoutMsg, deTimeout)
    }

    @Test
    fun capabilityResourceErrorMapsWithoutLeakingHttpCodesOrInternalFields() {
        val httpErr = CapabilityResourceResult.Error(
            "LandResources HTTP 500: missing script_memory_used field",
        ).toUserFacingError(context)
        assertEquals(context.getString(R.string.core_error_server_request_failed), httpErr)
        assertFalse(httpErr.contains("500"))
        assertFalse(httpErr.contains("script_memory_used"))

        val capErr = CapabilityResourceResult.Error(
            "ObjectMedia capability is not available in this region.",
        ).toUserFacingError(context)
        assertEquals(context.getString(R.string.core_error_capability_unavailable), capErr)
        assertFalse(capErr.contains("ObjectMedia"))

        val unknownErr = CapabilityResourceResult.Error(
            "Unexpected LLSD map key: parcel_prim_capacity",
        ).toUserFacingError(context)
        assertEquals(context.getString(R.string.core_error_generic), unknownErr)
        assertFalse(unknownErr.contains("parcel_prim_capacity"))
    }

    @Test
    fun allAppearanceSyncStatesFormatLocalizedWithoutMissingPlaceholders() {
        val states = listOf(
            AppearanceSyncState.Uploading(AppearanceUploadStage.UploadingShape),
            AppearanceSyncState.Uploading(AppearanceUploadStage.SavingNewShape),
            AppearanceSyncState.Uploading(AppearanceUploadStage.UploadingWearable(WearableType.SKIN)),
            AppearanceSyncState.Uploading(AppearanceUploadStage.SavingNewWearable(WearableType.SHIRT)),
            AppearanceSyncState.Baking(AppearanceBakeStage.REQUESTING_GRID_BAKE),
            AppearanceSyncState.Baking(AppearanceBakeStage.SYNCING_BODY_SHAPE),
            AppearanceSyncState.Baking(AppearanceBakeStage.BAKING_APPEARANCE),
            AppearanceSyncState.Succeeded(AppearanceSyncSuccessReason.SyncedToGrid),
            AppearanceSyncState.Succeeded(AppearanceSyncSuccessReason.BakedOnGrid),
            AppearanceSyncState.Succeeded(AppearanceSyncSuccessReason.SyncedBodyShape),
            AppearanceSyncState.Succeeded(AppearanceSyncSuccessReason.SavedAndSyncedShape),
            AppearanceSyncState.Succeeded(AppearanceSyncSuccessReason.SavedNewShapeBaked("Athletic")),
            AppearanceSyncState.Succeeded(AppearanceSyncSuccessReason.SavedNewShapeSynced("Athletic")),
            AppearanceSyncState.Succeeded(AppearanceSyncSuccessReason.SavedBodyShape("Athletic")),
            AppearanceSyncState.Succeeded(AppearanceSyncSuccessReason.SavedAndEquippedNewShape("Athletic")),
            AppearanceSyncState.Succeeded(AppearanceSyncSuccessReason.SavedWearable(WearableType.TATTOO, "Tribal")),
            AppearanceSyncState.Succeeded(AppearanceSyncSuccessReason.SavedWearableCopyBaked("Tribal Copy")),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.NotConnected),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.RlvaShapeRestricted),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.WornShapeMetadataUnavailable),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.WornShapeNoModify),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.ShapeUploadedBakeFailed, persisted = true),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.WearableUploadedBakeFailed, persisted = true),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.GridBakeHttpError(503)),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.GridBakeRequestFailed(null)),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.GridBakeRequestFailed("timeout")),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.LegacyBakeFailed(null)),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.LegacyBakeFailed("no cap")),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.ShapeSyncFailed(null)),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.ShapeSyncFailed("rejected")),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.SaveShapeFailed(isNewShape = false, detail = null)),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.SaveShapeFailed(isNewShape = false, detail = "403")),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.SaveShapeFailed(isNewShape = true, detail = null)),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.SaveShapeFailed(isNewShape = true, detail = "quota")),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.SaveWearableFailed(isCopy = false, detail = null)),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.SaveWearableFailed(isCopy = false, detail = "403")),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.SaveWearableFailed(isCopy = true, detail = null)),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.SaveWearableFailed(isCopy = true, detail = "403")),
        )

        assertEquals("", AppearanceSyncState.Idle.formatLocalized(context))
        for (state in states) {
            val rendered = state.formatLocalized(context)
            assertTrue("Expected non-blank text for $state", rendered.isNotBlank())
            assertFalse("Unformatted placeholder in $state -> $rendered", rendered.contains("%1$"))
        }

        val httpRendered = AppearanceSyncState.Failed(AppearanceSyncFailureReason.GridBakeHttpError(503))
            .formatLocalized(context)
        assertTrue(httpRendered.contains("503"))

        val deContext = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.GERMAN) },
        )
        assertNotEquals(
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.NotConnected).formatLocalized(context),
            AppearanceSyncState.Failed(AppearanceSyncFailureReason.NotConnected).formatLocalized(deContext),
        )
    }

    @Test
    fun avatarHealthOutcomesFormatLocalizedPluralsAcrossLocales() {
        val outcomes = listOf(
            AvatarHealthOutcome.Offline,
            AvatarHealthOutcome.OfflineLocalSkeletonReset,
            AvatarHealthOutcome.NoAnimationSelected,
            AvatarHealthOutcome.StoppedActiveAnimations(1),
            AvatarHealthOutcome.StoppedActiveAnimations(3),
            AvatarHealthOutcome.StoppedAnimationsAndRevokedObjects(1, 1),
            AvatarHealthOutcome.StoppedAnimationsAndRevokedObjects(2, 5),
            AvatarHealthOutcome.StoppedSingleAnimation,
            AvatarHealthOutcome.StoppedSingleAnimationAndRevokedSource(revokedSource = false),
            AvatarHealthOutcome.StoppedSingleAnimationAndRevokedSource(revokedSource = true),
            AvatarHealthOutcome.RefreshedAttachments(1),
            AvatarHealthOutcome.RefreshedAttachments(4),
            AvatarHealthOutcome.RequestedAppearanceUpdate,
            AvatarHealthOutcome.FullAvatarResetComplete,
        )

        for (outcome in outcomes) {
            val rendered = AvatarHealthActionResult(success = true, outcome = outcome).formatLocalized(context)
            assertTrue("Expected non-blank text for $outcome", rendered.isNotBlank())
            assertFalse("Unformatted placeholder in $outcome -> $rendered", rendered.contains("%1$"))
        }

        val oneAnim = AvatarHealthOutcome.StoppedActiveAnimations(1).formatLocalized(context)
        val manyAnims = AvatarHealthOutcome.StoppedActiveAnimations(3).formatLocalized(context)
        assertTrue(oneAnim.contains("1"))
        assertTrue(manyAnims.contains("3"))
        assertNotEquals(oneAnim, manyAnims)

        val composed = AvatarHealthOutcome.StoppedAnimationsAndRevokedObjects(1, 2).formatLocalized(context)
        assertTrue(composed.contains("1"))
        assertTrue(composed.contains("2"))

        for (locale in listOf(Locale.forLanguageTag("ar"), Locale.forLanguageTag("ru"))) {
            val locCtx = context.createConfigurationContext(
                Configuration(context.resources.configuration).apply { setLocale(locale) },
            )
            val locComposed = AvatarHealthOutcome.StoppedAnimationsAndRevokedObjects(2, 5).formatLocalized(locCtx)
            assertTrue("Expected non-blank localized plural in $locale", locComposed.isNotBlank())
            assertNotEquals(composed, locComposed)
        }
    }

    @Test
    fun contactLinkErrorsSaveOutfitFailedAndInvalidSaleFormatLocalized() {
        val deContext = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.GERMAN) },
        )

        for (err in LinkValidationError.entries) {
            val en = LinkResult.Error(err).formatLocalized(context)
            val de = LinkResult.Error(err).formatLocalized(deContext)
            assertTrue("Expected non-blank EN text for $err", en.isNotBlank())
            assertTrue("Expected non-blank DE text for $err", de.isNotBlank())
            assertNotEquals("Expected DE translation to differ from EN for $err", en, de)
        }

        val saveFailed = SaveOutfitResult.Failed(
            failureReason = SessionNoticeReason.SaveOutfitAllLinksFailed(
                outfitName = "Evening",
                linkCount = 4,
                detail = "HTTP 403",
            ),
            rolledBack = true,
        )
        val saveFailedEn = saveFailed.formatLocalized(context)
        val saveFailedDe = saveFailed.formatLocalized(deContext)
        assertTrue(saveFailedEn.contains("Evening"))
        assertTrue(saveFailedEn.contains("4"))
        assertNotEquals(saveFailedEn, saveFailedDe)
        assertEquals(saveFailedEn, saveFailed.toUiText().asString(context))

        val invalidSale = BuyObjectResult.InvalidSale(InvalidObjectSaleReason.NOT_VALIDLY_LISTED_FOR_SALE)
        val invalidSaleEn = invalidSale.formatLocalized(context)
        val invalidSaleDe = invalidSale.formatLocalized(deContext)
        assertTrue(invalidSaleEn.isNotBlank())
        assertNotEquals(invalidSaleEn, invalidSaleDe)
    }
}
