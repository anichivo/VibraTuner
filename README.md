# VibraTuner — плеер для вибродинамика на Android

VibraTuner — бесплатное приложение для борьбы с шумными соседями. По расписанию плеер включает на виброколонке музыку, низкочастотный гул или звуки ремонта.

[![Скачать VibraTuner для Android (APK)](https://img.shields.io/badge/Скачать_VibraTuner_APK-2ea44f?style=for-the-badge&logo=android&logoColor=white)](https://github.com/anichivo/VibraTuner/releases/latest/download/VibraTuner.apk)

**Android 9+** · Без рекламы и регистрации · [Сайт VibraTuner](https://vibratuner.github.io/)

<p align="center">
  <img src="screenshots/generator.png" width="24%" alt="Генератор частот и белого шума в VibraTuner">
  <img src="screenshots/editor.png" width="24%" alt="Настройка ритма и тона 52 Гц для вибродинамика">
  <img src="screenshots/equalizer.png" width="24%" alt="Эквалайзер с усилением басов">
  <img src="screenshots/microsounds.png" width="24%" alt="Микрозвуки и часы тишины">
</p>

## Звуки для виброколонки

- **Генератор частот** помогает найти частоту, на которой вибрация сильнее всего. Доступны ровный тон, пульсация, удары и белый шум.
- **Эквалайзер** усиливает басы, приглушает высокие частоты, добавляет эхо и меняет скорость трека.
- **Каталог звуков** — треки и плейлисты для прослушивания онлайн и без интернета. В «Мою коллекцию» можно добавить свои файлы и папки.
- **[Плагин YouTube (APK)](https://github.com/anichivo/VibraTuner/releases/latest/download/VibraTuner-YouTube.apk)** скачивает аудио с YouTube по ссылке. Для видео от 45 минут можно выбрать фрагмент.

## Расписание и режимы работы

- **Сеансы по расписанию** — разовый запуск или повтор по дням недели. Трек или плейлист играет от 1 минуты до 24 часов.
- **Микрозвуки** — хлопок двери, скрежет мебели, шум перфоратора или своя запись. Звучат через случайные интервалы. «Часы тишины» отключают все микрозвуки.
- **«Включение колонки»** имитирует сигнал запуска перед сеансом. **«Фейк-включение колонки»** проигрывает тот же сигнал в случайное время без запуска музыки.
- **Прерывистая музыка** чередует воспроизведение и паузы, например 10 минут музыки и 5 минут тишины.
- **Таймер выключения** останавливает музыку через заданное время.
- **«Только с выбранной колонкой»** — если Bluetooth-колонка отключена, плеер пропускает сеансы и микрозвуки.

<details>
<summary>Сборка из исходников</summary>

## Сборка

JDK 17+, Android SDK 36 и Build Tools 36.0.0. Путь к SDK — в `ANDROID_HOME`.

```powershell
.\gradlew.bat --quiet assembleDebug
.\gradlew.bat --quiet testDebugUnitTest
.\gradlew.bat --quiet assembleCompact
.\scripts\verify-youtube-apks.ps1
```

[Устройство проекта](docs/STATE.md) · [Проверки](docs/AUDIT.md) · [Формат каталога](docs/CATALOG_ICONS.md)

</details>

[Лицензия MIT](LICENSE)
