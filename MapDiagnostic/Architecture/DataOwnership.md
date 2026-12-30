# Владение данными

[Оглавление](../README.md) · [Все модули](../README.md#index)

## Полный срок жизни одного изменения

| Объект | Кто пишет и кто читает | Когда можно отпустить | Признак ошибки |
|---|---|---|---|
| Изменение в `MapRegion` | Клиентский сканер меняет поля, LOD, экспорт и синхронизация читают представления | После замены снимка и окончания чтения прежней версии | Свет основного и уменьшенного тайла различается после пересчёта |
| `ChunkBlocks` | C1 снимает блоки, C2 сохраняет и выдаёт C5 | Из очереди записи после подтверждения нужного мира, из кэша после завершения потребителей | Подтверждение одной версии очищает флаг другой |
| Модель и сгенерированная сетка | C3 получает данные в графическом контексте, C5 строит геометрию, C6 возвращает её C7 | Старая версия пакета ресурсов больше не участвует в планах, пользовательский код снял последнюю ссылку | При тех же UV предыдущая альфа остаётся после reload |
| Буферы и текстуры | Поток GL создаёт, использует и удаляет имена. Java-обёртка может жить меньше объекта драйвера | При смене размера или окончании срока владения после последнего использования | Число созданий минус удалений растёт в одинаковых циклах |
| Личная метка и импорт | D5 принимает изменение B7, A3 сохраняет, D6 читает | Прежний снимок можно снять после подтверждения новой версии. Маркер импорта зависит от этого же результата | После повторного входа маркер есть, точки нет |
| Снимок для PNG и архива | Клиент снимает пиксели, кодировщик читает массив, автор отчёта принимает готовый файл | Буфер можно возвращать в пул после окончания чтения. Успех задания наступает после проверки файлов | Очередь пуста, последний PNG ещё создаётся |
| Служба карты команды | Сервер владеет доступом, клиент показывает копию отдельной версии | При смене команды, отключении или получении целого нового снимка | Смешаны записи двух команд или неполный снимок заменил полный |

Ниже соединены действующий владелец и требование к освобождению. Формулировки «удалять», «привязывать» и «проверять» обозначают критерии для изменения. Текущие реализации и расхождения описаны в пунктах 13 и 14 соответствующей карточки. Объём затрат см. в [оценках](../Analysis/Algorithms.md) и [расчёте памяти](../Performance/RAM.md).

| Модуль | Владелец, срок хранения и правило завершения | Где смотреть |
| --- | --- | --- |
| [A1](CurrentArchitecture.md#a1) | ClientProxy регистрирует слушателей, WorldCleanup держит слабую ссылку. Бросать права сервера при disconnect, ресурсы мира при unload. | [ClientProxy L68](../../src/main/java/WayFarMap/ClientProxy.java#L68) |
| [A2](../Systems/Configuration.md#a2) | Config владеет реестром и значениями на процесс. При смене стороны перечитывать разрешённую часть, сохранять только изменённую категорию. | [Config L69](../../src/main/java/WayFarMap/Config.java#L69) |
| [A3](../Systems/Storage.md#a3) | SafeFile владеет временным файлом на время замены. ClientJson должен вернуть отправителю результат записи конкретной версии. | [ClientJson L58](../../src/main/java/WayFarMap/client/ClientJson.java#L58) |
| [A4](Lifecycle.md#a4) | MapManager владеет текущим каталогом и измерениями. При выходе перестать выдавать задачи, дождаться записей с исходными путями. | [MapManager L67](../../src/main/java/WayFarMap/client/map/MapManager.java#L67) |
| [B1](../Systems/Map2D.md#b1) | ScanTracker держит очередь и время стабилизации. Удалять при замене объекта чанка. BlockColors сбрасывать при перезагрузке ресурсов. | [ScanTracker L106](../../src/main/java/WayFarMap/client/map/ScanTracker.java#L106) |
| [B2](../Systems/Map2D.md#b2) | MapDimension держит регионы и LOD, MapRegion владеет массивами. Копии записи живут до подтверждения. Удаление упорядочить с записью. | [MapDimension L627](../../src/main/java/WayFarMap/client/map/MapDimension.java#L627) |
| [B3](../Systems/Map2D.md#b3) | Topography и BiomeHighlight держат производные сетки. Срок жизни ограничить версией высот, биомов и настроек. | [BiomePalette L59](../../src/main/java/WayFarMap/client/map/BiomePalette.java#L59) |
| [B4](../Systems/Map2D.md#b4) | RegionRenderer загружает текстуры в контексте GL. Удалять устаревшие имена на том же потоке после последнего кадра. | [RegionRenderer L33](../../src/main/java/WayFarMap/client/map/RegionRenderer.java#L33) |
| [B5](../Systems/Minimap.md#b5) | MinimapRenderer владеет буфером предпросмотра, для HUD и настроек нужны раздельные сроки жизни. Освобождать при закрытии окна. | [MinimapRenderer L125](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L125) |
| [B6](../Systems/Minimap.md#b6) | DioramaTerrain наполняет столбцы, DioramaMesh владеет сеткой до смены мира или перестройки. | [DioramaRenderer L53](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L53) |
| [B7](../Systems/Map2D.md#b7) | JourneyMapImport читает внешний снимок. D5 отвечает за долговечность точек. Флаг завершения принадлежит одной успешно сохранённой партии. | [JourneyMapImport L100](../../src/main/java/WayFarMap/client/map/JourneyMapImport.java#L100) |
| [B8](../Systems/Map2D.md#b8) | MapExport держит план, TilePyramid владеет пулом и задачами одного задания. Закрывать потоки и учитывать все Future до публикации каталога. | [MapExport L217](../../src/main/java/WayFarMap/client/map/export/MapExport.java#L217) |
| [B9](../Systems/Map2D.md#b9) | MapPictures ведёт каталог, GUI держит миниатюры до закрытия. Файл принадлежит экспорту, только если его можно однозначно идентифицировать. | [MapPictures L77](../../src/main/java/WayFarMap/client/map/export/MapPictures.java#L77) |
| [C1](../Systems/Map3D.md#c1) | IsoMap принимает снимки и ответы записи, PendingSaves удерживает незавершённые задания. Привязывать подтверждение к миру и версии. | [IsoMap L938](../../src/main/java/WayFarMap/client/map/iso/IsoMap.java#L938) |
| [C2](../Systems/Map3D.md#c2) | BlockStore владеет файловым индексом, ChunkBlocks представляет конкретные данные. После замены региона публиковать высоты и время единой версией. | [BlockStore L37](../../src/main/java/WayFarMap/client/map/iso/BlockStore.java#L37) |
| [C3](../Systems/Map3D.md#c3) | ModelCache держит модели, прозрачность принадлежит конкретному пакету ресурсов. При reload удалить прежние производные, включая данные альфа-канала. | [ModelCache L654](../../src/main/java/WayFarMap/client/map/iso/ModelCache.java#L654) |
| [C4](../Systems/Map3D.md#c4) | TessGuard и хуки работают в пределах одного захвата. Всегда возвращать исходное состояние Tessellator, матриц и прохода в finally. | [MixinAngelicaFeedback L38](../../src/main/java/WayFarMap/mixins/early/MixinAngelicaFeedback.java#L38) |
| [C5](../Systems/Map3D.md#c5) | FreeColumns хранит серии по столбцам, FreeMesher строит сетку для запрошенного LOD. Результат отвергать при несовместимых границах или версии. | [FreeColumnsCache L156](../../src/main/java/WayFarMap/client/map/iso/FreeColumnsCache.java#L156) |
| [C6](../Systems/Map3D.md#c6) | FreePipeline публикует план и собирает Finished. При отмене отбрасывать чужие поколения и освобождать результаты до загрузки в GL. | [FreePipeline L369](../../src/main/java/WayFarMap/client/map/iso/FreePipeline.java#L369) |
| [C7](../Systems/Map3D.md#c7) | FreeViewSession держит данные измерения. FreeViewLid и OwnFramebuffer управляют объектами GL. Различать сброс содержимого и уничтожение. | [FreeView L53](../../src/main/java/WayFarMap/client/map/iso/FreeView.java#L53) |
| [C8](../Systems/Map3D.md#c8) | FreeShots удерживает кадр до чтения, IsoExport передаёт плитки B8. Отмена должна возвращать состояние пиксельной упаковки и камеры. | [IsoExport L87](../../src/main/java/WayFarMap/client/map/iso/IsoExport.java#L87) |
| [D1](../Systems/Interface.md#d1) | GuiWorldMap владеет состоянием ввода, камера — видом измерения. Завершать drag при закрытии и сохранять только проверенные координаты. | [MapViewStore L36](../../src/main/java/WayFarMap/client/gui/MapViewStore.java#L36) |
| [D2](../Systems/Interface.md#d2) | Экран держит редактируемое значение и результат подсчёта данных. Отменять устаревшие подсчёты по поколению окна. | [GuiMapData L380](../../src/main/java/WayFarMap/client/gui/GuiMapData.java#L380) |
| [D3](../Systems/Interface.md#d3) | ThemeLoader держит выбранный атлас и описания. При ошибке не публиковать частично проверенные спрайты, освободить старый атлас. | [ThemeLoader L97](../../src/main/java/WayFarMap/client/gui/ui/ThemeLoader.java#L97) |
| [D4](../Systems/Interface.md#d4) | Lang и Changelog держат ресурсы локали, UpdateChecker обновляет ответ в фоне. Развести время жизни сети и окна. | [Lang L108](../../src/main/java/WayFarMap/client/Lang.java#L108) |
| [D5](../Systems/Interface.md#d5) | WaypointManager хранит личные точки и группы мира. Несохранённые данные должны оставаться связаны с исходным путём до подтверждения A3. | [WaypointManager L108](../../src/main/java/WayFarMap/client/waypoint/WaypointManager.java#L108) |
| [D6](../Systems/Interface.md#d6) | ItemSprites владеет очередью съёмки и текстурами до reset. Ключ включает данные предмета, сбои ограничивать текущим миром. | [ItemSprites L41](../../src/main/java/WayFarMap/client/waypoint/ItemSprites.java#L41) |
| [D7](../Systems/Interface.md#d7) | Радар удерживает результат последнего опроса, MobIcons — текстуры и ошибки. Обнулять ссылки на сущности при смене мира. | [ItemRadar L142](../../src/main/java/WayFarMap/client/ItemRadar.java#L142) |
| [D8](../Systems/Interface.md#d8) | Команда выгрузки держит временное изображение и миниатюры. После записи листа отпускать их и восстанавливать матрицы. | [MobIconDump L214](../../src/main/java/WayFarMap/client/MobIconDump.java#L214) |
| [E1](../Systems/Network.md#e1) | ShareNetwork определяет формат, тело исходящего пакета после кодирования должно быть неизменяемым. Серверная служба отвечает за обработку. | [ShareNetwork L188](../../src/main/java/WayFarMap/share/ShareNetwork.java#L188) |
| [E2](../Systems/Network.md#e2) | TeamMapServer хранит снимок команды. Клиент владеет окнами отправки и подтверждениями. Смена команды обнуляет прежнюю сессию. | [TeamMapServer L449](../../src/main/java/WayFarMap/share/TeamMapServer.java#L449) |
| [E3](../Systems/Network.md#e3) | Сервер определяет командный набор, TeamWaypoints держит локальную копию. Собирать полный снимок одной версии до замены. | [TeamWaypointServer L51](../../src/main/java/WayFarMap/share/TeamWaypointServer.java#L51) |
| [E4](../Systems/Network.md#e4) | ChunkLoadServer держит задания игроков. Отключение, смена измерения и отмена должны прекращать обработку по старому ключу. | [ChunkLoadServer L607](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L607) |
| [E5](../Systems/Network.md#e5) | Клиент владеет только вводом, сервер проверяет право и целевое место. Устаревший ответ не должен менять новое окно. | [Teleport L228](../../src/main/java/WayFarMap/client/Teleport.java#L228) |
| [E6](../Systems/Integrations.md#e6) | Адаптеры держат снимки внешних модов и прав. Отбрасывать неполные ответы и ссылки при таймауте или смене сервера. | [OpisLayer L216](../../src/main/java/WayFarMap/client/integration/OpisLayer.java#L216) |
| [E7](../Systems/Integrations.md#e7) | PollutionPicture хранит производную текстуру. Время наблюдения не должно требовать повторной генерации неизменных пикселей. | [ProspectingLayer L106](../../src/main/java/WayFarMap/client/integration/ProspectingLayer.java#L106) |
| [E8](../Systems/Integrations.md#e8) | MachineScanner временно удерживает машины, слой хранит результат. На отмене очистить ссылки даже при исключении адаптера. | [MachineScanner L96](../../src/main/java/WayFarMap/client/integration/MachineScanner.java#L96) |
| [E9](../Systems/Integrations.md#e9) | Серверные службы держат очередь запросов со ссылками на игроков. При отказе прекратить приём и освободить очередь. | [MachineServer L89](../../src/main/java/WayFarMap/share/MachineServer.java#L89) |
| [F1](../Systems/Diagnostics.md#f1) | Perf владеет окном измерений, FlatLog — очередью текущего журнала. По закрытии освободить очередь и таблицы. | [Perf L137](../../src/main/java/WayFarMap/Perf.java#L137) |
| [F2](../Systems/Diagnostics.md#f2) | Сеанс теста хранит траекторию и очередь логов. Ограничить срок работы фонового замера жизнью карты. | [IsoLog L768](../../src/main/java/WayFarMap/client/map/iso/IsoLog.java#L768) |
| [F3](../Systems/Diagnostics.md#f3) | Development загружает dev-реализацию, окно владеет фильтрами и выбранным сценарием. Сбрасывать при смене набора модов. | [Development L12](../../src/main/java/WayFarMap/Development.java#L12) |
| [F4](../Systems/Diagnostics.md#f4) | AllBlocksTest управляет планом и папкой прогона. ShotSaver владеет пикселями до завершения записи. Архив публиковать после сверки. | [AllBlocksTest L1283](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L1283) |
| [F5](../Systems/Diagnostics.md#f5) | Тестовый мир владеет подготовленной площадкой, проверка пакета — временным буфером. Отпускать его на всех путях. | [AllBlocksWorld L224](../../src/dev/java/WayFarMap/share/AllBlocksWorld.java#L224) |
| [F6](../Systems/Diagnostics.md#f6) | Команда получает право менять только выбранную тестовую область. Перед первым блоком подтвердить контекст тестового мира. | [StressTools L63](../../src/dev/java/WayFarMap/share/StressTools.java#L63) |

---

[К оглавлению](../README.md) · [Все модули](../README.md#index) · [Связи](../Architecture/Dependencies.md#graph) · [Проверки](../Testing/TestMatrix.md)
