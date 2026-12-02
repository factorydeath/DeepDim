# DeepDim

[English](README.md) · **Русский**

[![Android CI](https://github.com/factorydeath/DeepDim/actions/workflows/android.yml/badge.svg)](https://github.com/factorydeath/DeepDim/actions/workflows/android.yml)
[![MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

![DeepDim](docs/banner.png)

DeepDim затемняет экран Android ниже системного минимума яркости. Пять
независимых слоёв — вуаль, оверлей Accessibility, Extra Dim, аппаратная яркость
и тёплая тонировка — складываются, поэтому экран можно сделать заметно темнее,
чем позволяет ползунок яркости, не теряя возможности вернуться к читаемому
изображению.

## Возможности

- **Слои затемнения** — вуаль, оверлей Accessibility, Extra Dim, аппаратная
  яркость и тёплая тонировка; у каждого слоя свой уровень.
- **Пресеты** — Чтение, Ночь, Кино, Макс, Выкл.
- **Автоматизация** — таймер сна с обратным отсчётом в уведомлении и ночное
  расписание, которое утром возвращает прежнее состояние.
- **Быстрый доступ** — плитка в шторке, ярлыки и четыре виджета.
- **Правила для приложений** — дополнительная вуаль и тонировка для выбранных
  приложений.
- **Кнопки громкости** — регулируют затемнение, когда ничего не играет
  (опционально).
- **Чистые скриншоты** — затемнение, которого нет на снимках экрана.
- **Root по желанию** — Extra Dim, прямая запись в подсветку и выдача разрешений
  одной кнопкой.
- **Без сети** — нет разрешения `INTERNET`, рекламы и телеметрии; интерфейс на
  русском и английском.

## Слои

| Слой | Как работает | Предел | Что нужно |
| --- | --- | --- | --- |
| Вуаль | `TYPE_APPLICATION_OVERLAY`, глубина — прозрачность окна | 80% из-за пропуска касаний; 95% с оверлеем Accessibility | Разрешение «Поверх других приложений» |
| Оверлей Accessibility | `TYPE_ACCESSIBILITY_OVERLAY` поверх системных панелей, не скрывается `hideOverlayWindows()` | 95% | Служба Accessibility |
| Extra Dim | `reduce_bright_colors_*` | 80% | Root |
| Аппаратная яркость | `Settings.System`, `DisplayManager` (API 36.1+), `/sys/class/backlight` | Не ниже 3% | `WRITE_SETTINGS` или root |
| Тёплая тонировка | Янтарный оттенок внутри вуали | 30% непрозрачности вуали | — |

Почему вуаль останавливается на 80%, как устроен журнал отката и подтверждение
глубокого режима — в [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Безопасность

Глубокое затемнение легко делает экран нечитаемым, поэтому у каждого способа
включить есть способ выключить:

- удержание плавающей кнопки у правого края выключает затемнение — на большой
  глубине она видна всегда;
- глубокий режим просит подтверждение и сам откатывается через 10 секунд без
  нажатия;
- три нажатия «тише» (со службой Accessibility) или кнопка в уведомлении
  выключают затемнение сразу;
- исходные яркость, подсветка и Extra Dim записываются в журнал до изменения
  и восстанавливаются после краша, Force stop или перезагрузки.

## Требования

Android 8.0 (API 26) и новее. Root не обязателен и не запрашивается без явного
нажатия.

## Сборка

```bash
git clone https://github.com/factorydeath/DeepDim.git
cd DeepDim
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Нужны JDK 17 и Android SDK 37 (`platforms;android-37.0`,
`build-tools;37.0.0`). Версия берётся из `version.properties`;
`./gradlew testDebugUnitTest lintDebug` запускает JVM-тесты и lint.

Релиз подписывается ключом из окружения; без него сборка падает:

```bash
export DEEPDIM_KEYSTORE_FILE=/path/to/deepdim.jks
export DEEPDIM_KEYSTORE_PASSWORD=...
export DEEPDIM_KEY_ALIAS=deepdim
export DEEPDIM_KEY_PASSWORD=...
./gradlew assembleRelease
```

`tools/build_apk.sh` собирает тот же APK без Gradle
(aapt2 → javac → d8 → zipalign → apksigner); с `--unsigned` — только для
проверки сборки.

## Структура

| Путь | Содержимое |
| --- | --- |
| `app/src/main/java/com/deepdim/` | Код приложения (Java, без AndroidX) |
| `app/src/main/res/` | Layouts, drawables, строки (ru/en) |
| `app/src/test/java/com/deepdim/` | JVM-тесты состояния и логики безопасности |
| `docs/` | Баннер и описание архитектуры |
| `tools/build_apk.sh` | Сборка без Gradle |

## Лицензия

MIT. См. [LICENSE](LICENSE).
