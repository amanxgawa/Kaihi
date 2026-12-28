package app.kaihi.android.feature.wizard

import app.kaihi.android.core.mode.AppMode
import app.kaihi.android.feature.wizard.impl.ui.mvi.WizardContract
import app.kaihi.android.feature.wizard.impl.ui.mvi.WizardContract.WizardPage
import org.junit.Assert.assertEquals
import org.junit.Test

class WizardContractTest {

    @Test
    fun `both modes start with strategy overview`() {
        listOf(AppMode.NORMAL, AppMode.ADVANCED).forEach { mode ->
            assertEquals(
                "$mode must start with the strategy overview",
                WizardPage.STRATEGY,
                WizardContract.pagesFor(mode).firstOrNull(),
            )
        }
    }
}
