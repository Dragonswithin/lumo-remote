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
internal fun webAppCategories(apps: List<ListedApp>, lumo: Boolean = false): Map<Int, List<ListedApp>> {
    // The Jellyfin setup row creates a TV website. Installed programs keep their own launch path.
    val groups = tvAppDirectory(apps)
        .filterNot { it.installed || lumo && (it.webPage || it == jellyfinListing) }
        .groupBy { it.category }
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

/** The same TV rows serve Shortcuts and Installed apps. Suggestions stay on the full page. */
internal fun LazyListScope.reportedApps(
    model: AppsModel,
    tvReady: Boolean,
    web: WebsiteActions,
    shown: Set<String> = emptySet(),
) {
    if (!tvReady) return
    val list = model.installedApps
    val issue = model.listIssue
    if (issue != null) {
        item("retry") {
            SettingsNote(issue)
            SettingsButton(stringResource(R.string.label_retry), model::readInstalled)
        }
    } else if (list == null) {
        item("loading") { StatusMessage(stringResource(R.string.label_loading_apps)) }
    } else {
        val rows = if (shown.isEmpty()) list else list.belowSaved(shown)
        programRows(rows.programs, R.string.apps_on_tv, model, web)
        programRows(rows.seen, R.string.apps_seen, model, web)
        if (list.lumo && !list.complete) {
            item("partial") {
                SettingsNote(stringResource(R.string.app_list_partial))
                SettingsButton(stringResource(R.string.label_retry), model::readInstalled)
            }
        }
        if (list.complete && list.programs.isEmpty())
            item("empty") { SettingsNote(stringResource(R.string.no_apps_installed)) }
    }
}

/** Only the device can put a program in the first section. Catalog rows are offline suggestions. */
internal fun LazyListScope.installedPage(
    model: AppsModel,
    tvReady: Boolean,
    navigate: (String) -> Unit,
    web: WebsiteActions,
) {
    reportedApps(model, tvReady, web)
    val list = model.installedApps.takeIf { tvReady }
    if (tvReady && list == null && model.listIssue == null) return
    val apps = model.listing?.apps.orEmpty()
    val suggestions = list?.suggestions(apps) ?: apps.filter { it.installed }
    if (suggestions.isNotEmpty()) {
        item("catalog") {
            SectionTitle(R.string.apps_suggested)
            SettingsNote(stringResource(R.string.installed_apps_note))
        }
        appRows(suggestions, model, tvReady, navigate, web)
    }
}

private fun LazyListScope.programRows(
    programs: List<InstalledApp>,
    @androidx.annotation.StringRes title: Int,
    model: AppsModel,
    web: WebsiteActions,
) {
    if (programs.isEmpty()) return
    item("title:$title") { SectionTitle(title) }
    items(programs, key = { "program:" + it.id }) { app ->
        if (!app.tvOnly) LaunchAndPin(
            model,
            app.id,
            app.name,
            app.available,
            { model.open(app.id, app.name, web) },
            { model.toggle(app.id, app.pinLabel) },
        )
        app.problem?.let { SettingsNote(it.text()) }
    }
}
