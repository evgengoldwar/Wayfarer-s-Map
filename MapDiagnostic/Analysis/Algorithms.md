# Алгоритмы

[Оглавление](../README.md) · [Все модули](../README.md#index)

## Что растёт вместе с миром

Оценки относятся к названной операции. Буквы локальны для строки. H обычно означает высоту, WH — число пикселей, R — число регионов, Q — длину очереди. Постоянные размеры Minecraft указаны, когда от них зависит практическая граница. Поиск по хешу оценён в среднем. Скорость диска, время ожидания блокировки, планировщик, стоимость внешних рендеров и степень сжатия требуют отдельного замера.

- При радиусе 16 → 32 число позиций B1 растёт с 1 225 до 4 489 по формуле `(2r + 3)²`. Даже до сортировки это рост в 3,66 раза. Снимать число уникальных кандидатов и длину очереди отдельно.
- Для 2 048 раздельных находок D7 получается 2 096 128 сравнений пар. При 1 024 их 523 776. Для ускорения сравнить индекс ячеек с исходным порядком слияния и движением центра группы.
- Проверка C6 при 500 записях и 200 результатах даёт верхнюю оценку 100 000 сравнений одного линейного поиска на результат. Индекс пары ключей обещает в среднем `O(P + R)` с ценой `O(P)` памяти. Сначала зафиксировать поведение при повторяющихся ключах и смене версии.
- Для E3 серия из 100 изменений при 8 192 метках потребует до 819 200 проверок владельца. Счётчик по владельцу должен обновляться при вставке, удалении и восстановлении снимка. Ограничение длины пакета решается отдельно.
- Для C5 диапазон чисел важнее времени. 256 столбцов по 129 серий дают 33 024 серии, что уже превышает положительный диапазон `short`. [Эксперимент](../Systems/Map3D.md) показал отказ на таком входе.

Расчёт объёма ниже не учитывает заголовки массивов, выравнивание и внешний код. В строках с указанным объёмом передачи речь идёт о трафике операции, в остальных — о структуре или рабочем наборе.

## Оценки по 44 модулям

| ID | Операция и оценка работы | Масштаб памяти или передачи | Код |
| --- | --- | --- | --- |
| [A1](../Architecture/CurrentArchitecture.md#a1) | Тик O(1), сброс O(K) ресурсов | O(1) локально, O(K) у потребителей | [ClientProxy L68](../../src/main/java/WayFarMap/ClientProxy.java#L68) |
| [A2](../Systems/Configuration.md#a2) | O(K + B) для K параметров и B байт файла | O(K + B) на запись | [Config L69](../../src/main/java/WayFarMap/Config.java#L69) |
| [A3](../Systems/Storage.md#a3) | O(N + B) на замену с ротацией B байт | O(N) на снимок, O(QN) при Q ожидающих полных версиях | [ClientJson L58](../../src/main/java/WayFarMap/client/ClientJson.java#L58) |
| [A4](../Architecture/Lifecycle.md#a4) | O(D) для проверки измерений, O(F) для обхода F файлов | O(D + R) дескрипторов без содержимого регионов | [MapManager L67](../../src/main/java/WayFarMap/client/map/MapManager.java#L67) |
| [B1](../Systems/Map2D.md#b1) | O(r² + k log k) на кандидатов, O(256H) при просмотре всей высоты чанка | O(k + 256) на очередь и результат столбцов | [ScanTracker L106](../../src/main/java/WayFarMap/client/map/ScanTracker.java#L106) |
| [B2](../Systems/Map2D.md#b2) | O(P) на полный пересчёт слоя, O(1) на пиксель | O(RLP) для R регионов, L слоёв по P пикселей | [MapDimension L627](../../src/main/java/WayFarMap/client/map/MapDimension.java#L627) |
| [B3](../Systems/Map2D.md#b3) | O(P) при фиксированной окрестности 3×3 | O(P) на перестраиваемый регион | [BiomePalette L59](../../src/main/java/WayFarMap/client/map/BiomePalette.java#L59) |
| [B4](../Systems/Map2D.md#b4) | O(LR) обходов, O(UP) данных при U обновлениях | O(UP) трафика, O(RP) резидентных пикселей на слой | [RegionRenderer L33](../../src/main/java/WayFarMap/client/map/RegionRenderer.java#L33) |
| [B5](../Systems/Minimap.md#b5) | O(S²) площади при стороне S, плюс B4 и значки | O(S²) на цель вывода | [MinimapRenderer L125](../../src/main/java/WayFarMap/client/MinimapRenderer.java#L125) |
| [B6](../Systems/Minimap.md#b6) | O(C + G) для C столбцов и G граней | O(C + G) на модель | [DioramaRenderer L53](../../src/main/java/WayFarMap/client/DioramaRenderer.java#L53) |
| [B7](../Systems/Map2D.md#b7) | O(FP + MN + M²) для F PNG, M новых и N старых точек | O(P + N + M) при последовательном чтении изображений | [JourneyMapImport L100](../../src/main/java/WayFarMap/client/map/JourneyMapImport.java#L100) |
| [B8](../Systems/Map2D.md#b8) | O(T log T + TP) для T плиток по P пикселей | O(T + wP) для плана и w активных изображений, плюс очередь снимков | [MapExport L217](../../src/main/java/WayFarMap/client/map/export/MapExport.java#L217) |
| [B9](../Systems/Map2D.md#b9) | O(F + P log P) для F файлов и P снимков, O(P) на кадр сетки | O(P + KWH) при K декодированных изображениях W×H | [MapPictures L77](../../src/main/java/WayFarMap/client/map/export/MapPictures.java#L77) |
| [C1](../Systems/Map3D.md#c1) | O(256H) для копирования H слоёв после нахождения границ | O(Q·256H) на Q плотных снимков | [IsoMap L938](../../src/main/java/WayFarMap/client/map/iso/IsoMap.java#L938) |
| [C2](../Systems/Map3D.md#c2) | O(1024 + B) при перепаковке B байт региона | O(1024 + B) при материализации содержимого | [BlockStore L37](../../src/main/java/WayFarMap/client/map/iso/BlockStore.java#L37) |
| [C3](../Systems/Map3D.md#c3) | O(G + A) для G граней и суммы A пикселей проверяемых прямоугольников, плюс внешний рендер | O(MG + A) для M моделей со средним G и данных текстур | [ModelCache L654](../../src/main/java/WayFarMap/client/map/iso/ModelCache.java#L654) |
| [C4](../Systems/Map3D.md#c4) | O(V) для V перехваченных вершин | O(V) для накопленного захвата | [MixinAngelicaFeedback L38](../../src/main/java/WayFarMap/mixins/early/MixinAngelicaFeedback.java#L38) |
| [C5](../Systems/Map3D.md#c5) | O(256H + G) для обхода чанка и вывода G граней | O(S + G) для S серий и геометрии, плюс временные массивы | [FreeColumnsCache L156](../../src/main/java/WayFarMap/client/map/iso/FreeColumnsCache.java#L156) |
| [C6](../Systems/Map3D.md#c6) | O(PR) для поиска R результатов среди P записей плана | O(P + R + B) с B байтами сеток | [FreePipeline L369](../../src/main/java/WayFarMap/client/map/iso/FreePipeline.java#L369) |
| [C7](../Systems/Map3D.md#c7) | O(V + Σ Qᵢ log Qᵢ) для V проверяемых объектов и пересортированных прозрачных граней | O(G + WH) геометрии и целей W×H, отдельно атласы среза | [FreeView L53](../../src/main/java/WayFarMap/client/map/iso/FreeView.java#L53) |
| [C8](../Systems/Map3D.md#c8) | O(BWH) на чтение и деление B кадров W×H | O(WH) на кадр плюс ожидающие плитки | [IsoExport L87](../../src/main/java/WayFarMap/client/map/iso/IsoExport.java#L87) |
| [D1](../Systems/Interface.md#d1) | O(ab) для прямоугольника a×b чанков, плюс активные слои | O(D) позиций для D измерений плюс данные выделения | [MapViewStore L36](../../src/main/java/WayFarMap/client/gui/MapViewStore.java#L36) |
| [D2](../Systems/Interface.md#d2) | O(F) для обхода F файлов, умножить на число повторных обходов | O(h) стека при глубине h плюс списки текущих каталогов | [GuiMapData L380](../../src/main/java/WayFarMap/client/gui/GuiMapData.java#L380) |
| [D3](../Systems/Interface.md#d3) | O(F log F + WH) сортировки и декодирования W×H | O(WH + S) для атласа и S спрайтов | [ThemeLoader L97](../../src/main/java/WayFarMap/client/gui/ui/ThemeLoader.java#L97) |
| [D4](../Systems/Interface.md#d4) | O(B) на разбор B байт, отдельно время запроса | O(B) кэша текстов | [Lang L108](../../src/main/java/WayFarMap/client/Lang.java#L108) |
| [D5](../Systems/Interface.md#d5) | O((G+1)N + N log N) для N точек в G группах, импорт M точек O(MN + M²) | O(N + G) и копия записи | [WaypointManager L108](../../src/main/java/WayFarMap/client/waypoint/WaypointManager.java#L108) |
| [D6](../Systems/Interface.md#d6) | O(Q) на поиск по Q заданиям, плюс разбор NBT | O(Q + KWH) при K значках W×H | [ItemSprites L41](../../src/main/java/WayFarMap/client/waypoint/ItemSprites.java#L41) |
| [D7](../Systems/Interface.md#d7) | O(E + I²) для E сущностей и I сгруппированных по очереди находок | O(I + KWH) для групп и K значков W×H | [ItemRadar L142](../../src/main/java/WayFarMap/client/ItemRadar.java#L142) |
| [D8](../Systems/Interface.md#d8) | O(MKWH) при M моделях и K сравниваемых частях | O(WH + Mwh) на кадр и миниатюры w×h | [MobIconDump L214](../../src/main/java/WayFarMap/client/MobIconDump.java#L214) |
| [E1](../Systems/Network.md#e1) | O(B + PB′) на однократное сжатие B и рассылку B′ байт P получателям без учёта транспорта | O(B + B′) на сообщение, буферы получателей отдельно | [ShareNetwork L188](../../src/main/java/WayFarMap/share/ShareNetwork.java#L188) |
| [E2](../Systems/Network.md#e2) | O(Q) попыток обработки исходной очереди, плюс слияние записей и рассылка | O(Q + C) для очереди и C записей без учёта размеров тел | [TeamMapServer L449](../../src/main/java/WayFarMap/share/TeamMapServer.java#L449) |
| [E3](../Systems/Network.md#e3) | O(PW) на подсчёт владельца в P изменениях и W точках | O(W) на снимок плюс сериализованные данные | [TeamWaypointServer L51](../../src/main/java/WayFarMap/share/TeamWaypointServer.java#L51) |
| [E4](../Systems/Network.md#e4) | O(PR·1024) для P игроков и R проверенных регионов на игрока плюс видимые запросы | O(Q + R) заявок и дескрипторов на игрока | [ChunkLoadServer L607](../../src/main/java/WayFarMap/share/ChunkLoadServer.java#L607) |
| [E5](../Systems/Network.md#e5) | O(N + H) для N вариантов и H проверок высоты, отдельно загрузка чанка | O(N) предложений, O(1) локально при поиске высоты | [Teleport L228](../../src/main/java/WayFarMap/client/Teleport.java#L228) |
| [E6](../Systems/Integrations.md#e6) | O(C) ожидаемо для обхода соседей C чанков с хеш-индексом, отдельно пересечения значков | O(C + V) для снимка и V значков | [OpisLayer L216](../../src/main/java/WayFarMap/client/integration/OpisLayer.java#L216) |
| [E7](../Systems/Integrations.md#e7) | O(WHk) для двух проходов ядра длины k по W×H | O(WH) двухмерных буферов и текстуры | [ProspectingLayer L106](../../src/main/java/WayFarMap/client/integration/ProspectingLayer.java#L106) |
| [E8](../Systems/Integrations.md#e8) | O(r² + M) по чанкам радиуса r и M осмотренным машинам, отдельно отрисовка | O(M + r²) на обход и результат | [MachineScanner L96](../../src/main/java/WayFarMap/client/integration/MachineScanner.java#L96) |
| [E9](../Systems/Integrations.md#e9) | O(P(Lk + r²)) при P игроках, L слоях по k проверок и опросе загрязнения | O(Q + Z) для Q запросов и Z результатов | [MachineServer L89](../../src/main/java/WayFarMap/share/MachineServer.java#L89) |
| [F1](../Systems/Diagnostics.md#f1) | O(N log N) для сортировки N отсчётов, обычное добавление O(1) | O(N + QL) при очереди Q строк средней длины L | [Perf L137](../../src/main/java/WayFarMap/Perf.java#L137) |
| [F2](../Systems/Diagnostics.md#f2) | O(1024R + J) для плана R регионов и J заданий без самой сборки | O(J + QL) для плана и Q строк длины L | [IsoLog L768](../../src/main/java/WayFarMap/client/map/iso/IsoLog.java#L768) |
| [F3](../Systems/Diagnostics.md#f3) | O(N) на полный поиск среди N вариантов при фиксированной длине строк | O(N) для списка и фильтра | [Development L12](../../src/main/java/WayFarMap/Development.java#L12) |
| [F4](../Systems/Diagnostics.md#f4) | O(NWH + B) для N кадров W×H и B архивируемых байт без стоимости рендера | O(QWH) при Q ожидающих кадрах | [AllBlocksTest L1283](../../src/dev/java/WayFarMap/client/AllBlocksTest.java#L1283) |
| [F5](../Systems/Diagnostics.md#f5) | O(256H + K) на очистку чанка высоты H и K размещений без чужих колбэков | O(K) описаний плюс буфер пакета | [AllBlocksWorld L224](../../src/dev/java/WayFarMap/share/AllBlocksWorld.java#L224) |
| [F6](../Systems/Diagnostics.md#f6) | O(256H(S+2)²) для очистки квадрата S с рамкой | O(1) индексов цикла, до O((S+2)²) затронутых чанков | [StressTools L63](../../src/dev/java/WayFarMap/share/StressTools.java#L63) |

---

[К оглавлению](../README.md) · [Все модули](../README.md#index) · [Связи](../Architecture/Dependencies.md#graph) · [Проверки](../Testing/TestMatrix.md)
