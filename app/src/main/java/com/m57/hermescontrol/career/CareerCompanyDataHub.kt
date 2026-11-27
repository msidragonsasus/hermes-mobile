package com.m57.hermescontrol.career

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import com.m57.hermescontrol.NavigationController
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.CompactListRow
import com.m57.hermescontrol.ui.common.EmptyState
import com.m57.hermescontrol.ui.common.HermesTextField
import com.m57.hermescontrol.ui.common.InlineNotice
import com.m57.hermescontrol.ui.common.LoadingState
import com.m57.hermescontrol.ui.common.NoticeTone
import com.m57.hermescontrol.ui.common.SearchBar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import retrofit2.HttpException

@Composable
internal fun CareerCompanyDataHub(
    companyId: String,
    companyName: String,
    listState: LazyListState,
    legacyNotes: @Composable () -> Unit,
) {
    val scope = careerScope()
    val repository = remember(scope) { CareerCompanyDataRepository(scope) }
    val spacing = LocalSpacing.current
    val coroutine = rememberCoroutineScope()
    var query by rememberSaveable(scope, companyId) { mutableStateOf("") }
    var refresh by remember(scope, companyId) { mutableIntStateOf(0) }
    var rows by remember(scope, companyId, query) { mutableStateOf(emptyList<CareerCompanyDataItem>()) }
    var next by remember(scope, companyId, query) { mutableStateOf<Int?>(null) }
    var offset by remember(scope, companyId, query) { mutableIntStateOf(0) }
    var attempt by remember(scope, companyId) { mutableIntStateOf(0) }
    var loading by remember(scope, companyId, query) { mutableStateOf(true) }
    var listError by remember(scope, companyId, query) { mutableStateOf<String?>(null) }
    var selected by remember(scope, companyId) { mutableStateOf<String?>(null) }
    var editing by remember(scope, companyId) { mutableStateOf<CareerCompanyDataDraft?>(null) }
    var showLegacy by rememberSaveable(scope, companyId) { mutableStateOf(false) }

    fun reload() {
        offset = 0
        refresh++
    }

    LaunchedEffect(repository, companyId, query, refresh, offset, attempt) {
        loading = true
        listError = null
        if (offset == 0) next = null
        try {
            if (offset == 0 && query.isNotEmpty()) delay(250)
            val page = repository.list(companyId, query, offset)
            rows = if (offset == 0) page.items else (rows + page.items).distinctBy { it.id }
            next = page.next_offset
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            listError = careerCompanyDataError(error)
        } finally {
            loading = false
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag("company_page_4"),
        contentPadding = PaddingValues(spacing.md),
        verticalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        item {
            SearchBar(query, { query = it.take(200) }, Modifier.fillMaxWidth(), placeholder = "資料を検索")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                TextButton(onClick = { editing = CareerCompanyDataDraft() }, shapes = ButtonDefaults.shapes()) {
                    Text("資料を追加")
                }
                TextButton(onClick = { reload() }, enabled = !loading, shapes = ButtonDefaults.shapes()) { Text("更新") }
            }
        }
        if (listError != null) {
            item {
                InlineNotice(
                    listError.orEmpty(),
                    tone = NoticeTone.Error,
                    actionLabel = "再試行",
                    onAction = { attempt++ },
                )
            }
        }
        items(rows, key = { it.id }) { item ->
            CompactListRow(onClick = { selected = item.id }) {
                Text(item.title, style = MaterialTheme.typography.titleSmall)
                Text(
                    item.badges(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    item.preview,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(careerDisplayTime(item.updated_at), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (loading) {
            item { LoadingState() }
        } else if (listError == null) {
            if (rows.isEmpty()) item { EmptyState(if (query.isBlank()) "保存した資料はありません" else "一致する資料はありません") }
            next?.let { page ->
                item { TextButton(onClick = { offset = page }, shapes = ButtonDefaults.shapes()) { Text("さらに表示") } }
            }
        }
        item {
            TextButton(onClick = { showLegacy = !showLegacy }, shapes = ButtonDefaults.shapes()) {
                Text(if (showLegacy) "企業メモを閉じる" else "既存の企業メモ")
            }
            if (showLegacy) legacyNotes()
        }
    }

    selected?.let { id ->
        CareerCompanyDataReader(
            repository = repository,
            companyId = companyId,
            companyName = companyName,
            itemId = id,
            onDismiss = { selected = null },
            onEdit = { item ->
                selected = null
                editing = CareerCompanyDataDraft(item)
            },
            onDelete = {
                selected = null
                reload()
            },
        )
    }
    editing?.let { initial ->
        CareerCompanyDataEditor(
            initial,
            onDismiss = { editing = null },
            save = { repository.save(companyId, it) },
            loadLatest = if (initial.version != null) ({ repository.get(companyId, initial.id) }) else null,
            onSaved = {
                editing = null
                reload()
            },
        )
    }
}

private fun CareerCompanyDataItem.badges(): String {
    val label =
        when (source) {
            "mypage" -> "マイページ"
            "agent" -> "エージェント"
            else -> "メモ"
        }
    return (listOfNotNull(category.takeIf { it.isNotBlank() }, label) + tags).distinct().joinToString(" · ")
}

@Composable
private fun CareerCompanyDataReader(
    repository: CareerCompanyDataRepository,
    companyId: String,
    companyName: String,
    itemId: String,
    onDismiss: () -> Unit,
    onEdit: (CareerCompanyDataItem) -> Unit,
    onDelete: () -> Unit,
) {
    var item by remember(repository, itemId) { mutableStateOf<CareerCompanyDataItem?>(null) }
    var error by remember(repository, itemId) { mutableStateOf<String?>(null) }
    var reload by remember(repository, itemId) { mutableIntStateOf(0) }
    var confirming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var openingChat by remember { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    val coroutine = rememberCoroutineScope()
    val spacing = LocalSpacing.current
    LaunchedEffect(repository, companyId, itemId, reload) {
        item = null
        error = null
        try {
            item = repository.get(companyId, itemId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = careerCompanyDataError(failure)
        }
    }
    val current = item
    AlertDialog(
        onDismissRequest = { if (!deleting) onDismiss() },
        title = { Text(current?.title ?: "資料") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                error?.let { InlineNotice(it, tone = NoticeTone.Error, actionLabel = "再読込", onAction = { reload++ }) }
                if (current == null && error == null) LoadingState()
                current?.let { entry ->
                    Text(entry.badges(), style = MaterialTheme.typography.labelMedium)
                    Text("更新 ${careerDisplayTime(entry.updated_at)}", style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                        CompanyCopyButton(entry.body, "本文をコピー")
                        TextButton(
                            enabled = !openingChat && !deleting,
                            onClick = {
                                openingChat = true
                                coroutine.launch {
                                    try {
                                        val ref = entry.toChatDataReference(companyId, companyName)
                                        if (NavigationController.openChatWithCompanyDataRefs(listOf(ref))) {
                                            onDismiss()
                                        } else {
                                            error = "メインチャットを開けませんでした。"
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        error = "メインチャットを開けませんでした。"
                                    } finally {
                                        openingChat = false
                                    }
                                }
                            },
                        ) {
                            Text("メインチャットで使う")
                        }
                        if (careerCompanyDataSourceUrl(entry.source_url, false) != null) {
                            TextButton(onClick = { uri.openUri(entry.source_url) }) { Text("出典を開く") }
                        }
                        TextButton(onClick = { confirming = true }, enabled = !deleting) { Text("削除") }
                    }
                    SelectionContainer { Text(entry.body) }
                }
            }
        },
        confirmButton = {
            if (current != null) {
                TextButton(
                    onClick = { onEdit(current) },
                    enabled = !deleting,
                    shapes = ButtonDefaults.shapes(),
                ) { Text("編集") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !deleting, shapes = ButtonDefaults.shapes()) { Text("閉じる") }
        },
    )
    if (confirming && current != null) {
        AlertDialog(
            onDismissRequest = { if (!deleting) confirming = false },
            title = { Text("この資料を削除しますか？") },
            text = { Text(current.title) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = true
                    coroutine.launch {
                        try {
                            repository.delete(companyId, current)
                            onDelete()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            error = careerCompanyDataError(failure)
                            confirming = false
                        } finally {
                            deleting = false
                        }
                    }
                }, enabled = !deleting) { Text(if (deleting) "削除中…" else "削除する") }
            },
            dismissButton = { TextButton(onClick = { confirming = false }, enabled = !deleting) { Text("キャンセル") } },
        )
    }
}

@Composable
internal fun CareerCompanyDataEditor(
    initial: CareerCompanyDataDraft,
    onDismiss: () -> Unit,
    save: suspend (CareerCompanyDataDraft) -> CareerCompanyDataItem,
    loadLatest: (suspend () -> CareerCompanyDataItem)? = null,
    onSaved: (CareerCompanyDataItem) -> Unit,
) {
    var draft by remember(initial) { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var conflict by remember { mutableStateOf(false) }
    var latest by remember { mutableStateOf<CareerCompanyDataItem?>(null) }
    val coroutine = rememberCoroutineScope()
    val spacing = LocalSpacing.current
    val validation = draft.validation()
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = {
            Text(
                if (initial.version != null) {
                    "資料を編集"
                } else if (initial.excerpt) {
                    "ページを保存"
                } else {
                    "資料を追加"
                },
            )
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                if (initial.excerpt && initial.version == null) Text("共有する本文と出典を確認して、企業のデータ置き場に保存します。")
                HermesTextField(
                    draft.title,
                    { draft = draft.copy(title = it) },
                    Modifier.fillMaxWidth(),
                    label = { Text("タイトル") },
                    singleLine = true,
                    enabled = !saving,
                )
                HermesTextField(
                    draft.category,
                    { draft = draft.copy(category = it) },
                    Modifier.fillMaxWidth(),
                    label = { Text("分類（任意）") },
                    singleLine = true,
                    enabled = !saving,
                )
                HermesTextField(
                    draft.tags,
                    { draft = draft.copy(tags = it) },
                    Modifier.fillMaxWidth(),
                    label = { Text("タグ（読点区切り、任意）") },
                    singleLine = true,
                    enabled = !saving,
                )
                HermesTextField(
                    draft.sourceUrl,
                    { draft = draft.copy(sourceUrl = it) },
                    Modifier.fillMaxWidth(),
                    label = { Text("出典URL") },
                    singleLine = true,
                    enabled = !saving,
                )
                HermesTextField(
                    draft.body,
                    { draft = draft.copy(body = it) },
                    Modifier.fillMaxWidth(),
                    label = { Text("本文") },
                    minLines = 5,
                    maxLines = 12,
                    enabled = !saving,
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (conflict && loadLatest != null) {
                    TextButton(onClick = {
                        saving = true
                        coroutine.launch {
                            try {
                                latest = loadLatest()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                error = careerCompanyDataError(failure)
                            } finally {
                                saving = false
                            }
                        }
                    }, enabled = !saving) { Text("最新版を確認") }
                }
                latest?.let { current ->
                    Text("最新版　${current.title}", style = MaterialTheme.typography.titleSmall)
                    Text(current.badges())
                    if (current.source_url.isNotBlank()) Text(current.source_url)
                    SelectionContainer { Text(current.body) }
                    TextButton(onClick = {
                        draft = draft.copy(version = current.version)
                        error = null
                        conflict = false
                        latest = null
                    }, enabled = !saving) { Text("自分の編集を保持して続ける") }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                error = validation
                if (validation != null) return@Button
                saving = true
                coroutine.launch {
                    try {
                        onSaved(save(draft))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        val code = (failure as? HttpException)?.takeIf { it.code() == 409 }?.let(::careerErrorCode)
                        conflict = draft.version != null && code == "version_conflict"
                        error =
                            when (code) {
                                "version_conflict" -> "別の画面やエージェントで更新されました。最新版を確認してください。"
                                "company_data_busy" -> "資料を更新中です。少し待ってから再試行してください。"
                                else -> careerCompanyDataError(failure)
                            }
                    } finally {
                        saving = false
                    }
                }
            }, enabled = !saving && !conflict, shapes = ButtonDefaults.shapes()) { Text(if (saving) "処理中…" else "保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text("キャンセル") } },
    )
}
