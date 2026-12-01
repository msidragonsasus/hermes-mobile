package com.m57.hermescontrol.botscreen

import android.content.ClipData
import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.KeyboardHide
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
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
import kotlinx.coroutines.launch

@Composable
internal fun screenViewModel(
    profile: String,
    live: Boolean,
): BotScreenViewModel =
    viewModel(
        key = "bot-screen:${AuthManager.uiPreferenceScope()}:$profile:$live",
    ) { BotScreenViewModel(profile, live) }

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
    imeVisibleOverride: Boolean? = null,
    initialController: BotScreenController? = null,
    displaySlot: @Composable (
        stream: BotScreenStream,
        canControl: Boolean,
        modifier: Modifier,
        onController: (BotScreenController?) -> Unit,
        onConnected: () -> Unit,
    ) -> Unit = {
        displayStream,
        displayCanControl,
        displayModifier,
        onController,
        onStreamConnected,
        ->
        BotScreenDisplay(
            stream = displayStream,
            canControl = displayCanControl,
            modifier = displayModifier,
            onController = onController,
            onConnected = onStreamConnected,
        )
    },
) {
    var webController by remember { mutableStateOf<BotScreenController?>(null) }
    val effectiveController = webController ?: initialController
    var keyboardMode by remember { mutableStateOf(false) }
    var sawImeOpen by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(TextFieldValue("")) }
    var ctrlArmed by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf<DisplayLease?>(null) }
    val focusManager = LocalFocusManager.current
    val softwareKeyboard = LocalSoftwareKeyboardController.current
    val configuration = LocalConfiguration.current
    val canControl = snapshot.streaming && snapshot.control == DisplayControl.YOU
    val imeVisible = imeVisibleOverride ?: (WindowInsets.ime.getBottom(LocalDensity.current) > 0)
    LaunchedEffect(canControl, keyboardMode, imeVisible) {
        if (!canControl) {
            keyboardMode = false
            sawImeOpen = false
            ctrlArmed = false
            draft = TextFieldValue("")
            focusManager.clearFocus()
            softwareKeyboard?.hide()
        } else if (keyboardMode && imeVisible) {
            sawImeOpen = true
        } else if (keyboardMode && sawImeOpen && !imeVisible) {
            keyboardMode = false
            sawImeOpen = false
            ctrlArmed = false
            focusManager.clearFocus()
        }
    }
    val status = snapshot.status
    val issue = snapshot.issue
    val latestSnapshot = rememberUpdatedState(snapshot)
    val latestConnected = rememberUpdatedState(onConnected)
    val latestDisplaySlot = rememberUpdatedState(displaySlot)
    val liveDisplay =
        remember {
            movableContentOf { slotModifier: Modifier ->
                val currentSnapshot = latestSnapshot.value
                val currentStream = currentSnapshot.stream
                val currentCanControl = currentSnapshot.streaming && currentSnapshot.control == DisplayControl.YOU
                Box(slotModifier) {
                    if (currentStream != null) {
                        key(currentStream) {
                            latestDisplaySlot.value(
                                currentStream,
                                currentCanControl,
                                Modifier.fillMaxSize(),
                                { next -> webController = next },
                                { latestConnected.value(currentStream) },
                            )
                        }
                    }
                    // The picture is a touchpad too: a tap clicks where the pointer is, not under the finger.
                    val gestures = rememberTouchpadGestures(currentCanControl, webController ?: initialController)
                    Box(
                        Modifier
                            .matchParentSize()
                            .testTag("bot_screen_display_touchpad")
                            .then(gestures.modifier),
                    )
                    if (!currentSnapshot.streaming) {
                        LoadingState(
                            subtitle = stringResource(R.string.bot_screen_connecting),
                        )
                    }
                }
            }
        }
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
                IconButton(
                    onClick = {
                        if (keyboardMode) {
                            keyboardMode = false
                            sawImeOpen = false
                            ctrlArmed = false
                            focusManager.clearFocus()
                            softwareKeyboard?.hide()
                        } else {
                            sawImeOpen = false
                            keyboardMode = true
                        }
                    },
                    enabled = effectiveController != null,
                    modifier = Modifier.testTag("bot_screen_keyboard_toggle"),
                ) {
                    Icon(
                        imageVector = if (keyboardMode) Icons.Outlined.KeyboardHide else Icons.Outlined.Keyboard,
                        contentDescription =
                            stringResource(
                                if (keyboardMode) R.string.bot_screen_keyboard_hide else R.string.bot_screen_keyboard,
                            ),
                    )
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
                        if (canControl && keyboardMode) {
                            InlineNotice(
                                text = stringResource(snapshot.control.message()),
                                tone = NoticeTone.Info,
                                actionLabel = stringResource(R.string.bot_screen_hand_back),
                                onAction = onHandBack.takeUnless { snapshot.busy },
                            )
                        } else {
                            InlineNotice(
                                text = stringResource(snapshot.control.message()),
                                tone =
                                    if (snapshot.control == DisplayControl.OTHER) {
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
                            val showKeyboardDock = keyboardMode && canControl && effectiveController != null
                            val showTouchpad = snapshot.streaming && !keyboardMode
                            val landscapeSplit =
                                configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                                    configuration.screenHeightDp < 480
                            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                                val containerWidth = maxWidth
                                val containerHeight = maxHeight
                                val padWidth = (containerWidth * 0.36f).coerceIn(180.dp, 260.dp)
                                val padHeight = (containerHeight * 0.44f).coerceIn(172.dp, 252.dp)
                                Column(Modifier.fillMaxSize()) {
                                    if (landscapeSplit) {
                                        Row(Modifier.weight(1f).fillMaxWidth()) {
                                            liveDisplay(Modifier.weight(1f).fillMaxHeight())
                                            if (showTouchpad) {
                                                BotScreenTouchpad(
                                                    enabled = canControl && effectiveController != null,
                                                    controller = effectiveController,
                                                    modifier =
                                                        Modifier
                                                            .width(padWidth)
                                                            .fillMaxHeight()
                                                            .padding(top = 8.dp, end = 12.dp, bottom = 8.dp),
                                                )
                                            }
                                        }
                                    } else {
                                        liveDisplay(Modifier.weight(1f).fillMaxWidth())
                                        if (showTouchpad) {
                                            BotScreenTouchpad(
                                                enabled = canControl && effectiveController != null,
                                                controller = effectiveController,
                                                modifier =
                                                    Modifier
                                                        .fillMaxWidth()
                                                        .height(padHeight)
                                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                            )
                                        }
                                    }
                                    if (showKeyboardDock) {
                                        BotScreenKeyboardDock(
                                            draft = draft,
                                            ctrlArmed = ctrlArmed,
                                            onDraftChanged = { draft = it },
                                            onToggleCtrl = { ctrlArmed = !ctrlArmed },
                                            onSendText = { text -> effectiveController.sendText(text) },
                                            onCtrlCharacter = { ch ->
                                                ctrlArmed = false
                                                effectiveController.sendCtrlCharacter(ch)
                                            },
                                            onSpecialKey = { key ->
                                                val hadCtrl = ctrlArmed
                                                if (hadCtrl) ctrlArmed = false
                                                effectiveController.sendSpecialKey(key, ctrl = hadCtrl)
                                            },
                                            onSwitchToTouchpad = {
                                                keyboardMode = false
                                                sawImeOpen = false
                                                ctrlArmed = false
                                                focusManager.clearFocus()
                                            },
                                        )
                                    }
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

internal fun DisplayStatus.stoppedMessage() =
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

internal fun DisplayIssue.message() =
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

/** BitmapFactory rounds down to powers of two, keeping enough pixels for the fitted preview. */
internal fun thumbnailSampleSize(
    width: Int,
    height: Int,
    targetWidth: Int,
    targetHeight: Int,
): Int {
    if (targetWidth <= 0 || targetHeight <= 0) return 1
    val shrinkFactor = maxOf(1, width / targetWidth, height / targetHeight)
    return Integer.highestOneBit(shrinkFactor)
}
