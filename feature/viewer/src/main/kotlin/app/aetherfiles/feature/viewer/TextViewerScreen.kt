package app.aetherfiles.feature.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherBar
import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherCancelButton
import app.aetherfiles.core.designsystem.components.AetherCompactSearchField
import app.aetherfiles.core.designsystem.components.AetherDialog
import app.aetherfiles.core.designsystem.components.AetherErrorState
import app.aetherfiles.core.designsystem.components.AetherIconButton
import app.aetherfiles.core.designsystem.components.AetherProgressBar
import app.aetherfiles.core.designsystem.components.AetherTopBar
import app.aetherfiles.core.designsystem.components.centeredContentWidth
import app.aetherfiles.core.designsystem.components.rememberSyncedTextFieldState
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun TextViewerScreen(
    entry: FileEntry,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: TextViewerViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val palette = AetherTheme.palette
    val snackbarHostState = remember { SnackbarHostState() }
    var showSearch by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }

    var confirmDiscard by remember { mutableStateOf(false) }

    val closeFind = {
        showSearch = false
        findQuery = ""
    }
    val leave = { if (state.isDirty) confirmDiscard = true else onBack() }
    BackHandler(enabled = showSearch || state.isEditing || state.isDirty) {
        when {
            showSearch -> closeFind()
            state.isEditing -> viewModel.setEditing(false)
            else -> leave()
        }
    }

    if (confirmDiscard) {
        AetherDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard changes?", color = palette.inkPrimary) },
            text = { Text("Your edits to ${state.fileName} haven't been saved.", color = palette.inkSecondary) },
            confirmButton = {
                AetherButton(
                    onClick = {
                        confirmDiscard = false
                        viewModel.discardChanges()
                        onBack()
                    },
                ) { Text("Discard") }
            },
            dismissButton = { AetherCancelButton(onClick = { confirmDiscard = false }, label = "Keep editing") },
        )
    }

    LaunchedEffect(entry.reference.id) {
        viewModel.load(File(entry.reference.id))
    }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        try {
            snackbarHostState.showSnackbar(msg)
        } finally {
            viewModel.dismissMessage()
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.canvas,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (showSearch) {
                AetherBar {
                    AetherCompactSearchField(
                        value = findQuery,
                        onValueChange = { findQuery = it },
                        placeholder = "Find in file…",
                        modifier = Modifier.weight(1f).padding(start = AetherSpacing.xs),
                    )
                    AetherIconButton(Icons.Outlined.Close, "Close find", closeFind)
                }
            } else {
                AetherTopBar(
                    title = state.fileName.ifBlank { entry.name },
                    subtitle = buildString {
                        append(FileFormatters.formatBytes(state.sizeBytes ?: entry.sizeBytes))
                        if (state.isTruncated) append(" · Showing first 2 MB")
                        if (state.isDirty) append(" · Unsaved")
                    },
                    onBack = leave,
                    actions = {
                        if (!state.isLoading && state.error == null) {
                            if (state.isEditing) {
                                AetherIconButton(
                                    Icons.Outlined.Check,
                                    "Save",
                                    { if (!state.isSaving) viewModel.save() },
                                    tint = palette.accent,
                                )
                            } else {
                                if (state.isDirty) {
                                    AetherIconButton(
                                        Icons.Outlined.Check,
                                        "Save",
                                        { if (!state.isSaving) viewModel.save() },
                                        tint = palette.accent,
                                    )
                                }
                                if (state.isJson && state.prettyJson != null) {
                                    AetherIconButton(
                                        Icons.Outlined.Code,
                                        if (state.usePrettyJson) "Show raw JSON" else "Format JSON",
                                        viewModel::togglePrettyJson,
                                        tint = if (state.usePrettyJson) palette.accent else palette.inkPrimary,
                                    )
                                }
                                AetherIconButton(Icons.Outlined.Search, "Find in file", { showSearch = true })
                                if (!state.isTruncated) {
                                    AetherIconButton(Icons.Outlined.Edit, "Edit", { viewModel.setEditing(true) })
                                }
                            }
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(palette.canvas),
        ) {
            if (state.isLoading || state.isSaving) AetherProgressBar(fraction = null)
            when {
                state.isLoading -> Unit
                state.error != null -> AetherErrorState(title = "Couldn't read file", message = state.error.orEmpty())
                state.isEditing -> {
                    BasicTextField(
                        state = rememberSyncedTextFieldState(state.content, viewModel::updateContent),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = palette.inkPrimary,
                            fontFamily = if (state.isCodeOrStructured) FontFamily.Monospace else FontFamily.Default,
                            lineHeight = 20.sp,
                        ),
                        cursorBrush = SolidColor(palette.accent),
                        modifier = Modifier
                            .fillMaxSize()
                            .imePadding()
                            .padding(AetherSpacing.md),
                    )
                }
                else -> {
                    val displayed = state.displayedText
                    val lines by produceState(initialValue = emptyList<String>(), displayed) {
                        value = withContext(Dispatchers.Default) { TextLines.splitForDisplay(displayed) }
                    }
                    var activeQuery by remember { mutableStateOf("") }
                    LaunchedEffect(findQuery) {
                        val query = if (findQuery.isBlank()) "" else findQuery
                        if (query.isNotEmpty()) delay(FIND_DEBOUNCE_MS)
                        activeQuery = query
                    }
                    val found by produceState(initialValue = "" to emptyMap<Int, IntArray>(), lines, activeQuery) {
                        value = activeQuery to withContext(Dispatchers.Default) { TextLines.findMatches(lines, activeQuery) }
                    }
                    val (matchedQuery, matches) = found
                    val markdown = state.isMarkdown && activeQuery.isEmpty()
                    val textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = palette.inkPrimary,
                        fontFamily = if (state.isCodeOrStructured) FontFamily.Monospace else FontFamily.Default,
                        lineHeight = 20.sp,
                    )
                    SelectionContainer {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(AetherSpacing.md),
                        ) {
                            items(lines.size) { index ->
                                val line = lines[index]
                                val starts = matches[index]
                                val annotated = remember(line, starts, matchedQuery, markdown) {
                                    buildLineText(
                                        line = line,
                                        matchStarts = starts,
                                        matchLength = matchedQuery.length,
                                        isMarkdown = markdown,
                                        highlightColor = palette.accentSubtle,
                                        accentColor = palette.accent,
                                    )
                                }
                                Text(text = annotated, style = textStyle, modifier = Modifier.centeredContentWidth())
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val FIND_DEBOUNCE_MS = 200L

private fun buildLineText(
    line: String,
    matchStarts: IntArray?,
    matchLength: Int,
    isMarkdown: Boolean,
    highlightColor: Color,
    accentColor: Color,
): AnnotatedString {
    if (matchStarts != null && matchLength > 0) {
        return buildAnnotatedString {
            append(line)
            matchStarts.forEach { start ->
                if (start < line.length) {
                    addStyle(
                        SpanStyle(background = highlightColor, fontWeight = FontWeight.SemiBold),
                        start,
                        (start + matchLength).coerceAtMost(line.length),
                    )
                }
            }
        }
    }
    if (!isMarkdown) return AnnotatedString(line)
    return buildAnnotatedString {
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
