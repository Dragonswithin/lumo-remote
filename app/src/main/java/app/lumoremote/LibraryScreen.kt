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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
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
        val page = model.page
        val problem = model.message
        when {
            problem.isNotEmpty() -> {
                StatusMessage(problem)
                SettingsButton(stringResource(R.string.label_retry), model::retry)
            }
            model.access == LibraryState.CLOSED ->
                StatusMessage(stringResource(R.string.library_closed, tv))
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
            page != null -> LibraryRows(page, model, bluetooth)
            else -> StatusMessage(stringResource(R.string.library_loading))
        }
    }
}

@Composable
private fun LibraryRows(page: LibraryPage, model: LibraryModel, bluetooth: Boolean) {
    val list = remember(page) { LazyListState() }
    val visible by remember(page, list) {
        derivedStateOf {
            list.layoutInfo.visibleItemsInfo.mapNotNullTo(mutableSetOf()) { item ->
                val index = item.key as? Int ?: return@mapNotNullTo null
                page.rows.getOrNull(index)?.takeIf { "ART" in it.flags }?.ref
            }
        }
    }
    LaunchedEffect(visible, bluetooth) { if (!bluetooth) model.visibleArt(visible) }
    DisposableEffect(page) { onDispose { model.visibleArt(emptySet()) } }
    val location = model.location
    val reading = model.working
    if (reading != null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        StatusMessage(stringResource(if (reading == LibraryOp.SEARCH) R.string.library_searching
            else R.string.library_loading))
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        state = list,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = 12.dp),
    ) {
        if (location.label.isNotBlank()) item("label") {
            Text(location.label, style = MaterialTheme.typography.titleMedium)
        }
        if (location.searchable) item("search") { LibrarySearch(model) }
        if (page.rows.isEmpty()) item("empty") { SettingsNote(stringResource(R.string.library_empty)) }
        itemsIndexed(page.rows, key = { index, _ -> index }) { _, row ->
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
                    Icon(painterResource(R.drawable.remote_chevron), null, Modifier.size(18.dp))
                }
            }
        }
        if (page.nextOffset != null) item("more") {
            SettingsButton(stringResource(R.string.library_more), model::nextPage, Modifier.fillMaxWidth())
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
            val resume = "RESUME" in row.flags
            if (resume) {
                val label = row.resumeMs?.let { stringResource(R.string.library_from, playbackTime(it / 1000.0), tv) }
                    ?: stringResource(R.string.library_resume, tv)
                SettingsButton(label, { model.play(true) }, Modifier.fillMaxWidth(), !model.playing, active = true)
            }
            SettingsButton(
                stringResource(if (resume) R.string.library_start else R.string.library_play, tv),
                { model.play(false) },
                Modifier.fillMaxWidth(),
                enabled = !model.playing,
                active = !resume,
            )
            if (model.playing) StatusMessage(stringResource(R.string.library_starting))
        }
    }
}
