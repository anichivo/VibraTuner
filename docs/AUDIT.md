# Проверка VibraTuner

## Локально

Выполните [сборку и тесты обоих модулей](../README.md#сборка).
Скрипт `verify-youtube-apks.ps1` выводит размеры готовых `compact` APK в байтах.
Он проверяет подписи, отсутствие движка в основном APK и наличие библиотек
плагина для `armeabi-v7a` и `arm64-v8a`.

Запустите дополнительные проверки из корня проекта в PowerShell.

```powershell
.\gradlew.bat --quiet lintDebug
python tools/verify_playlist_sql.py
git diff --check
```

Скрипт SQL проверяет переходы 7 → 8 и 8 → 9 на базе в памяти.
Для остальных миграций нужны отдельные тесты. Отчёты Gradle находятся
в `app/build/reports/` и `youtube-plugin/build/reports/`.

## На телефоне или эмуляторе

| Действие | Ожидаемый результат |
| --- | --- |
| Установить обновление поверх прежней версии с той же подписью | Библиотека, настройки и расписание сохранились |
| Дважды импортировать одну папку | Новые файлы добавлены один раз |
| Скачать плейлист, отключить сеть и запустить трек | Музыка играет из локальной копии |
| Запустить сеанс с заблокированным экраном и дождаться микрозвука | Музыка прерывается и продолжается с прежней позиции |
| Совместить окно микрозвука с «Часами тишины» | В тишину микрозвук не запускается |
| Включить «Только с выбранной колонкой» и отключить колонку до старта | Сеанс пропущен, телефон молчит |
| Поставить сеанс на паузу, затем остановить его в режиме «От максимума» | Исходная громкость возвращается. Изменения пользователя сохраняются |
| Воспроизвести сеанс в режиме «От громкости Android» | Системный уровень не меняется |
| Установить или заменить плагин при открытых настройках | Приложение обнаруживает плагин без перезапуска |
| Удалить плагин после загрузки аудио | Трек остаётся в коллекции и воспроизводится |
| Переключить язык в настройках (Системный / Русский / English) | Интерфейс, справка и названия встроенных микрозвуков обновляются |

## Инструментальные тесты

На подключённом тестовом устройстве выполните `.\gradlew.bat :app:connectedDebugAndroidTest`.
Проверка несовместимого протокола требует установленного плагина.

Сетевой тест обновления yt-dlp запускается отдельно и может изменить версию движка
на устройстве. Для него установите оба APK и тестовый пакет с одной подписью.

```powershell
.\gradlew.bat :app:installDebug :app:installDebugAndroidTest :youtube-plugin:installCompact
adb shell am instrument -w -e youtubeNetwork true -e class com.personal.vibratuner.data.youtube.YouTubePluginTest com.personal.vibratuner.test/androidx.test.runner.AndroidJUnitRunner
```

Для замера на тестовом устройстве с установленными APK и тестовым пакетом запустите
следующую команду. Тест запрашивает сведения о разговорном ролике «Me at the zoo»,
скачивает аудио и фрагмент во временную папку и удаляет её. Время запроса и загрузки
видно в Logcat по тегу `YouTubeTiming`. Для замера без кеша перезапустите процесс плагина.

```powershell
adb shell am instrument -w -e youtubeTiming true -e class com.personal.vibratuner.data.youtube.YouTubePluginTest#spokenVideoTiming com.personal.vibratuner.test/androidx.test.runner.AndroidJUnitRunner
```

Для проверки замены на отдельном тестовом эмуляторе с установленным плагином
запустите тест ниже. После сообщения `Ready for replacement` в Logcat замените
плагин APK с той же подписью. После `Ready for removal` удалите плагин.
На каждый шаг даётся 45 секунд. Тест проверит воспроизведение сохранённого аудио.

```powershell
adb shell am instrument -w -e youtubeReplace true -e class com.personal.vibratuner.data.youtube.YouTubeLibraryTest#localTrackWorksWithoutPlugin com.personal.vibratuner.test/androidx.test.runner.AndroidJUnitRunner
```
