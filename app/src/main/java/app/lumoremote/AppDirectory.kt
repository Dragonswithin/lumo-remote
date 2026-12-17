/**
 * Presents grouped Apps rows and filtered results on the main thread. Site suggestions only open
 * a draft for review. The model owns launches, storage and errors. No I/O happens in this list.
 */
package app.lumoremote

import androidx.annotation.StringRes
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

internal fun LazyListScope.catalogRows(
    model: AppsModel,
    results: AppMatches,
    tvReady: Boolean,
    navigate: (String) -> Unit,
    web: WebsiteActions,
) {
    val browsing = model.query.isBlank()
    val shortcuts = results.saved.size + results.suggestions.size + if (results.appPicker) 1 else 0
    if (browsing) category(model, R.string.category_chromecast, shortcuts)
    if (!browsing || R.string.category_chromecast in model.expanded) {
        if (results.appPicker) item(CAST_APP_ID) {
            val name = stringResource(R.string.cast_app)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LaunchAndPin(
                    model,
                    CAST_APP_ID,
                    name,
                    tvReady,
                    { model.open(CAST_APP_ID, name, web) },
                    { model.toggle(CAST_APP_ID, name) },
                )
                SettingsNote(stringResource(R.string.cast_app_hint))
            }
        }
        items(results.saved, key = { "saved:" + it.id }) { row ->
            LaunchAndPin(
                model,
                row.id,
                row.name,
                tvReady,
                { model.open(row.id, row.name, web) },
                { model.toggle(row.id, row.name) },
            )
        }
        if (results.suggestions.isNotEmpty()) {
            item("cast-explanation") { SettingsNote(stringResource(R.string.cast_directory_hint)) }
            items(results.suggestions, key = { "suggestion:" + it.address }) { site ->
                CastSiteRow(site, !model.saving) { model.begin(site.draft()) }
            }
        }
    }
    if (browsing) {
        val groups = results.tv.groupBy { it.category }
        for (id in categoryIds.keys + R.string.category_other) {
            val group = groups[id] ?: continue
            category(model, id, group.size)
            if (id in model.expanded) tvRows(group, model, tvReady, navigate, web)
        }
    } else if (results.tv.isNotEmpty()) {
        tvRows(results.tv, model, tvReady, navigate, web)
    } else if (shortcuts == 0) {
        item("none") {
            SettingsNote(
                if (model.listing?.apps.isNullOrEmpty()) stringResource(R.string.no_catalog)
                else stringResource(R.string.no_matching_apps)
            )
        }
    }
    item("end") {
        SettingsButton(
            stringResource(R.string.label_back_to_search),
            { model.search(model.query) },
            Modifier.fillMaxWidth(),
        )
    }
}

private fun LazyListScope.category(model: AppsModel, @StringRes id: Int, count: Int) {
    val expanded = id in model.expanded
    item("category:$id") {
        val state = stringResource(if (expanded) R.string.label_expanded else R.string.label_collapsed)
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = 54.dp)
                .background(panelFill, keyShape)
                .border(1.dp, MaterialTheme.colorScheme.outline, keyShape)
                .focusRing()
                .clickable(role = Role.Button) { model.expand(id) }
                .semantics { stateDescription = state }
                .padding(12.dp, 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            RemoteIcon(
                R.drawable.remote_chevron,
                keyInk,
                16.dp,
                if (expanded) 180f else if (rtl) -90f else 90f,
            )
            Text(stringResource(id), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            SettingsNote(count.toString())
        }
    }
}

@Composable
private fun CastSiteRow(site: CastSite, enabled: Boolean, add: () -> Unit) {
    val description = stringResource(R.string.add_cast_site, site.name)
    Surface(
        onClick = add,
        modifier = Modifier.fillMaxWidth().focusRing().semantics { contentDescription = description },
        enabled = enabled,
        shape = keyShape,
        color = controlFill,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Box {
            Row(
                Modifier.heightIn(min = 54.dp).padding(10.dp, 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(site.name, Modifier.clearAndSetSemantics {}, fontWeight = FontWeight.SemiBold)
                    SettingsNote(stringResource(site.hint))
                }
                Text(
                    stringResource(R.string.add_site),
                    Modifier.padding(end = shortcutBadgeWidth).clearAndSetSemantics {},
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            ShortcutBadge(ShortcutDestination.CAST, Modifier.align(Alignment.TopEnd).padding(1.dp))
        }
    }
}

private fun LazyListScope.tvRows(
    apps: List<ListedApp>,
    model: AppsModel,
    tvReady: Boolean,
    navigate: (String) -> Unit,
    web: WebsiteActions,
) {
    items(apps, key = { "app:" + it.id }) { app ->
        val jellyfin = app == jellyfinListing
        val id = if (jellyfin) model.servers.singleOrNull()?.id ?: app.id else app.id
        LaunchAndPin(
            model,
            id,
            app.name,
            tvReady,
            {
                if (jellyfin) model.chooseServer(ServerPicker.OPEN, navigate, web)
                else model.open(app.id, app.name, web)
            },
            {
                if (jellyfin) model.chooseServer(ServerPicker.PIN, navigate, web)
                else model.toggle(app.id, app.name)
            },
            jellyfin,
        )
    }
}
