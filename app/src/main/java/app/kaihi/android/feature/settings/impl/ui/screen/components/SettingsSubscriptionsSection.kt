package app.kaihi.android.feature.settings.impl.ui.screen.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import app.kaihi.android.R
import app.kaihi.android.platform.ui.theme.dimens

@Composable
internal fun SettingsSubscriptionsSection(
    effectiveUserAgent: String,
    onUserAgentClick: () -> Unit,
    hwidEnabled: Boolean,
    onHwidToggled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dimens = MaterialTheme.dimens

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(dimens.m)) {
        Text(
            text = stringResource(id = R.string.settings_subscriptions_section_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        SettingsActionRow(
            title = stringResource(id = R.string.settings_subscription_user_agent_title),
            description = effectiveUserAgent,
            onClick = onUserAgentClick,
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = hwidEnabled,
                    role = Role.Switch,
                    onValueChange = onHwidToggled,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(dimens.m),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(id = R.string.settings_subscription_hwid_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(id = R.string.settings_subscription_hwid_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = hwidEnabled, onCheckedChange = null)
        }
    }
}
