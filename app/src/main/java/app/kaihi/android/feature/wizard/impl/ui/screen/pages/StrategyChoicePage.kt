package app.kaihi.android.feature.wizard.impl.ui.screen.pages

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kaihi.android.R
import app.kaihi.android.feature.wizard.impl.ui.screen.components.WizardPage
import app.kaihi.android.platform.ui.icons.KaihiIcons
import app.kaihi.android.platform.ui.theme.JetBrainsMono
import app.kaihi.android.platform.ui.theme.dimens

@Composable
internal fun StrategyChoicePage(
    showTechStack: Boolean,
    modifier: Modifier = Modifier,
) {
    val dimens = MaterialTheme.dimens

    WizardPage(modifier = modifier) {
        Spacer(modifier = Modifier.height(dimens.l))

        FastStartEmblem()

        Spacer(modifier = Modifier.height(dimens.xl))

        Text(
            text = stringResource(R.string.wizard_strategy_fast_start_title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )

        Spacer(modifier = Modifier.height(dimens.m))

        Text(
            text = stringResource(R.string.wizard_strategy_fast_start_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (showTechStack) {
            Spacer(modifier = Modifier.height(dimens.l))
            TechStackRow()
        }

        Spacer(modifier = Modifier.height(dimens.l + dimens.m))

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Spacer(modifier = Modifier.height(dimens.l + dimens.m))

        Column(verticalArrangement = Arrangement.spacedBy(dimens.l + dimens.s)) {
            StrategyPoint(
                icon = KaihiIcons.Outlined.Shield,
                title = stringResource(R.string.wizard_strategy_point_https_title),
                subtitle = stringResource(R.string.wizard_strategy_point_https_body),
            )
            StrategyPoint(
                icon = KaihiIcons.Outlined.Dns,
                title = stringResource(R.string.wizard_strategy_point_clean_title),
                subtitle = stringResource(R.string.wizard_strategy_point_clean_body),
            )
            StrategyPoint(
                icon = KaihiIcons.Outlined.Cable,
                title = stringResource(R.string.wizard_strategy_point_no_domain_title),
                subtitle = stringResource(R.string.wizard_strategy_point_no_domain_body),
            )
        }

        Spacer(modifier = Modifier.height(dimens.xl))

        Row(horizontalArrangement = Arrangement.spacedBy(dimens.m)) {
            Icon(
                imageVector = KaihiIcons.Outlined.Info,
                contentDescription = null,
                modifier = Modifier.padding(top = dimens.xs).size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.wizard_strategy_future_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FastStartEmblem() {
    val outline = MaterialTheme.colorScheme.outlineVariant
    val surface = MaterialTheme.colorScheme.surfaceContainerLow

    Box(modifier = Modifier.size(80.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val strokeWidth = 1.dp.toPx()
            drawCircle(
                color = outline,
                radius = size.minDimension / 2 - strokeWidth / 2,
                style = Stroke(
                    width = strokeWidth,
                    pathEffect = PathEffect.dashPathEffect(
                        floatArrayOf(4.dp.toPx(), 4.dp.toPx()),
                    ),
                ),
            )
            val innerRadius = 56.dp.toPx() / 2 - strokeWidth / 2
            drawCircle(color = surface, radius = innerRadius)
            drawCircle(
                color = outline,
                radius = innerRadius,
                style = Stroke(width = strokeWidth),
            )
        }
        Icon(
            imageVector = KaihiIcons.Outlined.RocketLaunch,
            contentDescription = null,
            modifier = Modifier.size(30.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TechStackRow() {
    val dimens = MaterialTheme.dimens

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(dimens.m),
        verticalArrangement = Arrangement.spacedBy(dimens.m),
    ) {
        listOf("xray-core", "vless", "xhttp", "reality").forEach { tech ->
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Text(
                    text = tech,
                    modifier = Modifier.padding(horizontal = dimens.m, vertical = dimens.s),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
        }
    }
}

@Composable
private fun StrategyPoint(
    icon: ImageVector,
    title: String,
    subtitle: String,
) {
    val dimens = MaterialTheme.dimens

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(dimens.l),
    ) {
        Surface(
            modifier = Modifier.padding(top = dimens.xs).size(36.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(dimens.xs),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
