package com.motionscout.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** D-065: what the settings, tools and about screens are made of. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackBar(title: String, onBack: () -> Unit, enabled: Boolean = true) = TopAppBar(
    title = { Text(title) },
    navigationIcon = { IconButton(onClick = onBack, enabled = enabled) { Icon(AppIcons.back, "Back") } },
)

/** A titled group of rows on one card. */
@Composable
fun Group(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = Space.m, end = Space.m, bottom = Space.s).semantics { heading() })
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(vertical = Space.xs), content = content)
        }
    }
}

@Composable
private fun RowScopeText(title: String, detail: String?, modifier: Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** The whole row is the switch. */
@Composable
fun SwitchRow(title: String, on: Boolean, tag: String, detail: String? = null, enabled: Boolean = true, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().testTag(tag).toggleable(value = on, enabled = enabled, role = Role.Switch) { onToggle() }
            .alpha(if (enabled) 1f else 0.38f).heightIn(min = 56.dp).padding(horizontal = Space.m, vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        RowScopeText(title, detail, Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = null, enabled = enabled)
    }
}

/** A row that does something when tapped; [value]: its state, at the end of the row. */
@Composable
fun ActionRow(title: String, detail: String? = null, value: String? = null, enabled: Boolean = true, tag: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().then(if (tag != null) Modifier.testTag(tag) else Modifier).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.38f).heightIn(min = 56.dp).padding(horizontal = Space.m, vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        RowScopeText(title, detail, Modifier.weight(1f))
        value?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
    }
}

/** One of a few values, as chips under a title. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ChoiceRow(title: String, options: List<T>, selected: T, tag: String, label: (T) -> String, detail: String? = null, onPick: (T) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.m, vertical = Space.s)) {
        RowScopeText(title, detail, Modifier.fillMaxWidth())
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            options.forEachIndexed { i, v ->
                FilterChip(selected = v == selected, onClick = { onPick(v) }, label = { Text(label(v)) }, modifier = Modifier.testTag("$tag-$i"))
            }
        }
    }
}
