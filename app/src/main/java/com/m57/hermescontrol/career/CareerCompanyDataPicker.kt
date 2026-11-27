package com.m57.hermescontrol.career

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.m57.hermescontrol.R
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.HermesTextField
import com.m57.hermescontrol.ui.common.InlineNotice
import com.m57.hermescontrol.ui.common.LoadingState
import com.m57.hermescontrol.ui.common.NoticeTone
import com.m57.hermescontrol.ui.common.PrimaryPillButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CareerCompanyDataPicker(
    scope: String,
    attached: List<CareerChatDataReference>,
    onDismiss: () -> Unit,
    onAttach: (List<CareerChatDataReference>) -> Unit,
) {
    val companiesRepository = remember(scope) { CareerCompanyRepository(scope) }
    val dataRepository = remember(scope) { CareerCompanyDataRepository(scope) }
    val spacing = LocalSpacing.current
    var companies by remember(scope) { mutableStateOf<List<CareerCompanyRow>?>(null) }
    var company by remember(scope) { mutableStateOf<CareerCompanyRow?>(null) }
    var companyQuery by remember(scope) { mutableStateOf("") }
    var dataQuery by remember(company?.id) { mutableStateOf("") }
    var rows by remember(company?.id, dataQuery) { mutableStateOf(emptyList<CareerCompanyDataItem>()) }
    var requestedOffset by remember(company?.id, dataQuery) { mutableIntStateOf(0) }
    var nextOffset by remember(company?.id, dataQuery) { mutableStateOf<Int?>(null) }
    var selected by remember(scope) { mutableStateOf(emptyList<CareerChatDataReference>()) }
    var retry by remember(scope) { mutableIntStateOf(0) }
    var loading by remember(company?.id, dataQuery) { mutableStateOf(true) }
    var error by remember(company?.id, dataQuery) { mutableStateOf<String?>(null) }

    LaunchedEffect(scope, company?.id, dataQuery, requestedOffset, retry) {
        val current = company
        loading = true
        error = null
        try {
            if (current == null) {
                if (companies == null) companies = companiesRepository.companies().companies
            } else {
                if (requestedOffset == 0 && dataQuery.isNotBlank()) delay(250)
                val page = dataRepository.list(current.id, dataQuery, requestedOffset)
                rows = (if (requestedOffset == 0) page.items else rows + page.items).distinctBy { it.id }
                nextOffset = page.next_offset?.takeIf { it > requestedOffset }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = if (current == null) careerError(failure) else careerCompanyDataError(failure)
        } finally {
            loading = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.85f)
                    .padding(horizontal = spacing.lg),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Text(stringResource(R.string.chat_attachment_company_data), style = MaterialTheme.typography.titleLarge)
            val current = company
            if (current != null) {
                TextButton(onClick = { company = null }) { Text("企業を選び直す") }
                Text(current.name, style = MaterialTheme.typography.titleMedium)
            }
            HermesTextField(
                value = if (current == null) companyQuery else dataQuery,
                onValueChange = { if (current == null) companyQuery = it else dataQuery = it },
                label = { Text(if (current == null) "企業を検索" else "資料を検索") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (current == null) {
                    val shown = companies.orEmpty().filter { it.name.contains(companyQuery.trim(), ignoreCase = true) }
                    items(shown, key = { it.id }) { row ->
                        ListItem(modifier = Modifier.clickable { company = row }) { Text(row.name) }
                    }
                    if (shown.isEmpty() && !loading && error == null) item { Text("該当する企業がありません。") }
                } else {
                    items(rows, key = { it.id }) { row ->
                        val ref = row.toChatDataReference(current.id, current.name)
                        val alreadyAttached = attached.any { it.key == ref.key }
                        val checked = alreadyAttached || selected.any { it.key == ref.key }
                        ListItem(
                            supportingContent = row.category.takeIf { it.isNotBlank() }?.let { { Text(it) } },
                            trailingContent = { Checkbox(checked, onCheckedChange = null, enabled = !alreadyAttached) },
                            modifier =
                                Modifier.toggleable(
                                    checked,
                                    enabled = !alreadyAttached,
                                    role = Role.Checkbox,
                                ) { select ->
                                    selected = if (select) selected + ref else selected.filterNot { it.key == ref.key }
                                },
                        ) { Text(row.title) }
                    }
                    if (rows.isEmpty() && !loading && error == null) item { Text("該当する資料がありません。") }
                    nextOffset?.takeIf { !loading && error == null }?.let { offset ->
                        item { TextButton(onClick = { requestedOffset = offset }) { Text("さらに表示") } }
                    }
                }
                if (loading) item { LoadingState() }
                error?.let { message ->
                    item {
                        InlineNotice(message, tone = NoticeTone.Error, actionLabel = "再試行", onAction = { retry++ })
                    }
                }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("キャンセル") }
                PrimaryPillButton(onClick = { onAttach(selected) }, enabled = selected.isNotEmpty()) {
                    Text("${selected.size}件を添付")
                }
            }
        }
    }
}
