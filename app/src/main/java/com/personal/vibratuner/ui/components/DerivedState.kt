package com.personal.vibratuner.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow

/** Подписка учитывает жизненный цикл, UI обновляется только при изменении выбранных полей. */
@Composable
internal fun <T, R> StateFlow<T>.collectDerivedStateWithLifecycle(select: (T) -> R): State<R> {
    val source = collectAsStateWithLifecycle()
    return remember(source, select) {
        derivedStateOf(structuralEqualityPolicy()) { select(source.value) }
    }
}
