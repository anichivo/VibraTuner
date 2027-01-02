package com.personal.vibratuner

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.personal.vibratuner.core.i18n.AppLocale
import com.personal.vibratuner.core.platform.PlatformCompat
import com.personal.vibratuner.theme.VibraTunerTheme
import com.personal.vibratuner.ui.navigation.MainScreenLayout

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Включение Edge-to-Edge перед setContent: приложение всегда тёмное, поэтому
        // используем SystemBarStyle.dark(TRANSPARENT) — иначе на Android 9 (где нет
        // системной тёмной темы) и в светлой теме Android 10–14 навигационная панель
        // получает светлый scrim поверх белых иконок.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        // Отключение принудительного контрастного scrim на системной панели навигации (API 29+)
        PlatformCompat.disableNavigationBarContrastEnforced(window)
        if (savedInstanceState == null) PlatformCompat.fadeInOnLaunch(this)

        setContent {
            VibraTunerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    MainScreenLayout()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as VibraTunerApplication).youtubePlugin.refresh()
        // Автодочитывание новых файлов из сохранённой папки импорта: старт
        // приложения и КАЖДЫЙ возврат в foreground. Сканирование уходит в
        // фоновый IO-скоуп приложения и не блокирует UI.
        (application as VibraTunerApplication).folderImport.requestRescan("app_foreground")
    }
}
