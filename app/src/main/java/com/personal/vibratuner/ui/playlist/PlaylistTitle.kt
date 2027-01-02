package com.personal.vibratuner.ui.playlist

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.personal.vibratuner.R
import com.personal.vibratuner.data.local.db.PlaylistEntity
import com.personal.vibratuner.data.local.db.PlaylistSummary

@Composable
internal fun PlaylistSummary.displayTitle(): String = playlistTitle(id, name)

@Composable
internal fun playlistTitle(id: Long, name: String?): String = when (id) {
    PlaylistEntity.FAVORITES_PLAYLIST_ID -> stringResource(R.string.playlist_favorites_name)
    PlaylistEntity.GENERATED_PLAYLIST_ID -> stringResource(R.string.playlist_generated_name)
    else -> name.orEmpty()
}
