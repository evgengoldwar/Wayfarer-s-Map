# Хранение данных и восстановление

[Оглавление](../README.md) · [Справочник настроек](Configuration.md)

**Модуль** · [Запись и восстановление JSON](#json-storage)

Для переноса разведанной карты сохраните **весь каталог учётной записи** вместе с палитрой, метками и отметками времени. Общие метки команды и задания загрузки чанков лежат в сохранении сервера. В одиночной игре обе группы файлов находятся на одном компьютере, в разных каталогах.

[Пути и перенос](#storage-paths) · [Защита записи](#storage-safety) · [Регионы 2D](#storage-2d) · [Блоки и кэш 3D](#storage-3d) · [Настройки и метки](#storage-json) · [Сервер](#storage-server) · [Логи и экспорт](#storage-outputs) · [Восстановление](#storage-restore)

<a id="storage-paths"></a>

## Где искать данные

| Обозначение | Путь | Что его определяет |
| --- | --- | --- |
| `<игра>` | Каталог экземпляра игры | У клиента это `Minecraft.mcDataDir`. Для конфигурации сервера используйте корень его экземпляра. |
| `<мир>` | Корень сохранения мира на стороне сервера | В одиночной игре обычно `<игра>/saves/<папка мира>`. |
| `<карта игрока>` в одиночной игре | `<игра>/wayfarmap/singleplayer/<папка мира>/player-<id>` | Имя каталога сохранения. [Пробелы и кириллица сохраняются](../../src/main/java/WayFarMap/client/map/MapFolders.java#L125). |
| `<карта игрока>` в сети | `<игра>/wayfarmap/multiplayer/<адрес>/player-<id>` | [Адрес из serverIP](../../src/main/java/WayFarMap/client/map/MapFolders.java#L29), запасное значение `unknown`. Порт входит в имя, если был указан в адресе. |
| `<измерение>` | `<карта игрока>/dim<номер>` | Целый ID измерения со знаком, например `dim-1`. |

[Клиент берёт playerID из сессии](../../src/main/java/WayFarMap/client/map/MapFolders.java#L46), при пустом ID использует имя игрока. В адресе и ID каждый символ вне `[a-zA-Z0-9._-]` становится `_`. Два разных адреса могут совпасть после замены. При смене лаунчера, адреса или учётной записи сначала найдите в журнале строку `Map data for dimension … is stored in …`. Она указывает каталог, который действительно открыл [MapManager](../../src/main/java/WayFarMap/client/map/MapManager.java#L1165).

### Что меняется при первом открытии

1. Если папки текущего аккаунта ещё нет, [accountDirectory](../../src/main/java/WayFarMap/client/map/MapFolders.java#L54) пытается перенести в неё всё из старого общего каталога мира, кроме имён с префиксом `player-`. Данные попадают к первому игроку. Файлы перемещаются по одному через `renameTo`. При частичном отказе проверьте обе папки.
2. Клиент ждёт незавершённых сохранений 3D. Для старого имени одиночного мира с подчёркиваниями [migrateOldSingleplayerFolder](../../src/main/java/WayFarMap/client/map/MapFolders.java#L145) выбирает прежнюю папку при равном или неизвестном seed. Если она не подошла, ищет самую свежую отложенную копию с тем же seed. Переносится и старый кэш под `<игра>/wayfarmap/cache/singleplayer`, если это возможно. Уже существующий целевой аккаунт исключает эту миграцию.
3. [checkSameWorld](../../src/main/java/WayFarMap/client/map/MapFolders.java#L76) сверяет `<карта игрока>/world.txt` с десятичной записью seed первого мира сервера. При расхождении старую карту перемещает в соседнюю `player-<id>-seed<старый seed>-<мс>` и создаёт новую. При ошибке переименования остаётся предупреждение. В сети этой проверки нет. Равный seed сам по себе не подтверждает совпадение миров.
4. [Клиент пишет](../../src/main/java/WayFarMap/client/map/MapManager.java#L243) `<измерение>/dimension.txt` с именем измерения и `hasNoSky` на отдельных строках. Оба текстовых файла записываются напрямую в UTF-8. Затем загружаются метки, при успешной загрузке запускается импорт JourneyMap, открываются поверхность, биомы и 3D.

<a id="storage-safety"></a>

## Какие гарантии даёт запись

[SafeFile.read](../../src/main/java/WayFarMap/io/SafeFile.java#L85) различает четыре результата. Обработку результата выбирает вызывающий код.

| Состояние | Условие | Практическое следствие |
| --- | --- | --- |
| `MISSING` | После `NoSuchFileException` отсутствие подтверждено с `NOFOLLOW_LINKS` | Можно начать с пустых данных. |
| `OK` | Читатель принял содержимое | Глубина проверки зависит от формата. Заголовок может быть исправен при повреждённой нагрузке. |
| `DAMAGED` | `EOFException`, `ZipException` или явный `SafeFile.Damaged` | Вызывающий код может отложить оригинал и восстановить данные. |
| `UNAVAILABLE` | Прочая ошибка ввода-вывода или запрет доступа | Сюда же попадают некоторые версии из будущего. Сначала проверьте доступ и версию мода. |

[SafeFile.replace](../../src/main/java/WayFarMap/io/SafeFile.java#L108) создаёт в том же каталоге уникальный временный файл вида `.<имя>-<номер>.tmp`, по возможности сохраняет права POSIX, вызывает `flush` и `FileDescriptor.sync`. Перенос идёт с `ATOMIC_MOVE` и заменой цели. При `AtomicMoveNotSupportedException` остаётся обычный перенос с заменой. При ошибке код пытается удалить временный файл. Синхронизации каталога на диск и общей транзакции для нескольких файлов нет.

[setAside](../../src/main/java/WayFarMap/io/SafeFile.java#L164) переносит обычный файл в `<имя>.bad-<мс>`. При коллизии увеличивает число, для символьных ссылок отказывается от операции. `copyAside` оставляет оригинал на месте. Суффикс `.bad-…` отмечает материал для разбора. Исправность копии не гарантирована. У регионов 2D, Forge Config, экспортов и журналов свои процедуры записи.

Для двоичных схем ниже `u8` означает байт без знака, `i16`, `i32` и `i64` — целые со знаком на 2, 4 и 8 байтах. Потоки `DataInput/OutputStream` используют старший байт первым, `writeUTF` — модифицированный UTF-8 с двухбайтовой длиной. Если не указано иное, размеры рассчитаны по формату до сжатия.

<a id="storage-2d"></a>

## Регион 2D

[Регион](../../src/main/java/WayFarMap/client/map/MapRegion.java#L41) занимает 512 × 512 блоков, то есть 32 × 32 чанка. [Имя](../../src/main/java/WayFarMap/client/map/MapRegion.java#L718) `r.<rx>.<rz>` получают сдвигом координат блоков на 9 разрядов вправо со знаком либо чанков на 5. Блок `(-1, 512)` попадает в `r.-1.1.png`, пиксель `(511, 0)`. Для локальных индексов X меняется быстрее Z.

| Каталог | Содержимое |
| --- | --- |
| `<измерение>/`, `<измерение>/bare/` | [Поверхность](../../src/main/java/WayFarMap/client/map/MapManager.java#L1180) с растительностью и без неё. Для ещё отсутствующей версии без растительности [используется родительский слой](../../src/main/java/WayFarMap/client/map/MapDimension.java#L173). |
| `<измерение>/biomes/` | Цвета и коды биомов. Для расшифровки сохраните `biome-palette.txt` из этого же каталога. |
| `<измерение>/caves/<слой>/`, `<измерение>/caves/<слой>/bare/` | [Подземные слои](../../src/main/java/WayFarMap/client/map/MapManager.java#L661) с номерами от 0 до 15 и их версии без растительности. |

Отдельного номера версии у набора нет. [MapRegion.write](../../src/main/java/WayFarMap/client/map/MapRegion.java#L871) публикует части в порядке таблицы.

| [Суффикс](../../src/main/java/WayFarMap/client/map/MapRegion.java#L756) | Содержимое одного региона | Как проверяется |
| --- | --- | --- |
| `.png` | Цвет. В памяти 262 144 значения ARGB, 1 048 576 байт полезных данных. Нулевая альфа означает неизведанный пиксель. | [Сигнатура, IHDR длиной 13, размер 512 × 512, IEND](../../src/main/java/WayFarMap/client/map/MapRegion.java#L1025) и декодирование средствами ImageIO. |
| `.dat` | Необязательный GZIP. Один байт на пиксель, высота для ног либо код биома. Ноль означает отсутствие данных. | [Ровно 262 144 байта](../../src/main/java/WayFarMap/client/map/MapRegion.java#L1189), проверка конца распакованного потока. |
| `.light` | Необязательный GZIP. Свет блоков в младших 4 битах, [флаги рельефа](../../src/main/java/WayFarMap/client/map/MapRegion.java#L89) `0x40` известен, `0x10` вода, `0x20` лава. | Та же длина и проверка, что у `.dat`. Флаги выставляет [ChunkScanner](../../src/main/java/WayFarMap/client/map/ChunkScanner.java#L159). |
| `.time` | GZIP. 1 024 значения `i64` времени чанков в мс, ноль для неизвестных. Затем 16 слов `i64` маски `fromTeam`, бит `i & 63` в слове `i >> 6`. Итого 8 320 байт. | [Читатель](../../src/main/java/WayFarMap/client/map/MapRegion.java#L1091) принимает старые 8 192 байта без маски. Оборванная маска означает повреждение. Хвост после полной маски дочитывается без строгой проверки длины. |

[BiomePalette](../../src/main/java/WayFarMap/client/map/BiomePalette.java#L59) обычно кодирует биом как `id + 1` при ID от 0 до 254. Если прямой код недоступен, ищет свободное значение от 255 вниз. При исчерпании возвращает 0. [При чтении](../../src/main/java/WayFarMap/client/map/BiomePalette.java#L136) проверяет имя указанного ID, при несовпадении ищет биом с тем же именем. Дополнительные соответствия [дописываются](../../src/main/java/WayFarMap/client/map/BiomePalette.java#L159) в UTF-8 строками `<значение> <id> <имя>`. Комментарии начинаются с `#`. Восстановление только PNG не вернёт высоты, свет и точные ID биомов.

### Что произойдёт при ошибке

- [Запись каждой части](../../src/main/java/WayFarMap/client/map/MapRegion.java#L917) идёт через фиксированное имя `<файл>.tmp`. После неудачного атомарного переноса при `IOException` выполняется обычный. Здесь нет `fd.sync`. Если массив высот или света отсутствует, запись пропускается, прежний файл не удаляется. После прерывания могут соседствовать части от разных сохранений.
- [Повреждение PNG](../../src/main/java/WayFarMap/client/map/MapRegion.java#L964) или отсутствие PNG при оставшихся частях затрагивает весь набор. Поломка одного дополнительного файла позволяет сохранить изображение. [Повторная проверка перед записью](../../src/main/java/WayFarMap/client/map/MapDimension.java#L240) защищает недоступные данные. Откладывание повреждённых файлов также может завершиться частично.
- При отсутствии корректной таблицы времени код может взять время изменения PNG для уже разведанных чанков. Маска происхождения теряется. Копирование с изменением даты способно изменить порядок командного слияния и вызвать повторную отправку принятого ранее чанка.
- [Снимки](../../src/main/java/WayFarMap/client/map/MapDimension.java#L514) обрабатывает один [поток записи](../../src/main/java/WayFarMap/client/map/MapManager.java#L67). После неудачи регион остаётся изменённым, [задержка повторов](../../src/main/java/WayFarMap/client/map/MapRegion.java#L703) со второго отказа растёт с 10 до 300 секунд. Принудительное сохранение обходит задержку. При [закрытии](../../src/main/java/WayFarMap/client/map/MapManager.java#L1188) клиент ждёт прежние задачи и собирает оставшиеся изменения. Для резервного копирования завершите клиент и проверьте журнал на ошибки записи.

<a id="storage-3d"></a>

## Блоки и кэш 3D

### Основные данные в `<измерение>/blocks/r.<rx>.<rz>.wfb`

В [каталоге blocks](../../src/main/java/WayFarMap/client/map/iso/BlockStore.java#L74) у [региона](../../src/main/java/WayFarMap/client/map/iso/BlockStore.java#L121), сжатого чанка и моделей независимые версии. [Формат WFB1](../../src/main/java/WayFarMap/client/map/iso/BlockStore.java#L742) объединяет 1 024 чанка. Весь файл снаружи не сжимается.

| Смещение в байтах | Поле |
| --- | --- |
| 0 | `i32`, сигнатура `WFB1` или `0x57464231`. |
| `4 + 16 × i` | Время `i64`, `yMin` и `yMax` по `i16`, длина сжатого чанка `i32`. Номер `i = (cz & 31) × 32 + (cx & 31)`. |
| 16 388 | Начало последовательности сжатых чанков. Смещение конкретного чанка равно 16 388 плюс сумма длин предыдущих. |

[Чтение заголовка](../../src/main/java/WayFarMap/client/map/iso/BlockStore.java#L195) при нулевой длине сбрасывает оставшиеся от старого писателя время и высоты в `0, 0, -1`. Сигнатуры `WFB2`…`WFB9` считаются более новой версией. Другой неизвестный код считается повреждением. [Полное чтение](../../src/main/java/WayFarMap/client/map/iso/BlockStore.java#L222) повторно разбирает заголовок, проверяет неотрицательную длину каждого блока данных в пределах остатка файла, соответствие наличия данных ненулевому времени и нулевой остаток в конце. Общего предела размера региона в этой проверке нет.

Если обрыв обнаружен **после** заголовка, успешно отложенный в `.bad-…` оригинал позволяет сохранить в новом регионе уже полностью прочитанные сжатые чанки. Данные после обрыва теряются. [Ошибка распаковки](../../src/main/java/WayFarMap/client/map/iso/BlockStore.java#L531) конкретного чанка даёт `DECODE_FAILED` и пустой результат. Проверка внешнего контейнера этого дефекта не выявляет.

[Запись снимка](../../src/main/java/WayFarMap/client/map/iso/BlockStore.java#L691) через `SafeFile.replace` при ошибке снова помечает регион изменённым. При [закрытии](../../src/main/java/WayFarMap/client/map/iso/IsoMap.java#L213) сначала заканчивается обработка чанков, затем в очередь ставится финальное сохранение. [После 30 секунд](../../src/main/java/WayFarMap/client/map/iso/PendingSaves.java#L16) сохранение может продолжиться в фоне. Перед повторным использованием той же папки код ждёт завершения. При сообщении `Still saving the 3D map` дождитесь окончания записи до переноса каталога.

### Внутренний чанк и модели

[Писатель](../../src/main/java/WayFarMap/client/map/iso/ChunkBlocks.java#L489) использует zlib, `Deflater(6)`. [Читатель](../../src/main/java/WayFarMap/client/map/iso/ChunkBlocks.java#L692) принимает версии 1–4. В версии 4 после распаковки идут следующие части.

1. Версия `u8`, нижний и верхний Y по `i16`. Требуется `0 ≤ yMin ≤ yMax ≤ 255`. Число ячеек `N = 256 × (yMax − yMin + 1)` не превышает 65 536.
2. Четыре массива по `N` байт. Сначала младший байт всех ячеек, затем остальные сдвигами 8, 16, 24. [В собранном слове](../../src/main/java/WayFarMap/client/map/iso/ChunkBlocks.java#L20) биты 0–15 хранят ID блока, 16–19 метаданные, 20–23 блочный свет, 24–27 небесный.
3. Трава, листва и вода, для каждого цвета по 256 байт красного, зелёного, синего канала. Версия 1 на этом заканчивается.
4. Версии 2–4 содержат поколение и число прежних изображений граней, оба `i32`. Число ограничено `0…N`. На элемент пропускается 5 слов `i32` для версии 3 и 7 для остальных. Текущий писатель ставит два нуля. Без моделей чанк версии 4 занимает `5 + 4N + 2 304 + 8` байт до сжатия.
5. Если есть модели, ожидающие модели или расширенные метаданные, версия 4 получает [секцию MODL](../../src/main/java/WayFarMap/client/map/iso/ChunkBlocks.java#L543) с сигнатурой `0x4D4F444C` и собственной версией `u8`. Текущая версия 7, читаются 1–7.

[Внутри MODL](../../src/main/java/WayFarMap/client/map/iso/ChunkBlocks.java#L593) с версии 2 есть байт ожидания. Затем идут число имён спрайтов `i32` в диапазоне 0…65 536 и строки `writeUTF`, число моделей `0…N` и индексы ячеек. С версии 3 выделены переиспользуемые формы, их количество ограничено числом моделей. Проверяются индексы форм. Раньше на каждую модель приходилась одна форма. После массива смещений длины `число форм + 1` следуют длина и данные четырёхугольников, сгруппированные по полям.

Длина считается в `int`, ограничена `64 << 20`, должна совпасть с последним смещением и делиться на [17](../../src/main/java/WayFarMap/client/map/iso/BlockModels.java#L22). Верхняя граница только для этого массива близка к 256 МиБ. [До версии 7](../../src/main/java/WayFarMap/client/map/iso/ChunkBlocks.java#L656) код поправляет наложение граней небольших форм. Начиная с версии 4 при наличии флага расширенных метаданных читаются ещё две плоскости по `N` байт, сначала старшие байты. Неизвестная версия или обрыв необязательной секции могут оставить чанк без моделей. Проверки не охватывают все промежуточные смещения, индексы ячеек и конец потока.

### Производный кэш `<измерение>/columns/c.<rx>.<rz>.wfc`

[Свободный вид](../../src/main/java/WayFarMap/client/map/iso/FreePipeline.java#L357) строит столбцы из WFB. Кэш можно пересобрать. [Сигнатура окружения](../../src/main/java/WayFarMap/client/map/iso/FreeColumnsCache.java#L74) зависит от ID и версий модов и списка ресурс-паков. Изменение содержимого пакета при том же имени может остаться незамеченным. Для попадания в кэш нужно и [совпадение времени чанка](../../src/main/java/WayFarMap/client/map/iso/FreeColumnsCache.java#L99).

- [Заголовок](../../src/main/java/WayFarMap/client/map/iso/FreeColumnsCache.java#L140) состоит из трёх `i32` — `WFC1` или `0x57464331`, сигнатуры окружения и числа записей. Далее индекс чанка `u16 < 1024`, время `i64`, длина `i32` до 4 МиБ и байты записи. Первые 4 байта записи задают распакованную длину от 1 байта до 16 МиБ, затем идёт zlib уровня 1.
- [Внутри записи](../../src/main/java/WayFarMap/client/map/iso/FreeColumns.java#L207) два Y по `i16`, число отрезков `i32`, 257 начальных смещений по `i16` и локальная палитра с размером `u16`. На ключ `i32` с ненулевыми старшими 12 битами добавляются два цвета `i32`. Каждый отрезок хранит верх и низ по байту, индекс палитры и оттенок по два байта.
- [Распаковка](../../src/main/java/WayFarMap/client/map/iso/FreeColumns.java#L253) проверяет число отрезков 0…65 536, последнее смещение и индексы палитры. Последнее смещение читается как знаковый `short`, поэтому значения свыше 32 767 сравнение с числом отрезков не пройдут. Внешний файл не имеет строгой проверки числа записей, повторов и хвоста. Длина записи меньше четырёх формально допускается проверкой длины, что создаёт риск исключения [при распаковке](../../src/main/java/WayFarMap/client/map/iso/FreeColumnsCache.java#L174).
- [Публикация](../../src/main/java/WayFarMap/client/map/iso/FreeColumnsCache.java#L229) отложена до паузы более 3 секунд либо принудительной записи. Используется `SafeFile.replace`. [Отказ записи](../../src/main/java/WayFarMap/client/map/iso/FreeColumnsCache.java#L292) отключает сохранение для этого экземпляра кэша. [При открытии мира](../../src/main/java/WayFarMap/client/map/iso/OldPictures.java#L16) удаляются прежние `<карта игрока>/iso-sprites.dat` и `<игра>/wayfarmap/cache/<путь аккаунта от wayfarmap>/3d-pictures.dat`.

<a id="storage-json"></a>

## Параметры, оформление и метки

| Файл | Назначение, чтение и запись |
| --- | --- |
| `<игра>/config/Wayfarmap/client.cfg`, `server.cfg` | [Конфигурация Forge](../../src/main/java/WayFarMap/Config.java#L2077). 192 клиентских и 4 серверных ключа. На клиенте создаются обе части, на выделенном сервере только вторая. Список ключей и границы вынесены в [справочник настроек](Configuration.md). |
| `<игра>/config/wayfarmap.cfg` | Старый общий файл используется для отсутствующих частей. После переноса код пробует заменить прежний `.old`, сначала удаляя его. [Миграция](../../src/main/java/WayFarMap/Config.java#L2125) переводит `minimap.zoom` в `zoomLevel` с ограничением старого значения до 0…3 и сдвигом на 2, а `corner` в `positionX` и `positionY`. Запись через Forge, без гарантий `SafeFile`. |
| `<игра>/wayfarmap/welcome-shown` | [Последняя показанная версия](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L754) в UTF-8. Ошибка чтения трактуется как текущая версия. [Прямая запись](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L808) `Tags.VERSION`. |
| `<карта игрока>/map-view.properties` | [Java Properties](../../src/main/java/WayFarMap/client/gui/MapViewStore.java#L51). Ключ `dim<измерение игрока>`, значение `<просматриваемое измерение>;<X>;<Z>;<индекс масштаба>`. Индекс ограничивается допустимыми уровнями. Неизвестное измерение или ошибка разбора значения отменяет восстановление. [Прямая перезапись](../../src/main/java/WayFarMap/client/gui/MapViewStore.java#L87) без резервной копии. |
| `<игра>/wayfarmap/CustomThemes/` | [Пользовательские темы](../../src/main/java/WayFarMap/client/gui/ui/ThemeLoader.java#L191) `<имя>.json` или `<имя>/theme.json` и указанный PNG-атлас. [Материалы для автора](../../src/main/java/WayFarMap/client/gui/ui/ThemeLoader.java#L385) включают `README.md`, `example/`, `_icons/`. [Диагностика](../../src/main/java/WayFarMap/client/gui/ui/ThemeLoader.java#L796) в `errors.txt`. Темы ресурс-паков перечисляются в `assets/wayfarmap/themes/themes.json`. |

### Личные метки и шаблоны

- [`<карта игрока>/waypoints.json`](../../src/main/java/WayFarMap/client/waypoint/WaypointManager.java#L40) — объект с массивами `groups`, `waypoints` и флагом `ungroupedVisible`. В [группе](../../src/main/java/WayFarMap/client/waypoint/WaypointGroup.java#L4) есть имя `name`, видимость `visible`, автопубликация новых меток `shareNew` и режим входящих `incoming`, где 0 берёт общую настройку, 1 показывает, 2 скрывает.
- [Метка](../../src/main/java/WayFarMap/client/waypoint/Waypoint.java#L14) хранит `name`, `x/y/z`, `dimension`, `group`, `enabled`, `outlineColor`, `iconItem`, `iconMeta`, `iconNbt`, `symbol`, `beam`, `beamColor`, `death`, `diedAt`. В `iconNbt` может быть сжатый NBT в Base64. Для совместных меток и копий есть `shareId`, `owner`, `ownerName`, `ownerGroup`, `copyOf`, `copyOfOwner`. Объекты кэша с признаком `transient` не записываются.
- [При чтении](../../src/main/java/WayFarMap/client/waypoint/WaypointManager.java#L72) удаляются пустые объекты и безымянные группы, отсутствующие группы меток сбрасываются. Локальные изменения за период недоступности диска добавляются после успешного чтения. После [удачного сохранения](../../src/main/java/WayFarMap/client/waypoint/WaypointManager.java#L115) уведомляется командный обмен. Для неудачной записи предусмотрен повтор через 5 секунд.
- [`<игра>/wayfarmap/waypoint_presets.json`](../../src/main/java/WayFarMap/client/waypoint/WaypointPresets.java#L29) — массив тех же объектов меток, общий для миров. Читается при первом обращении. При установке метки по шаблону назначаются текущие координаты и измерение, очищаются признаки смерти и чужой собственности.

Оба JSON хранятся без сжатия и явного номера версии. [Читатель](../../src/main/java/WayFarMap/io/JsonFile.java#L86) требует UTF-8, один ненулевой документ и конец потока. Здесь нет общего лимита байтов и полной проверки смысла полей. Допустимый пустой объект может пройти разбор. При [сохранении](../../src/main/java/WayFarMap/io/JsonFile.java#L103) только успешно прочитанное или записанное предыдущее содержимое сначала копируется в `<файл>.bak`. Затем через `SafeFile.replace` публикуется новый JSON. Это две отдельные операции.

**Автовосстановление зависит от состояния основного файла.** [JsonFile.load](../../src/main/java/WayFarMap/io/JsonFile.java#L41) обращается к `.bak` только при `DAMAGED`. При исправной копии сохраняет повреждённый оригинал в `.bad-…`, сразу восстанавливает основной и возвращает значение из копии. Если копия отсутствует или тоже повреждена, повреждённые файлы откладываются. При `UNAVAILABLE` запись блокируется, [клиент](../../src/main/java/WayFarMap/client/ClientJson.java#L37) может повторить чтение через 5 секунд. Если основной файл отсутствует, резервная копия сама не подхватится.

### Сохранения слоёв интеграций

Все пять файлов лежат непосредственно в `<карта игрока>`. Каждая запись массива содержит `dimension, x, y, z`. [Слой](../../src/main/java/WayFarMap/client/integration/CoverageLayer.java#L70) загружается при смене каталога, пишет через 5 секунд после первого изменения или при выходе. [saveAsync](../../src/main/java/WayFarMap/client/ClientJson.java#L58) передаёт фоновому исполнителю готовую строку JSON и заменяет файл через `SafeFile`. Эта ветка не обновляет `.bak`. При отказе слой планирует повтор на следующем тике.

| Файл | Массив | Дополнительные поля |
| --- | --- | --- |
| [`ae2_wireless.json`](../../src/main/java/WayFarMap/client/integration/WirelessLayer.java#L141) | `accessPoints` | `range, active` |
| [`drones.json`](../../src/main/java/WayFarMap/client/integration/DronesLayer.java#L132) | `centres` | `level, range, known, active` |
| [`guards.json`](../../src/main/java/WayFarMap/client/integration/GuardsLayer.java#L161) | `guards` | `kind, tier, powered, active, horizontal, vertical` |
| [`chargers.json`](../../src/main/java/WayFarMap/client/integration/ChargersLayer.java#L302) | `chargers` | `kind, tier, mode, active` |
| [`flight.json`](../../src/main/java/WayFarMap/client/integration/FlightLayer.java#L209) | `machines` | `kind, tier, powered, active, working` |

### Перенос меток и импорт JourneyMap

[Экспорт](../../src/main/java/WayFarMap/client/gui/GuiWaypointList.java#L332) создаёт в [`<игра>/wayfarmap/waypoints/`](../../src/main/java/WayFarMap/client/gui/GuiWaypointImport.java#L50) файл `<имя>_yyyy-MM-dd_HH-mm-ss.json`. [Запись](../../src/main/java/WayFarMap/client/waypoint/WaypointManager.java#L217) через `SafeFile.replace` сохраняет группы, видимость и свои метки, исключая чужие. [Импорт](../../src/main/java/WayFarMap/client/waypoint/WaypointManager.java#L244) пропускает чужие записи и совпадения имени, места и измерения. У добавленных меток сбрасывается `shareId`. Для новых групп переносятся `visible` и `incoming`, автопубликация не переносится. Такой экспорт не заменяет полную копию `<карта игрока>/waypoints.json`.

[Автоматический импорт](../../src/main/java/WayFarMap/client/map/JourneyMapImport.java#L62) работает в одиночной игре. Источник — `<игра>/journeymap/data/sp/<мир>/`. Из `DIM0/day/<rx>,<rz>.png` [переносятся](../../src/main/java/WayFarMap/client/map/JourneyMapImport.java#L205) только пиксели с альфой от 128 в неизведанные места поверхности `dim0`. Время берётся из даты изменения изображения. Файлы `waypoints/*.json` из всех измерений дают метки в группе `JourneyMap`. [По завершении](../../src/main/java/WayFarMap/client/map/JourneyMapImport.java#L78) в `<карта игрока>/journeymap-imported` записывается имя папки источника, при наличии изменений в `<карта игрока>/journeymap-import-notice` — `<число регионов>;<число меток>;<папка>` до показа уведомления. Отсутствие источника или незавершённый импорт оставляет возможность повтора. Отдельные распознанные как повреждённые изображения могут быть пропущены.

<a id="storage-server"></a>

## Сервер, совместная карта и задания

### Карта команды

Каталог `<команда>` находится по пути `<мир>/wayfarmap/teams/<id команды>`. [Корень](../../src/main/java/WayFarMap/share/TeamMapServer.java#L335) определяется через `DimensionManager.getCurrentSaveRootDirectory()`. При общем обмене [вместо ID для карты используется everyone](../../src/main/java/WayFarMap/share/TeamMapServer.java#L405). У общих меток остаётся собственная команда.

Файл [`<команда>/dim<id>/<surface или caveN>/r.<rx>.<rz>.bin`](../../src/main/java/WayFarMap/share/TeamMapServer.java#L721) содержит до 32 × 32 чанков. Внутри GZIP находится [WFMT](../../src/main/java/WayFarMap/share/TeamFiles.java#L141) со следующей схемой.

| Часть | Состав |
| --- | --- |
| Заголовок | `i32` сигнатура `0x57464D54`, `i32` версия 2, `i64 newest`, `i32` число записей 0…1 024. |
| Перед каждым чанком | Два `i64` UUID автора. В версии 2 добавлено `i64 received`, время получения сервером. В версии 1 оно берётся из `record.time`. |
| [Данные чанка](../../src/main/java/WayFarMap/share/ChunkRecord.java#L27) | Координаты чанка X и Z по `i32`, знаковый байт слоя `-1` для поверхности или `0…15`, время `i64`, 256 цветов `i32`, 256 дополнительных байт, байт наличия биомов и при наличии ещё 256 байт. Итого 1 298 либо 1 554 байта без префикса записи. |

[Полный разбор](../../src/main/java/WayFarMap/share/TeamFiles.java#L90) отклоняет неизвестную сигнатуру, версию меньше 1, неверный слой, повтор локального индекса и данные после записей. Дочитывание до конца проверяет и окончание GZIP. Версия выше поддерживаемой даёт `UNAVAILABLE`. [readNewest](../../src/main/java/WayFarMap/share/TeamFiles.java#L164) проверяет только начало и выдаёт время. [При повреждении](../../src/main/java/WayFarMap/share/TeamFiles.java#L37) после успешного `setAside` создаётся пустая структура. При отказе доступа возвращается `null` для повторного чтения. [Замена региона](../../src/main/java/WayFarMap/share/TeamFiles.java#L172) выполняется через `SafeFile`.

[Сервер](../../src/main/java/WayFarMap/share/TeamMapServer.java#L435) ограничивает будущее время текущим моментом, нулевое или отрицательное заменяет текущим. При [замене чанка](../../src/main/java/WayFarMap/share/TeamMapServer.java#L738) нужен более новый `record.time`. Время `received` независимо обновляет `newest` и [определяет дельту](../../src/main/java/WayFarMap/share/TeamMapServer.java#L775) со времени предыдущей синхронизации. Перед восстановлением проверьте часы обеих сторон. В записи есть цвета, дополнительные байты и биомы, 3D-блоков, отдельного света и модели там нет.

При объединении карт [TeamMerge](../../src/main/java/WayFarMap/share/TeamMerge.java#L27) ведёт список успешно обработанных команд в `<мир>/wayfarmap/teams/everyone/merged-teams.txt`, UTF-8 по одному имени на строку. [Обход](../../src/main/java/WayFarMap/share/TeamMerge.java#L59) берёт только подходящие региональные `.bin`, пропускает символьные ссылки источника, запрещает ссылки назначения. [Более новая запись](../../src/main/java/WayFarMap/share/TeamMerge.java#L80) копируется с текущим временем приёма. Исходные команды остаются. Ошибка может оставить частично заполненную общую карту, повтор предусмотрен при следующем запуске. Метки и история игроков таким путём не объединяются.

### Метки команды

[`<команда>/waypoints.bin`](../../src/main/java/WayFarMap/share/TeamWaypointServer.java#L184) — GZIP с [заголовком WFWP](../../src/main/java/WayFarMap/share/TeamFiles.java#L190) из трёх `i32`. Сигнатура `0x57465750`, версия 1, неотрицательное число меток. Общей верхней границы числа записей у этого читателя нет. Проверяются наличие владельца, уникальность ID, корректность текста и конец потока. [Запись](../../src/main/java/WayFarMap/share/TeamFiles.java#L213) выполняется через `SafeFile.replace`.

[Элемент](../../src/main/java/WayFarMap/share/SharedWaypoint.java#L29) содержит UUID метки, флаг и UUID владельца, строки владельца и названия, пять `i32` для `x, y, z, dimension, outlineColor`, строку `iconItem`, `i32 iconMeta`, строки `iconNbt, symbol, group` и флаг `beam`. UUID состоит из двух `i64`. [При чтении](../../src/main/java/WayFarMap/share/SharedWaypoint.java#L52) строки имён обрезаются до 64, ID предмета до 128, символ и группа до 32 единиц длины Java. Если `iconNbt` длиннее 3 000, строка сбрасывается. Локальная метка поддерживает и другие поля, например собственный цвет луча.

### Какие файлы отвечают за прогресс

| Путь | Что хранит и как переживает сбой |
| --- | --- |
| [`<карта игрока>/team-map-id.dat`](../../src/main/java/WayFarMap/client/map/MapIdentity.java#L20) | Идентификатор именно этой карты. Два `i64` UUID без сжатия, ровно 16 байт. При отсутствии или после успешного откладывания короткого файла создаётся новый. Неизвестный хвост или недоступность приводят к временному ID. |
| [`<карта игрока>/team-<команда>.v2.dat` или `.v3.dat`](../../src/main/java/WayFarMap/client/map/TeamMapClient.java#L363) | Java Properties. В имени команды сохраняются `[a-zA-Z0-9_-]`. Сервер с подтверждениями использует v3 и игнорирует v2. Ключ [`dim<id>.surface` или `dim<id>.cave<N>`](../../src/main/java/WayFarMap/client/map/TeamMapClient.java#L423) содержит время начала выгрузки в мс. [Запись](../../src/main/java/WayFarMap/client/map/TeamMapClient.java#L530) через `SafeFile` выполняется после завершения слоя. Неудача предыдущего сохранения, отмена или недостающие подтверждения мешают сдвинуть отметку. |
| [`<команда>/players.dat`](../../src/main/java/WayFarMap/share/TeamMapServer.java#L884) | Несжатый NBT. [Первый байт](../../src/main/java/WayFarMap/share/TeamFiles.java#L57) должен быть 10, то есть корневой `TAG_Compound`. [Под UUID игрока](../../src/main/java/WayFarMap/share/MapSyncHistory.java#L10) хранится до восьми установок `map0`…`map7`, в каждой `msb, lsb, used, dim<id>` типа long. Вытесняется самая давно использованная. В старом варианте без ID карты `dim<id>` записан прямо под игроком. [Замена](../../src/main/java/WayFarMap/share/TeamMapServer.java#L932) через `SafeFile`. |

Храните отметки вместе с соответствующей версией карты. Если вернуть старый регион при свежем `players.dat` или оставить новые клиентские отметки при старых файлах, нужные изменения могут не попасть в следующую дельту. Потеря отметок, напротив, способна вызвать повторную массовую передачу.

### Загрузка чанков

[`<мир>/data/wayfarmap_chunkload.dat`](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L63) хранит сжатый GZIP NBT с корневым списком `jobs` из составных тегов. Явной версии нет. В [каждом задании](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L1559) есть UUID игрока `most, least`, `dimension, x, z, radius`, флаг `3d`, `id, started, batch`, флаги `savedOnly, full`, при наличии выбора массив `picked`, а также `index, done`.

[При чтении](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L1511) отсутствие `batch` даёт 8. Сохраняются активные задания с `full` или с индексом меньше числа партий. [В picked](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L1606) пары X и Z чанков собираются в упорядоченное множество. Неполная последняя пара пропускается. Для каждого игрока в памяти остаётся одно задание. [Фоновая очередь](../../src/main/java/WayFarMap/share/ServerSave.java#L22) держит одну выполняемую запись и последний ожидающий снимок. При смене мира или остановке предусмотрено ожидание. Снимок публикуется через `SafeFile.replace`.

**Риск при восстановлении заданий.** Ошибка чтения здесь только журналируется. Последующее сохранение может заменить повреждённый или временно недоступный файл пустым либо частичным списком. При первом предупреждении сохраните отдельную копию до очередной записи, если исходник ещё доступен.

<a id="storage-outputs"></a>

## Журналы, выгрузки и экспорт

### Журналы

В `<игра>/wayfarmap/logs/` каждая серия использует время `yyyy-MM-dd_HH-mm-ss`, расширение `.log`, UTF-8 и отдельный фоновый поток. При открытии файла код пытается оставить восемь файлов **каждой серии** с учётом нового. Счётчик сравнивает `line.length() + 1` с порогом. Это число символов Java с переводом строки, поэтому порог не ограничивает точный размер UTF-8 на диске. Открытие файла с тем же именем в ту же секунду может затереть прежний журнал.

| Префикс и включение | Отбор старых файлов | Что сохраняется сверх порога |
| --- | --- | --- |
| [`2d-`](../../src/main/java/WayFarMap/client/map/FlatLog.java#L135), `Config.log2d` | По имени | [Сводки, DRAW, READ_WARN, READ_FAILED, SAVE_WARN, SAVE_FAILED, CLOSE_SAVE](../../src/main/java/WayFarMap/client/map/FlatLog.java#L328) после `200 × 2²⁰`. |
| [`3d-`](../../src/main/java/WayFarMap/client/map/iso/IsoLog.java#L146), `Config.log3d` | По имени | [STATS, SUMMARY, END](../../src/main/java/WayFarMap/client/map/iso/IsoLog.java#L395) после `200 × 2²⁰`. [Метод pictureDirectory](../../src/main/java/WayFarMap/client/map/iso/IsoLog.java#L125) формирует путь `3d-<дата>-pictures`, вызовов этого метода в Java-коде данной ревизии не найдено. |
| [`view3d-`](../../src/main/java/WayFarMap/client/map/iso/ViewLog.java#L120), `Config.logView3d` | По времени изменения | [ERROR, GL_…, RENDERER_FAILED, STACKS, OPEN](../../src/main/java/WayFarMap/client/map/iso/ViewLog.java#L63) после `100 × 2²⁰`. |

Прямая запись журнала не защищена `SafeFile`. После аварийного выхода последние строки могут остаться в очереди. Для диагностики проверьте также журнал Minecraft и Forge, куда идут предупреждения `WayFarMap.LOG`.

### Прочие результаты диагностики

| Путь от `<игра>` | Состав |
| --- | --- |
| [`wayfarmap/dumps/mob-icons-<дата>`](../../src/main/java/WayFarMap/client/MobIconDump.java#L192) | Каталог и соседний ZIP. `mobs.json`, `README.txt`, PNG ракурсов, карточек, текстур и листов. |
| [`wayfarmap/dumps/mob-textures-<дата>` или `mob-textures-missing-<дата>`](../../src/main/java/WayFarMap/client/MobTextureDump.java#L189) | Каталог и ZIP, структура пакета ресурсов, `pack.mcmeta`, `mobs.json`, `mobs.txt`, `README.txt`, найденные и полученные изображения. |
| [`wayfarmap-bench/`](../../src/main/java/WayFarMap/client/gui/IsoBench.java#L79) | `bench.log` через `FileWriter` и [снимки PNG](../../src/main/java/WayFarMap/client/gui/IsoBench.java#L404). |
| [`wayfarmap/Test/`, профиль разработки](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L73) | [`TestSettings.properties`](../../src/dev/java/WayFarMap/client/TestSettings.java#L194) в UTF-8, `allblocks.log`, `allblocks-layout.tsv`, `checks.tsv`, [`screenshots/`](../../src/dev/java/WayFarMap/client/ShotSaver.java#L51), копии журналов. [Маркер DONE](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L2049) пишется до упаковки `wayfarmap-test.zip`. Наличие маркера не доказывает исправность архива. |

### Экспорт изображения или сайта

[Цель](../../src/main/java/WayFarMap/client/map/export/MapExport.java#L156) — `<игра>/screenshots/wayfarmap/`. Имя [очищается](../../src/main/java/WayFarMap/client/map/export/MapExport.java#L344) до букв, цифр, точек, подчёркиваний и дефисов, ограничивается 60 символами и получает суффикс `_yyyy-MM-dd_HH.mm.ss`. Клиент запускает [сохранение](../../src/main/java/WayFarMap/client/map/MapManager.java#L391) перед экспортом. [Исключение в цикле ожидания](../../src/main/java/WayFarMap/client/map/export/MapExport.java#L214) останавливает ожидание оставшихся задач, после чего экспорт продолжается. При предупреждении `Could not save the map before exporting it` дождитесь успешной записи и повторите выгрузку. Возможен и успешный результат с [предупреждением о неполных областях 3D](../../src/main/java/WayFarMap/client/map/export/MapExport.java#L274).

| Результат | Как устроен |
| --- | --- |
| [Один PNG](../../src/main/java/WayFarMap/client/map/export/TilePyramid.java#L227) | Временные плитки в `.<имя>.png.tiles/`, очистка в `finally`. Полный PNG [собирается полосами](../../src/main/java/WayFarMap/client/map/export/TilePyramid.java#L433) с буфером до 64 МиБ, применяется `SafeFile.replace`. [Формат RGBA](../../src/main/java/WayFarMap/client/map/export/PngStream.java#L16) по 8 бит на канал, фильтр Up, zlib уровня 6, блоки IDAT до 64 КиБ и CRC32. [IEND](../../src/main/java/WayFarMap/client/map/export/PngStream.java#L71) записывается только при полном числе строк. |
| [Каталог сайта](../../src/main/java/WayFarMap/client/map/export/TilePyramid.java#L149) | `tiles/0/<x>_<y>.png` — исходное разрешение. Размер плитки [512 × 512 в 2D](../../src/main/java/WayFarMap/client/map/FlatExport.java#L21) и [256 × 256 в 3D](../../src/main/java/WayFarMap/client/map/iso/IsoExport.java#L22). Более крупные номера уровней уменьшают детализацию вдвое по каждой оси. До 33 уровней. `preview.png` выбирается с ориентиром на 4 096 пикселей по большей стороне. При допустимых размерах добавляется `overview.png`. |
| [Описание сайта](../../src/main/java/WayFarMap/client/map/export/TilePyramid.java#L475) | `map.js` в UTF-8 задаёт объект `WFM` с названием, режимом, размером плитки, масштабом, фоном, размерами обзора при наличии и координатами плиток по уровням. [Последним пишется index.html](../../src/main/java/WayFarMap/client/map/export/TilePyramid.java#L206). У каталога нет общей атомарной замены. Переносите его целиком. |

[Для полноразмерного PNG](../../src/main/java/WayFarMap/client/map/export/TilePyramid.java#L113) ширина и высота должны быть положительными, ширина не больше 16 777 216, высота не больше 2 147 483 647, произведение не больше 2³¹ пикселей. Эти границы не гарантируют достаточного объёма памяти, свободного диска или поддержки изображения программой просмотра. Если они превышены, одиночный PNG отклоняется, сайт может быть собран без `overview.png`.

[После отмены или ошибки](../../src/main/java/WayFarMap/client/map/export/MapExport.java#L288) клиент пытается удалить созданную им папку незавершённого сайта. [Галерея](../../src/main/java/WayFarMap/client/map/export/MapPictures.java#L76) игнорирует скрытые имена и показывает папку, когда есть `index.html` и хотя бы одно из `overview.png` или `preview.png`. Наличие всех плиток при этом не проверяется. При [копировании в буфер](../../src/main/java/WayFarMap/client/map/export/MapPictures.java#L199) может создаваться системный временный `wayfarmap-copy*.png`.

<a id="storage-restore"></a>

## Восстановление на практике

1. **Зафиксируйте состояние.** Запишите версию сборки, путь из журнала, измерение, координаты и момент сбоя. Проверьте свободное место и права на чтение, создание временных файлов и переименование. При ошибке чтения задания на сервере учтите, что остановка вызывает сохранение.
2. **Исключите одновременную запись.** Для штатной копии закройте клиент и остановите сервер после завершения сохранений. Отдельно скопируйте `<карта игрока>`, нужные глобальные настройки, темы и шаблоны, весь `<мир>/wayfarmap/teams` и `<мир>/data/wayfarmap_chunkload.dat`. Сохраните даты изменения, `.bak`, `.bad-…` и временные файлы. Храните копию вне дерева очистки.
3. **Работайте с копией.** Первую проверку проводите в отдельном экземпляре игры на совместимой версии, по возможности без командной синхронизации. Сравните проблемную точку с соседним регионом. После штатного закрытия откройте карту повторно. Только после проверки переносите исправленный набор в основную установку.

| Симптом | Что проверить и как действовать |
| --- | --- |
| После обновления карта пуста | Сопоставьте имя папки мира, реальный ID сессии, адрес сервера и `world.txt`. Ищите рядом архивы `-seed…` и старое имя с подчёркиваниями. При отказе переименования мира с другим seed открытие может продолжиться со старой папкой. Разделите карты на копии до дальнейшего сканирования. |
| Исчезли метки | Проверьте `<карта игрока>/waypoints.json` и его `.bak`. Если основной отсутствует, восстановите в копии исправный `.bak` под исходным именем. Сравните количество меток, группы, владельцев и метки смерти после перезапуска. Для переноса только своих меток используйте ручной импорт. |
| Искажены цвета или высоты | Найдите `r.<rx>.<rz>` в нужном слое. Восстановите согласованный набор с одной даты, включая `.time`, и соответствующую палитру биомов. При потере части данных повторное сканирование поможет только там, где чанки доступны. |
| Пропал участок 3D | Отделите ошибки `WFB` от `WFC`. При исправных блоках временно уберите из копии только соответствующий `c.<rx>.<rz>.wfc` и проверьте перестроение. Если повреждён WFB, возвращайте исправный регион из резервной копии либо повторно снимайте доступные чанки. Экспорт и столбцы не восстанавливают модели. |
| Сервер не отдаёт восстановленные регионы | Сверьте `players.dat`, `team-map-id.dat`, отметки v2/v3 и времена региона. Для `everyone` проверьте `merged-teams.txt`. Сначала воспроизведите на копии сервера и клиента. Удаление отметок затрагивает объём передаваемых данных и может вызвать повторное слияние. |
| Остались временные файлы или `.bad-…` | Сравните время, размеры, структуру и полную распаковку. Не подменяйте исправные данные самым свежим файлом только по дате. Для версий из будущего используйте совместимую сборку. |

### Границы очистки

[Экран данных](../../src/main/java/WayFarMap/client/gui/GuiMapData.java#L620) вызывает [resetMaps](../../src/main/java/WayFarMap/client/map/MapManager.java#L1143). Он пытается остановить экспорт, закрывает карты и ждёт сохранения 3D перед очисткой. При занятом экспорте операция откладывается. Режим полного удаления может охватить все измерения, даже если на экране выбрано одно.

**Важная особенность классификации.** [MapCleaner](../../src/main/java/WayFarMap/client/map/MapCleaner.java#L13) относит к 3D только `blocks/` и `iso/`. [Очистка 2D](../../src/main/java/WayFarMap/client/map/MapCleaner.java#L33) удаляет всё прочее в `<измерение>`, кроме `dimension.txt`. В неё попадают `columns/`, сторонние файлы и отложенные внутри `<измерение>` повреждённые копии. При очистке только 3D `columns/` остаётся. Удаление 3D всех измерений затрагивает также `<карта игрока>/iso-sprites.dat`. Метки и положение камеры лежат уровнем выше. Очистка журналов и старого кэша затрагивает целиком соответствующие общие каталоги.

[При удалении одного региона](../../src/main/java/WayFarMap/client/map/MapDimension.java#L627) ожидание записи ограничено тремя секундами. Если запись закончится позже, регион может появиться снова. Также учитывайте повторное сканирование загруженных чанков. [Рекурсивное удаление карты](../../src/main/java/WayFarMap/client/map/MapCleaner.java#L127) и [обход дерева экспорта](../../src/main/java/WayFarMap/client/map/export/TilePyramid.java#L283) не исключают вложенные символьные ссылки на каждом уровне. [Удаление всех экспортов](../../src/main/java/WayFarMap/client/map/export/MapPictures.java#L359) обходит содержимое каталога шире видимого списка галереи. До очистки выделите сторонние материалы и проверьте ссылки в дереве.

### Проверки в исходниках

| Сценарий | Примеры автоматических проверок |
| --- | --- |
| Ошибка публикации и восстановление JSON | [Запись только готовых данных](../../src/test/java/WayFarMap/io/SafeFileTest.java#L43), [восстановление из резервной копии](../../src/test/java/WayFarMap/io/JsonFileTest.java#L63), [блокировка при недоступности копии](../../src/test/java/WayFarMap/io/JsonFileTest.java#L107). |
| Регион 2D | [Чтение старого времени](../../src/test/java/WayFarMap/client/map/MapRegionTest.java#L53), [повреждение одной части](../../src/test/java/WayFarMap/client/map/MapRegionTest.java#L80), [повторная проверка восстановленного файла](../../src/test/java/WayFarMap/client/map/MapRegionTest.java#L295). |
| Регион 3D | [Более новая версия](../../src/test/java/WayFarMap/client/map/iso/BlockStoreTest.java#L89), [сохранение целых чанков при обрыве](../../src/test/java/WayFarMap/client/map/iso/BlockStoreTest.java#L147), [повтор записи без новой правки](../../src/test/java/WayFarMap/client/map/iso/BlockStoreTest.java#L263). |
| Сервер | [Старые времена](../../src/test/java/WayFarMap/share/TeamFilesTest.java#L77), [ошибка NBT и отказ чтения](../../src/test/java/WayFarMap/share/TeamFilesTest.java#L176), [повтор объединения команд](../../src/test/java/WayFarMap/share/TeamMergeTest.java#L33). |
| Экспорт | [Границы размеров](../../src/test/java/WayFarMap/client/map/export/TilePyramidTest.java#L84), [разреженная карта](../../src/test/java/WayFarMap/client/map/export/TilePyramidTest.java#L95), [освобождение источника при отмене](../../src/test/java/WayFarMap/client/map/export/TilePyramidTest.java#L115). |

Справочник описывает статические пути чтения и записи в ревизии `db30656`. Числа отражают размеры структур и пределы проверок. Перечисленные сценарии восстановления требуют проверки на копиях конкретного мира.

## Карточка модуля

<a id="json-storage"></a>

### Запись и восстановление JSON

**1. Структура**

`SafeFile` задаёт общие правила чтения и замены отдельного файла. `JsonFile` применяет их к JSON, резервной копии и восстановлению. `ClientJson` связывает хранилище с чатом, повторными попытками и очередью фоновой записи слоёв.

**2. Реализация**

`SafeFile.read` различает `OK`, `MISSING`, `DAMAGED` и `UNAVAILABLE`. Временная недоступность блокирует перезапись. При повреждении основного JSON и наличии исправного `.bak` метод `JsonFile.load` сохраняет повреждённый оригинал отдельно и возвращает восстановленные данные. `replace` пишет временный файл рядом с целью, синхронизирует содержимое, учитывает права POSIX и запрашивает атомарное перемещение. Если файловая система его не поддерживает, выполняется обычная замена.

**3. Архитектура**

Декодирование передаётся через `Reader<T>`, запись через `Writer`. Решение о перемещении повреждённого файла принимает владелец формата. После `UNAVAILABLE` метод `shouldRead` разрешает следующую попытку не раньше чем через пять секунд. Повторный вызов инициирует владелец слоя. Для слоёв поток записи получает уже подготовленный текст JSON.

**4. Рефлексия**

Прямой рефлексии нет. `JsonFile.decode` получает адаптер Gson по типу. Возможную внутреннюю рефлексию библиотеки учитываем как свойство зависимости.

**5. Оценка реализации — 4 из 5**

Сценарии повреждения и повторного сохранения подробно проверяются тестами. Гарантия замены относится к одному файлу. Копирование повреждённого оригинала и восстановление основного файла составляют две операции, которые могут завершиться по-разному.

**6. Возможные улучшения**

Добавить проверку отказа между созданием `.bad-*` и публикацией восстановленной копии. Вынести выбор способа переноса в небольшой адаптер и проверить принудительный отказ `ATOMIC_MOVE`, очистку временного файла и доступность предыдущих данных.

**7. Статистика**

| Набор | Файлов | Всего строк | Код | Только комментарии | Пустые |
|---|---:|---:|---:|---:|---:|
| `main` | 3 | 398 | 334 | 17 | 47 |
| `test` | 3 | 374 | 335 | 1 | 38 |

**main** · [SafeFile.java](../../src/main/java/WayFarMap/io/SafeFile.java) (165) · [JsonFile.java](../../src/main/java/WayFarMap/io/JsonFile.java) (101) · [ClientJson.java](../../src/main/java/WayFarMap/client/ClientJson.java) (68)

**test** · [JsonFileTest.java](../../src/test/java/WayFarMap/io/JsonFileTest.java) (193) · [SafeFileTest.java](../../src/test/java/WayFarMap/io/SafeFileTest.java) (96) · [ClientJsonTest.java](../../src/test/java/WayFarMap/client/ClientJsonTest.java) (46)

<a id="audit-json-storage"></a>

**Технический аудит модуля «Запись и восстановление JSON»**

| Показатель | Результат |
| --- | --- |
| 8. Сложность | Методов и конструкторов — 25, p90 по CC — 6, максимум **9** у [JsonFile.load](../../src/main/java/WayFarMap/io/JsonFile.java#L41). Наибольшая сумма по классу — **27** у [SafeFile](../../src/main/java/WayFarMap/io/SafeFile.java#L26). |
| 9. Граф зависимостей | Исходящих связей — 2, входящих — 9. [Список зависимостей по названиям](../Architecture/Dependencies.md#links-json-storage). |
| 10. Циклы | Кратчайший пример [Запись и восстановление JSON](#json-storage) → [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) → [Зоны действия машин на клиенте](Integrations.md#machine-coverage) → [Запись и восстановление JSON](#json-storage). Взаимных пар с участием модуля — 0. |
| 11. Дублирование | Совпадений от 100 токенов и 10 строк по принятой методике нет. |
| 12. Глобальное состояние | Изменяемых полей `static` — 0, из них `volatile` — 0. Контейнеров `static final` — 0, ссылок `INSTANCE` — 0. |
| 13. Потокобезопасность | `ClientJson.saveAsync` передаёт неизменяемый текст во внешний `Executor`. Поле `writeFailed` объявлено как `volatile` и сообщает об ошибке. Порядок замен одного файла зависит от исполнителя, у `JsonFile` общей блокировки нет. |
| 14. Удержание RAM и VRAM | Задание удерживает строку и при записи создаёт массив байтов UTF-8. `SafeFile.replace` закрывает поток и при сбое пытается удалить временный файл. С медленным диском стоит следить за числом ожидающих строк. |
| 15. Покрытие JaCoCo | Файлы 3/3. Строки 138/164 (84,1 %). Ветви 48/64 (75,0 %). |
| 16. Замер на стенде | За один прогон тестов медиана времени CPU составила **122,856 мс**, выделено в куче **8,15 МиБ**. |
| CPU в игре | Для нового документа из `N` байт и прежнего из `B` байт ротация требует работы порядка `O(N + B)`. Измерять задержку `sync` отдельно для резервного и основного файлов. |
| RAM в игре | При суммарной длине ожидающих строк `S` кодовых единиц UTF-16 их содержимое занимает до `2 × S` байт в обычном представлении JVM. Кодировка активной записи добавляет массив из `N` байт UTF-8. |
| GPU в игре | Работа с файлами и сериализация обходятся без OpenGL. |
| 17. Трудоёмкость | **2–4 чел.-дн.** Очередь III. Для одного `ClientJson` хранить только последний ожидающий снимок сверх выполняющегося. В тесте с остановленным исполнителем после серии обновлений должны остаться максимум два снимка, а после возобновления на диске должна оказаться последняя версия. |

Проверенные участки — [ClientJson L58](../../src/main/java/WayFarMap/client/ClientJson.java#L58) · [JsonFile L103](../../src/main/java/WayFarMap/io/JsonFile.java#L103) · [SafeFile L140](../../src/main/java/WayFarMap/io/SafeFile.java#L140) · [SafeFile L153](../../src/main/java/WayFarMap/io/SafeFile.java#L153).

[Методика измерений](../Analysis/CodeQuality.md#audit-method) · [Сводка](../README.md#audit) · [План изменений](../Roadmap/Refactoring.md#roadmap)

[К разделу «Ядро и данные мира»](../README.md#core-and-worlds) · [К списку модулей](../README.md#index)

---

[К оглавлению](../README.md) · [Все модули](../README.md#index) · [Связи](../Architecture/Dependencies.md#graph) · [Проверки](../Testing/TestMatrix.md)
