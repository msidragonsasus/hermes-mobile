package com.m57.hermescontrol.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * One answer the bot offers. The chosen row keeps a strong edge and a check; the others dim once
 * [enabled] is false. Shared by questions (clarify) and suggested replies.
 */
@Composable
fun OptionRow(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    multiSelect: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val dimmed = !enabled && !selected
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = Color.Transparent,
        contentColor = if (dimmed) scheme.onSurface.copy(alpha = .38f) else scheme.onSurface,
        border =
            if (selected) {
                BorderStroke(2.dp, scheme.onSurface)
            } else {
                BorderStroke(1.dp, if (dimmed) scheme.outlineVariant else scheme.outline)
            },
        modifier =
            modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .then(
                    if (multiSelect) {
                        Modifier.toggleable(selected, enabled, Role.Checkbox) { onClick() }
                    } else {
                        Modifier.selectable(selected, enabled, Role.RadioButton, onClick = onClick)
                    },
                ),
    ) {
        Row(
            Modifier.heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            if (selected) {
                Box(
                    Modifier.padding(start = 12.dp).size(24.dp).background(scheme.onSurface, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = scheme.surface)
                }
            }
        }
    }
}
