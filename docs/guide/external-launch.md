# Запуск игры из внешнего лаунчера (Beacon, Daijishō и т. п.)

Пакет: `org.vita3k.redux`. Активность: `org.vita3k.emulator.Emulator`.

Команда `am start` для кастомного запуска (подставьте TITLE_ID игры, например `PCSE00001`):

    am start -n org.vita3k.redux/org.vita3k.emulator.Emulator -a LAUNCH_TITLE_ID

Равнозначные варианты:

    am start -n org.vita3k.redux/org.vita3k.emulator.Emulator --es title_id TITLE_ID
    am start -n org.vita3k.redux/org.vita3k.emulator.Emulator --es AppStartParameters "-r,TITLE_ID"

TITLE_ID — код игры из списка Vita3R (в карточке игры). Если лаунчер умеет подставлять переменные, используйте
его шаблон для кода игры вместо TITLE_ID. Игра запускается сразу, главное меню эмулятора пропускается.
