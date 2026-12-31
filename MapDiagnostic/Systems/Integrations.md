# Интеграции и совместимость

[Оглавление](../README.md) · [Сетевой протокол](Network.md) · [Жизненный цикл](../Architecture/Lifecycle.md)

**Модули** · [Интеграции с модами и приваты](#mod-overlays) · [Ресурсы и загрязнение](#resources-and-pollution) · [Зоны действия машин на клиенте](#machine-coverage) · [Серверные данные о машинах](#server-machine-data)

Матрица описывает код `db30656`. Версия в колонке сборки показывает, на какой API ссылается Gradle. Цифра в тексте предупреждения служит ориентиром для игрока. Ни одна из них сама по себе не подтверждает совместимость с конкретной сборкой GTNH. В таблицах указаны условия и последствия, видимые в исходниках. Последняя колонка задаёт проверки на отдельной копии мира. Игровые сценарии здесь не запускались.

У карты есть три разных способа получить сведения о модах. Ресурсы, узлы и часть машин она видит в клиентском мире или кэше другого мода. Приват и статистика Opis идут по собственным каналам этих модов. Серверный WayFarMap дополнительно сообщает команду, доступные точки AE2, состояние машин и загрязнение. Зависимости и права у этих путей проверяются отдельно. Например, отсутствие Navigator исключает управление чанками через карту, но сервер с ServerUtilities по-прежнему может определять команду.

## Платформа и зависимости сборки

[Аннотация FML](../../src/main/java/WayFarMap/WayFarMap.java#L15) принимает Minecraft `[1.7.10]` и удалённую версию `*`. [Шаблон метаданных](../../src/main/resources/mcmod.info#L16) оставляет списки зависимостей пустыми и отключает их использование. Для удалённой стороны работают собственные условия [протокола](Network.md). Для библиотек, которые JVM связывает напрямую, отсутствие класса может остановить загрузку соответствующего кода.

| Компонент и версия | Кто использует и где проходит граница отказа | Как проверить |
|---|---|---|
| Minecraft 1.7.10, Forge 10.13.4.1614, FML, MCP stable 12 | [Параметры](../../gradle.properties#L24) задают окружение компиляции. FML вызывает [события](../../src/main/java/WayFarMap/WayFarMap.java#L29), Forge поставляет шины, клиентские и серверные классы. Несовместимый Minecraft отсекается при загрузке. Версия Forge здесь задана для сборки. | Загрузить клиент и выделенный сервер, записать фактические версии из журнала, войти в мир. Повторить с картой только на клиенте. |
| Mixin `minVersion = 0.8.5-GTNH`, ASM, LaunchWrapper, GTNHMixins | [Ранний](../../src/main/resources/mixins.wayfarmap.json#L2) и [поздний](../../src/main/resources/mixins.wayfarmap.late.json#L2) конфиги содержат `required = true` и `JAVA_8`. [EarlyMixins](../../src/main/java/WayFarMap/mixinplugin/EarlyMixins.java#L32) реализует `IMixinConfigPlugin`, [LateMixins](../../src/main/java/WayFarMap/mixinplugin/LateMixins.java#L13) использует `@LateMixin` и `ILateMixinLoader`. [Настройка](../../gradle.properties#L171) описывает автоматическую зависимость от UniMixins при публикации. Версия дистрибутива UniMixins здесь не указана. Ошибка преобразования класса возможна до вызова защиты слоёв. | Проверить в журнале применение клиентских преобразований, доступность refmap и отсутствие загрузки клиентских целей на выделенном сервере. Сверить версию самого Mixin с конфигами. |
| Netty, Gson и Log4j, собственных ограничений версий в `dependencies.gradle` нет | [ShareNetwork](../../src/main/java/WayFarMap/share/ShareNetwork.java#L36) использует `ByteBuf`, [Teleport](../../src/main/java/WayFarMap/client/Teleport.java#L251) использует конвейер Netty. [JsonFile](../../src/main/java/WayFarMap/io/JsonFile.java#L1) и [UpdateChecker](../../src/main/java/WayFarMap/client/UpdateChecker.java#L120) используют Gson. [WayFarMap](../../src/main/java/WayFarMap/WayFarMap.java#L24) получает логгер через Log4j. Подмена библиотек с другим API может сорвать загрузку классов. Обработка ошибок данных зависит от читателя. | Проверить вход и обмен с сервером, сохранение и чтение JSON, видимость предупреждения на повреждённой копии данных. Зафиксировать версии JAR из запуска. |
| LWJGL 2, OpenGL и графические классы Minecraft | Клиент напрямую обращается к `GL11` и Tessellator. [Перехват отрисовки](../../src/main/java/WayFarMap/mixins/early/MixinTessellatorCapture.java#L17) и [работа с текстурами](../../src/main/java/WayFarMap/mixins/early/MixinTextureManager.java#L17) входят в ранний набор. [RenderPass](../../src/main/java/WayFarMap/client/map/iso/RenderPass.java#L21) отдельно ищет поля целого типа `worldRenderPass` и `renderPass` у `ForgeHooksClient`. Если поля недоступны, чтение даёт −1, запись пропускается. | Снять один полупрозрачный блок и одну модель с отдельным рендерером. Сопоставить слои в игре и на карте, проверить строку `Forge block render pass` и следующий кадр обычного мира. |
| [Gradle 9.3.1](../../gradle/wrapper/gradle-wrapper.properties#L3), GTNH settings convention 2.0.20, Jabel, JDK 25 для сборки | [Плагин](../../settings.gradle.kts#L20), [режим Jabel для Java 8](../../gradle.properties#L42), [наборы исходников](../../build.gradle.kts#L6) и [инструкция проекта](../../README.md#L196). Ошибка разрешения плагина останавливает сборку до проверки игровых API. | Сверить `./gradlew --version` и `.java-version`, запустить `./gradlew test` и `./gradlew build`, проверить состав итогового JAR. |
| JUnit Jupiter 5.12.2, JUnit Platform launcher 1.12.2 | [Только тесты](../../dependencies.gradle#L37). [Набор dev](../../build.gradle.kts#L20) добавляется при специальных свойствах запуска. [Дополнительный MixinTileEntity](../../src/main/java/WayFarMap/mixinplugin/EarlyMixins.java#L95) требует клиента, `wayfarmap.3dMapTest=true` или `file` и наличия байткода. | Выполнить тесты и сравнить обычный запуск с отдельным прогоном `./gradlew -Dwayfarmap.3dMapTest=true runClient`. В обычной игре проверочный перехват не должен срабатывать. |

[Конфигурации зависимостей](../../dependencies.gradle#L36) отделяют `devOnlyNonPublishable`, доступные для компиляции и запуска в среде разработки, от `compileOnly`, для которых в файле отключены транзитивные зависимости. Первые не публикуются как зависимости артефакта. Вторые сами по себе не обеспечивают наличия мода даже при `runClient`. Для воспроизведения теста нужно записать фактический состав каталога `mods` и версии транзитивных зависимостей. Упаковка через `shadowCompile` [выключена](../../gradle.properties#L133).

## Как принимается решение о загрузке

1. [ClientProxy.init](../../src/main/java/WayFarMap/ClientProxy.java#L48) регистрирует слушателей на физическом клиенте. Методам [Mods](../../src/main/java/WayFarMap/client/integration/Mods.java#L44) передаются точные идентификаторы FML, включая регистр. Часть результатов запоминается при первом обращении. Отдельно проверяются графические перехваты и серверные службы.
2. [Проверка API](../../src/main/java/WayFarMap/client/integration/Mods.java#L264) вызывает `Class.forName(..., false, ...)`. Для поля проверяется публичное имя. Для большинства методов достаточно любого публичного метода с таким именем. Для одного аргумента метода или конструктора сравнивается простое имя класса. Тип результата и полное имя параметра могут отличаться. Строка `minVersion` используется только для журнала.
3. [Mods.draw](../../src/main/java/WayFarMap/client/integration/Mods.java#L190) при исключении пытается завершить текущую пачку Tessellator, включает `GL_TEXTURE_2D`, возвращает белый цвет и помечает слой неисправным. [Mods.get](../../src/main/java/WayFarMap/client/integration/Mods.java#L202) возвращает `null`. [Mods.fail](../../src/main/java/WayFarMap/client/integration/Mods.java#L212) различает 11 значений `Addon` и один раз записывает ошибку каждого типа. Повторное подключение не сбрасывает эти статические флаги. [WorldCleanup](../../src/main/java/WayFarMap/client/WorldCleanup.java#L51) очищает данные мира.
4. Защита действует в обёрнутых вызовах. В частности, [регистрация ClaimsLayer](../../src/main/java/WayFarMap/ClientProxy.java#L83), [регистрация OpisLayer](../../src/main/java/WayFarMap/ClientProxy.java#L109) и преобразование классов выполняются отдельно. **Риск, требующий проверки** — библиотека с подходящим именем метода, но изменённым дескриптором может пройти предварительную проверку и вызвать `LinkageError` при фактической связи. Для диагностики сохранить первую ошибку и стек до следующего запуска.

## Клиентские данные и каналы других модов

| Мод, сборка и детектор | Что карта читает или меняет | Поведение без поддержки | Как проверить |
|---|---|---|---|
| VisualProspecting GTNH [1.5.41 dev](../../dependencies.gradle#L42), `visualprospecting`. [Подсказка 1.5.32](../../src/main/java/WayFarMap/client/integration/Mods.java#L151) | Проверяются `UndergroundFluidLocation.getColor`, `OreVeinLocation.getIconFromPrimaryOre`, `DimensionStoneBackground.getBackgroundIcon` и `Utils.getItemFilter`. Из `ClientCache.instance` берутся [жилы](../../src/main/java/WayFarMap/client/integration/ProspectingLayer.java#L197) и [подземные жидкости](../../src/main/java/WayFarMap/client/integration/ProspectingLayer.java#L306). Доступны [пометка об истощении](../../src/main/java/WayFarMap/client/integration/ProspectingLayer.java#L813) и отслеживание. | Отсутствие API скрывает оба слоя. Ошибка отдельной записи при создании представления позволяет пропустить её. [Сообщения](../../src/main/java/WayFarMap/client/integration/ProspectingLayer.java#L384) ограничены по виду ошибки. | Открыть разведанные жилу и жидкость, сменить измерение, проверить подсказки, отслеживание и истощение на копии. Сопоставить с собственным списком VP. |
| NEI, Navigator и GT5-Unofficial у VP. [Транзитивные зависимости](../../dependencies.gradle#L41), точные версии здесь не заданы | [Поиск VP](../../src/main/java/WayFarMap/client/integration/ProspectingLayer.java#L144) при пустой строке берёт `getNEISearchPattern` и `getNEISearchItemFilter`, при непустой передаёт собственный фильтр через `Utils` в `VeinTypeCaching`. Отдельной проверки ID NEI в этом пути нет. | Ошибка подсветки перехватывается локально. Отсутствие обязательной для самого VP библиотеки может помешать загрузке VP ещё на этапе FML. | Сопоставить поиск по фильтру NEI, собственный запрос и очистку поля на одной жиле. Для другой сборки повторить с её штатными зависимостями. |
| ServerUtilities [2.4.13 dev](../../dependencies.gradle#L44) и Navigator, `serverutilities` + `navigator`. [Подсказка 2.2.31](../../src/main/java/WayFarMap/client/integration/Mods.java#L44) | Проверяется `MessageNavigatorValidateKnown(LongList)`. [Слушатель](../../src/main/java/WayFarMap/client/integration/ClaimsLayer.java#L73) работает с `NavigatorIntegration.CLAIMS`. [Опрос](../../src/main/java/WayFarMap/client/integration/ClaimsLayer.java#L105) видимой области каждые 2 с, счётчиков каждые 5 с, известных чанков каждые 10 с порциями до 2 000. [Изменения](../../src/main/java/WayFarMap/client/integration/ClaimsLayer.java#L423) идут через `MessageClaimedChunksModify`, совместное действие посылает `UNLOAD` перед `UNCLAIM`. | Без пары модов и конструктора слой недоступен. Клиент сразу обновляет картинку, окончательный результат определяет SU. [Временное скрытие](../../src/main/java/WayFarMap/client/integration/ClaimsLayer.java#L152) снятого привата зависит от возраста записи и ответа. | Выделить тестовый чанк. Проверить захват, загрузку, снятие обеих отметок и обновление у второго игрока. Повторить с отказом в правах и без Navigator. Проверить итог после повторного входа. |
| GTNHLib без прямой версии, [fastutil 8.5.18 dev](../../dependencies.gradle#L45) | [ClaimsLayer](../../src/main/java/WayFarMap/client/integration/ClaimsLayer.java#L117) напрямую использует `CoordinatePacker.pack`, `LongList` и `LongArrayList`. Отдельного теста совместимости этих классов в `Mods` нет. | Если слой не выбран, этот путь валидации не используется. При смене сигнатуры возможна ошибка при связывании. | На большой тестовой территории проверить разбиение списка на границе 2 000 и отсутствие ошибок типов. Сверить сборки клиента и сервера SU. |
| TCNodeTracker [1.4.6 dev](../../dependencies.gradle#L47) и Thaumcraft [1.7.10-4.2.3.5 dev](../../dependencies.gradle#L48), [`tcnodetracker` + `Thaumcraft`](../../src/main/java/WayFarMap/client/integration/Mods.java#L61) | [Клиентский список](../../src/main/java/WayFarMap/client/integration/ThaumcraftNodes.java#L116) `TCNodeTracker.nodelist`, распознавание [Aspect](../../src/main/java/WayFarMap/client/integration/ThaumcraftNodes.java#L73) и [отслеживание](../../src/main/java/WayFarMap/client/integration/ThaumcraftNodes.java#L367). [Удаление](../../src/main/java/WayFarMap/client/integration/ThaumcraftNodes.java#L433) при `isNavigatorLoaded` и [наличии deleteNode(NodeList)](../../src/main/java/WayFarMap/client/integration/Mods.java#L141) идёт через `ThaumcraftNodeLayerManager`. | Без одного мода слой не включается, при пустом источнике нет узлов. На старом API или без Navigator запись удаляется непосредственно из списка и вызывается `JsonUtils.writeJson()`. Это меняет данные трекера. | На резервной копии выбрать два узла в разных измерениях. Проверить аспекты и снятие отслеживания. Удалить один, перезайти и сравнить списки карты, трекера и Navigator для обеих ветвей. |
| Opis [1.4.12-mapless compileOnly](../../dependencies.gradle#L55), [`Opis` и `Message.LIST_TIMING_CHUNK_DIM`](../../src/main/java/WayFarMap/client/integration/Mods.java#L107). Та же версия указана в предупреждении | [MessageHandlerRegistrar](../../src/main/java/WayFarMap/client/integration/OpisLayer.java#L78) принимает статистику и части списка загруженных чанков. [Запросы](../../src/main/java/WayFarMap/client/integration/OpisLayer.java#L299) отправляет `PacketManager`. [Проверка доступа](../../src/main/java/WayFarMap/client/integration/OpisLayer.java#L91) использует ответ на запрос списка для `Integer.MIN_VALUE`. [Телепортация Opis](../../src/main/java/WayFarMap/client/integration/OpisLayer.java#L455) использует отдельное сообщение. | Нет поля — нет слоя. При отсутствии ответа [более 20 с](../../src/main/java/WayFarMap/client/integration/OpisLayer.java#L38) доступ сбрасывается. Опрос при отсутствии прав раз в 15 с, перепроверка после паузы не короче 60 с и двух интервалов `opisRefresh`. Таймаут не позволяет отличить отказ сервера от задержки. | С правами и без них сравнить видимость времени тика и загруженных чанков. Дождаться обновления после изменения прав. Сверить набор чанков после смены измерения и завершения сбора Opis. |

## Серверные команды и покрытие AE2

| Мод, сборка и детектор | Что карта читает или меняет | Поведение без поддержки | Как проверить |
|---|---|---|---|
| ServerUtilities 2.4.13 dev. Серверный [TeamMapServer](../../src/main/java/WayFarMap/share/TeamMapServer.java#L77) проверяет только `serverutilities` | [SuTeams](../../src/main/java/WayFarMap/share/SuTeams.java#L32) ищет игрока через `Universe.getNullable()`, проверяет `hasTeam` и `isValid`, использует `getUIDCode`, `getOnlineMembers` и `getMembers`. Даже при [shareMapWithEveryone](../../src/main/java/WayFarMap/share/TeamMapServer.java#L409) службе нужен SU. Общая группа относится к картографии. Для точек и позиций сохраняются командные ограничения. | Отсутствие SU выключает службу. `RuntimeException` и `LinkageError` в обращениях к SU дают `null` или пустой список, предупреждение не чаще раза в минуту. При неизвестном составе [очистка точек](../../src/main/java/WayFarMap/share/TeamWaypointServer.java#L139) пропускается. Для [прав на /tp](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L711) используется перечень команд сервера, а [доступ к wf](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L686) проверяется отдельно. | Два игрока одной команды и один посторонний. Сравнить карту, позиции и точки до и после смены команды. Повторить с общей картой и без Navigator. Проверить, что при временной недоступности сведений о команде прежние точки остаются на диске. |
| Applied Energistics 2 Unofficial [rv3-beta-1040-GTNH compileOnly](../../dependencies.gradle#L53). Клиент [`appliedenergistics2`, подсказка rv3](../../src/main/java/WayFarMap/client/integration/Mods.java#L72) | Нужны `ContainerWireless.getRange`, `AEBaseContainer.getTileEntity`, `TileWireless.isActive`. [Ae2WirelessClient](../../src/main/java/WayFarMap/client/integration/Ae2WirelessClient.java#L33) делит полученную из открытого контейнера дальность на 10. Пока её нет, берётся `AEConfig.instance.wireless_getMaxRange(0)`. [WirelessLayer](../../src/main/java/WayFarMap/client/integration/WirelessLayer.java#L31) хранит наблюдения в `ae2_wireless.json`. | Не прошёл тест API — клиентский слой отключён. Без серверного ответа видны обнаруженные клиентом точки разных владельцев, неизвестный радиус без ускорителей отмечен серым. | Поставить точку, открыть её окно, изменить число ускорителей, питание и канал. Сравнить радиус до и после открытия окна, затем после повторного входа. |
| AE2 на сервере, [`appliedenergistics2`](../../src/main/java/WayFarMap/share/WirelessServer.java#L36) и [Hello ≥ 4](../../src/main/java/WayFarMap/share/WirelessServer.java#L62) | [Ae2Wireless.collect](../../src/main/java/WayFarMap/share/Ae2Wireless.java#L39) ищет через `AEApi` терминалы игрока, по ключу находит станцию, узел и `IGrid`, собирает `IWirelessAccessPoint` для `TileWireless`. Повторяющиеся сети и точки исключаются. [Отправка](../../src/main/java/WayFarMap/share/WirelessServer.java#L107) при первом ответе и изменениях, проход раз в 40 тиков. SU здесь не нужен. | Неизвестный ключ или отсутствующий узел не дают сеть. [Комментарий](../../src/main/java/WayFarMap/share/Ae2Wireless.java#L103) связывает `hasInfinityRange` с rv3-beta-754. При `LinkageError` возвращается `false`. [Ошибка всего обновления](../../src/main/java/WayFarMap/share/WirelessServer.java#L97) останавливает службу AE2 до [stop](../../src/main/java/WayFarMap/share/WirelessServer.java#L53). | Взять непривязанный терминал, затем два терминала одной сети. Сравнить наборы точек с отдельным игроком, добавить карту бесконечной дальности, выгрузить чанк и переподключиться. |
| Baubles, версия не задана. [Поиск класса без проверки ID](../../src/main/java/WayFarMap/share/Ae2Wireless.java#L136) | Сервер при первом обращении ищет `baubles.api.BaublesApi.getBaubles(EntityPlayer)`. При результате типа `IInventory` просматривает дополнительные слоты [после основного инвентаря](../../src/main/java/WayFarMap/share/Ae2Wireless.java#L112). | Нет метода, другой тип результата или ошибка вызова — дополнительные слоты пропускаются. | Проверить один и тот же поддерживаемый терминал сначала в основном инвентаре, затем в дополнительном слоте. Убрать терминал из инвентаря и дополнительных слотов, сверить пустой ответ. |

Полученный пустой список AE2 сообщает, что сервер ответил и подходящих точек нет. Отсутствие ответа оставляет клиентскую оценку. При расхождении сначала установить, какой из этих режимов включён. [Маршрутизация](../../src/main/java/WayFarMap/ClientProxy.java#L195) проверяет доступность AE2 у клиента независимо от ответа сервера.

## Машины и зоны действия

[MachineScanner](../../src/main/java/WayFarMap/client/integration/MachineScanner.java#L130) за один проход обходит квадрат в загруженной части мира. Радиус в чанках равен `min(32, max(12, renderDistanceChunks) + 2)`. Работа делится примерно на [20 тиков](../../src/main/java/WayFarMap/client/integration/MachineScanner.java#L37). Для каждого действительного `TileEntity` общее обращение [GtMeta.of](../../src/main/java/WayFarMap/share/GtMeta.java#L22) ищет `getMetaTileEntity` и кэширует результат поиска по классу. Если результат пока пуст, [isPending](../../src/main/java/WayFarMap/share/GtMeta.java#L39) позволяет отложить удаление точки, например [для центра дронов](../../src/main/java/WayFarMap/client/integration/DronesLayer.java#L99).

[CoverageLayer](../../src/main/java/WayFarMap/client/integration/CoverageLayer.java#L69) при входе читает JSON каталога карты, [отправляет снимок на сохранение](../../src/main/java/WayFarMap/client/integration/CoverageLayer.java#L119) при изменениях и при выходе очищает состояние сеанса. Четыре файла относятся к `ChargersLayer`, `DronesLayer`, `GuardsLayer` и `FlightLayer` — `chargers.json`, `drones.json`, `guards.json`, `flight.json`. Повторная загрузка снимка не доказывает текущее наличие машины в незагруженном чанке.

[MachineServer](../../src/main/java/WayFarMap/share/MachineServer.java#L41) запускается при обнаружении хотя бы одного поддерживаемого серверного источника. После [Hello ≥ 5](../../src/main/java/WayFarMap/share/MachineServer.java#L82) отправляет [пустые MachineList](../../src/main/java/WayFarMap/share/MachineServer.java#L107) для доступных слоёв. [MachineCoverage](../../src/main/java/WayFarMap/client/integration/MachineCoverage.java#L40) при первом ответе и затем по окончании прохода посылает изменившуюся выборку [до 256 мест](../../src/main/java/WayFarMap/share/ShareNetwork.java#L1031), отдавая предпочтение [ближайшим в текущем измерении](../../src/main/java/WayFarMap/client/integration/NearbyMachines.java#L20). Сервер [проверяет наличие чанка](../../src/main/java/WayFarMap/share/MachineServer.java#L358). [Период опроса](../../src/main/java/WayFarMap/share/MachineServer.java#L137) до 40 тиков, новый запрос и срок обновления могут вызвать более раннюю обработку. [Повтор неизменённого ответа](../../src/main/java/WayFarMap/share/MachineServer.java#L274) запланирован через 3 с. Локальная оценка не перезаписывает данные, полученные [менее 5 с назад](../../src/main/java/WayFarMap/client/integration/MachineCoverage.java#L16).

Для перечисленных ниже механизмов точных версий в `dependencies.gradle` нет, кроме общей зависимости на Thaumcraft. Сборка использует GT5-Unofficial транзитивно. Два механизма одного мода могут работать независимо. Каждая строка таблицы относится к распознаванию конкретной машины.

| Источник и детектор | Данные и правило | Несовпадение API или неполные данные | Как проверить |
|---|---|---|---|
| GregTech, беспроводная зарядка GT++, [`gregtech`](../../src/main/java/WayFarMap/share/Chargers.java#L55). Имя пакета `gtPlusPlus`, отдельной проверки ID GT++ нет | [MTEWirelessCharger](../../src/main/java/WayFarMap/share/Chargers.java#L36), `mTier` и `GTValues.V` обязательны. Для уровня `t` и напряжения `V[t]` [радиусы](../../src/main/java/WayFarMap/share/Chargers.java#L137) равны `4V[t]` в дальнем режиме, `20t` в местном, `2V[t]` и `10t` в смешанном. [Сервер](../../src/main/java/WayFarMap/share/MachineServer.java#L287) посылает недоступные игроку точки в `foreign`. | Если `mode` недоступен, режим неизвестен, минимальная оценка `10t`. [Из ответа в чате](../../src/main/java/WayFarMap/client/integration/ChargersLayer.java#L225) за 2 с после взаимодействия могут быть извлечены числа. [Без locked](../../src/main/java/WayFarMap/share/Chargers.java#L113) предполагается блокировка, при недоступном UUID проверка владельца даёт положительный результат. Отсутствие `getStoredEU` трактуется как наличие энергии. Это допущения отображения. | Сравнить все режимы и режим без энергии, открытую и приватную машину от лица владельца и второго игрока. Повторить без серверного WayFarMap, сменить язык и сравнить ответ в чате с показанным радиусом. |
| Ender IO, [`EnderIO`](../../src/main/java/WayFarMap/share/Chargers.java#L192) | Нужны `crazypants.enderio.machine.wireless.TileWirelessCharger.isActive` и `crazypants.enderio.config.Config.wirelessChargerRange`. [Сервер](../../src/main/java/WayFarMap/share/MachineServer.java#L305) передаёт активность и свой радиус. Доступность слоя допускает и один Ender IO. | Отсутствие поля исключает адаптер. При ошибке [чтения уже найденного поля](../../src/main/java/WayFarMap/share/Chargers.java#L214) берётся 24, при ошибке вызова `isActive` — `false`. | Переключить сигнал красного камня и питание. Сопоставить конфигурацию каждой стороны и фактическую границу зарядки в мире. |
| GregTech, [центр дронов](../../src/main/java/WayFarMap/share/DroneCentres.java#L46), `gregtech` | Поддержаны `MTEDroneCentre` и `GT_MetaTileEntity_DroneCentre`. Нужны `getRange` и `droneLevel`. Если класс сам объявляет `readFromStream` или `onDescriptionPacket`, клиент считает уровень известным. [Комментарий](../../src/main/java/WayFarMap/share/DroneCentres.java#L20) упоминает 5.09.52.615 как начало передачи уровня. | Если обе формы класса не подходят, слой недоступен. [Ошибки чтения](../../src/main/java/WayFarMap/share/DroneCentres.java#L98) дают уровень и радиус 0, активность `false`. [На старом клиенте](../../src/main/java/WayFarMap/client/integration/DronesLayer.java#L82) дальность без ответа сервера отмечена неизвестной. | На доступных версиях до и после изменения поочерёдно заменить дрона, остановить центр и сравнить уровень с присланным сервером. Отдельно проверить T4 с ключом в другом измерении. |
| GregTech, [защита от мобов](../../src/main/java/WayFarMap/share/MobGuards.java#L58), `gregtech` | `MTEMonsterRepellent` или `GT_MetaTileEntity_MonsterRepellent` с `mTier` и `mRange`. [Радиусы](../../src/main/java/WayFarMap/share/MobGuards.java#L119) с питанием `16 + 48t`, без него `4 + 12t`. Сервер читает текущий радиус, [клиент](../../src/main/java/WayFarMap/client/integration/GuardsLayer.java#L98) знает уровень и разрешение работать. | Нет подходящего класса — ветвь GT не используется. При ошибке `mRange` возвращает −1 как для выключенной машины, уровень по умолчанию 0. | Для одного уровня сравнить работающую, обесточенную и выключенную машину. Проверить локальный вид и подтверждение сервера. |
| Extra Utilities, [`ExtraUtilities`](../../src/main/java/WayFarMap/share/MobGuards.java#L83) | У `TileEntityAntiMobTorch` проверяются `getHorizontalTorchRangeSquared` и `getVerticalTorchRangeSquared`. [Горизонтальный квадрат радиуса](../../src/main/java/WayFarMap/share/MobGuards.java#L132) больше 256 соответствует Magnum Torch, положительный квадрат до 256 включительно — Chandelier. Оси эллипсоида вычисляются извлечением корня. | Ошибка чтения горизонтального значения исключает точку. [У сервера запрашиваются](../../src/main/java/WayFarMap/client/integration/GuardsLayer.java#L151) только отпугиватели GT. Сам по себе Extra Utilities не активирует `MachineServer`. | Сравнить полные блоки обоих видов, проверить срезы на двух высотах, удалить блок и дождаться прохода. Совместимость с частями ForgeMultipart проверять отдельно. |
| GregTech, [`gregtech` и MTEMagLevPylon](../../src/main/java/WayFarMap/share/FlightZones.java#L63) | Поля `mTier` и `range`. [Дальность](../../src/main/java/WayFarMap/share/FlightZones.java#L130) по каждой оси куба до `16 × max(0, t − 1)`, без энергии вдвое меньше. [Сервер](../../src/main/java/WayFarMap/share/MachineServer.java#L325) сообщает фактический радиус. | Без полей этот источник исключается. Ошибка чтения текущего радиуса даёт −1, в ответе дальность приводится к 0 и точка неактивна. | С MagLev Harness сравнить границу по оси и в углу куба. Отключить питание, затем саму машину. |
| Automagy и Thaumcraft, [`Automagy`](../../src/main/java/WayFarMap/share/FlightZones.java#L82) | У `TileEntityThaumostaticController` нужны `active`, `pylonCount`, `timeRangeUp`, `spireY`, `aspects`. У `TileEntityThaumostaticRefuelerSpire` нужен `isPowered`, у API аспектов — `Aspect.ENERGY` и `getAmount`. [Радиус цилиндра](../../src/main/java/WayFarMap/share/FlightZones.java#L195) по 4 блока за пилон, при усилении Aer по 15, максимум 6 пилонов. [Клиент](../../src/main/java/WayFarMap/client/integration/FlightLayer.java#L146) учитывает время усиления. | Отсутствие одного обязательного элемента исключает шпиль. Ошибка чтения даёт `false` или 0. [На сервере](../../src/main/java/WayFarMap/share/MachineServer.java#L341) заправка требует активного контроллера, питаемой вершины и Potentia. | Собрать шпиль, изменить число пилонов, добавить и израсходовать Aer и Potentia. Проверить высоту, окончание 1 200 тиков усиления и повторный вход. |

**Общий отказ.** [Перехват исключения при формировании ответов](../../src/main/java/WayFarMap/share/MachineServer.java#L168) устанавливает единый `broken` до [stop](../../src/main/java/WayFarMap/share/MachineServer.java#L69). Это затрагивает все машины и загрязнение, хотя строка журнала называет только зарядки и дроны. Служба AE2 имеет собственный флаг. Переподключение одного клиента не перезапускает службу выделенного сервера.

## Два дополнительных источника GregTech

| Слой | Признак поддержки и источник | Деградация | Как проверить |
|---|---|---|---|
| Сбои питания, [`gregtech`](../../src/main/java/WayFarMap/client/integration/Mods.java#L56) | [PowerfailLayer](../../src/main/java/WayFarMap/client/integration/PowerfailLayer.java#L57) ищет `GTMod.clientProxy().powerfailRenderer`, `GTPowerfailRenderer.powerfails` и `powerfailIcon`. Нужны поля `dim, x, y, z, count, lastOccurrence` и `getMTEName` у `GTPowerfailTracker$Powerfail`. [Кэш измерения](../../src/main/java/WayFarMap/client/integration/PowerfailLayer.java#L138) обновляется с интервалом 250 мс. [Снятие отметки](../../src/main/java/WayFarMap/client/integration/PowerfailLayer.java#L201) вызывает `GTValues.NW.sendToServer` с `GTPacketClearPowerfail` и убирает локальную запись. | `getDurationText` допускается пропустить. Даже если список доступен, отсутствие API очистки исключает весь слой на первом поиске. Ошибка уже при отправке попадает в предупреждение. | На тестовой установке с сохранённой аварией сверить машину, счётчик, время и значок. Удалить тестовую отметку и проверить результат после повторного входа. |
| Загрязнение, [`gregtech` на клиенте и ответ сервера](../../src/main/java/WayFarMap/client/integration/Mods.java#L97) | [GtPollution](../../src/main/java/WayFarMap/share/GtPollution.java#L42) пробует `gregtech.common.pollution.Pollution`, `gregtech.common.GTPollution`, `gregtech.common.GT_Pollution`. Ищет `getPollution(World,int,int)`, `getPollution(ChunkCoordIntPair,int)` или `getPollution(Chunk)` в этом порядке. [Переключатель mPollution](../../src/main/java/WayFarMap/share/GtPollution.java#L75) ищется через `GTMod` либо `GT_Mod` и `proxy` либо `gregtechproxy`. | При явном отключении или отсутствии подходящего метода слой недоступен. Если переключатель прочитать нельзя, предполагается включение. [Незагруженный чанк](../../src/main/java/WayFarMap/share/GtPollution.java#L94) даёт −1. Ошибка вызова устанавливает статический `failed` до перезапуска. [Пороги клиента](../../src/main/java/WayFarMap/client/integration/PollutionLayer.java#L130) из `PollutionConfig` либо `GTMod.proxy` могут отличаться от серверных, при ошибке сохраняются стандартные. | Сравнить чистый и загрязнённый чанк. Проверить сервер с отключённой механикой, смену измерения и два набора локальных порогов при одинаковых серверных числах. |

[Запрос загрязнения](../../src/main/java/WayFarMap/client/integration/PollutionLayer.java#L97) идёт при включённом слое хотя бы одной карты с интервалом [2–60 с, обычно 5 с](../../src/main/java/WayFarMap/Config.java#L1351) и радиусом [32 чанка](../../src/main/java/WayFarMap/client/integration/PollutionLayer.java#L40). [Сервер](../../src/main/java/WayFarMap/share/MachineServer.java#L191) использует измерение игрока и ограничивает радиус диапазоном 1–64. Это отдельный обмен с `PollutionData`. **Гипотеза для проверки на совместимой паре сборок** — [приём загрязнения](../../src/main/java/WayFarMap/ClientProxy.java#L175) не проверяет наличие GT, а [регистрация обработчика тиков](../../src/main/java/WayFarMap/ClientProxy.java#L112) от него зависит. Если загрузчик допускает такое различие состава модов, нужно проверить, остаются ли сообщения в очереди до завершения процесса.

## Клиентские перехваты, модели и текстуры

[EarlyMixins](../../src/main/java/WayFarMap/mixinplugin/EarlyMixins.java#L40) проверяет байткод двух внешних целей через `Launch.classLoader.getClassBytes` и ASM без загрузки классов. Для отсутствующей цели возвращается `false`, при найденной несовместимой сигнатуре пишется предупреждение. Другие ранние цели, включая [ModelRenderer](../../src/main/java/WayFarMap/mixins/early/MixinModelRenderer.java#L17), [WavefrontObject](../../src/main/java/WayFarMap/mixins/early/MixinWavefrontObject.java#L17) и [GroupObject](../../src/main/java/WayFarMap/mixins/early/MixinGroupObject.java#L18), проходят этот фильтр без отдельной проверки. Для поздних целей [LateMixins](../../src/main/java/WayFarMap/mixinplugin/LateMixins.java#L22) сверяет физическую сторону и множество ID загруженных модов.

| Цель и версия | Что именно проверяется и меняется | При отказе | Как проверить |
|---|---|---|---|
| Angelica, точной версии нет. [FeedbackManager](../../src/main/java/WayFarMap/mixins/early/MixinAngelicaFeedback.java#L22) | Нужен статический `emitVertex(II)V`, статические целые `feedbackBufferSize`, `feedbackMask`, `feedbackCount`, `FloatBuffer feedbackBuffer` и `ByteBuffer readbackBuf`. [AngelicaFeedback](../../src/main/java/WayFarMap/client/map/iso/AngelicaFeedback.java#L61) через `GLStateManager`, `GLContextState`, `VAOManager` и `Attrib` восстанавливает цвет и UV вершины. | Несовпадение байткода исключает этот перехват. Ошибка привязки полей VAO переводит `AngelicaFeedback` в `broken`. [Признак применения](../../src/main/java/WayFarMap/client/map/iso/AngelicaFeedback.java#L45) ищет имя метода с `wayfarmap$`. **Риск** — признак остаётся истинным, даже если доступ к VAO уже не работает. | Сравнить сундук, текстурированную модель из списка отображения и OBJ с Angelica и без неё. При предупреждении о VAO проверить отсутствие одноцветных или исчезнувших граней. |
| Angelica, отдельный детектор [`angelica`](../../src/main/java/WayFarMap/client/map/iso/ModelCapture.java#L32) | [ModelCapture](../../src/main/java/WayFarMap/client/map/iso/ModelCapture.java#L52) на время захвата пытается отключить доступные ускорения `AngelicaConfig` для моделей, пакетной отрисовки и повторного использования геометрии. [Восстановление](../../src/main/java/WayFarMap/client/map/iso/ModelCapture.java#L109) при завершении. [Чтение частей модели](../../src/main/java/WayFarMap/client/map/iso/ModelCapture.java#L160) пропускается, если уже найден перехват обратной связи. | Нет Angelica — дополнительный захват частей отключён. Нет отдельного поля опции — работа продолжается с доступными полями. | Сравнить сундук, табличку и череп до и после записи 3D-карты. Проверить, что настройки и вид объектов в обычном мире восстановились. |
| MCPatcher CTM в Angelica, без отдельной версии или ID | [MixinCTMUtils](../../src/main/java/WayFarMap/mixins/early/MixinCTMUtils.java#L19) ищет статический `getBlockIcon(IIcon,Block,IBlockAccess,int,int,int,int) → IIcon`. При захвате модели оставляет исходную иконку. [ConnectedTextures](../../src/main/java/WayFarMap/client/map/iso/ConnectedTextures.java#L36) отдельно ищет этот метод для соединения текстур по соседям, а для компактного правила — `CTMCompactContext`, `TileOverrideImpl$CTMCompact` и `CompactCtmQuadProcessor.sprites`. | Без основного метода остаётся иконка блока. [Сбой компактного правила](../../src/main/java/WayFarMap/client/map/iso/ConnectedTextures.java#L121) оставляет рамку и выключает только этот вариант. Сбой основного вызова выключает дальнейшие подстановки. | В ресурспаке сравнить окно из одинакового стекла, границу разных стёкол, книжные полки и компактное правило, например для стекла BartWorks. Повторить с CTM, выключенным в настройках. |
| GregTech, клиентский [`gregtech`](../../src/main/java/WayFarMap/mixinplugin/LateMixins.java#L29), версия не задана | [MixinRenderOverlay](../../src/main/java/WayFarMap/mixins/late/gregtech/MixinRenderOverlay.java#L26) заменяет `IBlockAccess` в `RenderOverlay.get` на живой мир через `LiveWorld.of`. При `set` карта получает уведомление для перерисовки. `onChunkUnload` ограничивает лишние уведомления. | Для `set` и `onChunkUnload` указан `require = 0`. Для `get` отдельного допуска и проверки дескриптора в загрузчике нет. **Риск** — изменившийся класс или обязательная точка внедрения может вызвать ошибку применения Mixin. | Посмотреть ротор на всех девяти блоках турбины, запустить и остановить её. Выгрузить чанк, вернуться и проверить исчезновение старого оверлея. |
| OpenBlocks [1.12.22-GTNH и OpenModsLib 0.10.14 compileOnly](../../dependencies.gradle#L50), [ID OpenBlocks](../../src/main/java/WayFarMap/mixinplugin/LateMixins.java#L24) | [MixinTileEntityGrave](../../src/main/java/WayFarMap/mixins/late/openblocks/MixinTileEntityGrave.java#L14) наследует `SyncedTileEntity`. При `invalidate` в клиентском мире передаёт координаты и `getUsername()`. [DeathMarker](../../src/main/java/WayFarMap/client/waypoint/DeathMarker.java#L51) при включённой настройке и совпадении имени выбирает ближайшую свою отметку смерти в том же измерении с отклонением по X и Z до [16 блоков](../../src/main/java/WayFarMap/client/waypoint/DeathMarker.java#L23), ограничивая вклад высоты в расстояние. | Без OpenBlocks перехват не регистрируется. Другой владелец, неготовый список или выключенная настройка оставляют метку. Отдельной проверки OpenModsLib, родительского класса и метода нет, возможна ошибка связи. | Создать две близкие свои отметки и одну чужую. Выгрузить чанк, затем забрать вещи и проверить, что удалена только ближайшая подходящая точка. Повторить с отключённой опцией. |
| ForgeMultipart, проверка [`codechicken.multipart.TileMultipart.jPartList`](../../src/main/java/WayFarMap/client/map/iso/MultipartParts.java#L22), версия не задана | На пути `/wf chunkload` пустая коллекция частей действительного блока задерживает [копирование чанка](../../src/main/java/WayFarMap/client/map/iso/IsoMap.java#L842) на срок до [3 с](../../src/main/java/WayFarMap/client/map/iso/IsoMap.java#L141). | Нет класса, нет метода или исключение — ожидание пропускается. После таймаута `partsNeverCame` останавливает дальнейшее ожидание до [сброса состояния IsoMap](../../src/main/java/WayFarMap/client/map/iso/IsoMap.java#L240). | На тестовом сервере с правами оператора сравнить провода и микроблоки при обычном входе и загрузке области. Сопоставить строки `CHUNKLOAD_WAIT`, `CHUNKLOAD_WAIT_DONE` и `CHUNKLOAD_WAIT_GAVE_UP` с видимыми частями. |

## Совместимость по данным, командам и ресурсам

| Источник и детектор | Эффект и граница применимости | Как проверить |
|---|---|---|
| JourneyMap для Minecraft 1.7.10. [Только файлы одиночного мира](../../src/main/java/WayFarMap/client/map/JourneyMapImport.java#L60), запуск самого JourneyMap не требуется | Из `journeymap/data/sp/<world>/DIM0/day` берутся [регионы PNG](../../src/main/java/WayFarMap/client/map/JourneyMapImport.java#L169) размером 512 × 512. Уже исследованные области сохраняются. [Метки](../../src/main/java/WayFarMap/client/map/JourneyMapImport.java#L255) из `waypoints/*.json` попадают в группу JourneyMap с проверкой дубликатов, для Нижнего мира X и Z переводятся через `floorDiv(..., 8)`. Отсутствие источника допускает новый поиск, ошибка чтения препятствует [записи признака завершения](../../src/main/java/WayFarMap/client/map/JourneyMapImport.java#L100). Отдельная неверная структура JSON может быть пропущена с предупреждением. | На копии мира проверить пересечение с готовым регионом, отрицательные X и Z, дубликат и неверную метку. Проверить `journeymap-imported` и повторный вход. |
| Команды Minecraft, CoFH Core и серверные ранги, без прямой зависимости от версии CoFH | [Teleport](../../src/main/java/WayFarMap/client/Teleport.java#L227) вне открытого чата запрашивает дополнение `/tp` и `/cofh`. [Обработчик](../../src/main/java/WayFarMap/client/Teleport.java#L251) сопоставляет точное имя со слешем или без него, ожидая [до 5 с](../../src/main/java/WayFarMap/client/Teleport.java#L35). Для [перехода в другое измерение](../../src/main/java/WayFarMap/client/Teleport.java#L91) сначала рассматривается разрешённый запрос WayFarMap, затем `/cofh tpx` при доступности CoFH и `/tp`. При неизвестной высоте CoFH передаётся 64. Наличие дополнения не гарантирует право выполнить подкоманду. | Проверить видимость пунктов меню для двух ролей и сервера без CoFH. На разрешённой тестовой площадке с известной безопасной высотой сверить выбранную команду и фактическую позицию. |
| Реестры предметов GregTech и MiscUtils | [Список исключений](../../src/main/java/WayFarMap/client/waypoint/WaypointRenderer.java#L101) содержит `gregtech:gt.Volumetric_Flask` и `miscutils:gt.Volumetric_Flask_8k`, `_32k`, `_Infinite` во избежание сбоев рендера. [При сбое другого предмета](../../src/main/java/WayFarMap/client/waypoint/WaypointRenderer.java#L132) его сочетание ID и метаданных запоминается. | В выборе значка проверить отсутствие четырёх колб и корректное отображение соседних предметов. |
| [Готовые значки мобов](../../src/main/resources/assets/wayfarmap/textures/mob_icons), версия мода не проверяется | [MobMapIcons](../../src/main/java/WayFarMap/client/MobMapIcons.java#L46) получает ключ по классу и ищет ресурс в нижнем регистре. Если PNG отсутствует или нечитаем, [MobIcons](../../src/main/java/WayFarMap/client/MobIcons.java#L133) пытается построить значок сущности. Папки ресурсов сами по себе не подтверждают поддержку API модов. | Для одного моба с готовым PNG и одного без него сравнить карту и мини-карту, перезагрузить ресурсы. Сверить сведения из [выгрузки значков](../../src/main/java/WayFarMap/client/MobIconDump.java#L74). |
| GitHub Releases через HTTPS, [UpdateChecker](../../src/main/java/WayFarMap/client/UpdateChecker.java#L39) | При [входе в мир](../../src/main/java/WayFarMap/client/UpdateChecker.java#L65) с включённым `updateCheck` единожды за игру запускается фоновый поток. [Запрос](../../src/main/java/WayFarMap/client/UpdateChecker.java#L108) к `/repos/evgengoldwar/Wayfarer-s-Map/releases/latest`, `User-Agent` включает версию мода, таймауты 5 и 10 с. Используются `tag_name`, `html_url` и подходящая ссылка на JAR из `assets`. При ошибке нет нового уведомления. Мод сам обновление не устанавливает. | Сравнить отключённую проверку, недоступное соединение и режим уведомления при каждом входе. Убедиться, что повторный вход в той же игре не создаёт второй запрос. |
| Java AWT, ImageIO, встроенная страница, системный браузер и LWJGL | [MapPictures](../../src/main/java/WayFarMap/client/map/export/MapPictures.java#L3) напрямую использует классы обработки изображений. [Открытие файла](../../src/main/java/WayFarMap/client/map/export/MapPictures.java#L330) и [ссылки](../../src/main/java/WayFarMap/client/gui/GuiAbout.java#L507) пытаются вызвать `java.awt.Desktop`, затем `Sys.openURL`. [HTML](../../src/main/resources/assets/wayfarmap/export/index.html#L22) подключает созданный [локальный map.js](../../src/main/java/WayFarMap/client/map/export/TilePyramid.java#L474). Отсутствие обработчика в ОС может оставить готовый файл закрытым. | Экспортировать PNG и многоуровневую страницу. Проверить ручное открытие `index.html` без сети, масштабирование и открытие каталога через интерфейс. |

## Дополнительные зависимости набора dev

Здесь перечислены только проверки стенда. [Режим испытаний](../../README.md#L208) подключает `src/dev`. [Файл tested-mods.txt](../../tested-mods.txt#L1) перечисляет моды, участвовавшие в проверке 3D-карты, без номеров сборок, результатов по каждому блоку или требований к API. Размещать тестовые конструкции и запускать заполнение чанков следует в отдельном одноразовом мире, поскольку эти действия меняют его блоки.

[ModMultiblocks.all](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L75) строит список рецептов только для обнаруженных модов. Без соответствующего ID строка пропускается, если не указан другой детектор. Ошибка всего перечисления оставляет уже собранную часть списка. [Подготовка поля](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L3295) выбирает кандидатов, [ошибка отдельного построения](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L3391) записывается в журнал. Для каждого рецепта проверить список, сообщение о результате сборки и снимки реального мира и карты с одинакового ракурса. Номера отдельных версий для стенда не закреплены. У Thaumcraft и AE2 есть указанные выше зависимости основного набора.

| Мод или библиотека | Детектор, механизм и локальный отказ | Конкретный контроль |
|---|---|---|
| StructureLib и механизмы других модов | [`structurelib`](../../src/dev/java/WayFarMap/client/Multiblocks.java#L24) открывает доступ к `IConstructableProvider`, `IConstructable` и `IMultiblockInfoContainer`. [Bridge](../../src/dev/java/WayFarMap/client/Multiblocks.java#L56) использует предмет голограммы и направление. Без библиотеки остаются отдельные рецепты. Blood Magic, Botania и Railcraft через StructureCompat приведены в комментарии как примеры внешней регистрации. | Сравнить список контроллеров и число уровней при наличии StructureLib и без неё. Проверить отдельно машины GT и зарегистрированные извне конструкции. |
| Tinkers’ Construct | [`TConstruct`](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L90), `Smeltery` и `LavaTank`. Второй рецепт требует блока `SmelteryNether`. | Проверить печь, резервуар и ориентацию контроллера обоих вариантов. |
| IndustrialCraft 2 | [`IC2`](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L107), `blockGenerator@5` и [reactor](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L274). | Сравнить реактор и состав камер с построенной конструкцией. |
| Forestry и Extra Bees | [`Forestry`](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L110) добавляет Alveary и Multifarm. Блок `ExtraBees:alveary` дополнительно включает вариант с частями Extra Bees. | Проверить две базовые конструкции и появление третьей только при наличии блока. |
| Railcraft | [`Railcraft`](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L123), ёмкости `machine.beta` и пять вариантов при наличии `machine.zeta`. [Построитель](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L337) читает шаблоны. | Сверить материалы, габариты, наличие дополнительных пяти вариантов и форму по журналу. |
| Thaumcraft | [`Thaumcraft`](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L148), две печи, алтарь и Thaumatorium. [WandManager](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L402) проверяет и преобразует печь и [алтарь](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L428). | Различить `NOT FITTING` и сформированную конструкцию, проверить все четыре модели. |
| Draconic Evolution | [`DraconicEvolution`](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L170), семь уровней ядра и реактор. [Ядро](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L467) вызывает `scanStructure` и `tryActivate` через отражение. | Сверить все размеры, стабилизаторы и результат активации. |
| SGCraft и JOML | [`SGCraft`](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L187), кольцо и основание. [Vector3i и checkForMerge](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L591) вызываются при доступности. При ошибке остаются обновления соседних блоков. | Проверить формирование кольца и ориентацию, сверить результат повторной попытки. |
| Witchery | [`witchery`](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L190), [шесть блоков алтаря](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L603). | Сверить сборку прямоугольника 3 × 2 и вид сверху. |
| Galacticraft | [`GalacticraftCore`](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L193), `tile.landingPad` с метаданными 0 и 1. | Сравнить ракетную и грузовую площадки. |
| AE2 | [`appliedenergistics2`](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L207), рецепты [Quantum Network Bridge](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L628) и [Crafting CPU](../../src/dev/java/WayFarMap/client/ModMultiblocks.java#L646). | Проверить замыкание кольца и форму процессора независимо от беспроводного слоя. |
| Angelica Celeritas и Embeddium | [Проверка готовности рендера](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L1058) ищет `CeleritasWorldRenderer`, `RenderSectionManager` и `ChunkBuilder`. При отсутствии первого класса используется очередь `RenderGlobal`. [Ошибка проверки](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L1033) записывается однократно. | Сопоставить готовность чанков и момент снимка с Celeritas и без него. |
| ForgeMultipart, CodeChickenLib и Microblocks | [StressTools.Micro](../../src/dev/java/WayFarMap/share/StressTools.java#L308) находит пять типов частей, `MicroMaterialRegistry$`, `TileMultipart$` и `BlockCoord`. Ошибка поиска оставляет генератор без микроблоков. | В проверке `build` сверить число созданных частей и присутствие слоёв разных материалов. |
| GregTech | [Создание тестовой машины](../../src/dev/java/WayFarMap/share/StressTools.java#L570) через `GregTechAPI.METATILEENTITIES`, `getTileEntityBaseType` и `setInitialValuesAsNBT`. Отсутствующие и отладочные типы пропускаются. | В `allblocks` сверить тип контроллера, принадлежность игроку и число пропущенных объектов. |
| LittleTiles | [Реестр](../../src/dev/java/WayFarMap/share/StressTools.java#L626) и [рефлексия](../../src/dev/java/WayFarMap/share/StressTools.java#L705) для `TileEntityLittleTiles`, `LittleTileBlock`, `LittleTile` и `LittleTileBox`. Ошибка создания даёт `null` и предупреждение. | В `fill` на одноразовой площадке проверить четыре части из разных материалов и их сохранение после загрузки. |

[Команда wfstress](../../src/dev/java/WayFarMap/share/StressTools.java#L86) требует уровень 2 и режим [wayfarmap.devStress](../../src/dev/java/WayFarMap/share/StressTools.java#L32). Доступность её зависимостей на стенде не влияет на запуск обычной карты.

## Как зафиксировать результат проверки совместимости

Для выбранной строки записать версии клиента, сервера, Forge, Mixin и JAR зависимостей обеих сторон. Зафиксировать права игрока, измерение, настройки и наличие серверного WayFarMap. Выполнить один и тот же сценарий на рабочем наборе, на запуске без проверяемой необязательной зависимости и на другой штатной версии, если её поддерживает сборка. Сравнить журнал запуска, первую ошибку обращения, результат после смены мира и после полного перезапуска. Если сборку останавливает сам загрузчик из-за отсутствующей зависимости другого мода, записать этап остановки. Такое наблюдение не подтверждает поведение карты после входа.

## Карточки модулей

<a id="mod-overlays"></a>

### Интеграции с модами и приваты

**1. Структура**

`Mods` определяет доступность интеграций и изолирует сбои. `ClaimsLayer` показывает владение чанками и управление их загрузкой, `OpisLayer` — время обработки чанков и их присутствие в памяти. `ThaumcraftNodes` отображает узлы ауры, `PowerfailLayer` — машины GregTech, у которых пропадало питание.

**2. Реализация**

Для владений проверяются ServerUtilities и Navigator, затем `ClaimsLayer.update()` обновляет сведения о видимой области. Сервер решает, разрешены ли запрошенные действия. Opis открывает статистику после ответа сервера. Узлы берутся из `TCNodeTracker.nodelist`, выбранный узел можно отслеживать в мире. При сбросе отметки о питании `PowerfailLayer.clear()` создаёт и отправляет пакет GregTech.

**3. Архитектура**

Каждый слой адаптирует собственный внешний источник к карте и подсказкам. `Mods.draw()` при исключении пытается завершить текущую партию `Tessellator`, включает текстуры, сбрасывает цвет и через `fail()` отключает проблемную интеграцию до перезапуска. Для получения данных вне отрисовки предусмотрен `Mods.get()`.

**4. Рефлексия**

`Mods` загружает типы через `Class.forName` без их инициализации и проверяет публичные поля, методы и конструкторы. `PowerfailLayer` кэширует поля, методы и конструктор пакета. Отсутствие `getDurationText` убирает только длительность, а отсутствие обязательного API делает слой недоступным.

Прямые обращения в коде — [Mods, строка 275](../../src/main/java/WayFarMap/client/integration/Mods.java#L275), [PowerfailLayer, строка 60](../../src/main/java/WayFarMap/client/integration/PowerfailLayer.java#L60).

**5. Оценка реализации — 3 из 5**

Отключение ограничено одним дополнением. Часть проверок в `hasMethod()` учитывает только имя, поэтому несовместимая перегрузка может пройти проверку и вызвать ошибку позже.

**6. Возможные улучшения**

Проверять полные сигнатуры обязательных методов. Вынести чтение событий питания в отдельный адаптер. Проверить отсутствующий мод, несовместимую перегрузку и отказ во время рисования с последующей отрисовкой другого слоя.

**7. Статистика**

| Набор | Файлов | Всего строк | Код | Только комментарии | Пустые |
|---|---:|---:|---:|---:|---:|
| `main` | 5 | 2 371 | 1 883 | 254 | 234 |

**main** · [PowerfailLayer.java](../../src/main/java/WayFarMap/client/integration/PowerfailLayer.java) (437) · [ClaimsLayer.java](../../src/main/java/WayFarMap/client/integration/ClaimsLayer.java) (434) · [ThaumcraftNodes.java](../../src/main/java/WayFarMap/client/integration/ThaumcraftNodes.java) (393) · [OpisLayer.java](../../src/main/java/WayFarMap/client/integration/OpisLayer.java) (375) · [Mods.java](../../src/main/java/WayFarMap/client/integration/Mods.java) (244)

*Отдельных файлов тестов за этим модулем не закреплено.*

<a id="audit-mod-overlays"></a>

**Технический аудит модуля «Интеграции с модами и приваты»**

| Показатель | Результат |
| --- | --- |
| 8. Сложность | Методов и конструкторов — 133, p90 по CC — 8, максимум **32** у [ThaumcraftNodes.draw](../../src/main/java/WayFarMap/client/integration/ThaumcraftNodes.java#L200). Наибольшая сумма по классу — **140** у [ClaimsLayer](../../src/main/java/WayFarMap/client/integration/ClaimsLayer.java#L41). |
| 9. Граф зависимостей | Исходящих связей — 7, входящих — 7. [Список зависимостей по названиям](../Architecture/Dependencies.md#links-mod-overlays). |
| 10. Циклы | Кратчайший пример [Интеграции с модами и приваты](#mod-overlays) → [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) → [Интеграции с модами и приваты](#mod-overlays). Взаимных пар с участием модуля — 2. |
| 11. Дублирование | Пар фрагментов — 3, затронуто строк в модуле — 45. Максимум 407 токенов у [ClaimsLayer L502](../../src/main/java/WayFarMap/client/integration/ClaimsLayer.java#L502) и [ChunkLoadView L746](../../src/main/java/WayFarMap/client/map/ChunkLoadView.java#L746). |
| 12. Глобальное состояние | Изменяемых полей `static` — 58, из них `volatile` — 5. Контейнеров `static final` — 2, ссылок `INSTANCE` — 0. |
| 13. Потокобезопасность | Рендер читает готовые снимки `OpisLayer` через `volatile`. Приём частей и очистка списка синхронизированы на `Listener`, но сброс опубликованных снимков выполняется вне этой блокировки. При параллельной доставке следует проверить, что старый ответ не попадёт в новый мир. |
| 14. Удержание RAM и VRAM | `reset` освобождает ссылки на узлы Thaumcraft, аварии GregTech и снимки Opis, очищает скрытые приваты. Если последняя часть Opis не пришла, список `pending` удерживает координаты до завершающего сообщения или сброса. Проверка доступности по тайм-ауту его не очищает. |
| 15. Покрытие JaCoCo | Файлы 0/5. Вне стенда JUnit, покрытие неизвестно. |
| 16. Замер на стенде | Замера в JUnit нет. |
| CPU в игре | При построении снимка Opis выполняются четыре поиска соседей на уникальный чанк. Для `V` видимых аварий при масштабе от 1 проверка пересечений подписей может потребовать до `V × (V − 1) / 2` сравнений. Измерять время построения и кадра раздельно. |
| RAM в игре | Один снимок Opis хранит по записи на уникальный чанк, а список незавершённого ответа содержит по ссылке на принятую координату. При `V` видимых авариях за кадр выделяется `16 × V` байт на пары координат и до `32 × V` байт на рамки подписей без заголовков массивов. |
| GPU в игре | Кольца узлов выводятся двумя партиями. Для каждого видимого значка аспекта отдельно привязывается текстура и вызывается `draw`. Ресурсами управляет клиентский менеджер текстур. |
| 17. Трудоёмкость | **2–4 чел.-дн.** Очередь III. Сбрасывать неполную выдачу Opis при истечении времени ожидания, смене измерения и выходе, согласовав очистку со сборкой ответа. В тесте с потерянным окончанием следующая выдача должна содержать только координаты нового измерения, а старые объекты должны стать доступны сборщику мусора. |

Проверенные участки — [OpisLayer L216](../../src/main/java/WayFarMap/client/integration/OpisLayer.java#L216) · [OpisLayer L250](../../src/main/java/WayFarMap/client/integration/OpisLayer.java#L250) · [PowerfailLayer L346](../../src/main/java/WayFarMap/client/integration/PowerfailLayer.java#L346) · [ThaumcraftNodes L257](../../src/main/java/WayFarMap/client/integration/ThaumcraftNodes.java#L257).

[Методика измерений](../Analysis/CodeQuality.md#audit-method) · [Сводка](../README.md#audit) · [План изменений](../Roadmap/Refactoring.md#roadmap)

[К разделу «Сеть, сервер и интеграции»](../README.md#multiplayer-and-integrations) · [К списку модулей](../README.md#index)

<a id="resources-and-pollution"></a>

### Ресурсы и загрязнение

**1. Структура**

`ProspectingLayer` работает с жилами и подземными жидкостями VisualProspecting, `OreLabels` предоставляет настройки подписей. `GtPollution` читает загрязнение на сервере. На клиенте `PollutionLayer` хранит измерения и выводит слой, а `PollutionPicture` рассчитывает цвета и сглаживание.

**2. Реализация**

`refreshVeins()` строит представления жил из `ClientCache`, повторно используя объекты для известных записей. Сетка с ячейкой 512×512 блоков ускоряет отбор жил для видимой области. После подтверждения поддержки загрязнения клиент при включённом слое запрашивает радиус 32 чанка с интервалом не менее двух секунд. Сервер читает только загруженные чанки. Для плавного перехода `smooth()` размывает значения до преобразования в цвет.

**3. Архитектура**

У разведки ресурсов локальный источник данных. Загрязнение поступает через `MachineServer` и очередь клиента. Значения и время получения хранятся по измерениям в пределах сеанса. Расчёт палитры отделён от Minecraft и загрузки текстуры.

**4. Рефлексия**

`GtPollution` перебирает три имени класса и три сигнатуры `getPollution`, проверяет `mPollution` через прокси GregTech. При найденном API недоступный флаг `mPollution` трактуется как включённый. Ошибка вызова `getPollution` отключает дальнейшее чтение до перезапуска. `PollutionLayer.readInts()` ищет пороги в `PollutionConfig` либо полях старого прокси и сохраняет стандартные значения при неудаче. VisualProspecting вызывается напрямую после проверки `Mods`.

Прямые обращения в коде — [PollutionLayer, строка 159](../../src/main/java/WayFarMap/client/integration/PollutionLayer.java#L159), [GtPollution, строка 45](../../src/main/java/WayFarMap/share/GtPollution.java#L45).

**5. Оценка реализации — 4 из 5**

Пространственный индекс ограничивает перебор жил. Порогам загрязнения доверяют по конфигурации клиента. Если сервер использует другие пороги, цвет может неверно передавать степень опасности.

**6. Возможные улучшения**

Передавать серверные пороги при согласовании возможностей с обратной совместимостью. Добавить тесты по обе стороны каждого порога и сравнить выборку жил по индексу с полным перебором на отрицательных координатах.

**7. Статистика**

| Набор | Файлов | Всего строк | Код | Только комментарии | Пустые |
|---|---:|---:|---:|---:|---:|
| `main` | 5 | 1 724 | 1 394 | 194 | 136 |

**main** · [ProspectingLayer.java](../../src/main/java/WayFarMap/client/integration/ProspectingLayer.java) (827) · [PollutionLayer.java](../../src/main/java/WayFarMap/client/integration/PollutionLayer.java) (312) · [PollutionPicture.java](../../src/main/java/WayFarMap/client/integration/PollutionPicture.java) (158) · [GtPollution.java](../../src/main/java/WayFarMap/share/GtPollution.java) (86) · [OreLabels.java](../../src/main/java/WayFarMap/client/integration/OreLabels.java) (11)

*Отдельных файлов тестов за этим модулем не закреплено.*

<a id="audit-resources-and-pollution"></a>

**Технический аудит модуля «Ресурсы и загрязнение»**

| Показатель | Результат |
| --- | --- |
| 8. Сложность | Методов и конструкторов — 80, p90 по CC — 12, максимум **34** у [ProspectingLayer.drawOreVeins](../../src/main/java/WayFarMap/client/integration/ProspectingLayer.java#L562). Наибольшая сумма по классу — **227** у [ProspectingLayer](../../src/main/java/WayFarMap/client/integration/ProspectingLayer.java#L50). |
| 9. Граф зависимостей | Исходящих связей — 7, входящих — 7. [Список зависимостей по названиям](../Architecture/Dependencies.md#links-resources-and-pollution). |
| 10. Циклы | Кратчайший пример [Ресурсы и загрязнение](#resources-and-pollution) → [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) → [Ресурсы и загрязнение](#resources-and-pollution). Взаимных пар с участием модуля — 2. |
| 11. Дублирование | Совпадений от 100 токенов и 10 строк по принятой методике нет. |
| 12. Глобальное состояние | Изменяемых полей `static` — 31, из них `volatile` — 0. Контейнеров `static final` — 4, ссылок `INSTANCE` — 1. |
| 13. Потокобезопасность | Сервер читает данные GregTech у загруженных чанков. Клиент применяет пакеты из `inbox` в конце тика и при рисовании синхронно вычисляет и загружает текстуру загрязнения. Любой ответ увеличивает `version` даже при тех же значениях, поэтому следующий кадр может снова выполнить размытие. |
| 14. Удержание RAM и VRAM | `ProspectingLayer.reset` заменяет индексы жил и жидкостей, а `PollutionLayer` при выходе очищает таблицы чанков и очередь. Одна статическая текстура и прямой буфер наибольшего размера остаются для повторного использования. Проверить, что при сменах мира число текстур не растёт. |
| 15. Покрытие JaCoCo | Файлы 0/5. Вне стенда JUnit, покрытие неизвестно. |
| 16. Замер на стенде | Замера в JUnit нет. |
| CPU в игре | Для поля `160 × 160` чанков два прохода размытия дают `640 × 640 × 2 × 13` итераций внутреннего цикла. Измерять время пересборки облака, число одинаковых ответов и стоимость проверки кэша жил на большой карте. |
| RAM в игре | На максимальном поле два массива `double` для размытия занимают 6,25 МиБ. На следующих этапах массив `int` и прямой буфер передачи требуют по 1,56 МиБ. На сохранённый чанк дополнительно приходится 8 байт значений без таблицы. |
| GPU в игре | Сглаженное поле выводится одним прямоугольником. При обновлении `glTexImage2D` передаёт до 1 638 400 байт, около 1,56 МиБ для текстуры RGBA8. При превышении 160 чанков по стороне слой рисует клетки. |
| 17. Трудоёмкость | **1–3 чел.-дн.** Очередь III. Разделить обновление времени наблюдения и изменение пикселей. При неподвижной карте два пакета с одинаковыми значениями должны вызвать одно размытие и одну загрузку, а изменение или удаление видимого источника должно обновить изображение. |

Проверенные участки — [ProspectingLayer L106](../../src/main/java/WayFarMap/client/integration/ProspectingLayer.java#L106) · [PollutionLayer L112](../../src/main/java/WayFarMap/client/integration/PollutionLayer.java#L112) · [PollutionPicture L166](../../src/main/java/WayFarMap/client/integration/PollutionPicture.java#L166) · [PollutionLayer L313](../../src/main/java/WayFarMap/client/integration/PollutionLayer.java#L313).

[Методика измерений](../Analysis/CodeQuality.md#audit-method) · [Сводка](../README.md#audit) · [План изменений](../Roadmap/Refactoring.md#roadmap)

[К разделу «Сеть, сервер и интеграции»](../README.md#multiplayer-and-integrations) · [К списку модулей](../README.md#index)

<a id="machine-coverage"></a>

### Зоны действия машин на клиенте

**1. Структура**

`CoverageLayer` управляет жизненным циклом пяти слоёв. `ChargersLayer`, `DronesLayer`, `GuardsLayer` и `FlightLayer` используют общий обмен через `MachineCoverage`. У `WirelessLayer` отдельный протокол AE2 и клиентский адаптер `Ae2WirelessClient`. `CoverageDrawer` рисует области, `CoverageHover` выбирает наименьшую область под курсором для подсветки в следующем кадре.

**2. Реализация**

`MachineScanner` распределяет обход чанков вокруг игрока примерно на 20 тиков. Каждая подходящая блочная сущность разбирается один раз через `GtMeta.of()`, затем передаётся активным слоям. `sweepEnd()` удаляет пропавшую точку только после проверки загруженного чанка. `NearbyMachines` выбирает до 256 координат с приоритетом текущего измерения. Перестановка тех же координат не вызывает повторного запроса.

**3. Архитектура**

Общий алгоритм вызывает специализированные методы каждого слоя. Состояние индексируется по измерению и упакованной позиции. После пяти секунд с первого изменения `saveNow()` формирует JSON на клиентском потоке и передаёт строку отдельному исполнителю слоя через `ClientJson`.

**4. Рефлексия**

Прямой рефлексии в этих классах нет. Поиск машин GregTech выполняют общие [серверные адаптеры машин](#server-machine-data). `Ae2WirelessClient` напрямую читает данные `TileWireless` и открытого `ContainerWireless`. Для неизвестной дальности предусмотрена оценка по настройкам AE2.

**5. Оценка реализации — 4 из 5**

Один обход обслуживает пять слоёв и учитывает отложенное появление машины. На крупных базах остаются два источника возможных задержек — обход всех известных точек для отбора ближайших и сериализация полного снимка на клиентском тике.

**6. Возможные улучшения**

Разбить поиск по пространственным ячейкам. Передавать неизменяемый снимок фоновому исполнителю до преобразования в JSON. Сравнить время худшего тика на большой базе и проверить сохранность точек при смене измерения.

**7. Статистика**

| Набор | Файлов | Всего строк | Код | Только комментарии | Пустые |
|---|---:|---:|---:|---:|---:|
| `main` | 12 | 3 447 | 2 742 | 330 | 375 |

**main** · [ChargersLayer.java](../../src/main/java/WayFarMap/client/integration/ChargersLayer.java) (467) · [CoverageDrawer.java](../../src/main/java/WayFarMap/client/integration/CoverageDrawer.java) (423) · [FlightLayer.java](../../src/main/java/WayFarMap/client/integration/FlightLayer.java) (401) · [GuardsLayer.java](../../src/main/java/WayFarMap/client/integration/GuardsLayer.java) (358) · [WirelessLayer.java](../../src/main/java/WayFarMap/client/integration/WirelessLayer.java) (305) · [DronesLayer.java](../../src/main/java/WayFarMap/client/integration/DronesLayer.java) (286) · [CoverageLayer.java](../../src/main/java/WayFarMap/client/integration/CoverageLayer.java) (152) · [MachineScanner.java](../../src/main/java/WayFarMap/client/integration/MachineScanner.java) (142) · [MachineCoverage.java](../../src/main/java/WayFarMap/client/integration/MachineCoverage.java) (79) · [NearbyMachines.java](../../src/main/java/WayFarMap/client/integration/NearbyMachines.java) (57) · [Ae2WirelessClient.java](../../src/main/java/WayFarMap/client/integration/Ae2WirelessClient.java) (36) · [CoverageHover.java](../../src/main/java/WayFarMap/client/integration/CoverageHover.java) (36)

*Отдельных файлов тестов за этим модулем не закреплено.*

<a id="audit-machine-coverage"></a>

**Технический аудит модуля «Зоны действия машин на клиенте»**

| Показатель | Результат |
| --- | --- |
| 8. Сложность | Методов и конструкторов — 186, p90 по CC — 11, максимум **32** у [ChargersLayer.draw](../../src/main/java/WayFarMap/client/integration/ChargersLayer.java#L408). Наибольшая сумма по классу — **154** у [ChargersLayer](../../src/main/java/WayFarMap/client/integration/ChargersLayer.java#L51). |
| 9. Граф зависимостей | Исходящих связей — 9, входящих — 3. [Список зависимостей по названиям](../Architecture/Dependencies.md#links-machine-coverage). |
| 10. Циклы | Кратчайший пример [Зоны действия машин на клиенте](#machine-coverage) → [Настройки мода](Configuration.md#mod-settings) → [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) → [Зоны действия машин на клиенте](#machine-coverage). Взаимных пар с участием модуля — 0. |
| 11. Дублирование | Пар фрагментов — 18, затронуто строк в модуле — 300. Максимум 262 токенов у [DronesLayer L209](../../src/main/java/WayFarMap/client/integration/DronesLayer.java#L209) и [ChargersLayer L392](../../src/main/java/WayFarMap/client/integration/ChargersLayer.java#L392). |
| 12. Глобальное состояние | Изменяемых полей `static` — 23, из них `volatile` — 0. Контейнеров `static final` — 6, ссылок `INSTANCE` — 6. |
| 13. Потокобезопасность | Сканер работает в конце клиентского тика после слоёв. Чтение мира, создание снимка и `GSON.toJson` идут на клиенте, а каждый слой передаёт готовую строку собственному потоку записи. Задержку сериализации следует измерять на клиентском тике. |
| 14. Удержание RAM и VRAM | При обрыве обхода `MachineScanner` сбрасывает ссылку на мир, но `FlightLayer.controllers` может хранить его через `TileEntity` до нового обхода. Список очищается при старте и нормальном завершении сканирования. Отключённый слой также может пропустить очистку `seen` из-за раннего возврата из `tick`. |
| 15. Покрытие JaCoCo | Файлы 0/12. Вне стенда JUnit, покрытие неизвестно. |
| 16. Замер на стенде | Замера в JUnit нет. |
| CPU в игре | Радиус 14–32 чанка даёт от 43 до 212 позиций за тик, число машин в одном чанке не ограничено этим бюджетом. Измерять отдельно завершение обхода и расчёт контуров. Для `K` кругов одного приоритета возможны `O(K²)` проверок соседства плюс сортировка интервалов. |
| RAM в игре | Базовые поля точки занимают `16 × N` байт на `N` машин, сверх этого нужны поля слоя и индексы. Для `M` кандидатов в запрос создаются `M` массивов из четырёх `int`. Очередь оставляет до 256 массивов, то есть 4 КиБ чисел без заголовков. |
| GPU в игре | Для каждого среза радиусом свыше 0,5 пикселя `CoverageDrawer` дважды заполняет глубину и один раз рисует цвет. Контуры проходят ещё дважды. Используется общий буфер глубины. |
| 17. Трудоёмкость | **2–4 чел.-дн.** Очередь II. Добавить общий путь отмены сканирования с очисткой временных ссылок даже после отключения слоя. В тесте выйти после обнаружения контроллера до конца обхода и повторить с исключением. Список контроллеров и временные наборы должны стать пустыми без входа в следующий мир. |

Проверенные участки — [MachineScanner L96](../../src/main/java/WayFarMap/client/integration/MachineScanner.java#L96) · [CoverageLayer L70](../../src/main/java/WayFarMap/client/integration/CoverageLayer.java#L70) · [FlightLayer L112](../../src/main/java/WayFarMap/client/integration/FlightLayer.java#L112) · [CoverageDrawer L291](../../src/main/java/WayFarMap/client/integration/CoverageDrawer.java#L291).

[Методика измерений](../Analysis/CodeQuality.md#audit-method) · [Сводка](../README.md#audit) · [План изменений](../Roadmap/Refactoring.md#roadmap)

[К разделу «Сеть, сервер и интеграции»](../README.md#multiplayer-and-integrations) · [К списку модулей](../README.md#index)

<a id="server-machine-data"></a>

### Серверные данные о машинах

**1. Структура**

`MachineServer` обслуживает запросы машин и загрязнения. `WirelessServer` и `Ae2Wireless` получают точки доступа сетей AE2, связанных с терминалами игрока. `MachinePoint` и `WirelessPoint` описывают передаваемые данные. Адаптеры оборудования используются также клиентским сканером.

**2. Реализация**

Получив `Hello`, сервер отправляет пустые списки поддерживаемых слоёв машин. Клиент передаёт интересующие позиции. `loadedTile()` проверяет измерение, высоту и наличие загруженного чанка. `answer()` собирает сведения о режиме, дальности и активности. Изменения отправляются при сравнении с предыдущим ответом, одинаковый список обновляется по истечении трёх секунд при следующей проверке. Для AE2 отдельно сравниваются точки доступа и признак неограниченной дальности.

**3. Архитектура**

Обе службы обрабатывают очереди в конце серверного тика. Основной период опроса составляет 40 тиков. `MachineServer` дополнительно реагирует на запросы и сроки обновления. Состояние разделено по UUID игроков и очищается при остановке.

**4. Рефлексия**

`GtMeta` кэширует результат поиска `getMetaTileEntity`, включая отсутствие метода. `Chargers` читает параметры GregTech и Ender IO, `DroneCentres` — закрытое поле `droneLevel`, `MobGuards` и `FlightZones` — дальность и состояние устройств. Адаптеры используют `Class.forName`, поля, `setAccessible` и `invoke`. `Ae2Wireless` ищет `BaublesApi.getBaubles` и пропускает дополнительный инвентарь при отсутствии API.

Прямые обращения в коде — [Ae2Wireless, строка 140](../../src/main/java/WayFarMap/share/Ae2Wireless.java#L140), [Chargers, строка 60](../../src/main/java/WayFarMap/share/Chargers.java#L60), [DroneCentres, строка 54](../../src/main/java/WayFarMap/share/DroneCentres.java#L54), [FlightZones, строка 70](../../src/main/java/WayFarMap/share/FlightZones.java#L70), [GtMeta, строка 29](../../src/main/java/WayFarMap/share/GtMeta.java#L29), [MobGuards, строка 66](../../src/main/java/WayFarMap/share/MobGuards.java#L66).

**5. Оценка реализации — 3 из 5**

Опрашиваются конкретные позиции без принудительной загрузки чанков. Исключение, вышедшее из адаптера в общий цикл `MachineServer`, устанавливает единый флаг `broken` и может остановить обновление остальных слоёв этой службы.

**6. Возможные улучшения**

Изолировать отказы по типам устройств и ограничить работу за тик. Проверить несовместимый адаптер зарядных станций одновременно с исправным слоем полёта, затем измерить задержку ответов при одновременных запросах нескольких игроков.

**7. Статистика**

| Набор | Файлов | Всего строк | Код | Только комментарии | Пустые |
|---|---:|---:|---:|---:|---:|
| `main` | 10 | 1 592 | 1 253 | 168 | 171 |

**main** · [MachineServer.java](../../src/main/java/WayFarMap/share/MachineServer.java) (321) · [Chargers.java](../../src/main/java/WayFarMap/share/Chargers.java) (203) · [FlightZones.java](../../src/main/java/WayFarMap/share/FlightZones.java) (148) · [Ae2Wireless.java](../../src/main/java/WayFarMap/share/Ae2Wireless.java) (134) · [MobGuards.java](../../src/main/java/WayFarMap/share/MobGuards.java) (113) · [DroneCentres.java](../../src/main/java/WayFarMap/share/DroneCentres.java) (100) · [WirelessServer.java](../../src/main/java/WayFarMap/share/WirelessServer.java) (89) · [MachinePoint.java](../../src/main/java/WayFarMap/share/MachinePoint.java) (60) · [WirelessPoint.java](../../src/main/java/WayFarMap/share/WirelessPoint.java) (44) · [GtMeta.java](../../src/main/java/WayFarMap/share/GtMeta.java) (41)

*Отдельных файлов тестов за этим модулем не закреплено.*

<a id="audit-server-machine-data"></a>

**Технический аудит модуля «Серверные данные о машинах»**

| Показатель | Результат |
| --- | --- |
| 8. Сложность | Методов и конструкторов — 105, p90 по CC — 6, максимум **27** у [MachineServer.onServerTick](../../src/main/java/WayFarMap/share/MachineServer.java#L95). Наибольшая сумма по классу — **87** у [MachineServer](../../src/main/java/WayFarMap/share/MachineServer.java#L34). |
| 9. Граф зависимостей | Исходящих связей — 4, входящих — 3. [Список зависимостей по названиям](../Architecture/Dependencies.md#links-server-machine-data). |
| 10. Циклы | Кратчайший пример [Серверные данные о машинах](#server-machine-data) → [Сетевой протокол и службы сервера](Network.md#network-protocol) → [Серверные данные о машинах](#server-machine-data). Взаимных пар с участием модуля — 1. |
| 11. Дублирование | Совпадений от 100 токенов и 10 строк по принятой методике нет. |
| 12. Глобальное состояние | Изменяемых полей `static` — 41, из них `volatile` — 7. Контейнеров `static final` — 5, ссылок `INSTANCE` — 2. |
| 13. Потокобезопасность | Обе службы разбирают `inbox` на серверном тике и читают только загруженные машины. В одиночной игре адаптеры используются также клиентом, поэтому `GtMeta` кэширует методы в `ConcurrentHashMap`, а `Chargers` публикует результат поиска через `volatile` после синхронизированной инициализации. |
| 14. Удержание RAM и VRAM | В штатном режиме службы удаляют записи отключившихся игроков при очередном обходе и очищают состояние в `stop`. После ошибки флаг `broken` останавливает разбор очереди, но `receive` по-прежнему может добавлять сообщения с игроками и удерживать их миры до остановки сервера. |
| 15. Покрытие JaCoCo | Файлы 2/10. Строки 0/63 (0,0 %). Ветви 0/34 (0,0 %). В выборке `MachinePoint`, `WirelessPoint`. |
| 16. Замер на стенде | В измеренной части JUnit не вызвал код модуля. |
| CPU в игре | При полном опросе четырёх слоёв проверяется до `4 × 256` позиций на игрока. Загрязнение при радиусе 64 требует 16 641 проверки, не чаще раза в секунду на игрока. Измерять пиковую длительность тика при совпадении запросов с обходом сетей AE2. |
| RAM в игре | Четыре полных списка координат требуют `4 × 256 × 16` байт чисел на игрока, то есть 16 КиБ без объектов и ответов. Для загрязнения при радиусе `r` и `n` найденных чанках исходные массивы и копии занимают `8 × ((2r + 1)² + n)` байт. |
| GPU в игре | Службы формируют списки точек и пакеты на сервере. Прямых вызовов GPU нет. |
| 17. Трудоёмкость | **2–3 чел.-дн.** Очередь II. При отключении каждой службы после ошибки очищать её очередь и кэши, прекращать приём до следующего запуска. Тест с исключением адаптера, последующими сообщениями и перезапуском должен подтвердить пустую очередь, отсутствие ссылок на прежних игроков и восстановление опроса. |

Проверенные участки — [MachineServer L89](../../src/main/java/WayFarMap/share/MachineServer.java#L89) · [MachineServer L169](../../src/main/java/WayFarMap/share/MachineServer.java#L169) · [MachineServer L202](../../src/main/java/WayFarMap/share/MachineServer.java#L202) · [WirelessServer L62](../../src/main/java/WayFarMap/share/WirelessServer.java#L62).

[Методика измерений](../Analysis/CodeQuality.md#audit-method) · [Сводка](../README.md#audit) · [План изменений](../Roadmap/Refactoring.md#roadmap)

[К разделу «Сеть, сервер и интеграции»](../README.md#multiplayer-and-integrations) · [К списку модулей](../README.md#index)

---

[К оглавлению](../README.md) · [Все модули](../README.md#index) · [Связи](../Architecture/Dependencies.md#graph) · [Проверки](../Testing/TestMatrix.md)
