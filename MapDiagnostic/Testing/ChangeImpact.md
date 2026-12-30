# Влияние изменений

[Оглавление](../README.md) · [Все модули](../README.md#index)

## Как выбирать проверки после изменения

Сначала открыть карточку изменённого модуля и уточнить, какое наблюдаемое поведение меняется. Затем посмотреть прямых потребителей в [графе](../Architecture/Dependencies.md) и выбрать совместные сценарии ниже. Количество потребителей рассчитано по коду. Маршрут проверки включает и косвенный эффект, например веб-карту за пределами Java-графа.

| Если изменилось | Куда может дойти ошибка | Минимальное доказательство |
|---|---|---|
| `MapRegion.setLight` | B2 → LOD и загрузка текстуры → B4 → B5, D1. Отдельно B8 и E2 для представленных в них данных | Менять только свет на границе тайла, сверить версии, скриншоты до и после, повторное чтение с диска и поля протокола |
| Тип смещения в `FreeColumns` | C5 → файлы кэша, C6 → C7 → C8 | Прочитать старую запись, проверить 32 767, 32 768 и 65 536 серий, сравнить геометрию после повторного запуска |
| `WaypointManager` или подтверждение записи | B7, D5, D6, E3 и перезапуск A4 | Восстановить права после отказа и проверить отсутствие дублей в личном и командном наборе |
| Длина сетевого поля | E1 → декодеры обеих сторон → окно и запись на сервере | Старый клиент с новым сервером и обратная пара. При несовместимости — явный отказ без частично применённой выдачи |
| Ресурсы иконок | D3 → D1, D2, D5 и миникарта | Смена пакета, другой масштаб GUI, состояние наведения и отключённая кнопка. Проверить и значок, и действие |

Для изменений, затрагивающих несколько строк, брать объединение сценариев. Если меняется формат, порядок или владелец, добавлять повторное открытие и отказ посередине операции. В [истории](../Analysis/GitHistory.md) приведены пары, которые часто изменялись вместе.

| Правка | Что проверить за границей модуля | Прямых потребителей | Проверка |
| --- | --- | --- | --- |
| [A1](../Architecture/CurrentArchitecture.md#a1) | События → A4, D7, E6 | 37 | [Клиент](TestMatrix.md#case-a1) |
| [A2](../Systems/Configuration.md#a2) | Ключи → B5, C7, D2 | 25 | [JVM](TestMatrix.md#case-a2) |
| [A3](../Systems/Storage.md#a3) | Подтверждение → D5, E2, E4 | 9 | [Диск](TestMatrix.md#case-a3) |
| [A4](../Architecture/Lifecycle.md#a4) | Идентичность → B2, C1, D5, E2 | 16 | [Клиент](TestMatrix.md#case-a4) |
| [B1](../Systems/Map2D.md#b1) | Цвет и высота → B2, B3, B6 | 8 | [Клиент](TestMatrix.md#case-b1) |
| [B2](../Systems/Map2D.md#b2) | Пиксели → B3, B4, B5, B8, E2 | 12 | [Диск](TestMatrix.md#case-b2) |
| [B3](../Systems/Map2D.md#b3) | Контуры → B4, B8 | 6 | [Клиент](TestMatrix.md#case-b3) |
| [B4](../Systems/Map2D.md#b4) | Бюджет → B5, D1, B8 | 12 | [GL](TestMatrix.md#case-b4) |
| [B5](../Systems/Minimap.md#b5) | Маска → D2, D6, D7 | 2 | [GL](TestMatrix.md#case-b5) |
| [B6](../Systems/Minimap.md#b6) | Глубина → B5, D7 | 1 | [GL](TestMatrix.md#case-b6) |
| [B7](../Systems/Map2D.md#b7) | Импорт → B2, D5, A4 | 2 | [Диск](TestMatrix.md#case-b7) |
| [B8](../Systems/Map2D.md#b8) | Пирамида → B9, C8, веб-карта | 4 | [Диск](TestMatrix.md#case-b8) |
| [B9](../Systems/Map2D.md#b9) | Удаление → B8, D2, пользовательские файлы | 2 | [Диск](TestMatrix.md#case-b9) |
| [C1](../Systems/Map3D.md#c1) | Версии → C2, C5, C6 | 9 | [Клиент](TestMatrix.md#case-c1) |
| [C2](../Systems/Map3D.md#c2) | Хранилище → C1, C5, C6 | 6 | [Диск](TestMatrix.md#case-c2) |
| [C3](../Systems/Map3D.md#c3) | Ключ модели → C5, C7, D7 | 7 | [GL](TestMatrix.md#case-c3) |
| [C4](../Systems/Map3D.md#c4) | Перехват → C3, D7, внешние рендеры | 4 | [GL](TestMatrix.md#case-c4) |
| [C5](../Systems/Map3D.md#c5) | Формат → C6, C7, C8 | 6 | [JVM](TestMatrix.md#case-c5) |
| [C6](../Systems/Map3D.md#c6) | Порядок → C7, C8, F2 | 3 | [Клиент](TestMatrix.md#case-c6) |
| [C7](../Systems/Map3D.md#c7) | Сцена → C8, D1, F2 | 8 | [GL](TestMatrix.md#case-c7) |
| [C8](../Systems/Map3D.md#c8) | Снимок → B8, B9 | 3 | [GL](TestMatrix.md#case-c8) |
| [D1](../Systems/Interface.md#d1) | Ввод → B4, C7, D5, E4 | 7 | [Клиент](TestMatrix.md#case-d1) |
| [D2](../Systems/Interface.md#d2) | Очистка → A2, A4, B9 | 3 | [Клиент](TestMatrix.md#case-d2) |
| [D3](../Systems/Interface.md#d3) | Спрайты → D1, D2, D5 | 17 | [GL](TestMatrix.md#case-d3) |
| [D4](../Systems/Interface.md#d4) | Локаль и версия → D1, D2, D5 | 21 | [JVM](TestMatrix.md#case-d4) |
| [D5](../Systems/Interface.md#d5) | Владелец и ID → B7, D6, E3, E5 | 10 | [Диск](TestMatrix.md#case-d5) |
| [D6](../Systems/Interface.md#d6) | Символ → B5, D1, D5 | 9 | [GL](TestMatrix.md#case-d6) |
| [D7](../Systems/Interface.md#d7) | Метки → B5, C7, D8 | 7 | [Клиент](TestMatrix.md#case-d7) |
| [D8](../Systems/Interface.md#d8) | Выгрузка → D7, GL | 3 | [GL](TestMatrix.md#case-d8) |
| [E1](../Systems/Network.md#e1) | ID и длины → E2–E5, E9 | 8 | [Сеть](TestMatrix.md#case-e1) |
| [E2](../Systems/Network.md#e2) | Команда → B2, E3, E4 | 12 | [Сеть](TestMatrix.md#case-e2) |
| [E3](../Systems/Network.md#e3) | Снимок → D5, D6, E1 | 5 | [Сеть](TestMatrix.md#case-e3) |
| [E4](../Systems/Network.md#e4) | Область → B1, C1, D1 | 5 | [Сеть](TestMatrix.md#case-e4) |
| [E5](../Systems/Network.md#e5) | Назначение → D1, D5, E4 | 5 | [Сеть](TestMatrix.md#case-e5) |
| [E6](../Systems/Integrations.md#e6) | Внешние права → D1, D6 | 7 | [Сборка](TestMatrix.md#case-e6) |
| [E7](../Systems/Integrations.md#e7) | Поле → E9, D1, B4 | 7 | [Сборка](TestMatrix.md#case-e7) |
| [E8](../Systems/Integrations.md#e8) | Зоны → E9, D1, A4 | 3 | [Сборка](TestMatrix.md#case-e8) |
| [E9](../Systems/Integrations.md#e9) | Ответ → E1, E7, E8 | 3 | [Сеть](TestMatrix.md#case-e9) |
| [F1](../Systems/Diagnostics.md#f1) | Время → B1, B5, F2 | 13 | [JVM](TestMatrix.md#case-f1) |
| [F2](../Systems/Diagnostics.md#f2) | Профиль → C5, C6, C7 | 11 | [Клиент](TestMatrix.md#case-f2) |
| [F3](../Systems/Diagnostics.md#f3) | Режим → F4, F5, F6 | 3 | [Сборка](TestMatrix.md#case-f3) |
| [F4](../Systems/Diagnostics.md#f4) | Доказательства → F3, F5, отчёт ZIP | 2 | [Клиент](TestMatrix.md#case-f4) |
| [F5](../Systems/Diagnostics.md#f5) | Стенд → F4, тестовый мир | 2 | [Сборка](TestMatrix.md#case-f5) |
| [F6](../Systems/Diagnostics.md#f6) | Изменение мира → F3, F5, сервер | 4 | [Сборка](TestMatrix.md#case-f6) |

---

[К оглавлению](../README.md) · [Все модули](../README.md#index) · [Связи](../Architecture/Dependencies.md#graph) · [Проверки](../Testing/TestMatrix.md)
