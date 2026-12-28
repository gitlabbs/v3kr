# Запуск игры из внешнего лаунчера (Beacon, Daijishō и т. п.)

Пакет: `org.vita3k.redux`. Активность: `org.vita3k.emulator.Emulator`.

Команда `am start` для кастомного запуска (подставьте TITLE_ID игры, например `PCSE00001`):

    am start -n org.vita3k.redux/org.vita3k.emulator.Emulator -a LAUNCH_TITLE_ID

Равнозначные варианты:

    am start -n org.vita3k.redux/org.vita3k.emulator.Emulator --es title_id TITLE_ID
    am start -n org.vita3k.redux/org.vita3k.emulator.Emulator --es AppStartParameters "-r,TITLE_ID"

TITLE_ID — код игры из списка Vita3R (в карточке игры). Если лаунчер умеет подставлять переменные, используйте
его шаблон для кода игры вместо TITLE_ID. Игра запускается сразу, главное меню эмулятора пропускается.

Пример для Beacon (оба варианта работают, код игры можно передавать любым из способов выше):

    am start -n org.vita3k.redux/org.vita3k.emulator.MainActivity --esa AppStartParameters "-r,TITLE_ID"
    am start -n org.vita3k.redux/org.vita3k.emulator.Emulator --es AppStartParameters "-r TITLE_ID"

Любой текстовый extra, содержащий код вида `PCSE00277`, распознаётся. Запуск через `MainActivity` и прямой запуск
`Emulator` в только что созданном процессе проходят через обычный старт приложения (разрешения, список игр), потом игра
запускается так же, как нажатием в списке.

## Одна команда для всех игр (Beacon: файлы-ярлыки .psvita / .txt)

Лаунчер подставляет в команду переменные выбранного файла-ярлыка. Код игры берётся автоматически:
1. из имени или пути файла (`.../PCSE00277.psvita`, `.../PCSE00277.txt`, также из `content://` ссылки);
2. из содержимого файла, если там только код игры (`Undertale.psvita` с текстом `PCSE00277`).

Примеры универсальной команды:

    am start -n org.vita3k.redux/org.vita3k.emulator.MainActivity -d {file_uri}
    am start -n org.vita3k.redux/org.vita3k.emulator.MainActivity --es AppStartParameters {file_path}

Файл читается первыми 4 КБ; для `content://` нужно, чтобы лаунчер выдал права на чтение (обычно он это делает).

Проверенная пользователем команда для Beacon (даёт права на чтение файла-ярлыка):

    am start -n org.vita3k.redux/org.vita3k.emulator.MainActivity -a android.intent.action.VIEW -d {file_uri} -t "*/*" --grant-read-uri-permission

Игра, запущенная таким способом, после выхода возвращает в лаунчер (а не в главное меню Vita3R).
