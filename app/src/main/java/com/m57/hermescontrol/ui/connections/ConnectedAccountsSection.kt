package com.m57.hermescontrol.ui.connections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.HermesTextField
import com.m57.hermescontrol.ui.common.SettingsAvatar
import com.m57.hermescontrol.ui.common.SettingsGroup
import com.m57.hermescontrol.ui.common.SettingsGroupLabel
import com.m57.hermescontrol.ui.common.SettingsMenuItem
import com.m57.hermescontrol.ui.common.SettingsOverflowMenu
import com.m57.hermescontrol.ui.common.SettingsRow

/** Provider-agnostic row descriptor for [ConnectedAccountsSection]. */
internal data class ConnectedAccountItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val avatarLabel: String,
    val avatarSeed: String,
    val needsAttention: Boolean = false,
    val menuItems: List<SettingsMenuItem> = emptyList(),
    val rowTestTag: String? = null,
    val menuTestTag: String? = null,
    val menuContentDescription: String = "${title}の接続操作",
)

/** Optional trailing add-account action rendered at the bottom of [ConnectedAccountsSection]. */
internal data class ConnectedAccountsAddAction(
    val title: String,
    val enabled: Boolean = true,
    val testTag: String? = null,
    val onClick: () -> Unit,
)

/**
 * Shared connected-account list used by Gmail, Google Workspace, and future multi-account connectors.
 * Keeps avatar, warning state, overflow menu, empty state, add row, and footnotes uniform across providers.
 */
@Composable
internal fun ConnectedAccountsSection(
    accounts: List<ConnectedAccountItem>,
    emptyMessage: String,
    sectionTitle: String = "接続済みアカウント",
    busy: Boolean = false,
    errorMessage: String? = null,
    errorTestTag: String? = null,
    groupTestTag: String? = null,
    addAction: ConnectedAccountsAddAction? = null,
    footnotes: List<String> = emptyList(),
) {
    val spacing = LocalSpacing.current
    val errorColor = MaterialTheme.colorScheme.error

    errorMessage?.let { message ->
        val modifier =
            Modifier
                .padding(start = spacing.lg, top = spacing.sm)
                .let { base -> if (errorTestTag != null) base.testTag(errorTestTag) else base }
        Text(
            text = message,
            color = errorColor,
            style = MaterialTheme.typography.bodySmall,
            modifier = modifier,
        )
    }

    SettingsGroupLabel(sectionTitle)
    val groupModifier = if (groupTestTag != null) Modifier.testTag(groupTestTag) else Modifier
    SettingsGroup(groupModifier) {
        accounts.forEach { account ->
            row {
                val rowModifier = if (account.rowTestTag != null) Modifier.testTag(account.rowTestTag) else Modifier
                SettingsRow(
                    title = account.title,
                    subtitle = account.subtitle,
                    subtitleColor = if (account.needsAttention) errorColor else Color.Unspecified,
                    modifier = rowModifier,
                    leading = { SettingsAvatar(account.avatarLabel, account.avatarSeed) },
                    trailing =
                        if (account.menuItems.isNotEmpty()) {
                            {
                                SettingsOverflowMenu(
                                    items = account.menuItems,
                                    contentDescription = account.menuContentDescription,
                                    enabled = !busy,
                                    testTag = account.menuTestTag,
                                )
                            }
                        } else {
                            null
                        },
                )
            }
        }
        if (accounts.isEmpty()) {
            row { SettingsRow(title = emptyMessage) }
        }
        addAction?.let { action ->
            row {
                val addModifier = if (action.testTag != null) Modifier.testTag(action.testTag) else Modifier
                SettingsRow(
                    title = action.title,
                    enabled = action.enabled,
                    onClick = action.onClick,
                    modifier = addModifier,
                    leading = { Icon(Icons.Default.Add, null, Modifier.size(24.dp)) },
                )
            }
        }
    }

    footnotes.forEach { Footnote(it) }
}

/** Shared dialog for editing a connected account's display label. */
@Composable
internal fun AccountLabelDialog(
    accountTitle: String,
    value: String,
    onValueChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    title: String = "用途名を設定",
    placeholder: String = "例：メイン、個人、仕事、学校",
    maxLength: Int = 40,
    fieldTestTag: String? = null,
) {
    val spacing = LocalSpacing.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
                Text(accountTitle)
                HermesTextField(
                    value = value,
                    onValueChange = { if (it.length <= maxLength) onValueChange(it) },
                    label = { Text(placeholder) },
                    singleLine = true,
                    modifier = if (fieldTestTag != null) Modifier.testTag(fieldTestTag) else Modifier,
                )
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
    )
}

/** Shared confirmation dialog for disconnecting an account from a connector. */
@Composable
internal fun AccountDisconnectDialog(
    title: String,
    body: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmLabel: String = "切断",
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
    )
}
