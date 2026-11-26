package com.m57.hermescontrol.botscreen

import android.content.ClipData
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.m57.hermescontrol.BotScreenKey
import com.m57.hermescontrol.NavigationController
import com.m57.hermescontrol.R
import com.m57.hermescontrol.agents.BotConversations
import com.m57.hermescontrol.agents.botDetailDisplayName
import com.m57.hermescontrol.data.local.AuthManager
import com.m57.hermescontrol.data.ws.DisplayControl
import com.m57.hermescontrol.data.ws.DisplayIssue
import com.m57.hermescontrol.data.ws.DisplayLease
import com.m57.hermescontrol.data.ws.DisplayStatus
import com.m57.hermescontrol.theme.LocalHermesStatusColors
import com.m57.hermescontrol.ui.bots.BotsViewModel
import com.m57.hermescontrol.ui.common.EmptyState
import com.m57.hermescontrol.ui.common.ErrorState
import com.m57.hermescontrol.ui.common.HermesScaffold
import com.m57.hermescontrol.ui.common.InlineNotice
import com.m57.hermescontrol.ui.common.LoadingState
import com.m57.hermescontrol.ui.common.NavIcon
import com.m57.hermescontrol.ui.common.NoticeTone
import com.m57.hermescontrol.ui.common.PrimaryPillButton
import com.m57.hermescontrol.ui.common.SettingsDivider
import com.m57.hermescontrol.ui.common.SettingsRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.decodeBase64

@Composable
private fun screenViewModel(
    profile: String,
    live: Boolean,
): BotScreenViewModel =
    viewModel(
        key = "bot-screen:${AuthManager.uiPreferenceScope()}:$profile:$live",
    ) { BotScreenViewModel(profile, live) }

@Composable
internal fun BotScreenPreviewRow(profile: String) {
    val model = screenViewModel(profile, live = false)
    val snapshot by model.uiState.collectAsStateWithLifecycle()
    var visible by remember { mutableStateOf(false) }
    LifecycleStartEffect(model, visible) {
        if (visible) model.show()
        onStopOrDispose { model.hide() }
    }
    BotScreenPreviewContent(
        snapshot = snapshot,
        onStart = model::start,
        onOpen = { NavigationController.navigateTo(BotScreenKey(profile)) },
        onRetry = model::reconnect,
        modifier = Modifier.onVisibilityChanged(minFractionVisible = 0.1f) { visible = it },
    )
}

@Composable
internal fun BotScreenPreviewContent(
    snapshot: BotScreenUiState,
    onStart: () -> Unit,
    onOpen: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val status = snapshot.status
    val issue = snapshot.issue
    val open = onOpen.takeIf { status?.running == true && issue != DisplayIssue.UPDATE_NEEDED }
    val subtitle =
        when {
            issue == DisplayIssue.UPDATE_NEEDED -> R.string.bot_screen_update_needed
            status == null && issue != null -> issue.message()
            status == null -> R.string.bot_screen_checking
            !status.supported -> R.string.bot_screen_unsupported
            !status.installed -> R.string.bot_screen_packages_missing
            snapshot.suppressed -> R.string.bot_screen_preview_hidden
            status.running -> R.string.bot_screen_live
            else -> status.stoppedMessage()
        }
    Column(modifier.testTag("bot_screen_preview")) {
        SettingsRow(
            title = stringResource(R.string.bot_screen_title),
            subtitle = stringResource(subtitle),
            subtitleMaxLines = Int.MAX_VALUE,
            subtitleColor =
                if (snapshot.suppressed || status?.startBlocked == true) {
                    LocalHermesStatusColors.current.warning
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            leading = { Icon(Icons.Outlined.DesktopWindows, contentDescription = null) },
        )
        Column(Modifier.padding(horizontal = 16.dp)) {
            snapshot.jpegDataUrl?.takeUnless { snapshot.suppressed }?.let { Thumbnail(it) }
            when {
                issue == DisplayIssue.UPDATE_NEEDED -> {}

                status != null && status.supported && !status.installed -> {
                    InstallHelp(status.installCommand)
                }

                open != null -> {
                    TextButton(onClick = open) { Text(stringResource(R.string.bot_screen_open_live)) }
                }

                status?.canStart == true -> {
                    TextButton(onClick = onStart, enabled = !snapshot.busy) {
                        Text(
                            stringResource(
                                if (snapshot.busy) R.string.bot_screen_starting else R.string.bot_screen_start,
                            ),
                        )
                    }
                }

                status == null && issue != null && issue != DisplayIssue.CONNECTION -> {
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.action_retry)) }
                }
            }
            if (status != null && issue != null && issue != DisplayIssue.UPDATE_NEEDED) {
                InlineNotice(stringResource(issue.message()), tone = NoticeTone.Error)
            }
        }
        SettingsDivider()
    }
}

