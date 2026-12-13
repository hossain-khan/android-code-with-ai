package dev.hossain.codematex.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.hossain.codematex.data.model.CourseSource
import dev.hossain.codematex.ui.theme.CodeWithAIAppTheme
import dev.hossain.codematex.ui.theme.ThemePreviews

/**
 * Clickable attribution pill indicating whether a course comes from an official vendor
 * documentation repository or a community-maintained resource, opening [CourseSource.sourceUrl].
 */
@Composable
fun CourseSourceBadge(
    source: CourseSource,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val uriHandler = LocalUriHandler.current
    val containerColor =
        if (source.isOfficial) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        }
    val contentColor =
        if (source.isOfficial) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        }
    val borderColor =
        if (source.isOfficial) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        }
    val leadingIcon =
        if (source.isOfficial) {
            Icons.Default.Verified
        } else {
            Icons.Default.Groups
        }

    ComponentTooltip(tooltip = "Open source repository: ${source.sourceUrl}") {
        Surface(
            onClick = {
                if (onClick != null) {
                    onClick()
                } else {
                    uriHandler.openUri(source.sourceUrl)
                }
            },
            shape = CircleShape,
            color = containerColor,
            contentColor = contentColor,
            border = BorderStroke(1.dp, borderColor),
            modifier =
                modifier
                    .accessibleFocusOutline(shape = CircleShape)
                    .handHoverIcon()
                    .semantics {
                        role = Role.Button
                        contentDescription = "${source.label}, opens source repository"
                    },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = source.label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

@ThemePreviews
@Composable
private fun CourseSourceBadgePreview() {
    CodeWithAIAppTheme(dynamicColor = false) {
        Surface {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CourseSourceBadge(
                    source =
                        CourseSource(
                            label = "Official • JetBrains",
                            sourceUrl = "https://github.com/JetBrains/kotlin-web-site",
                            isOfficial = true,
                        ),
                )
                CourseSourceBadge(
                    source =
                        CourseSource(
                            label = "Community • Go by Example",
                            sourceUrl = "https://github.com/mmcgrana/gobyexample",
                            isOfficial = false,
                        ),
                )
            }
        }
    }
}
