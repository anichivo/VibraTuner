package com.personal.vibratuner.data.youtube

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.personal.vibratuner.R
import com.personal.vibratuner.theme.VibraTunerTheme
import com.personal.vibratuner.ui.music.YouTubeDialog
import com.personal.vibratuner.ui.music.YouTubeStatus
import java.io.File
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test

class YouTubeDialogTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = MainScope()
    private var failure: String? = null
    private val engine = object : YouTubeEngine {
        override suspend fun version() = "1"
        override suspend fun update(): EngineState {
            failure = null
            return EngineState(EngineStatus.UPDATED, "2")
        }
        override suspend fun getInfo(id: String): YouTubeVideo {
            failure?.let { error(it) }
            return YouTubeVideo(id, "Звуки ночного леса", "Тест", 5405, emptyList())
        }
        override suspend fun download(
            video: YouTubeVideo, clip: Clip, dir: File, report: (DownloadProgress) -> Unit
        ): File = kotlinx.coroutines.awaitCancellation()
    }

    @After fun finish() = scope.cancel()

    private fun createManager(): YouTubeManager {
        val library = object : YouTubeLibrary {
            override suspend fun reuse(video: YouTubeVideo, clip: Clip) = false
            override suspend fun save(video: YouTubeVideo, clip: Clip, file: File) = Unit
        }
        return YouTubeManager(scope, { true }, engine, library, context.cacheDir) {}
    }

    private fun open(message: String): YouTubeManager {
        failure = message
        val manager = createManager()
        compose.setContent { VibraTunerTheme { YouTubeDialog(manager) {} } }
        compose.onNodeWithText(context.getString(R.string.youtube_link)).performTextInput("youtu.be/AbCd0123_-z")
        compose.waitUntil(5000) { manager.task.value.error != null }
        return manager
    }

    @Test fun collapsedPreparationReopensWithSameClipAndStableStatusRow() {
        val manager = createManager()
        val video = YouTubeVideo("AbCd0123_-z", "Лес", "Тест", 5405, emptyList())
        val clip = Clip(60, 120)
        manager.download(video, clip)
        val visible = mutableStateOf(true)
        compose.setContent {
            VibraTunerTheme {
                YouTubeStatus(manager) { visible.value = true }
                if (visible.value) YouTubeDialog(manager) { visible.value = false }
            }
        }
        val collapse = compose.onNodeWithText(context.getString(R.string.author_description_collapse))
        collapse.performClick()
        val status = compose.onNodeWithText(context.getString(R.string.youtube_preparing))
        status.assertIsDisplayed().performClick()
        collapse.assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.youtube_audio_only)).assertIsDisplayed()
        compose.onNodeWithText("01:00").assertExists()
        collapse.performClick()
        status.assertIsDisplayed()
        manager.cancel()
    }

    @Test fun updateAndRetryShowTheLongTrackEditor() {
        val manager = open("HTTP Error 403: Forbidden")
        compose.onNodeWithText(context.getString(R.string.youtube_update)).performScrollTo().performClick()
        compose.waitUntil(5000) { manager.engineState.value.status == EngineStatus.UPDATED }
        compose.onNodeWithText(context.getString(R.string.youtube_updated, "2")).assertExists()
        compose.onNodeWithText(context.getString(R.string.youtube_update)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.author_retry_action)).performClick()
        compose.waitUntil(5000) { manager.task.value.video != null }
        compose.onNodeWithText("00:00 – 90:05").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.youtube_selection)).assertExists()
        compose.onNodeWithText("Мбит", substring = true).assertDoesNotExist()
        compose.onNodeWithText("≈", substring = true).assertDoesNotExist()
    }

    @Test fun newFailureAfterUpdateShowsOnlyRetry() {
        val manager = open("HTTP Error 403")
        compose.onNodeWithText(context.getString(R.string.youtube_update)).performScrollTo().performClick()
        compose.waitUntil(5000) { manager.engineState.value.status == EngineStatus.UPDATED }
        failure = "HTTP Error 403"
        compose.onNodeWithText(context.getString(R.string.author_retry_action)).performClick()
        compose.waitUntil(5000) { manager.task.value.error == YouTubeError.EXTRACTOR }
        compose.onNodeWithText(context.getString(R.string.youtube_extractor)).assertExists()
        compose.onNodeWithText(context.getString(R.string.youtube_update)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.author_retry_action)).assertExists()
    }

    @Test fun connectionErrorHasNoEngineButton() {
        open("[youtube] Connection reset by peer")
        compose.onNodeWithText(context.getString(R.string.youtube_connection)).assertExists()
        compose.onNodeWithText(context.getString(R.string.youtube_update)).assertDoesNotExist()
    }
}
