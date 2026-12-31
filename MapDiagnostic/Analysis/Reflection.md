# Рефлексия

[Оглавление](../README.md) · [Все модули](../README.md#index)

<a id="reflection"></a>

## Указатель прямой рефлексии

В основном наборе 30 файлов с прямым обращением к динамическому API, ещё четыре в инструментах разработки. В тестах прямых обращений по принятому критерию нет. Ссылка ведёт к одному месту использования на файл. Причины обращения и запасные варианты описаны в пункте 4 соответствующего модуля.

| Модуль | Файлов | Места использования |
|---|---:|---|
| [Галерея снимков](../Systems/Map2D.md#screenshot-gallery) | 1 | [MapPictures, строка 332](../../src/main/java/WayFarMap/client/map/export/MapPictures.java#L332) |
| [Захват и кэш моделей](../Systems/Map3D.md#model-capture) | 4 | [ModelCapture, строка 77](../../src/main/java/WayFarMap/client/map/iso/ModelCapture.java#L77), [SpriteIndex, строка 88](../../src/main/java/WayFarMap/client/map/iso/SpriteIndex.java#L88), [ConnectedTextures, строка 36](../../src/main/java/WayFarMap/client/map/iso/ConnectedTextures.java#L36), [MultipartParts, строка 26](../../src/main/java/WayFarMap/client/map/iso/MultipartParts.java#L26) |
| [Миксины и перехват отрисовки](../Systems/Map3D.md#render-hooks) | 3 | [AngelicaFeedback, строка 47](../../src/main/java/WayFarMap/client/map/iso/AngelicaFeedback.java#L47), [TessAccess, строка 52](../../src/main/java/WayFarMap/client/map/iso/TessAccess.java#L52), [RenderPass, строка 27](../../src/main/java/WayFarMap/client/map/iso/RenderPass.java#L27) |
| [Элементы интерфейса и темы](../Systems/Interface.md#interface-themes) | 3 | [Skin, строка 388](../../src/main/java/WayFarMap/client/gui/ui/Skin.java#L388), [Theme, строка 139](../../src/main/java/WayFarMap/client/gui/ui/Theme.java#L139), [ThemeLoader, строка 677](../../src/main/java/WayFarMap/client/gui/ui/ThemeLoader.java#L677) |
| [Языки, справка и обновления](../Systems/Interface.md#localization-and-help) | 1 | [GuiAbout, строка 509](../../src/main/java/WayFarMap/client/gui/GuiAbout.java#L509) |
| [Игроки, мобы и предметы на карте](../Systems/Interface.md#entity-markers) | 2 | [EntityIcons, строка 139](../../src/main/java/WayFarMap/client/EntityIcons.java#L139), [MobIcons, строка 241](../../src/main/java/WayFarMap/client/MobIcons.java#L241) |
| [Выгрузка моделей и текстур мобов](../Systems/Interface.md#mob-assets-export) | 2 | [MobIconDump, строка 1012](../../src/main/java/WayFarMap/client/MobIconDump.java#L1012), [MobTextureDump, строка 668](../../src/main/java/WayFarMap/client/MobTextureDump.java#L668) |
| [Загрузка выбранной области мира](../Systems/Network.md#area-loading) | 1 | [ChunkLoadServer, строка 1303](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L1303) |
| [Телепортация по карте](../Systems/Network.md#teleportation) | 1 | [Teleport, строка 240](../../src/main/java/WayFarMap/client/Teleport.java#L240) |
| [Интеграции с модами и приваты](../Systems/Integrations.md#mod-overlays) | 2 | [Mods, строка 275](../../src/main/java/WayFarMap/client/integration/Mods.java#L275), [PowerfailLayer, строка 60](../../src/main/java/WayFarMap/client/integration/PowerfailLayer.java#L60) |
| [Ресурсы и загрязнение](../Systems/Integrations.md#resources-and-pollution) | 2 | [PollutionLayer, строка 159](../../src/main/java/WayFarMap/client/integration/PollutionLayer.java#L159), [GtPollution, строка 45](../../src/main/java/WayFarMap/share/GtPollution.java#L45) |
| [Серверные данные о машинах](../Systems/Integrations.md#server-machine-data) | 6 | [Ae2Wireless, строка 140](../../src/main/java/WayFarMap/share/Ae2Wireless.java#L140), [Chargers, строка 60](../../src/main/java/WayFarMap/share/Chargers.java#L60), [DroneCentres, строка 54](../../src/main/java/WayFarMap/share/DroneCentres.java#L54), [FlightZones, строка 70](../../src/main/java/WayFarMap/share/FlightZones.java#L70), [GtMeta, строка 29](../../src/main/java/WayFarMap/share/GtMeta.java#L29), [MobGuards, строка 66](../../src/main/java/WayFarMap/share/MobGuards.java#L66) |
| [Диагностика карты 3D и тесты камеры](../Systems/Diagnostics.md#scene-diagnostics) | 1 | [FreeViewDiagnostics, строка 495](../../src/main/java/WayFarMap/client/map/iso/FreeViewDiagnostics.java#L495) |
| [Тестовый запуск и выбор сценария](../Systems/Diagnostics.md#test-launch) | 1 | [Development, строка 17](../../src/main/java/WayFarMap/Development.java#L17) |
| [Прогон тестовой карты и отчёты](../Systems/Diagnostics.md#test-reports) | 1 | [AllBlocksTest, строка 794](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L794) |
| [Тестовый мир и сборка мультиблоков](../Systems/Diagnostics.md#test-world) | 2 | [AllBlocksWorld, строка 239](../../src/dev/java/WayFarMap/share/AllBlocksWorld.java#L239), [ModMultiblocks, строка 402](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L402) |
| [Нагрузочные тесты чанков](../Systems/Diagnostics.md#chunk-stress-tests) | 1 | [StressTools, строка 125](../../src/dev/java/WayFarMap/share/StressTools.java#L125) |

[К списку модулей](../README.md#index) · [К методике](../Architecture/CurrentArchitecture.md#method) · [К приоритетным проверкам](../Roadmap/CriticalIssues.md#risks)

## Как проверить динамическую доступность

| Механизм | Что может измениться | Проверка на полной сборке |
|---|---|---|
| Поиск классов модов и методов машин в [интеграциях](../README.md#multiplayer-and-integrations) | Мод отсутствует, сигнатура изменилась или объявление доступно только на одной стороне | Проверить отсутствие мода, поддерживаемую версию и несовпадающий вариант. Отключается только недоступная функция. Убедиться, что очередь этой функции не растёт |
| Доступ к полям движка при [захвате моделей](../Systems/Map3D.md#model-capture), [перехвате отрисовки](../Systems/Map3D.md#render-hooks) и [выводе мобов](../Systems/Interface.md#entity-markers) | В среде разработки и в обфусцированном клиенте применяются разные имена. Миксин может менять доступную реализацию | Зафиксировать версию, выбранное имя и первый успешный доступ. Повторить на собранном JAR с тем же ресурсным пакетом |
| Загрузка [тестового режима](../Systems/Diagnostics.md#test-launch), [сценариев](../Systems/Diagnostics.md#test-reports), [мира](../Systems/Diagnostics.md#test-world) и [нагрузочных тестов](../Systems/Diagnostics.md#chunk-stress-tests) | Тестовых классов в обычной сборке может не быть. Некоторые методы вызываются по строке | Проверить запуск обычного артефакта при обоих значениях файла режима. В dev проверить вызов [applyTestView](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L95) из [AllBlocksTest L2086](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L2086) |
| Доступ к буферу обмена из [галереи](../Systems/Map2D.md#screenshot-gallery) | Среда без рабочего стола, отсутствующий системный API или отказ буфера обмена | Возвращать ошибку действия пользователю, не прерывать работу окна и обработку файлов |

При переходе на адаптер хранить отдельно обнаружение возможности, выбор сигнатуры и выполнение. Ошибку поиска разрешается кэшировать на срок действия окружения. Исключение из доступного метода требует диагностики исходной причины. Кэш результата вызова, удерживающий мир или игрока, должен очищаться вместе с сеансом. Прямые обращения выше учитываются по Java-файлам. Инъекции и ссылки из ресурсов требуют отдельной проверки.

См. [матрицу интеграций](../Systems/Integrations.md), [поиск кода без вызовов](CodeQuality.md) и [перехват графики](../Systems/Map3D.md).

---

[К оглавлению](../README.md) · [Все модули](../README.md#index) · [Связи](../Architecture/Dependencies.md#graph) · [Проверки](../Testing/TestMatrix.md)
