# Настройки мода

[Оглавление](../README.md)

**Модуль** · [Настройки мода](#mod-settings)

Карту открывает клавиша `M` по умолчанию. На карте нажмите шестерёнку. В настройках можно искать по названию и подсказке сразу на всех вкладках. У 35 параметров отдельное управление на карте, в файле или через другой параметр. Чтобы найти любой из них здесь, ищите `категория.ключ` или имя поля Java.

[Файлы и применение](#cfg-files) · [Проверка реестра](#cfg-registry) · [Спорные параметры](#cfg-check) · [Флаги JVM](#cfg-jvm) · [Профиль разработчика](#cfg-dev)

| Раздел справочника | Ключей в файлах | Что искать |
|---|---:|---|
| [Миникарта](#cfg-mini) | 47 | Положение, размер, диорама, независимые слои и фильтры |
| [Карта мира](#cfg-map) | 22 | Язык, тема, интерфейс, камера и 13 кнопок |
| [2D и данные](#cfg-flat) | 31 | Вид, сканирование, сетка, след, сохранение и обмен |
| [3D](#cfg-iso) | 11 | Запись блоков, потоки, память и качество |
| [Слои модов](#cfg-layers) | 23 | Дополнения карты мира, частота запросов и дальность |
| [Значок игрока](#cfg-player) | 6 | Вид, размер, цвет и обводка |
| [Существа и предметы](#cfg-entities) | 27 | Игроки, мобы, радар и список исключений |
| [Вейпоинты](#cfg-wp) | 19 | Подписи, затухание, смерть, метки команды и отслеживание |
| [Загрузка области](#cfg-command) | 5 | Бюджет клиента и сервера, размер партии, панель карты |
| [Общая карта сервера](#cfg-server) | 2 | Группа `everyone` и перенос прежних карт |
| [Журналы](#cfg-logs) | 3 | Момент открытия файла, запись и ротация |

<a id="cfg-files"></a>

## Где хранится значение и когда оно действует

Все пути отсчитываются от каталога игры или выделенного сервера. Имя в таблице соединяет категорию Forge и ключ точкой для поиска. В самом файле ключ пишется внутри блока категории, например `I:isoWorkers=0` внутри `map { … }`. Сохраните регистр имён параметров и используйте блоки, которые создал Forge. Имя категории `playerMarker` далее приведено как в Java.

| Файл | Какие значения читает мод | Когда править |
|---|---|---|
| `config/Wayfarmap/client.cfg` | 192 клиентских ключа. Все далее, кроме четырёх явно отнесённых к серверу | На клиенте. Для ручной правки закройте игру, измените файл и запустите клиент заново |
| `config/Wayfarmap/server.cfg` | `server.shareMapWithEveryone`, `server.mergeTeamMapsIntoShared`, `commands.chunkloadServerMs`, `commands.chunkloadBatch` | На машине сервера. Для выделенного сервера перезапустите его. Локальный файл клиента работает для встроенного сервера |
| `config/wayfarmap.cfg` | Старый единый файл. При отсутствии хотя бы одного нужного файла используется как источник для **новых** файлов | Перед первым запуском сохраните копию вместе с `.old`. При переименовании код пытается удалить прежний `.old` |

[CommonProxy.preInit](../../src/main/java/WayFarMap/CommonProxy.java#L19) вызывает [распределение по файлам](../../src/main/java/WayFarMap/Config.java#L2060) и [загрузку](../../src/main/java/WayFarMap/Config.java#L2077). Клиент открывает обе конфигурации, выделенный сервер только серверную. Повторного чтения по изменению файлов в этих путях нет. При записи [Config.save](../../src/main/java/WayFarMap/Config.java#L2160) обходит все описания и сохраняет обе доступные конфигурации. Правка во время игры может быть затёрта даже изменением одной другой настройки.

[Миграция](../../src/main/java/WayFarMap/Config.java#L2125) обрабатывает старый файл и действующий клиентский. При отсутствии `zoomLevel` старый `minimap.zoom` ограничивается диапазоном 0…3 и сдвигается на 2. При отсутствии `positionX` угол `corner` превращается в пару координат. Углы 0, 1, 2, 3 соответствуют верхнему левому, верхнему правому, нижнему левому и нижнему правому. Проверяется только наличие X. Оба старых ключа удаляются из обрабатываемой категории. Для `biomeColorContrast` преобразования в `biomeColorSaturation` нет.

В игре действуют следующие правила.

1. Изменение в меню сразу присваивает поле. [Закрытие экрана](../../src/main/java/WayFarMap/client/gui/GuiSettings.java#L675) сохраняет параметры, при смене цветов текстур очищает кеш и при смене изображения сплошной породы заказывает пересканирование пещер. Кнопки карты и [горячие клавиши](../../src/main/java/WayFarMap/client/KeyHandler.java#L182) часто вызывают сохранение сразу. Срок для каждого раздела ниже относится к изменению **в игре**.
2. [Сброс](../../src/main/java/WayFarMap/client/gui/GuiSettings.java#L661) обходит только параметры с `inSettings=true`. В частности, «сбросить всё» затрагивает два локальных серверных числа вкладки «Команды», но сохраняет режим карты и скрытые флаги. Выбор темы косвенно обновляет также скрытое имя.
3. [Группа и родитель](../../src/main/java/WayFarMap/Config.java#L2975) задают доступность в меню. Если родитель выключен, потомок блокируется. Если родитель скрыт через `hideFromSettings`, ссылка переносится выше. Так доступны настройки записи при выключенном `record3d`. Условие `when` убирает строку из обычного списка. [Поиск](../../src/main/java/WayFarMap/client/gui/GuiSettings.java#L507) может показать такую строку, [блокировка](../../src/main/java/WayFarMap/client/gui/GuiSettings.java#L611) остаётся.
4. [Привязки клавиш](../../src/main/java/WayFarMap/client/KeyHandler.java#L32) изменяются в управлении Minecraft. Настройки камеры по измерениям из [map-view.properties](../../src/main/java/WayFarMap/client/gui/MapViewStore.java#L30), данные меток и файлы тем хранятся отдельно.

### Как читать таблицы

Ссылка на ключ ведёт к месту регистрации. Имя под ключом указывает на поле `Config`. Последняя ссылка в строке ведёт к одному из мест чтения значения, включая потребителей через методы `Config`. Названия вкладок и групп взяты из [русской локализации](../../src/main/resources/assets/wayfarmap/lang/ru_RU.lang#L159). Если доступно меню, указаны вкладка и группа. Название строки в кавычках можно ввести в поиск по меню. Знак ↳ указывает ближайший родительский переключатель.

- Первое значение выделено жирным. Для флага доступны `true` и `false`. Для списков после диапазона приведены варианты в порядке индекса, начиная с нуля. Пределы включены. «Шаг» относится к ползунку.
- [Целые числа](../../src/main/java/WayFarMap/Config.java#L2717) из файла ограничиваются минимумом и максимумом. Шаг не проверяется. [Ползунок](../../src/main/java/WayFarMap/client/gui/GuiSettings.java#L983) и [ввод числа](../../src/main/java/WayFarMap/client/gui/GuiSettings.java#L1033) округляют от минимума с учётом шага. Два уровня качества нельзя набрать текстом. [Дробные значения](../../src/main/java/WayFarMap/Config.java#L2777) округляются до кратного шагу и при загрузке.
- [RGB](../../src/main/java/WayFarMap/Config.java#L2835) записывается строкой `#RRGGBB`. Читается шестнадцатеричное целое с необязательным `#`, остаются младшие 24 бита. Ошибка разбора возвращает исходный цвет. [Строки](../../src/main/java/WayFarMap/Config.java#L2879) обрезаются по краям.
- CPU обозначает расчёты и обходы, RAM — объекты, очереди и кеши в памяти, GPU — отрисовку, текстуры и видеопамять. Диск и сеть отмечены отдельно. Это прогноз по коду. Указаны ресурсы, на которые непосредственно влияет параметр. У остальных не найдено отдельного механизма изменения нагрузки. Ни время кадра, ни объём реальной памяти в игре здесь не измерялись.

<a id="cfg-registry"></a>

## Почему 190 полей дают 196 ключей

[Реестр](../../src/main/java/WayFarMap/Config.java#L399) проверен на исходной ревизии `db30656`. В отдельной JVM JDK 8 исходный `Config` инициализировался с минимальными заменителями Forge, FML и логгера. Заменитель `Configuration` выдавал значения по умолчанию и регистрировал обращения на обеих сторонах. Дополнительно менялось по одному значению и сверялись затронутые поля. Проверка охватывает регистрацию, выбор файла и привязку полей. Реальный разбор Forge, игровой интерфейс и рендер требуют отдельного прогона.

| Что считали | Результат |
|---|---|
| Изменяемые `static` без `final` | 190. Значения хранят 183 поля, ещё 7 служебных перечислены ниже |
| Служебные поля | [currentGroup, currentParent, currentTab, currentCondition](../../src/main/java/WayFarMap/Config.java#L402) управляют регистрацией. [clientConfiguration, serverConfiguration](../../src/main/java/WayFarMap/Config.java#L2057) ссылаются на файлы Forge. [savingAs](../../src/main/java/WayFarMap/Config.java#L2157) временно меняет порядок записи во время теста |
| Контейнеры `static final` | [CATEGORIES, MINIMAP_ZOOMS, MAP_ZOOMS, MAP_BUTTONS, mapButtonShown](../../src/main/java/WayFarMap/Config.java#L47), `OPTIONS` и `SERVER_OPTIONS`. В `mapButtonShown` меняются 13 элементов. Остальные перечисленные контейнеры описывают схему или варианты |
| [Кнопки](../../src/main/java/WayFarMap/Config.java#L831) и [позиция](../../src/main/java/WayFarMap/Config.java#L2906) | 183 значения плюс 13 элементов массива дают 196 ключей. `minimap.position` связывает X и Y в одном объекте. Физических ключей `position` и `mapButtonShown` нет |
| Типы 195 объектов | 115 `BoolOption`, 42 `IntOption` без списков, 24 `ChoiceOption`, 5 `DoubleOption`, 6 `ColorOption`, 2 `StringOption`, 1 `PositionOption` |
| Доступность | [160 строк](../../src/main/java/WayFarMap/Config.java#L2187) до проверки условий. [33 скрыты явно](../../src/main/java/WayFarMap/Config.java#L2016), ещё 2 строки `themeName` и `itemJunk` скрыты при объявлении. Списки `map2d`, `map3d`, `modLayers` и `mobs` служат вкладками. Ключи остаются в исходных категориях |

Число строк по вкладкам до применения условий совпадает с [порядком вкладок](../../src/main/java/WayFarMap/Config.java#L47). Миникарта — 32, карта мира — 20, 2D-карта — 25, 3D-карта — 8, слои модов — 25, значок игрока — 6, мобы — 20, вейпоинты — 18, команды — 3, логи — 3.

<a id="cfg-check"></a>

## Какие настройки стоит перепроверить

**Два кандидата на устаревшие регуляторы производительности.** В исходниках `src/main/java` и `src/dev/java` прослежены обращения к полям, вызовы вспомогательных методов и чтения по имени. Область вывода ограничена этим кодом.

| Параметр | Что подтверждается | Как проверить в игре |
|---|---|---|
| `map.isoQuality` | [Ползунок](../../src/main/java/WayFarMap/client/gui/IsoCamera.java#L269) и [IsoLog](../../src/main/java/WayFarMap/client/map/iso/IsoLog.java#L219) используют индекс. Для [isoPixelsPerBlock](../../src/main/java/WayFarMap/Config.java#L2351) в этом дереве не найден вызов. В [FreeView](../../src/main/java/WayFarMap/client/map/iso/FreeView.java#L433) уровень зависит от `scale × factor()` и [порогов](../../src/main/java/WayFarMap/client/map/iso/FreeView.java#L351) | Зафиксировать измерение, размер окна, камеру, масштаб и прогрев. Сравнить 0 и 3 по уровню детализации, числу ближних чанков и дальних плиток |
| `map.isoSmooth` | Прямые чтения найдены в [заголовке](../../src/main/java/WayFarMap/client/map/iso/IsoLog.java#L221) и [совете журнала](../../src/main/java/WayFarMap/client/map/iso/IsoLog.java#L1803). В рабочем пути `FreeView` не найден выбор числа лучей этим флагом | Сравнить дальний вид с флагом и без него, снимок и время построения на одном наборе записанных блоков |

До такого прогона не стоит обещать рост FPS от этих двух настроек. У `minimap.dioramaQuality` есть отдельный [расчёт буфера](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L53). У экспорта есть [собственный индекс качества](../../src/main/java/WayFarMap/client/gui/GuiMapPictures.java#L95). Для остальных объектов найден хотя бы один путь использования за пределами чтения и записи файла или управление через другой параметр.

<a id="cfg-mini"></a>

## Миникарта

Все 47 ключей раздела хранятся в `client.cfg`. Изменения видны при следующем выводе HUD. Для разблокировки строки включите родительский переключатель и, если нужно, его собственных родителей. Для всех собственных групп миникарты нужен `enabled`, включая группу на вкладке «Слои модов».

[Одна позиция](../../src/main/java/WayFarMap/Config.java#L2916) сохраняется в двух дробях свободного пространства. Сторона миникарты в интерфейсе и охват мира независимы. У [плоской карты](../../src/main/java/WayFarMap/Config.java#L61) уровни 0…5 дают 0.125, 0.25, 0.5, 1, 2, 4 пикселя интерфейса на блок. У [диорамы](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L29) те же индексы выбирают квадрат шириной 97, 81, 65, 49, 33, 17 блоков. Диорама использует поверхность и локальный срез. Ей не нужна запись `record3d`. В [отдельной ветке отрисовки](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L312) нет плоской сетки, рамки, модовых слоёв, следа и радара предметов.

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`minimap.enabled`](../../src/main/java/WayFarMap/Config.java#L414)<br>`minimapEnabled` | **`true`** | Миникарта → Основное<br>«Показывать миникарту», `N` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L129) | HUD целиком. Выключение пропускает вывод, экономит CPU и GPU. Фоновое картографирование продолжается. |
| [`minimap.positionX`](../../src/main/java/WayFarMap/Config.java#L416)<br>`minimapX` | **`1.0`**<br>0…1 | Миникарта → Основное<br>«Положение» → перетащить<br>↳ `enabled` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L87) | Доля свободной ширины от левого края. 1 у правого. CPU пересчитывает координату. |
| [`minimap.positionY`](../../src/main/java/WayFarMap/Config.java#L416)<br>`minimapY` | **`0.0`**<br>0…1 | Миникарта → Основное<br>«Положение» → перетащить<br>↳ `enabled` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L92) | Доля свободной высоты от верха. CPU учитывает рамки окна и высоту подписей. |
| [`minimap.size`](../../src/main/java/WayFarMap/Config.java#L417)<br>`minimapSize` | **`100`**<br>48…256, шаг 4 | Миникарта → Основное<br>«Размер»<br>↳ `enabled` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L77) | Сторона в пикселях интерфейса. Больше пикселей и область плоской карты, выше работа GPU и расход памяти буфера. |
| [`minimap.shape`](../../src/main/java/WayFarMap/Config.java#L420)<br>`minimapShape` | **`0`**<br>0…2<br>квадратная, круглая, 3d-диорама | Миникарта → Обзор<br>«Форма»<br>↳ `enabled` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L285) | У круга есть маска. Диорама строит рельеф и модели, расходует CPU, RAM и GPU. |
| [`minimap.dioramaQuality`](../../src/main/java/WayFarMap/Config.java#L428)<br>`minimapDioramaQuality` | **`1`**<br>0…3 | Миникарта → Обзор<br>«Качество 3D-диорамы»<br>↳ `enabled` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L376)<br>[DioramaRenderer](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L53) | Ступени 8, 16, 32, 64 пикселя на блок. При наличии буфера GPU действует также предел 2048 пикселей по стороне. |
| [`minimap.dioramaMobScale`](../../src/main/java/WayFarMap/Config.java#L438)<br>`minimapDioramaMobScale` | **`65`**<br>30…150, шаг 5 | Миникарта → Обзор<br>«Размер мобов в 3D-диораме»<br>↳ `enabled` | [DioramaRenderer](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L292) | Размер моделей мобов в процентах. Для игроков свой масштаб. Меняется площадь вывода GPU. |
| [`minimap.zoomLevel`](../../src/main/java/WayFarMap/Config.java#L448)<br>`minimapZoom` | **`3`**<br>0…5, см. выше | Миникарта → Обзор<br>«Масштаб», `=` и `−`<br>↳ `enabled` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L284)<br>[DioramaRenderer](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L84) | Меньший индекс расширяет охват. Больше местности для CPU и GPU, особенно при построении диорамы. |
| [`minimap.rotate`](../../src/main/java/WayFarMap/Config.java#L456)<br>`minimapRotate` | **`false`** | Миникарта → Обзор<br>«Поворот по взгляду»<br>↳ `enabled` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L295) | Ориентация по взгляду. Для плоского вида растёт внутренняя область вывода CPU и GPU вплоть до диагонали. |

### Компас, рамка и подписи

При наличии картинки рамки [тема](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L343) заменяет цветную линию. Поля текста появляются, когда включены координаты или биом. [Надпись пещерного слоя](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L261) может остаться даже при отключении обоих.

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`minimap.compass`](../../src/main/java/WayFarMap/Config.java#L465)<br>`minimapCompass` | **`true`** | Миникарта → Компас<br>«Стороны света»<br>↳ `enabled` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L322) | Четыре буквы по краю. CPU вычисляет положение, GPU выводит текст. |
| [`minimap.compassScale`](../../src/main/java/WayFarMap/Config.java#L473)<br>`minimapCompassScale` | **`1.0`**<br>0.5…3.0, шаг 0.1 | Миникарта → Компас<br>«Размер букв»<br>↳ `compass` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L717) | Множитель размера букв. Меняет площадь текста на GPU. |
| [`minimap.frame`](../../src/main/java/WayFarMap/Config.java#L485)<br>`minimapFrame` | **`true`** | Миникарта → Рамка<br>«Рамка»<br>↳ `enabled` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L343) | Контур плоской карты. Добавляет линии или спрайт на GPU. |
| [`minimap.frameColor`](../../src/main/java/WayFarMap/Config.java#L487)<br>`minimapFrameColor` | **`#2A313B`**<br>RGB | Миникарта → Рамка<br>«Цвет рамки»<br>↳ `frame` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L340) | Цвет линии. Картинка темы рисуется собственным цветом. GPU получает другой RGB. |
| [`minimap.frameOpacity`](../../src/main/java/WayFarMap/Config.java#L494)<br>`minimapFrameOpacity` | **`100`**<br>0…100, шаг 5 | Миникарта → Рамка<br>«Прозрачность рамки, %»<br>↳ `frame` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L339) | Непрозрачность линии или спрайта в процентах. 0 даёт прозрачную рамку, 100 — плотную. GPU меняет альфа-канал. |
| [`minimap.frameWidth`](../../src/main/java/WayFarMap/Config.java#L504)<br>`minimapFrameWidth` | **`1`**<br>1…3 | Миникарта → Рамка<br>«Толщина рамки»<br>↳ `frame` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L180) | Толщина в пикселях. Для картинки учитывается и её ширина. Растёт площадь вывода GPU. |
| [`minimap.showCoordinates`](../../src/main/java/WayFarMap/Config.java#L516)<br>`minimapShowCoordinates` | **`true`** | Миникарта → Подписи<br>«Координаты»<br>↳ `enabled` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L258) | Блочные X, Y, Z под картой. CPU формирует строку, GPU выводит её. |
| [`minimap.showBiome`](../../src/main/java/WayFarMap/Config.java#L523)<br>`minimapShowBiome` | **`true`** | Миникарта → Подписи<br>«Биом»<br>↳ `enabled` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L266) | Название биома под картой. CPU запрашивает биом по X и Z, GPU выводит строку. |
| [`minimap.playerNames`](../../src/main/java/WayFarMap/Config.java#L530)<br>`minimapPlayerNames` | **`true`** | Миникарта → Подписи<br>«Имена игроков»<br>↳ `enabled` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L648)<br>[DioramaRenderer](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L186) | Подписи других игроков и товарищей. CPU и GPU зависят от числа показанных имён. |
| [`minimap.textScale`](../../src/main/java/WayFarMap/Config.java#L539)<br>`minimapTextScale` | **`1.0`**<br>0.5…2.0, шаг 0.25 | Миникарта → Подписи<br>«Размер текста»<br>↳ `enabled` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L82) | Множитель шрифта под картой. CPU меняет высоту строки и GPU масштаб символов. |
| [`minimap.textGap`](../../src/main/java/WayFarMap/Config.java#L549)<br>`minimapTextGap` | **`3`**<br>0…16 | Миникарта → Подписи<br>«Отступ от карты»<br>↳ `enabled` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L77) | Зазор в пикселях перед строками. Меняет расположение по Y, CPU пересчитывает высоту. |

### Собственный вид и слои

[Выбор значений](../../src/main/java/WayFarMap/Config.java#L2379) идёт отдельно по каждой из четырёх групп `ownView`, `ownLayers`, `ownGrid` и `ownMobs`. Пока группа выключена, HUD берёт общие значения. [Горячая клавиша миникарты](../../src/main/java/WayFarMap/client/KeyHandler.java#L495) при первом отделении группы [копирует общие значения](../../src/main/java/WayFarMap/Config.java#L2486), меняет выбранное и сохраняет. Обычный переключатель в меню активирует уже сохранённые значения группы без копирования.

Для [дополнений](#cfg-layers) обязательны те же моды и права на обеих картах. Слои руды и жидкости взаимоисключающие в каждой группе отдельно. При двух `true` [присваивание жидкости](../../src/main/java/WayFarMap/Config.java#L609) идёт вторым и выключает руду.

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`minimap.ownView`](../../src/main/java/WayFarMap/Config.java#L562)<br>`minimapOwnView` | **`false`** | Миникарта → Свой вид карты<br>«Свой вид карты»<br>↳ `enabled` | [Config](../../src/main/java/WayFarMap/Config.java#L2380)<br>[MapManager](../../src/main/java/WayFarMap/client/map/MapManager.java#L117) | Разделяет вид и освещение. На CPU выбирается источник значений без копирования карт. |
| [`minimap.view`](../../src/main/java/WayFarMap/Config.java#L570)<br>`minimapView` | **`0`**<br>0…3<br>2d, 2d без растений, топография, биомы | Миникарта → Свой вид карты<br>«Карта»<br>↳ `ownView` | [Config](../../src/main/java/WayFarMap/Config.java#L2383)<br>[MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L243) | В 2D выбирает данные для GPU. Топография добавляет расчёты CPU. В диораме вариант без растений скрывает растительность. |
| [`minimap.light`](../../src/main/java/WayFarMap/Config.java#L578)<br>`minimapLightMode` | **`0`**<br>0…2<br>авто, день, ночь | Миникарта → Свой вид карты<br>«Освещение»<br>↳ `ownView` | [Config](../../src/main/java/WayFarMap/Config.java#L2396)<br>[MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L521) | Режим света для GPU. В биомах принудительно день. Ночной слой может добавить проход для светящихся участков. |
| [`minimap.ownLayers`](../../src/main/java/WayFarMap/Config.java#L589)<br>`minimapOwnLayers` | **`false`** | Слои модов → Слои модов миникарты<br>«Слои модов миникарты»<br>↳ `enabled` | [Config](../../src/main/java/WayFarMap/Config.java#L2404)<br>[MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L594) | Независимые слои ниже. Затраты CPU и GPU зависят от включённых слоёв. |
| [`minimap.layerOreVeins`](../../src/main/java/WayFarMap/Config.java#L597)<br>`minimapOreVeins` | **`true`** | Слои модов → Слои модов миникарты<br>«Рудные жилы»<br>↳ `ownLayers` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L594) | Жилы VisualProspecting. Отключает жидкости. CPU и GPU зависят от числа видимых жил. |
| [`minimap.layerUndergroundFluids`](../../src/main/java/WayFarMap/Config.java#L602)<br>`minimapUndergroundFluids` | **`false`** | Слои модов → Слои модов миникарты<br>«Подземные жидкости»<br>↳ `ownLayers` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L589) | Жидкости VisualProspecting. Отключает жилы. CPU отбирает данные, GPU рисует слой. |
| [`minimap.layerClaims`](../../src/main/java/WayFarMap/Config.java#L612)<br>`minimapClaims` | **`false`** | Слои модов → Слои модов миникарты<br>«Приваты чанков»<br>↳ `ownLayers` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L559) | Приваты ServerUtilities с Navigator. CPU и GPU обрабатывают границы чанков. |
| [`minimap.layerPowerfails`](../../src/main/java/WayFarMap/Config.java#L613)<br>`minimapPowerfails` | **`true`** | Слои модов → Слои модов миникарты<br>«Сбои питания GregTech»<br>↳ `ownLayers` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L637) | Сбои питания GregTech. CPU отбирает события, GPU рисует значки. |
| [`minimap.layerThaumcraftNodes`](../../src/main/java/WayFarMap/Config.java#L620)<br>`minimapThaumcraftNodes` | **`true`** | Слои модов → Слои модов миникарты<br>«Ноды Таумкрафта»<br>↳ `ownLayers` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L601) | Узлы Thaumcraft с TCNodeTracker. CPU и GPU зависят от числа найденных узлов. |
| [`minimap.layerWireless`](../../src/main/java/WayFarMap/Config.java#L627)<br>`minimapWireless` | **`true`** | Слои модов → Слои модов миникарты<br>«Покрытие беспроводной AE2»<br>↳ `ownLayers` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L631) | Покрытие AE2. CPU рассчитывает сечение, GPU рисует круги. |
| [`minimap.layerChargers`](../../src/main/java/WayFarMap/Config.java#L634)<br>`minimapChargers` | **`true`** | Слои модов → Слои модов миникарты<br>«Беспроводные зарядники»<br>↳ `ownLayers` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L625) | Зарядники GregTech или Ender IO. CPU и GPU выводят зоны действия. |
| [`minimap.layerDrones`](../../src/main/java/WayFarMap/Config.java#L641)<br>`minimapDrones` | **`true`** | Слои модов → Слои модов миникарты<br>«Дрон-станции»<br>↳ `ownLayers` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L619) | Дрон-станции GregTech. CPU и GPU обрабатывают зоны охвата. |
| [`minimap.layerGuards`](../../src/main/java/WayFarMap/Config.java#L648)<br>`minimapGuards` | **`true`** | Слои модов → Слои модов миникарты<br>«Защита от мобов»<br>↳ `ownLayers` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L613) | Защита от мобов GregTech или Extra Utilities. CPU и GPU зависят от числа зон. |
| [`minimap.layerPollution`](../../src/main/java/WayFarMap/Config.java#L655)<br>`minimapPollution` | **`false`** | Слои модов → Слои модов миникарты<br>«Загрязнение»<br>↳ `ownLayers` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L566)<br>[PollutionLayer](../../src/main/java/WayFarMap/client/integration/PollutionLayer.java#L97) | Загрязнение GregTech. Сеть и CPU могут оставаться активными даже при скрытой миникарте. |
| [`minimap.layerOpisTimes`](../../src/main/java/WayFarMap/Config.java#L662)<br>`minimapOpisTimes` | **`false`** | Слои модов → Слои модов миникарты<br>«Время обновления чанков (Opis)»<br>↳ `ownLayers` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L571) | Время обновления чанков Opis. Нужны права. Добавляет опрос сервера и вывод GPU. |
| [`minimap.layerOpisLoaded`](../../src/main/java/WayFarMap/Config.java#L669)<br>`minimapOpisLoaded` | **`false`** | Слои модов → Слои модов миникарты<br>«Загруженные чанки (Opis)»<br>↳ `ownLayers` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L571) | Загруженные чанки Opis. Нужны права. Добавляет отдельный запрос и вывод GPU. |
| [`minimap.layerFlight`](../../src/main/java/WayFarMap/Config.java#L676)<br>`minimapFlight` | **`true`** | Слои модов → Слои модов миникарты<br>«Полёт»<br>↳ `ownLayers` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L607) | Пилоны GregTech или шпили Automagy. CPU и GPU выводят зоны полёта. |

### Собственная сетка и фильтры существ

Локальная сетка использует общий стиль. Фильтры проходят через [выбор категории](../../src/main/java/WayFarMap/client/MapDrawer.java#L1088) и применяются также к [моделям диорамы](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L244). Лимит диорамы — 32 дополнительные модели. Настройки значков и радара остаются [общими](#cfg-entities).

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`minimap.ownGrid`](../../src/main/java/WayFarMap/Config.java#L686)<br>`minimapOwnGrid` | **`false`** | Миникарта → Своя сетка<br>«Своя сетка»<br>↳ `enabled` | [Config](../../src/main/java/WayFarMap/Config.java#L2400)<br>[MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L556) | Отделяет только флаг видимости сетки. CPU выбирает источник. |
| [`minimap.grid`](../../src/main/java/WayFarMap/Config.java#L694)<br>`minimapChunkGrid` | **`false`** | Миникарта → Своя сетка<br>«Сетка чанков»<br>↳ `ownGrid` | [MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L556) | Показывает сетку на плоской миникарте. Число линий для CPU и GPU определяется масштабом и `map.gridStyle`. |
| [`minimap.ownMobs`](../../src/main/java/WayFarMap/Config.java#L697)<br>`minimapOwnMobs` | **`false`** | Миникарта → Свои игроки и мобы<br>«Свои игроки и мобы»<br>↳ `enabled` | [Config](../../src/main/java/WayFarMap/Config.java#L2456)<br>[MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1090) | Отделяет семь фильтров ниже. CPU выбирает источник, данные сущностей общие. |
| [`minimap.mobsPlayers`](../../src/main/java/WayFarMap/Config.java#L705)<br>`minimapPlayers` | **`true`** | Миникарта → Свои игроки и мобы<br>«Игроки»<br>↳ `ownMobs` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L656) | Другие игроки. Товарищи учитываются отдельно. CPU и GPU выводят головы или модели. |
| [`minimap.mobsHostile`](../../src/main/java/WayFarMap/Config.java#L706)<br>`minimapHostileMobs` | **`true`** | Миникарта → Свои игроки и мобы<br>«Враждебные мобы»<br>↳ `ownMobs` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1093) | Враждебные мобы. Меньше видимых мобов уменьшает работу CPU и GPU. |
| [`minimap.mobsPassive`](../../src/main/java/WayFarMap/Config.java#L713)<br>`minimapPassiveMobs` | **`true`** | Миникарта → Свои игроки и мобы<br>«Нейтральные мобы»<br>↳ `ownMobs` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1101) | Нейтральные животные и прочие оставшиеся виды. CPU и GPU зависят от числа мобов. |
| [`minimap.mobsAmbient`](../../src/main/java/WayFarMap/Config.java#L720)<br>`minimapAmbientMobs` | **`true`** | Миникарта → Свои игроки и мобы<br>«Фоновые мобы»<br>↳ `ownMobs` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1099) | Фоновые существа, например летучие мыши. Экономия CPU и GPU при скрытии. |
| [`minimap.mobsFriendly`](../../src/main/java/WayFarMap/Config.java#L727)<br>`minimapOtherEntities` | **`true`** | Миникарта → Свои игроки и мобы<br>«Мирные мобы»<br>↳ `ownMobs` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1096) | Дружелюбные существа, в том числе жители и големы. CPU и GPU зависят от числа моделей или значков. |
| [`minimap.mobsPets`](../../src/main/java/WayFarMap/Config.java#L734)<br>`minimapPets` | **`true`** | Миникарта → Свои игроки и мобы<br>«Питомцы»<br>↳ `ownMobs` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1090) | Приручённые существа. Проверяются первыми. CPU и GPU зависят от числа питомцев. |
| [`minimap.mobsItems`](../../src/main/java/WayFarMap/Config.java#L735)<br>`minimapItems` | **`false`** | Миникарта → Свои игроки и мобы<br>«Предметы на земле»<br>↳ `ownMobs` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L788) | Радар предметов на плоской миникарте. CPU сканирует и сортирует, RAM хранит группы, GPU выводит значки. |

<a id="cfg-map"></a>

## Карта мира, язык и оформление

Файл `client.cfg`. Оформление применяется при выборе, следующей синхронизации экрана или его перестроении. [Выбор темы](../../src/main/java/WayFarMap/client/gui/ui/Theme.java#L538) записывает и номер, и имя. При загрузке [имя имеет приоритет](../../src/main/java/WayFarMap/client/gui/ui/Theme.java#L503). Если оно пустое, берётся номер встроенной темы. Если указанная тема исчезла, временно включается `graphite`, а прежнее имя сохраняется. Пакеты ресурсов и `wayfarmap/CustomThemes` расширяют список через [setThemeChoices](../../src/main/java/WayFarMap/Config.java#L2960).

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`map.language`](../../src/main/java/WayFarMap/Config.java#L746)<br>`modLanguage` | **`0`**<br>0…3<br>en_US, ru_RU, uk_UA, zh_CN | Карта мира → Язык мода<br>«Язык» | [Lang](../../src/main/java/WayFarMap/client/Lang.java#L47)<br>[ScaledScreen](../../src/main/java/WayFarMap/client/gui/ui/ScaledScreen.java#L143) | Язык мода независимо от Minecraft. Резервный перевод en_US. При смене CPU перестраивает интерфейс. |
| [`map.theme`](../../src/main/java/WayFarMap/Config.java#L757)<br>`uiTheme` | **`0`**<br>0…7 и добавленные<br>graphite, forest, nether, ocean, end, desert, snow, vanilla | Карта мира → Тема<br>«Тема» | [Theme](../../src/main/java/WayFarMap/client/gui/ui/Theme.java#L538) | Индекс темы с нуля. CPU загружает палитру, RAM и GPU могут занять ресурсы атласа. |
| [`map.themeName`](../../src/main/java/WayFarMap/Config.java#L767)<br>`uiThemeName` | **`""`**<br>строка | Через выбор темы или файл | [Theme](../../src/main/java/WayFarMap/client/gui/ui/Theme.java#L508) | Имя встроенной или внешней темы. Из файла читается при запуске. Само имя занимает строку в RAM. |
| [`map.uiScale`](../../src/main/java/WayFarMap/Config.java#L779)<br>`uiScale` | **`0`**<br>0…6<br>авто, 1×…6× | Карта мира → Основное<br>«Масштаб интерфейса» | [ScaledScreen](../../src/main/java/WayFarMap/client/gui/ui/ScaledScreen.java#L105) | Авто рассчитывает масштаб по 800 × 450. Ручной ограничен доступным местом по 427 × 300, минимум 1. Влияет на размеры и детализацию вида CPU и GPU. |
| [`map.rightClickClearsText`](../../src/main/java/WayFarMap/Config.java#L788)<br>`rightClickClearsText` | **`true`** | Карта мира → Основное<br>«Очистка полей правым кликом» | [FlatTextField](../../src/main/java/WayFarMap/client/gui/ui/FlatTextField.java#L51) | Правая кнопка мыши очищает непустое поле при клике. CPU вызывает обработчик очистки. |
| [`map.updateCheck`](../../src/main/java/WayFarMap/Config.java#L795)<br>`updateCheck` | **`2`**<br>0…2<br>выкл., только новые версии, всегда | Карта мира → Основное<br>«Проверка обновлений» | [UpdateChecker](../../src/main/java/WayFarMap/client/UpdateChecker.java#L71) | Проверка GitHub при входе в мир. До одного фонового запроса за запуск, режим определяет вывод в чат. CPU и сеть. |
| [`map.followPlayer`](../../src/main/java/WayFarMap/Config.java#L806)<br>`mapFollowPlayer` | **`false`** | Карта → прицел | [MapCamera](../../src/main/java/WayFarMap/client/gui/MapCamera.java#L225)<br>[GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L177) | При открытии и движении центрирует по игроку. Перетаскивание приостанавливает слежение. CPU обновляет камеру, GPU рисует новый участок. |
| [`map.smoothCamera`](../../src/main/java/WayFarMap/Config.java#L813)<br>`mapSmoothCamera` | **`true`** | Карта мира → Навигация<br>«Плавная камера» | [MapCamera](../../src/main/java/WayFarMap/client/gui/MapCamera.java#L136) | При следующем центрировании камера плавно перемещается. Больше промежуточных кадров с изменившимся видом для CPU и GPU. |
| [`map.buttonLayout`](../../src/main/java/WayFarMap/Config.java#L821)<br>`mapButtonLayout` | **`1`**<br>0…1<br>современная, классическая | Карта мира → Кнопки на карте<br>«Раскладка кнопок» | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L248) | Перестраивает шапку. В современной раскладке слои в боковой панели, в классической в меню. CPU и GPU меняют порядок элементов. |

### Кнопки карты мира

Все 13 переключателей создаются одним [циклом](../../src/main/java/WayFarMap/Config.java#L831). На [построении интерфейса](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L192) проверяются имена кнопок. При скрытии уменьшается число элементов интерфейса для CPU и GPU. Объём данных карты, работа слоёв и назначенные горячие клавиши сохраняются. Шестерёнка, название измерения и закрытие остаются доступны.

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`map.button_waypoints`](../../src/main/java/WayFarMap/Config.java#L834)<br>`mapButtonShown[0]` | **`true`** | Карта мира → Кнопки на карте<br>«Вейпоинты (флажок)» | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L232) | Открытие списка вейпоинтов. По умолчанию доступен и по `U`. |
| [`map.button_stats`](../../src/main/java/WayFarMap/Config.java#L834)<br>`mapButtonShown[1]` | **`true`** | Карта мира → Кнопки на карте<br>«Данные карты (размер и очистка)» | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L226) | Размер данных карты и очистка. |
| [`map.button_export`](../../src/main/java/WayFarMap/Config.java#L834)<br>`mapButtonShown[2]` | **`true`** | Карта мира → Кнопки на карте<br>«Снимок карты (фотоаппарат)» | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L222) | Снимок карты. Скрытие кнопки не отменяет запущенный экспорт. |
| [`map.button_addons`](../../src/main/java/WayFarMap/Config.java#L834)<br>`mapButtonShown[3]` | **`true`** | Карта мира → Кнопки на карте<br>«Слои модов» | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L281)<br>[MapLayers](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L92) | Меню или панель слоёв при доступных дополнениях. |
| [`map.button_follow`](../../src/main/java/WayFarMap/Config.java#L834)<br>`mapButtonShown[4]` | **`true`** | Карта мира → Кнопки на карте<br>«Следовать за игроком (прицел)» | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L335) | Переключатель слежения. Состояние хранится в `followPlayer`. |
| [`map.button_light`](../../src/main/java/WayFarMap/Config.java#L834)<br>`mapButtonShown[5]` | **`true`** | Карта мира → Кнопки на карте<br>«Освещение (солнце / луна)» | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L336) | Переключатель освещения `lightMode`. |
| [`map.button_caves`](../../src/main/java/WayFarMap/Config.java#L834)<br>`mapButtonShown[6]` | **`true`** | Карта мира → Кнопки на карте<br>«Пещеры (холм с туннелем)» | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L337) | Выбор режима пещер `caveMode`. |
| [`map.button_modes`](../../src/main/java/WayFarMap/Config.java#L834)<br>`mapButtonShown[7]` | **`true`** | Карта мира → Кнопки на карте<br>«Режимы (карта, кубик, кольца или дерево)» | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L338) | Выбор плоского вида, 3D или загрузки области. |
| [`map.button_grid`](../../src/main/java/WayFarMap/Config.java#L834)<br>`mapButtonShown[8]` | **`true`** | Карта мира → Кнопки на карте<br>«Сетка чанков» | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L339) | Циклическая смена сетки. |
| [`map.button_mobs`](../../src/main/java/WayFarMap/Config.java#L834)<br>`mapButtonShown[9]` | **`true`** | Карта мира → Кнопки на карте<br>«Мобы (крипер)» | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L340) | Меню фильтров мобов, игроков и предметов. |
| [`map.button_team`](../../src/main/java/WayFarMap/Config.java#L834)<br>`mapButtonShown[10]` | **`true`** | Карта мира → Кнопки на карте<br>«Команда онлайн» | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L384) | Список команды. Требуется хотя бы один товарищ онлайн. |
| [`map.button_help`](../../src/main/java/WayFarMap/Config.java#L834)<br>`mapButtonShown[11]` | **`true`** | Карта мира → Кнопки на карте<br>«Справка (?)» | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L367) | Справка. |
| [`map.button_about`](../../src/main/java/WayFarMap/Config.java#L834)<br>`mapButtonShown[12]` | **`true`** | Карта мира → Кнопки на карте<br>«О моде (i)» | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L356) | Сведения о моде. |

<a id="cfg-flat"></a>

## 2D-карта, обработка и сохранение

Файл `client.cfg`. Выбранный вид и графические эффекты читаются при отображении кадра. [Меню режимов](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L718) совместно меняет `isometric`, `displayMode` и `showPlants`. [Биомы и топография](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L300) используют данные по столбцам, исключают обычный 3D-вид и не показывают пещерные слои. Вид биомов дополнительно [фиксирует дневной свет](../../src/main/java/WayFarMap/Config.java#L2391).

Для изолиний [условие видимости](../../src/main/java/WayFarMap/Config.java#L854) проверяет общую топографию. Если она нужна только на миникарте, сперва выберите топографию карты мира, задайте параметры и верните прежний вид.

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`map.displayMode`](../../src/main/java/WayFarMap/Config.java#L845)<br>`mapDisplayMode` | **`0`**<br>0…2<br>блоки, биомы, топография | Карта → режимы | [MapManager](../../src/main/java/WayFarMap/client/map/MapManager.java#L117)<br>[MapLayers](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L297) | Выбирает блоки, биомы или карту высот. Последняя добавляет расчёт CPU и текстуры GPU. |
| [`map.topoContours`](../../src/main/java/WayFarMap/Config.java#L855)<br>`topoContours` | **`true`** | 2D-карта → Вид<br>«Изолинии» | [Topography](../../src/main/java/WayFarMap/client/map/Topography.java#L187) | Изолинии высоты в топографии. Смена изменяет ключ кеша, нужны CPU и обновление текстур GPU. |
| [`map.topoContourInterval`](../../src/main/java/WayFarMap/Config.java#L857)<br>`topoContourInterval` | **`4`**<br>2…32, шаг 2 | 2D-карта → Вид<br>«Шаг изолиний»<br>↳ `topoContours` | [Topography](../../src/main/java/WayFarMap/client/map/Topography.java#L187) | Высота между линиями в блоках. Требует включённых изолиний. CPU пересчитывает линии. |
| [`map.lightMode`](../../src/main/java/WayFarMap/Config.java#L869)<br>`mapLightMode` | **`0`**<br>0…2<br>авто, день, ночь | Карта → солнце или луна | [Config](../../src/main/java/WayFarMap/Config.java#L2391)<br>[MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L521) | Освещённость вида. В темноте возможен дополнительный проход GPU по текстуре свечения. |
| [`map.caveMode`](../../src/main/java/WayFarMap/Config.java#L877)<br>`caveMode` | **`0`**<br>0…2<br>авто, выкл, вкл | Карта → пещеры, `K` | [MapManager](../../src/main/java/WayFarMap/client/map/MapManager.java#L842) | Слой по высоте игрока или выбранный вручную. CPU проверяет автоматический переход каждые 10 тиков. Пещеры требуют отдельных данных RAM и диска. |
| [`map.caveSolid`](../../src/main/java/WayFarMap/Config.java#L885)<br>`caveSolid` | **`0`**<br>0…2<br>чёрная, разрез, серый разрез | 2D-карта → Вид<br>«Сплошная порода в пещерах» | [ChunkScanner](../../src/main/java/WayFarMap/client/map/ChunkScanner.java#L88)<br>[DioramaTerrain](../../src/main/java/WayFarMap/client/map/DioramaTerrain.java#L168) | Заполнение сплошных столбцов при сканировании. Меняет расчёт CPU. После закрытия меню ближайший слой запрашивается заново, прочие меняются постепенно. |
| [`map.layerFadeMs`](../../src/main/java/WayFarMap/Config.java#L895)<br>`layerFadeMs` | **`300`**<br>0…1000, шаг 50 | 2D-карта → Вид<br>«Плавная смена слоёв» | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L122)<br>[Topography](../../src/main/java/WayFarMap/client/map/Topography.java#L115) | Длительность перехода в миллисекундах. 0 отключает наложение. При смене слоёв в одном измерении временно нужны ссылка на предыдущий слой в RAM и два прохода GPU. |
| [`map.useTextureColors`](../../src/main/java/WayFarMap/Config.java#L907)<br>`useTextureColors` | **`true`** | 2D-карта → Цвета<br>«Цвета текстур» | [BlockColors](../../src/main/java/WayFarMap/client/map/BlockColors.java#L191) | Средний цвет текстуры с запасным цветом карты. При выключении сразу выбирается цвет карты при новом расчёте. CPU и RAM на кеши после очистки. |
| [`map.biomeColorSaturation`](../../src/main/java/WayFarMap/Config.java#L914)<br>`biomeColorSaturation` | **`1.0`**<br>0.5…2.0, шаг 0.05 | 2D-карта → Цвета<br>«Насыщенность цветов биомов» | [BlockColors](../../src/main/java/WayFarMap/client/map/BlockColors.java#L48) | Множитель насыщенности и частично контраста. 1 пропускает коррекцию CPU. Старые участки обновляются при повторном сканировании. |
| [`map.seeThroughGlass`](../../src/main/java/WayFarMap/Config.java#L927)<br>`seeThroughGlass` | **`true`** | 2D-карта → Цвета<br>«Видеть сквозь стекло» | [ChunkScanner](../../src/main/java/WayFarMap/client/map/ChunkScanner.java#L431) | При новом сканировании CPU ищет поверхность под стеклом и учитывает оттенок. Ранее сохранённые цвета могут остаться. |
| [`map.showPlants`](../../src/main/java/WayFarMap/Config.java#L934)<br>`showPlants` | **`true`** | Карта → режимы → 2D с растениями или без | [MapManager](../../src/main/java/WayFarMap/client/map/MapManager.java#L488)<br>[DioramaMesh](../../src/main/java/WayFarMap/client/DioramaMesh.java#L162) | Переключение доступного слоя без растений. Топография использует этот слой при наличии. Для старых данных может потребоваться новое сканирование CPU. |
| [`map.unexploredPattern`](../../src/main/java/WayFarMap/Config.java#L944)<br>`unexploredPattern` | **`0`**<br>0…2<br>без узора, линии, точки | 2D-карта → Исследованная область<br>«Неисследованные места» | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L187) | Узор на пустых местах. CPU строит геометрию, GPU рисует фон. |
| [`map.edgeShadow`](../../src/main/java/WayFarMap/Config.java#L952)<br>`edgeShadow` | **`false`** | 2D-карта → Исследованная область<br>«Тень у границы» | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L263) | Тень и подсветка границы. Дополнительная работа GPU только для обычных регионов, без дальних плиток. |

### Сетка и след

Сетка рисуется на плоских картах. [Кнопка карты](../../src/main/java/WayFarMap/Config.java#L2548) перебирает общий вид, регионы, чанки и выключение. [Привязанная клавиша](../../src/main/java/WayFarMap/Config.java#L2536) меняет только видимость. Ширина чанка меньше шести пикселей интерфейса [скрывает границы чанков](../../src/main/java/WayFarMap/client/MapDrawer.java#L365). При стиле «только чанки» в этом случае пропадает вся сетка.

След заполняется на клиентских тиках. [Дискретизация](../../src/main/java/WayFarMap/client/PlayerTrail.java#L55) идёт по плоскости XZ, шаг минимум 1.5 блока. При выключении, выходе или смене измерения очередь очищается. Стиль применяется при отрисовке.

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`map.chunkGrid`](../../src/main/java/WayFarMap/Config.java#L961)<br>`chunkGrid` | **`false`** | Карта → сетка | [MapLayers](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L363)<br>[MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L556) | Видимость сетки. CPU готовит линии, GPU рисует. У миникарты возможно своё значение. |
| [`map.gridStyle`](../../src/main/java/WayFarMap/Config.java#L969)<br>`gridStyle` | **`0`**<br>0…2<br>по умолчанию, только регионы, только чанки | Карта → сетка, повторные нажатия | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L365) | Шаг 16 блоков для чанков, 512 для регионов. При отдалении редкая сетка сокращает число линий CPU и GPU. |
| [`map.gridLineWidth`](../../src/main/java/WayFarMap/Config.java#L978)<br>`gridLineWidth` | **`1`**<br>1…8 | 2D-карта → Сетка<br>«Толщина линий» | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L377) | Экранные пиксели. GPU заполняет полосу не шире рассчитанного промежутка между линиями с учётом масштаба. |
| [`map.gridChunkColor`](../../src/main/java/WayFarMap/Config.java#L988)<br>`gridChunkColor` | **`#FFFFFF`**<br>RGB | 2D-карта → Сетка<br>«Цвет линий чанков» | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L378) | RGB линий чанков. Меняется цвет GPU. |
| [`map.gridChunkOpacity`](../../src/main/java/WayFarMap/Config.java#L995)<br>`gridChunkOpacity` | **`20`**<br>5…100, шаг 5 | 2D-карта → Сетка<br>«Плотность чанков, %» | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L378) | Непрозрачность линий чанков в процентах. Альфа-канал GPU. |
| [`map.gridRegionColor`](../../src/main/java/WayFarMap/Config.java#L1005)<br>`gridRegionColor` | **`#FFFFFF`**<br>RGB | 2D-карта → Сетка<br>«Цвет линий регионов» | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L379) | RGB границ регионов. Учитывается, когда стиль показывает регионы. Цвет GPU. |
| [`map.gridRegionOpacity`](../../src/main/java/WayFarMap/Config.java#L1012)<br>`gridRegionOpacity` | **`45`**<br>5…100, шаг 5 | 2D-карта → Сетка<br>«Плотность регионов, %» | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L379) | Непрозрачность границ регионов в процентах. Альфа-канал GPU. |
| [`map.playerTrail`](../../src/main/java/WayFarMap/Config.java#L1024)<br>`playerTrail` | **`false`** | 2D-карта → След игрока<br>«След игрока» | [PlayerTrail](../../src/main/java/WayFarMap/client/PlayerTrail.java#L55) | Сбор пути и показ линии. CPU добавляет точки, RAM хранит очередь, GPU рисует сегменты. |
| [`map.playerTrailLength`](../../src/main/java/WayFarMap/Config.java#L1032)<br>`playerTrailLength` | **`400`**<br>100…2000, шаг 100 | 2D-карта → След игрока<br>«Длина следа»<br>↳ `playerTrail` | [PlayerTrail](../../src/main/java/WayFarMap/client/PlayerTrail.java#L70) | Длина в блоках. До `ceil(длина / 1.5)` точек, при 400 до 267. Растут RAM и число операций CPU и GPU. |
| [`map.playerTrailColorMode`](../../src/main/java/WayFarMap/Config.java#L1042)<br>`playerTrailColorMode` | **`0`**<br>0…4<br>один цвет, радуга, по скорости, по высоте, огонь | 2D-карта → След игрока<br>«Цвета следа»<br>↳ `playerTrail` | [PlayerTrail](../../src/main/java/WayFarMap/client/PlayerTrail.java#L296) | CPU выбирает цвета по режиму для каждой точки. |
| [`map.playerTrailColor`](../../src/main/java/WayFarMap/Config.java#L1051)<br>`playerTrailColor` | **`#4C9AFF`**<br>RGB | 2D-карта → След игрока<br>«Цвет следа»<br>↳ `playerTrail` | [PlayerTrail](../../src/main/java/WayFarMap/client/PlayerTrail.java#L323) | RGB для одноцветного режима 0. В остальных режимах поле скрыто. Меняется цвет GPU. |
| [`map.playerTrailStyle`](../../src/main/java/WayFarMap/Config.java#L1059)<br>`playerTrailStyle` | **`0`**<br>0…2<br>линия, пунктир, точки | 2D-карта → След игрока<br>«Вид следа»<br>↳ `playerTrail` | [PlayerTrail](../../src/main/java/WayFarMap/client/PlayerTrail.java#L180) | Линия, штрихи или точки. CPU разбивает путь на элементы, GPU выводит их. |
| [`map.playerTrailWidth`](../../src/main/java/WayFarMap/Config.java#L1067)<br>`playerTrailWidth` | **`2`**<br>1…4 | 2D-карта → След игрока<br>«Толщина следа»<br>↳ `playerTrail` | [PlayerTrail](../../src/main/java/WayFarMap/client/PlayerTrail.java#L199) | Толщина следа. Более широкая линия занимает больше пикселей GPU. |
| [`map.playerTrailFade`](../../src/main/java/WayFarMap/Config.java#L1077)<br>`playerTrailFade` | **`true`** | 2D-карта → След игрока<br>«Затухание»<br>↳ `playerTrail` | [PlayerTrail](../../src/main/java/WayFarMap/client/PlayerTrail.java#L165) | Непрозрачность убывает к началу пути. CPU рассчитывает альфа-канал. |
| [`map.playerTrailAnimated`](../../src/main/java/WayFarMap/Config.java#L1084)<br>`playerTrailAnimated` | **`true`** | 2D-карта → След игрока<br>«Анимация»<br>↳ `playerTrail` | [PlayerTrail](../../src/main/java/WayFarMap/client/PlayerTrail.java#L193) | Движение штрихов и точек, перелив радуги. CPU использует время кадра. |

### Сканирование, диск и обмен

Эти три параметра читаются в клиентском тике. [Основной цикл](../../src/main/java/WayFarMap/client/map/MapManager.java#L772) отделяет сканирование от захвата 3D и загрузки по команде. [Период сохранения](../../src/main/java/WayFarMap/client/map/MapManager.java#L818) относится к данным карты. Для полученных измерений есть дополнительная обработка каждые 100 тиков.

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`map.chunksScannedPerTick`](../../src/main/java/WayFarMap/Config.java#L1417)<br>`chunksScannedPerTick` | **`16`**<br>1…64 | 2D-карта → Сканирование и сохранение<br>«Чанков за тик» | [MapManager](../../src/main/java/WayFarMap/client/map/MapManager.java#L772) | Бюджет чанков за тик. В пещере дополнительно для поверхности `max(1, бюджет / 4)`. При 16 это ещё 4. Рост увеличивает работу CPU и поток новых данных. |
| [`map.autosaveIntervalSeconds`](../../src/main/java/WayFarMap/Config.java#L1427)<br>`autosaveIntervalSeconds` | **`60`**<br>10…600, шаг 10 | 2D-карта → Сканирование и сохранение<br>«Автосохранение (с)» | [MapManager](../../src/main/java/WayFarMap/client/map/MapManager.java#L819) | Секунды между постановками записи 2D и вызовами сохранения 3D. Частая запись нагружает CPU и диск, редкая дольше удерживает изменения в RAM. |
| [`map.shareWithTeam`](../../src/main/java/WayFarMap/Config.java#L1437)<br>`shareMapWithTeam` | **`true`** | 2D-карта → Сканирование и сохранение<br>«Общая карта команды» | [TeamMapClient](../../src/main/java/WayFarMap/client/map/TeamMapClient.java#L101) | Участие клиента в обмене с группой сервера. При включении возможна досылка ранее изученного. CPU, сеть, очереди RAM и диск. Метки и список товарищей обрабатываются отдельно. |

<a id="cfg-iso"></a>

## 3D-карта и запись блоков

Файл `client.cfg`. Есть три независимых действия. `isometric` выбирает изображение при следующем кадре, `record3d` разрешает обычный сбор блоков в игре, а [chunkload3d](#cfg-command) запрашивает захват при загрузке области. Включение просмотра само по себе не достраивает недостающие данные. При `isometric=true` и `record3d=true` [MapManager](../../src/main/java/WayFarMap/client/map/MapManager.java#L763) может готовить вид возле игрока и при закрытой карте.

Порядок применения лимитов важен при поиске задержек.

- [FreeView.begin](../../src/main/java/WayFarMap/client/map/iso/FreeView.java#L277) выбирает число потоков, когда создаёт конвейер. Приоритет имеют положительное значение теста `pipelineBench`, затем `-Dwayfarmap.workers`, затем `isoWorkers`, затем автоматический расчёт. Простое открытие окна может повторно использовать существующий конвейер. Для проверки значения смените измерение или перезайдите в мир и проверьте сообщение [builder threads](../../src/main/java/WayFarMap/client/map/iso/FreePipeline.java#L430).
- [FreePipeline.makeRoom](../../src/main/java/WayFarMap/client/map/iso/FreePipeline.java#L1265) проверяет количество и оценку размера при освобождении места. Превышения одного из двух порогов достаточно, чтобы искать кандидата на выгрузку. Закреплённые регионы остаются в памяти. Ради задачи в стыке до четырёх регионов допускается превышение бюджета. В расчёт входят распакованные массивы, остальная куча и видеопамять учитываются отдельно.
- [IsoMap](../../src/main/java/WayFarMap/client/map/iso/IsoMap.java#L336) назначает сроки для частей работы. Их можно превысить на отдельном чанке. При выгрузке и команде у построения моделей есть [собственный срок](../../src/main/java/WayFarMap/client/map/iso/IsoMap.java#L931).

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`map.isometric`](../../src/main/java/WayFarMap/Config.java#L1094)<br>`isometric` | **`false`** | Карта → режимы → 3D | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L437)<br>[MapManager](../../src/main/java/WayFarMap/client/map/MapManager.java#L763) | Выбирает 3D из записанных блоков. Общие биомы или топография при конфликте важнее. Построение требует CPU, кешей RAM и буферов GPU. |
| [`map.isoRotation`](../../src/main/java/WayFarMap/Config.java#L1102)<br>`isoRotation` | **`0`**<br>0…3<br>юго-восток, северо-восток, северо-запад, юго-запад | 3D → поворот к стандартному виду | [IsoCamera](../../src/main/java/WayFarMap/client/gui/IsoCamera.java#L26)<br>[GuiMapPictures](../../src/main/java/WayFarMap/client/gui/GuiMapPictures.java#L313) | Ориентация при завершении поворота к одному из четырёх ракурсов, в том числе по `R`. Влияет и на экспорт. Меняется видимый набор данных CPU и GPU. |
| [`map.isoQuality`](../../src/main/java/WayFarMap/Config.java#L1111)<br>`isoQuality` | **`3`**<br>0…3 | 3D-карта → 3D-вид<br>«Качество» или панель 3D | [IsoCamera](../../src/main/java/WayFarMap/client/gui/IsoCamera.java#L269)<br>[IsoLog](../../src/main/java/WayFarMap/client/map/iso/IsoLog.java#L219) | Заявлены 8, 16, 32, 64 пикселя на блок. Изменения видны на панели и в журнале. Влияние на CPU, RAM и GPU рендера не подтверждено. |
| [`map.isoSmooth`](../../src/main/java/WayFarMap/Config.java#L1122)<br>`isoSmooth` | **`true`** | 3D-карта → 3D-вид<br>«Сглаживание издалека» | [IsoLog](../../src/main/java/WayFarMap/client/map/iso/IsoLog.java#L221) | Журнал читает флаг. Влияние на работу CPU, RAM и GPU при дальнем виде не подтверждено. См. проверку регуляторов выше. |
| [`map.isoPlayerModel`](../../src/main/java/WayFarMap/Config.java#L1131)<br>`isoPlayerModel` | **`true`** | 3D-карта → 3D-вид<br>«Игрок 3D-моделью» | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L1005) | Модель локального игрока вместо маркера, если включён `playerMarker.shown` и игрок в кадре. Дополнительная работа CPU и GPU. |
| [`map.record3d`](../../src/main/java/WayFarMap/Config.java#L1140)<br>`record3d` | **`false`** | 3D → переключатель под качеством | [IsoMap](../../src/main/java/WayFarMap/client/map/iso/IsoMap.java#L708)<br>[MapManager](../../src/main/java/WayFarMap/client/map/MapManager.java#L763) | Захват при сканировании или выгрузке чанка. CPU копирует и кодирует, RAM держит очередь, диск хранит `dim<id>/blocks`. Отключение не стирает данные. |
| [`map.isoWholeChunks`](../../src/main/java/WayFarMap/Config.java#L1148)<br>`isoWholeChunks` | **`true`** | 3D-карта → Запись блоков<br>«Сохранять чанки целиком» | [IsoMap](../../src/main/java/WayFarMap/client/map/iso/IsoMap.java#L932) | При следующем захвате пишет столбцы до низа. Растут работа CPU, RAM и объём на диске. На границе карты полный захват возможен и при `false`. |
| [`map.isoCaptureMs`](../../src/main/java/WayFarMap/Config.java#L1156)<br>`isoCaptureMs` | **`5`**<br>1…20 | 3D-карта → Запись блоков<br>«Копирование чанков, мс/тик» | [IsoMap](../../src/main/java/WayFarMap/client/map/iso/IsoMap.java#L336)<br>[ChunkLoadClient](../../src/main/java/WayFarMap/client/map/ChunkLoadClient.java#L273) | Миллисекунды на тик для обычного копирования. Больше времени CPU уменьшает отставание очереди, но может задержать кадр. Для загрузки области запрашивается минимум 2 мс. |
| [`map.isoWorkers`](../../src/main/java/WayFarMap/Config.java#L1167)<br>`isoWorkers` | **`0`**<br>0…32 | 3D-карта → Запись блоков<br>«Потоки построения 3D-карты» | [FreePipeline](../../src/main/java/WayFarMap/client/map/iso/FreePipeline.java#L392) | Число потоков построения при создании конвейера. 0 даёт `max(1, доступные процессоры − 2)`. Больше потоков делят CPU и держат рабочие данные в RAM. |
| [`map.isoRegionsMax`](../../src/main/java/WayFarMap/Config.java#L1178)<br>`isoRegionsMax` | **`0`**<br>0…256 | 3D-карта → Запись блоков<br>«Регионов 3D-карты в памяти» | [FreePipeline](../../src/main/java/WayFarMap/client/map/iso/FreePipeline.java#L383) | Количество распакованных регионов. 0 означает 24, 1…3 превращаются в 4. Снижение экономит RAM ценой возможного повторного чтения и распаковки CPU. |
| [`map.isoRegionMemoryMb`](../../src/main/java/WayFarMap/Config.java#L1188)<br>`isoRegionMemoryMb` | **`0`**<br>0…8192, шаг 64 | 3D-карта → Запись блоков<br>«Память под регионы 3D-карты, МБ» | [FreePipeline](../../src/main/java/WayFarMap/client/map/iso/FreePipeline.java#L370) | Бюджет распакованных регионов в МиБ. 0 означает шестую часть максимума кучи JVM в пределах 256…2048 МиБ. Явное значение переводится в байты сдвигом на 20. |

<a id="cfg-layers"></a>

## Слои модов на карте мира

Файл `client.cfg`. Флаги карты находятся в меню или боковой панели слоёв. Настройки оформления находятся на вкладке «Слои модов». Отображение меняется со следующим кадром, сетевые слои дополнительно ждут ответа. [Проверки Mods](../../src/main/java/WayFarMap/client/integration/Mods.java#L41) зависят от присутствия мода, версии API и состояния интеграции. Активный флаг может не дать изображения. В [режиме загрузки области](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L330) обычные слои пропускаются. Для диорамы и полноценной карты 3D действуют отдельные пути.

Слой руды исключает слой жидкостей, при двух включённых ключах [последний загруженный](../../src/main/java/WayFarMap/Config.java#L1234) оставляет жидкости. Флаги `FullRange` действуют при показе соответствующей зоны, в том числе на плоской миникарте с собственным набором слоёв. Все контуры увеличивают число элементов для CPU и GPU.

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`map.oreVeins`](../../src/main/java/WayFarMap/Config.java#L1202)<br>`showOreVeins` | **`true`** | Карта → слои модов | [MapLayers](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L407) | Разведанные жилы VisualProspecting. CPU отбирает значки, GPU выводит их и подписи. |
| [`map.oreLabels`](../../src/main/java/WayFarMap/Config.java#L1214)<br>`oreLabels` | **`0`**<br>0…1<br>всегда, при наведении | Слои модов → Рудные жилы<br>«Названия жил» | [OreLabels](../../src/main/java/WayFarMap/client/integration/OreLabels.java#L15) | Подписи жил. При постоянном показе CPU проверяет перекрытия и GPU выводит больше текста. |
| [`map.oreLabelMaxWidth`](../../src/main/java/WayFarMap/Config.java#L1223)<br>`oreLabelMaxWidth` | **`100`**<br>30…300, шаг 10 | Слои модов → Рудные жилы<br>«Ширина названия жилы» | [OreLabels](../../src/main/java/WayFarMap/client/integration/OreLabels.java#L20) | Ширина подписи в пикселях. CPU обрезает длинное имя с многоточием, GPU рисует оставшееся. |
| [`map.undergroundFluids`](../../src/main/java/WayFarMap/Config.java#L1234)<br>`showUndergroundFluids` | **`false`** | Карта → слои модов | [MapLayers](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L402) | Подземные жидкости VisualProspecting. CPU и GPU обрабатывают видимые месторождения. |
| [`map.claims`](../../src/main/java/WayFarMap/Config.java#L1244)<br>`showClaims` | **`false`** | Карта → слои модов | [MapLayers](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L475) | Приваты ServerUtilities. Нужен также Navigator. На карте мира требуется текущее измерение. Возможен сетевой запрос, CPU и GPU строят границы. |
| [`map.powerfails`](../../src/main/java/WayFarMap/Config.java#L1251)<br>`showPowerfails` | **`true`** | Карта → слои модов | [MapLayers](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L293) | Метки сбоев питания GregTech при наличии подходящего API. CPU и GPU зависят от числа аварий. |
| [`map.thaumcraftNodes`](../../src/main/java/WayFarMap/Config.java#L1258)<br>`showThaumcraftNodes` | **`true`** | Карта → слои модов | [MapLayers](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L251) | Узлы при наличии Thaumcraft и TCNodeTracker. CPU фильтрует найденные узлы, GPU рисует значки. |
| [`map.wireless`](../../src/main/java/WayFarMap/Config.java#L1267)<br>`showWireless` | **`true`** | Карта → слои модов | [MapLayers](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L289) | Точки беспроводного доступа AE2 при поддержке API дальности. CPU рассчитывает сечение на высоте игрока, GPU рисует зоны. |
| [`map.wirelessFullRange`](../../src/main/java/WayFarMap/Config.java#L1275)<br>`wirelessFullRange` | **`true`** | Слои модов → Беспроводная AE2<br>«Кольцо полного радиуса» | [WirelessLayer](../../src/main/java/WayFarMap/client/integration/WirelessLayer.java#L276) | Кольцо полной дальности AE2 вокруг сечения. |
| [`map.chargers`](../../src/main/java/WayFarMap/Config.java#L1285)<br>`showChargers` | **`true`** | Карта → слои модов | [MapLayers](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L285) | Зарядники GregTech или Ender IO. CPU и GPU зависят от числа зон. |
| [`map.chargersFullRange`](../../src/main/java/WayFarMap/Config.java#L1293)<br>`chargersFullRange` | **`true`** | Слои модов → Беспроводные зарядники<br>«Кольцо полного радиуса» | [ChargersLayer](../../src/main/java/WayFarMap/client/integration/ChargersLayer.java#L452) | Дополнительная граница максимального радиуса зарядников. |
| [`map.drones`](../../src/main/java/WayFarMap/Config.java#L1303)<br>`showDrones` | **`true`** | Карта → слои модов | [MapLayers](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L255) | Дрон-станции GregTech с соответствующим API. CPU и GPU выводят зоны связи. |
| [`map.dronesFullRange`](../../src/main/java/WayFarMap/Config.java#L1311)<br>`dronesFullRange` | **`true`** | Слои модов → Дрон-станции<br>«Кольцо полного радиуса» | [DronesLayer](../../src/main/java/WayFarMap/client/integration/DronesLayer.java#L260) | Контур полной дальности дрон-станций. |
| [`map.guards`](../../src/main/java/WayFarMap/Config.java#L1321)<br>`showGuards` | **`true`** | Карта → слои модов | [MapLayers](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L259) | Защита GregTech или Extra Utilities, включая факелы и люстры. CPU и GPU зависят от числа зон. |
| [`map.guardsFullRange`](../../src/main/java/WayFarMap/Config.java#L1330)<br>`guardsFullRange` | **`true`** | Слои модов → Защита от мобов<br>«Кольцо полного радиуса» | [GuardsLayer](../../src/main/java/WayFarMap/client/integration/GuardsLayer.java#L321) | Контур полной зоны защиты дополнительно к текущему сечению. |

### Сетевые слои и полёт

[PollutionLayer](../../src/main/java/WayFarMap/client/integration/PollutionLayer.java#L97) на тике проверяет флаги обеих карт после ответа сервера. Эта проверка не учитывает `minimap.enabled`. Чтобы прекратить запросы, выключите слой на обеих картах. [Opis](../../src/main/java/WayFarMap/client/integration/OpisLayer.java#L342) запрашивает два вида данных раздельно при выводе и дополнительно [проверяет права](../../src/main/java/WayFarMap/client/integration/OpisLayer.java#L91).

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`map.pollution`](../../src/main/java/WayFarMap/Config.java#L1340)<br>`showPollution` | **`false`** | Карта → слои модов | [MapLayers](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L263) | Загрязнение чанков GregTech. Нужен ответ сервера с модом. Сеть и RAM на данные измерений, CPU и GPU на окраску. |
| [`map.pollutionRefresh`](../../src/main/java/WayFarMap/Config.java#L1349)<br>`pollutionRefresh` | **`5`**<br>2…60 | Слои модов → Загрязнение<br>«Обновление, с» | [PollutionLayer](../../src/main/java/WayFarMap/client/integration/PollutionLayer.java#L101) | Секунды между запросами загрязнения. Меньший интервал увеличивает сеть и работу сервера со следующей проверки времени. |
| [`map.pollutionStyle`](../../src/main/java/WayFarMap/Config.java#L1359)<br>`pollutionStyle` | **`0`**<br>0…1<br>по чанкам, плавно | Слои модов → Загрязнение<br>«Вид» | [PollutionLayer](../../src/main/java/WayFarMap/client/integration/PollutionLayer.java#L190) | Плавный режим добавляет расчёты CPU и текстуру GPU. При невозможности его вывести остаются квадраты. |
| [`map.opisTimes`](../../src/main/java/WayFarMap/Config.java#L1369)<br>`showOpisTimes` | **`false`** | Карта → слои модов | [MapLayers](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L392) | Медленные чанки по данным последнего запуска Opis. Требуются права. Дополнительный запрос, CPU сервера и вывод GPU. |
| [`map.opisLoaded`](../../src/main/java/WayFarMap/Config.java#L1377)<br>`showOpisLoaded` | **`false`** | Карта → слои модов | [MapLayers](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L393) | Загруженные сервером чанки Opis. Требуются права. Сеть, RAM для списка, CPU и GPU для его обработки. |
| [`map.opisRefresh`](../../src/main/java/WayFarMap/Config.java#L1385)<br>`opisRefresh` | **`10`**<br>2…300 | Слои модов → Opis<br>«Обновление, с» | [OpisLayer](../../src/main/java/WayFarMap/client/integration/OpisLayer.java#L100) | Секунды между запросами каждого вида. Меньший интервал чаще нагружает CPU сервера. Для перепроверки прав используется также удвоенный интервал. |
| [`map.flight`](../../src/main/java/WayFarMap/Config.java#L1397)<br>`showFlight` | **`true`** | Карта → слои модов | [MapLayers](../../src/main/java/WayFarMap/client/gui/MapLayers.java#L281) | Пилоны MagLev GregTech или шпили Automagy. CPU и GPU отображают области действия. |
| [`map.flightFullRange`](../../src/main/java/WayFarMap/Config.java#L1406)<br>`flightFullRange` | **`true`** | Слои модов → Полёт<br>«Контур полного радиуса» | [FlightLayer](../../src/main/java/WayFarMap/client/integration/FlightLayer.java#L363) | Показывает полный контур зоны полёта, в частности за пределом высоты пилона. |

<a id="cfg-player"></a>

## Значок игрока

Файл `client.cfg`. Параметры применяются со следующего кадра. [3D-карта](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L1005) учитывает общий флаг и `isoPlayerModel`. В [диораме](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L150) отдельный указатель у ног модели использует цвета и обводку. Форма и размер обычного значка относятся к [плоскому маркеру](../../src/main/java/WayFarMap/client/MapDrawer.java#L543).

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`playerMarker.shown`](../../src/main/java/WayFarMap/Config.java#L1449)<br>`playerMarkerShown` | **`true`** | Значок игрока → Внешний вид<br>«Показывать значок игрока» | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L543)<br>[DioramaRenderer](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L150) | Видимость собственного значка и модели. При выключении CPU и GPU пропускают их рисование. |
| [`playerMarker.style`](../../src/main/java/WayFarMap/Config.java#L1457)<br>`playerMarkerStyle` | **`0`**<br>0…5<br>стрелка, треугольник, уголок, ромб, круг с носиком, точка | Значок игрока → Внешний вид<br>«Вид»<br>↳ `shown` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L551) | Геометрия значка. CPU подбирает фигуру, GPU выводит её. |
| [`playerMarker.scale`](../../src/main/java/WayFarMap/Config.java#L1466)<br>`playerMarkerScale` | **`100`**<br>50…300, шаг 10 | Значок игрока → Внешний вид<br>«Размер, %»<br>↳ `shown` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L550) | Масштаб маркера в процентах. Изменяет площадь вывода GPU. |
| [`playerMarker.color`](../../src/main/java/WayFarMap/Config.java#L1476)<br>`playerMarkerColor` | **`#FFFFFF`**<br>RGB | Значок игрока → Внешний вид<br>«Цвет»<br>↳ `shown` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L552)<br>[DioramaRenderer](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L159) | Цвет заливки и указателя в диораме. Меняется RGB на GPU. |
| [`playerMarker.outline`](../../src/main/java/WayFarMap/Config.java#L1483)<br>`playerMarkerOutline` | **`true`** | Значок игрока → Внешний вид<br>«Обводка»<br>↳ `shown` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L553)<br>[DioramaRenderer](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L156) | Дополнительный контур. Добавляет работу CPU и GPU. |
| [`playerMarker.outlineColor`](../../src/main/java/WayFarMap/Config.java#L1491)<br>`playerMarkerOutlineColor` | **`#000000`**<br>RGB | Значок игрока → Внешний вид<br>«Цвет обводки»<br>↳ `outline` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L553)<br>[DioramaRenderer](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L157) | Цвет обводки при включённом контуре. Меняется RGB на GPU. |

<a id="cfg-entities"></a>

## Существа и предметы

Файл `client.cfg`. Фильтры читаются при выводе кадра. Товарищей по команде [обрабатывают отдельно](../../src/main/java/WayFarMap/client/MapDrawer.java#L655). При пересечении категорий действует порядок [MapDrawer.entityColor](../../src/main/java/WayFarMap/client/MapDrawer.java#L1088) — питомец, враждебный, дружелюбный, фоновый и оставшийся нейтральный. Тот же фильтр вызывает [IsoEntityDrawer](../../src/main/java/WayFarMap/client/IsoEntityDrawer.java#L113). Видимые мобы требуют временных списков в RAM, отбора и сортировки на CPU, а затем отрисовки GPU. Скрытие категории уменьшает число кандидатов после фильтра. Начальный обход загруженных сущностей остаётся.

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`entities.showOtherPlayers`](../../src/main/java/WayFarMap/Config.java#L1502)<br>`showOtherPlayers` | **`true`** | Карта → мобы | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L656) | Игроки вне команды. Отдельная проверка также при выводе 3D-моделей. |
| [`entities.showHostileMobs`](../../src/main/java/WayFarMap/Config.java#L1512)<br>`showHostileMobs` | **`true`** | Карта → мобы | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1093) | Враждебные, красная рамка. |
| [`entities.showPassiveMobs`](../../src/main/java/WayFarMap/Config.java#L1519)<br>`showPassiveMobs` | **`true`** | Карта → мобы | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1101) | Нейтральные, включая животных, серая рамка. |
| [`entities.showAmbientMobs`](../../src/main/java/WayFarMap/Config.java#L1526)<br>`showAmbientMobs` | **`true`** | Карта → мобы | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1099) | Фоновые, например летучие мыши, фиолетовая рамка. |
| [`entities.showOtherEntities`](../../src/main/java/WayFarMap/Config.java#L1533)<br>`showOtherEntities` | **`true`** | Карта → мобы | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1096) | Дружелюбные, например жители и големы, зелёная рамка. |
| [`entities.showPets`](../../src/main/java/WayFarMap/Config.java#L1540)<br>`showPets` | **`true`** | Карта → мобы | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1090) | Приручённые, синяя рамка. При отключении они не переходят в другую категорию. |

### Значки и подписи

[Плоская отрисовка](../../src/main/java/WayFarMap/client/MapDrawer.java#L683) сортирует мобов по расстоянию до центра вида. Вне лимита остаются точки. Имена с бирок появляются у значков, поэтому снятие `icons` скрывает и такие подписи. [Радар предметов](../../src/main/java/WayFarMap/client/MapDrawer.java#L788) использует тот же численный лимит отдельно от мобов и умножает оба коэффициента значков. Выключение `icons` блокирует редактирование `iconLimit` и `iconScale` в меню. Их значения продолжают влиять на предметы.

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`entities.verticalRange`](../../src/main/java/WayFarMap/Config.java#L1541)<br>`entityVerticalRange` | **`32`**<br>4…256, шаг 4 | Мобы → Что показывать<br>«Диапазон по высоте» | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L669)<br>[ItemRadar](../../src/main/java/WayFarMap/client/ItemRadar.java#L119)<br>[DioramaRenderer](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L232) | Допуск ±Y в блоках у мобов 2D, радара и диорамы. Больший диапазон даёт больше кандидатов CPU и GPU. У полноэкранных 3D-моделей свой отбор. |
| [`entities.icons`](../../src/main/java/WayFarMap/Config.java#L1553)<br>`entityIcons` | **`true`** | Мобы → Значки<br>«Иконки мобов» | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L685) | Лица мобов вместо точек. CPU и GPU создают и рисуют значки, кеш может занимать память. |
| [`entities.iconLimit`](../../src/main/java/WayFarMap/Config.java#L1561)<br>`entityIconLimit` | **`128`**<br>4…256, шаг 4 | Мобы → Значки<br>«Лимит иконок»<br>↳ `icons` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L685) | Число ближайших значков мобов и отдельно предметов. Влияет на вывод GPU, сортировка CPU остаётся. |
| [`entities.frameWidth`](../../src/main/java/WayFarMap/Config.java#L1571)<br>`mobFrameWidth` | **`1`**<br>0…3 | Мобы → Значки<br>«Толщина обводки»<br>↳ `icons` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1231) | Обводка в экранных пикселях. При 0 контур отключён и его прозрачность скрыта. Меняется работа GPU. |
| [`entities.frameOpacity`](../../src/main/java/WayFarMap/Config.java#L1583)<br>`mobFrameOpacity` | **`100`**<br>10…100, шаг 5 | Мобы → Значки<br>«Непрозрачность обводки, %»<br>↳ `icons` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1232) | Непрозрачность обводки в процентах. Доступна при ширине больше нуля. Альфа-канал GPU. |
| [`entities.iconScale`](../../src/main/java/WayFarMap/Config.java#L1594)<br>`mobIconScale` | **`100`**<br>50…250, шаг 10 | Мобы → Значки<br>«Размер иконок, %»<br>↳ `icons` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L688) | Проценты размера значков мобов и базового размера предметов. Меняется площадь вывода GPU. |
| [`entities.facing`](../../src/main/java/WayFarMap/Config.java#L1604)<br>`mobFacing` | **`true`** | Мобы → Значки<br>«Куда смотрит моб»<br>↳ `icons` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L709) | Стрелка направления у значка. CPU вычисляет направление, GPU выводит стрелку. |
| [`entities.hostileNames`](../../src/main/java/WayFarMap/Config.java#L1614)<br>`hostileNames` | **`true`** | Мобы → Имена<br>«Имена враждебных» | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1154) | Имена враждебных мобов. CPU обрабатывает текст, GPU выводит. |
| [`entities.neutralNames`](../../src/main/java/WayFarMap/Config.java#L1621)<br>`neutralNames` | **`true`** | Мобы → Имена<br>«Имена нейтральных» | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1159) | Имена нейтральных мобов. Дополнительный текст CPU и GPU. |
| [`entities.ambientNames`](../../src/main/java/WayFarMap/Config.java#L1628)<br>`ambientNames` | **`true`** | Мобы → Имена<br>«Имена фоновых» | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1159) | Имена фоновых мобов. Дополнительный текст CPU и GPU. |
| [`entities.friendlyNames`](../../src/main/java/WayFarMap/Config.java#L1635)<br>`friendlyNames` | **`true`** | Мобы → Имена<br>«Имена дружелюбных» | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1157) | Имена дружелюбных мобов. Дополнительный текст CPU и GPU. |
| [`entities.petNames`](../../src/main/java/WayFarMap/Config.java#L1642)<br>`petNames` | **`true`** | Мобы → Имена<br>«Имена питомцев» | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L1151) | Имена питомцев. Дополнительный текст CPU и GPU. |

### Радар предметов

Проверяются сущности, известные клиенту. [ItemRadar](../../src/main/java/WayFarMap/client/ItemRadar.java#L108) обновляет выборку при смене мира, изменении фильтров либо через пять игровых тиков по запросу отрисовщика. Проверка [останавливается](../../src/main/java/WayFarMap/client/ItemRadar.java#L142) после 2048 кандидатов. У [плоской миникарты](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L647) своё разрешение `mobsItems` при включённом `ownMobs`. Для предметов на полной 3D-карте нужно [текущее измерение](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L1040).

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`entities.showItems`](../../src/main/java/WayFarMap/Config.java#L1652)<br>`showItems` | **`false`** | Мобы → Предметы на земле<br>«Радар предметов» или меню мобов карты | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L788)<br>[MapMenu](../../src/main/java/WayFarMap/client/gui/MapMenu.java#L343) | Радар. CPU выполняет отбор и сортировку, RAM хранит группы, GPU выводит значки. |
| [`entities.itemRange`](../../src/main/java/WayFarMap/Config.java#L1660)<br>`itemRange` | **`48`**<br>8…128, шаг 8 | Мобы → Предметы на земле<br>«Радиус, блоков»<br>↳ `showItems` | [ItemRadar](../../src/main/java/WayFarMap/client/ItemRadar.java#L108) | Горизонтальный радиус от игрока в блоках. Больше радиус — больше потенциальных объектов CPU, RAM и GPU. |
| [`entities.itemMinAge`](../../src/main/java/WayFarMap/Config.java#L1670)<br>`itemMinAge` | **`10`**<br>0…100, шаг 5 | Мобы → Предметы на земле<br>«Задержка, тиков»<br>↳ `showItems` | [ItemRadar](../../src/main/java/WayFarMap/client/ItemRadar.java#L109) | Минимальный возраст в тиках. При повышении меньше новых объектов попадает в выборку CPU. |
| [`entities.itemGroup`](../../src/main/java/WayFarMap/Config.java#L1680)<br>`itemGroup` | **`true`** | Мобы → Предметы на земле<br>«Объединять кучки»<br>↳ `showItems` | [ItemRadar](../../src/main/java/WayFarMap/client/ItemRadar.java#L111) | Близкие предметы одного типа группируются. CPU ищет совпадения, RAM и GPU могут обрабатывать меньше групп. |
| [`entities.itemDespawnBlink`](../../src/main/java/WayFarMap/Config.java#L1687)<br>`itemDespawnBlink` | **`true`** | Мобы → Предметы на земле<br>«Мигать перед исчезновением»<br>↳ `showItems` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L867) | Мигание при остатке менее 1000 тиков по клиентской оценке. CPU меняет альфа-канал в кадре. |
| [`entities.itemXpOrbs`](../../src/main/java/WayFarMap/Config.java#L1694)<br>`itemXpOrbs` | **`true`** | Мобы → Предметы на земле<br>«Сферы опыта»<br>↳ `showItems` | [ItemRadar](../../src/main/java/WayFarMap/client/ItemRadar.java#L113) | Сферы опыта. CPU учитывает дополнительные сущности, GPU выводит зелёные точки. |
| [`entities.itemIconScale`](../../src/main/java/WayFarMap/Config.java#L1695)<br>`itemIconScale` | **`100`**<br>50…250, шаг 10 | Мобы → Предметы на земле<br>«Размер иконок, %»<br>↳ `showItems` | [MapDrawer](../../src/main/java/WayFarMap/client/MapDrawer.java#L805) | Процент от базового размера с учётом `iconScale`. Меняется площадь вывода GPU. |
| [`entities.itemHideJunk`](../../src/main/java/WayFarMap/Config.java#L1705)<br>`itemHideJunk` | **`true`** | Мобы → Предметы на земле<br>«Скрывать мусор»<br>↳ `showItems` | [ItemRadar](../../src/main/java/WayFarMap/client/ItemRadar.java#L115) | Применяет `itemJunk`. CPU проверяет имена по множеству, GPU выводит меньше объектов при совпадениях. |
| [`entities.itemJunk`](../../src/main/java/WayFarMap/Config.java#L1712)<br>`itemJunk` | **16 имён**<br>список ниже | Только `client.cfg` | [ItemRadar](../../src/main/java/WayFarMap/client/ItemRadar.java#L210) | Строка имён. Правка файла требует перезапуска клиента. Список разбирается в множество RAM при запросе фильтра. |

По умолчанию `entities.itemJunk` содержит [следующие 16 имён](../../src/main/java/WayFarMap/Config.java#L357). [Разбор](../../src/main/java/WayFarMap/client/ItemRadar.java#L209) принимает `modid:name` для всех вариантов и `modid:name:meta` для одного варианта. Разделители — запятая, пробелы или точка с запятой. Регистр игнорируется.

```text
minecraft:cobblestone, minecraft:stone, minecraft:dirt, minecraft:gravel, minecraft:sand, minecraft:netherrack, minecraft:end_stone, minecraft:flint, minecraft:rotten_flesh, minecraft:bone, minecraft:string, minecraft:arrow, minecraft:spider_eye, minecraft:sapling, gregtech:gt.blockgranites, gregtech:gt.blockstones
```

<a id="cfg-wp"></a>

## Вейпоинты

Файл `client.cfg`. Внешний вид меняется при следующем выводе. Настройки хранения и видимости входящих меток проверяются при указанных событиях. [Клавиша H](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L1927) управляет видимостью на карте мира отдельно от этих настроек. При скрытом интерфейсе Minecraft [мировые метки пропускаются](../../src/main/java/WayFarMap/client/waypoint/WaypointRenderer.java#L488).

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`waypoints.showInWorld`](../../src/main/java/WayFarMap/Config.java#L1727)<br>`waypointsInWorld` | **`true`** | Вейпоинты → Где показывать<br>«В мире» | [WaypointRenderer](../../src/main/java/WayFarMap/client/waypoint/WaypointRenderer.java#L492) | Разрешает обычные метки и их лучи в мире. CPU и GPU зависят от числа видимых. У отслеживаемых объектов собственная ветка. |
| [`waypoints.maxDistance`](../../src/main/java/WayFarMap/Config.java#L1735)<br>`waypointMaxDistance` | **`0`**<br>0…10000, шаг 100 | Вейпоинты → Где показывать<br>«Дальность»<br>↳ `showInWorld` | [WaypointRenderer](../../src/main/java/WayFarMap/client/waypoint/WaypointRenderer.java#L554) | Максимум в блоках для обычных мировых меток и лучей. 0 без предела. Сокращение дальности уменьшает вывод GPU. |
| [`waypoints.fadeNear`](../../src/main/java/WayFarMap/Config.java#L1746)<br>`waypointFadeNear` | **`true`** | Вейпоинты → Где показывать<br>«Исчезать вблизи»<br>↳ `showInWorld` | [WaypointRenderer](../../src/main/java/WayFarMap/client/waypoint/WaypointRenderer.java#L694) | Затухание обычных меток и лучей при приближении. CPU считает расстояние и прозрачность. |
| [`waypoints.fadeStart`](../../src/main/java/WayFarMap/Config.java#L1754)<br>`waypointFadeStart` | **`12`**<br>2…64 | Вейпоинты → Где показывать<br>«Начинать исчезать с, блоков»<br>↳ `fadeNear` | [WaypointRenderer](../../src/main/java/WayFarMap/client/waypoint/WaypointRenderer.java#L702) | Начало затухания в блоках. CPU использует `max(fadeStart, fadeEnd + 1)`. В файле остаётся исходное число. |
| [`waypoints.fadeEnd`](../../src/main/java/WayFarMap/Config.java#L1764)<br>`waypointFadeEnd` | **`3`**<br>0…32 | Вейпоинты → Где показывать<br>«Полностью исчезает на, блоков»<br>↳ `fadeNear` | [WaypointRenderer](../../src/main/java/WayFarMap/client/waypoint/WaypointRenderer.java#L701) | Конец затухания в блоках. Ближе порога GPU пропускает вывод, CPU учитывает его и для начала. |
| [`waypoints.showOnMinimap`](../../src/main/java/WayFarMap/Config.java#L1775)<br>`waypointsOnMinimap` | **`true`** | Вейпоинты → Где показывать<br>«На миникарте» | [DioramaRenderer](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L183)<br>[MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L317) | Метки на миникарте и диораме. CPU проецирует, GPU рисует. |
| [`waypoints.minimapSize`](../../src/main/java/WayFarMap/Config.java#L1783)<br>`minimapWaypointSize` | **`8`**<br>4…12, шаг 2 | Вейпоинты → Где показывать<br>«Размер меток на миникарте»<br>↳ `showOnMinimap` | [DioramaRenderer](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L352)<br>[MinimapRenderer](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L796) | Размер меток HUD в пикселях. Меняется площадь вывода GPU. |
| [`waypoints.scale`](../../src/main/java/WayFarMap/Config.java#L1795)<br>`waypointScale` | **`1.0`**<br>0.25…3.0, шаг 0.05 | Вейпоинты → Размер в мире<br>«Размер в мире»<br>↳ `showInWorld` | [WaypointRenderer](../../src/main/java/WayFarMap/client/waypoint/WaypointRenderer.java#L774) | Множитель размера в мире. GPU изменяет площадь значков и подписей. |
| [`waypoints.minScale`](../../src/main/java/WayFarMap/Config.java#L1805)<br>`waypointMinScale` | **`0.35`**<br>0.05…1.0, шаг 0.05 | Вейпоинты → Размер в мире<br>«Минимальный размер»<br>↳ `showInWorld` | [WaypointRenderer](../../src/main/java/WayFarMap/client/waypoint/WaypointRenderer.java#L773) | Нижняя доля размера вдали. Больше доля — крупнее дальние метки на GPU. |
| [`waypoints.labelMaxWidth`](../../src/main/java/WayFarMap/Config.java#L1817)<br>`waypointLabelMaxWidth` | **`100`**<br>30…300, шаг 10 | Вейпоинты → Имена<br>«Ширина названия» | [WaypointRenderer](../../src/main/java/WayFarMap/client/waypoint/WaypointRenderer.java#L388) | Ширина имени в пикселях на картах и в мире. CPU обрезает с многоточием, GPU выводит текст. |
| [`waypoints.mapLabels`](../../src/main/java/WayFarMap/Config.java#L1827)<br>`waypointMapLabels` | **`0`**<br>0…1<br>всегда, при наведении | Вейпоинты → Имена<br>«Названия на карте» | [GuiWorldMap](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L1540) | Имена на карте мира постоянно или при наведении мыши. В режиме наведения GPU выводит меньше текста. |
| [`waypoints.distanceInline`](../../src/main/java/WayFarMap/Config.java#L1836)<br>`waypointDistanceInline` | **`false`** | Вейпоинты → Имена<br>«Расстояние рядом с названием»<br>↳ `showInWorld` | [WaypointRenderer](../../src/main/java/WayFarMap/client/waypoint/WaypointRenderer.java#L805) | Расстояние рядом с непустым названием. Меняется компоновка текста на CPU и GPU. |
| [`waypoints.worldLabels`](../../src/main/java/WayFarMap/Config.java#L1843)<br>`waypointWorldLabels` | **`0`**<br>0…1<br>всегда, при наведении взгляда | Вейпоинты → Имена<br>«Названия в мире»<br>↳ `showInWorld` | [WaypointRenderer](../../src/main/java/WayFarMap/client/waypoint/WaypointRenderer.java#L678) | Подпись в мире видна постоянно или по взгляду. Вариант по взгляду добавляет угловой тест CPU и состояния плавности в RAM. |
| [`waypoints.lookZone`](../../src/main/java/WayFarMap/Config.java#L1854)<br>`waypointLookZone` | **`4`**<br>0…20 | Вейпоинты → Имена<br>«Зона наведения, градусов»<br>↳ `showInWorld` | [WaypointRenderer](../../src/main/java/WayFarMap/client/waypoint/WaypointRenderer.java#L884) | Допуск в градусах при режиме 1. CPU прибавляет угол к углу значка с минимумом 0.012 радиана. Даже при 0 остаётся зона наведения. |

### Смерть, отслеживание и обмен

У [входящих меток](../../src/main/java/WayFarMap/client/waypoint/WaypointManager.java#L449) собственное правило группы важнее глобального. У [отслеживаемых жил](../../src/main/java/WayFarMap/client/integration/ProspectingLayer.java#L842), [узлов](../../src/main/java/WayFarMap/client/integration/ThaumcraftNodes.java#L386) и [сбоев питания](../../src/main/java/WayFarMap/client/integration/PowerfailLayer.java#L475) проверка луча отделена от `showInWorld`.

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`waypoints.deathPoints`](../../src/main/java/WayFarMap/Config.java#L1867)<br>`deathWaypoints` | **`true`** | Вейпоинты → При смерти<br>«Метка смерти» | [DeathMarker](../../src/main/java/WayFarMap/client/waypoint/DeathMarker.java#L97) | При смерти создаёт одну метку на событие при загруженных данных. Нужны RAM и запись на диск. |
| [`waypoints.deathPointsKeep`](../../src/main/java/WayFarMap/Config.java#L1869)<br>`deathWaypointsKeep` | **`20`**<br>1…100 | Вейпоинты → При смерти<br>«Хранить»<br>↳ `deathPoints` | [DeathMarker](../../src/main/java/WayFarMap/client/waypoint/DeathMarker.java#L114) | При добавлении новой метки смерти старые удаляются сверх лимита. Больше лимит — больше меток в RAM и на диске. |
| [`waypoints.deathPointsGrave`](../../src/main/java/WayFarMap/Config.java#L1879)<br>`deathWaypointsGrave` | **`true`** | Вейпоинты → При смерти<br>«Удалять вместе с могилой»<br>↳ `deathPoints` | [DeathMarker](../../src/main/java/WayFarMap/client/waypoint/DeathMarker.java#L53) | При исчезновении своей могилы OpenBlocks CPU ищет ближайшую собственную метку в пределах 16 блоков по X и Z. Флаг создания в этом обработчике отдельно не проверяется. |
| [`waypoints.trackedStyle`](../../src/main/java/WayFarMap/Config.java#L1890)<br>`trackedStyle` | **`0`**<br>0…1<br>метка, метка и луч | Слои модов → Отслеживаемые жилы и узлы<br>«Вид в мире» | [WaypointRenderer](../../src/main/java/WayFarMap/client/waypoint/WaypointRenderer.java#L525) | Оформление отслеживаемых объектов при выводе в мире. Луч добавляет геометрию и смешивание на GPU. |
| [`waypoints.teamShown`](../../src/main/java/WayFarMap/Config.java#L1902)<br>`teamWaypointsShown` | **`true`** | Вейпоинты → Команда<br>«Показывать метки тиммейтов» | [WaypointManager](../../src/main/java/WayFarMap/client/waypoint/WaypointManager.java#L451) | Начальная видимость новых командных меток. Уже знакомые сохраняют свой выбор. CPU и GPU зависят от числа отображаемых. |

<a id="cfg-command"></a>

## Загрузка области и команда /wf chunkload

В `server.cfg` находятся первые два числа, в `client.cfg` — оставшиеся три ключа. Локальное меню клиента меняет только локальные значения. Удалённый сервер использует свой файл. Изменение бюджета на встроенном сервере может быть замечено при следующем тике. Отдельной синхронизации статических полей между потоками нет. [Сервер](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L789) делит срок между заданиями. Для выбора области на карте он дополнительно [проверяет права](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L802).

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`commands.chunkloadServerMs`](../../src/main/java/WayFarMap/Config.java#L1965)<br>`chunkloadServerMs` | **`20`**<br>5…200, шаг 5 | Команды → /wf chunkload<br>«Время сервера за тик, мс» (встроенный сервер) | [ChunkLoadServer](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L789) | Сервер, мс за тик, загрузка и генерация. Более высокий бюджет занимает больше CPU и может задержать остальные задачи сервера. |
| [`commands.chunkloadBatch`](../../src/main/java/WayFarMap/Config.java#L1976)<br>`chunkloadBatch` | **`8`**<br>4…32, шаг 4 | Команды → /wf chunkload<br>«Размер партии, чанков» (встроенный сервер) | [ChunkLoadServer](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L501) | Сторона новой партии в чанках. Используется при старте задания, включая выбор на карте. Большая партия увеличивает пиковые RAM и сеть. |
| [`commands.chunkloadClientMs`](../../src/main/java/WayFarMap/Config.java#L1988)<br>`chunkloadClientMs` | **`6`**<br>2…50 | Команды → /wf chunkload<br>«Время клиента за тик, мс» | [ChunkLoadClient](../../src/main/java/WayFarMap/client/map/ChunkLoadClient.java#L214) | Клиент, мс за тик для работы с партией. CPU на сканирование и пещеры. У 3D отдельная проверка времени, общий срок может быть превышен. |
| [`commands.chunkload3d`](../../src/main/java/WayFarMap/Config.java#L1998)<br>`chunkload3d` | **`false`** | Загрузка области → 3D | [AreaLoadPanel](../../src/main/java/WayFarMap/client/gui/AreaLoadPanel.java#L143)<br>[ChunkLoadView](../../src/main/java/WayFarMap/client/map/ChunkLoadView.java#L139) | При выборе или очистке области включает данные 3D даже с `record3d=false`. Влияет на CPU, RAM и диск. Перед очисткой проверьте этот флаг. |
| [`commands.chunkloadHints`](../../src/main/java/WayFarMap/Config.java#L2006)<br>`chunkloadHints` | **`true`** | Загрузка области → стрелка панели | [AreaLoadPanel](../../src/main/java/WayFarMap/client/gui/AreaLoadPanel.java#L87) | Показывает помощь по кнопкам мыши на панели со следующего кадра. Меняется вывод текста CPU и GPU. |

**При ручной настройке размера партии придерживайтесь шага 4.** В [границах партии](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L147) ширина до обрезки равна `2 × floor(batch / 2)`, соседняя партия начинается со сдвигом `batch`. Нечётное значение из файла может оставить зазор в один чанк. Например, при 5 полная ширина равна 4. Это вывод по формуле, нуждающийся в проверке на границах. При 8 обычное ядро 8 × 8 с ободком в один чанк занимает до 10 × 10 позиций.

У [партий с 3D](../../src/main/java/WayFarMap/client/map/ChunkLoadClient.java#L270) срок для захвата вычисляется от текущего момента как `max(2, isoCaptureMs)` миллисекунд. [Вызов captureForLoad](../../src/main/java/WayFarMap/client/map/iso/IsoMap.java#L830) работает независимо от обычного флага записи. Проверяйте одновременно бюджет клиента, время копирования и отставание потока записи.

<a id="cfg-server"></a>

## Общая карта сервера

Оба ключа относятся к `server.cfg`. Они скрыты из меню. После правки перезапустите сервер, в одиночной игре — клиент. [ServerServices](../../src/main/java/WayFarMap/share/ServerServices.java#L23) включает обработку командных карт по [наличию ServerUtilities](../../src/main/java/WayFarMap/share/TeamMapServer.java#L76). При общем доступе участник может быть без команды, но сам мод ServerUtilities остаётся условием работы службы. Клиенту для обмена данными карты нужен `map.shareWithTeam`.

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`server.shareMapWithEveryone`](../../src/main/java/WayFarMap/Config.java#L1944)<br>`shareMapWithEveryone` | **`false`** | Только `server.cfg` | [TeamMapServer](../../src/main/java/WayFarMap/share/TeamMapServer.java#L410) | Заменяет выбор команды общей группой `everyone` для карт. Метки сохраняют командные границы. CPU, сеть и диск зависят от числа участников. |
| [`server.mergeTeamMapsIntoShared`](../../src/main/java/WayFarMap/Config.java#L1953)<br>`mergeTeamMapsIntoShared` | **`true`** | Только `server.cfg` | [TeamMapServer](../../src/main/java/WayFarMap/share/TeamMapServer.java#L668)<br>[TeamMerge](../../src/main/java/WayFarMap/share/TeamMerge.java#L27) | При первом открытии хранилища `everyone` планирует слияние старых карт. Нужны чтение, RAM на регионы и место для копий. Работает вместе с общим доступом. |

До включения оцените, какие ранее изученные области станут доступны всем игрокам. [TeamMerge](../../src/main/java/WayFarMap/share/TeamMerge.java#L27) сохраняет исходные карты, отмечает завершённые команды в `merged-teams.txt` и предпочитает [более свежую запись чанка](../../src/main/java/WayFarMap/share/TeamMerge.java#L89). Отключение флага не удаляет уже созданные копии.

<a id="cfg-logs"></a>

## Диагностические журналы

Файл `client.cfg`. Журналы создаются в `wayfarmap/logs/`. При открытии нового файла каждая серия пытается оставить восемь файлов, включая новый. Предел относится к количеству, поэтому проверяйте свободное место перед длительным сбором. Выключение флага останавливает обычный сбор новых событий. Запись ранее накопленной очереди может завершиться позже.

| Ключ и поле | По умолчанию и пределы | Где изменить | Потребитель | Что меняет и на что влияет |
|---|---|---|---|---|
| [`logs.log3d`](../../src/main/java/WayFarMap/Config.java#L1914)<br>`log3d` | **`false`** | Логи → Логи карт<br>«Лог 3D-карты» | [IsoLog](../../src/main/java/WayFarMap/client/map/iso/IsoLog.java#L148) | `3d-*.log`, путь чанков до хранения. Для первого открытия включите до входа в мир. CPU на сообщения, RAM на очередь, запись на диск. |
| [`logs.logView3d`](../../src/main/java/WayFarMap/Config.java#L1922)<br>`logView3d` | **`false`** | Логи → Логи карт<br>«Лог просмотра 3D-карты» | [ViewLog](../../src/main/java/WayFarMap/client/map/iso/ViewLog.java#L57) | `view3d-*.log`, виды, ошибки и кадры. Начинает по первому событию после включения. CPU, очередь RAM, диск и диагностические проверки OpenGL. |
| [`logs.log2d`](../../src/main/java/WayFarMap/Config.java#L1932)<br>`log2d` | **`false`** | Логи → Логи карт<br>«Лог 2D-карты» | [FlatLog](../../src/main/java/WayFarMap/client/map/FlatLog.java#L137) | `2d-*.log`, чтение, сканирование, сохранение и отрисовка. Включите до входа в мир. CPU на сбор, RAM на очередь, диск. |

Точки открытия — [MapManager](../../src/main/java/WayFarMap/client/map/MapManager.java#L1184), [IsoMap](../../src/main/java/WayFarMap/client/map/iso/IsoMap.java#L190), [ViewLog](../../src/main/java/WayFarMap/client/map/iso/ViewLog.java#L57). Первые два журнала проверяют и флаг, и наличие уже открытого файла. Если включить их посреди игры без созданного файла, перезайдите в мир. Для сопоставимых замеров фиксируйте, какие журналы работали.

<a id="cfg-jvm"></a>

## Системные свойства JVM

Эти 11 свойств не входят в 196 ключей Forge. Их задают как параметры запуска JVM игры, например `-Dwayfarmap.pipelineLog=true`. Для смены режима перезапустите соответствующий процесс. Флаги Java включаются строкой `true` без учёта регистра. Значение `on` у этих флагов не работает. [Скрипт Gradle](../../build.gradle.kts#L20) явно передаёт в задачи `runClient*` и `runServer*` только два переключателя разработки. Для остальных проверьте параметры самой игровой JVM.

| Свойство | По умолчанию и ввод | Читатель и действие |
|---|---|---|
| `wayfarmap.workers` | `0`, целое. Для принудительного числа требуется положительное | [FreePipeline](../../src/main/java/WayFarMap/client/map/iso/FreePipeline.java#L388) при запуске построения. Приоритет над `isoWorkers`. Для свойства нет верхней границы 32 из меню, чрезмерное значение опасно для CPU и RAM |
| `wayfarmap.pipelineLog` | `false`, флаг | [FreePipeline](../../src/main/java/WayFarMap/client/map/iso/FreePipeline.java#L899) выводит статистику загрузчика примерно раз в пять секунд в общий лог. CPU и диск |
| `wayfarmap.pipelineBench` | Не задано. Список положительных целых через запятую, например `1,2,4` | [FreeViewDiagnostics](../../src/main/java/WayFarMap/client/map/iso/FreeViewDiagnostics.java#L510) заново создаёт конвейер и сравнивает построение неподвижного вида. Повторные затраты CPU, RAM, GPU. Прямой `parseInt` без проверки допустимой нагрузки |
| `wayfarmap.pipelineThroughput` | Не задано. Список чисел потоков, например `1,2,4` | [FreeViewDiagnostics](../../src/main/java/WayFarMap/client/map/iso/FreeViewDiagnostics.java#L585) через 20 секунд запускает отдельные построения по записанным регионам возле игрока. CPU, RAM и чтение диска могут влиять на одновременный тест карты |
| `wayfarmap.bench3d` | `false`, флаг | [IsoBench](../../src/main/java/WayFarMap/client/gui/IsoBench.java#L31) разрешает [F9 на 3D-карте](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L1946). Прогон камеры и вывод в `wayfarmap-bench`. CPU, GPU, диск |
| `wayfarmap.debugModels` | `false`, флаг | [BlockModels](../../src/main/java/WayFarMap/client/map/iso/BlockModels.java#L30) и [ModelCache](../../src/main/java/WayFarMap/client/map/iso/ModelCache.java#L633) добавляют диагностику моделей. CPU и журнал |
| `wayfarmap.noModels` | `false`, флаг | [ModelCache](../../src/main/java/WayFarMap/client/map/iso/ModelCache.java#L347) пропускает создание моделей при обработке чанка. Меняет работу CPU и состав новых данных. Не очищает прежние записи |
| `wayfarmap.noShaders` | `false`, флаг | [FreeShaders](../../src/main/java/WayFarMap/client/map/iso/FreeShaders.java#L158) при подготовке отключает шейдерный путь. Меняется вывод GPU, в том числе закрытие среза |
| `wayfarmap.cullBacks` | `false`, флаг | [FreeView](../../src/main/java/WayFarMap/client/map/iso/FreeView.java#L504) включает отсечение обратных граней ближней непрозрачной геометрии. Возможны пропуски у односторонних моделей. Меняется работа GPU |
| `wayfarmap.3dMapTest` | Не задано, выключено. `true` или `file` | [Development](../../src/main/java/WayFarMap/Development.java#L13), [EarlyMixins](../../src/main/java/WayFarMap/mixinplugin/EarlyMixins.java#L97) и [BlockTestMode](../../src/dev/java/WayFarMap/share/BlockTestMode.java#L19) включают тестовый путь при доступных классах `dev`. Режим `file` допускает подключение раннего миксина ещё до чтения файла. CPU, RAM, GPU и диск теста |
| `wayfarmap.devStress` | `false`, флаг | [DevStress](../../src/main/java/WayFarMap/share/DevStress.java#L8) и [StressTools](../../src/dev/java/WayFarMap/share/StressTools.java#L32) требуют `dev`. Тестовая операторская команда `/wfstress` меняет мир и создаёт нагрузку CPU, RAM и диска. Проводить на отдельном тестовом мире |

<a id="cfg-dev"></a>

## Отдельный профиль разработчика

Для запуска из исходников предусмотрена команда `./gradlew runClient -Dwayfarmap.3dMapTest=true`. При значении `file` [BlockTestMode](../../src/dev/java/WayFarMap/share/BlockTestMode.java#L19) читает при старте `wayfarmap/Test/ToggleTest.properties`. У файла один ключ `test`, по умолчанию `false`. Только `test=true` после обрезки пробелов и без учёта регистра активирует этот путь. При отсутствии файла тест остаётся выключенным. При прямом `-Dwayfarmap.3dMapTest=true` файл не требуется.

**Результаты предыдущего прогона могут быть удалены.** Если [AllBlocksTest](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L1283) находит `DONE`, перед следующим прогоном он очищает содержимое `wayfarmap/Test/`, кроме двух файлов настроек. Заранее вынесите нужные результаты из каталога теста.

Профиль `wayfarmap/Test/TestSettings.properties` хранит 12 значений в UTF-8. [Загрузка](../../src/dev/java/WayFarMap/client/TestSettings.java#L192) и [сохранение](../../src/dev/java/WayFarMap/client/TestSettings.java#L244) отдельны от `Config.save`. Выбор сохраняют на экране [GuiTestSettings](../../src/dev/java/WayFarMap/client/GuiTestSettings.java#L297) и на странице [GuiTestOptions](../../src/dev/java/WayFarMap/client/GuiTestOptions.java#L88) перед новым прогоном. Ручную правку удобнее делать до запуска. Списки разделяются запятыми, пропуски удаляются, повторы объединяются. Пустые списки и пустой фильтр означают отсутствие сетки блоков. Результаты всех четырёх способов выбора объединяются. Без блоков, природы и выбранных мультиблоков [запуск пуст](../../src/dev/java/WayFarMap/client/TestSettings.java#L133).

| Ключ | Исходное значение и формат | Управление, чтение и нагрузка |
|---|---|---|
| `mods` | Пусто, список идентификаторов модов. `~fluids` выбирает жидкости | Список модов, [TestSettings](../../src/dev/java/WayFarMap/client/TestSettings.java#L145). Чем больше выбранных блоков, тем больше объектов, снимков и работы CPU, RAM, GPU и диска |
| `blocks` | Пусто, список `mod:name` или `fluid:name` | Список блоков, [TestSettings](../../src/dev/java/WayFarMap/client/TestSettings.java#L139). Все варианты выбранного блока попадают в сетку |
| `kinds` | Пусто, список `mod:name@meta` | Список вариантов, [TestSettings](../../src/dev/java/WayFarMap/client/TestSettings.java#L149). Ограничивает выбор отдельными разновидностями, если нет широкого выбора выше |
| `regex` | Пусто. Регулярное выражение Java, резервный старый ключ `only` | Файл, [TestSettings](../../src/dev/java/WayFarMap/client/TestSettings.java#L179). Поиск без учёта регистра по метке или отображаемому имени, CPU на проверку. Ошибка отключает фильтр. Сохранение из GUI очищает выражение |
| `nature` | `false`, включают `true` или `on` | Опции, [AllBlocksTest](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L94). Природный участок дополнительно загружает CPU, RAM, GPU и диск |
| `multiblocks` | `OFF`, `CHOSEN`, `ALL` или `MODS`. `true` и `on` дают `CHOSEN`. Ошибка даёт `OFF` | Опции, [TestSettings](../../src/dev/java/WayFarMap/client/TestSettings.java#L114). Строит и фотографирует целые установки. `CHOSEN` без выбора блоков допускает все контроллеры. Возможна значительная нагрузка CPU, RAM, GPU и диска |
| `multiMods` | Пусто, список модов | Окно [GuiMultiMods](../../src/dev/java/WayFarMap/client/GuiMultiMods.java#L20) и [TestSettings](../../src/dev/java/WayFarMap/client/TestSettings.java#L109). Только для `MODS`. Пустой список отключает этот вид построения |
| `multiRegex` | Пусто, выражение Java | Только файл, [TestSettings](../../src/dev/java/WayFarMap/client/TestSettings.java#L223). Дополнительный фильтр имени или идентификатора контроллера во всех режимах, CPU на поиск. Некорректное выражение снимает ограничение |
| `game` | `true`. Выключает только `false` | Опции, [AllBlocksTest](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L1589). Добавляет для сравнения виды самой игры. GPU, чтение изображения, RAM и диск |
| `time` | `BOTH`. Допускаются также `DAY` и `NIGHT`. При ошибке `BOTH` | Опции, [AllBlocksTest](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L970). Дневные снимки, ночные либо дневные с дополнительными ночными. Число кадров влияет на GPU и диск |
| `bench` | `false`, включают `true` или `on` | Опции, [AllBlocksTest](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L1929). После снимков сетки выполняется тест камеры. Без сетки пропускается. CPU и GPU. Ручной флаг F9 не требуется |
| `auto` | `false`, включают `true` или `on`. Резервный старый ключ `quit` | Опции, [AllBlocksTest](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L622). Автозапуск непустого сценария и завершение клиента после прогона. Дополнительного рендера сам переключатель не создаёт |

[На время прогона](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L1298) включаются `record3d`, `isoWholeChunks`, `logView3d` и `isometric`, выбирается `displayMode=0`, выключается `isoPlayerModel`. Захвату выделяется не менее [40 мс](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L291), что выше максимума ползунка 20. [Перехват сохранения](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L766) временно возвращает семь пользовательских значений. [Завершение](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L805) восстанавливает их и снимает обработчик. При проверке сравните оба файла до и после теста, особенно если прогон прерывался.

[К списку файлов](#cfg-files) · [Оглавление](../README.md)

## Карточка модуля

<a id="mod-settings"></a>

### Настройки мода

**1. Структура**

`Config` объединяет значения параметров, описание вкладок, список `OPTIONS`, типы `Option` и операции переключения режимов. Числовые, логические, строковые значения, цвета и положение элементов имеют собственные правила чтения и записи.

**2. Реализация**

`synchronizeConfiguration` создаёт в `config/Wayfarmap` файлы `client.cfg` и `server.cfg` в зависимости от стороны. Серверные параметры определяются по категории и отдельным ключам загрузки чанков. При переходе со старого файла `migrate` преобразует индекс увеличения и положение в углу в новые значения. `getOptions` отдаёт описания [экрану настроек](Interface.md#settings-screens). Вызов `save` проходит через `savingAs`, если тест временно подменил пользовательские настройки.

**3. Архитектура**

Это статический реестр с типизированными объектами параметров. Доступ для рендера быстрый. Методами вроде `displayMode` и `lightMode` выбираются общие или собственные значения миникарты. `ownMinimapLayers` копирует значения до независимого изменения слоёв.

**4. Рефлексия**

Прямой рефлексии нет. Параметры связываются с полями явно через переданные функции чтения и присваивания. Файлы обрабатывает Forge `Configuration`.

**5. Оценка реализации — 3 из 5**

Один набор описаний обслуживает меню и сохранение. У класса несколько причин измениться одновременно, от схемы файла до поведения горячих клавиш. `write` проходит по всему реестру и вызывает сохранение каждой доступной конфигурации даже при изменении одной настройки.

**6. Возможные улучшения**

Разделить реестры клиента и сервера при сохранении прежних ключей. Изолировать миграции по версиям формата. Для теста загрузить старые `zoom` и `corner`, сохранить дважды, проверить стабильность результата и неизменность параметров сервера при перемещении миникарты.

**7. Статистика**

| Набор | Файлов | Всего строк | Код | Только комментарии | Пустые |
|---|---:|---:|---:|---:|---:|
| `main` | 1 | 3 051 | 2 618 | 248 | 185 |

**main** · [Config.java](../../src/main/java/WayFarMap/Config.java) (2 618)

*Отдельных файлов тестов за этим модулем не закреплено.*

<a id="audit-mod-settings"></a>

**Технический аудит модуля «Настройки мода»**

| Показатель | Результат |
| --- | --- |
| 8. Сложность | Методов и конструкторов — 134, p90 по CC — 3, максимум **19** у [Config.synchronizeConfiguration](../../src/main/java/WayFarMap/Config.java#L2077). Наибольшая сумма по классу — **224** у [Config](../../src/main/java/WayFarMap/Config.java#L26). |
| 9. Граф зависимостей | Исходящих связей — 1, входящих — 25. [Список зависимостей по названиям](../Architecture/Dependencies.md#links-mod-settings). |
| 10. Циклы | Кратчайший пример [Настройки мода](#mod-settings) → [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) → [Настройки мода](#mod-settings). Взаимных пар с участием модуля — 1. |
| 11. Дублирование | Совпадений от 100 токенов и 10 строк по принятой методике нет. |
| 12. Глобальное состояние | Изменяемых полей `static` — 190, из них `volatile` — 0. Контейнеров `static final` — 7, ссылок `INSTANCE` — 0. |
| 13. Потокобезопасность | Загрузка и `save` выполняются в вызвавшем потоке. У статических полей и временного обработчика `savingAs` нет общей блокировки. Одновременное изменение нескольких параметров нельзя считать атомарным. |
| 14. Удержание RAM и VRAM | Статический список `OPTIONS` и конфигурации Forge живут вместе с классом. Для вкладки `getOptions` создаёт временный список ссылок. Проверить, что после завершения теста `savingAs` не удерживает его состояние. |
| 15. Покрытие JaCoCo | Файлы 0/1. Вне стенда JUnit, покрытие неизвестно. |
| 16. Замер на стенде | Замера в JUnit нет. |
| CPU в игре | `write` обходит 195 описаний, включая 13 кнопок, и на клиенте вызывает два сохранения. При серии изменений измерять время записи файлов отдельно от обхода списка. |
| RAM в игре | 195 объектов `Option` при штатной инициализации и до двух постоянных объектов `Configuration`. Объём текстов зависит от значений в файлах и набора тем. |
| GPU в игре | Прямых вызовов OpenGL нет. Масштаб, режим карты и качество влияют на расходы отрисовщиков. |
| 17. Трудоёмкость | **2–4 чел.-дн.** Очередь III. Пропускать запись файлов с неизменившимися значениями. После смены масштаба миникарты должен записаться только `client.cfg`, а повторное сохранение без изменений должно обойтись без записи. Проверить и путь через `savingAs`. |

Проверенные участки — [Config L69](../../src/main/java/WayFarMap/Config.java#L69) · [Config L831](../../src/main/java/WayFarMap/Config.java#L831) · [Config L2157](../../src/main/java/WayFarMap/Config.java#L2157) · [Config L2172](../../src/main/java/WayFarMap/Config.java#L2172).

[Методика измерений](../Analysis/CodeQuality.md#audit-method) · [Сводка](../README.md#audit) · [План изменений](../Roadmap/Refactoring.md#roadmap)

[К разделу «Ядро и данные мира»](../README.md#core-and-worlds) · [К списку модулей](../README.md#index)

---

[К оглавлению](../README.md) · [Все модули](../README.md#index) · [Связи](../Architecture/Dependencies.md#graph) · [Проверки](../Testing/TestMatrix.md)
