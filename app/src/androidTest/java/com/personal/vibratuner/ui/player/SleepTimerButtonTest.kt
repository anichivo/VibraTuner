package com.personal.vibratuner.ui.player

import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.personal.vibratuner.theme.VibraTunerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SleepTimerButtonTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun rowsHaveSpaceAndLongPresetsSendMinutes() {
        val changes = mutableListOf<Int?>()
        compose.setContent {
            VibraTunerTheme {
                SleepTimerButton(
                    timer = null,
                    onChange = { changes.add(it) },
                    showDialog = true,
                    onShowDialogChange = {}
                )
            }
        }

        val first = compose.onNodeWithText("10 мин").getUnclippedBoundsInRoot()
        val second = compose.onNodeWithText("2 часа").getUnclippedBoundsInRoot()
        assertTrue(second.top > first.bottom)
        compose.onNodeWithText("4 часа").performScrollTo().performClick()
        compose.onNodeWithText("6 часов").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(240, 360), changes) }
    }
}
