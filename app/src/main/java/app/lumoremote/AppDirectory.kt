/**
 * Lists the TV's installed apps and its web apps by category on the main thread. The model owns
 * launches, pins, the app list download and errors. No I/O happens here.
 */
package app.lumoremote

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import java.text.DateFormat
import java.util.Date

/** Web apps by category, in the categories' own order. Installed apps have their own page. */
internal fun webAppCategories(apps: List<ListedApp>): Map<Int, List<ListedApp>> {
    val groups = tvAppDirectory(apps).filterNot { it.installed }.groupBy { it.category }
    return (categoryIds.keys + R.string.category_other).filter { it in groups }.associateWith(groups::getValue)
}

internal fun LazyListScope.webAppPage(model: AppsModel, categories: Map<Int, List<ListedApp>>) {
    item("list") { AppListStatus(model) }
    items(categories.entries.toList(), key = { "category:${it.key}" }) { (id, apps) ->
        SettingsLink(stringResource(id), { model.browse(id) }, detail = stringResource(R.string.app_count, apps.size))
    }
}

@Composable
private fun AppListStatus(model: AppsModel) {
    val listing = model.listing
    val failed = listing?.updateFailed == true
    val updated =
        remember(listing?.fetched) {
            listing?.fetched?.let { DateFormat.getDateInstance().format(Date((it * 1000L).toLong())) }
        }
    if (model.refreshing) {
        StatusMessage(stringResource(R.string.label_updating_app_list))
        return
    }
    val note =
        when {
            failed && updated == null -> stringResource(R.string.catalog_download_failed)
            failed -> stringResource(R.string.catalog_offline, updated.orEmpty())
            updated != null -> stringResource(R.string.last_updated, updated)
            else -> stringResource(R.string.label_empty_catalog)
        }
    CatalogActions(model, note, updated != null)
}

internal fun LazyListScope.appRows(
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
