/**
 * Presents the choice of what to add and the Cast page on the UI thread. Only kinds that work on
 * this TV are offered: the TV app switch, the TV's terms and its Google opt-in decide which. The
 * models save the switch, open the reviews and check the receiver. No I/O happens here.
 */
package app.lumoremote

import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

internal fun LazyListScope.addShortcutPage(
    model: AppsModel,
    tv: RemoteDevice,
    target: String,
    shell: RemoteShellModel,
    lumo: Boolean,
    canReview: Boolean,
    reviewTerms: () -> Unit,
    navigate: (String) -> Unit,
    installed: String?,
) {
    val cast = shell.castReading(tv)
    item("switch") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PreferenceSwitch(stringResource(R.string.tv_apps_switch), target, tv.appsEnabled, !shell.switching) {
                shell.setTvApps(tv.id, it)
            }
            if (!tv.appsEnabled) SettingsNote(stringResource(R.string.tv_apps_why))
            StatusMessage(shell.message)
        }
    }
    if (tv.appsEnabled && tv.termsPending)
        item("terms") {
            SettingsPanel {
                Text(stringResource(R.string.terms_needed_title), fontWeight = FontWeight.SemiBold)
                SettingsNote(stringResource(R.string.terms_needed))
                SettingsButton(
                    stringResource(R.string.tv_terms_review),
                    reviewTerms,
                    Modifier.fillMaxWidth(),
                    enabled = canReview,
                    active = true,
                )
            }
        }
    if (tv.appsAllowed) {
        kindRow(ShortcutKind.INSTALLED, R.string.installed_apps, R.string.installed_apps_detail, installed) {
            model.show(AppsPage.INSTALLED)
        }
        if (!lumo) {
            kindRow(ShortcutKind.WEB_APP, R.string.web_apps, R.string.web_apps_detail) { model.show(AppsPage.WEB_APPS) }
            kindRow(ShortcutKind.WEBSITE, R.string.label_tv_web_page, R.string.tv_page_detail) {
                model.create(CustomShortcut("", "", "", "tv"))
            }
        }
    }
    kindRow(ShortcutKind.PHONE, R.string.label_phone_browser, R.string.phone_browser_detail) {
        model.create(CustomShortcut("", "", "", "phone"))
    }
    if (!tv.appsAllowed || cast == null) return
    if (cast.allowed)
        kindRow(ShortcutKind.CAST, R.string.cast_mode, R.string.cast_mode_detail) { model.show(AppsPage.CAST) }
    else
        item("opt-in") {
            SettingsPanel {
                Text(stringResource(R.string.cast_wanted_title), fontWeight = FontWeight.SemiBold)
                SettingsNote(stringResource(R.string.cast_wanted))
                SettingsButton(
                    stringResource(R.string.cast_wanted_review),
                    { model.reviewCast(navigate) },
                    enabled = canReview,
                )
            }
        }
}

private fun LazyListScope.kindRow(
    kind: ShortcutKind,
    title: Int,
    detail: Int,
    preview: String? = null,
    open: () -> Unit,
) {
    item(kind) {
        Row(
            Modifier.fillMaxWidth()
                .clip(panelShape)
                .background(panelFill)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, panelShape)
                .focusRing()
                .clickable(role = Role.Button, onClick = open)
                .padding(13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ShortcutSymbol(kind)
            Column(Modifier.weight(1f)) {
                Text(stringResource(title), fontWeight = FontWeight.SemiBold)
                if (preview == null) SettingsNote(stringResource(detail))
                else
                    Text(
                        preview,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
            }
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            RemoteIcon(R.drawable.remote_chevron, keyInk, 16.dp, if (rtl) -90f else 90f)
        }
    }
}

internal fun LazyListScope.castPage(
    model: AppsModel,
    reading: CastReading?,
    tvReady: Boolean,
    web: WebsiteActions,
) {
    item("status") {
        SettingsPanel {
            Text(stringResource(R.string.privacy_terms_accepted))
            Text(stringResource(if (reading?.optIn == true) R.string.cast_opt_in_on else R.string.cast_opt_in_unknown))
            if (reading?.optIn == null) SettingsNote(stringResource(R.string.cast_unreported))
            val bluetooth = LocalTvBluetooth.current
            TextButton(onClick = model::checkCast, enabled = tvReady && !bluetooth && !model.checkingCast) {
                Text(stringResource(R.string.cast_check_receiver))
            }
            if (bluetooth) SettingsNote(stringResource(R.string.bluetooth_needs_wifi))
            else if (model.checkingCast) StatusMessage(stringResource(R.string.cast_checking_receiver))
        }
    }
    item("own") {
        SettingsLink(stringResource(R.string.cast_own_site), { model.create(CustomShortcut("", "", "", "cast")) })
    }
    if (appCastAvailable(Build.VERSION.SDK_INT))
        item(CAST_APP_ID) {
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
    val sites = model.buttons.newCastSites()
    if (sites.isEmpty()) return
    item("suggested") {
        Column {
            Text(
                stringResource(R.string.cast_suggested),
                Modifier.padding(top = 6.dp).semantics { heading() },
                fontWeight = FontWeight.SemiBold,
            )
            SettingsNote(stringResource(R.string.cast_directory_hint))
        }
    }
    items(sites, key = { "suggestion:" + it.address }) { site ->
        CastSiteRow(site, !model.saving) { model.create(site.draft()) }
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
                Modifier.clearAndSetSemantics {},
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
