# История исправлений

Все изменения применены локально в 3d-map-reports. Ни один старый коммит не переписывался. Заголовки ниже взяты из Git. В описаниях даны причины и выполненные проверки. При точечном откате сначала проверять зависимые поздние изменения, особенно восстановление, поиск подготовленных регионов, функции SafeFile и сценарии dev. Финальный коммит с отчётом по построению списка не включён в собственный перечень. Полный состав даёт команда `git log --reverse --oneline bde7837f..HEAD`.

| № | SHA | Заголовок Git | Причина | Проверка |
|---|---|---|---|---|
| 1 | `711380ee17` | Cull empty 2D intersections before texture allocation and refresh light-only LOD changes | Пересечение нулевой площади съедало бюджет, изменения одного света терялись | RegionViewportTest, RegionLightTest, восемь кадров MapDrawer |
| 2 | `e9095431e6` | Stage and recover complete 2D snapshots before readers or exports can adopt them | Раздельные замены слоёв смешивали поколения | RegionPublicationTest, повторная загрузка каждого шага WFR1 |
| 3 | `d510809fe3` | Fence region deletion, balance cancelled I/O and defer unsafe world opens | Снимок возвращался после удаления, отмена оставляла счётчик, отказ переноса смешивал миры | MapIoLifecycleTest и MapFoldersTest |
| 4 | `f1748bddfb` | Require persisted waypoints before marking a JourneyMap import complete | Маркер импорта появлялся без подтверждённых меток | JourneyMapPersistenceTest и повторный вход |
| 5 | `18899dc81f` | Prevent map cleanup from traversing symbolic links | Очистка переходила по связанным каталогам | MapCleanerTest и внешние контрольные файлы |
| 6 | `eba47abe38` | Only delete identified exports and isolate temporary PNG work | Галерея удаляла чужие PNG, временная папка и имя могли совпасть с чужими | MapPicturesTest, TilePyramidTest, отмена после последней полосы |
| 7 | `014b9bc070` | Validate WFC1 records and preserve all 65536 column runs | Повреждённые колонки, signed short и переполнение при 65536 сериях | FreeColumnsTest с граничными размерами, WFC1 и LOD |
| 8 | `fdced24a66` | Keep the bottom run of 256-layer cut columns in the existing GPU texture | Срез GPU терял нижнюю из 256 серий | FreeViewLidTest и отрисовка 2048 пикселей EGL |
| 9 | `22e7cadd5b` | Make 3D saves await captured chunks and report storage failures | 3D saver опережал writer и не сообщал об ошибке WFB | IsoMapSaveTest, повторная запись и чтение |
| 10 | `4da5a09643` | Drain all save results and fail stale exports before writing pictures | Ошибка первого Future позволяла экспорт старых данных | Контроль ff91799, MapExportTest и FlatExportTest |
| 11 | `11f01f8897` | Recover pending map publications during backfill and skip linked layers | Поиск регионов пропускал ожидающую публикацию и принимал связанные слои | PendingRegionDiscoveryTest и RegionPathSafetyTest |
| 12 | `02d31ff99d` | Reject malformed snapshots and recheck team membership before delivery | Ошибка декодера и устаревшие права позволяли неверное обновление | Границы UUID, zlib, Hello, четыре игрока и отказ служб |
| 13 | `5735fa27cc` | Isolate destructive development scenarios and verify screenshots and archive before DONE | Ненадёжное завершение отчёта, потеря кадров, доступ вне тестового мира | AllBlocksSaveTest, TestReportTest и StressToolsTest |
| 14 | `127259e572` | Remove staged region layers owned by a discarded journal | Удалённый журнал оставлял больше не нужные подготовленные части | Проверки удаления и повторного чтения RegionPublicationTest |
| 15 | `3d6acdc40a` | Exercise a four-region biome boundary, dark cave and light through glass in dev | Тестовой сцене не хватало тёмных помещений и проверяемой границы биомов | NatureSceneTest и последующие игровые кадры |
| 16 | `7fd1b7fa94` | Exercise the team server and three wire codecs outside Minecraft | Для серверной логики и матрицы v5/v6 требовалась изолированная граница | Стенды networkProbe и wire.sh |
| 17 | `9ab5d651a9` | Defer coverage reads until prior client snapshots finish | Быстрый вход читал промежуточный снимок покрытия | ClientJsonTest с двумя отложенными записями |
| 18 | `50bf7a2373` | Require current visible geometry before capture and stop abandoned benchmark workers | Ранний кадр и незавершённые потоки диагностики | FreeViewReadinessTest, остановка прогрева и рабочего конвейера |
| 19 | `38ddb4a504` | Add an opt-in HUD and flat map sweep to the isolated client | Не хватало охвата HUD и переключения режимов | HudSweepTest и три серии по 100 циклов |
| 20 | `7112639487` | Use extended biome storage when EndlessIDs is present in the test world | В игровом профиле EndlessIDs запрещал обычный массив биомов | Проба расширенного ID, повторный запуск острова |
| 21 | `222179faeb` | Protect account roots and delete only known map, cache and log files | Корень аккаунта и незнакомые файлы оставались уязвимы при очистке | Проверки привязки пути и внешних контрольных файлов |
| 22 | `15d2f82005` | Keep damaged origin data private until a personal chunk scan | Утрата сведений об источнике позволяла переслать чужой чанк | MapRegionTest и старые времена без признаков команды |
| 23 | `5abe501f73` | Match website tile coordinates to the export script before deletion | Шаблон имени недостаточен для признания плитки частью сайта | Повреждённый manifest, лишний уровень, чужой PNG и обычные сайты |
| 24 | `9044f718ce` | Restore separate OpenGL bindings and reset packed readback offsets during 3D export | FBO и PACK нарушали состояние и смещали пиксели | Два пути GL, 14 проверок и 2560 пикселей |
| 25 | `a68c72899f` | Measure moves from the test camera and distinguish timed-out game frames | При сохранении цели поворот камеры всё же переносил наблюдателя | Тест расстояния и три серии без ранних игровых кадров |
| 26 | `93d936b098` | Retry incomplete team indexes without advancing synchronization cursors | Ошибка индекса препятствовала догрузке и сдвигала курсор | TeamStoreTest, временные отказы и реальный таймер |
| 27 | `d2ddd903f1` | Bound compressed column storage before allocating WFC1 records | Разреженный WFC1 исчерпывал кучу при чтении | Проверка -Xmx80m и контроль правильного соседа |
| 28 | `3d8c939ca7` | Check screenshot CRCs, selected outputs, camera bench completion and filters | Фильтры и отбор ZIP не исключали ложный результат | Дефект IDAT, пустая выборка, сторонние файлы и тайм-ауты |
| 29 | `2b58115431` | Protect nested map roots, auxiliary files and session log rotation | На служебных путях и при ротации журналов оставались обходы защиты | ManagedFilesTest и проверка суффиксов TestReportTest |
| 30 | `dd40f53a6f` | Reserve extended biome IDs only after persisting their mapping | Слот биома назначался до надёжного сохранения | BiomePaletteTest и отдельный массив на 1024 биома |
| 31 | `6df330b1a2` | End interrupted development runs and close cancelled camera logs | При потере мира или экрана пять стадий не завершались | ClientWaitTest, IsoBenchCancellationTest и 10000 пар событий |
| 32 | `8d344ca975` | Bind resumed test pictures to the actual scene and camera plan | После смены блоков имена старых снимков могли совпадать | TestReportTest, семь кадров и четыре отказа маркера |
| 33 | `a24fcfcc38` | Sync completed exports beside the destination without replacing existing pictures | Синхронизация внутри нового каталога была дороже на F2FS | Чередующиеся повторы, права файла, отмены и коллизии |
| 34 | `9a10cc5136` | Serialize publication of competing finished pictures within the JVM | Два параллельных перемещения могли оба вернуть успех | Красный и зелёный JUnit, 30 пар, 12 раундов по четыре потока |
| 35 | `4d022051fb` | Provide reproducible storage, legacy world, coverage and client probes | Переносимые стенды не должны попадать в основной код | Повтор Java 8, мир master, проверка ZIP, инструментирование и сверка JAR |
| 36 | `d022024c6d` | Record the two baselines, all 44 module assessments and measured stabilization results | Фиксация измерений на обеих базах и 44 карточек | Сопоставление ASM и JaCoCo, проверка таблиц, относительных ссылок и Git |
| 37 | `366e5f5d72` | Summarize the stabilization decision, per-commit checks and outstanding game scenarios | Привязка решения по ветке к испытанным срезам | Сверены критерии, 44 карточки, 50 записей реестра, ссылки и статистика |
| 38 | `0569046fb9` | Exercise dedicated startup, two-client map exchange and recovery in an empty profile | Проверка уже принятой EULA и передачи по настоящим игровым каналам | Четыре старта, обмен двух клиентов, перезапуск, повторный вход и сверка обоих фрагментов |
| 39 | `0ebad140c6` | Skip shared 3D models that depend on a client OpenComputers case | Представление Case на клиенте не имеет серверной машины | Отрицательный тест, сравнение 27 позиций, Java 8, Spotless, перекрёстное ревью |
| 40 | `3a1785ede9` | Keep lever lighting when a recorded Botania flower has no live tile | Чтение света у соседнего цветка без живого состояния сбрасывало все рычаги в сессии | Рычаг, отсутствующий и активный цветок, полублок, границы, независимый повтор |
