package asia.nana7mi.arirang.selfcheck.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import asia.nana7mi.arirang.selfcheck.R
import asia.nana7mi.arirang.selfcheck.checker.Check
import asia.nana7mi.arirang.selfcheck.model.CheckState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelfCheckScreen(
    state: SelfCheckUiState,
    onRun: () -> Unit,
    onToggleLive: (Check) -> Unit,
    onExport: (List<Check>) -> Unit,
    onCopyText: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val overviewListState = rememberLazyListState()

    var selectedTitleRes by rememberSaveable { mutableStateOf<Int?>(null) }
    var showExportDialog by remember { mutableStateOf(false) }

    val answeredSections = remember(state.sections) { state.sections.filter { it.result != null } }
    val groupedSections = remember(state.sections) {
        CheckCategory.entries.mapNotNull { category ->
            val items = state.sections.filter { categoryForCheck(it.check) == category }
            if (items.isEmpty()) null else category to items
        }
    }

    val copyWithFeedback: (String) -> Unit = { text ->
        onCopyText(text)
        scope.launch {
            snackbarHostState.showSnackbar(context.getString(R.string.self_check_copied))
        }
    }

    if (showExportDialog && answeredSections.isNotEmpty()) {
        ExportSectionsDialog(
            sections = answeredSections,
            onDismiss = { showExportDialog = false },
            onConfirm = { picked ->
                showExportDialog = false
                if (picked.isNotEmpty()) onExport(picked)
            },
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isTwoPane = maxWidth >= 720.dp
        val activeSection = state.sections.firstOrNull { it.check.titleRes == selectedTitleRes }
            ?: if (isTwoPane) state.sections.firstOrNull() else null

        if (isTwoPane) {
            TwoPaneSelfCheck(
                state = state,
                groupedSections = groupedSections,
                overviewListState = overviewListState,
                activeSection = activeSection,
                canExport = answeredSections.isNotEmpty(),
                snackbarHostState = snackbarHostState,
                onSelectSection = { selectedTitleRes = it.check.titleRes },
                onRun = onRun,
                onExportClick = { showExportDialog = true },
                onToggleLive = onToggleLive,
                onCopyText = copyWithFeedback,
            )
        } else {
            BackHandler(enabled = activeSection != null) {
                selectedTitleRes = null
            }

            AnimatedContent(
                targetState = activeSection?.check?.titleRes,
                transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) },
                label = "self_check_route",
            ) { currentTitleRes ->
                val detailSection = state.sections.firstOrNull { it.check.titleRes == currentTitleRes }
                if (detailSection == null) {
                    OverviewScaffold(
                        state = state,
                        groupedSections = groupedSections,
                        listState = overviewListState,
                        canExport = answeredSections.isNotEmpty(),
                        snackbarHostState = snackbarHostState,
                        onSelectSection = { selectedTitleRes = it.check.titleRes },
                        onRun = onRun,
                        onExportClick = { showExportDialog = true },
                    )
                } else {
                    DetailScaffold(
                        section = detailSection,
                        running = state.running,
                        snackbarHostState = snackbarHostState,
                        onBack = { selectedTitleRes = null },
                        onToggleLive = { onToggleLive(detailSection.check) },
                        onCopyText = copyWithFeedback,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OverviewScaffold(
    state: SelfCheckUiState,
    groupedSections: List<Pair<CheckCategory, List<SectionState>>>,
    listState: LazyListState,
    canExport: Boolean,
    snackbarHostState: SnackbarHostState,
    onSelectSection: (SectionState) -> Unit,
    onRun: () -> Unit,
    onExportClick: () -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(stringResource(R.string.self_check_title)) },
                actions = {
                    IconButton(onClick = onExportClick, enabled = canExport) {
                        Icon(
                            imageVector = Icons.Default.FileDownload,
                            contentDescription = stringResource(R.string.action_export),
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        OverviewListContent(
            state = state,
            groupedSections = groupedSections,
            listState = listState,
            selectedTitleRes = null,
            onSelectSection = onSelectSection,
            onRun = onRun,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailScaffold(
    section: SectionState,
    running: Boolean,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onToggleLive: () -> Unit,
    onCopyText: (String) -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val rawContent = section.result?.content.orEmpty()

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = stringResource(section.check.titleRes),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.self_check_back),
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { onCopyText(rawContent) },
                        enabled = rawContent.isNotBlank(),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = stringResource(R.string.self_check_copy),
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        CheckDetailContent(
            section = section,
            running = running,
            onToggleLive = onToggleLive,
            onCopyText = onCopyText,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TwoPaneSelfCheck(
    state: SelfCheckUiState,
    groupedSections: List<Pair<CheckCategory, List<SectionState>>>,
    overviewListState: LazyListState,
    activeSection: SectionState?,
    canExport: Boolean,
    snackbarHostState: SnackbarHostState,
    onSelectSection: (SectionState) -> Unit,
    onRun: () -> Unit,
    onExportClick: () -> Unit,
    onToggleLive: (Check) -> Unit,
    onCopyText: (String) -> Unit,
) {
    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(stringResource(R.string.self_check_title)) },
                actions = {
                    if (activeSection != null && !activeSection.result?.content.isNullOrBlank()) {
                        IconButton(onClick = { onCopyText(activeSection.result?.content.orEmpty()) }) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = stringResource(R.string.self_check_copy),
                            )
                        }
                    }
                    IconButton(onClick = onExportClick, enabled = canExport) {
                        Icon(
                            imageVector = Icons.Default.FileDownload,
                            contentDescription = stringResource(R.string.action_export),
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            OverviewListContent(
                state = state,
                groupedSections = groupedSections,
                listState = overviewListState,
                selectedTitleRes = activeSection?.check?.titleRes,
                onSelectSection = onSelectSection,
                onRun = onRun,
                modifier = Modifier
                    .weight(0.42f)
                    .fillMaxHeight(),
            )
            VerticalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            )
            if (activeSection != null) {
                CheckDetailContent(
                    section = activeSection,
                    running = state.running,
                    onToggleLive = { onToggleLive(activeSection.check) },
                    onCopyText = onCopyText,
                    showTitleHeader = true,
                    modifier = Modifier
                        .weight(0.58f)
                        .fillMaxHeight(),
                )
            }
        }
    }
}

@Composable
private fun OverviewListContent(
    state: SelfCheckUiState,
    groupedSections: List<Pair<CheckCategory, List<SectionState>>>,
    listState: LazyListState,
    selectedTitleRes: Int?,
    onSelectSection: (SectionState) -> Unit,
    onRun: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item(key = "summary") {
            SummaryCard(
                summary = state.summary,
                running = state.running,
                onRun = onRun,
            )
        }

        groupedSections.forEach { (category, sections) ->
            item(key = "cat_${category.name}") {
                CategorySectionCard(
                    category = category,
                    sections = sections,
                    running = state.running,
                    selectedTitleRes = selectedTitleRes,
                    onSelect = onSelectSection,
                )
            }
        }

        item(key = "spacer") {
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun CheckDetailContent(
    section: SectionState,
    running: Boolean,
    onToggleLive: () -> Unit,
    onCopyText: (String) -> Unit,
    modifier: Modifier = Modifier,
    showTitleHeader: Boolean = false,
) {
    val result = section.result
    val parsedBlocks = remember(result?.content) {
        result?.content?.let(CheckContentParser::parse).orEmpty()
    }
    val statusText = result?.status ?: stringResource(
        if (running) R.string.self_check_status_checking else R.string.self_check_waiting
    )
    val isLeaked = result?.state == CheckState.LEAKED

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (showTitleHeader) {
                    Text(
                        text = stringResource(section.check.titleRes),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isLeaked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (section.check.continuous) {
            item(key = "live_toggle") {
                FilledTonalButton(
                    onClick = onToggleLive,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(
                            if (section.live) R.string.self_check_monitor_stop
                            else R.string.self_check_monitor_start
                        )
                    )
                }
            }
        }

        item(key = "content") {
            when {
                result == null -> {
                    if (running) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                parsedBlocks.isEmpty() -> {
                    DetailBlocksColumn(
                        blocks = listOf(ContentBlock.Note(result.content.ifBlank { result.status })),
                        onCopy = onCopyText,
                    )
                }
                else -> {
                    DetailBlocksColumn(
                        blocks = parsedBlocks,
                        onCopy = onCopyText,
                    )
                }
            }
        }

        item(key = "bottom_spacer") {
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
fun ObservingScreen(state: SelfCheckUiState) {
    Scaffold { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 320.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.self_check_observing_title),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(R.string.self_check_observing_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                val summary = state.summary
                if (summary != null && summary.total > 0) {
                    LinearProgressIndicator(
                        progress = { summary.settled.toFloat() / summary.total.toFloat() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = stringResource(
                            R.string.self_check_summary_running_progress,
                            summary.settled,
                            summary.total,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}