@Composable
private fun Thumbnail(dataUrl: String) {
    val bitmap by produceState<Bitmap?>(null, dataUrl) {
        value =
            withContext(Dispatchers.Default) {
                if (!dataUrl.startsWith(JPEG_PREFIX) || dataUrl.length > 1_500_000) return@withContext null
                val bytes = dataUrl.removePrefix(JPEG_PREFIX).decodeBase64()?.toByteArray() ?: return@withContext null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth !in 1..1920 || bounds.outHeight !in 1..1080) return@withContext null
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
    }
    bitmap?.let { frame ->
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Image(
                bitmap = frame.asImageBitmap(),
                contentDescription = stringResource(R.string.bot_screen_thumbnail),
                modifier =
                    Modifier
                        .heightIn(max = 192.dp)
                        .aspectRatio(frame.width.toFloat() / frame.height)
                        .clip(MaterialTheme.shapes.medium),
            )
        }
    }
}

private const val JPEG_PREFIX = "data:image/jpeg;base64,"

@Composable
private fun InstallHelp(command: String?) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val label = stringResource(R.string.bot_screen_install_command)
    Text(
        stringResource(
            if (command == null) R.string.bot_screen_install_help_unavailable else R.string.bot_screen_install_help,
        ),
        style = MaterialTheme.typography.bodySmall,
    )
    if (command != null) {
        Text(
            command,
            modifier = Modifier.padding(top = 8.dp),
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
        )
        TextButton(
            onClick = { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, command))) } },
        ) {
            Text(stringResource(R.string.profiles_action_copy))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BotLiveScreen(
    profile: String,
    botsViewModel: BotsViewModel = viewModel { BotsViewModel() },
) {
    val model = screenViewModel(profile, live = true)
    val snapshot by model.uiState.collectAsStateWithLifecycle()
    val roster by botsViewModel.uiState.collectAsStateWithLifecycle()
    val profileInfo =
        roster.profiles.takeIf { roster.rosterScope == BotConversations.serverScope() }?.firstOrNull {
            it.name ==
                profile
        }
    val title = botDetailDisplayName(profile, stringResource(R.string.chat_header_specialist), profileInfo)
    LifecycleStartEffect(model) {
        model.show()
        onStopOrDispose { model.hide() }
    }
    BotLiveContent(
        title = title,
        snapshot = snapshot,
        onBack = { NavigationController.goBackFrom(BotScreenKey(profile)) },
        onStart = model::start,
        onReconnect = model::reconnect,
        onTakeOver = model::takeOver,
        onHandBack = model::handBack,
        onForceHandBack = model::forceHandBack,
        onConnected = model::ready,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BotLiveContent(
    title: String,
    snapshot: BotScreenUiState,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onReconnect: () -> Unit,
    onTakeOver: () -> Unit,
    onHandBack: () -> Unit,
    onForceHandBack: (DisplayLease) -> Unit,
    onConnected: (BotScreenStream) -> Unit,
) {
    var keyboard by remember { mutableStateOf<(() -> Unit)?>(null) }
    var confirmation by remember { mutableStateOf<DisplayLease?>(null) }
    val canControl = snapshot.streaming && snapshot.control == DisplayControl.YOU
    val status = snapshot.status
    val issue = snapshot.issue
    val stream = snapshot.stream
    val titleLineHeight = MaterialTheme.typography.titleLarge.lineHeight
    val titleHeight = with(LocalDensity.current) { titleLineHeight.toDp() * 2 + 8.dp }

    HermesScaffold(
        modifier = Modifier.testTag("bot_screen_live"),
        title = {
            Text(
                stringResource(R.string.bot_screen_live_title, title),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = NavIcon.Back(onBack),
        drawerGesturesEnabled = false,
        pinTopBar = true,
        topBarHeight = maxOf(TopAppBarDefaults.TopAppBarExpandedHeight, titleHeight),
        showShellMenu = false,
        actions = {
            if (canControl) {
                IconButton(onClick = { keyboard?.invoke() }, enabled = keyboard != null) {
                    Icon(Icons.Outlined.Keyboard, contentDescription = stringResource(R.string.bot_screen_keyboard))
                }
            }
        },
    ) {
        when {
            issue == DisplayIssue.UPDATE_NEEDED -> {
                EmptyState(title = stringResource(issue.message()))
            }

            status == null && issue != null -> {
                ErrorState(message = stringResource(issue.message()), onRetry = onReconnect)
            }

            status == null -> {
                LoadingState(subtitle = stringResource(R.string.bot_screen_checking))
            }

            !status.supported -> {
                EmptyState(title = stringResource(R.string.bot_screen_unsupported))
            }

            !status.installed -> {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        stringResource(R.string.bot_screen_packages_missing),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    InstallHelp(status.installCommand)
                }
            }

            !status.running -> {
                EmptyState(
                    title = stringResource(status.stoppedMessage()),
                    subtitle = issue?.let { stringResource(it.message()) },
                    actionLabel =
                        if (status.canStart &&
                            !snapshot.busy
                        ) {
                            stringResource(R.string.bot_screen_start)
                        } else {
                            null
                        },
                    onAction = onStart.takeIf { status.canStart && !snapshot.busy },
                )
            }

            else -> {
                Column(Modifier.fillMaxSize().imePadding()) {
                    Column(Modifier.padding(horizontal = 12.dp)) {
                        InlineNotice(
                            text = stringResource(snapshot.control.message()),
                            tone =
                                if (snapshot.control ==
                                    DisplayControl.OTHER
                                ) {
                                    NoticeTone.Warning
                                } else {
                                    NoticeTone.Info
                                },
                        )
                        FlowRow {
                            when (snapshot.control) {
                                DisplayControl.BOT, DisplayControl.OTHER -> {
                                    PrimaryPillButton(
                                        onClick = onTakeOver,
                                        enabled = snapshot.streaming && !snapshot.busy,
                                    ) { Text(stringResource(R.string.bot_screen_take_over)) }
                                    if (snapshot.control == DisplayControl.OTHER) {
                                        TextButton(
                                            onClick = { confirmation = snapshot.lease },
                                            enabled = !snapshot.busy && snapshot.lease != null,
                                        ) { Text(stringResource(R.string.bot_screen_force_hand_back)) }
                                    }
                                }

                                DisplayControl.YOU -> {
                                    TextButton(onClick = onHandBack, enabled = !snapshot.busy) {
                                        Text(stringResource(R.string.bot_screen_hand_back))
                                    }
                                }

                                DisplayControl.UNKNOWN -> {}
                            }
                        }
                        if (issue != null && snapshot.streamEnd == null) {
                            InlineNotice(stringResource(issue.message()), tone = NoticeTone.Error)
                        }
                    }
                    when {
                        snapshot.streamEnd != null -> {
                            EmptyState(
                                title = stringResource(snapshot.streamEnd.message()),
                                subtitle = issue?.let { stringResource(it.message()) },
                                actionLabel = stringResource(R.string.bot_screen_reconnect),
                                onAction = onReconnect,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        else -> {
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                if (stream != null) {
                                    key(stream) {
                                        BotScreenDisplay(
                                            stream = stream,
                                            canControl = canControl,
                                            modifier = Modifier.fillMaxSize(),
                                            onKeyboard = { keyboard = it },
                                            onConnected = { onConnected(stream) },
                                        )
                                    }
                                }
                                if (!snapshot.streaming) {
                                    LoadingState(
                                        subtitle = stringResource(R.string.bot_screen_connecting),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    confirmation?.takeIf { snapshot.control == DisplayControl.OTHER && it == snapshot.lease }?.let { lease ->
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(stringResource(R.string.bot_screen_force_hand_back)) },
            text = { Text(stringResource(R.string.bot_screen_force_confirmation)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmation = null
                        onForceHandBack(lease)
                    },
                ) { Text(stringResource(R.string.bot_screen_hand_back), color = LocalHermesStatusColors.current.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmation = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

private fun DisplayStatus.stoppedMessage() =
    when {
        needsSandboxSetup -> R.string.bot_screen_sandbox_setup
        startBlocked -> R.string.bot_screen_start_blocked
        else -> R.string.bot_screen_off
    }

private fun DisplayControl.message() =
    when (this) {
        DisplayControl.BOT -> R.string.bot_screen_bot_control
        DisplayControl.YOU -> R.string.bot_screen_you_control
        DisplayControl.OTHER -> R.string.bot_screen_other_control
        DisplayControl.UNKNOWN -> R.string.bot_screen_control_unknown
    }

private fun DisplayIssue.message() =
    when (this) {
        DisplayIssue.UPDATE_NEEDED -> R.string.bot_screen_update_needed
        DisplayIssue.CONNECTION -> R.string.bot_screen_gateway_unreachable
        DisplayIssue.REQUEST_FAILED -> R.string.bot_screen_request_failed
        DisplayIssue.PROTOCOL -> R.string.bot_screen_protocol_failed
    }

private fun StreamEnd.message() =
    when (this) {
        StreamEnd.CONTROL_TAKEN -> R.string.bot_screen_control_taken
        StreamEnd.DESKTOP_GONE -> R.string.bot_screen_off
        StreamEnd.TICKET_EXPIRED -> R.string.bot_screen_ticket_expired
        StreamEnd.NOT_ALLOWED -> R.string.bot_screen_not_allowed
        StreamEnd.LOST -> R.string.bot_screen_lost
    }
