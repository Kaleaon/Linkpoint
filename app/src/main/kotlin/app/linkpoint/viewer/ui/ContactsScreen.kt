package app.linkpoint.viewer.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MarkEmailRead
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import app.linkpoint.core.ViewerIdentity
import app.linkpoint.core.model.AvatarPickSummary
import app.linkpoint.core.model.AvatarProfile
import app.linkpoint.core.model.DisplayNameFormat
import app.linkpoint.core.model.MuteEntry
import app.linkpoint.core.model.MuteFlags
import app.linkpoint.core.model.MuteListCodec
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.scene.AreaSearchEngine
import app.linkpoint.core.scene.AreaSearchItem
import app.linkpoint.core.scene.AreaSearchQuery
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.ContactSets
import app.linkpoint.core.tools.Contacts
import app.linkpoint.core.tools.Ics
import app.linkpoint.core.tools.IcsEvent
import app.linkpoint.core.tools.LinkResult
import app.linkpoint.core.tools.LinkService
import app.linkpoint.core.tools.LovenseConfig
import app.linkpoint.core.tools.LovenseLocalTlsPolicy
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.tools.RlvaOwnerVerificationMode
import app.linkpoint.viewer.BuildConfig
import app.linkpoint.viewer.LocalGridRuntime
import app.linkpoint.viewer.LocalGridService
import app.linkpoint.viewer.LocalGridStatus
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.input.KeyChord
import app.linkpoint.viewer.input.WorldAction
import app.linkpoint.viewer.security.BiometricGate
import app.linkpoint.viewer.security.BiometricGatePolicy
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.PreviewCardChrome
import app.linkpoint.viewer.theme.family
import app.linkpoint.viewer.ui.components.ChamferedCornerShape
import app.linkpoint.viewer.ui.components.EntityActionButtonStyle
import app.linkpoint.viewer.ui.components.LinkpointHaptics
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.PredictiveBackContentHost
import app.linkpoint.viewer.ui.components.ResponsiveScreenContainer
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.SkeletonDetail
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.StateBlockKind
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedEntityActionButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedRadioRow
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.bevel3DFrame
import app.linkpoint.viewer.ui.components.frutigerAeroGloss
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointFieldError
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.showUndoSnackbar
import app.linkpoint.viewer.ui.components.themedLiquidGlass
import app.linkpoint.viewer.ui.qr.QrPairingSheet
import app.linkpoint.viewer.ui.qr.QrSummaryRow
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.GraphicsQualitySnapshot
import app.linkpoint.viewer.world.WorldRenderOptimization
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.UUID
import kotlin.math.roundToInt

