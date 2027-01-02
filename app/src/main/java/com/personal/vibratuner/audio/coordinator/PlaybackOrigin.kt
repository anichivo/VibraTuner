package com.personal.vibratuner.audio.coordinator

/**
 * Источник текущего воспроизведения — откуда пользователь (или сеанс) запустил трек.
 * Живёт только в памяти сервиса/UI (в Room и DataStore не сохраняется) и используется
 * мини-плеером, чтобы по тапу на название открыть точное место воспроизведения.
 */
sealed interface PlaybackOrigin {
    /** Список треков «Моей коллекции» (или восстановленная сессия библиотеки). */
    data object Library : PlaybackOrigin

    /** Живой сигнал на вкладке «Генератор». */
    data object Generator : PlaybackOrigin

    /** Локальный плейлист (включая «Любимое», «Созданные треки» и копии каталога). */
    data class LocalPlaylist(val playlistId: Long) : PlaybackOrigin

    /** Плейлист каталога «От автора» (read-only экран). */
    data class AuthorPlaylist(val authorPlaylistId: String) : PlaybackOrigin
}
