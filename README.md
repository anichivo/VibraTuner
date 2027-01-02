# VibraTuner — плеер для вибродинамика на Android

VibraTuner — бесплатное приложение для борьбы с шумными соседями. По расписанию включает на виброколонке звуки для соседей.

<p>
  <a href="https://github.com/anichivo/VibraTuner/releases/latest/download/VibraTuner.apk">
    <img src="https://img.shields.io/badge/Скачать_VibraTuner_APK-D97757?style=for-the-badge&logo=android&logoColor=white" alt="Скачать VibraTuner для Android (APK)">
  </a>
  <a href="https://github.com/anichivo/VibraTuner/releases/latest/download/VibraTuner-YouTube.apk">
    <img src="https://img.shields.io/badge/Плагин_YouTube_APK-262624?style=for-the-badge&logo=youtube&logoColor=D97757" alt="Скачать плагин YouTube для VibraTuner (APK)">
  </a>
</p>

**Android 9+** · Без рекламы и регистрации · [Сайт VibraTuner](https://vibratuner.github.io/)

<p align="center">
  <a href="https://vibratuner.github.io/">
    <img src="docs/site-banner.png" width="100%" alt="VibraTuner — подробнее о приложении на сайте vibratuner.github.io">
  </a>
</p>

<details>
<summary>Интерфейс приложения</summary>

<p align="center">
  <img src="screenshots/MyGallery.jpg" width="32%" alt="Моя коллекция — плейлисты и треки в VibraTuner">
  <img src="screenshots/Playlists.jpg" width="32%" alt="Каталог звуков и готовых плейлистов">
  <img src="screenshots/Generator.jpg" width="32%" alt="Генератор частот, сабвуфера и белого шума">
</p>
<p align="center">
  <img src="screenshots/Raspisanie.jpg" width="32%" alt="Расписание сеансов по дням недели">
  <img src="screenshots/Microsounds.jpg" width="32%" alt="Микрозвуки и часы тишины">
  <img src="screenshots/Equalizer.jpg" width="32%" alt="Эквалайзер с усилением басов и эффектами">
</p>

</details>

## Звуки для виброколонки

- **Генератор** создаёт случайный бит, басы. 
- **Эквалайзер** усиливает басы, приглушает высокие частоты, добавляет эхо и меняет скорость трека.
- **Каталог звуков** — треки и плейлисты для прослушивания онлайн и без интернета. Можно добавить свои звуки из памяти устройства.
- **[Плагин YouTube (APK)](https://github.com/anichivo/VibraTuner/releases/latest/download/VibraTuner-YouTube.apk)** скачивает аудио с YouTube по ссылке. Для длинных видео можно выбрать фрагмент для скачивания.

## Расписание и режимы работы

- **Сеансы по расписанию** — разовый запуск или повтор по дням недели. Трек или плейлист играет от 1 минуты до 24 часов.
- **Микрозвуки** — короткие, но громкие звуки, которые звучат через заданные интервалы. Микрозвуки нужны, чтобы регулярно вмешиваться в личное пространство шуманоидов.
- **Прерывистая музыка** чередует воспроизведение и паузы, например 10 минут музыки и 5 минут тишины. Такая чередующаяся музыка раздражает сильнее, чем непрерывная.
- **Таймер выключения** останавливает музыку через заданное время.
- **«Только с выбранной колонкой»** — если Bluetooth-колонка отключена, звуки не будут проигрываться через динамик телефона или через другое Bluetooth-устройство. 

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
