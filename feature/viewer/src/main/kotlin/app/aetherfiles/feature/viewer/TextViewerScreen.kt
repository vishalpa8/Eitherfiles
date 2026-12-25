package app.aetherfiles.feature.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherCompactSearchField
import app.aetherfiles.core.designsystem.components.AetherErrorState
import app.aetherfiles.core.designsystem.components.AetherLoadingState
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import java.io.File

@Composable
fun TextViewerScreen(
    entry: FileEntry,
    onBack: () -> Unit,
    onOpenExternal: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: TextViewerViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val palette = AetherTheme.palette
    val snackbarHostState = remember { SnackbarHostState() }
    var showSearch by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }

    BackHandler {
        when {
            showSearch -> {
                showSearch = false
                findQuery = ""
            }
            state.isEditing -> viewModel.setEditing(false)
            else -> onBack()
        }
    }

    LaunchedEffect(entry.reference.id) {
        viewModel.load(File(entry.reference.id))
    }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.dismissMessage()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.canvas,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Surface(color = palette.surfacePrimary) {
                if (showSearch) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = AetherSpacing.xs, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AetherCompactSearchField(
                            value = findQuery,
                            onValueChange = { findQuery = it },
                            placeholder = "Find in file…",
                            modifier = Modifier.weight(1f).padding(start = 6.dp),
                        )
                        IconButton(onClick = { showSearch = false; findQuery = "" }) {
                            Icon(Icons.Outlined.Close, "Close find", tint = palette.inkPrimary)
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = AetherSpacing.xs, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = palette.inkPrimary)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = state.fileName.ifBlank { entry.name },
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildString {
                                    append(FileFormatters.formatBytes(entry.sizeBytes))
                                    if (state.isTruncated) append(" · Showing first 2 MB")
                                    if (state.isDirty) append(" · Unsaved")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                                maxLines = 1,
                            )
                        }
                        if (!state.isLoading && state.error == null) {
                            if (state.isEditing) {
                                IconButton(onClick = viewModel::save) {
                                    Icon(Icons.Outlined.Check, "Save", tint = palette.accent)
                                }
                            } else {
                                if (state.isJson && state.prettyJson != null) {
                                    IconButton(onClick = viewModel::togglePrettyJson) {
                                        Icon(
                                            Icons.Outlined.Code,
                                            contentDescription = "Format JSON",
                                            tint = if (state.usePrettyJson) palette.accent else palette.inkPrimary,
                                        )
                                    }
                                }
                                IconButton(onClick = { showSearch = true }) {
                                    Icon(Icons.Outlined.Search, "Find", tint = palette.inkPrimary)
                                }
                                if (!state.isTruncated) {
                                    IconButton(onClick = { viewModel.setEditing(true) }) {
                                        Icon(Icons.Outlined.Edit, "Edit", tint = palette.inkPrimary)
                                    }
                                }
                                IconButton(onClick = onOpenExternal) {
                                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, "Open with…", tint = palette.inkPrimary)
                                }
                            }
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(palette.canvas),
        ) {
            when {
                state.isLoading -> AetherLoadingState("Opening file…")
                state.error != null -> AetherErrorState(title = "Couldn't read file", message = state.error.orEmpty())
                state.isEditing -> {
                    BasicTextField(
                        value = state.content,
                        onValueChange = viewModel::updateContent,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = palette.inkPrimary,
                            fontFamily = if (state.isCodeOrStructured) FontFamily.Monospace else FontFamily.Default,
                            lineHeight = 20.sp,
                        ),
                        cursorBrush = SolidColor(palette.accent),
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(AetherSpacing.md),
                    )
                }
                else -> {
                    val displayed = state.displayedText
                    val scrollState = rememberScrollState()
                    val annotated = remember(displayed, findQuery, state.isMarkdown) {
                        buildDisplayText(
                            raw = displayed,
                            query = findQuery,
                            isMarkdown = state.isMarkdown && findQuery.isBlank(),
                            highlightColor = palette.accentSubtle,
                            accentColor = palette.accent,
                        )
                    }
                    SelectionContainer {
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = palette.inkPrimary,
                                fontFamily = if (state.isCodeOrStructured) FontFamily.Monospace else FontFamily.Default,
                                lineHeight = 20.sp,
                            ),
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(scrollState)
                                .padding(AetherSpacing.md),
                        )
                    }
                }
            }
        }
    }
}

private fun buildDisplayText(
    raw: String,
    query: String,
    isMarkdown: Boolean,
    highlightColor: androidx.compose.ui.graphics.Color,
    accentColor: androidx.compose.ui.graphics.Color,
) = buildAnnotatedString {
    if (query.isNotBlank()) {
        val needle = query.lowercase()
        val hay = raw.lowercase()
        var cursor = 0
        while (cursor < raw.length) {
            val idx = hay.indexOf(needle, cursor)
            if (idx < 0) {
                append(raw.substring(cursor))
                break
            }
            append(raw.substring(cursor, idx))
            withStyle(SpanStyle(background = highlightColor, fontWeight = FontWeight.SemiBold)) {
                append(raw.substring(idx, idx + query.length))
            }
            cursor = idx + query.length
        }
        return@buildAnnotatedString
    }
    if (!isMarkdown) {
        append(raw)
        return@buildAnnotatedString
    }
    raw.lines().forEachIndexed { idx, line ->
        if (idx > 0) append('\n')
        when {
            line.startsWith("# ") -> withStyle(SpanStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold)) {
                append(line.removePrefix("# "))
            }
            line.startsWith("## ") -> withStyle(SpanStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold)) {
                append(line.removePrefix("## "))
            }
            line.startsWith("### ") -> withStyle(SpanStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = accentColor)) {
                append(line.removePrefix("### "))
            }
            line.startsWith("- ") || line.startsWith("* ") -> {
                append("• ")
                append(line.drop(2))
            }
            else -> append(line)
        }
    }
}
