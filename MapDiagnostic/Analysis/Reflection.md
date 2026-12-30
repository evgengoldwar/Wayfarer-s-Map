# Рефлексия

[Оглавление](../README.md) · [Все модули](../README.md#index)

<a id="reflection"></a>

## Указатель прямой рефлексии

В основном наборе 30 файлов с прямым обращением к динамическому API, ещё четыре в инструментах разработки. В тестах прямых обращений по принятому критерию нет. Ссылка ведёт к одному месту использования на файл. Причины обращения и запасные варианты описаны в пункте 4 соответствующего модуля.

| Модуль | Файлов | Места использования |
|---|---:|---|
| [B9. Экран снимков и галерея](../Systems/Map2D.md#b9) | 1 | [MapPictures, строка 332](../../src/main/java/WayFarMap/client/map/export/MapPictures.java#L332) |
| [C3. Захват и повторное использование моделей](../Systems/Map3D.md#c3) | 4 | [ModelCapture, строка 77](../../src/main/java/WayFarMap/client/map/iso/ModelCapture.java#L77), [SpriteIndex, строка 88](../../src/main/java/WayFarMap/client/map/iso/SpriteIndex.java#L88), [ConnectedTextures, строка 36](../../src/main/java/WayFarMap/client/map/iso/ConnectedTextures.java#L36), [MultipartParts, строка 26](../../src/main/java/WayFarMap/client/map/iso/MultipartParts.java#L26) |
| [C4. Перехват рендера и миксины](../Systems/Map3D.md#c4) | 3 | [AngelicaFeedback, строка 47](../../src/main/java/WayFarMap/client/map/iso/AngelicaFeedback.java#L47), [TessAccess, строка 52](../../src/main/java/WayFarMap/client/map/iso/TessAccess.java#L52), [RenderPass, строка 27](../../src/main/java/WayFarMap/client/map/iso/RenderPass.java#L27) |
| [D3. Компоненты интерфейса и темы](../Systems/Interface.md#d3) | 3 | [Skin, строка 388](../../src/main/java/WayFarMap/client/gui/ui/Skin.java#L388), [Theme, строка 139](../../src/main/java/WayFarMap/client/gui/ui/Theme.java#L139), [ThemeLoader, строка 677](../../src/main/java/WayFarMap/client/gui/ui/ThemeLoader.java#L677) |
| [D4. Языки, справка и обновления](../Systems/Interface.md#d4) | 1 | [GuiAbout, строка 509](../../src/main/java/WayFarMap/client/gui/GuiAbout.java#L509) |
| [D7. Игроки, мобы и предметы на карте](../Systems/Interface.md#d7) | 2 | [EntityIcons, строка 139](../../src/main/java/WayFarMap/client/EntityIcons.java#L139), [MobIcons, строка 241](../../src/main/java/WayFarMap/client/MobIcons.java#L241) |
| [D8. Выгрузка моделей и текстур мобов](../Systems/Interface.md#d8) | 2 | [MobIconDump, строка 1012](../../src/main/java/WayFarMap/client/MobIconDump.java#L1012), [MobTextureDump, строка 668](../../src/main/java/WayFarMap/client/MobTextureDump.java#L668) |
| [E4. Загрузка выбранной области мира](../Systems/Network.md#e4) | 1 | [ChunkLoadServer, строка 1303](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L1303) |
| [E5. Телепортация по карте](../Systems/Network.md#e5) | 1 | [Teleport, строка 240](../../src/main/java/WayFarMap/client/Teleport.java#L240) |
| [E6. Обнаружение модов, приваты и служебные слои](../Systems/Integrations.md#e6) | 2 | [Mods, строка 275](../../src/main/java/WayFarMap/client/integration/Mods.java#L275), [PowerfailLayer, строка 60](../../src/main/java/WayFarMap/client/integration/PowerfailLayer.java#L60) |
| [E7. Ресурсы и загрязнение](../Systems/Integrations.md#e7) | 2 | [PollutionLayer, строка 159](../../src/main/java/WayFarMap/client/integration/PollutionLayer.java#L159), [GtPollution, строка 45](../../src/main/java/WayFarMap/share/GtPollution.java#L45) |
| [E9. Серверные данные о машинах](../Systems/Integrations.md#e9) | 6 | [Ae2Wireless, строка 140](../../src/main/java/WayFarMap/share/Ae2Wireless.java#L140), [Chargers, строка 60](../../src/main/java/WayFarMap/share/Chargers.java#L60), [DroneCentres, строка 54](../../src/main/java/WayFarMap/share/DroneCentres.java#L54), [FlightZones, строка 70](../../src/main/java/WayFarMap/share/FlightZones.java#L70), [GtMeta, строка 29](../../src/main/java/WayFarMap/share/GtMeta.java#L29), [MobGuards, строка 66](../../src/main/java/WayFarMap/share/MobGuards.java#L66) |
| [F2. Диагностика 3D и испытания камеры](../Systems/Diagnostics.md#f2) | 1 | [FreeViewDiagnostics, строка 495](../../src/main/java/WayFarMap/client/map/iso/FreeViewDiagnostics.java#L495) |
| [F3. Запуск среды разработки и выбор сценария](../Systems/Diagnostics.md#f3) | 1 | [Development, строка 17](../../src/main/java/WayFarMap/Development.java#L17) |
| [F4. Прогон тестовой карты и сохранение результатов](../Systems/Diagnostics.md#f4) | 1 | [AllBlocksTest, строка 794](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L794) |
| [F5. Тестовый мир и сборка мультиблоков](../Systems/Diagnostics.md#f5) | 2 | [AllBlocksWorld, строка 239](../../src/dev/java/WayFarMap/share/AllBlocksWorld.java#L239), [ModMultiblocks, строка 402](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L402) |
| [F6. Нагрузочные испытания чанков](../Systems/Diagnostics.md#f6) | 1 | [StressTools, строка 125](../../src/dev/java/WayFarMap/share/StressTools.java#L125) |

[К списку модулей](../README.md#index) · [К методике](../Architecture/CurrentArchitecture.md#method) · [К приоритетным проверкам](../Roadmap/CriticalIssues.md#risks)

## Как проверить динамическую доступность

| Механизм | Что может измениться | Проверка на полной сборке |
|---|---|---|
| Поиск классов модов и методов машин E6–E9 | Мод отсутствует, сигнатура изменилась или объявление доступно только на одной стороне | Проверить отсутствие мода, поддерживаемую версию и несовпадающий вариант. Отключается только недоступная функция. Убедиться, что очередь этой функции не растёт |
| Поля движка и доступ к модели C3/C4, D7 | В среде разработки и в обфусцированном клиенте применяются разные имена. Миксин может менять доступную реализацию | Зафиксировать версию, выбранное имя и первый успешный доступ. Повторить на собранном JAR с тем же ресурсным пакетом |
| Запуск F3–F6 | Тестовых классов в обычной сборке может не быть. Некоторые методы вызываются по строке | Проверить запуск обычного артефакта при обоих значениях файла режима. В dev проверить вызов [applyTestView](../../src/main/java/WayFarMap/client/gui/GuiWorldMap.java#L95) из [AllBlocksTest L2086](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L2086) |
| Внешняя служба интерфейса B9 | Среда без рабочего стола, отсутствующий системный API или отказ буфера обмена | Возвращать ошибку действия пользователю, не прерывать работу окна и обработку файлов |

При переходе на адаптер хранить отдельно обнаружение возможности, выбор сигнатуры и выполнение. Ошибку поиска разрешается кэшировать на срок действия окружения. Исключение из доступного метода требует диагностики исходной причины. Кэш результата вызова, удерживающий мир или игрока, должен очищаться вместе с сеансом. Прямые обращения выше учитываются по Java-файлам. Инъекции и ссылки из ресурсов требуют отдельной проверки.

См. [матрицу интеграций](../Systems/Integrations.md), [поиск кода без вызовов](CodeQuality.md) и [перехват графики](../Systems/Map3D.md).

---

[К оглавлению](../README.md) · [Все модули](../README.md#index) · [Связи](../Architecture/Dependencies.md#graph) · [Проверки](../Testing/TestMatrix.md)
