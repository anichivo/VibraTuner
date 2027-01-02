package com.personal.vibratuner.ui.music

import androidx.annotation.StringRes
import com.personal.vibratuner.R
import com.personal.vibratuner.data.local.db.TrackEntity
import com.personal.vibratuner.data.local.db.TrackSource

/**
 * Фильтр самостоятельных треков в нижней части «Моей коллекции» (Stage 3).
 *
 * DOWNLOADED — скачанные из каталога по одному, YOUTUBE — локальные записи
 * плагина. Треки, скачанные только в составе плейлиста, в `tracks` не попадают,
 * поэтому в фильтре «Скачанные» их нет по построению.
 *
 * Подписи и тексты пустых состояний — ТОЛЬКО из strings.xml. В чипах фильтра
 * НЕТ иконок (в том числе галочки у выбранного): выбор показывается цветом и
 * контейнером.
 */
enum class LibraryTrackFilter(
    @param:StringRes val labelRes: Int,
    @param:StringRes val emptyTextRes: Int
) {
    ALL(R.string.library_filter_all, R.string.library_tracks_empty_all),
    DOWNLOADED(R.string.library_filter_downloaded, R.string.library_tracks_empty_downloaded),
    IMPORTED(R.string.library_filter_imported, R.string.library_tracks_empty_imported),
    YOUTUBE(R.string.library_filter_youtube, R.string.library_tracks_empty_youtube);

    /**
     * Подходит ли трек фильтру. Неизвестное/пустое значение `tracks.source`
     * трактуется как IMPORTED — так же, как при чтении из БД (легаси-строки).
     */
    fun matches(track: TrackEntity): Boolean = when (this) {
        ALL -> true
        DOWNLOADED -> TrackSource.fromValue(track.source) == TrackSource.DOWNLOADED
        IMPORTED -> TrackSource.fromValue(track.source) == TrackSource.IMPORTED
        YOUTUBE -> track.source == TrackSource.YOUTUBE.value
    }
}

/**
 * Чистая функция фильтрации списка треков «Моей коллекции»: источник один —
 * список из Room (`MusicUiState.tracks`), порядок сохраняется. Покрыта
 * JVM-тестом. Для [LibraryTrackFilter.ALL] возвращается исходный список.
 */
fun filterLibraryTracks(
    tracks: List<TrackEntity>,
    filter: LibraryTrackFilter
): List<TrackEntity> = when (filter) {
    LibraryTrackFilter.ALL -> tracks
    else -> tracks.filter(filter::matches)
}

/**
 * Расчёт горизонтальных полей и масштаба шрифта для однострочного ряда чипов
 * фильтра на любой ширине экрана. Гарантирует, что все чипы помещаются в один
 * ряд без переноса и без горизонтальной прокрутки.
 */
internal data class FilterChipRowMetrics(
    val horizontalPaddingPx: Int,
    val fontScaleFactor: Float
)

internal fun computeFilterChipRowMetrics(
    availableWidthPx: Int,
    labelWidthsPx: List<Int>,
    gapPx: Int,
    borderWidthPx: Int,
    preferredPaddingPx: Int,
    minPaddingPx: Int
): FilterChipRowMetrics {
    val count = labelWidthsPx.size
    if (count == 0 || availableWidthPx <= 0) {
        return FilterChipRowMetrics(preferredPaddingPx, 1f)
    }
    val totalTextPx = labelWidthsPx.sum().coerceAtLeast(1)
    val fixedOverheadPx = (count - 1) * gapPx + count * 2 * borderWidthPx
    val maxTotalPaddingPx = count * 2 * preferredPaddingPx
    if (totalTextPx + fixedOverheadPx + maxTotalPaddingPx <= availableWidthPx) {
        return FilterChipRowMetrics(preferredPaddingPx, 1f)
    }
    val minTotalPaddingPx = count * 2 * minPaddingPx
    val remainingForPaddingPx = availableWidthPx - totalTextPx - fixedOverheadPx
    if (remainingForPaddingPx >= minTotalPaddingPx) {
        val perSide = (remainingForPaddingPx / (count * 2)).coerceIn(minPaddingPx, preferredPaddingPx)
        return FilterChipRowMetrics(perSide, 1f)
    }
    val availableForTextPx = (availableWidthPx - fixedOverheadPx - minTotalPaddingPx).coerceAtLeast(1)
    // Небольшой запас (3%) компенсирует округление ширины глифов при уменьшении шрифта.
    val scale = ((availableForTextPx * 0.97f) / totalTextPx.toFloat()).coerceIn(0.45f, 1f)
    return FilterChipRowMetrics(minPaddingPx, scale)
}
