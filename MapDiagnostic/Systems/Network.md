# Сетевой протокол и сервер

[Оглавление](../README.md) · [Интеграции](Integrations.md) · [Регистрации](#packets) · [Форматы](#formats) · [Обмен и отказы](#flows) · [Проверка](#net-checks)

Для диагностики сначала определите, **какая служба должна ответить**. Командная карта и метки требуют ServerUtilities на сервере. AE2 и машинные слои объявляют возможности отдельно. Права на загрузку областей и телепортацию сервер сообщает при входе независимо от командной карты. Отсутствие ответа `Hello` само по себе ничего не говорит о работе этих служб.

**Модули** · [Сетевой протокол и службы сервера](#network-protocol) · [Синхронизация командной карты](#team-map-sync) · [Командные метки и отправка в чат](#team-waypoints) · [Загрузка выбранной области мира](#area-loading) · [Телепортация по карте](#teleportation)

<a id="packets"></a>

## Что регистрирует мод

[Мод](../../src/main/java/WayFarMap/WayFarMap.java#L15) рассчитан на Minecraft 1.7.10 и задаёт `acceptableRemoteVersions = "*"`. В [preInit](../../src/main/java/WayFarMap/CommonProxy.java#L19) обе стороны создают канал `wayfarmap` через `SimpleNetworkWrapper`. В [реестре](../../src/main/java/WayFarMap/share/ShareNetwork.java#L61) **22 регистрации, 18 разных классов сообщений**. ID 4 пропущен. Для сервера зарегистрировано 9 обработчиков, для клиента 13. Стрелка указывает получателя. В столбце размера учитываются только байты `toBytes`. Параметры формул расшифрованы ниже.

| ID регистрации | Направление | Сообщение | Обработчик | Когда отправляется | Байт в теле |
|---:|---|---|---|---|---|
| 0 | К → С | [`Hello`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L99) | [`HelloToServer`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L1106) | Один раз после получения UUID локальной карты | Обычно 24 |
| 1 | С → К | [`Hello`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L99) | [`HelloToClient`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L1138) | В ответ и при смене команды | `8 + t + g` |
| 2 | К → С | [`Chunks`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L161) | [`ChunksToServer`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L1128) | Сканирование, догрузка старой карты, повтор | `9 + B` или `17 + B` |
| 3 | С → К | [`Chunks`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L161) | [`ChunksToClient`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L1165) | Синхронизация и новые данные других игроков | `9 + B` |
| 5 | С → К | [`Teammates`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L253) | [`TeammatesToClient`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L1147) | Каждый десятый тик, пустой список один раз до изменения | `2 + Σ(50 + имя)` |
| 6 | С → К | [`LoadBatch`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L308) | [`LoadBatchToClient`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L753) | После передачи очередной партии чанков мира | `97 + 8w` |
| 7 | К → С | [`LoadDone`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L404) | [`LoadDoneToServer`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L762) | Завершение обработки партии | 8 |
| 8 | К → С | [`LoadChunks`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L432) | [`LoadChunksToServer`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L771) | Добавление или снятие выделения частями | `11 + 8n`, до 24 011 |
| 9 | К → С | [`SavedRequest`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L486) | [`SavedRequestToServer`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L780) | Запрос видимых регионов с интервалом от 250 мс | `4 + 8n`, до 516 |
| 10 | С → К | [`SavedChunks`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L547) | [`SavedChunksToClient`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L807) | По одной маске на регион для ID 9 или 19 | 140 |
| 11 | С → К | [`LoadAllowed`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L578) | [`LoadAllowedToClient`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L825) | Вход, новый объект игрока, изменение прав | 3, у старых 1–2 |
| 12 | С → К | [`LoadEnded`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L616) | [`LoadEndedToClient`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L816) | Конец, отмена, замена задания или вход без задания | 5 |
| 13 | К → С | [`Waypoints`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L648) | [`WaypointsToServer`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L735) | Список своих UUID при входе в команду, затем изменения при сохранении | Снимок до 8 201, изменения до 32 700 |
| 14 | С → К | [`Waypoints`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L648) | [`WaypointsToClient`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L744) | Список чужих UUID, затем содержимое и изменения | Снимок `9 + 16n`, изменения до 32 700 |
| 15 | К → С | [`TeleportRequest`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L838) | [`TeleportToServer`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L1097) | Действие игрока при доступной серверной телепортации | 16 |
| 16 | С → К | [`Wireless`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L873) | [`WirelessToClient`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L1088) | После приветствия, далее при изменении сети AE2 | `5 + 21n`, до 86 021 |
| 17 | С → К | [`MachineList`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L913) | [`MachinesToClient`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L1068) | Объявление слоя, новый снимок или обновление | `9 + 24(p + f)` |
| 18 | К → С | [`MachineAsk`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L1029) | [`MachineAskToServer`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L1077) | Первый и изменившийся набор позиций, для загрязнения по таймеру | `5 + 16n`, до 4 101 |
| 19 | К → С | [`SavedScan`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L522) | [`SavedScanToServer`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L789) | Поиск пропущенных чанков по всем файлам измерения | 8 |
| 20 | С → К | [`SavedScan`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L522) | [`SavedScanToClient`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L798) | Конец выдачи масок, включая пустой результат | 8 |
| 21 | С → К | [`PollutionData`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L979) | [`PollutionToClient`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L1019) | Ответ на принятый запрос слоя 4 | `16 + 8n`, до 133 144 |
| 22 | С → К | [`UploadAck`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L231) | [`UploadAckToClient`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L1156) | После успешной записи для ненулевой квитанции | 8 |

### Почему ID при отправке может отличаться

В исходниках FML ветки `1.7.10` [SimpleNetworkWrapper](https://github.com/MinecraftForge/FML/blob/1.7.10/src/main/java/cpw/mods/fml/common/network/simpleimpl/SimpleNetworkWrapper.java#L89) создаёт один кодек для двух сторон. При [регистрации](https://github.com/MinecraftForge/FML/blob/1.7.10/src/main/java/cpw/mods/fml/common/network/simpleimpl/SimpleNetworkWrapper.java#L129) сторона выбирает цепочку обработчиков. [Кодек FML](https://github.com/MinecraftForge/FML/blob/1.7.10/src/main/java/cpw/mods/fml/common/network/FMLIndexedMessageToMessageCodec.java#L35) сохраняет обе связи `ID → класс`, а в обратном направлении последний ID замещает предыдущий. Он записывает один байт ID перед [вызовом toBytes](https://github.com/MinecraftForge/FML/blob/1.7.10/src/main/java/cpw/mods/fml/common/network/simpleimpl/SimpleIndexedCodec.java#L9).

По этой реализации для `Hello` ожидается **1** в обоих направлениях, для `Chunks` **3**, для `Waypoints` **14**, для `SavedScan` **20**. Оба зарегистрированных ID каждого класса по-прежнему распознаются при чтении. Так объясняется разница между номером строки реестра и байтом, который следует искать при сверке журнала транспорта. Вывод получен из кода FML. Фактическая сборка с патчами модпака и живой трафик здесь не проверялись.

<a id="formats"></a>

## Двоичные форматы

Поля перечислены в порядке записи. В `ByteBuf` с обычным порядком байтов и в `DataOutput` первым идёт старший байт. `b` означает однобайтовый `byte`, `?` — однобайтовый `boolean`, `s` — двухбайтовый `short`, `i` и `f` — четырёхбайтовые `int` и `float`, `l` и `d` — восьмибайтовые `long` и `double`. `UUID` занимает 16 байт, сначала старшие 64 бита. Квадратные скобки обозначают необязательную часть, `n × (...)` — повтор записи. Числа относятся к одному адресату и исключают ID, оболочку канала, заголовки Minecraft и транспорта.

### Приветствие, карта, участники

- [`Hello`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L124) передаёт `protocol i, team строка, [mapGroup строка, [mapId UUID]]`. Каждая строка имеет длину `s` в байтах и обычный UTF-8. Обозначим длины текста через `t` и `g`. Минимальный старый вариант занимает `6 + t`, оба текста `8 + t + g`, вариант с UUID `24 + t + g`. Клиент версии 6 ставит перед UUID две пустые строки. Сервер отправляет оба текста без UUID. Чтение каждой длины ограничено диапазоном 0–64, запись такого ограничения не имеет. В рамках этих длин серверный ответ занимает до 136 байт. Лишние байты слишком длинной строки не пропускаются автоматически.
- [`Chunks`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L188) передаёт `dimension i, backfill ?, B i, B байт zlib, [receipt l]`. Внутри потока `DeflaterOutputStream` лежат `count s, count × ChunkRecord`. Сжатое тело кэшируется на объекте при первой отправке. Флаг и квитанция пишутся отдельно при каждом вызове. Квитанция присутствует только при ненулевом значении. Читатель берёт длину в пределах оставшихся байт, читает квитанцию при остатке от 8 байт и принимает от 0 до 64 записей. При `IOException` распаковки список очищается и появляется `Bad team map message`. Декодирование оболочки выполняется раньше этого перехвата.
- [`ChunkRecord`](../../src/main/java/WayFarMap/share/ChunkRecord.java#L27) содержит `chunkX i, chunkZ i, layer b, time l, 256 × colors i, 256 × extra b, hasBiomes ?, [256 × biomes b]`. Слой −1 означает поверхность, 0–15 обозначают пещеры. За пределами диапазона чтение прерывается. Порядок колонок `z × 16 + x`. Для поверхности в `extra` попадает высота, в `biomes` — ID биома плюс 1, ноль означает неизвестный биом. [Клиент](../../src/main/java/WayFarMap/client/map/TeamMapClient.java#L309) так же кодирует ID выше 254 как неизвестные. `time` задаётся в миллисекундах. Геометрия 3D сюда не входит.
- [`UploadAck`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L230) состоит только из `receipt l`. В нём нет номера измерения, результата по отдельным чанкам или кода ошибки.
- [`Teammates`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L268) содержит `count s, count × (id UUID, name строка, dimension i, x d, y d, z d, yaw f)`. Строка кодируется как в `Hello`. Читаются до 256 игроков, имя до 64 байт. При этих длинах получится до 29 186 байт. Писатель обходит весь список без симметричного ограничения. Отрицательный счётчик не даёт итераций.

**Сколько данных сжимается.** Одна запись занимает 1 298 байт без биомов и 1 554 с ними. С учётом счётчика полная партия из 16 записей занимает до сжатия 20 770–24 866 байт, из 32 записей 41 538–49 730, а верхняя граница чтения для 64 записей составляет 99 458 байт. Это длина полезных полей распакованного потока. Фактический `B` зависит от данных, у несжимаемого содержимого он может быть больше исходной длины. [Комментарий к пределам](../../src/main/java/WayFarMap/share/ShareNetwork.java#L49) ориентируется на 32 КиБ клиентского пакета. В самом `Chunks.toBytes` нет проверки этого бюджета.

### Загрузка территории и перемещение

| Тип | Поля по порядку | Пределы и смысл |
|---|---|---|
| [`LoadBatch`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L334) | `job i, index i, dimension i, with3d ?, innerX0 i, innerZ0 i, innerX1 i, innerZ1 i, outerX0 i, outerZ0 i, outerX1 i, outerZ1 i, doneBefore l, total l, viewDistance i, sent i, reloaded i, missing i, serverMs i, workMs i, w i, w × picked l, [watched i, alreadyWatched i]` | Прямоугольники включают края. Наружный добавляет соседей. Бит `(z − innerZ0) × ширина + x − innerX0` выбирает чанк. При `w ≤ 0` обрабатывается весь внутренний прямоугольник. Без двух счётчиков в конце длина `89 + 8w`, при чтении они остаются нулевыми |
| [`LoadDone`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L415) | `job i, index i` | Один ответ относится к одной ожидаемой партии |
| [`LoadChunks`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L459) | `remove ?, with3d ?, savedOnly ?, seq i, n i, n × chunks l` | До 3 000 чанков на часть. [Упаковка](../../src/main/java/WayFarMap/client/map/ChunkLoadView.java#L105) хранит X в старших 32 битах, Z в младших. Измерение определяется на сервере |
| [`SavedRequest`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L499) | `n i, n × (regionX i, regionZ i)` | До 64 пар координат регионов. Измерение берётся у игрока |
| [`SavedChunks`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L552) | `dimension i, regionX i, regionZ i, 16 × bits l` | 1 024 бита, `localZ × 32 + localX`. Учитываются сохранённые и уже загруженные чанки |
| [`SavedScan`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L533) | `dimension i, regions i` | В запросе `regions = 0`. В ответе передаётся число файлов регионов |
| [`LoadAllowed`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L596) | `allowed ?, [teleport ?, [scan ?]]` | Права на `wf` и `tp` раздельны. `scan` означает поддержку полного обхода. Отсутствующие флаги читаются как `false` |
| [`LoadEnded`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L630) | `seq i, finished ?` | Снимает ожидание до `seq` включительно. `Integer.MAX_VALUE` охватывает всё, `finished` отличает завершение от прерывания |
| [`TeleportRequest`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L851) | `dimension i, x i, y i, z i` | Координаты в блоках. Значение `y = 0` запрашивает подбор высоты |

[Сторона партии](../../src/main/java/WayFarMap/Config.java#L1976) задаётся от 4 до 32 чанков, обычно 8. При наличии маски [сервер выделяет](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L1146) `ceil(площадь / 64)` слов. Для 8 × 8 это 105 байт всего, при 32 × 32 до 225 байт. Ограничение читателя в 1 024 слова допускает до 8 289 байт с современным окончанием. Оно не проверяет соответствие размеров маски размерам прямоугольника. В `LoadChunks` и `SavedRequest` проверяют верхнюю границу длины, отрицательные значения перед выделением массива отдельно не исключены. Общей проверки остатка перед каждым фиксированным полем в канале нет.

### Метки, сети и машины

- [`Waypoints`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L694) передаёт `full ?, n i, n × id UUID, m i, m × SharedWaypoint`. Размер `9 + 16n + Σразмеров меток`. При `full` UUID задают полный состав, без флага указывают удаления. Для чтения `n ≤ 8 192` и `m ≤ 8` применяются по отдельности. Если чтение вызывает `IOException` или `RuntimeException`, оба списка очищаются, `full` снимается. Ограничение через `min` не пропускает избыточные элементы перед следующим полем.
- [`SharedWaypoint`](../../src/main/java/WayFarMap/share/SharedWaypoint.java#L29) записывается как `id UUID, hasOwner ?, [owner UUID], ownerName UTF, name UTF, x i, y i, z i, dimension i, outlineColor i, iconItem UTF, iconMeta i, iconNbt UTF, symbol UTF, group UTF, beam ?`. `UTF` здесь означает Java `writeUTF` с беззнаковой двухбайтовой длиной в байтах модифицированного UTF-8. Минимум 54 байта плюс 16 при наличии владельца и байты шести текстов. После чтения `ownerName` и `name` ограничены 64 кодовыми единицами UTF-16 каждый, `iconItem` — 128, `symbol` и `group` — 32. `iconNbt` длиннее 3 000 заменяется пустой строкой.
- [`Wireless`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L887) содержит `infinite ?, n i, n × WirelessPoint`. Писатель и читатель ограничивают число точек 4 096. Одна [точка AE2](../../src/main/java/WayFarMap/share/WirelessPoint.java#L25) передаёт `dimension i, x i, y i, z i, range f, active ?`. `infinite` относится к набору терминалов игрока.
- [`MachineList`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L931) содержит `layer b, p i, p × MachinePoint, f i, f × MachinePoint`. Здесь `p` — число обычных точек, `f` — число точек `foreign`, до 256 в каждом списке. [Запись](../../src/main/java/WayFarMap/share/MachinePoint.java#L30) занимает 24 байта и содержит `kind b, dimension i, x i, y i, z i, tier b, mode b, range f, active ?`. Пустое объявление слоя занимает 9 байт. Формат допускает 12 297 байт, штатный [ответ по позициям](../../src/main/java/WayFarMap/share/MachineServer.java#L226) распределяет до 256 результатов между списками и занимает до 6 153 байт.
- [`MachineAsk`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L1043) передаёт `layer b, n i, n × (dimension i, x i, y i, z i)`. Декодер отбрасывает запрос с `layer` вне 0–4 или `n` вне 0–256. [Коды слоёв](../../src/main/java/WayFarMap/share/ShareNetwork.java#L920) — 0 зарядники, 1 дроны, 2 защита от мобов, 3 полёт, 4 загрязнение. Для последнего штатный запрос содержит одну четвёрку `(dimension, radius, 0, 0)` и занимает 21 байт.
- [`PollutionData`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L988) содержит `dimension i, chunkX i, chunkZ i, n i, n × (dx s, dz s, value i)`. Центр задан в чанках. Декодер ограничивает `n` диапазоном 0–16 641, нулевое значение загрязнения передаётся для очистки старых данных. При клиентском радиусе 32 квадрат содержит до 4 225 записей, или 33 816 байт. При серверном максимуме 64 квадрат достигает 129 × 129 чанков.

<a id="flows"></a>

## Порядок обмена, права и восстановление

[ServerServices](../../src/main/java/WayFarMap/share/ServerServices.java#L15) сбрасывает остатки предыдущей игры при старте и вызывает службы на тике сервера. Получателя определяет зарегистрированный обработчик, отправителя сервер берёт из `MessageContext`. [Клиентский прокси](../../src/main/java/WayFarMap/ClientProxy.java#L163) направляет сообщения в очереди карты, загрузки и слоёв. Чтение `fromBytes` уже прошло к моменту постановки. Входные `ConcurrentLinkedQueue` не имеют заданного предела, типичная обработка в фазе `END` опустошает их циклом. Квоты применения и записи действуют дальше по пути данных. Лимит записей в одном пакете не ограничивает суммарную очередь.

### Запуск и версии

1. [Клиент](../../src/main/java/WayFarMap/client/map/TeamMapClient.java#L109) ждёт игрока, мир и каталог, асинхронно читает или создаёт [`team-map-id.dat`](../../src/main/java/WayFarMap/client/map/MapIdentity.java#L20), при проблеме использует временный UUID. Затем отправляет `Hello` один раз, даже если локальный обмен картой отключён. Автоматического повтора приветствия по таймеру нет. Потеря мира или игрока сбрасывает флаги, входящие и исходящие данные, окна квитанций и сведения об участниках.
2. [Сервер](../../src/main/java/WayFarMap/share/ShareNetwork.java#L1115) пропускает приветствие от данного объекта игрока не чаще раза в 3 с. `WeakHashMap` сбрасывается при запуске и остановке. Приветствие передаётся независимо в `TeamMapServer`, `WirelessServer` и `MachineServer`. Проверка [объекта онлайн](../../src/main/java/WayFarMap/share/TeamMapServer.java#L268) отсекает оставшиеся сообщения предыдущего игрока. При отсутствии WayFarMap на сервере карта не получает подтверждения и командный обмен не начинается.
3. [Командная служба](../../src/main/java/WayFarMap/share/TeamMapServer.java#L294) активна при наличии `serverutilities`. Она определяет членство через [`SuTeams`](../../src/main/java/WayFarMap/share/SuTeams.java#L28), отвечает `Hello`, начинает синхронизацию и выдаёт метки. Имена команды и группы из клиентского приветствия не определяют права. При `shareMapWithEveryone` карта идёт в `everyone`, метки и позиции по-прежнему относятся к команде. [Смена состава](../../src/main/java/WayFarMap/share/TeamMapServer.java#L378) проверяется каждые 100 тиков. Для меток используется сохранённый `knownTeams`, поэтому новое членство может стать видимым с задержкой.
4. [Пороги](../../src/main/java/WayFarMap/share/ShareNetwork.java#L36) включают отдельные функции. Для меток нужна версия от 3 с обеих сторон, для серверного списка AE2 клиент от 4, для машин клиент от 5, для UUID карты и квитанций — от 6. Версия 6 текущая. Нет общего требования равенства номеров. [Клиент](../../src/main/java/WayFarMap/client/map/TeamMapClient.java#L227) использует `team` вместо отсутствующей `mapGroup`. При смене группы отменяет старую фоновую загрузку и очищает исходящие данные. Номера возможностей для `LoadAllowed` заменены необязательными флагами. Старый клиент не узнает новые типы автоматически.
5. [Раз в 10 тиков](../../src/main/java/WayFarMap/share/TeamMapServer.java#L344) сервер отправляет позиции прочих участников онлайн во всех измерениях. Повторные пустые списки подавляются. При расчётных 20 тиках/с это до двух обновлений в секунду на получателя. Время в тиках растёт при просадке TPS, сроки в миллисекундах проверяются по часам на очередном тике.

### Чанки команды и подтверждение записи

| Этап | Контроль и ограничения | Как проявляется задержка или отказ |
|---|---|---|
| [Сбор](../../src/main/java/WayFarMap/client/map/TeamMapClient.java#L274) | Активная группа, `shareMapWithTeam` и текущее измерение. Кэш последних 8 192 хешей пропускает повторы. Исходящая очередь вмещает 2 048 записей | При переполнении вытесняется самая старая запись. При смене измерения исходящая очередь и хеши очищаются |
| [Отправка](../../src/main/java/WayFarMap/client/map/TeamMapClient.java#L200) | Сначала повтор или свежая партия до 16 записей. Оставшийся бюджет используют для старой карты, до 8 новых записей за тик. Фоновая [очередь чтения](../../src/main/java/WayFarMap/client/map/TeamMapClient.java#L344) вмещает 256 записей | При 20 тиках/с ориентир для новых данных составляет 320 записей/с. Повтор старой партии отправляется целиком, даже если положительный остаток меньше её длины. Это не жёсткий предел трафика |
| [Приём](../../src/main/java/WayFarMap/share/TeamMapServer.java#L413) | Нужны предварительное приветствие, группа, зарегистрированное измерение и координаты чанка в пределах ±1 875 000 по обеим осям. Для свежих данных дополнительно требуются измерение игрока и расстояние до 96 чанков по каждой оси. `backfill` позволяет загрузить сохранённое из других мест | Если хотя бы одна запись не прошла проверку, отклоняется вся партия без квитанции. Сервер заменяет неположительное время на текущее и ограничивает будущее. Содержимое пикселей остаётся клиентским |
| [Очередь игрока](../../src/main/java/WayFarMap/share/UploadQueue.java#L8) | До 2 048 записей вместе с уже переданными писателю. Бюджет 400 записей обновляется раз в 1 000 мс. [Выделение регионов](../../src/main/java/WayFarMap/share/UploadLimits.java#L11) ограничено 120 новыми файлами за скользящие 60 с на UUID, общими для групп и измерений | Отказ `offer` не получает ответа. Бюджет новых регионов сохраняется при переподключении. При его исчерпании обработка может остановиться после части записей. Для старого протокола без квитанции партия откладывается в `delayed` |
| [Запись](../../src/main/java/WayFarMap/share/TeamMapServer.java#L445) | Один поток `WRITER`. [Обновление](../../src/main/java/WayFarMap/share/TeamMapServer.java#L731) заменяет только более старую запись. Новые данные возвращаются через `replies` и [рассылаются](../../src/main/java/WayFarMap/share/TeamMapServer.java#L501) остальным участникам текущей группы частями до 32 записей | Рассылка может предшествовать сохранению. Повтор той же версии допускается. Уже принятые записи при частичной неудаче не откатываются |
| [Квитанция](../../src/main/java/WayFarMap/share/TeamMapServer.java#L897) | [Каждые 5 с](../../src/main/java/WayFarMap/share/TeamMapServer.java#L172) планируется сброс при ожидающих квитанциях, каждые 30 с — общее сохранение. Подтверждение возможно, когда все затронутые регионы больше не `dirty` и [игрок, очередь и группа актуальны](../../src/main/java/WayFarMap/share/TeamMapServer.java#L492) | Ошибка записи оставляет `dirty`, ответа нет. ID 22 подтверждает запись принятой или более новой версии на сервере. Получение этих данных другими клиентами отдельной квитанции не имеет |
| [Применение](../../src/main/java/WayFarMap/client/map/TeamMapClient.java#L171) | Клиент ставит входящие чанки в очередь при `shareMapWithTeam`. За тик пробует первые 48 записей, затем продолжает до истечения 2 мс с начала обработки, максимум один обход исходной длины | Пока регион читается, запись возвращается в хвост. Очередь входящих чанков не имеет жёсткой ёмкости. Первые 48 попыток могут превысить бюджет времени |

**Повтор.** У [`UploadWindow`](../../src/main/java/WayFarMap/client/map/UploadWindow.java#L11) есть два независимых экземпляра для свежих данных и старой карты. Каждый хранит до 64 неподтверждённых пакетов. Первый повтор возможен через 12 с, всего до 15 повторов с прежним номером. Поздняя квитанция снимает ожидание, неизвестная игнорируется. Повтор свежей партии получает `backfill = true` на случай перемещения. По исчерпании попыток очищается кэш отправленных хешей. В [фоновом потоке](../../src/main/java/WayFarMap/client/map/TeamMapClient.java#L564) полностью молчащий слой можно пропустить после 24 с без первой квитанции. Проверка выполняется при наличии остатка бюджета. При неуспехе курсор слоя не продвигается.

**Повторный вход.** Есть два независимых направления учёта прогресса.

- На клиенте [`team-<группа>.v3.dat`](../../src/main/java/WayFarMap/client/map/TeamMapClient.java#L358) хранит сроки выгрузки по измерениям и слоям при квитанциях. Старый протокол ведёт отдельный `.v2.dat` и может отметить отправленное до успешной записи на сервере. Фоновая задача ждёт предшествующих сохранений, пропускает ранее полученное от команды, [обновляет курсор](../../src/main/java/WayFarMap/client/map/TeamMapClient.java#L511) лишь по завершении слоя без зарегистрированного сбоя. Временная ошибка чтения требует нового прохода, повреждение необязательной карты биомов допускает отправку рельефа.
- На сервере [`players.dat`](../../src/main/java/WayFarMap/share/TeamMapServer.java#L926) ведёт прогресс выдачи в группе для UUID игрока, измерения и [до 8 локальных карт](../../src/main/java/WayFarMap/share/MapSyncHistory.java#L12) с вытеснением самой старой. Без `mapId` действует прежняя запись игрока и [исключаются его собственные чанки](../../src/main/java/WayFarMap/share/TeamMapServer.java#L769). С `mapId` можно получить их на другой установке. [Синхронизация](../../src/main/java/WayFarMap/share/TeamMapServer.java#L577) начинает с текущего измерения и ближайших регионов, выдаёт до одного сообщения за тик на игрока сверх текущей рассылки. При ошибке чтения измерение не помечается завершённым. Контрольная точка отмечает серверную отправку. При обрыве до применения на клиенте нет отдельного подтверждения приёма ID 3.
- [При выходе](../../src/main/java/WayFarMap/share/TeamMapServer.java#L212) сервер завершает учёт синхронизации, удаляет состояние возможностей и очередь с квитанциями. Старая очередь без квитанций может доработать. При остановке сервер ждёт писателя, разбирает ответы, сохраняет состояние и очищает ссылки.

### Командные метки и чат

[Клиент](../../src/main/java/WayFarMap/client/waypoint/TeamWaypoints.java#L46) ждёт загрузки локальных точек, отбирает до 512 собственных общих меток с корректным UUID, исключает точки смерти. Сначала идёт атомарный список UUID, затем содержимое. [Сервер](../../src/main/java/WayFarMap/share/TeamWaypointServer.java#L73) разрешает удаление и правку только своего, назначает `owner` и `ownerName` по игроку, пропускает одинаковые записи, ограничивает автора 512 метками и рассылает изменения остальным. [Удаление меток выбывших](../../src/main/java/WayFarMap/share/TeamWaypointServer.java#L139) возможно лишь при известном составе команды. Запись `waypoints.bin` откладывается. При ошибке снова выставляется `dirty`. Отдельных квитанций нет, при следующем входе повторяется полная сверка.

[`Waypoints.parts`](../../src/main/java/WayFarMap/share/ShareNetwork.java#L662) разбивает удаления максимум по 2 043 UUID и изменения максимум по 8 меток. Размер каждого пакета изменений ограничен 32 700 байтами с учётом фактического `writeUTF`. [Серверный начальный снимок](../../src/main/java/WayFarMap/share/TeamWaypointServer.java#L51) отправляется целиком в обход `parts`. При 8 192 чужих UUID его длина равна 131 081 байту. Если UUID больше, декодер прекращает чтение списка раньше конца, а следующее поле может быть прочитано со смещением. До изменения формата важно проверить атомарность, сохранность локальных точек и восстановление после разрыва.

[Публикация в чат](../../src/main/java/WayFarMap/client/waypoint/WaypointShare.java#L34) использует обычную строку `[WFM]|name|x|y|z|dim|color|icon|group|beam` до 100 символов. При нехватке места исчезает значок, затем сокращаются имя и группа. В строке нет полного NBT и UUID владельца. [Разбор](../../src/main/java/WayFarMap/client/waypoint/WaypointShare.java#L105) игнорирует ошибки чисел, [клиентская команда](../../src/main/java/WayFarMap/client/waypoint/WaypointShare.java#L206) добавляет точку при выборе игрока. Состав получателей определяется чатом сервера.

### Область мира

1. [При входе и каждые 100 тиков](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L675) проверяются `canCommandSenderUseCommand(2, "wf")` и доступность `tp` в списке команд с учётом рангов. ID 11 обновляется при изменении прав или объекта игрока. Без задания при входе отправляется ID 12 со сбросом ожидания. [Команды](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L339) `/wf chunkload` и `/wf regionload` требуют уровень 2, принимают радиус от 1 до 2 048 чанков, `status` и `stop`. Для `regionload` есть режим `full`.
2. [Запрос видимой области](../../src/main/java/WayFarMap/client/map/ChunkLoadView.java#L542) обновляет известные маски через 30 с, неизвестные запрашивает повторно через 5 с. [Сервер](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L621) проверяет право `wf` и отвечает на каждую пару ID 9 в текущем измерении. Полный поиск ID 19 [запускается отдельно](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L581) после проверки права в измерении самого игрока. Поля запроса ID 19 не задают область на сервере. На игрока хранится один обход, до 16 регионов за тик, затем ID 20. При выходе или смене измерения обход снимается. [Клиент](../../src/main/java/WayFarMap/client/map/ChunkLoadMissing.java#L50) ждёт до 120 с, проверяет состояние и измерение завершения, затем фильтрует уже нанесённые или ожидаемые чанки. Отдельного номера обхода нет.
3. [Выбор](../../src/main/java/WayFarMap/client/map/ChunkLoadView.java#L136) делится на части с общим `seq`. [Сервер](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L802) принимает их по UUID игрока, проверяет `wf` при сборе и применении, сверяет измерение, объединяет уникальные координаты и проверяет [границу мира и максимум 131 072](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L256). Первый пакет задаёт флаги. Короткая часть завершает выбор, после полной ждут 10 тихих тиков. Новый `seq` завершает прежний набор. При объединении с остатком задания достаточно одного запроса 3D, а `savedOnly` сохраняется только при совпадении условий. Переполнение даёт `LoadEnded(seq, false)`.
4. [Серверная работа](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L739) получает общий бюджет по умолчанию 20 мс за тик, [клиентская](../../src/main/java/WayFarMap/client/map/ChunkLoadClient.java#L209) — 6 мс. У захвата 3D свой [срок](../../src/main/java/WayFarMap/client/map/ChunkLoadClient.java#L270). Разбор входящей очереди и обход файлов происходят до расчёта серверного срока. [Перед ID 6](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L1098) сервер передаёт настоящие чанки мира через `S26PacketMapChunkBulk` до [пяти за пакет](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L61), дополнительные пакеты блоков и события наблюдения. При партии 8 × 8 с полным кольцом это до 100 чанков и 20 групп S26. Их байты в размер ID 6 не входят.
5. [Клиент](../../src/main/java/WayFarMap/client/map/ChunkLoadClient.java#L152) ждёт прибытия до 30 с, в 3D даёт ещё 1 с дополнительным данным модов, обрабатывает доступное, освобождает дальние чанки и [отправляет ID 7](../../src/main/java/WayFarMap/client/map/ChunkLoadClient.java#L451). Пропуски возможны даже при подтверждении. [Сервер](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L773) принимает завершение только для ожидаемых UUID, `job` и `index`. При совпадении следующий шаг разрешён. Пока игрок на том же соединении, таймер повтора ожидаемой партии в [`work`](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L926) отсутствует. Повторной проверки прав внутри `work` нет.
6. Выход или другое измерение приостанавливают задание, возвращение допускает повтор текущей партии. [Прогресс](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L1170) сохраняется по завершении партий с интервалом 5 с и при остановке в [`data/wayfarmap_chunkload.dat`](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L1500). При старте восстанавливаются задания и индексы. Незавершённый сбор частей и обход файлов не восстанавливаются. [ID 12](../../src/main/java/WayFarMap/client/map/ChunkLoadView.java#L605) снимает ожидающие выделения до указанного номера.

### Телепортация

[Клиент](../../src/main/java/WayFarMap/client/Teleport.java#L91) использует `/tp` для своего измерения с известной высотой и правом на команду, иначе ID 15 при доступности `wf`, затем `/cofh tpx` при доступных CoFH и `tp` с запасной высотой 64. Дополнительная [проверка автодополнения](../../src/main/java/WayFarMap/client/Teleport.java#L214) использует `C14PacketTabComplete` и `S3APacketTabComplete` для `/tp` и `/cofh` вне чата. Между первой и второй просьбой интервал 1 с, до следующей пары 30 с, окно ответа 5 с.

[На сервере](../../src/main/java/WayFarMap/share/TeleportServer.java#L41) запрос проходит через очередь и требует игрока онлайн, живого персонажа, соединения, права `wf` уровня 2, зарегистрированного измерения и доступного мира. Высота 1–255 используется прямо. Иначе сервер ищет место над опорой и при этом может загрузить или создать чанк. Отдельной проверки пределов X/Z и подтверждения канала нет. Ошибка выполнения попадает в журнал. Повторного запроса по таймеру нет.

### Внешние источники

- [Сервер AE2](../../src/main/java/WayFarMap/share/WirelessServer.java#L62) после приветствия сразу проверяет связанный с терминалами набор, затем пересчитывает его каждые 40 тиков. При изменении отправляет полный ID 16, включая возможный пустой список. Повторное приветствие сбрасывает сохранённый результат. [Клиент](../../src/main/java/WayFarMap/client/integration/WirelessLayer.java#L60) хранит его до замены или сброса сеанса.
- [Служба машин](../../src/main/java/WayFarMap/share/MachineServer.java#L101) объявляет доступные слои пустыми ID 17. [Клиент](../../src/main/java/WayFarMap/client/integration/MachineCoverage.java#L40) после первого сообщения и [обхода примерно за 20 тиков](../../src/main/java/WayFarMap/client/integration/MachineScanner.java#L36) отправляет ID 18 при изменении набора координат. [Выбор](../../src/main/java/WayFarMap/client/integration/NearbyMachines.java#L20) отдаёт приоритет своему измерению и ближайшим машинам. Сервер учитывает последний запрос слоя после приветствия, отвечает по поступлению, проверяет изменения каждые 40 тиков или по ближайшему сроку обновления. [Повтор неизменившегося списка](../../src/main/java/WayFarMap/share/MachineServer.java#L274) намечен через 3 с, клиентский срок свежести 5 с.
- [Проверка машины](../../src/main/java/WayFarMap/share/MachineServer.java#L358) ограничена существующим миром, загруженным чанком, высотой 0–255 и действительным объектом блока. Принадлежность зарядника игроку влияет на список `foreign`. История личного обнаружения машины и близость игрока сервером отдельно не удостоверяются.
- [Загрязнение](../../src/main/java/WayFarMap/client/integration/PollutionLayer.java#L97) запрашивается при показе слоя после его объявления, по умолчанию раз в 5 с, [настройка](../../src/main/java/WayFarMap/Config.java#L1349) 2–60 с. [Сервер](../../src/main/java/WayFarMap/share/MachineServer.java#L154) ограничивает обход одним на игрока за секунду, проверяет текущее измерение и зажимает радиус до 1–64. Ответ содержит загруженные чанки с известным значением. При обрыве следующий запрос формируется после объявления слоя в новом сеансе.
- Ошибка серверного адаптера может установить `broken` до сброса службы. В этом состоянии обработка тиков прекращается, а методы приёма не проверяют этот флаг перед добавлением в очередь. Фактический рост памяти при таком отказе не измерялся. Детекторы, отдельные каналы [ServerUtilities](../../src/main/java/WayFarMap/client/integration/ClaimsLayer.java#L105) и [Opis](../../src/main/java/WayFarMap/client/integration/OpisLayer.java#L280) и варианты работы без ответов разобраны в [интеграциях](Integrations.md).
- [Проверка релизов](../../src/main/java/WayFarMap/client/UpdateChecker.java#L97) обращается отдельно по HTTPS к GitHub Releases один раз за игру, если включена. Тайм-аут соединения 5 с, чтения 10 с. Ни один ID канала для этого не используется.

<a id="net-checks"></a>

## Что проверено и как измерить трафик

**Проверка форматов.** Для этой ревизии локально сверены 31 пример для 18 классов сообщений на Java 8 с Netty 4.0.23.Final и заглушками окружения Minecraft и Forge. В каждом примере проверялись длина `ByteBuf` после `toBytes` и совпадение байтов после `fromBytes` и повторного `toBytes`. Для `Chunks` проверялась формула по полю `B` и отдельно длины обеих разновидностей `ChunkRecord`. Среди контрольных значений — 24 байта для клиентского приветствия, 225 для полной маски 32 × 32, 8 201 для снимка из 512 UUID и 33 816 для квадрата загрязнения 65 × 65. Это отдельная проверка формата на синтетических данных. Она не прибавлена к штатным тестам и не включает маршрутизацию FML.

[HelloTest](../../src/test/java/WayFarMap/share/HelloTest.java#L23) проверяет старые приветствия и необязательную квитанцию. [WaypointPacketsTest](../../src/test/java/WayFarMap/share/WaypointPacketsTest.java#L18) проверяет разбиение изменений с многобайтным текстом. [UploadWindowTest](../../src/test/java/WayFarMap/client/map/UploadWindowTest.java#L14), [BackfillTest](../../src/test/java/WayFarMap/client/map/BackfillTest.java#L20), [TeamStoreTest](../../src/test/java/WayFarMap/share/TeamStoreTest.java#L16), [UploadQueueTest](../../src/test/java/WayFarMap/share/UploadQueueTest.java#L12), [UploadLimitsTest](../../src/test/java/WayFarMap/share/UploadLimitsTest.java#L11) и [MapSyncHistoryTest](../../src/test/java/WayFarMap/share/MapSyncHistoryTest.java#L12) охватывают правила повторов, записи, очередей и независимость установок.

**Средний размер, p95 и фактические байты в секунду в игре неизвестны.** Для воспроизводимого замера на тестовом сервере можно сопоставить четыре фазы одинаковой длительности — вход с пустой картой, повторный вход, совместное исследование и загрузку области. Для каждой стороны и типа собирать изменение `writerIndex` за одно кодирование, число отправок и получателей, длину `B`, число записей, повторы, время до ID 22 и максимум очереди. Средний размер равен сумме длин тел, делённой на число отправок соответствующего типа. Для канала целиком учитываются повторные рассылки каждому получателю. Для сравнения с транспортом отдельно измеряются байты оболочки и трафик S26, блоков, других модов и чата.

## Карточки модулей

<a id="network-protocol"></a>

### Сетевой протокол и службы сервера

**1. Структура**

`ShareNetwork` описывает канал Forge, форматы сообщений и обработчики для обеих сторон. `ServerServices` связывает с событиями сервера пять служб. Это загрузка чанков, телепортация, командная карта, беспроводные сети AE2 и остальные машины.

**2. Реализация**

`register()` задаёт 22 регистрации в `SimpleNetworkWrapper`. Пакет `Hello` согласует возможности по версии протокола. Версия 3 добавляет метки, 4 — AE2, 5 — машины, 6 — UUID локальной карты и подтверждения записи. При чтении `Hello` проверяется, остались ли байты для дополнительных полей. Для `Chunks` клиент формирует пакеты до 16 записей, сервер — до 32. Сжатое представление можно повторно использовать при рассылке.

**3. Архитектура**

Обработчики передают сообщения серверным службам или клиентскому прокси, а очереди позволяют обрабатывать работу на тиках. `ServerServices.start()` очищает состояние предыдущего мира, включая ограничитель частоты приветствий. `tick()` вызывает доступные службы, `stop()` закрывает их при остановке.

**4. Рефлексия**

Прямой рефлексии нет. Forge получает типы обработчиков и пакетов через литералы классов. Чтение и запись полей реализованы явно методами `fromBytes` и `toBytes`.

**5. Оценка реализации — 4 из 5**

Поддержка старых клиентов проверяется в `HelloTest`. Риск сопровождения связан с тем, что номера сообщений, двоичные форматы и маршрутизация разных функций собраны в одном классе. При изменении порядка полей простая проверка компиляции не обнаружит несовместимость.

**6. Возможные улучшения**

Разнести форматы по семействам, сохранив единую таблицу идентификаторов. Добавить тест уникальности регистраций и контрольные последовательности байтов от разных версий. Проверять чтение старых и усечённых сообщений независимо от текущего кодировщика.

**7. Статистика**

| Набор | Файлов | Всего строк | Код | Только комментарии | Пустые |
|---|---:|---:|---:|---:|---:|
| `main` | 2 | 1 232 | 916 | 134 | 182 |
| `test` | 1 | 89 | 78 | 0 | 11 |

**main** · [ShareNetwork.java](../../src/main/java/WayFarMap/share/ShareNetwork.java) (869) · [ServerServices.java](../../src/main/java/WayFarMap/share/ServerServices.java) (47)

**test** · [HelloTest.java](../../src/test/java/WayFarMap/share/HelloTest.java) (78)

<a id="audit-network-protocol"></a>

**Технический аудит модуля «Сетевой протокол и службы сервера»**

| Показатель | Результат |
| --- | --- |
| 8. Сложность | Методов и конструкторов — 104, p90 по CC — 4, максимум **8** у [Waypoints.parts](../../src/main/java/WayFarMap/share/ShareNetwork.java#L662). Наибольшая сумма по классу — **17** у [Hello](../../src/main/java/WayFarMap/share/ShareNetwork.java#L99). |
| 9. Граф зависимостей | Исходящих связей — 6, входящих — 8. [Список зависимостей по названиям](../Architecture/Dependencies.md#links-network-protocol). |
| 10. Циклы | Кратчайший пример [Сетевой протокол и службы сервера](#network-protocol) → [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) → [Сетевой протокол и службы сервера](#network-protocol). Взаимных пар с участием модуля — 6. |
| 11. Дублирование | Совпадений от 100 токенов и 10 строк по принятой методике нет. |
| 12. Глобальное состояние | Изменяемых полей `static` — 1, из них `volatile` — 0. Контейнеров `static final` — 1, ссылок `INSTANCE` — 1. |
| 13. Потокобезопасность | Код рассчитывает, что Forge вызывает обработчики на основном потоке соответствующей стороны. У `HelloToServer.NEXT` нет блокировки, поэтому проверка интервала в 3 с, обновление и сброс при смене мира должны оставаться на серверном потоке. |
| 14. Удержание RAM и VRAM | Слабые ключи `NEXT` не удерживают игрока, а `start` и `stop` очищают таблицу. Пакет `Chunks` хранит записи и кэш `encoded` до освобождения последней ссылки на пакет. Изменять записи после первой отправки нельзя, иначе кэш устареет. |
| 15. Покрытие JaCoCo | Файлы 1/2. Строки 117/542 (21,6 %). Ветви 47/132 (35,6 %). В выборке `ShareNetwork`. |
| 16. Замер на стенде | За один прогон тестов медиана времени CPU составила **8,280 мс**, выделено в куче **806,14 КиБ**. |
| CPU в игре | Сравнить время первого сжатия, повторных отправок и распаковки. При последовательной рассылке пакет из `N` записей сжимается один раз, затем на каждого получателя копируется `B` байт сжатых данных. Декодер допускает до 64 записей. |
| RAM в игре | На чтении `Chunks` временно нужны `B` байт для входной копии и от 1 280 до 1 536 байт массивов на запись, до 96 КиБ массивов при 64 записях. Буферы библиотеки и объекты считаются отдельно. |
| GPU в игре | Кодирование и маршрутизация выполняются на CPU. Собственных ресурсов GPU нет. |
| 17. Трудоёмкость | **2–3 чел.-дн.** Очередь III. Закрепить неизменность отправляемого `Chunks` после первого кодирования, отделив готовые байты от коллекции записей. При повторной рассылке тест должен подтвердить одно сжатие и одинаковый блок данных, сохраняя возможность изменить флаг `backfill` при повторе. |

Проверенные участки — [ShareNetwork L188](../../src/main/java/WayFarMap/share/ShareNetwork.java#L188) · [ShareNetwork L208](../../src/main/java/WayFarMap/share/ShareNetwork.java#L208) · [ShareNetwork L1116](../../src/main/java/WayFarMap/share/ShareNetwork.java#L1116) · [ServerServices L16](../../src/main/java/WayFarMap/share/ServerServices.java#L16).

[Методика измерений](../Analysis/CodeQuality.md#audit-method) · [Сводка](../README.md#audit) · [План изменений](../Roadmap/Refactoring.md#roadmap)

[К разделу «Сеть, сервер и интеграции»](../README.md#multiplayer-and-integrations) · [К списку модулей](../README.md#index)

<a id="team-map-sync"></a>

### Синхронизация командной карты

**1. Структура**

`TeamMapClient` управляет обменом рельефом, `MapIdentity` идентифицирует локальную карту, `TeamMates` сглаживает движение игроков. На сервере `TeamMapServer` координирует команды, `TeamStore` хранит регионы, `Sync` догружает историю. `TeamFiles` отвечает за форматы, `TeamMerge` переносит старые командные регионы в общую карту.

**2. Реализация**

После `Hello` клиент получает группу карты. Новые данные и старые слои из фоновой задачи `Backfill` передаются как `ChunkRecord` с цветами 16×16, дополнительным слоем и, для поверхности, биомами. Сервер ограничивает очередь игрока 2 048 записями, обработку — 400 записями за секунду, создание регионов — 120 за минуту. Рассылка товарищам и подтверждение автору разделены. При наличии ожидающих подтверждений сервер записывает изменения с интервалом 5 секунд. `UploadWindow` повторяет пакет через 12 секунд с прежним номером.

**3. Архитектура**

Индексация, чтение и запись регионов идут последовательно в `WRITER`, ответы возвращаются на серверный тик. `MapSyncHistory` помнит позиции по измерениям для восьми локальных карт игрока. Отдельный `ServerSave` объединяет ожидающие снимки меток и заданий.

**4. Рефлексия**

Прямой рефлексии нет. `SuTeams` обращается к API ServerUtilities, а при ошибке `members` возвращает `null` и `onlineTeammates` — пустой список.

**5. Оценка реализации — 4 из 5**

Запись перед подтверждением и повторная доставка проверяются в `TeamStoreTest`. Общая очередь дисковых операций исключает конкурирующую запись одного региона, но медленный файл способен задержать обработку других команд.

**6. Возможные улучшения**

Собирать время ожидания и записи отдельно по командам. Проверить на стенде две группы с разной скоростью диска и потерей подтверждений. При выявленной задержке чередовать задания групп, сохраняя порядок операций внутри каждой.

**7. Статистика**

| Набор | Файлов | Всего строк | Код | Только комментарии | Пустые |
|---|---:|---:|---:|---:|---:|
| `main` | 13 | 2 521 | 2 109 | 179 | 233 |
| `test` | 9 | 762 | 670 | 1 | 91 |

**main** · [TeamMapServer.java](../../src/main/java/WayFarMap/share/TeamMapServer.java) (811) · [TeamMapClient.java](../../src/main/java/WayFarMap/client/map/TeamMapClient.java) (505) · [TeamFiles.java](../../src/main/java/WayFarMap/share/TeamFiles.java) (193) · [TeamMerge.java](../../src/main/java/WayFarMap/share/TeamMerge.java) (86) · [TeamMates.java](../../src/main/java/WayFarMap/client/TeamMates.java) (77) · [SuTeams.java](../../src/main/java/WayFarMap/share/SuTeams.java) (69) · [UploadWindow.java](../../src/main/java/WayFarMap/client/map/UploadWindow.java) (68) · [ServerSave.java](../../src/main/java/WayFarMap/share/ServerSave.java) (63) · [ChunkRecord.java](../../src/main/java/WayFarMap/share/ChunkRecord.java) (61) · [UploadQueue.java](../../src/main/java/WayFarMap/share/UploadQueue.java) (55) · [MapSyncHistory.java](../../src/main/java/WayFarMap/share/MapSyncHistory.java) (51) · [MapIdentity.java](../../src/main/java/WayFarMap/client/map/MapIdentity.java) (38) · [UploadLimits.java](../../src/main/java/WayFarMap/share/UploadLimits.java) (32)

**test** · [TeamFilesTest.java](../../src/test/java/WayFarMap/share/TeamFilesTest.java) (180) · [BackfillTest.java](../../src/test/java/WayFarMap/client/map/BackfillTest.java) (122) · [TeamStoreTest.java](../../src/test/java/WayFarMap/share/TeamStoreTest.java) (100) · [UploadWindowTest.java](../../src/test/java/WayFarMap/client/map/UploadWindowTest.java) (70) · [TeamMergeTest.java](../../src/test/java/WayFarMap/share/TeamMergeTest.java) (48) · [UploadLimitsTest.java](../../src/test/java/WayFarMap/share/UploadLimitsTest.java) (42) · [UploadQueueTest.java](../../src/test/java/WayFarMap/share/UploadQueueTest.java) (42) · [ServerSaveTest.java](../../src/test/java/WayFarMap/share/ServerSaveTest.java) (38) · [MapSyncHistoryTest.java](../../src/test/java/WayFarMap/share/MapSyncHistoryTest.java) (28)

<a id="audit-team-map-sync"></a>

**Технический аудит модуля «Синхронизация командной карты»**

| Показатель | Результат |
| --- | --- |
| 8. Сложность | Методов и конструкторов — 137, p90 по CC — 8, максимум **41** у [TeamMapClient.onClientTick](../../src/main/java/WayFarMap/client/map/TeamMapClient.java#L109). Наибольшая сумма по классу — **138** у [TeamMapServer](../../src/main/java/WayFarMap/share/TeamMapServer.java#L52). |
| 9. Граф зависимостей | Исходящих связей — 9, входящих — 12. [Список зависимостей по названиям](../Architecture/Dependencies.md#links-team-map-sync). |
| 10. Циклы | Кратчайший пример [Синхронизация командной карты](#team-map-sync) → [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) → [Синхронизация командной карты](#team-map-sync). Взаимных пар с участием модуля — 4. |
| 11. Дублирование | Совпадений от 100 токенов и 10 строк по принятой методике нет. |
| 12. Глобальное состояние | Изменяемых полей `static` — 2, из них `volatile` — 0. Контейнеров `static final` — 4, ссылок `INSTANCE` — 3. |
| 13. Потокобезопасность | Серверный тик передаёт записи одному потоку `WRITER`, а ответы получает через очередь. Подтверждение после сохранения допустимо только для прежней очереди игрока и той же группы. На клиенте отдельный поток читает старую карту и передаёт записи через ограниченную очередь. |
| 14. Удержание RAM и VRAM | Клиент очищает `incoming` при выходе, но до этого размер очереди не ограничен. Пока регион загружается, его записи возвращаются в хвост. На сервере из кэша выгружаются только сохранённые регионы после более чем 120 с простоя. |
| 15. Покрытие JaCoCo | Файлы 11/13. Строки 580/1 267 (45,8 %). Ветви 279/816 (34,2 %). В выборке `TeamMapServer`, `TeamMapClient`, `TeamFiles`, `TeamMerge`, `UploadWindow`, `ServerSave`, `ChunkRecord`, `UploadQueue`, `MapSyncHistory`, `MapIdentity`, `UploadLimits`. |
| 16. Замер на стенде | За один прогон тестов медиана времени CPU составила **42,724 мс**, выделено в куче **5,73 МиБ**. |
| CPU в игре | Порог в 2 мс проверяется только после первых 48 попыток за тик. При дешёвых попытках цикл может пройти всю очередь до исходного размера. Измерять длительность применения, число повторных попыток и возраст самой старой записи. |
| RAM в игре | Для `N` ожидающих чанков нужны от `1 280 × N` до `1 536 × N` байт массивов. В серверной очереди из 2 048 записей на игрока это до 3 МиБ, без учёта объектов и кэша регионов. |
| GPU в игре | Синхронизация не обращается к GPU. Изменённые чанки позже обновляет отрисовка карты. |
| 17. Трудоёмкость | **2–3 чел.-дн.** Очередь III. Проверять время перед каждой следующей попыткой с гарантией хотя бы одной попытки за тик. Тест с управляемыми часами и медленным регионом должен останавливать обход после исчерпания 2 мс и затем обработать весь остаток без потерь. |

Проверенные участки — [TeamMapServer L449](../../src/main/java/WayFarMap/share/TeamMapServer.java#L449) · [TeamMapClient L190](../../src/main/java/WayFarMap/client/map/TeamMapClient.java#L190) · [UploadQueue L9](../../src/main/java/WayFarMap/share/UploadQueue.java#L9) · [ChunkRecord L22](../../src/main/java/WayFarMap/share/ChunkRecord.java#L22).

[Методика измерений](../Analysis/CodeQuality.md#audit-method) · [Сводка](../README.md#audit) · [План изменений](../Roadmap/Refactoring.md#roadmap)

[К разделу «Сеть, сервер и интеграции»](../README.md#multiplayer-and-integrations) · [К списку модулей](../README.md#index)

<a id="team-waypoints"></a>

### Командные метки и отправка в чат

**1. Структура**

`TeamWaypoints` синхронизирует общие метки с `WaypointManager`. `SharedWaypoint` переносит UUID, владельца, координаты, оформление и данные значка. `TeamWaypointServer` хранит набор меток каждой команды. `WaypointShare` отдельно поддерживает обмен одной точкой через чат.

**2. Реализация**

При входе `onTeam()` отправляет полный перечень собственных идентификаторов, затем `localChanged()` передаёт отличия от последнего отправленного состояния. На одного автора приходится до 512 меток. Сервер назначает владельца по отправителю и проверяет его при удалении и изменении. `prune()` удаляет точки выбывших участников только при известном составе команды. В чате строка `[WFM]` укладывается в 100 символов, а добавление выполняет клиентская команда по нажатию.

**3. Архитектура**

Снимок идентификаторов определяет отсутствующие записи, изменения передаются отдельными пакетами с учётом длины текста в байтах. Клиент применяет отложенные сообщения после загрузки локальных точек. Сервер передаёт копию списка на запись через `ServerSave`.

**4. Рефлексия**

Прямой рефлексии нет. `SharedWaypoint` использует явный порядок полей в `DataInput` и `DataOutput`, обработка чата опирается на события Forge.

**5. Оценка реализации — 4 из 5**

Проверка владельца защищает чужие изменения. Ограничение для крупных команд требует внимания. `sendAll()` собирает идентификаторы всех чужих меток одним списком, а декодер `Waypoints.fromBytes()` читает максимум 8 192 UUID. При превышении границы полный снимок может быть разобран неверно.

**6. Возможные улучшения**

Согласовать общий предел либо передавать снимок частями с номером версии и применять его целиком после сборки. Проверить 8 191, 8 192 и 8 193 точки, включая разрыв соединения посередине и сохранность локальных меток.

**7. Статистика**

| Набор | Файлов | Всего строк | Код | Только комментарии | Пустые |
|---|---:|---:|---:|---:|---:|
| `main` | 4 | 719 | 604 | 55 | 60 |
| `test` | 1 | 49 | 42 | 0 | 7 |

**main** · [WaypointShare.java](../../src/main/java/WayFarMap/client/waypoint/WaypointShare.java) (214) · [TeamWaypointServer.java](../../src/main/java/WayFarMap/share/TeamWaypointServer.java) (173) · [TeamWaypoints.java](../../src/main/java/WayFarMap/client/waypoint/TeamWaypoints.java) (134) · [SharedWaypoint.java](../../src/main/java/WayFarMap/share/SharedWaypoint.java) (83)

**test** · [WaypointPacketsTest.java](../../src/test/java/WayFarMap/share/WaypointPacketsTest.java) (42)

<a id="audit-team-waypoints"></a>

**Технический аудит модуля «Командные метки и отправка в чат»**

| Показатель | Результат |
| --- | --- |
| 8. Сложность | Методов и конструкторов — 38, p90 по CC — 11, максимум **20** у [TeamWaypointServer.receive](../../src/main/java/WayFarMap/share/TeamWaypointServer.java#L74). Наибольшая сумма по классу — **46** у [TeamWaypointServer](../../src/main/java/WayFarMap/share/TeamWaypointServer.java#L28). |
| 9. Граф зависимостей | Исходящих связей — 5, входящих — 5. [Список зависимостей по названиям](../Architecture/Dependencies.md#links-team-waypoints). |
| 10. Циклы | Кратчайший пример [Командные метки и отправка в чат](#team-waypoints) → [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) → [Командные метки и отправка в чат](#team-waypoints). Взаимных пар с участием модуля — 4. |
| 11. Дублирование | Совпадений от 100 токенов и 10 строк по принятой методике нет. |
| 12. Глобальное состояние | Изменяемых полей `static` — 0, из них `volatile` — 0. Контейнеров `static final` — 0, ссылок `INSTANCE` — 2. |
| 13. Потокобезопасность | Серверный тик заменяет метки целиком и передаёт фоновому писателю копию списка ссылок. Сохранение зависит от неизменности самих записей, а при ошибке писатель снова выставляет атомарный флаг `dirty`. Клиент применяет изменения после загрузки личных точек. |
| 14. Удержание RAM и VRAM | Сервер держит таблицы команд до `reset`, перед очисткой ждёт запись снимков. Клиентская очередь `pending` удерживает пакеты до готовности `WaypointManager` или сброса. При затянувшейся загрузке стоит проверить длину этой очереди. |
| 15. Покрытие JaCoCo | Файлы 2/4. Строки 55/182 (30,2 %). Ветви 21/108 (19,4 %). В выборке `TeamWaypointServer`, `SharedWaypoint`. |
| 16. Замер на стенде | За один прогон тестов медиана времени CPU составила **2,662 мс**, выделено в куче **505,52 КиБ**. |
| CPU в игре | На каждый пакет сервер заново пересчитывает точки владельца обходом всех `W` меток команды. Для `P` пакетов это до `O(P × W)` проверок владельца. Измерять этот обход и чтение файла при первом входе. |
| RAM в игре | До 512 меток на владельца. При максимальной длине `iconNbt` это 1 536 000 кодовых единиц на владельца, около 2,93 МиБ при двух байтах на единицу и отдельных строках. Снимок добавляет `W` ссылок. |
| GPU в игре | Модуль передаёт данные значков и компоненты чата. Текстуры здесь не создаются. |
| 17. Трудоёмкость | **4–7 чел.-дн.** Очередь II. Для больших команд передавать полный снимок частями с одним номером версии, применять после получения всех частей. Согласовать формат с [сетевым протоколом](#network-protocol) и предусмотреть совместимость. Проверить 8 191, 8 192 и 8 193 метки, повтор, перестановку и пропуск части. При неполном наборе остаётся прежняя версия. |

Проверенные участки — [TeamWaypointServer L51](../../src/main/java/WayFarMap/share/TeamWaypointServer.java#L51) · [ShareNetwork L695](../../src/main/java/WayFarMap/share/ShareNetwork.java#L695) · [ShareNetwork L715](../../src/main/java/WayFarMap/share/ShareNetwork.java#L715) · [TeamWaypointServer L103](../../src/main/java/WayFarMap/share/TeamWaypointServer.java#L103) · [TeamWaypointServer L139](../../src/main/java/WayFarMap/share/TeamWaypointServer.java#L139).

[Методика измерений](../Analysis/CodeQuality.md#audit-method) · [Сводка](../README.md#audit) · [План изменений](../Roadmap/Refactoring.md#roadmap)

[К разделу «Сеть, сервер и интеграции»](../README.md#multiplayer-and-integrations) · [К списку модулей](../README.md#index)

<a id="area-loading"></a>

### Загрузка выбранной области мира

**1. Структура**

`AreaLoadPanel` управляет выбором области и отображает прогресс, `ChunkLoadView` хранит состояния ячеек. `ChunkLoadMissing` сверяет покрытие карты с перечнем сохранённых сервером чанков. `ChunkLoadServer` планирует работу, а `ChunkLoadClient` сканирует принятые данные.

**2. Реализация**

Оператор задаёт радиус 1–2 048 чанков через `/wf chunkload` или `/wf regionload`. Второй режим ограничен сохранёнными областями и допускает `full`. Выбор с карты собирается в `Pick` с пределом 131 072 чанка. Сервер передаёт чанки порциями до пяти в `S26PacketMapChunkBulk`, затем отправляет описания `TileEntity` и публикует событие `Watch`. Границы и маска передаются в `LoadBatch`. Клиент обрабатывает выбранную часть, освобождает временные чанки и отправляет `LoadDone`.

**3. Архитектура**

Это пошаговое задание с подтверждением каждой партии. Сервер приостанавливает его при выходе игрока или смене измерения. Прогресс попадает в `wayfarmap_chunkload.dat` через фоновую запись `ServerSave`.

**4. Рефлексия**

`ChunkLoadServer.Watching` ищет закрытые методы `PlayerManager` и наблюдателя по обычным и SRG-именам. Через `setAccessible` и `invoke` он добавляет и убирает игрока. Для удаления пустого наблюдателя читает внутренние коллекции. При недоступности перехвата остаются явная передача чанка и уведомления Forge.

Прямые обращения в коде — [ChunkLoadServer, строка 1303](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L1303).

**5. Оценка реализации — 3 из 5**

Маска выбора отделяет соседей, нужных для сканирования, от целевых чанков. Самая хрупкая часть — поиск списка игроков по первому полю типа `List`. Изменение внутренней структуры может нарушить освобождение наблюдателей.

**6. Возможные улучшения**

Вынести работу с наблюдателями в отдельный адаптер, проверять ожидаемый тип элементов и неоднозначность полей. Автоматизировать выход, смену измерения и возобновление задания с подсчётом оставшихся наблюдателей и загруженных чанков.

**7. Статистика**

| Набор | Файлов | Всего строк | Код | Только комментарии | Пустые |
|---|---:|---:|---:|---:|---:|
| `main` | 5 | 3 484 | 2 826 | 425 | 233 |

**main** · [ChunkLoadServer.java](../../src/main/java/WayFarMap/share/ChunkLoadServer.java) (1 349) · [ChunkLoadView.java](../../src/main/java/WayFarMap/client/map/ChunkLoadView.java) (606) · [AreaLoadPanel.java](../../src/main/java/WayFarMap/client/gui/AreaLoadPanel.java) (369) · [ChunkLoadClient.java](../../src/main/java/WayFarMap/client/map/ChunkLoadClient.java) (367) · [ChunkLoadMissing.java](../../src/main/java/WayFarMap/client/map/ChunkLoadMissing.java) (135)

*Отдельных файлов тестов за этим модулем не закреплено.*

<a id="audit-area-loading"></a>

**Технический аудит модуля «Загрузка выбранной области мира»**

| Показатель | Результат |
| --- | --- |
| 8. Сложность | Методов и конструкторов — 168, p90 по CC — 11, максимум **44** у [AreaLoadPanel.drawLoadBar](../../src/main/java/WayFarMap/client/gui/AreaLoadPanel.java#L277). Наибольшая сумма по классу — **268** у [ChunkLoadServer](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L55). |
| 9. Граф зависимостей | Исходящих связей — 15, входящих — 5. [Список зависимостей по названиям](../Architecture/Dependencies.md#links-area-loading). |
| 10. Циклы | Кратчайший пример [Загрузка выбранной области мира](#area-loading) → [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) → [Загрузка выбранной области мира](#area-loading). Взаимных пар с участием модуля — 5. |
| 11. Дублирование | Пар фрагментов — 2, затронуто строк в модуле — 35. Максимум 407 токенов у [ChunkLoadView L746](../../src/main/java/WayFarMap/client/map/ChunkLoadView.java#L746) и [ClaimsLayer L502](../../src/main/java/WayFarMap/client/integration/ClaimsLayer.java#L502). |
| 12. Глобальное состояние | Изменяемых полей `static` — 23, из них `volatile` — 0. Контейнеров `static final` — 8, ссылок `INSTANCE` — 2. |
| 13. Потокобезопасность | Сервер разбирает запросы в конце тика и принимает `LoadDone` только при совпадении задания и номера партии. В фоновую запись уходит отдельная копия данных NBT. Клиент обрабатывает полученную партию на своём тике и выделяет для захвата 3D дополнительное время. |
| 14. Удержание RAM и VRAM | При паузе сервер освобождает временно загруженные области и снимает подписки на чанки. Клиент хранит маски сохранённых регионов до `reset`. Порог 4 096 относится лишь к кэшу отрисовки, а размер массива `grid` после отдаления карты не уменьшается. |
| 15. Покрытие JaCoCo | Файлы 0/5. Вне стенда JUnit, покрытие неизвестно. |
| 16. Замер на стенде | Замера в JUnit нет. |
| CPU в игре | Полный поиск проверяет до `16 × 1 024` позиций за тик на игрока. Отдельные запросы видимых регионов обрабатываются дополнительно. Измерять чтение регионов отдельно от загрузки партий, так как оба вида поиска идут до запуска таймера `chunkloadServerMs`. |
| RAM в игре | Маски `R` регионов занимают `128 × R` байт без таблиц. Копия координат выделения для записи требует `8 × N` байт, до 1 МиБ при 131 072 чанках на задание. Сами чанки и подписки учитываются отдельно. |
| GPU в игре | `ChunkLoadView` рисует полупрозрачные прямоугольники через `Tessellator`, по четыре вершины на прямоугольник. Собственных текстур сетки нет. |
| 17. Трудоёмкость | **3–5 чел.-дн.** Очередь III. Разделить общий лимит обработки регионов между полным поиском и запросами видимой области, чередуя игроков. В тесте с двумя сканированиями и прокруткой карты проверять не более 16 ответов с масками за тик суммарно, продвижение обеих очередей и отмену при смене измерения. |

Проверенные участки — [ChunkLoadServer L607](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L607) · [ChunkLoadServer L789](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L789) · [ChunkLoadServer L1581](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L1581) · [ChunkLoadView L751](../../src/main/java/WayFarMap/client/map/ChunkLoadView.java#L751).

[Методика измерений](../Analysis/CodeQuality.md#audit-method) · [Сводка](../README.md#audit) · [План изменений](../Roadmap/Refactoring.md#roadmap)

[К разделу «Сеть, сервер и интеграции»](../README.md#multiplayer-and-integrations) · [К списку модулей](../README.md#index)

<a id="teleportation"></a>

### Телепортация по карте

**1. Структура**

`Teleport` определяет доступные команды, выбирает способ перемещения и рассчитывает цель. `GuiTeleportY` запрашивает высоту для перехода в текущем измерении. `TeleportServer` выполняет запросы мода, а вложенный `NoPortal` отключает создание портала при смене измерения.

**2. Реализация**

`findSafeY()` проверяет известную высоту карты и загруженный чанк. Для выбранной грани в 3D `isoTarget()` ищет пол перед стеной или под крышей толщиной до трёх блоков. В том же измерении при известной высоте и наличии прав используется `/tp`. В остальных случаях выбирается `TeleportRequest`, если он доступен, либо разрешённая команда `/cofh tpx`. При отказе сервера автоматического повтора через CoFH нет. При неизвестной высоте сервер мода вызывает `safeY()`, а ветка CoFH подставляет 64.

**3. Архитектура**

Клиент совмещает сведения сервера с результатами автодополнения команд. Ответы читает обработчик Netty, видимость состояния обеспечивают поля `volatile`. Сервер разбирает очередь в конце тика и проверяет присутствие игрока, право уровня 2 для `wf` и регистрацию измерения.

**4. Рефлексия**

`Teleport.completions()` перебирает закрытые поля `S3APacketTabComplete`, открывает доступ к полю типа `String[]` и кэширует его. Если такого поля нет, метод возвращает пустой массив. Серверная часть использует прямые вызовы Minecraft и Forge.

Прямые обращения в коде — [Teleport, строка 240](../../src/main/java/WayFarMap/client/Teleport.java#L240).

**5. Оценка реализации — 3 из 5**

Сервер проверяет разрешение самостоятельно. У подбора высоты есть ограничение. `safeY()` оценивает опору и два свободных блока через `blocksMovement()`, поэтому жидкость над твёрдым дном может пройти проверку.

**6. Возможные улучшения**

Проверять жидкость, опасные блоки и коллизии игрока при автоматическом выборе места. Отделить чтение ответа автодополнения от логики команд. Проверить столбцы с лавой, низким потолком, крышей Нижнего мира и отсутствие ответа сервера.

**7. Статистика**

| Набор | Файлов | Всего строк | Код | Только комментарии | Пустые |
|---|---:|---:|---:|---:|---:|
| `main` | 3 | 558 | 434 | 62 | 62 |

**main** · [Teleport.java](../../src/main/java/WayFarMap/client/Teleport.java) (208) · [GuiTeleportY.java](../../src/main/java/WayFarMap/client/gui/GuiTeleportY.java) (128) · [TeleportServer.java](../../src/main/java/WayFarMap/share/TeleportServer.java) (98)

*Отдельных файлов тестов за этим модулем не закреплено.*

<a id="audit-teleportation"></a>

**Технический аудит модуля «Телепортация по карте»**

| Показатель | Результат |
| --- | --- |
| 8. Сложность | Методов и конструкторов — 38, p90 по CC — 9, максимум **22** у [Teleport.isoTarget](../../src/main/java/WayFarMap/client/Teleport.java#L133). Наибольшая сумма по классу — **67** у [Teleport](../../src/main/java/WayFarMap/client/Teleport.java#L31). |
| 9. Граф зависимостей | Исходящих связей — 7, входящих — 5. [Список зависимостей по названиям](../Architecture/Dependencies.md#links-teleportation). |
| 10. Циклы | Кратчайший пример [Телепортация по карте](#teleportation) → [Запуск мода и события Forge](../Architecture/CurrentArchitecture.md#forge-events) → [Телепортация по карте](#teleportation). Взаимных пар с участием модуля — 3. |
| 11. Дублирование | Совпадений от 100 токенов и 10 строк по принятой методике нет. |
| 12. Глобальное состояние | Изменяемых полей `static` — 1, из них `volatile` — 0. Контейнеров `static final` — 1, ссылок `INSTANCE` — 2. |
| 13. Потокобезопасность | Клиентский тик посылает запросы автодополнения, а обработчик Netty читает ответ по нескольким полям `volatile` без общего снимка. Через 1 с второй запрос может сменить `probe`, хотя первая проверка допускает ожидание до 5 с. Сервер повторно проверяет права при выполнении переноса. |
| 14. Удержание RAM и VRAM | Каждая запись `inbox` удерживает игрока и через него мир до разбора в конце тика либо до `stop`. После отключения запрос пропускается при проверке `isOnline`. Стоит проверить очистку на перезапуске встроенного сервера. |
| 15. Покрытие JaCoCo | Файлы 0/3. Вне стенда JUnit, покрытие неизвестно. |
| 16. Замер на стенде | Замера в JUnit нет. |
| CPU в игре | Перебор автодополнений линеен по числу вариантов. При неизвестной высоте `safeY` сначала загружает чанк, затем проверяет до трёх блоков на уровень. Измерять генерацию чанка отдельно от поиска по высоте и смены измерения. |
| RAM в игре | На `Q` ожидающих переносов приходится `Q` узлов очереди, `Q` пар ссылок и `16 × Q` байт полей координат и измерения в пакетах. Память загружаемых миров в эту оценку не входит. |
| GPU в игре | `GuiTeleportY` использует общие элементы интерфейса и шрифт. Собственных графических буферов у переноса нет. |
| 17. Трудоёмкость | **2–4 чел.-дн.** Очередь III. Разрешить одну активную проверку автодополнения и начинать следующую после ответа либо тайм-аута. В тесте ответ на `/tp` с задержкой 2 с должен обновить только признак `/tp`, при открытии чата подсказки должны доходить до игрока, а переподключение должно сбрасывать проверку. |

Проверенные участки — [Teleport L228](../../src/main/java/WayFarMap/client/Teleport.java#L228) · [Teleport L254](../../src/main/java/WayFarMap/client/Teleport.java#L254) · [TeleportServer L32](../../src/main/java/WayFarMap/share/TeleportServer.java#L32) · [TeleportServer L84](../../src/main/java/WayFarMap/share/TeleportServer.java#L84).

[Методика измерений](../Analysis/CodeQuality.md#audit-method) · [Сводка](../README.md#audit) · [План изменений](../Roadmap/Refactoring.md#roadmap)

[К разделу «Сеть, сервер и интеграции»](../README.md#multiplayer-and-integrations) · [К списку модулей](../README.md#index)

---

[К оглавлению](../README.md) · [Все модули](../README.md#index) · [Связи](../Architecture/Dependencies.md#graph) · [Проверки](../Testing/TestMatrix.md)
