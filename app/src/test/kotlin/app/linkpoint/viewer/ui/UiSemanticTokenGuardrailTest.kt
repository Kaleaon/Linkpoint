package app.linkpoint.viewer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * CI source-scanning guardrail enforcing Linkpoint's one-design-truth contract across
 * `app/src/main/kotlin/app/linkpoint/viewer/ui/`:
 * - Screens must use `MaterialTheme.shapes` or `LayoutPack` shape helpers instead of
 *   unconditional `RoundedCornerShape(<literal>.dp)` literals (which break 0dp sharp
 *   layout packs such as Metro and Windows 95).
 * - UI files must use `MaterialTheme.colorScheme` and `LocalLinkpoint.current` semantic
 *   tokens (`overlayScrim`, `onOverlayScrim`, `specularHighlight`) instead of raw
 *   `Color.White` or `Color.Black` literals.
 */
class UiSemanticTokenGuardrailTest {

    private fun resolveUiDir(): File {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate viewer/ui directory from ${File(".").absolutePath}")
    }

    private fun resolveWidgetsDir(): File {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/widgets"),
            File("app/src/main/kotlin/app/linkpoint/viewer/widgets"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate viewer/widgets directory from ${File(".").absolutePath}")
    }

    private fun listUiKotlinFiles(uiDir: File): List<Pair<String, File>> = uiDir.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .map { uiDir.toPath().relativize(it.toPath()).toString().replace('\\', '/') to it }
        .sortedBy { it.first }
        .toList()

    /**
     * Low-level procedural artwork/logo shaders that legitimately define specular gradient cores.
     */
    private val rawBlackWhiteExemptFiles = setOf(
        "crystal/CrystalLoader.kt",
        "crystal/LinkpointCrystal.kt",
        "crystal/TeleportCrystalHero.kt",
        "logo/LinkpointLogo.kt",
    )

    /**
     * Pack-branched shell and chrome files whose `RoundedCornerShape(<literal>.dp)` usages
     * live inside explicit per-`NavChrome` shell or skin definitions.
     */
    private val packBranchedShapeExemptFiles = setOf(
        "SettingsThemeStyle.kt",
        "components/SkinNativeControls.kt",
        "components/ThemedBottomSheet.kt",
        "components/ThemedToolChrome.kt",
    )

    /**
     * All UI files have been migrated to [ThemedDialog] and [ThemedBottomSheet]; no legacy
     * unshaped raw modal exemptions remain.
     */
    private val legacyUnshapedModalExemptFiles = emptySet<String>()

    private val rawBlackWhiteRegex = Regex("""\bColor\.(White|Black)\b""")
    private val rawHexColorRegex = Regex("""\bColor\s*\(\s*0[xX][0-9A-Fa-f_]+[lL]?\s*\)""")
    private val inlineColorExemptionRegex = Regex("""//\s*guardrail-allow-hardcoded-color:\s*\S+""")
    private val semanticContainerCopyAlphaRegex = Regex(
        """\b(?:primary|secondary|tertiary|error)Container\.copy\s*\([^)]*?\balpha\s*=\s*([0-9]+(?:\.[0-9]+)?)f?\b[^)]*\)""",
    )
    private val inlineContainerAlphaExemptionRegex = Regex("""//\s*guardrail-allow-container-alpha:\s*\S+""")
    private val selfTintedSemanticFillRegex = Regex(
        """\b(?:lp\.(?:ok|warn)|cs\.error)\.copy\s*\([^)]*?\balpha\s*=\s*([0-9]+(?:\.[0-9]+)?)f?\b[^)]*\)""",
    )
    private val inlineSelfTintedFillExemptionRegex = Regex("""//\s*guardrail-allow-self-tinted-fill:\s*\S+""")
    private val borderAssignmentLineRegex = Regex("""\b(?:val|var)\s+[A-Za-z0-9_]*[Bb]order[A-Za-z0-9_]*\s*=|\bborder\s*=""")
    private val iconTintAssignmentLineRegex = Regex("""\btint\s*=""")
    private val selfTintedSemanticFillHelperExemptFiles = setOf(
        "components/AccessibleControls.kt",
    )

    /**
     * Ratcheted legacy allowlist of UI files that still contain raw `.copy(alpha = ...)` fills on
     * `lp.ok`, `lp.warn`, or `cs.error` (or 2D canvas parcel fills). Remove entries as files are
     * migrated to `AccessibleControlsDefaults.resolveStatusBadgeColors` /
     * `resolveTintedSurfaceColors`; do not add new files here.
     */
    private val legacySelfTintedSemanticFillExemptFiles = setOf(
        "AssetUploadPreviewCards.kt",
        "ChatScreen.kt",
        "ConnectedSessionActions.kt",
        "CustomThemeStudioSection.kt",
        "MeshUploadDialog.kt",
        "ParcelAdminScreen.kt",
        "WorldMinimapOverlay.kt",
    )
    private val borderLineRegex = Regex("""\bBorderStroke\s*\(|\.border\s*\(""")
    private val literalDpRegex = Regex("""\b\d+(\.\d+)?\.dp\b""")
    private val themedButtonCallRegex = Regex("""\bThemedButton\s*\(""")
    private val cornerLargeClampRegex = Regex("""\bcornerLarge\.coerceAtLeast\b""")
    private val roundedCornerPercentNamedParamRegex = Regex(
        """\b(?:percent|topStartPercent|topEndPercent|bottomStartPercent|bottomEndPercent)\s*=""",
    )
    private val roundedCornerIntPercentArgRegex = Regex(
        """^(?:[A-Za-z_][A-Za-z0-9_]*\s*=\s*)?\d+$""",
    )
    private val modalCallRegex = Regex("""\b(ModalBottomSheet|AlertDialog)\s*\(""")
    private val topLevelShapeArgRegex = Regex("""\bshape\s*=""")
    private val rawDialogCallRegex = Regex("""(?<![A-Za-z0-9_])Dialog\s*\(""")
    private val rawDropdownMenuCallRegex = Regex("""(?<![A-Za-z0-9_])(?:Exposed)?DropdownMenu\s*\(""")
    private val rawMaterial3ControlCallRegex = Regex(
        """(?<![A-Za-z0-9_.])(""" +
            listOf(
                "Button",
                "ElevatedButton",
                "FilledTonalButton",
                "OutlinedButton",
                "TextButton",
                "IconButton",
                "FilledIconButton",
                "FilledTonalIconButton",
                "OutlinedIconButton",
                "IconToggleButton",
                "FilledIconToggleButton",
                "FilledTonalIconToggleButton",
                "OutlinedIconToggleButton",
                "FloatingActionButton",
                "SmallFloatingActionButton",
                "LargeFloatingActionButton",
                "ExtendedFloatingActionButton",
                "Card",
                "ElevatedCard",
                "OutlinedCard",
                "AssistChip",
                "ElevatedAssistChip",
                "FilterChip",
                "ElevatedFilterChip",
                "InputChip",
                "SuggestionChip",
                "ElevatedSuggestionChip",
                "Checkbox",
                "TriStateCheckbox",
                "RadioButton",
                "Switch",
                "Slider",
                "RangeSlider",
                "TextField",
                "OutlinedTextField",
                "DropdownMenu",
                "ExposedDropdownMenu",
                "DropdownMenuItem",
                "Tab",
                "LeadingIconTab",
                "TabRow",
                "PrimaryTabRow",
                "SecondaryTabRow",
                "ScrollableTabRow",
                "PrimaryScrollableTabRow",
                "SecondaryScrollableTabRow",
                "ModalBottomSheet",
                "AlertDialog",
                "SnackbarHost",
                "CircularProgressIndicator",
                "LinearProgressIndicator",
                "SegmentedButton",
                "SingleChoiceSegmentedButtonRow",
                "MultiChoiceSegmentedButtonRow",
                "Badge",
                "BadgedBox",
                "ListItem",
            ).joinToString("|") +
            """)\s*[({]""",
    )
    private val circleShapeRegex = Regex("""\bCircleShape\b""")
    private val circleShapeGuardedControlRegex = Regex(
        """(?<![A-Za-z0-9_])(ThemedButton|ThemedClickableSurface|ThemedEntityIconButton|Surface|Box)\s*\(""",
    )
    private val roundedCornerShapeCallRegex = Regex("""\bRoundedCornerShape\s*\(""")
    private val smallShapeOverrideRegex = Regex("""\bshape\s*=\s*MaterialTheme\.shapes\.small\b""")
    private val rawSafeAreaInsetRegex = Regex(
        """\.(?:navigationBarsPadding|statusBarsPadding|systemBarsPadding)\s*\(""",
    )
    private val redundantSheetInsetRegex = Regex("""\.(navigationBarsPadding|imePadding)\s*\(""")
    private val themedBottomSheetCallRegex = Regex("""\bThemedBottomSheet\s*\(""")
    private val rawSnackbarHostCallRegex = Regex("""(?<![A-Za-z0-9_])SnackbarHost\s*\(""")
    private val rawSurfaceCallRegex = Regex("""(?<![A-Za-z0-9_.])Surface\s*\(""")
    private val rawBorderStrokeCallRegex = Regex("""(?<![A-Za-z0-9_.])BorderStroke\s*\(""")
    private val rawDividerCallRegex = Regex("""(?<![A-Za-z0-9_.])(?:HorizontalDivider|VerticalDivider)\s*\(""")
    private val declarationLineRegex = Regex(
        """^(?:(?:private|internal|public|protected|override|inline|data|sealed|abstract|open)\s+)*(?:fun|class)\b""",
    )
    private val arrangementSpacedByRegex = Regex("""\bArrangement\.spacedBy\s*\(""")
    private val densityTokenRefRegex = Regex("""\b(?:densityTokens|listSpacing|spacingUnit)\b|layout\.look\.gap""")
    private val zeroContentPaddingRegex = Regex("""\bcontentPadding\s*=\s*PaddingValues\s*\(\s*0\.dp\s*\)""")
    private val inlineZeroPaddingExemptionRegex = Regex("""//\s*guardrail-allow-zero-padding:\s*\S+""")

    /**
     * Ratcheted legacy allowlist of UI files calling `Arrangement.spacedBy(` that have not yet
     * been migrated to `LocalLinkpointLook.current.densityTokens` (or `listSpacing` / `spacingUnit` /
     * `layout.look.gap`). Remove entries as files are migrated; new spaced UI files must adopt
     * density tokens from day one.
     */
    private val legacyNonDensitySpacedFiles = setOf(
        "AdaptiveNonWorldSplitHost.kt",
        "AdaptiveSplitCockpit.kt",
        "AddCustomGridDialog.kt",
        "AreaSearchPanel.kt",
        "AssetBlacklistScreen.kt",
        "AssetUploadPreviewCards.kt",
        "AvatarHealthSheet.kt",
        "BackupRestoreResetSection.kt",
        "BlockedListScreen.kt",
        "BodyShapeStudio.kt",
        "BomLayerCards.kt",
        "BomLayerManagerTab.kt",
        "BugReportUi.kt",
        "BuyLandModal.kt",
        "CacheSettingsSection.kt",
        "ChatRichContent.kt",
        "ChatTranslationComponents.kt",
        "ChatTranslationSettingsSection.kt",
        "CockpitDragAndDrop.kt",
        "ConnectedSessionActions.kt",
        "ContactSetsUi.kt",
        "ContactsScreen.kt",
        "ControllerMappingDiagram.kt",
        "ControlsSettingsScreen.kt",
        "CustomThemeStudioSection.kt",
        "DeveloperSettingsScreen.kt",
        "EepEditorDialog.kt",
        "ErrorRecoveryComponents.kt",
        "EstateAdminTabs.kt",
        "EstateToolsSection.kt",
        "EventReminderDialog.kt",
        "ExperiencesScreen.kt",
        "GestureEditorDialog.kt",
        "GraphicsSettingsSection.kt",
        "GridSearchScreen.kt",
        "GridSplashPanel.kt",
        "GroupLandAndMoneyTab.kt",
        "GroupListSortFilter.kt",
        "HelpAndGridStatusScreen.kt",
        "HudOverlayLayoutControls.kt",
        "InboundShareDestinationSheet.kt",
        "InventoryAssetPickerSheet.kt",
        "InventoryDialogs.kt",
        "InventoryMediaPreviewSheet.kt",
        "InventorySharePickerSheet.kt",
        "InventoryShoppingToolsUi.kt",
        "LanguagePicker.kt",
        "LindenPaymentModal.kt",
        "LindenSpendGuardrailUi.kt",
        "LslScriptEditorDialog.kt",
        "McpHudOverlays.kt",
        "MeshUploadDialog.kt",
        "MyEnvironmentsPickerSheet.kt",
        "NotecardReaderSheet.kt",
        "NotificationsAndConnectionSettingsSection.kt",
        "ObjectBuySheet.kt",
        "OutfitBomDialogs.kt",
        "OutfitFolderActionBar.kt",
        "OutfitLookbookSheet.kt",
        "PlanetScreen.kt",
        "PoserDrawer.kt",
        "PostDisconnectChatSheet.kt",
        "PresenceAndLogsUi.kt",
        "PrivacyShieldBanner.kt",
        "ProfileExtrasDialog.kt",
        "ProfileInventoryTexturePicker.kt",
        "ProfileScreen.kt",
        "ProfileSocialSheets.kt",
        "QuickPrefsDrawer.kt",
        "QuickRoutinesSection.kt",
        "ReportAbuseDialog.kt",
        "ResourceInfoComponents.kt",
        "SavedOutfitContentsList.kt",
        "ScriptDialogInteractionContent.kt",
        "SellLandModal.kt",
        "SharedMediaSheet.kt",
        "SocialAndRlvaUi.kt",
        "SoundScreen.kt",
        "SystemDialogSheetHost.kt",
        "WardrobeLayerPickerSheet.kt",
        "WorldActionSheet.kt",
        "WorldAoDrawer.kt",
        "WorldChatBar.kt",
        "WorldMapLandmarksPanel.kt",
        "WorldMapLegendSheet.kt",
        "WorldMapSimInfoCard.kt",
        "WorldMinimapOverlay.kt",
        "WorldPerformanceOverlay.kt",
        "WorldRadialPieMenu.kt",
        "WornHudPanel.kt",
        "components/KeywordAlertBadge.kt",
        "components/LinkpointLoadingState.kt",
        "components/LiquidGlassShaders.kt",
        "components/SkinNativeControls.kt",
        "components/TeleportHistoryDropdown.kt",
        "components/ThemedCommerceConfirmationDialog.kt",
        "components/UndoSnackbar.kt",
        "crystal/TeleportModalSheet.kt",
        "logo/LinkpointLogo.kt",
        "qr/QrPairingSheet.kt",
    )

    /**
     * Ratcheted per-file ceiling for unexempted `contentPadding = PaddingValues(0.dp)` overrides.
     * Prefer default density-scaled `ThemedCard` / `ResponsiveScreenContainer` padding, or add an
     * inline `// guardrail-allow-zero-padding: <reason>` comment for legitimate edge-to-edge/nested
     * padding layouts. Lower or remove entries as files are cleaned up.
     */
    private val legacyZeroContentPaddingAllowlist = mapOf(
        "AssetBlacklistScreen.kt" to 1,
        "BackupRestoreResetSection.kt" to 1,
        "BlockedListScreen.kt" to 1,
        "ChatRichContent.kt" to 2,
        "ChatTranslationSettingsSection.kt" to 2,
        "ContactSetsUi.kt" to 2,
        "ContactsScreen.kt" to 1,
        "ExperiencesScreen.kt" to 2,
        "GridSplashPanel.kt" to 1,
        "InfoScreens.kt" to 1,
        "LoginScreen.kt" to 2,
        "OutfitLookbookSheet.kt" to 1,
        "OutfitsAppearanceScreen.kt" to 2,
        "ParcelAdminScreen.kt" to 2,
        "ProfileScreen.kt" to 2,
        "Root.kt" to 1,
        "SettingsScreen.kt" to 1,
        "WorldAoDrawer.kt" to 1,
        "WornHudPanel.kt" to 2,
    )

    private val rawSnackbarHostExemptFiles = setOf(
        "components/UndoSnackbar.kt",
    )

    /**
     * Shared core chrome wrapper files that legitimately wrap raw Material 3 `Surface` and
     * `BorderStroke` primitives and are therefore exempt from screen-level ratchets.
     */
    private val coreChromeWrapperFiles = setOf(
        "components/ThemedControls.kt",
        "components/SkinNativeControls.kt",
        "components/ThemedBottomSheet.kt",
        "components/UndoSnackbar.kt",
        "components/ThemedDialog.kt",
    )

    /**
     * Core chrome wrapper files permitted to call raw Material 3 `HorizontalDivider` /
     * `VerticalDivider` outside [legacyRawDividerAllowlist].
     */
    private val coreDividerWrapperFiles = setOf(
        "components/ThemedControls.kt",
        "components/ThemedToolChrome.kt",
    )

    /**
     * Ratcheted legacy allowlist of UI files outside [coreDividerWrapperFiles] that still call raw
     * Material `HorizontalDivider(` or `VerticalDivider(`, mapped to their exact observed
     * occurrence count. Migrate these incrementally to `ThemedHorizontalDivider` /
     * `ThemedVerticalDivider` and lower or remove entries as files are migrated.
     */
    private val legacyRawDividerAllowlist = mapOf(
        "AdaptiveNonWorldSplitHost.kt" to 6,
        "AdaptiveSplitCockpit.kt" to 1,
        "AnimationExplorerPanel.kt" to 3,
        "AppearancePicker.kt" to 2,
        "AssetBlacklistScreen.kt" to 2,
        "AssetUploadPreviewCards.kt" to 3,
        "AutoReplaceSettingsScreen.kt" to 1,
        "BackupRestoreResetSection.kt" to 3,
        "BlockedListScreen.kt" to 4,
        "BugReportUi.kt" to 4,
        "BuildStudioFeaturesTab.kt" to 1,
        "BuildStudioMediaSection.kt" to 6,
        "BuyLandModal.kt" to 1,
        "CacheSettingsSection.kt" to 6,
        "CalendarScreen.kt" to 1,
        "ChangeThumbnailSheet.kt" to 2,
        "ChatRichContent.kt" to 2,
        "ChatTranslationComponents.kt" to 2,
        "ChatTranslationSettingsSection.kt" to 1,
        "ContactSetsUi.kt" to 4,
        "ControllerMappingDiagram.kt" to 1,
        "ControlsSettingsScreen.kt" to 2,
        "CustomThemeStudioSection.kt" to 1,
        "DestinationScreens.kt" to 6,
        "EepEditorDialog.kt" to 6,
        "EstateAdminTabs.kt" to 1,
        "EstateToolsSection.kt" to 3,
        "ExperiencesScreen.kt" to 2,
        "GestureEditorDialog.kt" to 1,
        "GraphicsSettingsSection.kt" to 6,
        "GroupAdminPanels.kt" to 1,
        "InboundShareDestinationSheet.kt" to 1,
        "InventoryAssetPickerSheet.kt" to 1,
        "InventoryDialogs.kt" to 6,
        "InventoryLinkManagerSheet.kt" to 5,
        "InventoryMediaPreviewSheet.kt" to 3,
        "InventorySharePickerSheet.kt" to 1,
        "LanguagePicker.kt" to 1,
        "LindenPaymentModal.kt" to 2,
        "LslScriptEditorDialog.kt" to 4,
        "MapScreen.kt" to 4,
        "McpControlCenterScreen.kt" to 1,
        "MeshUploadDialog.kt" to 1,
        "MoreScreens.kt" to 3,
        "MyEnvironmentsPickerSheet.kt" to 1,
        "NotecardReaderSheet.kt" to 3,
        "NotificationsAndConnectionSettingsSection.kt" to 3,
        "ObjectBuySheet.kt" to 3,
        "OfflineCompanionHubScreen.kt" to 1,
        "OutfitFolderActionBar.kt" to 1,
        "OutfitsAppearanceScreen.kt" to 1,
        "ParcelAdminScreen.kt" to 2,
        "PlacesDrawer.kt" to 5,
        "PoserDrawer.kt" to 4,
        "PostDisconnectChatSheet.kt" to 1,
        "PresenceAndLogsUi.kt" to 6,
        "ProfileExtrasDialog.kt" to 2,
        "ProfileInventoryTexturePicker.kt" to 1,
        "ProfileScreen.kt" to 1,
        "ProfileSocialSheets.kt" to 2,
        "RecentPeopleScreen.kt" to 2,
        "ReportAbuseDialog.kt" to 1,
        "ResourceInfoComponents.kt" to 1,
        "RoutinesAndRulesScreen.kt" to 1,
        "SavedOutfitContentsList.kt" to 2,
        "ScriptDebugConsoleSheet.kt" to 6,
        "SellLandModal.kt" to 2,
        "SettingsScreen.kt" to 4,
        "SharedMediaSheet.kt" to 1,
        "SnapshotPreviewSheet.kt" to 1,
        "SocialAndRlvaUi.kt" to 2,
        "VoiceUi.kt" to 4,
        "WorldActionSheet.kt" to 2,
        "WorldAoDrawer.kt" to 1,
        "WorldChatBar.kt" to 1,
        "WorldLagMeterOverlay.kt" to 2,
        "WorldMapLandmarksPanel.kt" to 1,
        "WorldMapLegendSheet.kt" to 1,
        "WorldMapPhotoMemorySheet.kt" to 1,
        "WorldMapSimInfoCard.kt" to 1,
        "WorldMinimapOverlay.kt" to 4,
        "WorldPerformanceOverlay.kt" to 1,
        "WorldScreen.kt" to 2,
        "WorldTouchCockpit.kt" to 3,
        "WornHudPanel.kt" to 2,
        "components/TeleportHistoryDropdown.kt" to 1,
        "components/ThemedCommerceConfirmationDialog.kt" to 3,
        "components/TranscriptSearch.kt" to 1,
        "lens/VisualLensSheet.kt" to 1,
        "poser/PoserPublishDialog.kt" to 1,
    )

    /**
     * Ratcheted legacy allowlist of UI files outside [coreChromeWrapperFiles] that still call raw
     * `Surface(` (including inline shapes, indirect shape variables, and default-shape calls),
     * mapped to their exact observed occurrence count. Migrate these incrementally to
     * `ThemedSurface`, `ThemedCard`, or `ThemedInlineStatusBanner` and lower/remove entries as
     * files are migrated.
     */
    private val legacyRawSurfaceAllowlist = mapOf(
        "AdaptiveSplitCockpit.kt" to 2,
        "AddCustomGridDialog.kt" to 1,
        "AnimationExplorerPanel.kt" to 1,
        "AppearancePicker.kt" to 5,
        "AreaSearchPanel.kt" to 3,
        "AssetUploadPreviewCards.kt" to 12,
        "AvatarComplexityComponents.kt" to 2,
        "AvatarHealthSheet.kt" to 3,
        "BlockedListScreen.kt" to 2,
        "BodyShapeStudio.kt" to 4,
        "BomLayerCards.kt" to 6,
        "BomLayerManagerTab.kt" to 1,
        "BugReportUi.kt" to 8,
        "BuildStudioAlignTab.kt" to 5,
        "BuildStudioSheet.kt" to 18,
        "BuyLandModal.kt" to 3,
        "CacheSettingsSection.kt" to 4,
        "ChangeThumbnailSheet.kt" to 2,
        "ChatAutoReplaceUi.kt" to 1,
        "ChatRichContent.kt" to 1,
        "ChatScreen.kt" to 8,
        "ChatTranslationComponents.kt" to 1,
        "CockpitDragAndDrop.kt" to 1,
        "ConnectedSessionActions.kt" to 1,
        "ContactSetsUi.kt" to 2,
        "ControllerMappingDiagram.kt" to 4,
        "ControlsSettingsScreen.kt" to 1,
        "CustomThemeStudioSection.kt" to 3,
        "DesignPackShells.kt" to 1,
        "DeveloperSettingsScreen.kt" to 3,
        "ErrorRecoveryComponents.kt" to 3,
        "EstateAdminTabs.kt" to 6,
        "EstateTopObjectsSheet.kt" to 1,
        "GestureEditorDialog.kt" to 3,
        "GraphicsSettingsSection.kt" to 5,
        "GridSearchScreen.kt" to 2,
        "GridSplashPanel.kt" to 8,
        "GroupAdminPanels.kt" to 3,
        "GroupLandAndMoneyTab.kt" to 2,
        "HelpAndGridStatusScreen.kt" to 2,
        "HudOverlayLayoutControls.kt" to 2,
        "InboundShareDestinationSheet.kt" to 1,
        "InfoScreens.kt" to 11,
        "InventoryAssetPickerSheet.kt" to 3,
        "InventoryDialogs.kt" to 1,
        "InventoryMediaPreviewSheet.kt" to 4,
        "InventorySharePickerSheet.kt" to 3,
        "InventoryShoppingToolsUi.kt" to 3,
        "LindenPaymentModal.kt" to 4,
        "LindenSpendGuardrailUi.kt" to 1,
        "LoginScreen.kt" to 14,
        "LslScriptEditorDialog.kt" to 1,
        "MapScreen.kt" to 13,
        "McpHudOverlays.kt" to 1,
        "MeshUploadDialog.kt" to 3,
        "MoreScreens.kt" to 5,
        "MyEnvironmentsPickerSheet.kt" to 1,
        "NotecardReaderSheet.kt" to 2,
        "NotificationsAndConnectionSettingsSection.kt" to 4,
        "ObjectBuySheet.kt" to 4,
        "OfflineCompanionHubScreen.kt" to 1,
        "OfflineOutboxUi.kt" to 2,
        "OutfitBomDialogs.kt" to 3,
        "OutfitLookbookSheet.kt" to 1,
        "OutfitsAppearanceScreen.kt" to 11,
        "ParcelAdminScreen.kt" to 12,
        "PeopleScreens.kt" to 10,
        "PostDisconnectChatSheet.kt" to 3,
        "PresenceAndLogsUi.kt" to 4,
        "ProfileExtrasDialog.kt" to 5,
        "ProfileExtrasSupport.kt" to 1,
        "ProfileInventoryTexturePicker.kt" to 1,
        "ProfileSocialSheets.kt" to 1,
        "QuickRoutinesSection.kt" to 5,
        "RecentPeopleScreen.kt" to 2,
        "ReportAbuseDialog.kt" to 3,
        "ResourceInfoComponents.kt" to 2,
        "Root.kt" to 11,
        "RoutinesAndRulesScreen.kt" to 3,
        "SavedOutfitContentsList.kt" to 2,
        "ScriptDebugConsoleSheet.kt" to 1,
        "SellLandModal.kt" to 2,
        "SettingsThemeStyle.kt" to 1,
        "SharedMediaSheet.kt" to 2,
        "ShellChromePrimitives.kt" to 2,
        "SoundScreen.kt" to 1,
        "StylusHoverReticleOverlay.kt" to 1,
        "SystemDialogSheetHost.kt" to 4,
        "VoiceUi.kt" to 8,
        "WardrobeLayerPickerSheet.kt" to 4,
        "WorldActionSheet.kt" to 2,
        "WorldChatBar.kt" to 9,
        "WorldMapLandmarksPanel.kt" to 1,
        "WorldMapSimInfoCard.kt" to 2,
        "WorldMinimapOverlay.kt" to 1,
        "WorldScreen.kt" to 9,
        "WorldTouchCockpit.kt" to 3,
        "components/AccessibleControls.kt" to 5,
        "components/KeywordAlertBadge.kt" to 1,
        "components/ParcelAudioBar.kt" to 2,
        "components/SafeListItem.kt" to 1,
        "components/TeleportHistoryDropdown.kt" to 1,
        "components/ThemedSegmentedSubViewBar.kt" to 1,
        "components/ThemedToolChrome.kt" to 2,
        "components/TranscriptSearch.kt" to 1,
        "crystal/TeleportModalSheet.kt" to 2,
        "lens/VisualLensCropOverlay.kt" to 2,
        "lens/VisualLensSheet.kt" to 3,
    )

    /**
     * Ratcheted legacy allowlist of UI files outside [coreChromeWrapperFiles] that still construct
     * raw `BorderStroke(` instances, mapped to their exact observed occurrence count. Migrate
     * incrementally to `ThemedSurface` / `ThemedCard` / `LocalLinkpointLook.current` border tokens
     * and lower/remove entries as files are migrated.
     */
    private val legacyBorderStrokeAllowlist = mapOf(
        "AdaptiveSplitCockpit.kt" to 2,
        "AddCustomGridDialog.kt" to 2,
        "AnimationExplorerPanel.kt" to 1,
        "AppearancePicker.kt" to 15,
        "AreaSearchPanel.kt" to 2,
        "AssetUploadPreviewCards.kt" to 12,
        "AutoReplaceSettingsScreen.kt" to 4,
        "AvatarComplexityComponents.kt" to 2,
        "AvatarHealthSheet.kt" to 3,
        "BlockedListScreen.kt" to 2,
        "BodyShapeStudio.kt" to 4,
        "BomLayerCards.kt" to 4,
        "BomLayerManagerTab.kt" to 1,
        "BugReportUi.kt" to 8,
        "BuildStudioAlignTab.kt" to 5,
        "BuildStudioSheet.kt" to 13,
        "BuyLandModal.kt" to 3,
        "CacheSettingsSection.kt" to 3,
        "CameraTextureCaptureDialog.kt" to 1,
        "CanonicalPackShells.kt" to 10,
        "ChangeThumbnailSheet.kt" to 1,
        "ChatRichContent.kt" to 1,
        "ChatScreen.kt" to 5,
        "CockpitDragAndDrop.kt" to 1,
        "ConnectedSessionActions.kt" to 1,
        "ContactSetsUi.kt" to 3,
        "ControllerMappingDiagram.kt" to 3,
        "ControlsSettingsScreen.kt" to 1,
        "CustomThemeStudioSection.kt" to 3,
        "DesignPackShells.kt" to 4,
        "DestinationScreens.kt" to 1,
        "DeveloperSettingsScreen.kt" to 2,
        "ErrorRecoveryComponents.kt" to 2,
        "EstateAdminTabs.kt" to 6,
        "EstateTopObjectsSheet.kt" to 1,
        "GraphicsSettingsSection.kt" to 4,
        "GridSearchScreen.kt" to 1,
        "GridSplashPanel.kt" to 6,
        "GroupAdminPanels.kt" to 2,
        "GroupLandAndMoneyTab.kt" to 2,
        "HelpAndGridStatusScreen.kt" to 2,
        "HudOverlayLayoutControls.kt" to 1,
        "InboundShareDestinationSheet.kt" to 1,
        "InfoScreens.kt" to 8,
        "InventoryAssetPickerSheet.kt" to 3,
        "InventoryLinkManagerSheet.kt" to 11,
        "InventoryMediaPreviewSheet.kt" to 5,
        "InventorySharePickerSheet.kt" to 3,
        "InventoryShoppingToolsUi.kt" to 3,
        "LindenPaymentModal.kt" to 4,
        "LindenSpendGuardrailUi.kt" to 1,
        "LocalTexturePickerSheet.kt" to 1,
        "LoginScreen.kt" to 9,
        "LslScriptEditorDialog.kt" to 1,
        "MapScreen.kt" to 12,
        "McpControlCenterScreen.kt" to 2,
        "McpHudOverlays.kt" to 2,
        "MeshUploadDialog.kt" to 4,
        "MoreScreens.kt" to 3,
        "NotecardReaderSheet.kt" to 1,
        "NotificationCenterUi.kt" to 12,
        "NotificationsAndConnectionSettingsSection.kt" to 2,
        "ObjectBuySheet.kt" to 5,
        "OutfitBomDialogs.kt" to 3,
        "OutfitLookbookSheet.kt" to 1,
        "OutfitsAppearanceScreen.kt" to 13,
        "ParcelAdminScreen.kt" to 11,
        "PeopleScreens.kt" to 11,
        "PhototoolsDrawer.kt" to 6,
        "PlacesDrawer.kt" to 11,
        "PlanetScreen.kt" to 1,
        "PostDisconnectChatSheet.kt" to 3,
        "PresenceAndLogsUi.kt" to 3,
        "PrivacyShieldBanner.kt" to 2,
        "ProfileExtrasDialog.kt" to 5,
        "ProfileExtrasSupport.kt" to 1,
        "ProfileInventoryTexturePicker.kt" to 1,
        "ProfileScreen.kt" to 4,
        "ProfileSocialSheets.kt" to 1,
        "QuickRoutinesSection.kt" to 6,
        "RecentPeopleScreen.kt" to 2,
        "RegionRestartEvacuationUi.kt" to 2,
        "ReportAbuseDialog.kt" to 2,
        "ResourceInfoComponents.kt" to 2,
        "Root.kt" to 8,
        "RoutinesAndRulesScreen.kt" to 3,
        "ScriptDebugConsoleSheet.kt" to 1,
        "SellLandModal.kt" to 2,
        "SettingsThemeStyle.kt" to 1,
        "SharedMediaSheet.kt" to 2,
        "StylusHoverReticleOverlay.kt" to 1,
        "SystemDialogSheetHost.kt" to 5,
        "VoiceUi.kt" to 11,
        "WardrobeLayerPickerSheet.kt" to 2,
        "WorldActionSheet.kt" to 2,
        "WorldChatBar.kt" to 4,
        "WorldMapLandmarksPanel.kt" to 1,
        "WorldMapSimInfoCard.kt" to 1,
        "WorldMinimapOverlay.kt" to 2,
        "WorldRadialPieMenu.kt" to 2,
        "WorldScreen.kt" to 11,
        "WorldTouchCockpit.kt" to 3,
        "WornHudPanel.kt" to 1,
        "components/AccessibleControls.kt" to 8,
        "components/KeywordAlertBadge.kt" to 1,
        "components/LinkpointAsyncStateView.kt" to 2,
        "components/ParcelAudioBar.kt" to 2,
        "components/StatePrimitives.kt" to 1,
        "components/TeleportHistoryDropdown.kt" to 2,
        "components/ThemedCommerceConfirmationDialog.kt" to 1,
        "components/ThemedSegmentedSubViewBar.kt" to 1,
        "components/ThemedToolChrome.kt" to 8,
        "crystal/TeleportModalSheet.kt" to 2,
        "lens/VisualLensSheet.kt" to 3,
        "qr/QrPairingSheet.kt" to 6,
    )

    /**
     * Zero-growth legacy allowlist of UI files that still invoke raw `.navigationBarsPadding()`,
     * `.statusBarsPadding()`, or `.systemBarsPadding()` instead of `safeBottomBarPadding()` /
     * `safeTopBarPadding()`. All UI files have been migrated; no exemptions remain.
     */
    private val legacyRawSafeAreaInsetAllowlist = emptyMap<String, Int>()

    private val rawDialogExemptFiles = setOf(
        "components/ThemedDialog.kt",
        "components/AccessibleControls.kt",
    )

    private val rawDropdownMenuExemptFiles = setOf(
        "components/ThemedControls.kt",
    )

    /**
     * Shared UI wrapper files that legitimately delegate to raw Material 3 interactive,
     * container, modal, snackbar, or progress primitives.
     */
    private val rawMaterial3ControlExemptFiles = setOf(
        "components/ThemedControls.kt",
        "components/SkinNativeControls.kt",
        "components/ThemedBottomSheet.kt",
        "components/UndoSnackbar.kt",
    )

    /**
     * Legitimate circular non-control visual markers: map pins (`MapScreen.kt`) and circular
     * radar markers (`PeopleScreens.kt`).
     */
    private val circularClickableSurfaceAllowlist = setOf("MapScreen.kt")
    private val circularSurfaceAllowlist = setOf("MapScreen.kt", "PeopleScreens.kt")

    /**
     * Legitimate circular non-badge [Box] usages: small status/legend dots, color swatches,
     * skin-native radio/switch/slider thumbs, mouselook reticle, circular joystick/pie-menu
     * focus rings, audio waveform bar, and macOS Aqua traffic-light dots.
     */
    private val circularBoxAllowlist = setOf(
        "AssetUploadPreviewCards.kt",
        "BuildStudioAlignTab.kt",
        "BuildStudioSheet.kt",
        "CacheSettingsSection.kt",
        "ChatRichContent.kt",
        "ContactSetsUi.kt",
        "CustomThemeStudioSection.kt",
        "InventoryMediaPreviewSheet.kt",
        "LoginScreen.kt",
        "MoreScreens.kt",
        "ParcelAdminScreen.kt",
        "VirtualTouchJoystick.kt",
        "VoiceUi.kt",
        "WorldRadialPieMenu.kt",
        "WorldScreen.kt",
        "components/LiquidGlassShaders.kt",
        "components/RegionHealthBadge.kt",
        "components/SkinNativeControls.kt",
        "components/ThemedToolChrome.kt",
    )

    private val dockedSheetAndCanonicalShellFiles = listOf(
        "SystemDialogSheetHost.kt",
        "WorldScreen.kt",
        "CanonicalPackShells.kt",
    )

    private fun readSourceLines(file: File): List<String> = file.readLines()

    private fun extractFunctionLines(lines: List<String>, signaturePrefix: String): List<Pair<Int, String>> {
        val startIdx = lines.indexOfFirst { it.trimStart().startsWith(signaturePrefix) }
        if (startIdx < 0) return emptyList()
        val result = mutableListOf<Pair<Int, String>>()
        var braceDepth = 0
        var sawBodyStart = false
        for (i in startIdx until lines.size) {
            val line = lines[i]
            result += (i + 1) to line
            for (ch in line) {
                if (ch == '{') {
                    braceDepth++
                    sawBodyStart = true
                } else if (ch == '}') {
                    braceDepth--
                }
            }
            if (sawBodyStart && braceDepth == 0) break
        }
        return result
    }

    private fun extractTopLevelCallArgs(
        lines: List<String>,
        startLine: Int,
        startCol: Int,
        maxLines: Int = 60,
    ): String {
        val topLevel = StringBuilder()
        var parenDepth = 0
        var braceDepth = 0
        var started = false
        var lineIdx = startLine
        var col = startCol
        loop@ while (lineIdx < lines.size && lineIdx < startLine + maxLines) {
            val cur = lines[lineIdx]
            while (col < cur.length) {
                val ch = cur[col]
                when (ch) {
                    '(' -> {
                        parenDepth++
                        started = true
                    }

                    ')' -> {
                        parenDepth--
                        if (started && parenDepth == 0) break@loop
                    }

                    '{' -> braceDepth++

                    '}' -> if (braceDepth > 0) braceDepth--

                    else -> {
                        if (started && parenDepth == 1 && braceDepth == 0) {
                            topLevel.append(ch)
                        }
                    }
                }
                col++
            }
            if (started && parenDepth == 1 && braceDepth == 0) {
                topLevel.append(' ')
            }
            lineIdx++
            col = 0
        }
        return topLevel.toString()
    }

    private fun extractCallArgs(
        lines: List<String>,
        startLine: Int,
        startCol: Int,
        maxLines: Int = 60,
    ): String {
        val args = StringBuilder()
        var parenDepth = 0
        var braceDepth = 0
        var started = false
        var lineIdx = startLine
        var col = startCol
        loop@ while (lineIdx < lines.size && lineIdx < startLine + maxLines) {
            val cur = lines[lineIdx]
            while (col < cur.length) {
                val ch = cur[col]
                when (ch) {
                    '(' -> {
                        parenDepth++
                        started = true
                        if (parenDepth > 1 && braceDepth == 0) args.append(ch)
                    }

                    ')' -> {
                        parenDepth--
                        if (started && parenDepth == 0) break@loop
                        if (started && braceDepth == 0) args.append(ch)
                    }

                    '{' -> braceDepth++

                    '}' -> if (braceDepth > 0) braceDepth--

                    else -> {
                        if (started && parenDepth >= 1 && braceDepth == 0) {
                            args.append(ch)
                        }
                    }
                }
                col++
            }
            if (started && parenDepth >= 1 && braceDepth == 0) {
                args.append(' ')
            }
            lineIdx++
            col = 0
        }
        return args.toString()
    }

    private fun findHardcodedColorViolations(
        relPath: String,
        lines: List<String>,
        allowFileExemption: Boolean = true,
    ): List<String> {
        if (allowFileExemption && relPath in rawBlackWhiteExemptFiles) return emptyList()
        val violations = mutableListOf<String>()
        lines.forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
            if (inlineColorExemptionRegex.find(line) != null) return@forEachIndexed
            if (rawBlackWhiteRegex.find(line) != null || rawHexColorRegex.find(line) != null) {
                violations += "$relPath:${idx + 1}: $trimmed"
            }
        }
        return violations
    }

