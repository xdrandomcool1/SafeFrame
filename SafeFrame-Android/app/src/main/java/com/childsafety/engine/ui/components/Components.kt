package com.childsafety.engine.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.childsafety.engine.family.Severity
import com.childsafety.engine.ui.theme.Sf

/** Scrollable page with an iOS-style large title, on the grouped background. */
@Composable
fun Page(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    /** Sub-pages show a back row ("‹ Beállítások") above the title. */
    backLabel: String? = null,
    onBack: (() -> Unit)? = null,
    bottomPadding: PaddingValues = PaddingValues(bottom = 32.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier
            .fillMaxSize()
            .background(Sf.colors.background)
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(bottomPadding)
    ) {
        Column(
            Modifier
                .widthIn(max = 640.dp)
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = Sf.gutter)
        ) {
            if (onBack != null) {
                Row(
                    Modifier
                        .padding(top = 4.dp)
                        .heightIn(min = Sf.minTouch)
                        .clip(Sf.buttonShape)
                        .clickable(role = Role.Button, onClick = onBack)
                        .padding(end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = null, tint = Sf.colors.accent)
                    Text(backLabel ?: "", style = MaterialTheme.typography.bodyLarge, color = Sf.colors.accent)
                }
                Spacer(Modifier.height(4.dp))
            } else {
                Spacer(Modifier.height(24.dp))
            }
            Text(
                title,
                style = MaterialTheme.typography.displaySmall,
                color = Sf.colors.ink,
                modifier = Modifier.semantics { heading() }
            )
            if (subtitle != null) {
                Spacer(Modifier.height(4.dp))
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
            }
            Spacer(Modifier.height(20.dp))
            content()
        }
    }
}

/** Section title above an inset group (sentence case, quiet). */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = Sf.colors.secondary,
        modifier = modifier
            .padding(start = Sf.rowPadding, bottom = 6.dp, top = 4.dp)
            .semantics { heading() }
    )
}

/** Inset grouped list: rounded white surface, rows separated by hairlines. */
@Composable
fun InsetGroup(
    modifier: Modifier = Modifier,
    header: String? = null,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier.fillMaxWidth()) {
        if (header != null) SectionHeader(header)
        Column(
            Modifier
                .fillMaxWidth()
                .clip(Sf.groupShape)
                .background(Sf.colors.surface),
            content = content
        )
        if (footer != null) {
            Text(
                footer,
                style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.secondary,
                modifier = Modifier.padding(start = Sf.rowPadding, end = Sf.rowPadding, top = 6.dp)
            )
        }
        Spacer(Modifier.height(Sf.groupGap))
    }
}

@Composable
fun RowDivider(inset: Boolean = true) {
    HorizontalDivider(
        modifier = Modifier.padding(start = if (inset) 56.dp else Sf.rowPadding),
        thickness = 0.5.dp,
        color = Sf.colors.separator
    )
}

/** Small rounded-square icon tile, like Settings rows. Tint is semantic or the accent. */
@Composable
fun IconTile(icon: ImageVector, tint: Color = Sf.colors.accent, background: Color = Sf.colors.accentSoft) {
    Box(
        Modifier
            .size(30.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(background),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
    }
}

@Composable
fun GroupRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTint: Color? = null,
    value: String? = null,
    showChevron: Boolean = false,
    titleColor: Color = Sf.colors.ink,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = Sf.rowHeight)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = Sf.rowPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            IconTile(icon, tint = iconTint ?: Sf.colors.accent)
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = titleColor)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary)
            }
        }
        if (value != null) {
            Text(
                value,
                style = MaterialTheme.typography.bodyLarge,
                color = Sf.colors.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
        trailing?.invoke()
        if (showChevron) {
            Icon(
                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = Sf.colors.secondary,
                modifier = Modifier.padding(start = 4.dp)
            )
        }
    }
}

@Composable
fun ToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Sf.rowHeight)
            .clickable(enabled = enabled, role = Role.Switch) { onCheckedChange(!checked) }
            .padding(horizontal = Sf.rowPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            IconTile(icon)
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = Sf.colors.ink)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = null, // the whole row is the touch target
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedTrackColor = Sf.colors.accent,
                checkedThumbColor = Sf.colors.onAccent,
                uncheckedTrackColor = Sf.colors.separator,
                uncheckedBorderColor = Sf.colors.separator,
                uncheckedThumbColor = Sf.colors.surface
            )
        )
    }
}

/** The one primary action of a screen. */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = Sf.buttonShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Sf.colors.accent,
            contentColor = Sf.colors.onAccent,
            disabledContainerColor = Sf.colors.separator,
            disabledContentColor = Sf.colors.secondary
        ),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Sf.colors.accent) {
    TextButton(
        onClick = onClick,
        shape = Sf.buttonShape,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Sf.minTouch)
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = color, textAlign = TextAlign.Center)
    }
}

/** Status is shown with a dot + words, never colour alone. */
@Composable
fun severityColor(severity: Severity): Color = when (severity) {
    Severity.HIGH -> Sf.colors.serious
    Severity.MEDIUM -> Sf.colors.attention
    Severity.LOW -> Sf.colors.ok
}

@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(color)
    )
}

@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(icon, contentDescription = null, tint = Sf.colors.secondary, modifier = Modifier.size(32.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary, textAlign = TextAlign.Center)
    }
}

/** A single calm card for a key number ("Ma eddig 1 ó 20 p"). */
@Composable
fun SummaryCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    progress: Float? = null,
    stateText: String? = null
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(Sf.groupShape)
            .background(Sf.colors.surface)
            .padding(Sf.rowPadding)
            .semantics(mergeDescendants = true) { if (stateText != null) stateDescription = stateText }
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary)
        Spacer(Modifier.height(2.dp))
        Text(value, style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink)
        if (progress != null) {
            Spacer(Modifier.height(12.dp))
            ProgressBar(progress)
        }
        if (detail != null) {
            Spacer(Modifier.height(8.dp))
            Text(detail, style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary)
        }
    }
}

@Composable
fun ProgressBar(progress: Float, modifier: Modifier = Modifier) {
    val p = progress.coerceIn(0f, 1f)
    val color = when {
        p >= 1f -> Sf.colors.serious
        p >= 0.85f -> Sf.colors.attention
        else -> Sf.colors.accent
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(CircleShape)
            .background(Sf.colors.separator)
    ) {
        Box(
            Modifier
                .fillMaxWidth(p)
                .height(8.dp)
                .clip(CircleShape)
                .background(color)
        )
    }
}

/** Bottom area for a screen's single primary action. */
@Composable
fun BottomActions(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .background(Sf.colors.background)
            .navigationBarsPadding()
            .padding(horizontal = Sf.gutter, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        content = content
    )
}
