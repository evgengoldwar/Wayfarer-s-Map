# Целевая архитектура

[Оглавление](../README.md) · [Все модули](../README.md#index)

## Общая схема перехода

Предложение сохраняет один Gradle-проект и зарегистрированные имена на первых этапах. Цель — сделать смену мира, окончание записи и смену ресурсов наблюдаемыми. Остальные части смогут получать достоверный результат через короткие интерфейсы. Ни один пакет из этой схемы не требуется считать уже созданным.

```mermaid
flowchart TD
    Start["lifecycle · Forge и точка сборки"] --> Ui["ui · интерфейс и миникарта"]
    Start --> Server["server · службы сервера"]
    Start --> World["world · границы сеанса"]
    Ui --> Api["api · операции карты и события"]
    Server --> Api
    World --> Api
    Scan["scanning · сканирование и запись мира"] --> Core["core · ключи и неизменяемые данные"]
    Work["map3d.pipeline · фоновая загрузка"] --> Mesh["map3d.geometry · геометрия"]
    Mesh --> Core
    Draw["rendering · отрисовка карты и сцены"] --> Core
    Work --> Api
    Store["storage · хранение и экспорт"] --> Api
    Adapter["integration · внешние моды и сеть"] --> Api
    Api --> Core
```

Стрелка означает допустимую зависимость исходного кода. Передачу управления в обратную сторону обеспечивает переданный при создании обработчик. Например, GUI отправляет запрос через интерфейс чтения, адаптер хранения реализует его, а результат поступает в очередь владельца сеанса.

| Граница | Контракт и кто его вызывает | Что исключить из зависимости |
|---|---|---|
| `core` и `api` | Ключ из идентичности мира, измерения, координат и версии. Операции чтения снимка, записи и отмены. Ошибка и устаревший результат различаются | Клиент Minecraft, GL, физические пути, расчёт времени кадра |
| `config` и `lifecycle` | При запуске собрать провайдеры. Зафиксировать настройки одним снимком на кадр и задание экспорта | Повторное чтение изменяемого `Config` внутри рабочей задачи |
| `world` и `storage` | Открыть сеанс, получить путь от хранилища, зафиксировать версию, дождаться подтверждений перед удалением | Обратный вызов из кодека в глобальный текущий мир |
| `map2d` и `scanning` | Сканер отдаёт изменения столбцов, регион сообщает об изменении всех затронутых слоёв. Чтение без запуска загрузки отделено от запроса | Видимость GUI и бюджет GL в коде сериализации |
| `map3d.capture`, `geometry`, `cache` | Снимки блоков и моделей несут версии ресурсов. Геометрия получает только данные, кэш проверяет размер и формат | Обращение из рабочего потока к живому миру или активному Tessellator |
| `map3d.pipeline`, `camera`, `rendering`, `shaders` | Камера формирует вид. Планировщик сопоставляет версию плана и результаты. Рендерер загружает, рисует и освобождает ресурсы, шейдер возвращает статус компиляции | Захват камеры экспортом без восстановления и уничтожение GL из фонового потока |
| `ui`, `entities`, `waypoints`, `minimap` | Однонаправленные команды пользователя и списки значков на кадр. Личные точки и командные точки имеют разных владельцев | Использование классов окна в сетевой модели или у кодека JSON |
| `server`, `network`, `integration` | Транспорт ограничивает размеры. Сервер проверяет право, адаптер сообщает доступность и причину отказа | Классы клиентского GUI на сервере и ссылки на отсутствующий мод в общем API |
| `diagnostics` и `export` | Получают версионированный снимок, фиксируют сохранённые и пропущенные части | Остановка основного сеанса из-за переполнения журнала |

Для первой итерации достаточно трёх проверяемых границ. Результат сохранения возвращает путь, версию и ошибку. Поколение сеанса запрещает установку результата в другой мир. Владелец графического ресурса различает возврат в кэш и окончательное удаление. Порядок переноса и условия отката приведены в [плане](../Roadmap/MigrationPlan.md).

## Назначение всех 44 модулей

Это предлагаемые пространства имён под корнем `WayFarMap`. Они показывают основную ответственность. При разделении клиентской и серверной частей одного модуля адаптеры останутся по разные стороны сети.

| Модуль | Основной пакет | Что должно остаться стабильным при переносе |
| --- | --- | --- |
| [Запуск мода и события Forge](CurrentArchitecture.md#forge-events) | `lifecycle` | События Forge → [Сеансы и каталоги миров](Lifecycle.md#world-sessions), [Игроки, мобы и предметы на карте](../Systems/Interface.md#entity-markers), [Интеграции с модами и приваты](../Systems/Integrations.md#mod-overlays) |
| [Настройки мода](../Systems/Configuration.md#mod-settings) | `config` | Ключи конфигурации → [Квадратная и круглая миникарта](../Systems/Minimap.md#minimap-2d), [Камера, срезы и отрисовка сцены 3D](../Systems/Map3D.md#scene-rendering), [Экраны настроек и управления данными](../Systems/Interface.md#settings-screens) |
| [Запись и восстановление JSON](../Systems/Storage.md#json-storage) | `storage` | Подтверждение записи → [Личные метки, группы и шаблоны](../Systems/Interface.md#personal-waypoints), [Синхронизация командной карты](../Systems/Network.md#team-map-sync), [Загрузка выбранной области мира](../Systems/Network.md#area-loading) |
| [Сеансы и каталоги миров](Lifecycle.md#world-sessions) | `world` | Идентификатор мира → [Регионы 2D и их уменьшенные копии](../Systems/Map2D.md#regions-2d), [Запись мира для карты 3D](../Systems/Map3D.md#world-recording-3d), [Личные метки, группы и шаблоны](../Systems/Interface.md#personal-waypoints), [Синхронизация командной карты](../Systems/Network.md#team-map-sync) |
| [Сканирование чанков и цвета блоков](../Systems/Map2D.md#chunk-scanning) | `scanning` | Цвет и высота блока → [Регионы 2D и их уменьшенные копии](../Systems/Map2D.md#regions-2d), [Биомы и изолинии высот](../Systems/Map2D.md#biomes-and-contours), [Миникарта 3D (диорама)](../Systems/Minimap.md#minimap-3d) |
| [Регионы 2D и их уменьшенные копии](../Systems/Map2D.md#regions-2d) | `map2d` | Пиксели региона → [Биомы и изолинии высот](../Systems/Map2D.md#biomes-and-contours), [Отрисовка карты 2D](../Systems/Map2D.md#rendering-2d), [Квадратная и круглая миникарта](../Systems/Minimap.md#minimap-2d), [Экспорт PNG и веб-карты](../Systems/Map2D.md#map-export), [Синхронизация командной карты](../Systems/Network.md#team-map-sync) |
| [Биомы и изолинии высот](../Systems/Map2D.md#biomes-and-contours) | `map2d` | Изолинии высот → [Отрисовка карты 2D](../Systems/Map2D.md#rendering-2d), [Экспорт PNG и веб-карты](../Systems/Map2D.md#map-export) |
| [Отрисовка карты 2D](../Systems/Map2D.md#rendering-2d) | `rendering` | Лимит загрузки текстур → [Квадратная и круглая миникарта](../Systems/Minimap.md#minimap-2d), [Экран карты и управление камерой](../Systems/Interface.md#world-map-screen), [Экспорт PNG и веб-карты](../Systems/Map2D.md#map-export) |
| [Квадратная и круглая миникарта](../Systems/Minimap.md#minimap-2d) | `minimap` | Маска миникарты → [Экраны настроек и управления данными](../Systems/Interface.md#settings-screens), [Значки и отрисовка меток](../Systems/Interface.md#waypoint-rendering), [Игроки, мобы и предметы на карте](../Systems/Interface.md#entity-markers) |
| [Миникарта 3D (диорама)](../Systems/Minimap.md#minimap-3d) | `minimap` | Глубина диорамы → [Квадратная и круглая миникарта](../Systems/Minimap.md#minimap-2d), [Игроки, мобы и предметы на карте](../Systems/Interface.md#entity-markers) |
| [Импорт из JourneyMap](../Systems/Map2D.md#journeymap-import) | `storage.importer` | Результат импорта → [Регионы 2D и их уменьшенные копии](../Systems/Map2D.md#regions-2d), [Личные метки, группы и шаблоны](../Systems/Interface.md#personal-waypoints), [Сеансы и каталоги миров](Lifecycle.md#world-sessions) |
| [Экспорт PNG и веб-карты](../Systems/Map2D.md#map-export) | `export` | Пирамида плиток → [Галерея снимков](../Systems/Map2D.md#screenshot-gallery), [Съёмка сцены 3D для экспорта](../Systems/Map3D.md#scene-capture), веб-карта |
| [Галерея снимков](../Systems/Map2D.md#screenshot-gallery) | `ui.gallery` | Очистка снимков → [Экспорт PNG и веб-карты](../Systems/Map2D.md#map-export), [Экраны настроек и управления данными](../Systems/Interface.md#settings-screens), пользовательские файлы |
| [Запись мира для карты 3D](../Systems/Map3D.md#world-recording-3d) | `map3d.capture` | Версия снимка чанка → [Хранение чанков 3D](../Systems/Map3D.md#chunk-storage-3d), [Геометрия и уровни детализации](../Systems/Map3D.md#terrain-geometry), [Фоновая загрузка карты 3D](../Systems/Map3D.md#background-loading-3d) |
| [Хранение чанков 3D](../Systems/Map3D.md#chunk-storage-3d) | `map3d.cache` | Формат чанка → [Запись мира для карты 3D](../Systems/Map3D.md#world-recording-3d), [Геометрия и уровни детализации](../Systems/Map3D.md#terrain-geometry), [Фоновая загрузка карты 3D](../Systems/Map3D.md#background-loading-3d) |
| [Захват и кэш моделей](../Systems/Map3D.md#model-capture) | `map3d.capture` | Ключ модели → [Геометрия и уровни детализации](../Systems/Map3D.md#terrain-geometry), [Камера, срезы и отрисовка сцены 3D](../Systems/Map3D.md#scene-rendering), [Игроки, мобы и предметы на карте](../Systems/Interface.md#entity-markers) |
| [Миксины и перехват отрисовки](../Systems/Map3D.md#render-hooks) | `integration.render` | Перехват отрисовки → [Захват и кэш моделей](../Systems/Map3D.md#model-capture), [Игроки, мобы и предметы на карте](../Systems/Interface.md#entity-markers), внешние рендеры |
| [Геометрия и уровни детализации](../Systems/Map3D.md#terrain-geometry) | `map3d.geometry` | Формат геометрии → [Фоновая загрузка карты 3D](../Systems/Map3D.md#background-loading-3d), [Камера, срезы и отрисовка сцены 3D](../Systems/Map3D.md#scene-rendering), [Съёмка сцены 3D для экспорта](../Systems/Map3D.md#scene-capture) |
| [Фоновая загрузка карты 3D](../Systems/Map3D.md#background-loading-3d) | `map3d.pipeline` | Порядок заданий → [Камера, срезы и отрисовка сцены 3D](../Systems/Map3D.md#scene-rendering), [Съёмка сцены 3D для экспорта](../Systems/Map3D.md#scene-capture), [Диагностика карты 3D и тесты камеры](../Systems/Diagnostics.md#scene-diagnostics) |
| [Камера, срезы и отрисовка сцены 3D](../Systems/Map3D.md#scene-rendering) | `map3d.rendering` | Вывод сцены → [Съёмка сцены 3D для экспорта](../Systems/Map3D.md#scene-capture), [Экран карты и управление камерой](../Systems/Interface.md#world-map-screen), [Диагностика карты 3D и тесты камеры](../Systems/Diagnostics.md#scene-diagnostics) |
| [Съёмка сцены 3D для экспорта](../Systems/Map3D.md#scene-capture) | `export.scene` | Захват кадра → [Экспорт PNG и веб-карты](../Systems/Map2D.md#map-export), [Галерея снимков](../Systems/Map2D.md#screenshot-gallery) |
| [Экран карты и управление камерой](../Systems/Interface.md#world-map-screen) | `ui.map` | Обработка ввода → [Отрисовка карты 2D](../Systems/Map2D.md#rendering-2d), [Камера, срезы и отрисовка сцены 3D](../Systems/Map3D.md#scene-rendering), [Личные метки, группы и шаблоны](../Systems/Interface.md#personal-waypoints), [Загрузка выбранной области мира](../Systems/Network.md#area-loading) |
| [Экраны настроек и управления данными](../Systems/Interface.md#settings-screens) | `ui.settings` | Очистка данных → [Настройки мода](../Systems/Configuration.md#mod-settings), [Сеансы и каталоги миров](Lifecycle.md#world-sessions), [Галерея снимков](../Systems/Map2D.md#screenshot-gallery) |
| [Элементы интерфейса и темы](../Systems/Interface.md#interface-themes) | `ui.theme` | Спрайты интерфейса → [Экран карты и управление камерой](../Systems/Interface.md#world-map-screen), [Экраны настроек и управления данными](../Systems/Interface.md#settings-screens), [Личные метки, группы и шаблоны](../Systems/Interface.md#personal-waypoints) |
| [Языки, справка и обновления](../Systems/Interface.md#localization-and-help) | `ui.help` | Язык и версия → [Экран карты и управление камерой](../Systems/Interface.md#world-map-screen), [Экраны настроек и управления данными](../Systems/Interface.md#settings-screens), [Личные метки, группы и шаблоны](../Systems/Interface.md#personal-waypoints) |
| [Личные метки, группы и шаблоны](../Systems/Interface.md#personal-waypoints) | `waypoints` | Владелец и идентификатор метки → [Импорт из JourneyMap](../Systems/Map2D.md#journeymap-import), [Значки и отрисовка меток](../Systems/Interface.md#waypoint-rendering), [Командные метки и отправка в чат](../Systems/Network.md#team-waypoints), [Телепортация по карте](../Systems/Network.md#teleportation) |
| [Значки и отрисовка меток](../Systems/Interface.md#waypoint-rendering) | `waypoints.rendering` | Значок метки → [Квадратная и круглая миникарта](../Systems/Minimap.md#minimap-2d), [Экран карты и управление камерой](../Systems/Interface.md#world-map-screen), [Личные метки, группы и шаблоны](../Systems/Interface.md#personal-waypoints) |
| [Игроки, мобы и предметы на карте](../Systems/Interface.md#entity-markers) | `entities` | Отображение сущностей → [Квадратная и круглая миникарта](../Systems/Minimap.md#minimap-2d), [Камера, срезы и отрисовка сцены 3D](../Systems/Map3D.md#scene-rendering), [Выгрузка моделей и текстур мобов](../Systems/Interface.md#mob-assets-export) |
| [Выгрузка моделей и текстур мобов](../Systems/Interface.md#mob-assets-export) | `diagnostics.entities` | Выгрузка моделей → [Игроки, мобы и предметы на карте](../Systems/Interface.md#entity-markers), состояние OpenGL |
| [Сетевой протокол и службы сервера](../Systems/Network.md#network-protocol) | `network` | Идентификаторы и размеры пакетов → [Синхронизация командной карты](../Systems/Network.md#team-map-sync), [Командные метки и отправка в чат](../Systems/Network.md#team-waypoints), [Загрузка выбранной области мира](../Systems/Network.md#area-loading), [Телепортация по карте](../Systems/Network.md#teleportation), [Серверные данные о машинах](../Systems/Integrations.md#server-machine-data) |
| [Синхронизация командной карты](../Systems/Network.md#team-map-sync) | `server.team` | Состав команды → [Регионы 2D и их уменьшенные копии](../Systems/Map2D.md#regions-2d), [Командные метки и отправка в чат](../Systems/Network.md#team-waypoints), [Загрузка выбранной области мира](../Systems/Network.md#area-loading) |
| [Командные метки и отправка в чат](../Systems/Network.md#team-waypoints) | `waypoints.team` | Снимок командных меток → [Личные метки, группы и шаблоны](../Systems/Interface.md#personal-waypoints), [Значки и отрисовка меток](../Systems/Interface.md#waypoint-rendering), [Сетевой протокол и службы сервера](../Systems/Network.md#network-protocol) |
| [Загрузка выбранной области мира](../Systems/Network.md#area-loading) | `server.loading` | Границы загрузки → [Сканирование чанков и цвета блоков](../Systems/Map2D.md#chunk-scanning), [Запись мира для карты 3D](../Systems/Map3D.md#world-recording-3d), [Экран карты и управление камерой](../Systems/Interface.md#world-map-screen) |
| [Телепортация по карте](../Systems/Network.md#teleportation) | `server.teleport` | Цель телепортации → [Экран карты и управление камерой](../Systems/Interface.md#world-map-screen), [Личные метки, группы и шаблоны](../Systems/Interface.md#personal-waypoints), [Загрузка выбранной области мира](../Systems/Network.md#area-loading) |
| [Интеграции с модами и приваты](../Systems/Integrations.md#mod-overlays) | `integration.overlays` | Права внешнего мода → [Экран карты и управление камерой](../Systems/Interface.md#world-map-screen), [Значки и отрисовка меток](../Systems/Interface.md#waypoint-rendering) |
| [Ресурсы и загрязнение](../Systems/Integrations.md#resources-and-pollution) | `integration.resources` | Поле загрязнения → [Серверные данные о машинах](../Systems/Integrations.md#server-machine-data), [Экран карты и управление камерой](../Systems/Interface.md#world-map-screen), [Отрисовка карты 2D](../Systems/Map2D.md#rendering-2d) |
| [Зоны действия машин на клиенте](../Systems/Integrations.md#machine-coverage) | `integration.machines` | Границы зон → [Серверные данные о машинах](../Systems/Integrations.md#server-machine-data), [Экран карты и управление камерой](../Systems/Interface.md#world-map-screen), [Сеансы и каталоги миров](Lifecycle.md#world-sessions) |
| [Серверные данные о машинах](../Systems/Integrations.md#server-machine-data) | `server.machines` | Ответ сервера → [Сетевой протокол и службы сервера](../Systems/Network.md#network-protocol), [Ресурсы и загрязнение](../Systems/Integrations.md#resources-and-pollution), [Зоны действия машин на клиенте](../Systems/Integrations.md#machine-coverage) |
| [Замеры кадров, тиков и журнал 2D](../Systems/Diagnostics.md#frame-and-tick-metrics) | `diagnostics` | Время кадра и тика → [Сканирование чанков и цвета блоков](../Systems/Map2D.md#chunk-scanning), [Квадратная и круглая миникарта](../Systems/Minimap.md#minimap-2d), [Диагностика карты 3D и тесты камеры](../Systems/Diagnostics.md#scene-diagnostics) |
| [Диагностика карты 3D и тесты камеры](../Systems/Diagnostics.md#scene-diagnostics) | `diagnostics.scene` | Профиль сцены → [Геометрия и уровни детализации](../Systems/Map3D.md#terrain-geometry), [Фоновая загрузка карты 3D](../Systems/Map3D.md#background-loading-3d), [Камера, срезы и отрисовка сцены 3D](../Systems/Map3D.md#scene-rendering) |
| [Тестовый запуск и выбор сценария](../Systems/Diagnostics.md#test-launch) | `diagnostics.dev` | Режим запуска → [Прогон тестовой карты и отчёты](../Systems/Diagnostics.md#test-reports), [Тестовый мир и сборка мультиблоков](../Systems/Diagnostics.md#test-world), [Нагрузочные тесты чанков](../Systems/Diagnostics.md#chunk-stress-tests) |
| [Прогон тестовой карты и отчёты](../Systems/Diagnostics.md#test-reports) | `diagnostics.scenarios` | Результаты прогона → [Тестовый запуск и выбор сценария](../Systems/Diagnostics.md#test-launch), [Тестовый мир и сборка мультиблоков](../Systems/Diagnostics.md#test-world), отчёт ZIP |
| [Тестовый мир и сборка мультиблоков](../Systems/Diagnostics.md#test-world) | `diagnostics.fixtures` | Тестовая площадка → [Прогон тестовой карты и отчёты](../Systems/Diagnostics.md#test-reports), тестовый мир |
| [Нагрузочные тесты чанков](../Systems/Diagnostics.md#chunk-stress-tests) | `diagnostics.stress` | Изменение мира → [Тестовый запуск и выбор сценария](../Systems/Diagnostics.md#test-launch), [Тестовый мир и сборка мультиблоков](../Systems/Diagnostics.md#test-world), сервер |

---

[К оглавлению](../README.md) · [Все модули](../README.md#index) · [Связи](../Architecture/Dependencies.md#graph) · [Проверки](../Testing/TestMatrix.md)
