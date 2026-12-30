/**
 * Presents the Player library and consent state on the main thread. The view model owns
 * navigation, commands and errors. Titles are plain text and artwork is held only for this page.
 * No saved text fields, saved library keys, logging or direct I/O.
 */
package app.lumoremote

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

@Composable
internal fun LibraryScreen(model: LibraryModel, tv: String, returnToRemote: () -> Unit) {
    val bluetooth = LocalTvBluetooth.current
    LaunchedEffect(bluetooth) { model.onRadio(bluetooth) }
    LaunchedEffect(model.started) { if (model.started) returnToRemote() }
    BackHandler { model.back() }
    NativeSettingsPage(
        stringResource(R.string.library_title),
        model::back,
        backLabel = stringResource(R.string.back),
        scroll = false,
    ) {
        val detail = model.detail
        val window = model.window
        val problem = model.message
        when {
            problem.isNotEmpty() -> {
                StatusMessage(problem)
                SettingsButton(stringResource(R.string.label_retry), model::retry)
            }
            model.access == LibraryState.CLOSED -> {
                StatusMessage(stringResource(R.string.library_closed, tv))
                SettingsButton(
                    stringResource(R.string.library_open), model::openPlayer,
                    Modifier.fillMaxWidth(), enabled = model.launching == null, active = true,
                )
            }
            model.access == LibraryState.ALLOW_ON_TV -> {
                StatusMessage(stringResource(R.string.library_grant))
                SettingsNote(stringResource(R.string.library_permission, tv))
                SettingsButton(
                    stringResource(R.string.library_ask),
                    model::retry,
                    enabled = model.working == null,
                )
            }
            detail != null -> LibraryDetail(model, detail, tv)
            window != null -> LibraryRows(window, model, bluetooth)
            else -> StatusMessage(stringResource(R.string.library_loading))
        }
    }
}

@Composable
private fun LibraryRows(window: LibraryWindow, model: LibraryModel, bluetooth: Boolean) {
    val list = remember(model.generation) { LazyListState(model.position.top, model.position.pixels) }
    LaunchedEffect(window, list, bluetooth) {
        snapshotFlow {
            val items = list.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Int }
            if (items.isEmpty()) null else LibraryViewport(
                items.first(), items.last(), list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset,
            )
        }.collect { if (it != null) model.visible(window, it) }
    }
    val reading = model.working
    val refreshing = reading == LibraryOp.LIST || reading == LibraryOp.SEARCH
    if (reading != null) {
        if (!refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
        StatusMessage(stringResource(if (reading == LibraryOp.SEARCH) R.string.library_searching
            else R.string.library_loading))
    }
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = model::reload,
        modifier = Modifier.fillMaxSize(),
    ) {
        LibraryList(list, window, model, bluetooth)
        if (reading == null && model.loaded > 0 && (window.more || model.loaded > 8)) {
            // Accessibility needs nonempty bounds. Overlay a stable node in the corner
            // without drawing anything, reserving a row or moving the list.
            val label = pluralStringResource(R.plurals.library_loaded, model.loaded, model.loaded)
            Spacer(
                Modifier.align(Alignment.TopEnd).size(1.dp).semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = label
                },
            )
        }
    }
}

@Composable
private fun LibraryList(list: LazyListState, window: LibraryWindow, model: LibraryModel, bluetooth: Boolean) {
    val location = model.location
    LazyColumn(
        Modifier.fillMaxSize(),
        state = list,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = 12.dp),
    ) {
        if (location.ref != "ROOT") item("header") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (location.label.isNotBlank()) Text(location.label, style = MaterialTheme.typography.titleMedium)
                if (location.searchable) LibrarySearch(model)
            }
        }
        if (window.count == 0) item("empty") { SettingsNote(stringResource(R.string.library_empty)) }
        items(window.count, key = { it }) { index ->
            // Logical indices stay stable while the far end of the window is discarded.
            val row = window.rows[index]
            if (row == null) {
                Spacer(Modifier.fillMaxWidth().height(80.dp))
                return@items
            }
            Surface(
                onClick = { model.select(row) },
                modifier = Modifier.fillMaxWidth(),
                enabled = row.flags.any { it == "LIST" || it == "TITLE" || it == "PLAY" },
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Row(
                    Modifier.heightIn(min = 60.dp).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (!bluetooth && "ART" in row.flags) {
                        Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                            model.cover(row)?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) }
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(row.name, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        if (row.subtitle.isNotBlank()) SettingsNote(row.subtitle)
                    }
                    RemoteIcon(
                        R.drawable.remote_chevron,
                        MaterialTheme.colorScheme.primary,
                        18.dp,
                        if (LocalLayoutDirection.current == LayoutDirection.Rtl) -90f else 90f,
                    )
                }
            }
        }
        if (window.limited) item("limit") {
            val note = if (location.searchable) R.string.library_limit_search else R.string.library_limit
            SettingsNote(stringResource(note))
        }
    }
}

@Composable
private fun LibrarySearch(model: LibraryModel) {
    val focus = LocalFocusManager.current
    val search = {
        focus.clearFocus()
        model.search()
    }
    val label = stringResource(R.string.label_search)
    OutlinedTextField(
        value = model.query,
        onValueChange = model::changeQuery,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { search() }),
        trailingIcon = {
            TextButton(onClick = search, enabled = validLibraryQuery(model.query)) { Text(label) }
        },
    )
}

@Composable
private fun LibraryDetail(model: LibraryModel, detail: LibraryTitle, tv: String) {
    val row = detail.row
    val replacement = model.replacement
    val enabled = !model.playing && !replacement.busy
    replacement.question?.let { warning ->
        AlertDialog(
            onDismissRequest = replacement::cancel,
            text = {
                Text(
                    warning.title?.let { stringResource(R.string.library_replace, it) }
                        ?: stringResource(R.string.library_replace_unknown),
                )
            },
            dismissButton = {
                TextButton(onClick = replacement::cancel) { Text(stringResource(R.string.label_cancel)) }
            },
            confirmButton = {
                TextButton(onClick = replacement::confirm) { Text(stringResource(R.string.label_play)) }
            },
        )
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        model.cover(row)?.let {
            Image(it.asImageBitmap(), null, Modifier.size(144.dp).align(Alignment.CenterHorizontally))
        }
        Text(row.name, style = MaterialTheme.typography.headlineSmall)
        if (row.subtitle.isNotBlank()) SettingsNote(row.subtitle)
        row.durationMs?.let { SettingsNote(playbackTime(it / 1000.0)) }
        if (detail.about.isNotBlank()) Text(detail.about)
        if ("PLAY" in row.flags) {
            if (model.playProblem.isNotEmpty()) StatusMessage(model.playProblem)
            val resume = "RESUME" in row.flags
            if (resume) {
                val label = row.resumeMs?.let { stringResource(R.string.library_from, playbackTime(it / 1000.0), tv) }
                    ?: stringResource(R.string.library_resume, tv)
                SettingsButton(label, { model.play(true) }, Modifier.fillMaxWidth(), enabled, active = true)
            }
            SettingsButton(
                stringResource(if (resume) R.string.library_start else R.string.library_play, tv),
                { model.play(false) },
                Modifier.fillMaxWidth(),
                enabled = enabled,
                active = !resume,
            )
            if (model.playing) StatusMessage(stringResource(R.string.library_starting))
            else if (replacement.busy && replacement.question == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}
