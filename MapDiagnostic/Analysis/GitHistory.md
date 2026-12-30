# История Git

[Оглавление](../README.md) · [Все модули](../README.md#index)

## Какой вывод можно сделать из истории

Для архитектурных правок я бы начал с двух связей. Первая — приоритет действий на экране и состояние карты. `GuiWorldMap` менялся в 210 коммитах, из них в десяти за последние 100 изменений Java. Вторая — передача готовой сетки из `FreePipeline` в `FreeView`. За то же окно их меняли 12 и 13 раз, включая семь общих правок. Шесть общих касаний сохраняются после фильтра форматирования. Для этой пары полезнее всего зафиксировать условия приёма результата после движения камеры.

В последних 100 изменениях Java чаще всего затрагивали [отрисовку сцены 3D](../Systems/Map3D.md#scene-rendering) — 14 коммитов. [Захват и кэш моделей](../Systems/Map3D.md#model-capture) изменяли в 13 коммитах, в предыдущей сотне — в 25. Снижение активности не доказывает исправление ошибок. Часть логики `BlockModels` перенесена в новые классы, для которых короткая история ожидаема.

## Как получены числа

Полная локальная история от `db30656` содержит 917 достижимых коммитов, включая 66 слияний. Из 851 остальных Git выбрал 813 с изменениями в двух каталогах Java. Текущие 231 пути присутствуют в 733 из этих коммитов хотя бы по одному. В сумме это 2 355 пар «путь и коммит». У 43 других исторических Java-путей нет точного совпадения с текущим набором. Они сохранены в расчёте исторической сложности, но не приписаны новым владельцам.

```sh
git log --no-merges --numstat --no-renames --format='%%%H%x09%as%x09%s' db30656 -- src/main/java src/dev/java
```

Считается текущее владение **по полному пути**. Перенос учитывается как удаление и создание. Например, старые версии `AllBlocksTest` под `main` не попадают в историю его нынешнего пути под `dev`. Включены создания файлов, комментарии, пустые строки и форматирование. Окно определяется порядком вывода команды. Столбцы «100» и «Пред. 100» содержат касания в позициях 0–99 и 100–199.

По словам `fix` с окончаниями, `bug`, `crash`, `regression`, `repair` и русским основам «исправ», «почин», «ошиб», «краш» выделен 61 заголовок возможного исправления. По `spotless`, `format`, `reformat`, `import order` и «форматир» — семь возможных правок стиля. Метки могут пересекаться. Например, правка о формате OBJ не обязательно связана со стилем Java. Самое широкое касание 67 текущих файлов в одном коммите относится к форматированию.

## Частота и объём правок

| Модуль | Коммиты | + строк | − строк | Испр. | Форм. | 100 | Пред. 100 | Чаще вместе¹ |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) | 53 | 516 | 110 | 4 | 1 | 5 | 6 | [Интеграции с модами и приваты](../Systems/Integrations.md#mod-overlays) × 2 |
| [Настройки мода](../Systems/Configuration.md#mod-settings) | 148 | 3 815 | 764 | 8 | 0 | 1 | 2 | [Элементы интерфейса и темы](../Systems/Interface.md#interface-themes) × 1 |
| [Запись и восстановление JSON](../Systems/Storage.md#json-storage) | 5 | 410 | 12 | 0 | 1 | 2 | 3 | [Регионы 2D и их уменьшенные копии](../Systems/Map2D.md#regions-2d) × 1 |
| [Сеансы и каталоги миров](../Architecture/Lifecycle.md#world-sessions) | 107 | 2 895 | 1 219 | 13 | 1 | 8 | 5 | [Сканирование чанков и цвета блоков](../Systems/Map2D.md#chunk-scanning) × 1 |
| [Сканирование чанков и цвета блоков](../Systems/Map2D.md#chunk-scanning) | 33 | 1 651 | 261 | 3 | 1 | 2 | 1 | [Сеансы и каталоги миров](../Architecture/Lifecycle.md#world-sessions) × 1 |
| [Регионы 2D и их уменьшенные копии](../Systems/Map2D.md#regions-2d) | 48 | 2 755 | 426 | 7 | 1 | 2 | 4 | [Запись и восстановление JSON](../Systems/Storage.md#json-storage) × 1 |
| [Биомы и изолинии высот](../Systems/Map2D.md#biomes-and-contours) | 15 | 1 116 | 276 | 2 | 1 | 2 | 1 | [Отрисовка карты 2D](../Systems/Map2D.md#rendering-2d) × 1 |
| [Отрисовка карты 2D](../Systems/Map2D.md#rendering-2d) | 76 | 2 302 | 753 | 10 | 1 | 4 | 0 | [Биомы и изолинии высот](../Systems/Map2D.md#biomes-and-contours) × 1 |
| [Квадратная и круглая миникарта](../Systems/Minimap.md#minimap-2d) | 63 | 1 259 | 449 | 8 | 0 | 0 | 1 | — |
| [Миникарта 3D (диорама)](../Systems/Minimap.md#minimap-3d) | 8 | 1 603 | 326 | 0 | 0 | 1 | 1 | [Экран карты и управление камерой](../Systems/Interface.md#world-map-screen) × 1 |
| [Импорт из JourneyMap](../Systems/Map2D.md#journeymap-import) | 9 | 427 | 79 | 0 | 2 | 6 | 1 | [Запись и восстановление JSON](../Systems/Storage.md#json-storage) × 1 |
| [Экспорт PNG и веб-карты](../Systems/Map2D.md#map-export) | 15 | 1 415 | 195 | 3 | 1 | 5 | 1 | [Сеансы и каталоги миров](../Architecture/Lifecycle.md#world-sessions) × 1 |
| [Галерея снимков](../Systems/Map2D.md#screenshot-gallery) | 16 | 3 057 | 490 | 2 | 1 | 6 | 0 | [Экспорт PNG и веб-карты](../Systems/Map2D.md#map-export) × 1 |
| [Запись мира для карты 3D](../Systems/Map3D.md#world-recording-3d) | 93 | 2 982 | 1 262 | 12 | 0 | 1 | 12 | [Захват и кэш моделей](../Systems/Map3D.md#model-capture) × 1 |
| [Хранение чанков 3D](../Systems/Map3D.md#chunk-storage-3d) | 50 | 2 327 | 724 | 4 | 1 | 7 | 10 | [Захват и кэш моделей](../Systems/Map3D.md#model-capture) × 1 |
| [Захват и кэш моделей](../Systems/Map3D.md#model-capture) | 53 | 7 032 | 3 477 | 1 | 5 | 13 | 25 | [Миксины и перехват отрисовки](../Systems/Map3D.md#render-hooks) × 2 |
| [Миксины и перехват отрисовки](../Systems/Map3D.md#render-hooks) | 21 | 1 168 | 79 | 1 | 2 | 6 | 8 | [Захват и кэш моделей](../Systems/Map3D.md#model-capture) × 2 |
| [Геометрия и уровни детализации](../Systems/Map3D.md#terrain-geometry) | 33 | 3 742 | 277 | 0 | 3 | 6 | 14 | [Фоновая загрузка карты 3D](../Systems/Map3D.md#background-loading-3d) × 3 |
| [Фоновая загрузка карты 3D](../Systems/Map3D.md#background-loading-3d) | 17 | 1 708 | 160 | 0 | 1 | 12 | 2 | [Камера, срезы и отрисовка сцены 3D](../Systems/Map3D.md#scene-rendering) × 6 |
| [Камера, срезы и отрисовка сцены 3D](../Systems/Map3D.md#scene-rendering) | 62 | 8 985 | 5 231 | 4 | 2 | 14 | 11 | [Фоновая загрузка карты 3D](../Systems/Map3D.md#background-loading-3d) × 6 |
| [Съёмка сцены 3D для экспорта](../Systems/Map3D.md#scene-capture) | 15 | 707 | 161 | 1 | 2 | 7 | 1 | [Камера, срезы и отрисовка сцены 3D](../Systems/Map3D.md#scene-rendering) × 2 |
| [Экран карты и управление камерой](../Systems/Interface.md#world-map-screen) | 216 | 11 887 | 6 333 | 27 | 1 | 12 | 2 | [Загрузка выбранной области мира](../Systems/Network.md#area-loading) × 2 |
| [Экраны настроек и управления данными](../Systems/Interface.md#settings-screens) | 70 | 5 953 | 1 238 | 10 | 1 | 5 | 1 | [Сеансы и каталоги миров](../Architecture/Lifecycle.md#world-sessions) × 1 |
| [Элементы интерфейса и темы](../Systems/Interface.md#interface-themes) | 71 | 3 393 | 206 | 7 | 1 | 4 | 0 | [Настройки мода](../Systems/Configuration.md#mod-settings) × 1 |
| [Языки, справка и обновления](../Systems/Interface.md#localization-and-help) | 47 | 4 677 | 856 | 5 | 1 | 4 | 0 | [Экраны настроек и управления данными](../Systems/Interface.md#settings-screens) × 1 |
| [Личные метки, группы и шаблоны](../Systems/Interface.md#personal-waypoints) | 48 | 4 833 | 1 020 | 7 | 1 | 5 | 2 | [Языки, справка и обновления](../Systems/Interface.md#localization-and-help) × 1 |
| [Значки и отрисовка меток](../Systems/Interface.md#waypoint-rendering) | 63 | 2 243 | 491 | 8 | 0 | 3 | 0 | [Сеансы и каталоги миров](../Architecture/Lifecycle.md#world-sessions) × 1 |
| [Игроки, мобы и предметы на карте](../Systems/Interface.md#entity-markers) | 46 | 3 758 | 560 | 6 | 2 | 8 | 3 | [Отрисовка карты 2D](../Systems/Map2D.md#rendering-2d) × 1 |
| [Выгрузка моделей и текстур мобов](../Systems/Interface.md#mob-assets-export) | 13 | 2 674 | 875 | 1 | 0 | 2 | 0 | [Миксины и перехват отрисовки](../Systems/Map3D.md#render-hooks) × 1 |
| [Сетевой протокол и службы сервера](../Systems/Network.md#network-protocol) | 36 | 1 336 | 104 | 5 | 1 | 2 | 4 | [Командные метки и отправка в чат](../Systems/Network.md#team-waypoints) × 1 |
| [Синхронизация командной карты](../Systems/Network.md#team-map-sync) | 30 | 3 271 | 750 | 3 | 2 | 4 | 12 | [Командные метки и отправка в чат](../Systems/Network.md#team-waypoints) × 2 |
| [Командные метки и отправка в чат](../Systems/Network.md#team-waypoints) | 12 | 848 | 129 | 1 | 1 | 4 | 3 | [Синхронизация командной карты](../Systems/Network.md#team-map-sync) × 2 |
| [Загрузка выбранной области мира](../Systems/Network.md#area-loading) | 48 | 3 956 | 472 | 8 | 1 | 4 | 4 | [Экран карты и управление камерой](../Systems/Interface.md#world-map-screen) × 2 |
| [Телепортация по карте](../Systems/Network.md#teleportation) | 17 | 595 | 37 | 5 | 0 | 0 | 2 | — |
| [Интеграции с модами и приваты](../Systems/Integrations.md#mod-overlays) | 47 | 2 654 | 284 | 6 | 1 | 3 | 1 | [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) × 2 |
| [Ресурсы и загрязнение](../Systems/Integrations.md#resources-and-pollution) | 35 | 2 209 | 485 | 7 | 2 | 2 | 0 | — |
| [Зоны действия машин на клиенте](../Systems/Integrations.md#machine-coverage) | 14 | 5 055 | 1 608 | 1 | 1 | 5 | 2 | — |
| [Серверные данные о машинах](../Systems/Integrations.md#server-machine-data) | 13 | 1 700 | 108 | 1 | 1 | 2 | 3 | — |
| [Замеры кадров, тиков и журнал 2D](../Systems/Diagnostics.md#frame-and-tick-metrics) | 22 | 1 864 | 130 | 5 | 0 | 2 | 0 | [Диагностика карты 3D и тесты камеры](../Systems/Diagnostics.md#scene-diagnostics) × 1 |
| [Диагностика карты 3D и тесты камеры](../Systems/Diagnostics.md#scene-diagnostics) | 47 | 5 131 | 1 247 | 4 | 1 | 4 | 4 | [Камера, срезы и отрисовка сцены 3D](../Systems/Map3D.md#scene-rendering) × 2 |
| [Тестовый запуск и выбор сценария](../Systems/Diagnostics.md#test-launch) | 2 | 1 384 | 4 | 0 | 1 | 2 | 0 | [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) × 1 |
| [Прогон тестовой карты и отчёты](../Systems/Diagnostics.md#test-reports) | 2 | 4 122 | 1 | 0 | 1 | 2 | 0 | [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) × 1 |
| [Тестовый мир и сборка мультиблоков](../Systems/Diagnostics.md#test-world) | 1 | 1 471 | 0 | 0 | 0 | 1 | 0 | [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) × 1 |
| [Нагрузочные тесты чанков](../Systems/Diagnostics.md#chunk-stress-tests) | 5 | 1 490 | 726 | 0 | 0 | 1 | 0 | [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) × 1 |

¹ В пределах последних 100, за вычетом семи помеченных по всей истории возможных правок форматирования, из которых две попали в это окно. При равенстве указан первый модуль по порядку в [оглавлении](../README.md#index). Одно касание может означать изменение нескольких файлов. Один коммит способен затронуть несколько модулей. Складывать столбец коммитов нельзя. [Вклад каждого из 231 файлов](data/History.tsv).

## Динамика сложности на реальных деревьях

Позиция 0 соответствует последнему изменению Java. Сняты все файлы двух каталогов из дерева каждого из указанных коммитов, включая исчезнувшие впоследствии. Применён тот же [подсчёт CC](CodeQuality.md#audit-method). Все срезы разобраны без синтаксических ошибок. Порядок обхода Git захватывает боковые ветки, поэтому соседние строки могут происходить из разных линий разработки. Это срезы состояний исходников, без привязки к датам релизов. [Исходные значения](data/Snapshots.tsv).

| Позиция | Коммит | Дата автора | Файлы | Физ. строки | Методы | Σ CC | CC ≥ 20 | Максимум |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 812 | [aad80c3](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/aad80c392fadb2d802d421bda7ad94f2b603613d) | 2026-09-27 | 9 | 237 | 23 | 24 | 0 | `Config.synchronizeConfiguration` (2) |
| 700 | [00f81e5](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/00f81e59e20d8c40ac5bd0847b3129223772553e) | 2026-09-28 | 66 | 22 752 | 1 110 | 4 585 | 25 | `FaceRenderer.addFaces` (66) |
| 600 | [44c6996](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/44c699636fe54b0fb4c80f69d9a76095fe6d3403) | 2026-10-02 | 79 | 32 524 | 1 498 | 6 520 | 40 | `IsoTracer.trace` (70) |
| 500 | [39d47ec](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/39d47ec44a0d46e705b753b8e6445ebb6ecb449f) | 2026-10-04 | 86 | 40 403 | 1 834 | 8 112 | 58 | `IsoTracer.trace` (78) |
| 400 | [e460014](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/e4600149b77cd410601f0d7c714b92edce9186d4) | 2026-10-08 | 97 | 53 845 | 2 394 | 10 923 | 83 | `IsoTracer.trace` (78) |
| 300 | [6a16a0c](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/6a16a0ce809c4c1fc5cd32805da5055e057f6733) | 2026-11-11 | 128 | 68 615 | 3 060 | 14 077 | 107 | `IsoTracer.trace` (80) |
| 200 | [88af7df](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/88af7df647bcf9be0896b3f59394e553cfe239fc) | 2026-12-18 | 169 | 91 199 | 4 062 | 19 102 | 146 | `GuiWorldMap.drawOverlay` (103) |
| 100 | [fc69f20](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/fc69f208f4d6647d56181e9cae6d98103fdc4b92) | 2026-12-29 | 199 | 91 592 | 4 262 | 19 365 | 139 | `GuiWorldMap.drawOverlay` (103) |
| 50 | [32b25aa](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/32b25aa1db7907b066c7831c14ec173f05e31d94) | 2026-12-29 | 200 | 92 394 | 4 316 | 19 610 | 141 | `GuiWorldMap.drawOverlay` (103) |
| 25 | [00856bf](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/00856bfa9d3b7e2704ac3a93cf45a78d6f78fda2) | 2026-12-29 | 201 | 92 718 | 4 338 | 19 719 | 142 | `GuiWorldMap.drawOverlay` (103) |
| 0 | [21343d3](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/21343d3fcef4a303620dedad5f9f2322fd0bed2c) | 2026-12-29 | 231 | 93 917 | 4 474 | 19 819 | 141 | `GuiWorldMap.drawOverlay` (103) |

## Связи, которые стоит проверять вместе

| Пара файлов | Вся история | Последние 100 | Без форматирования в окне | Пример совместного изменения |
| --- | --- | --- | --- | --- |
| `FreeView` × `FreePipeline` | 9 | 7 | 6 | [e5461b8](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/e5461b886ff4101a04c3ba87aa31a62c3d6e0723) |
| `FreeView` × `BlockModels` | 15 | 0 | 0 | [f547fcc](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/f547fccfb1e9ae0ad2f25b0bfcc6aef6370e463c) |
| `GuiWorldMap` × `Config` | 79 | 0 | 0 | [5c7f221](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/5c7f2218f1a6634c12197fb64f871e10148d66ba) |
| `GuiWorldMap` × `MapManager` | 43 | 2 | 1 | [cbd09eb](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/cbd09ebdc6f0b99c7a843a80ec50a51875aa5770) |
| `MapRegion` × `MapDimension` | 14 | 2 | 1 | [ff91799](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/ff91799b585146abfbe2f56e911e8a3c9abe8970) |
| `WaypointManager` × `JourneyMapImport` | 1 | 0 | 0 | [0ac54c1](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/0ac54c12d00d3af93785fb5aed5f70b3ee85e0e5) |
| `TeamMapServer` × `TeamMapClient` | 13 | 3 | 1 | [bc3a639](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/bc3a63909bbae2fee02fe28369b2b307dbe9e0c8) |

## Повторное исправление или привычное место изменения

В 26 из 210 касаний `GuiWorldMap` заголовок похож на исправление. У `MapManager` это 12 из 106, у `IsoMap` 11 из 83. Для поиска возвратов конкретной ошибки связать одно и то же нарушенное условие, коммит с исправлением и тест, который снова падает. По частоте правок нельзя объявить версию стабильной или посчитать дефекты. Примеры ниже показывают, что именно проверять при повторном касании.

| Область | Недавние заголовки с признаками исправления |
| --- | --- |
| GuiWorldMap | [278eb65](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/278eb654de13da0c08492a7dba644865907773f3) 3D free view: drawn ahead, only changed sections rebuilt, fixes found in game<br>[a71edaf](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/a71edaf192b0732407eec17eecba31bf2b42c2da) Fix ore vein Delete targeting and repeated toggles<br>[11fb0be](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/11fb0befb7761239d568b0356493901166686a17) Fix |
| MapManager | [11fb0be](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/11fb0befb7761239d568b0356493901166686a17) Fix<br>[31a0c9a](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/31a0c9a4986a776aa92cd4f535ad7ba65d3dace2) Fix<br>[ba8860e](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/ba8860ee8709cfb6053c124f1514571918c70f66) Map fixes: follow mode, grid styles, biome under cursor, 3D and cross-dimension teleport, minimap 1:2 |
| IsoMap | [09dab60](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/09dab60c5bb0d57d3507c6b997447993621035b9) Fix memory leaks: old worlds, GL textures, 3D caches, server chunks and players<br>[ba8860e](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/ba8860ee8709cfb6053c124f1514571918c70f66) Map fixes: follow mode, grid styles, biome under cursor, 3D and cross-dimension teleport, minimap 1:2<br>[1459335](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/145933500f3fe79cdf0f67c0578f0b8edddb5200) Fix |

## Срезы по всем достижимым тегам

Взяты все 29 тегов, достижимых из `db30656`, в порядке номера версии. Для каждой отметки пересчитаны файлы тестов и реализации в соответствующем дереве. В столбцы изменений входят коммиты исходной выборки из 813, достижимые из этой отметки, но недостижимые из предыдущей. Для первого тега отсчёт ведётся с начала истории. Для `0.0.19` тег `0.0.18` не является предком. Эту строку следует трактовать как разность веток. Последняя строка охватывает изменения после последнего тега.

Объём правок — добавленные плюс удалённые физические строки в Java-файлах main и dev, включая пути, которых уже нет в дереве. Файл справа — лидер по числу коммитов с одним и тем же путём. Для равенства выбран первый по пути.

| Версия | Коммит | Файлы | Тестовые файлы | Касания Java | Из них испр. | Объём правок | Чаще менялся |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 0.0.1 | [aad80c3](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/aad80c392fadb2d802d421bda7ad94f2b603613d) | 9 | 0 | 1 | 0 | 237 | `ClientProxy` × 1 |
| 0.0.2 | [aad80c3](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/aad80c392fadb2d802d421bda7ad94f2b603613d) | 9 | 0 | 0 | 0 | 0 | — |
| 0.0.3 | [a628a42](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/a628a420101806c1e76725c90c28c33ae7ccb269) | 65 | 0 | 98 | 17 | 28 594 | `GuiWorldMap` × 44 |
| 0.0.4 | [a8be5cf](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/a8be5cf371e7c2c6d3890f9ca396f61b8ee157c4) | 74 | 0 | 65 | 8 | 11 172 | `Config` × 18 |
| 0.0.5 | [9f6e78d](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/9f6e78d53b27d2523c11e3f6e4329ce79a28ea9c) | 77 | 0 | 30 | 2 | 3 877 | `GuiWorldMap` × 13 |
| 0.0.6 | [25bc734](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/25bc734bffe852b8ed2a6292ce47ca41bcc6fe41) | 80 | 0 | 40 | 2 | 4 423 | `GuiWorldMap` × 17 |
| 0.0.7 | [c1a663b](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/c1a663bdd795c6df8235abe2693b59eb1754c2e0) | 78 | 0 | 18 | 1 | 3 365 | `MapManager` × 13 |
| 0.0.8 | [8bcb503](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/8bcb503445026b485d62e0a8a60156c4465763a9) | 80 | 0 | 25 | 1 | 2 504 | `IsoTracer` × 14 |
| 0.0.9 | [e6a8cae](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/e6a8cae7e1177782f0dc9ba47f26266d60b36d89) | 81 | 0 | 16 | 4 | 2 057 | `GuiWorldMap` × 11 |
| 0.0.10 | [bde29bb](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/bde29bb842b9d74f9d5929c591b01922fb39f7f9) | 81 | 0 | 0 | 0 | 0 | — |
| 0.0.11 | [64ec446](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/64ec446ad65a0c780d906f7e196b377baf17423e) | 82 | 0 | 2 | 0 | 340 | `MinimapRenderer` × 2 |
| 0.0.12 | [980272a](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/980272ae4b5c9e3e7362e9d0da1fc120c354fef5) | 90 | 0 | 47 | 2 | 8 720 | `Config` × 15 |
| 0.0.13 | [7f55314](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/7f55314fb84f1b776920b0748b0121a77f7be9a7) | 90 | 0 | 0 | 0 | 0 | — |
| 0.0.14 | [8ac69ec](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/8ac69ec1839114b82de19f51ceca64c12014ea64) | 103 | 0 | 111 | 6 | 24 715 | `IsoMap` × 24 |
| 0.0.15 | [86028c4](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/86028c4dba45312f510c66b43b792ce6a122a9bd) | 103 | 0 | 2 | 0 | 522 | `GuiSettings` × 2 |
| 0.0.16 | [707dac2](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/707dac214e7d8e953a862d36758d675e4daca7d6) | 106 | 0 | 2 | 0 | 1 328 | `Config` × 1 |
| 0.0.17 | [2e3bd4a](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/2e3bd4a53034f7ac5d3b46924c812c692fe6fb72) | 111 | 0 | 33 | 5 | 3 250 | `GuiWorldMap` × 14 |
| 0.0.18 | [95101ea](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/95101ea8f907be321c3eda6ad86d38b5928540ca) | 112 | 0 | 11 | 1 | 1 583 | `Config` × 3 |
| 0.0.19 | [576710f](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/576710fe1ad278dd3ea44093a2860ef2eb7511ac) | 112 | 0 | 2 | 1 | 246 | `MapDrawer` × 2 |
| 0.0.20 | [a122b6f](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/a122b6f73c630a754d6dcaf6bfe1e21d6fa886e0) | 125 | 0 | 4 | 1 | 5 350 | `ClientProxy` × 4 |
| 0.0.21 | [955c9fc](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/955c9fcc13b7cae6fbd5d48e87e3e1f08b9a6b02) | 130 | 0 | 10 | 2 | 2 365 | `GuiWorldMap` × 7 |
| 0.0.22 | [5e696ba](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/5e696babefaa82957dbf95c4660733db1b0368f5) | 131 | 0 | 1 | 0 | 125 | `GlTextures` × 1 |
| 0.0.23 | [f411dcb](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/f411dcb34667391837cfc8c1969e6dc07ce3fa33) | 131 | 0 | 1 | 0 | 33 | `GuiWorldMap` × 1 |
| 0.0.24 | [a71edaf](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/a71edaf192b0732407eec17eecba31bf2b42c2da) | 131 | 0 | 3 | 2 | 87 | `GuiWorldMap` × 1 |
| 0.0.25 | [bf88dd8](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/bf88dd8c182b33597fe437bdc29390a22f08b08c) | 131 | 0 | 1 | 0 | 5 | `GuiWorldMap` × 1 |
| 0.0.26 | [583c910](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/583c910c1cc7a6d1adb7c326a809cee867a868e1) | 144 | 0 | 16 | 2 | 6 839 | `ClientProxy` × 6 |
| 0.0.27 | [0fc58e0](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/0fc58e07203b12b912921b71b2d3c9e87c118265) | 148 | 0 | 12 | 0 | 2 296 | `Config` × 6 |
| 0.0.28 | [369bc4a](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/369bc4a9e13e83a19c747aee9666e4e0565a7787) | 155 | 0 | 18 | 0 | 3 921 | `GuiWorldMap` × 8 |
| 0.0.29 | [7b3538f](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/7b3538f04627fe46d0901f4a1f8142b8b6da0ec9) | 185 | 0 | 109 | 3 | 48 614 | `AllBlocksTest` × 46 |
| Аудит | [db30656](https://github.com/evgengoldwar/Wayfarer-s-Map/commit/db30656357aced14bbdd02e3fb1544b2f5401fc2) | 231 | 29 | 135 | 1 | 46 256 | `TeamMapServer` × 14 |

**Граница вывода о стабильности.** Срез 0.0.29 содержит 185 файлов реализации и ни одного Java-файла под `src/test/java`. После него в аудируемую ветку попали ещё 135 коммитов выборки, число файлов реализации выросло до 231, появилось 29 тестовых файлов. Самый большой объём изменений среди тегов приходится на переход к 0.0.29. Сравнение старой и новой сборки стоит начать с тестового мира и командной карты. Сопоставимых показателей сбоев на тысячу игровых часов по версиям нет.

## Изменение сложности каждого модуля

Для сравнения `fc69f20` → `21343d3` в двух средних колонках оставлены только общие полные пути. Последняя включает и новые файлы. Формат ячейки — сумма CC / число методов с CC от 20. Перемещение метода в соседний класс может уменьшить сумму по общим путям, оставив общую сложность на месте. Во всём дереве за этот интервал число методов выросло с 4 262 до 4 474, а число методов с CC от 20 — со 139 до 141. Максимум остался 103 у `GuiWorldMap.drawOverlay`.

| Модуль | Общие / текущие файлы | Общие тогда | Общие сейчас | Все сейчас |
| --- | --- | --- | --- | --- |
| [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) | 4/4 | 50 / 0 | 57 / 0 | 57 / 0 |
| [Настройки мода](../Systems/Configuration.md#mod-settings) | 1/1 | 272 / 0 | 272 / 0 | 272 / 0 |
| [Запись и восстановление JSON](../Systems/Storage.md#json-storage) | 3/3 | 51 / 0 | 67 / 0 | 67 / 0 |
| [Сеансы и каталоги миров](../Architecture/Lifecycle.md#world-sessions) | 2/3 | 573 / 7 | 366 / 3 | 442 / 4 |
| [Сканирование чанков и цвета блоков](../Systems/Map2D.md#chunk-scanning) | 2/3 | 189 / 1 | 189 / 1 | 345 / 4 |
| [Регионы 2D и их уменьшенные копии](../Systems/Map2D.md#regions-2d) | 4/4 | 456 / 2 | 473 / 2 | 473 / 2 |
| [Биомы и изолинии высот](../Systems/Map2D.md#biomes-and-contours) | 3/3 | 216 / 2 | 202 / 2 | 202 / 2 |
| [Отрисовка карты 2D](../Systems/Map2D.md#rendering-2d) | 2/3 | 300 / 4 | 296 / 4 | 310 / 4 |
| [Квадратная и круглая миникарта](../Systems/Minimap.md#minimap-2d) | 1/1 | 140 / 1 | 140 / 1 | 140 / 1 |
| [Миникарта 3D (диорама)](../Systems/Minimap.md#minimap-3d) | 3/3 | 371 / 3 | 370 / 3 | 370 / 3 |
| [Импорт из JourneyMap](../Systems/Map2D.md#journeymap-import) | 1/1 | 75 / 0 | 88 / 1 | 88 / 1 |
| [Экспорт PNG и веб-карты](../Systems/Map2D.md#map-export) | 4/4 | 186 / 0 | 216 / 0 | 216 / 0 |
| [Галерея снимков](../Systems/Map2D.md#screenshot-gallery) | 2/2 | 528 / 3 | 566 / 3 | 566 / 3 |
| [Запись мира для карты 3D](../Systems/Map3D.md#world-recording-3d) | 5/5 | 374 / 3 | 374 / 3 | 374 / 3 |
| [Хранение чанков 3D](../Systems/Map3D.md#chunk-storage-3d) | 3/3 | 352 / 1 | 368 / 1 | 368 / 1 |
| [Захват и кэш моделей](../Systems/Map3D.md#model-capture) | 5/10 | 835 / 8 | 140 / 0 | 801 / 6 |
| [Миксины и перехват отрисовки](../Systems/Map3D.md#render-hooks) | 14/15 | 154 / 1 | 175 / 1 | 207 / 1 |
| [Геометрия и уровни детализации](../Systems/Map3D.md#terrain-geometry) | 7/8 | 736 / 10 | 743 / 10 | 814 / 11 |
| [Фоновая загрузка карты 3D](../Systems/Map3D.md#background-loading-3d) | 1/2 | 243 / 1 | 322 / 1 | 331 / 1 |
| [Камера, срезы и отрисовка сцены 3D](../Systems/Map3D.md#scene-rendering) | 4/7 | 901 / 8 | 511 / 7 | 725 / 7 |
| [Съёмка сцены 3D для экспорта](../Systems/Map3D.md#scene-capture) | 2/2 | 67 / 0 | 93 / 0 | 93 / 0 |
| [Экран карты и управление камерой](../Systems/Interface.md#world-map-screen) | 3/9 | 1396 / 13 | 746 / 8 | 1332 / 12 |
| [Экраны настроек и управления данными](../Systems/Interface.md#settings-screens) | 6/6 | 1127 / 8 | 1139 / 8 | 1139 / 8 |
| [Элементы интерфейса и темы](../Systems/Interface.md#interface-themes) | 12/12 | 548 / 2 | 555 / 2 | 555 / 2 |
| [Языки, справка и обновления](../Systems/Interface.md#localization-and-help) | 7/7 | 732 / 7 | 736 / 7 | 736 / 7 |
| [Личные метки, группы и шаблоны](../Systems/Interface.md#personal-waypoints) | 8/8 | 876 / 4 | 895 / 4 | 895 / 4 |
| [Значки и отрисовка меток](../Systems/Interface.md#waypoint-rendering) | 4/4 | 262 / 1 | 259 / 1 | 259 / 1 |
| [Игроки, мобы и предметы на карте](../Systems/Interface.md#entity-markers) | 10/12 | 632 / 6 | 627 / 6 | 633 / 6 |
| [Выгрузка моделей и текстур мобов](../Systems/Interface.md#mob-assets-export) | 2/2 | 331 / 2 | 324 / 2 | 324 / 2 |
| [Сетевой протокол и службы сервера](../Systems/Network.md#network-protocol) | 2/2 | 168 / 0 | 176 / 0 | 176 / 0 |
| [Синхронизация командной карты](../Systems/Network.md#team-map-sync) | 12/13 | 529 / 4 | 571 / 4 | 584 / 4 |
| [Командные метки и отправка в чат](../Systems/Network.md#team-waypoints) | 4/4 | 164 / 1 | 166 / 1 | 166 / 1 |
| [Загрузка выбранной области мира](../Systems/Network.md#area-loading) | 4/5 | 682 / 7 | 682 / 7 | 799 / 8 |
| [Телепортация по карте](../Systems/Network.md#teleportation) | 3/3 | 133 / 1 | 133 / 1 | 133 / 1 |
| [Интеграции с модами и приваты](../Systems/Integrations.md#mod-overlays) | 5/5 | 535 / 4 | 540 / 4 | 540 / 4 |
| [Ресурсы и загрязнение](../Systems/Integrations.md#resources-and-pollution) | 5/5 | 379 / 3 | 385 / 3 | 385 / 3 |
| [Зоны действия машин на клиенте](../Systems/Integrations.md#machine-coverage) | 9/12 | 974 / 6 | 762 / 6 | 828 / 6 |
| [Серверные данные о машинах](../Systems/Integrations.md#server-machine-data) | 10/10 | 354 / 1 | 356 / 1 | 356 / 1 |
| [Замеры кадров, тиков и журнал 2D](../Systems/Diagnostics.md#frame-and-tick-metrics) | 4/4 | 302 / 0 | 305 / 0 | 305 / 0 |
| [Диагностика карты 3D и тесты камеры](../Systems/Diagnostics.md#scene-diagnostics) | 3/4 | 435 / 3 | 440 / 3 | 662 / 6 |
| [Тестовый запуск и выбор сценария](../Systems/Diagnostics.md#test-launch) | 0/7 | — | — | 295 / 0 |
| [Прогон тестовой карты и отчёты](../Systems/Diagnostics.md#test-reports) | 0/5 | — | — | 946 / 8 |
| [Тестовый мир и сборка мультиблоков](../Systems/Diagnostics.md#test-world) | 0/3 | — | — | 326 / 1 |
| [Нагрузочные тесты чанков](../Systems/Diagnostics.md#chunk-stress-tests) | 1/2 | 178 / 2 | 6 / 0 | 184 / 2 |

---

[К оглавлению](../README.md) · [Все модули](../README.md#index) · [Связи](../Architecture/Dependencies.md#graph) · [Проверки](../Testing/TestMatrix.md)
