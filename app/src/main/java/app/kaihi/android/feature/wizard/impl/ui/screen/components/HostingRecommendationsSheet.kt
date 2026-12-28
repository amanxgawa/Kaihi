package app.kaihi.android.feature.wizard.impl.ui.screen.components

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.kaihi.android.R
import app.kaihi.android.platform.ui.icons.KaihiIcons
import app.kaihi.android.platform.ui.theme.JetBrainsMono
import app.kaihi.android.platform.ui.theme.dimens
import kotlinx.coroutines.launch
import timber.log.Timber

internal data class RecommendedHoster(
    val name: String,
    val regions: String,
    @param:StringRes val descriptionRes: Int,
    val url: String,
    @param:DrawableRes val iconRes: Int,
)

// URLs are placeholders for the maintainer to replace with live referral links.
internal val RECOMMENDED_HOSTERS = listOf(
    RecommendedHoster(
        name = "Senko Digital",
        regions = "DE · FI · NL",
        descriptionRes = R.string.wizard_hosting_senko_desc,
        url = "https://ref.placeholder.invalid/senko-digital",
        iconRes = R.drawable.ic_hoster_senko,
    ),
    RecommendedHoster(
        name = "Waicore",
        regions = "EU",
        descriptionRes = R.string.wizard_hosting_waicore_desc,
        url = "https://ref.placeholder.invalid/waicore",
        iconRes = R.drawable.ic_hoster_waicore,
    ),
    RecommendedHoster(
        name = "TakeHost",
        regions = "EU · US",
        descriptionRes = R.string.wizard_hosting_takehost_desc,
        url = "https://ref.placeholder.invalid/takehost",
        iconRes = R.drawable.ic_hoster_takehost,
    ),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HostingRecommendationsSheet(onDismiss: () -> Unit) {
    val dimens = MaterialTheme.dimens
    val uriHandler = LocalUriHandler.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val outlineColor = MaterialTheme.colorScheme.outlineVariant
    val dismissWithAnimation: () -> Unit = {
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            if (!sheetState.isVisible) {
                onDismiss()
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.drawWithContent {
            drawContent()
            val strokeWidth = 1.dp.toPx()
            val radius = 28.dp.toPx()
            // Keep the stroke on the rounded top contour, clear of the bottom edge.
            clipRect(bottom = radius) {
                drawRoundRect(
                    color = outlineColor,
                    topLeft = Offset(strokeWidth / 2, strokeWidth / 2),
                    size = Size(size.width - strokeWidth, size.height - strokeWidth),
                    cornerRadius = CornerRadius(radius - strokeWidth / 2),
                    style = Stroke(width = strokeWidth),
                )
            }
        },
        sheetState = sheetState,
        shape = shape,
        scrimColor = Color.Black.copy(alpha = 0.65f),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = dimens.l, end = dimens.l, bottom = dimens.l),
            verticalArrangement = Arrangement.spacedBy(dimens.l),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(dimens.xs),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.wizard_hosting_sheet_title),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    IconButton(onClick = dismissWithAnimation) {
                        Icon(
                            imageVector = KaihiIcons.Outlined.Close,
                            contentDescription = stringResource(R.string.wizard_hosting_sheet_close),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.wizard_hosting_sheet_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column {
                    RECOMMENDED_HOSTERS.forEachIndexed { index, hoster ->
                        if (index > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        RecommendedHosterRow(
                            hoster = hoster,
                            onClick = {
                                runCatching { uriHandler.openUri(hoster.url) }
                                    .onFailure { Timber.w(it, "Could not open hosting referral link") }
                            },
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.wizard_hosting_sheet_disclosure),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RecommendedHosterRow(hoster: RecommendedHoster, onClick: () -> Unit) {
    val dimens = MaterialTheme.dimens

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(dimens.l),
        horizontalArrangement = Arrangement.spacedBy(dimens.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier.size(40.dp),
            color = MaterialTheme.colorScheme.background,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Image(
                    painter = painterResource(hoster.iconRes),
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                    contentScale = ContentScale.Fit,
                    colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onBackground),
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(dimens.s),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(dimens.m),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = hoster.name,
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    shape = RoundedCornerShape(4.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Text(
                        text = hoster.regions,
                        modifier = Modifier.padding(horizontal = dimens.s, vertical = dimens.xs),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = stringResource(hoster.descriptionRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Icon(
            imageVector = KaihiIcons.Outlined.OpenInNew,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
