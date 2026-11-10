package com.arkster.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arkster.app.BuildConfig
import com.arkster.app.data.Theme

// Small uppercase, letter-spaced label used above each grouped card
// (PREFERENCES / LEGAL) so this screen reads as sections instead of one long
// undifferentiated list - lifted from ARKarium's SettingsScreen, same idiom.
@Composable
private fun SettingsSectionLabel(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.2.sp),
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
    )
}

// A round, tinted "badge" behind a row's leading icon. Circular icon badges
// like this are what turn a settings row from "a line of text with a glyph
// in front of it" into something that actually looks designed - the tinted
// circle gives the icon room to breathe and a splash of the app's primary
// color instead of a flat monochrome glyph sitting directly on the row
// background. Lifted from ARKarium's SettingsIconBadge; colors come from
// ARKster's own theme tokens (see ui/theme/AppTheme.kt), so this reads as
// ARKster's forest-green brand, not ARKarium's teal.
@Composable
private fun SettingsIconBadge(icon: ImageVector) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .background(
                MaterialTheme.colorScheme.primaryContainer,
                CircleShape
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(20.dp)
        )
    }
}

// A tappable, badge-and-chevron settings row - used for Library (rescan /
// pick a folder) and the two Legal rows, all of which either perform an
// action or navigate to their own screen (LegalDocumentScreen) rather than
// doing anything inline here. `showDivider` draws the hairline that
// separates it from the next row in the same card - omitted after the last
// row so the card's own rounded bottom edge is the visual stop instead of a
// divider running right up against it.
@Composable
private fun SettingsCardRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    onClick: () -> Unit,
    showDivider: Boolean
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SettingsIconBadge(icon)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp)
            ) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Icon(
                Icons.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
            )
        }
        if (showDivider) {
            Divider(
                modifier = Modifier.padding(start = 62.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
            )
        }
    }
}

// A single selectable theme row: radio button, label, optional divider.
// ARKarium turns "Theme" into its own badge-and-chevron row that navigates
// to a dedicated sub-screen; ARKster has no such sub-screen (its Theme
// picker has always been inline on this one page), so the selection stays
// inline too - this is the same radio group ARKster already had, just
// restyled to sit inside the grouped card below instead of as bare rows.
@Composable
private fun ThemeOptionRow(
    theme: Theme,
    selected: Boolean,
    onClick: () -> Unit,
    showDivider: Boolean
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(start = 8.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(selected = selected, onClick = onClick)
            Text(
                theme.name.replace("_", " ").lowercase()
                    .replaceFirstChar { it.uppercase() },
                style = MaterialTheme.typography.bodyLarge
            )
        }
        if (showDivider) {
            Divider(
                modifier = Modifier.padding(start = 62.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
            )
        }
    }
}

// One rounded, tinted card wrapping a whole section's rows - the same
// "surfaceVariant Card" idiom ARKarium's SettingsCard uses, reused here so
// grouped settings feel consistent with the rest of ARKster's visual
// language (LegalDocumentScreen's section cards use the same idiom) rather
// than inventing a new style.
@Composable
private fun SettingsCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column {
            content()
        }
    }
}

// Presentation lifted from ARKarium's SettingsScreen (section labels,
// icon-badged rows, grouped cards); the actual settings surfaced here are
// ARKster's own and unchanged - a single inline Theme picker and a
// Rescan/Select-folder action, not ARKarium's separate Theme/Library/
// Splash/Reader/TTS/About-Me sub-pages, which ARKster has no equivalent of.
// This screen is reached from Home via a back arrow rather than being a
// bottom-tab root (unlike ARKarium's Settings), so the TopAppBar keeps its
// back button here.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    currentTheme: Theme,
    hasLibrary: Boolean = true,
    onThemeSelected: (Theme) -> Unit,
    onRescan: () -> Unit,
    onPrivacyPolicy: () -> Unit,
    onTermsAndConditions: () -> Unit,
    onBack: () -> Unit
) {
    val themeOptions = listOf(Theme.LIGHT, Theme.DARK, Theme.WARM_PAPER)

    Column(modifier = Modifier.fillMaxWidth()) {
        TopAppBar(
            title = { Text("Settings") },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                }
            }
        )

        Column(modifier = Modifier.padding(16.dp)) {
            SettingsSectionLabel("Preferences")
            SettingsCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SettingsIconBadge(Icons.Filled.Palette)
                    Text(
                        "Theme",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(start = 12.dp)
                    )
                }
                themeOptions.forEach { theme ->
                    ThemeOptionRow(
                        theme = theme,
                        selected = currentTheme == theme,
                        onClick = { onThemeSelected(theme) },
                        showDivider = theme != themeOptions.last()
                    )
                }
                Divider(
                    modifier = Modifier.padding(start = 62.dp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                )
                SettingsCardRow(
                    icon = Icons.Filled.Folder,
                    title = "Library",
                    subtitle = if (hasLibrary) "Rescan Library" else "Select Library Folder",
                    onClick = onRescan,
                    showDivider = false
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            SettingsSectionLabel("Legal")
            SettingsCard {
                SettingsCardRow(
                    icon = Icons.Filled.PrivacyTip,
                    title = "Privacy Policy",
                    onClick = onPrivacyPolicy,
                    showDivider = true
                )
                SettingsCardRow(
                    icon = Icons.Filled.Gavel,
                    title = "Terms & Conditions",
                    onClick = onTermsAndConditions,
                    showDivider = false
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            // BuildConfig.VERSION_NAME is generated from app/build.gradle.kts'
            // defaultConfig.versionName - the single source of truth for the app's
            // version. This is the only place in the running app's normal UI that
            // shows it; the crash screens in MainActivity read the same field.
            Text(
                "ARKster v${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
        }
    }
}
