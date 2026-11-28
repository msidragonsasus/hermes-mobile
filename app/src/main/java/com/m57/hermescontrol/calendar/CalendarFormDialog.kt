package com.m57.hermescontrol.calendar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.PrimaryPillButton

/**
 * Full-screen form shell for the calendar and workplace editors (user decision 2026-11-28,
 * "カードとキーボードが出たり入ったりでチラチラする"). A bottom sheet re-measured its height
 * and IME inset together on every focus change; this surface never changes size, and only
 * the one scrolling column pads for the keyboard.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CalendarFormDialog(
    title: String,
    primaryLabel: String,
    primaryEnabled: Boolean,
    onPrimary: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    dismissEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val spacing = LocalSpacing.current
    Dialog(
        onDismissRequest = { if (dismissEnabled) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                topBar = {
                    TopAppBar(
                        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        navigationIcon = {
                            IconButton(onClick = onDismiss, enabled = dismissEnabled) {
                                Icon(Icons.Outlined.Close, contentDescription = "閉じる")
                            }
                        },
                        actions = {
                            PrimaryPillButton(
                                onClick = onPrimary,
                                enabled = primaryEnabled,
                                modifier = Modifier.padding(end = spacing.sm).testTag("calendar_form_primary"),
                            ) { Text(primaryLabel) }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    )
                },
            ) { innerPadding ->
                Column(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .consumeWindowInsets(innerPadding)
                            .imePadding()
                            .verticalScroll(rememberScrollState())
                            .padding(start = spacing.lg, end = spacing.lg, top = spacing.sm, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(spacing.md),
                    content = content,
                )
            }
        }
    }
}

/** Sequential form fields move to the next field; the last one closes the keyboard. */
internal fun formKeyboard(
    focusManager: FocusManager,
    type: KeyboardType = KeyboardType.Text,
    last: Boolean = false,
): Pair<KeyboardOptions, KeyboardActions> =
    KeyboardOptions(keyboardType = type, imeAction = if (last) ImeAction.Done else ImeAction.Next) to
        KeyboardActions(
            onNext = { focusManager.moveFocus(FocusDirection.Next) },
            onDone = { focusManager.clearFocus() },
        )