@Composable
internal fun ContactsScreen(host: ViewerHost) {
    val contacts by host.contacts.collectAsState()
    val contactSetState by host.contactSetState.collectAsState()
    val mutedIds by host.session.mutedIds.collectAsState()
    var editing by remember { mutableStateOf<Contact?>(null) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val hostSnack = LocalSnackbarHostState.current
    val fallbackSnack = remember { SnackbarHostState() }
    val snack = hostSnack ?: fallbackSnack

    Box(Modifier.fillMaxSize()) {
        ResponsiveScreenContainer(
            modifier = Modifier.fillMaxSize(),
            contentModifier = Modifier.testTag("contacts_screen_content"),
            contentPadding = PaddingValues(0.dp),
        ) {
            val e = editing
            when {
                e != null -> {
                    ContactEditor(e, onSave = {
                        host.saveContact(it)
                        editing = null
                    }, onCancel = { editing = null })
                }

                contacts.isEmpty() -> {
                    LinkpointStateBlock(
                        message = stringResource(R.string.social_contacts_empty_hint),
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                else -> {
                    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
                    val defaultLocale = java.util.Locale.getDefault()
                    val sortedContacts = remember(contacts, activeLocaleTags, defaultLocale) {
                        contacts.sortedWith(
                            compareBy<Contact, String>(LocaleFormatters.stringComparator(locale = defaultLocale)) { it.name }
                                .thenBy { it.id },
                        )
                    }
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(sortedContacts, key = { it.id }) { c ->
                            val contactUuid = remember(c.id) { runCatching { java.util.UUID.fromString(c.id) }.getOrNull() }
                            val blocked = contactUuid != null && contactUuid in mutedIds
                            val resolvedSet = ContactSets.resolve(contactSetState, contactUuid, isBlocked = blocked)
                            val displayName = resolvedSet.displayName(c.name)
                            SafeListItem(
                                headlineContent = {
                                    Text(displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = listOf(
                                                if (resolvedSet.hasAlias) c.name else null,
                                                c.note.takeIf { it.isNotBlank() },
                                                c.links.joinToString(", ") { it.label }.takeIf { it.isNotBlank() },
                                            ).filterNotNull().joinToString(" · ").ifBlank {
                                                stringResource(R.string.social_contacts_no_note_or_links)
                                            },
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (!blocked && resolvedSet.sets.isNotEmpty()) {
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                for (set in resolvedSet.sets.take(3)) {
                                                    ContactSetBadge(
                                                        set = set,
                                                        modifier = Modifier.testTag("contact_set_badge_${c.id}_${set.id}"),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (contactUuid != null) {
                                            ThemedIconButton(
                                                onClick = { host.imTarget.value = contactUuid to c.name },
                                                modifier =
                                                Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .testTag("contact_im_${c.id}"),
                                            ) {
                                                Icon(
                                                    Icons.AutoMirrored.Filled.Chat,
                                                    contentDescription = stringResource(R.string.social_contacts_send_im_cd, c.name),
                                                )
                                            }
                                            ThemedIconButton(
                                                onClick = { host.openProfile(contactUuid, c.name) },
                                                modifier =
                                                Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .testTag("contact_open_profile_${c.id}"),
                                            ) {
                                                Icon(Icons.Filled.Person, contentDescription = stringResource(R.string.social_contacts_open_profile_cd, c.name))
                                            }
                                        }
                                        ThemedIconButton(
                                            onClick = {
                                                val removed = c
                                                host.deleteContact(removed.id)
                                                val msg =
                                                    ctx.getString(
                                                        R.string.shell_more_contact_deleted_undo,
                                                        removed.name,
                                                    )
                                                val undoLabel = ctx.getString(R.string.shell_undo_action)
                                                scope.launch {
                                                    showUndoSnackbar(snack, msg, undoLabel) {
                                                        host.saveContact(removed)
                                                    }
                                                }
                                            },
                                            modifier =
                                            Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .testTag("contact_delete_${c.id}"),
                                        ) { Icon(Icons.Filled.Delete, "Delete") }
                                    }
                                },
                                modifier = Modifier.audioClickable(role = Role.Button) { editing = c },
                            )
                            Row(
                                Modifier.padding(start = 16.dp, bottom = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                for (l in c.links.filter { it.url != null }) {
                                    ThemedChip(onClick = {
                                        // Only validated http(s) links are ever stored, so this cannot open anything else.
                                        val intent = Intent(
                                            Intent.ACTION_VIEW,
                                            checkNotNull(l.url).toUri(),
                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        try {
                                            ctx.startActivity(intent)
                                        } catch (_: ActivityNotFoundException) {
                                            val msg = ctx.getString(R.string.contacts_open_link_failed)
                                            scope.launch { val _ = snack.showSnackbar(msg) }
                                        } catch (_: SecurityException) {
                                            val msg = ctx.getString(R.string.contacts_open_link_failed)
                                            scope.launch { val _ = snack.showSnackbar(msg) }
                                        }
                                    }, label = { Text(l.label) })
                                }
                            }
                        }
                    }
                }
            }
        }
        if (hostSnack == null) {
            LinkpointSnackbarHost(
                hostState = fallbackSnack,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun ContactEditor(
    c: Contact,
    onSave: (Contact) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    var note by remember { mutableStateOf(c.note) }
    var links by remember { mutableStateOf(c.links) }
    var service by remember { mutableStateOf(LinkService.TELEGRAM) }
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(c.name, style = MaterialTheme.typography.titleLarge)
        ThemedTextField(note, {
            note = it.take(Contacts.MAX_NOTE)
        }, label = { Text(stringResource(R.string.shell_more_note)) }, modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.shell_more_links), style = MaterialTheme.typography.labelLarge)
        for (l in links) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${stringResource(l.service.labelRes())}: ${l.label}", Modifier.weight(1f))
                ThemedButton({ links = links - l }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.shell_more_remove)) }
            }
        }
        Row(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (s in LinkService.entries) {
                ThemedChip(selected = service == s, onClick = {
                    service = s
                }, label = { Text(stringResource(s.labelRes())) })
            }
        }
        ThemedTextField(
            value = input,
            onValueChange = {
                input = it
                error = null
            },
            label = { Text(stringResource(R.string.shell_more_username_id_or_address)) },
            singleLine = true,
            isError = error != null,
            errorMessage = error,
            supportingText = {
                error?.let {
                    Text(it, modifier = Modifier.linkpointPoliteStatus())
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        ThemedButton({
            when (val r = Contacts.normalizeLink(service, input)) {
                is LinkResult.Ok -> {
                    links = links.filter { it.service != service } + r.link
                    input = ""
                }

                is LinkResult.Error -> error = r.formatLocalized(context)
            }
        }, variant = ThemedButtonVariant.OUTLINED) { Text(stringResource(R.string.shell_more_add_link)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemedButton({
                onSave(c.copy(note = note, links = links, updatedAt = System.currentTimeMillis()))
            }) { Text(stringResource(R.string.shell_bug_report_save)) }
            ThemedButton(
                onCancel,
                variant = ThemedButtonVariant.TEXT,
            ) { Text(stringResource(R.string.shell_login_cancel)) }
        }
    }
}