    @Test
    fun noUiScreenIntroducesRawColorWhiteOrColorBlackLiterals() {
        val uiDir = resolveUiDir()
        val widgetsDir = resolveWidgetsDir()
        val violations = mutableListOf<String>()
        val matchedExemptFiles = mutableSetOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            val lines = readSourceLines(file)
            if (relPath in rawBlackWhiteExemptFiles) {
                if (findHardcodedColorViolations(relPath, lines, allowFileExemption = false).isNotEmpty()) {
                    matchedExemptFiles += relPath
                }
            } else {
                violations += findHardcodedColorViolations(relPath, lines, allowFileExemption = false)
            }
        }
        for (relPath in rawBlackWhiteExemptFiles) {
            if (relPath !in matchedExemptFiles) {
                violations += "$relPath: stale rawBlackWhiteExemptFiles entry (0 remaining raw color literals; remove exemption)"
            }
        }
        for ((relPath, file) in listUiKotlinFiles(widgetsDir)) {
            violations += findHardcodedColorViolations(
                relPath = "widgets/$relPath",
                lines = readSourceLines(file),
                allowFileExemption = false,
            )
        }

        assertTrue(
            "Found forbidden raw Color.White / Color.Black / Color(0x...) literals under viewer/ui/ or viewer/widgets/ " +
                "(use MaterialTheme.colorScheme, LocalLinkpoint.current, or day/night ColorProvider tokens instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun hardcodedColorGuardrailRejectsUnexemptedLiteralsAndAllowsDocumentedLineExemption() {
        val sampleLines = listOf(
            "val a = Color.White",
            "val b = Color.Black.copy(alpha = 0.5f)",
            "val c = Color(0xFF123456)",
            "val d = Color(0xFFFFFFFF) // guardrail-allow-hardcoded-color:",
            "val e = Color(0xFFFFFFFF) // guardrail-allow-hardcoded-color: ISO/IEC 18004 QR quiet zone",
            "// Color(0xFF000000) in comment",
        )
        val violations = findHardcodedColorViolations("SampleScreen.kt", sampleLines, allowFileExemption = false)
        assertTrue(
            "Expected exactly 4 unexempted violations (lines 1-4), got: $violations",
            violations.size == 4,
        )
    }

