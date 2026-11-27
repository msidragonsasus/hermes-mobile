package com.m57.hermescontrol.ui.chat.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.R
import com.m57.hermescontrol.career.CareerChatDataReference

@Composable
internal fun CompanyDataReferenceChip(
    ref: CareerChatDataReference,
    onRemove: (() -> Unit)? = null,
) {
    val shape = MaterialTheme.shapes.extraLarge
    val colors = MaterialTheme.colorScheme
    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Description, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(
                text = "${ref.companyName} · ${ref.title}",
                style = MaterialTheme.typography.labelMedium,
                overflow = TextOverflow.Ellipsis,
                maxLines = 1,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (onRemove != null) {
                Icon(
                    Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.chat_remove_company_data_reference),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
    if (onRemove == null) {
        Surface(
            shape = shape,
            color = colors.secondaryContainer,
            contentColor = colors.onSecondaryContainer,
            content = content,
        )
    } else {
        Surface(
            onClick = onRemove,
            shape = shape,
            color = colors.secondaryContainer,
            contentColor = colors.onSecondaryContainer,
            content = content,
        )
    }
}
