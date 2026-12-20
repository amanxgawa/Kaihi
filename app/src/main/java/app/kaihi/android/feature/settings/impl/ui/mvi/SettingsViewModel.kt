package app.kaihi.android.feature.settings.impl.ui.mvi

import androidx.compose.runtime.Stable
import app.kaihi.android.R
import app.kaihi.android.core.mode.AppMode
import app.kaihi.android.core.vpn.effectiveSubscriptionUserAgent
import app.kaihi.android.core.vpn.isValidSubscriptionUserAgent
import app.kaihi.android.feature.settings.impl.domain.SettingsPreferences
import app.kaihi.android.platform.ui.mvi.MviViewModel
import app.kaihi.android.platform.ui.util.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

@Stable
@HiltViewModel
internal class SettingsViewModel @Inject constructor(
    private val preferences: SettingsPreferences,
) : MviViewModel<SettingsContract.State, SettingsContract.Intent, SettingsContract.Effect>(
    SettingsContract.State(
        mode = preferences.mode.value,
        ipv6Enabled = preferences.ipv6Enabled.value,
        bypassCountryEnabled = preferences.bypassCountryEnabled.value,
        excludedAppsCount = preferences.excludedPackages.value.size,
        subscriptionUserAgent = preferences.subscriptionUserAgent.value,
        subscriptionHwidEnabled = preferences.subscriptionHwidEnabled.value,
        effectiveSubscriptionUserAgent = effectiveSubscriptionUserAgent(
            customValue = preferences.subscriptionUserAgent.value,
            mode = preferences.mode.value,
        ),
    )
) {

    init {
        preferences.mode
            .onEach { mode ->
                reduce {
                    copy(
                        mode = mode,
                        effectiveSubscriptionUserAgent = effectiveSubscriptionUserAgent(
                            customValue = subscriptionUserAgent,
                            mode = mode,
                        ),
                        isSubscriptionUserAgentDialogVisible =
                            isSubscriptionUserAgentDialogVisible && mode == AppMode.ADVANCED,
                    )
                }
            }
            .launchIn(scope)

        preferences.ipv6Enabled
            .onEach { enabled -> reduce { copy(ipv6Enabled = enabled) } }
            .launchIn(scope)

        preferences.bypassCountryEnabled
            .onEach { enabled -> reduce { copy(bypassCountryEnabled = enabled) } }
            .launchIn(scope)

        preferences.excludedPackages
            .onEach { packages -> reduce { copy(excludedAppsCount = packages.size) } }
            .launchIn(scope)

        preferences.subscriptionHwidEnabled
            .onEach { enabled -> reduce { copy(subscriptionHwidEnabled = enabled) } }
            .launchIn(scope)

        preferences.subscriptionUserAgent
            .onEach { value ->
                reduce {
                    copy(
                        subscriptionUserAgent = value,
                        effectiveSubscriptionUserAgent = effectiveSubscriptionUserAgent(
                            customValue = value,
                            mode = mode,
                        ),
                    )
                }
            }
            .launchIn(scope)
    }

    override suspend fun onIntent(intent: SettingsContract.Intent) {
        when (intent) {
            is SettingsContract.Intent.AdvancedModeToggled -> if (intent.enabled) {
                sendEffect(SettingsContract.Effect.NavigateToAdvancedModeIntro)
            } else {
                preferences.setMode(AppMode.NORMAL)
            }

            is SettingsContract.Intent.Ipv6Toggled -> preferences.setIpv6Enabled(intent.enabled)
            is SettingsContract.Intent.SubscriptionHwidToggled -> preferences.setSubscriptionHwidEnabled(intent.enabled)
            is SettingsContract.Intent.BypassCountryToggled -> preferences.setBypassCountryEnabled(intent.enabled)
            SettingsContract.Intent.ExcludedAppsRequested -> sendEffect(SettingsContract.Effect.NavigateToExcludedApps)
            SettingsContract.Intent.SubscriptionUserAgentRequested -> if (state.value.mode == AppMode.ADVANCED) {
                reduce {
                    copy(
                        isSubscriptionUserAgentDialogVisible = true,
                        subscriptionUserAgentDraft = subscriptionUserAgent.orEmpty(),
                        subscriptionUserAgentError = null,
                    )
                }
            }
            is SettingsContract.Intent.SubscriptionUserAgentChanged -> {
                reduce {
                    copy(
                        subscriptionUserAgentDraft = intent.value,
                        subscriptionUserAgentError = intent.value
                            .takeUnless(::isValidSubscriptionUserAgent)
                            ?.let { UiText.Resource(R.string.settings_subscription_user_agent_invalid) },
                    )
                }
            }
            SettingsContract.Intent.SubscriptionUserAgentSaved -> {
                val draft = state.value.subscriptionUserAgentDraft
                if (!isValidSubscriptionUserAgent(draft)) {
                    reduce {
                        copy(
                            subscriptionUserAgentError =
                                UiText.Resource(R.string.settings_subscription_user_agent_invalid),
                        )
                    }
                } else if (preferences.setSubscriptionUserAgent(draft)) {
                    reduce {
                        copy(
                            isSubscriptionUserAgentDialogVisible = false,
                            subscriptionUserAgentError = null,
                        )
                    }
                }
            }
            SettingsContract.Intent.SubscriptionUserAgentReset -> {
                preferences.setSubscriptionUserAgent(null)
                reduce {
                    copy(
                        isSubscriptionUserAgentDialogVisible = false,
                        subscriptionUserAgentDraft = "",
                        subscriptionUserAgentError = null,
                    )
                }
            }
            SettingsContract.Intent.SubscriptionUserAgentDialogDismissed -> reduce {
                copy(
                    isSubscriptionUserAgentDialogVisible = false,
                    subscriptionUserAgentError = null,
                )
            }
            SettingsContract.Intent.ViewLogsRequested -> sendEffect(SettingsContract.Effect.NavigateToLogs)
            SettingsContract.Intent.BackRequested -> sendEffect(SettingsContract.Effect.NavigateBack)
        }
    }
}
