package com.m57.hermescontrol.botscreen

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.m57.hermescontrol.BotScreenKey
import com.m57.hermescontrol.NavigationController
import com.m57.hermescontrol.R
import com.m57.hermescontrol.data.ws.DisplayIssue
import com.m57.hermescontrol.theme.LocalConversationStyle
import com.m57.hermescontrol.theme.LocalHermesStatusColors
import com.m57.hermescontrol.ui.chat.ChatMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.decodeBase64

@Composable
internal fun BotScreenPreviewRow(
    profile: String,
    modifier: Modifier = Modifier,
    beforeOpen: () -> Unit = {},
) {
    VisibleBotScreenPreview(profile, modifier.testTag("bot_screen_preview")) { model, snapshot, rowModifier ->
        val status = snapshot.status
        val issue = snapshot.issue
        val subtitle =
            when {
                issue == DisplayIssue.UPDATE_NEEDED -> R.string.bot_screen_update_needed
                status == null && issue != null -> issue.message()
                status == null -> R.string.bot_screen_checking
                !status.supported -> R.string.bot_screen_unsupported
                !status.installed -> R.string.bot_screen_packages_missing
                snapshot.suppressed -> R.string.bot_screen_preview_hidden
                issue != null -> issue.message()
                status.running -> R.string.bot_screen_live
                else -> status.stoppedMessage()
            }
        Column(rowModifier) {
            BotScreenThumbnailRow(
                snapshot = snapshot,
                title = stringResource(R.string.bot_screen_title),
                subtitle = stringResource(subtitle),
                onOpen = {
                    beforeOpen()
                    NavigationController.navigateTo(BotScreenKey(profile))
                },
                trailing = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )
            if (status?.canStart == true && issue != DisplayIssue.UPDATE_NEEDED) {
                TextButton(
                    onClick = model::start,
                    enabled = !snapshot.busy,
                    modifier = Modifier.align(Alignment.End).padding(end = 12.dp),
                ) {
                    Text(stringResource(if (snapshot.busy) R.string.bot_screen_starting else R.string.bot_screen_start))
                }
            } else if (status == null && (issue == DisplayIssue.REQUEST_FAILED || issue == DisplayIssue.PROTOCOL)) {
                TextButton(onClick = model::reconnect, modifier = Modifier.align(Alignment.End).padding(end = 12.dp)) {
                    Text(stringResource(R.string.action_retry))
                }
            }
        }
    }
}

/** The one live card of a conversation: what the bot sees, and what it is doing right now. */
@Composable
internal fun BotScreenOperationCard(
    profile: String,
    operation: ChatMessage,
) {
    val model = screenViewModel(profile, live = false)
    val snapshot by model.uiState.collectAsStateWithLifecycle()
    LifecycleStartEffect(model) {
        model.showPreview()
        onStopOrDispose { model.hidePreview() }
    }
    // Headless browser work has no screen to look at.
    if (operation.toolName != COMPUTER_USE && snapshot.status?.running != true) return
    BotScreenOperationContent(snapshot, operation) { NavigationController.navigateTo(BotScreenKey(profile)) }
}

@Composable
internal fun BotScreenOperationContent(
    snapshot: BotScreenUiState,
    operation: ChatMessage,
    open: () -> Unit,
) {
    val action = screenAction(operation)
    val browser = operation.toolName != COMPUTER_USE
    val openLabel =
        stringResource(if (browser) R.string.bot_screen_open_browser else R.string.bot_screen_open_screen)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        val cardWidth = minOf(maxWidth * 0.88f, LocalConversationStyle.current.maxWidth)
        Surface(
            modifier = Modifier.width(cardWidth).testTag("bot_screen_operation_card"),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                ) {
                    Box(
                        Modifier.size(48.dp).background(LocalHermesStatusColors.current.infoContainer, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (browser) Icons.Outlined.Language else Icons.Outlined.DesktopWindows,
                            contentDescription = null,
                            tint = LocalHermesStatusColors.current.info,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(if (browser) R.string.bot_screen_browser else R.string.bot_screen_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text =
                                action.intent
                                    ?: action.target?.let { stringResource(action.label, it) }
                                    ?: stringResource(action.label),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (snapshot.showsThumbnail()) {
                    BotScreenThumbnail(
                        snapshot.jpegDataUrl,
                        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).clickable(
                            onClickLabel = openLabel,
                            role = Role.Button,
                            onClick = open,
                        ),
                    )
                } else if (snapshot.suppressed) {
                    Text(
                        stringResource(R.string.bot_screen_preview_hidden),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FilledTonalButton(
                    onClick = open,
                    shapes = ButtonDefaults.shapes(),
                    colors =
                        ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(openLabel, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

private fun BotScreenUiState.showsThumbnail(): Boolean =
    status?.running == true && status.supported && status.installed && !suppressed && issue == null

@Composable
private fun VisibleBotScreenPreview(
    profile: String,
    modifier: Modifier,
    content: @Composable (BotScreenViewModel, BotScreenUiState, Modifier) -> Unit,
) {
    val model = screenViewModel(profile, live = false)
    key(model) {
        val snapshot by model.uiState.collectAsStateWithLifecycle()
        var visible by remember { mutableStateOf(false) }
        if (visible) {
            LifecycleStartEffect(model) {
                model.showPreview()
                onStopOrDispose { model.hidePreview() }
            }
        }
        content(model, snapshot, modifier.onVisibilityChanged(minFractionVisible = 0.1f) { visible = it })
    }
}

@Composable
private fun BotScreenThumbnailRow(
    snapshot: BotScreenUiState,
    title: String,
    onOpen: () -> Unit,
    subtitle: String? = null,
    trailing: @Composable () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .clickable(
                    onClickLabel = stringResource(R.string.bot_screen_view),
                    role = Role.Button,
                    onClick = onOpen,
                ).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BotScreenThumbnail(snapshot.jpegDataUrl.takeIf { snapshot.showsThumbnail() }, Modifier.width(96.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        trailing()
    }
}

@Composable
private fun BotScreenThumbnail(
    dataUrl: String?,
    modifier: Modifier,
) {
    val bitmap =
        if (dataUrl == null) {
            null
        } else {
            val decoded by produceState<Bitmap?>(null, dataUrl) {
                value = withContext(Dispatchers.Default) { decodeThumbnail(dataUrl) }
            }
            decoded
        }

    Box(
        modifier
            .aspectRatio(bitmap?.let { it.width.toFloat() / it.height } ?: 1.6f)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap == null) {
            Icon(
                imageVector = Icons.Outlined.DesktopWindows,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        } else {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.bot_screen_thumbnail),
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private const val JPEG_PREFIX = "data:image/jpeg;base64,"

private fun decodeThumbnail(dataUrl: String): Bitmap? {
    if (!dataUrl.startsWith(JPEG_PREFIX) || dataUrl.length > 1_500_000) return null
    val bytes = dataUrl.removePrefix(JPEG_PREFIX).decodeBase64()?.toByteArray() ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth !in 1..1920 || bounds.outHeight !in 1..1080) return null
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}
