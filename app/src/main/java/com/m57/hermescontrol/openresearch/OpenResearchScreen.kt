package com.m57.hermescontrol.openresearch

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.m57.hermescontrol.NavigationController
import com.m57.hermescontrol.R
import com.m57.hermescontrol.pcpower.PcPowerScreenKey
import com.m57.hermescontrol.theme.LocalHermesStatusColors
import com.m57.hermescontrol.theme.LocalSpacing
import com.m57.hermescontrol.ui.common.HermesScaffold
import com.m57.hermescontrol.ui.common.HermesTextField
import com.m57.hermescontrol.ui.common.NavIcon

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun OpenResearchScreen() {
    val context = LocalContext.current
    val store = remember(context) { OpenResearchStore(context) }
    var config by remember(store) { mutableStateOf(store.load()) }
    var urlInput by rememberSaveable { mutableStateOf(config.url) }
    var urlError by remember { mutableStateOf<OpenResearchUrlError?>(null) }
    var showConfigDialog by rememberSaveable { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var webState by remember { mutableStateOf(OpenResearchWebState()) }
    var loadError by remember { mutableStateOf<OpenResearchLoadErrorKind?>(null) }
    var sessionEpoch by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<OpenResearchWebView?>(null) }
    var pendingFileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }

    val policy = remember(config.url) { OpenResearchPolicy.create(config.url) }

    val filePickerLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = pendingFileCallback
            pendingFileCallback = null
            val uris =
                if (result.resultCode == Activity.RESULT_OK) {
                    WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
                } else {
                    null
                }
            callback?.onReceiveValue(uris)
        }

    DisposableEffect(Unit) {
        onDispose {
            pendingFileCallback?.onReceiveValue(null)
            pendingFileCallback = null
            webViewRef?.dispose()
            webViewRef = null
        }
    }

    BackHandler(enabled = policy != null && webState.canGoBack) {
        webViewRef?.goBack()
    }

    fun openExternal(url: String) {
        val intent =
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        runCatching { context.startActivity(intent) }
    }

    fun saveEndpoint(raw: String): Boolean =
        when (val result = OpenResearchPolicy.validateUrl(raw)) {
            is OpenResearchUrlResult.Valid -> {
                val normalized = result.url.toString().removeSuffix("/")
                store.saveUrl(normalized)
                config = config.copy(url = normalized)
                urlInput = normalized
                urlError = null
                loadError = null
                sessionEpoch++
                true
            }

            is OpenResearchUrlResult.Invalid -> {
                urlError = result.reason
                false
            }
        }

    HermesScaffold(
        title = {
            Column {
                Text(
                    text = stringResource(R.string.apps_openresearch),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle =
                    when {
                        webState.inCloudflareAuth -> stringResource(R.string.openresearch_cf_auth_subtitle)
                        policy != null -> policy.displayOrigin.removePrefix("https://").removePrefix("http://")
                        else -> stringResource(R.string.openresearch_placeholder_subtitle)
                    }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        navigationIcon = NavIcon.Back { NavigationController.goBack() },
        drawerGesturesEnabled = false,
        showShellMenu = false,
        topBarHeight = 52.dp,
        actions = {
            if (policy != null) {
                IconButton(
                    onClick = {
                        loadError = null
                        val active = webViewRef
                        if (active != null) {
                            active.reload()
                        } else {
                            sessionEpoch++
                        }
                    },
                    modifier = Modifier.testTag("openresearch_reload"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.openresearch_reload),
                    )
                }
            }
            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.testTag("openresearch_menu"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.MoreVert,
                        contentDescription = stringResource(R.string.openresearch_more_actions),
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    if (policy != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.openresearch_go_back)) },
                            enabled = webState.canGoBack,
                            onClick = {
                                menuExpanded = false
                                webViewRef?.goBack()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.openresearch_go_forward)) },
                            enabled = webState.canGoForward,
                            onClick = {
                                menuExpanded = false
                                webViewRef?.goForward()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(
                                        if (config.desktopMode) {
                                            R.string.openresearch_switch_mobile_view
                                        } else {
                                            R.string.openresearch_switch_desktop_view
                                        },
                                    ),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                val next = !config.desktopMode
                                store.saveDesktopMode(next)
                                config = config.copy(desktopMode = next)
                                webViewRef?.applyDesktopMode(next, reloadAfter = true)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.openresearch_change_url)) },
                            onClick = {
                                menuExpanded = false
                                urlInput = config.url
                                urlError = null
                                showConfigDialog = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.openresearch_open_in_browser)) },
                            onClick = {
                                menuExpanded = false
                                openExternal(webState.currentUrl ?: policy.baseUrl.toString())
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.openresearch_clear_session)) },
                            onClick = {
                                menuExpanded = false
                                loadError = null
                                webViewRef?.clearSessionAndReload()
                            },
                        )
                        HorizontalDivider()
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.openresearch_open_pc_power)) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.PowerSettingsNew,
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            NavigationController.navigateTo(PcPowerScreenKey)
                        },
                    )
                }
            }
        },
    ) {
        if (policy == null) {
            OpenResearchSetupContent(
                urlInput = urlInput,
                error = urlError,
                onUrlChange = {
                    urlInput = it
                    urlError = null
                },
                onSave = { saveEndpoint(urlInput) },
                onOpenPcPower = { NavigationController.navigateTo(PcPowerScreenKey) },
            )
        } else {
            Box(modifier = Modifier.fillMaxSize().imePadding()) {
                key(policy.baseUrl.toString(), sessionEpoch) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize().testTag("openresearch_webview"),
                        factory = { viewContext ->
                            val container =
                                FrameLayout(viewContext).apply {
                                    layoutParams =
                                        ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                        )
                                }
                            val created =
                                OpenResearchWebView(
                                    context = viewContext,
                                    policy = policy,
                                    onStateChanged = { webState = it },
                                    onError = { loadError = it },
                                    onOpenExternalUrl = { external -> openExternal(external) },
                                    onChooseFile = { callback, params ->
                                        pendingFileCallback?.onReceiveValue(null)
                                        pendingFileCallback = callback
                                        val intent =
                                            runCatching { params.createIntent() }.getOrNull()
                                        if (intent != null) {
                                            runCatching { filePickerLauncher.launch(intent) }
                                                .onFailure {
                                                    pendingFileCallback?.onReceiveValue(null)
                                                    pendingFileCallback = null
                                                }.isSuccess
                                        } else {
                                            pendingFileCallback?.onReceiveValue(null)
                                            pendingFileCallback = null
                                            false
                                        }
                                    },
                                )
                            container.addView(
                                created,
                                FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                ),
                            )
                            webViewRef?.dispose()
                            webViewRef = created
                            created.loadEntry(config.desktopMode)
                            container
                        },
                        onRelease = { container ->
                            val child = container.getChildAt(0) as? OpenResearchWebView
                            if (child != null) {
                                if (webViewRef === child) {
                                    webViewRef = null
                                }
                                child.dispose()
                            }
                        },
                    )
                }

                if (webState.isLoading && webState.progress in 1..99) {
                    LinearProgressIndicator(
                        progress = { webState.progress / 100f },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter),
                    )
                }

                loadError?.let { errorKind ->
                    OpenResearchErrorOverlay(
                        kind = errorKind,
                        onRetry = {
                            loadError = null
                            if (errorKind == OpenResearchLoadErrorKind.RENDERER_CRASHED) {
                                sessionEpoch++
                            } else {
                                webViewRef?.loadEntry(config.desktopMode) ?: run { sessionEpoch++ }
                            }
                        },
                        onEditUrl = {
                            urlInput = config.url
                            urlError = null
                            showConfigDialog = true
                        },
                        onOpenPcPower = { NavigationController.navigateTo(PcPowerScreenKey) },
                    )
                }
            }
        }
    }

    if (showConfigDialog) {
        AlertDialog(
            onDismissRequest = { showConfigDialog = false },
            title = { Text(stringResource(R.string.openresearch_change_url)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(LocalSpacing.current.sm)) {
                    HermesTextField(
                        value = urlInput,
                        onValueChange = {
                            urlInput = it
                            urlError = null
                        },
                        label = { Text(stringResource(R.string.openresearch_url_label)) },
                        placeholder = { Text(stringResource(R.string.openresearch_url_placeholder)) },
                        singleLine = true,
                        isError = urlError != null,
                        supportingText =
                            urlError?.let { reason ->
                                { Text(urlErrorText(reason)) }
                            },
                        keyboardOptions =
                            KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Done,
                            ),
                        keyboardActions =
                            KeyboardActions(
                                onDone = {
                                    if (saveEndpoint(urlInput)) {
                                        showConfigDialog = false
                                    }
                                },
                            ),
                        modifier = Modifier.fillMaxWidth().testTag("openresearch_url_dialog_input"),
                    )
                    Text(
                        text = stringResource(R.string.openresearch_cf_access_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (saveEndpoint(urlInput)) {
                            showConfigDialog = false
                        }
                    },
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(stringResource(R.string.openresearch_save_and_open))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showConfigDialog = false },
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(stringResource(R.string.openresearch_cancel))
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OpenResearchSetupContent(
    urlInput: String,
    error: OpenResearchUrlError?,
    onUrlChange: (String) -> Unit,
    onSave: () -> Unit,
    onOpenPcPower: () -> Unit,
) {
    val spacing = LocalSpacing.current
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.lg, vertical = spacing.xl)
                .testTag("openresearch_setup"),
        verticalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        Text(
            text = stringResource(R.string.openresearch_setup_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.openresearch_setup_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(spacing.xs))
        HermesTextField(
            value = urlInput,
            onValueChange = onUrlChange,
            label = { Text(stringResource(R.string.openresearch_url_label)) },
            placeholder = { Text(stringResource(R.string.openresearch_url_placeholder)) },
            singleLine = true,
            isError = error != null,
            supportingText =
                error?.let { reason ->
                    { Text(urlErrorText(reason)) }
                },
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                ),
            keyboardActions = KeyboardActions(onGo = { onSave() }),
            modifier = Modifier.fillMaxWidth().testTag("openresearch_url_input"),
        )
        Text(
            text = stringResource(R.string.openresearch_cf_access_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(spacing.xs))
        Button(
            onClick = onSave,
            modifier = Modifier.fillMaxWidth().testTag("openresearch_connect_button"),
            shapes = ButtonDefaults.shapes(),
        ) {
            Text(stringResource(R.string.openresearch_save_and_open))
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = spacing.sm))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.openresearch_ryzen_sleep_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onOpenPcPower,
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(stringResource(R.string.openresearch_open_pc_power))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OpenResearchErrorOverlay(
    kind: OpenResearchLoadErrorKind,
    onRetry: () -> Unit,
    onEditUrl: () -> Unit,
    onOpenPcPower: () -> Unit,
) {
    val spacing = LocalSpacing.current
    val statusColors = LocalHermesStatusColors.current
    Surface(
        modifier = Modifier.fillMaxSize().testTag("openresearch_error_overlay"),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = spacing.lg, vertical = spacing.xl),
            verticalArrangement = Arrangement.spacedBy(spacing.md, Alignment.CenterVertically),
        ) {
            Text(
                text =
                    stringResource(
                        when (kind) {
                            OpenResearchLoadErrorKind.UNREACHABLE -> R.string.openresearch_error_unreachable_title
                            OpenResearchLoadErrorKind.UPSTREAM_GATEWAY -> R.string.openresearch_error_gateway_title
                            OpenResearchLoadErrorKind.TLS_ERROR -> R.string.openresearch_error_tls_title
                            OpenResearchLoadErrorKind.RENDERER_CRASHED -> R.string.openresearch_error_renderer_title
                        },
                    ),
                style = MaterialTheme.typography.titleMedium,
                color = statusColors.error,
            )
            Text(
                text =
                    stringResource(
                        when (kind) {
                            OpenResearchLoadErrorKind.UNREACHABLE -> R.string.openresearch_error_unreachable_body
                            OpenResearchLoadErrorKind.UPSTREAM_GATEWAY -> R.string.openresearch_error_gateway_body
                            OpenResearchLoadErrorKind.TLS_ERROR -> R.string.openresearch_error_tls_body
                            OpenResearchLoadErrorKind.RENDERER_CRASHED -> R.string.openresearch_error_renderer_body
                        },
                    ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onRetry,
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(stringResource(R.string.openresearch_retry))
                }
                TextButton(
                    onClick = onOpenPcPower,
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(stringResource(R.string.openresearch_open_pc_power))
                }
                TextButton(
                    onClick = onEditUrl,
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(stringResource(R.string.openresearch_change_url))
                }
            }
        }
    }
}

@Composable
private fun urlErrorText(reason: OpenResearchUrlError): String =
    stringResource(
        when (reason) {
            OpenResearchUrlError.BLANK -> R.string.openresearch_error_url_blank
            OpenResearchUrlError.INVALID_URL -> R.string.openresearch_error_url_invalid
            OpenResearchUrlError.CREDENTIALS_NOT_ALLOWED -> R.string.openresearch_error_url_credentials
            OpenResearchUrlError.HTTPS_REQUIRED -> R.string.openresearch_error_url_https_required
        },
    )