    @Test
    fun noUiScreenIntroducesUnconditionalRoundedCornerShapeDpLiterals() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()
        val matchedExemptFiles = mutableSetOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            val isExempt = relPath in packBranchedShapeExemptFiles
            val lines = readSourceLines(file)
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                val startCol = roundedCornerShapeCallRegex.find(line)?.range?.first ?: return@forEachIndexed

                // Collect the full argument list across lines up to the matching closing paren.
                val snippet = StringBuilder()
                var depth = 0
                var started = false
                var lineIdx = idx
                var col = startCol
                loop@ while (lineIdx < lines.size && lineIdx < idx + 12) {
                    val cur = lines[lineIdx]
                    while (col < cur.length) {
                        val ch = cur[col]
                        if (ch == '(') {
                            depth++
                            started = true
                        } else if (ch == ')') {
                            depth--
                            snippet.append(ch)
                            if (started && depth == 0) break@loop
                            col++
                            continue
                        }
                        if (started) snippet.append(ch)
                        col++
                    }
                    snippet.append(' ')
                    lineIdx++
                    col = 0
                }

                if (literalDpRegex.find(snippet) != null) {
                    if (isExempt) {
                        matchedExemptFiles += relPath
                    } else {
                        violations += "$relPath:${idx + 1}: $trimmed"
                    }
                }
            }
        }

        for (relPath in packBranchedShapeExemptFiles) {
            if (relPath !in matchedExemptFiles) {
                violations += "$relPath: stale packBranchedShapeExemptFiles entry " +
                    "(0 remaining RoundedCornerShape(<literal>.dp) calls; remove exemption)"
            }
        }

        assertTrue(
            "Found forbidden unconditional RoundedCornerShape(<literal>.dp) literals under viewer/ui/ " +
                "(use MaterialTheme.shapes or LocalLinkpointLayout.current shape helpers instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noThemedButtonOverridesLookButtonShapeWithMaterialSmall() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            val lines = readSourceLines(file)
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                val match = themedButtonCallRegex.find(line) ?: return@forEachIndexed
                val topLevelArgs = extractTopLevelCallArgs(lines, idx, match.range.first)
                if (smallShapeOverrideRegex.find(topLevelArgs) != null) {
                    violations += "$relPath:${idx + 1}: $trimmed"
                }
            }
        }

        assertTrue(
            "Found ThemedButton calls overriding look.buttonShape with MaterialTheme.shapes.small " +
                "(omit shape so ThemedButton uses LocalLinkpointLook.current.buttonShape):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    private fun findRoundedCornerPercentViolations(
        relPath: String,
        lines: List<String>,
        allowFileExemption: Boolean = true,
    ): List<String> {
        if (allowFileExemption && relPath in packBranchedShapeExemptFiles) return emptyList()
        val violations = mutableListOf<String>()
        lines.forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
            var match = roundedCornerShapeCallRegex.find(line)
            while (match != null) {
                val topLevelArgs = extractTopLevelCallArgs(lines, idx, match.range.first, maxLines = 12)
                val hasNamedPercent = roundedCornerPercentNamedParamRegex.find(topLevelArgs) != null
                val hasIntPercentArg = topLevelArgs.split(',').any { rawArg ->
                    val arg = rawArg.trim()
                    arg.isNotEmpty() && roundedCornerIntPercentArgRegex.find(arg) != null
                }
                if (hasNamedPercent || hasIntPercentArg) {
                    violations += "$relPath:${idx + 1} (RoundedCornerShape percent): $trimmed"
                    break
                }
                match = match.next()
            }
        }
        return violations
    }

    private fun findAdHocCircleShapeViolations(
        relPath: String,
        lines: List<String>,
        allowFileAllowlist: Boolean = true,
        matchedAllowlistHits: MutableSet<Pair<String, String>>? = null,
    ): List<String> {
        val violations = mutableListOf<String>()
        lines.forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
            var match = circleShapeGuardedControlRegex.find(line)
            while (match != null) {
                val controlName = match.groupValues[1]
                val callArgs = extractCallArgs(lines, idx, match.range.first)
                if (circleShapeRegex.find(callArgs) != null) {
                    val isAllowed = allowFileAllowlist && when (controlName) {
                        "ThemedClickableSurface" -> relPath in circularClickableSurfaceAllowlist
                        "Surface" -> relPath in circularSurfaceAllowlist
                        "Box" -> relPath in circularBoxAllowlist
                        else -> false
                    }
                    if (isAllowed) {
                        matchedAllowlistHits?.let { it += controlName to relPath }
                    } else {
                        violations += "$relPath:${idx + 1} ($controlName CircleShape): $trimmed"
                    }
                }
                match = match.next()
            }
        }
        return violations
    }

    private fun findRawMaterial3ControlViolations(
        relPath: String,
        lines: List<String>,
        allowFileExemption: Boolean = true,
    ): List<String> {
        if (allowFileExemption && relPath in rawMaterial3ControlExemptFiles) return emptyList()
        val violations = mutableListOf<String>()
        lines.forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
            if (declarationLineRegex.find(trimmed) != null) return@forEachIndexed
            var match = rawMaterial3ControlCallRegex.find(line)
            while (match != null) {
                violations += "$relPath:${idx + 1} (raw ${match.groupValues[1]}): $trimmed"
                match = match.next()
            }
        }
        return violations
    }

    @Test
    fun noUiFileClampsCornerLargeOrUsesRoundedCornerShape50() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            val lines = readSourceLines(file)
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (cornerLargeClampRegex.find(line) != null) {
                    violations += "$relPath:${idx + 1} (cornerLarge clamp): $trimmed"
                }
            }
            violations += findRoundedCornerPercentViolations(relPath, lines, allowFileExemption = true)
        }

        assertTrue(
            "Found forbidden cornerLarge.coerceAtLeast clamps or RoundedCornerShape percent literals/params " +
                "(use layout.cornerLarge directly and LocalLinkpointLook.current.badgeShape instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noAuditedModalBottomSheetOrAlertDialogOmitsShape() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            if (relPath in legacyUnshapedModalExemptFiles) continue
            val lines = readSourceLines(file)
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                val match = modalCallRegex.find(line) ?: return@forEachIndexed
                val topLevelArgs = extractTopLevelCallArgs(lines, idx, match.range.first)
                if (topLevelShapeArgRegex.find(topLevelArgs) == null) {
                    violations += "$relPath:${idx + 1} (${match.groupValues[1]}): $trimmed"
                }
            }
        }

        assertTrue(
            "Found ModalBottomSheet or AlertDialog calls omitting an explicit shape argument " +
                "(pass RoundedCornerShape(topStart = layout.cornerLarge, topEnd = layout.cornerLarge) " +
                "or LocalLinkpointLook.current.panelShape):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noUiScreenCallsRawDialogOutsideSharedPrimitives() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()
        val matchedExemptFiles = mutableSetOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            val isExempt = relPath in rawDialogExemptFiles
            readSourceLines(file).forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (rawDialogCallRegex.find(line) != null) {
                    if (isExempt) {
                        matchedExemptFiles += relPath
                    } else {
                        violations += "$relPath:${idx + 1}: $trimmed"
                    }
                }
            }
        }

        for (relPath in rawDialogExemptFiles) {
            if (relPath !in matchedExemptFiles) {
                violations += "$relPath: stale rawDialogExemptFiles entry (0 remaining raw Dialog( calls; remove exemption)"
            }
        }

        assertTrue(
            "Found forbidden raw Dialog( calls under viewer/ui/ outside ThemedDialog.kt and " +
                "AccessibleControls.kt (use ThemedDialog or AccessibleModalOverlayHost instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noSharedBadgeOrAudioMuteControlUsesCircleShape() {
        val uiDir = resolveUiDir()
        val controlsFile = File(uiDir, "components/AccessibleControls.kt")
        val lines = readSourceLines(controlsFile)
        val violations = mutableListOf<String>()

        for (fnName in listOf("fun MasterAudioMuteButton(", "fun ThemedStatusBadge(")) {
            val fnLines = extractFunctionLines(lines, fnName)
            assertTrue("Expected to locate $fnName in AccessibleControls.kt", fnLines.isNotEmpty())
            for ((lineNo, line) in fnLines) {
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) continue
                if (circleShapeRegex.find(line) != null) {
                    violations += "components/AccessibleControls.kt:$lineNo ($fnName): $trimmed"
                }
            }
        }

        assertTrue(
            "Found forbidden CircleShape inside MasterAudioMuteButton or ThemedStatusBadge " +
                "(use LocalLinkpointLook.current.buttonShape / badgeShape instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noIconButtonWrapperUsesCircleShape() {
        val uiDir = resolveUiDir()
        val controlsFile = File(uiDir, "components/ThemedControls.kt")
        val lines = readSourceLines(controlsFile)
        val violations = mutableListOf<String>()

        for (fnName in listOf("fun ThemedIconButton(", "fun ThemedFilledTonalIconButton(")) {
            val fnLines = extractFunctionLines(lines, fnName)
            assertTrue("Expected to locate $fnName in ThemedControls.kt", fnLines.isNotEmpty())
            for ((lineNo, line) in fnLines) {
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) continue
                if (circleShapeRegex.find(line) != null) {
                    violations += "components/ThemedControls.kt:$lineNo ($fnName): $trimmed"
                }
            }
        }

        assertTrue(
            "Found forbidden CircleShape inside ThemedIconButton or ThemedFilledTonalIconButton " +
                "(use LocalLinkpointLook.current.buttonShape instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noThemedControlOrSurfaceUsesAdHocCircleShape() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()
        val matchedAllowlistHits = mutableSetOf<Pair<String, String>>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            violations += findAdHocCircleShapeViolations(
                relPath = relPath,
                lines = readSourceLines(file),
                matchedAllowlistHits = matchedAllowlistHits,
            )
        }

        for (relPath in circularClickableSurfaceAllowlist) {
            if (("ThemedClickableSurface" to relPath) !in matchedAllowlistHits) {
                violations += "$relPath: stale circularClickableSurfaceAllowlist entry " +
                    "(0 remaining ThemedClickableSurface CircleShape hits; remove from allowlist)"
            }
        }
        for (relPath in circularSurfaceAllowlist) {
            if (("Surface" to relPath) !in matchedAllowlistHits) {
                violations += "$relPath: stale circularSurfaceAllowlist entry " +
                    "(0 remaining Surface CircleShape hits; remove from allowlist)"
            }
        }
        for (relPath in circularBoxAllowlist) {
            if (("Box" to relPath) !in matchedAllowlistHits) {
                violations += "$relPath: stale circularBoxAllowlist entry " +
                    "(0 remaining Box CircleShape hits; remove from allowlist)"
            }
        }

        assertTrue(
            "Found forbidden ad-hoc CircleShape arguments or modifiers on ThemedButton, " +
                "ThemedClickableSurface, ThemedEntityIconButton, Surface, or Box " +
                "(use LocalLinkpointLook.current.buttonShape or badgeShape instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noUiScreenCallsRawMaterial3ControlsOutsideWrappers() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()
        val matchedExemptFiles = mutableSetOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            val lines = readSourceLines(file)
            if (relPath in rawMaterial3ControlExemptFiles) {
                if (findRawMaterial3ControlViolations(relPath, lines, allowFileExemption = false).isNotEmpty()) {
                    matchedExemptFiles += relPath
                }
            } else {
                violations += findRawMaterial3ControlViolations(
                    relPath = relPath,
                    lines = lines,
                    allowFileExemption = false,
                )
            }
        }

        for (relPath in rawMaterial3ControlExemptFiles) {
            if (relPath !in matchedExemptFiles) {
                violations += "$relPath: stale rawMaterial3ControlExemptFiles entry " +
                    "(0 remaining raw Material 3 control calls; remove exemption)"
            }
        }

        assertTrue(
            "Found forbidden raw Material 3 control calls under viewer/ui/ outside shared wrapper files " +
                "(use Themed* controls, LinkpointSnackbarHost, or CrystalLoader/LinkpointLoadingState instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun guardrailHelpersRejectPercentShapesBoxCircleShapeAndRawMaterial3Controls() {
        val percentShapeLines = listOf(
            "val pill = RoundedCornerShape(50)",
            "val quarter = RoundedCornerShape(25)",
            "val named = RoundedCornerShape(percent = 50)",
            "val partial = RoundedCornerShape(topStartPercent = 20, topEndPercent = 20)",
            "val positional = RoundedCornerShape(50, 50, 0, 0)",
            "val allowedToken = RoundedCornerShape(layout.cornerLarge)",
            "val allowedDiv = RoundedCornerShape(layout.cornerMedium / 3)",
            "val allowedDp = RoundedCornerShape(8.dp)",
            "val allowedPx = RoundedCornerShape(8f)",
            "// RoundedCornerShape(50) in comment",
        )
        val percentViolations = findRoundedCornerPercentViolations(
            relPath = "SampleScreen.kt",
            lines = percentShapeLines,
            allowFileExemption = false,
        )
        assertTrue(
            "Expected exactly 5 percent RoundedCornerShape violations, got: $percentViolations",
            percentViolations.size == 5,
        )

        val circleBoxLines = listOf(
            "Box(modifier = Modifier.size(40.dp).clip(CircleShape))",
            "Box(modifier = Modifier.size(40.dp).background(cs.primary, CircleShape))",
            "Box(modifier = Modifier.size(40.dp).clip(look.badgeShape))",
        )
        val circleBoxViolations = findAdHocCircleShapeViolations("SampleScreen.kt", circleBoxLines)
        assertTrue(
            "Expected exactly 2 Box CircleShape violations, got: $circleBoxViolations",
            circleBoxViolations.size == 2,
        )
        val allowedRadarViolations = findAdHocCircleShapeViolations(
            relPath = "PeopleScreens.kt",
            lines = listOf("Surface(shape = CircleShape) {}"),
        )
        assertTrue(
            "Expected radar Surface CircleShape in PeopleScreens.kt to remain allowlisted, got: $allowedRadarViolations",
            allowedRadarViolations.isEmpty(),
        )
        val allowedMapPinViolations = findAdHocCircleShapeViolations(
            relPath = "MapScreen.kt",
            lines = listOf("ThemedClickableSurface(shape = CircleShape, onClick = {}) {}"),
        )
        assertTrue(
            "Expected map pin CircleShape in MapScreen.kt to remain allowlisted, got: $allowedMapPinViolations",
            allowedMapPinViolations.isEmpty(),
        )

        val rawControlLines = listOf(
            "Button(onClick = {}) {}",
            "IconButton(onClick = {}) {}",
            "FilledTonalIconButton(onClick = {}) {}",
            "SnackbarHost(hostState)",
            "CircularProgressIndicator(modifier = Modifier.size(18.dp))",
            "Switch(checked = true, onCheckedChange = {})",
            "Card { Text(\"Hello\") }",
            "ThemedButton(onClick = {}) {}",
            "LinkpointSnackbarHost(hostState)",
            "CrystalLoader(size = 18.dp, variant = CrystalLoaderVariant.Inline)",
            "// Button(onClick = {}) in comment",
        )
        val rawControlViolations = findRawMaterial3ControlViolations(
            relPath = "SampleScreen.kt",
            lines = rawControlLines,
            allowFileExemption = true,
        )
        assertTrue(
            "Expected exactly 7 raw Material 3 control violations, got: $rawControlViolations",
            rawControlViolations.size == 7,
        )
        val wrapperExemptViolations = findRawMaterial3ControlViolations(
            relPath = "components/ThemedControls.kt",
            lines = listOf("Button(onClick = {}) {}", "IconButton(onClick = {}) {}"),
            allowFileExemption = true,
        )
        assertTrue(
            "Expected wrapper file components/ThemedControls.kt to be exempt, got: $wrapperExemptViolations",
            wrapperExemptViolations.isEmpty(),
        )
    }

    @Test
    fun noDockedSheetHostOrCanonicalShellUsesHardcodedRoundedCornerShape() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()

        for (relPath in dockedSheetAndCanonicalShellFiles) {
            val file = File(uiDir, relPath)
            readSourceLines(file).forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (roundedCornerShapeCallRegex.find(line) != null) {
                    violations += "$relPath:${idx + 1}: $trimmed"
                }
            }
        }

        assertTrue(
            "Found hardcoded RoundedCornerShape( in docked sheet hosts or CanonicalPackShells.kt " +
                "(use ThemedDockedSheetSurface, sheetTopShapeFor(pack), or LocalLinkpointLook.current.panelShape):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noUiScreenCallsRawDropdownMenuOutsideThemedControls() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()
        val matchedExemptFiles = mutableSetOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            val isExempt = relPath in rawDropdownMenuExemptFiles
            readSourceLines(file).forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (rawDropdownMenuCallRegex.find(line) != null) {
                    if (isExempt) {
                        matchedExemptFiles += relPath
                    } else {
                        violations += "$relPath:${idx + 1}: $trimmed"
                    }
                }
            }
        }

        for (relPath in rawDropdownMenuExemptFiles) {
            if (relPath !in matchedExemptFiles) {
                violations += "$relPath: stale rawDropdownMenuExemptFiles entry " +
                    "(0 remaining raw DropdownMenu calls; remove exemption)"
            }
        }

        assertTrue(
            "Found forbidden raw DropdownMenu( or ExposedDropdownMenu( calls under viewer/ui/ " +
                "outside components/ThemedControls.kt (use ThemedDropdownMenu or " +
                "ThemedExposedDropdownMenu instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    private fun findRawSafeAreaInsetCalls(lines: List<String>): List<Pair<Int, String>> {
        val hits = mutableListOf<Pair<Int, String>>()
        lines.forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) {
                return@forEachIndexed
            }
            generateSequence(rawSafeAreaInsetRegex.find(line)) { it.next() }.forEach {
                hits += (idx + 1) to trimmed
            }
        }
        return hits
    }

    @Test
    fun noShellBottomBarOrThemedBottomSheetUsesRawNavigationBarsPadding() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()
        val observedInsetCounts = mutableMapOf<String, Int>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            val lines = readSourceLines(file)
            val insetHits = findRawSafeAreaInsetCalls(lines)
            if (insetHits.isNotEmpty()) {
                observedInsetCounts[relPath] = insetHits.size
                val ceiling = legacyRawSafeAreaInsetAllowlist[relPath]
                if (ceiling == null) {
                    for ((lineNo, trimmed) in insetHits) {
                        violations += "$relPath:$lineNo (raw safe-area inset): $trimmed"
                    }
                } else if (insetHits.size > ceiling) {
                    violations += "$relPath: raw safe-area inset call count grew from ceiling $ceiling to ${insetHits.size}"
                }
            }
        }

        for ((relPath, ceiling) in legacyRawSafeAreaInsetAllowlist) {
            val actual = observedInsetCounts[relPath] ?: 0
            if (actual == 0) {
                violations += "$relPath: stale legacyRawSafeAreaInsetAllowlist entry " +
                    "(0 remaining raw safe-area inset calls; remove from allowlist, ceiling was $ceiling)"
            }
        }

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            if (relPath == "components/ThemedBottomSheet.kt") continue
            val lines = readSourceLines(file)
            var idx = 0
            while (idx < lines.size) {
                val line = lines[idx]
                val trimmed = line.trim()
                if (!trimmed.startsWith("//") && !trimmed.startsWith("*")) {
                    val match = themedBottomSheetCallRegex.find(line)
                    if (match != null) {
                        var parenDepth = 0
                        var sawOpenParen = false
                        var inBody = false
                        var braceDepth = 0
                        var scanLine = idx
                        var startCol = match.range.first
                        while (scanLine < lines.size) {
                            val current = lines[scanLine]
                            val currentTrimmed = current.trim()
                            val isCommentLine = currentTrimmed.startsWith("//") || currentTrimmed.startsWith("*")
                            if (inBody && !isCommentLine && redundantSheetInsetRegex.find(current) != null) {
                                violations += "$relPath:${scanLine + 1} (inside ThemedBottomSheet body): $currentTrimmed"
                            }
                            if (!isCommentLine) {
                                for (col in startCol until current.length) {
                                    val ch = current[col]
                                    if (!inBody) {
                                        if (ch == '(') {
                                            parenDepth++
                                            sawOpenParen = true
                                        } else if (ch == ')') {
                                            parenDepth--
                                        } else if (sawOpenParen && parenDepth == 0 && ch == '{') {
                                            inBody = true
                                            braceDepth = 1
                                        }
                                    } else {
                                        if (ch == '{') {
                                            braceDepth++
                                        } else if (ch == '}') {
                                            braceDepth--
                                            if (braceDepth == 0) break
                                        }
                                    }
                                }
                            }
                            if (inBody && braceDepth == 0) {
                                idx = scanLine
                                break
                            }
                            if (sawOpenParen && parenDepth == 0 && !inBody && scanLine > idx && currentTrimmed.isNotEmpty() && !currentTrimmed.startsWith("{")) {
                                break
                            }
                            scanLine++
                            startCol = 0
                        }
                    }
                }
                idx++
            }
        }

        assertTrue(
            "Found raw .navigationBarsPadding()/.statusBarsPadding()/.systemBarsPadding() calls outside the " +
                "zero-growth allowlist or redundant .navigationBarsPadding()/.imePadding() inside ThemedBottomSheet " +
                "caller bodies (use Modifier.safeBottomBarPadding() / Modifier.safeTopBarPadding() and let " +
                "ThemedBottomSheet own sheet insets):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    private fun stripCommentsPreservingOffsets(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var blockCommentDepth = 0
        var inLineComment = false
        var inString = false
        var inRawString = false
        while (i < source.length) {
            val ch = source[i]
            val next = if (i + 1 < source.length) source[i + 1] else '\u0000'
            when {
                inLineComment -> {
                    if (ch == '\n') {
                        inLineComment = false
                        out.append('\n')
                    } else {
                        out.append(' ')
                    }
                    i++
                }

                blockCommentDepth > 0 -> {
                    if (ch == '/' && next == '*') {
                        blockCommentDepth++
                        out.append("  ")
                        i += 2
                    } else if (ch == '*' && next == '/') {
                        blockCommentDepth--
                        out.append("  ")
                        i += 2
                    } else {
                        out.append(if (ch == '\n') '\n' else ' ')
                        i++
                    }
                }

                inRawString -> {
                    if (ch == '"' && i + 2 < source.length && source[i + 1] == '"' && source[i + 2] == '"') {
                        inRawString = false
                        out.append("\"\"\"")
                        i += 3
                    } else {
                        out.append(ch)
                        i++
                    }
                }

                inString -> {
                    if (ch == '\\' && i + 1 < source.length) {
                        out.append(ch).append(next)
                        i += 2
                    } else {
                        if (ch == '"') inString = false
                        out.append(ch)
                        i++
                    }
                }

                ch == '/' && next == '/' -> {
                    inLineComment = true
                    out.append("  ")
                    i += 2
                }

                ch == '/' && next == '*' -> {
                    blockCommentDepth = 1
                    out.append("  ")
                    i += 2
                }

                ch == '"' && i + 2 < source.length && source[i + 1] == '"' && source[i + 2] == '"' -> {
                    inRawString = true
                    out.append("\"\"\"")
                    i += 3
                }

                ch == '"' -> {
                    inString = true
                    out.append(ch)
                    i++
                }

                else -> {
                    out.append(ch)
                    i++
                }
            }
        }
        return out.toString()
    }

    private fun findBalancedParenCallRanges(
        code: String,
        callStartRegex: Regex,
    ): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        generateSequence(callStartRegex.find(code)) { it.next() }.forEach { match ->
            var depth = 0
            var inString = false
            var idx = match.range.last
            while (idx < code.length) {
                val ch = code[idx]
                if (inString) {
                    if (ch == '\\' && idx + 1 < code.length) {
                        idx += 2
                        continue
                    }
                    if (ch == '"') inString = false
                } else {
                    when (ch) {
                        '"' -> inString = true

                        '(' -> depth++

                        ')' -> {
                            depth--
                            if (depth == 0) {
                                ranges += match.range.first..idx
                                break
                            }
                        }
                    }
                }
                idx++
            }
        }
        return ranges
    }

    private fun lineIndexForOffset(
        lineStartOffsets: IntArray,
        offset: Int,
    ): Int {
        var lo = 0
        var hi = lineStartOffsets.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lineStartOffsets[mid] <= offset) {
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return hi.coerceAtLeast(0)
    }

    private fun findMidAlphaContainerFillViolations(
        relPath: String,
        lines: List<String>,
    ): List<String> {
        if (lines.isEmpty()) return emptyList()
        val joined = lines.joinToString("\n")
        val code = stripCommentsPreservingOffsets(joined)
        val lineStartOffsets = IntArray(lines.size)
        var offset = 0
        for (i in lines.indices) {
            lineStartOffsets[i] = offset
            offset += lines[i].length + 1
        }
        val borderRanges = findBalancedParenCallRanges(code, borderLineRegex)
        val violations = mutableListOf<String>()
        val reportedStartLines = mutableSetOf<Int>()

        generateSequence(semanticContainerCopyAlphaRegex.find(code)) { it.next() }.forEach { match ->
            val alpha = match.groupValues[1].toFloatOrNull() ?: return@forEach
            if (alpha <= 0.22f || alpha >= 1.0f) return@forEach
            if (borderRanges.any { match.range.first in it }) return@forEach

            val startLineIdx = lineIndexForOffset(lineStartOffsets, match.range.first)
            val endLineIdx = lineIndexForOffset(lineStartOffsets, match.range.last)
            val startTrimmed = lines[startLineIdx].trim()
            if (startTrimmed.startsWith("//") || startTrimmed.startsWith("*")) return@forEach
            val hasExemption = (startLineIdx..endLineIdx).any { lineIdx ->
                inlineContainerAlphaExemptionRegex.find(lines[lineIdx]) != null
            }
            if (hasExemption) return@forEach

            if (reportedStartLines.add(startLineIdx)) {
                violations += "$relPath:${startLineIdx + 1}: $startTrimmed"
            }
        }
        return violations
    }

    @Test
    fun noUiScreenUsesMidAlphaContainerFills() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            violations += findMidAlphaContainerFillViolations(relPath, readSourceLines(file))
        }

        assertTrue(
            "Found forbidden mid-alpha (> 0.22f and < 1.0f) *Container.copy(alpha = ...) fills under viewer/ui/ " +
                "(use cs.opaqueContainerColors(...) for high-emphasis surfaces, cs.subtleContainerTint(...) for subtle " +
                "selection tints, or add a documented '// guardrail-allow-container-alpha: <reason>' exemption):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun midAlphaContainerGuardrailRejectsUnguardedFillsAndAllowsSafeOrExemptedUsages() {
        val sampleLines = listOf(
            "val a = cs.primaryContainer.copy(alpha = 0.35f)",
            "val b = cs.secondaryContainer.copy(alpha = 0.6f)",
            "val c = cs.tertiaryContainer.copy(alpha = 0.45f)",
            "val d = cs.errorContainer.copy(alpha = 0.70f)",
            "val e = cs.primaryContainer.copy(alpha = 0.50f) // guardrail-allow-container-alpha:",
            "val f = cs.primaryContainer.copy(alpha = 0.22f)",
            "val g = cs.primaryContainer.copy(alpha = 0.16f)",
            "val h = cs.primaryContainer.copy(alpha = 1.0f)",
            "val i = cs.primaryContainer.copy(alpha = 0.92f) // guardrail-allow-container-alpha: near-opaque HUD overlay",
            "val j = BorderStroke(1.dp, cs.primaryContainer.copy(alpha = 0.4f))",
            "// cs.primaryContainer.copy(alpha = 0.55f) in comment",
            "val k = cs.primaryContainer.copy(",
            "    alpha = 0.72f,",
            ")",
            "val l = cs.tertiaryContainer.copy(",
            "    alpha = 0.85f, // guardrail-allow-container-alpha:",
            ")",
            "val m = cs.secondaryContainer.copy(",
            "    alpha = 0.88f, // guardrail-allow-container-alpha: near-opaque HUD overlay",
            ")",
            "val n = cs.errorContainer.copy( // guardrail-allow-container-alpha: near-opaque HUD overlay",
            "    alpha = 0.90f,",
            ")",
            "val o = BorderStroke(",
            "    1.dp,",
            "    if (active) {",
            "        cs.primaryContainer.copy(",
            "            alpha = 0.5f,",
            "        )",
            "    } else {",
            "        cs.outlineVariant.copy(alpha = 0.5f)",
            "    },",
            ")",
            "val p = Modifier.border(",
            "    1.dp,",
            "    cs.secondaryContainer.copy(",
            "        alpha = 0.6f,",
            "    ),",
            ")",
            "/*",
            "val q = cs.primaryContainer.copy(",
            "    alpha = 0.55f,",
            ")",
            "*/",
        )
        val violations = findMidAlphaContainerFillViolations("SampleScreen.kt", sampleLines)
        assertEquals(
            "Expected exactly 7 unexempted mid-alpha violations with accurate starting lines, got: $violations",
            listOf(
                "SampleScreen.kt:1: val a = cs.primaryContainer.copy(alpha = 0.35f)",
                "SampleScreen.kt:2: val b = cs.secondaryContainer.copy(alpha = 0.6f)",
                "SampleScreen.kt:3: val c = cs.tertiaryContainer.copy(alpha = 0.45f)",
                "SampleScreen.kt:4: val d = cs.errorContainer.copy(alpha = 0.70f)",
                "SampleScreen.kt:5: val e = cs.primaryContainer.copy(alpha = 0.50f) // guardrail-allow-container-alpha:",
                "SampleScreen.kt:12: val k = cs.primaryContainer.copy(",
                "SampleScreen.kt:15: val l = cs.tertiaryContainer.copy(",
            ),
            violations,
        )
    }

    private fun isInsideBorderVariableDeclaration(
        lines: List<String>,
        startLineIdx: Int,
    ): Boolean {
        if (borderAssignmentLineRegex.find(lines[startLineIdx]) != null) return true
        val lookbackStart = (startLineIdx - 6).coerceAtLeast(0)
        for (idx in startLineIdx - 1 downTo lookbackStart) {
            val trimmed = lines[idx].trim()
            if (trimmed.isEmpty() || trimmed == "}") break
            if (borderAssignmentLineRegex.find(trimmed) != null) return true
        }
        return false
    }

    private fun findSelfTintedSemanticFillViolations(
        relPath: String,
        lines: List<String>,
    ): List<String> {
        if (lines.isEmpty()) return emptyList()
        if (relPath in selfTintedSemanticFillHelperExemptFiles) return emptyList()
        val joined = lines.joinToString("\n")
        val code = stripCommentsPreservingOffsets(joined)
        val lineStartOffsets = IntArray(lines.size)
        var offset = 0
        for (i in lines.indices) {
            lineStartOffsets[i] = offset
            offset += lines[i].length + 1
        }
        val borderRanges = findBalancedParenCallRanges(code, borderLineRegex)
        val violations = mutableListOf<String>()
        val reportedStartLines = mutableSetOf<Int>()

        generateSequence(selfTintedSemanticFillRegex.find(code)) { it.next() }.forEach { match ->
            val alpha = match.groupValues[1].toFloatOrNull() ?: return@forEach
            if (alpha >= 1.0f) return@forEach
            if (borderRanges.any { match.range.first in it }) return@forEach

            val startLineIdx = lineIndexForOffset(lineStartOffsets, match.range.first)
            val endLineIdx = lineIndexForOffset(lineStartOffsets, match.range.last)
            val startTrimmed = lines[startLineIdx].trim()
            if (startTrimmed.startsWith("//") || startTrimmed.startsWith("*")) return@forEach
            if (iconTintAssignmentLineRegex.find(lines[startLineIdx]) != null) return@forEach
            if (isInsideBorderVariableDeclaration(lines, startLineIdx)) return@forEach

            val hasExemption = (startLineIdx..endLineIdx).any { lineIdx ->
                inlineSelfTintedFillExemptionRegex.find(lines[lineIdx]) != null
            }
            if (hasExemption) return@forEach

            if (reportedStartLines.add(startLineIdx)) {
                violations += "$relPath:${startLineIdx + 1}: $startTrimmed"
            }
        }
        return violations
    }

    @Test
    fun noUiScreenUsesUnguardedSelfTintedSemanticFills() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()
        val matchedLegacyFiles = mutableSetOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            val fileViolations = findSelfTintedSemanticFillViolations(relPath, readSourceLines(file))
            if (relPath in legacySelfTintedSemanticFillExemptFiles) {
                if (fileViolations.isNotEmpty()) {
                    matchedLegacyFiles += relPath
                }
            } else {
                violations += fileViolations
            }
        }

        val staleLegacyFiles = (legacySelfTintedSemanticFillExemptFiles - matchedLegacyFiles).sorted()
        assertTrue(
            "Found unguarded raw .copy(alpha = ...) self-tinted semantic fills (lp.ok, lp.warn, cs.error) " +
                "under viewer/ui/ (route through AccessibleControlsDefaults.resolveStatusBadgeColors / " +
                "resolveTintedSurfaceColors, ThemedStatusBadge, or add a documented " +
                "'// guardrail-allow-self-tinted-fill: <reason>' exemption):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
        assertTrue(
            "Stale entries in legacySelfTintedSemanticFillExemptFiles (remove migrated files to ratchet): " +
                staleLegacyFiles.joinToString(", "),
            staleLegacyFiles.isEmpty(),
        )
    }

    @Test
    fun selfTintedSemanticFillGuardrailRejectsUnguardedFillsAndAllowsSafeOrExemptedUsages() {
        val sampleLines = listOf(
            "val a = lp.ok.copy(alpha = 0.14f)",
            "val b = lp.warn.copy(alpha = 0.22f)",
            "val c = cs.error.copy(alpha = 0.16f)",
            "val d = lp.warn.copy(alpha = 0.14f) // guardrail-allow-self-tinted-fill:",
            "val e = lp.ok.copy(alpha = 1.0f)",
            "val f = lp.warn.copy(alpha = 0.14f) // guardrail-allow-self-tinted-fill: custom canvas tint",
            "val g = BorderStroke(1.dp, cs.error.copy(alpha = 0.45f))",
            "val h = Modifier.border(1.dp, lp.warn.copy(alpha = 0.55f))",
            "val borderColor = if (ok) lp.ok.copy(alpha = 0.5f) else cs.outlineVariant",
            "val statusBorder = when {",
            "    isError -> cs.error.copy(alpha = 0.45f)",
            "    else -> cs.outlineVariant",
            "}",
            "Icon(imageVector = Icons.Filled.Error, contentDescription = null, tint = cs.error.copy(alpha = 0.8f))",
            "// lp.ok.copy(alpha = 0.14f) in comment",
            "val i = cs.error.copy(",
            "    alpha = 0.14f,",
            ")",
            "val j = lp.ok.copy( // guardrail-allow-self-tinted-fill: explicit composited contrast",
            "    alpha = 0.16f,",
            ")",
            "/*",
            "val k = lp.warn.copy(alpha = 0.18f)",
            "*/",
        )
        val violations = findSelfTintedSemanticFillViolations("SampleScreen.kt", sampleLines)
        assertEquals(
            "Expected exactly 5 unexempted self-tinted semantic fill violations, got: $violations",
            listOf(
                "SampleScreen.kt:1: val a = lp.ok.copy(alpha = 0.14f)",
                "SampleScreen.kt:2: val b = lp.warn.copy(alpha = 0.22f)",
                "SampleScreen.kt:3: val c = cs.error.copy(alpha = 0.16f)",
                "SampleScreen.kt:4: val d = lp.warn.copy(alpha = 0.14f) // guardrail-allow-self-tinted-fill:",
                "SampleScreen.kt:16: val i = cs.error.copy(",
            ),
            violations,
        )
        assertEquals(
            "Shared contrast helper file should be exempt",
            emptyList<String>(),
            findSelfTintedSemanticFillViolations("components/AccessibleControls.kt", sampleLines),
        )
    }

    @Test
    fun noUiScreenCallsRawSnackbarHostOutsideUndoSnackbar() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()
        val matchedExemptFiles = mutableSetOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            val isExempt = relPath in rawSnackbarHostExemptFiles
            readSourceLines(file).forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (rawSnackbarHostCallRegex.find(line) != null) {
                    if (isExempt) {
                        matchedExemptFiles += relPath
                    } else {
                        violations += "$relPath:${idx + 1}: $trimmed"
                    }
                }
            }
        }

        for (relPath in rawSnackbarHostExemptFiles) {
            if (relPath !in matchedExemptFiles) {
                violations += "$relPath: stale rawSnackbarHostExemptFiles entry " +
                    "(0 remaining raw SnackbarHost( calls; remove exemption)"
            }
        }

        assertTrue(
            "Found forbidden raw SnackbarHost( calls under viewer/ui/ outside components/UndoSnackbar.kt " +
                "(use LinkpointSnackbarHost instead so snackbars inherit active pack chrome and accessibility timeout scaling):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    private fun countRawSurfaceCalls(lines: List<String>): List<Pair<Int, String>> {
        val hits = mutableListOf<Pair<Int, String>>()
        lines.forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) {
                return@forEachIndexed
            }
            if (declarationLineRegex.find(trimmed) != null) return@forEachIndexed
            generateSequence(rawSurfaceCallRegex.find(line)) { it.next() }.forEach {
                hits += (idx + 1) to trimmed
            }
        }
        return hits
    }

    private fun countBorderStrokeCalls(lines: List<String>): List<Pair<Int, String>> {
        val hits = mutableListOf<Pair<Int, String>>()
        lines.forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) {
                return@forEachIndexed
            }
            if (declarationLineRegex.find(trimmed) != null) return@forEachIndexed
            generateSequence(rawBorderStrokeCallRegex.find(line)) { it.next() }.forEach {
                hits += (idx + 1) to trimmed
            }
        }
        return hits
    }

    private fun countRawDividerCalls(lines: List<String>): List<Pair<Int, String>> {
        val hits = mutableListOf<Pair<Int, String>>()
        lines.forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) {
                return@forEachIndexed
            }
            if (declarationLineRegex.find(trimmed) != null) return@forEachIndexed
            generateSequence(rawDividerCallRegex.find(line)) { it.next() }.forEach {
                hits += (idx + 1) to trimmed
            }
        }
        return hits
    }

    private fun evaluateRawDividerGuardrail(
        files: List<Pair<String, List<String>>>,
        allowlist: Map<String, Int>,
        wrappers: Set<String>,
    ): List<String> {
        val violations = mutableListOf<String>()
        val observedCounts = mutableMapOf<String, Int>()
        val seenFiles = mutableSetOf<String>()

        for ((relPath, lines) in files) {
            seenFiles += relPath
            if (relPath in wrappers) continue
            val hits = countRawDividerCalls(lines)
            if (hits.isEmpty()) continue
            observedCounts[relPath] = hits.size
            val ceiling = allowlist[relPath]
            if (ceiling == null) {
                for ((lineNo, trimmed) in hits) {
                    violations += "$relPath:$lineNo (unlisted raw divider call): $trimmed"
                }
            } else if (hits.size > ceiling) {
                violations += "$relPath: raw divider count grew from ceiling $ceiling to ${hits.size}"
            }
        }

        for (wrapperPath in wrappers) {
            if (wrapperPath !in seenFiles) {
                violations += "$wrapperPath: stale coreDividerWrapperFiles entry (file not found under viewer/ui/)"
            }
        }

        for ((relPath, ceiling) in allowlist) {
            val actual = observedCounts[relPath] ?: 0
            if (actual == 0) {
                violations += "$relPath: stale legacyRawDividerAllowlist entry " +
                    "(0 remaining raw divider calls; remove from allowlist, ceiling was $ceiling)"
            } else if (actual < ceiling) {
                violations += "$relPath: over-sized legacyRawDividerAllowlist cap " +
                    "(actual $actual < ceiling $ceiling; ratchet cap down)"
            }
        }

        return violations
    }

    @Test
    fun noNewRawSurfaceCallsOutsideAllowlist() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()
        val observedCounts = mutableMapOf<String, Int>()
        val seenFiles = mutableSetOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            seenFiles += relPath
            if (relPath in coreChromeWrapperFiles) continue
            val hits = countRawSurfaceCalls(readSourceLines(file))
            if (hits.isEmpty()) continue
            observedCounts[relPath] = hits.size
            val ceiling = legacyRawSurfaceAllowlist[relPath]
            if (ceiling == null) {
                for ((lineNo, trimmed) in hits) {
                    violations += "$relPath:$lineNo (unlisted raw Surface call): $trimmed"
                }
            } else if (hits.size > ceiling) {
                violations += "$relPath: raw Surface( count grew from ceiling $ceiling to ${hits.size}"
            }
        }

        for (wrapperPath in coreChromeWrapperFiles) {
            if (wrapperPath !in seenFiles) {
                violations += "$wrapperPath: stale coreChromeWrapperFiles entry (file not found under viewer/ui/)"
            }
        }

        for ((relPath, ceiling) in legacyRawSurfaceAllowlist) {
            val actual = observedCounts[relPath] ?: 0
            if (actual == 0) {
                violations += "$relPath: stale legacyRawSurfaceAllowlist entry " +
                    "(0 remaining raw Surface calls; remove from allowlist, ceiling was $ceiling)"
            }
        }

        assertTrue(
            "Found new raw Surface( calls outside core chrome wrappers and the ratcheted legacy allowlist " +
                "(use ThemedSurface, ThemedCard, or ThemedInlineStatusBanner instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noNewBorderStrokeCallsOutsideAllowlist() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()
        val observedCounts = mutableMapOf<String, Int>()
        val seenFiles = mutableSetOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            seenFiles += relPath
            if (relPath in coreChromeWrapperFiles) continue
            val hits = countBorderStrokeCalls(readSourceLines(file))
            if (hits.isEmpty()) continue
            observedCounts[relPath] = hits.size
            val ceiling = legacyBorderStrokeAllowlist[relPath]
            if (ceiling == null) {
                for ((lineNo, trimmed) in hits) {
                    violations += "$relPath:$lineNo (unlisted raw BorderStroke call): $trimmed"
                }
            } else if (hits.size > ceiling) {
                violations += "$relPath: raw BorderStroke( count grew from ceiling $ceiling to ${hits.size}"
            }
        }

        for (wrapperPath in coreChromeWrapperFiles) {
            if (wrapperPath !in seenFiles) {
                violations += "$wrapperPath: stale coreChromeWrapperFiles entry (file not found under viewer/ui/)"
            }
        }

        for ((relPath, ceiling) in legacyBorderStrokeAllowlist) {
            val actual = observedCounts[relPath] ?: 0
            if (actual == 0) {
                violations += "$relPath: stale legacyBorderStrokeAllowlist entry " +
                    "(0 remaining BorderStroke calls; remove from allowlist, ceiling was $ceiling)"
            }
        }

        assertTrue(
            "Found new raw BorderStroke( calls outside core chrome wrappers and the ratcheted legacy allowlist " +
                "(use ThemedSurface, ThemedCard, or LocalLinkpointLook.current border tokens instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noNewRawDividerCallsOutsideAllowlist() {
        val uiDir = resolveUiDir()
        val files = listUiKotlinFiles(uiDir).map { (relPath, file) ->
            relPath to readSourceLines(file)
        }
        val violations = evaluateRawDividerGuardrail(
            files = files,
            allowlist = legacyRawDividerAllowlist,
            wrappers = coreDividerWrapperFiles,
        )

        assertTrue(
            "Found new raw HorizontalDivider(/VerticalDivider( calls outside core divider wrappers and the " +
                "ratcheted legacy allowlist (use ThemedHorizontalDivider or ThemedVerticalDivider instead):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun rawDividerGuardrailRejectsSyntheticCallsAndStaleAllowlistEntries() {
        val syntheticFiles = listOf(
            "components/ThemedControls.kt" to listOf(
                "HorizontalDivider(thickness = effectiveThickness, color = effectiveColor)",
                "VerticalDivider(thickness = effectiveThickness, color = effectiveColor)",
            ),
            "components/ThemedToolChrome.kt" to listOf(
                "ThemedHorizontalDivider(style = ThemedDividerStyle.DOUBLE_EDITORIAL)",
            ),
            "NewFeatureScreen.kt" to listOf(
                "ThemedHorizontalDivider()",
                "ThemedVerticalDivider()",
                "// HorizontalDivider() in line comment",
                "* VerticalDivider() in KDoc",
                "/* HorizontalDivider() in block comment */",
                "HorizontalDivider(color = cs.outlineVariant)",
            ),
            "MigratedScreen.kt" to listOf(
                "ThemedHorizontalDivider()",
            ),
        )
        val violations = evaluateRawDividerGuardrail(
            files = syntheticFiles,
            allowlist = mapOf("MigratedScreen.kt" to 2),
            wrappers = coreDividerWrapperFiles,
        )
        assertTrue(
            "Expected synthetic raw divider call violation, got: $violations",
            violations.any { it.startsWith("NewFeatureScreen.kt:6 (unlisted raw divider call)") },
        )
        assertTrue(
            "Expected stale allowlist entry violation for MigratedScreen.kt, got: $violations",
            violations.any { it.startsWith("MigratedScreen.kt: stale legacyRawDividerAllowlist entry") },
        )
        assertTrue(
            "Expected exactly 2 violations (1 synthetic raw call + 1 stale allowlist entry), got: $violations",
            violations.size == 2,
        )
    }

    @Test
    fun rawSurfaceBorderAndSafeAreaInsetHelpersCatchRegressionsAndIgnoreComments() {
        val surfaceLines = listOf(
            "val cardShape = MaterialTheme.shapes.medium",
            "Surface(shape = MaterialTheme.shapes.small) {}",
            "Surface(shape = cardShape) {}",
            "Surface(color = cs.surfaceContainer) {}",
            "ThemedSurface(shape = look.panelShape) {}",
            "// Surface(shape = cardShape) in line comment",
            "* Surface(color = cs.surface) in KDoc",
            "/* Surface(color = cs.surface) in block comment */",
        )
        val surfaceHits = countRawSurfaceCalls(surfaceLines)
        assertTrue(
            "Expected exactly 3 raw Surface( hits (inline, indirect shape var, default shape), got: $surfaceHits",
            surfaceHits.size == 3,
        )

        val borderLines = listOf(
            "border = BorderStroke(1.dp, cs.outlineVariant)",
            "val b = BorderStroke(look.controlBorderWidth, look.controlBorder)",
            "// BorderStroke(1.dp, cs.outline) in line comment",
            "* BorderStroke(1.dp, cs.outline) in KDoc",
            "/* BorderStroke(1.dp, cs.outline) in block comment */",
        )
        val borderHits = countBorderStrokeCalls(borderLines)
        assertTrue(
            "Expected exactly 2 BorderStroke( hits, got: $borderHits",
            borderHits.size == 2,
        )

        val insetLines = listOf(
            "Modifier.navigationBarsPadding()",
            "Modifier.statusBarsPadding()",
            "Modifier.systemBarsPadding()",
            "Modifier.safeBottomBarPadding()",
            "Modifier.safeTopBarPadding()",
            "// Modifier.navigationBarsPadding() in line comment",
            "* Modifier.statusBarsPadding() in KDoc",
            "/* Modifier.systemBarsPadding() in block comment */",
        )
        val insetHits = findRawSafeAreaInsetCalls(insetLines)
        assertTrue(
            "Expected exactly 3 raw safe-area inset hits, got: $insetHits",
            insetHits.size == 3,
        )
    }

    private fun findDensityAdoptionViolation(relPath: String, lines: List<String>): String? {
        var usesSpacedBy = false
        var referencesDensityToken = false
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("//") || trimmed.startsWith("*")) continue
            if (arrangementSpacedByRegex.find(line) != null) {
                usesSpacedBy = true
            }
            if (densityTokenRefRegex.find(line) != null) {
                referencesDensityToken = true
            }
        }
        return if (usesSpacedBy && !referencesDensityToken) {
            "$relPath: calls Arrangement.spacedBy(...) without referencing densityTokens, listSpacing, spacingUnit, or layout.look.gap"
        } else {
            null
        }
    }

    private fun findZeroContentPaddingViolations(relPath: String, lines: List<String>): List<String> {
        val violations = mutableListOf<String>()
        lines.forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
            if (zeroContentPaddingRegex.find(line) != null) {
                val prevLine = if (idx > 0) lines[idx - 1] else ""
                val exempted = inlineZeroPaddingExemptionRegex.find(line) != null ||
                    inlineZeroPaddingExemptionRegex.find(prevLine) != null
                if (!exempted) {
                    violations += "$relPath:${idx + 1}: $trimmed"
                }
            }
        }
        return violations
    }

    @Test
    fun noNewSpacedUiFileBypassesDensityTokens() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()
        val observedLegacy = mutableSetOf<String>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            val violation = findDensityAdoptionViolation(relPath, readSourceLines(file))
            if (violation != null) {
                observedLegacy += relPath
                if (relPath !in legacyNonDensitySpacedFiles) {
                    violations += violation
                }
            }
        }

        for (relPath in legacyNonDensitySpacedFiles) {
            if (relPath !in observedLegacy) {
                violations += "$relPath: stale legacyNonDensitySpacedFiles entry (file now adopts density tokens or no longer uses Arrangement.spacedBy; remove from allowlist)"
            }
        }

        assertTrue(
            "Found spaced UI file(s) bypassing LocalLinkpointLook.current.densityTokens outside the ratcheted allowlist " +
                "(or stale allowlist entries to remove):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun noNewUnexemptedZeroContentPaddingOverrides() {
        val uiDir = resolveUiDir()
        val violations = mutableListOf<String>()
        val observedCounts = mutableMapOf<String, Int>()

        for ((relPath, file) in listUiKotlinFiles(uiDir)) {
            val hits = findZeroContentPaddingViolations(relPath, readSourceLines(file))
            if (hits.isEmpty()) continue
            observedCounts[relPath] = hits.size
            val ceiling = legacyZeroContentPaddingAllowlist[relPath]
            if (ceiling == null) {
                violations += hits
            } else if (hits.size > ceiling) {
                violations += "$relPath: unexempted contentPadding = PaddingValues(0.dp) count grew from ceiling $ceiling to ${hits.size}"
            }
        }

        for ((relPath, ceiling) in legacyZeroContentPaddingAllowlist) {
            val actual = observedCounts[relPath] ?: 0
            if (actual == 0) {
                violations += "$relPath: stale legacyZeroContentPaddingAllowlist entry (0 remaining unexempted overrides; remove from allowlist, ceiling was $ceiling)"
            } else if (actual < ceiling) {
                violations += "$relPath: over-sized legacyZeroContentPaddingAllowlist cap (actual $actual < ceiling $ceiling; ratchet cap down)"
            }
        }

        assertTrue(
            "Found new unexempted contentPadding = PaddingValues(0.dp) override(s) outside the ratcheted allowlist " +
                "(rely on default density-scaled ThemedCard/ResponsiveScreenContainer padding, or document with " +
                "`// guardrail-allow-zero-padding: <reason>`):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun densityAndZeroPaddingGuardrailHelpersRejectViolationsAndAcceptExemptions() {
        val unmigratedSpaced = listOf(
            "Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {",
            "    // densityTokens mentioned only in a comment does not count",
            "    Text(\"Hello\")",
            "}",
        )
        assertTrue(
            "Expected unmigrated spaced file to be flagged",
            findDensityAdoptionViolation("NewScreen.kt", unmigratedSpaced) != null,
        )

        val migratedDensityTokens = listOf(
            "val density = LocalLinkpointLook.current.densityTokens",
            "Column(verticalArrangement = Arrangement.spacedBy(density.listSpacing)) {}",
        )
        assertTrue(
            "Expected file referencing densityTokens to pass",
            findDensityAdoptionViolation("MigratedScreen.kt", migratedDensityTokens) == null,
        )

        val migratedLookGap = listOf(
            "Column(verticalArrangement = Arrangement.spacedBy(layout.look.gap)) {}",
        )
        assertTrue(
            "Expected file referencing layout.look.gap to pass",
            findDensityAdoptionViolation("LookGapScreen.kt", migratedLookGap) == null,
        )

        val nonSpaced = listOf(
            "Box(modifier = Modifier.fillMaxWidth()) {}",
        )
        assertTrue(
            "Expected file without Arrangement.spacedBy to pass",
            findDensityAdoptionViolation("SimpleBox.kt", nonSpaced) == null,
        )

        val zeroPaddingSample = listOf(
            "ThemedCard(contentPadding = PaddingValues(0.dp)) {}",
            "ThemedCard(contentPadding = PaddingValues(0.dp)) {} // guardrail-allow-zero-padding:",
            "ThemedCard(contentPadding = PaddingValues(0.dp)) {} // guardrail-allow-zero-padding: SafeListItem provides inner padding",
            "// guardrail-allow-zero-padding: full-bleed header banner",
            "ThemedCard(contentPadding = PaddingValues(0.dp)) {}",
            "// ThemedCard(contentPadding = PaddingValues(0.dp)) {} commented out",
        )
        val zeroPaddingViolations = findZeroContentPaddingViolations("SampleCard.kt", zeroPaddingSample)
        assertTrue(
            "Expected exactly 2 zero-padding violations (unexempted line 1 and empty-reason line 2), got: $zeroPaddingViolations",
            zeroPaddingViolations.size == 2,
        )
    }
}
