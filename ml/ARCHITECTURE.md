# EconoFormer: варианты архитектуры и исследовательское обоснование

Актуальная гибридная реализация: [IQL + Quantile Regression, архитектура и API](docs/ECONOFORMER.md). Ниже — исходный обзор и альтернативы.

Дата обзора: 2026-12-01. EconoFormer — рабочее название собственной архитектуры, не опубликованная модель и не доказанное SOTA. Цель — поддержка решений производителя в конкурентной игре, а не угадывание действий бота.

## Реализация советника

Java генерирует допустимые планы и возвращает один рекомендованный. Модель оценивает планы на одинаковом горизонте. В игре учитывается риск дефицита денег, а игрок подтверждает параметры в обычной форме. Реализованы `full`, `action_attention` и абляции. Для сравнения целей обучения доступны `forecast` и `rank`; второму нужны парные прогоны из одного состояния. Протокол получения таких прогонов описан ниже. [Запуск советника](README.md#6-советник-в-игре).

## Формализация

Наблюдение o_t содержит собственные финансы, открытые параметры рынка, множество конкурентов C_t и историю H_t. Действие a — допустимый план. Модель f(o_t,a) предсказывает продажи, изменение чистого капитала, остаток и прокси риска на горизонте действия. Скрытые параметры среды неизвестны игроку: частичная наблюдаемость. Исторические результаты обусловлены политиками ботов; без интервенций нельзя гарантировать причинную оценку невыполненного действия.

## Выбранная V1

```mermaid
flowchart TD
  O[Собственное предприятие] --> E[MLP]
  M[Рынок] --> F[MLP]
  C[Множество конкурентов] --> S[Set self-attention + CLS]
  H[7 дней истории] --> T[Temporal Transformer + CLS]
  E --> Z[Concat + Fusion MLP]
  F --> Z
  S --> Z
  T --> Z
  A[Проверенный план] --> B[Action MLP]
  Z --> D[Action-conditioned MLP]
  B --> D
  D --> Y[4 головы: sales / capital / stock / risk]
```

Ширина 64 (экспериментально 128), 4 attention heads, 1 set layer и 2 temporal layers. GELU, LayerNorm, dropout 0.1. Конкуренты без позиционных embeddings, история с позициями и лагом; padding mask и CLS защищают от пустых списков. Список конкурентов в этой ветке поддерживает до 49 объектов (50 участников всего). История ограничена 7 днями из фактического DTO, не 32: в будущем расширение до 32 требует изменений сборщика. Обучение совместное, AdamW, SmoothL1 по нормализованным трём регрессиям + BCE для риска. Веса с нуля. Не копируем архитектуру FT-Transformer или Set Transformer полностью.

## Почему именно эти блоки

| Блок | Источник идеи | Почему выбран | Альтернативы и ограничение |
|---|---|---|---|
| MLP для фиксированных финансов/рынка/действия | RealMLP, TabM | Компактный, прост в отладке; нет необходимости превращать каждый скаляр в токен | FT-Transformer feature tokenization, residual MLP, TabM-style ensemble. Нужен benchmark. |
| Set self-attention | Set Transformer, 2019 | У конкурентов нет естественного порядка, число меняется; изучает относительные комбинации | Deep Sets (mean/sum/max) быстрее и устойчивее на малом датасете; GNN при наличии обоснованных рёбер. |
| Temporal attention | Transformer, 2017 | Порядок и лаг истории важны; изучает зависимость между днями | GRU/TCN/MLP по лагам часто достаточно на 7 днях; сравнить, не обещать выигрыш attention. |
| Fusion MLP | multimodal fusion | Дешевле общего Transformer, легко отделить encoder состояния | Cross-attention, joint token transformer. |
| Условная оценка действия | Predict-then-Optimize, value modeling | Можно оценить сотни допустимых решений, Java контролирует ограничения; меньше требований к данным, чем policy RL | Direct policy, Q-function, MPC. Прогноз наблюдаемого результата не является Q* без дополнительных предпосылок. |
| Multi-task heads | Multi-task learning | Продажи, капитал и остатки взаимосвязаны, общий encoder | Независимые модели, quantile heads, mixture density; риск может быть несбалансирован. |

Set pooling в full — обучаемый CLS; в pooled — masked mean. no_competitors удаляет индивидуальные признаки, но число конкурентов остаётся в рыночном векторе. no_history убирает последовательность, но текущий склад и последняя партия остаются. Эти различия намеренны.

## Варианты будущей модели

| Вариант | Архитектура | Обучение | Когда выбрать |
|---|---|---|---|
| A. Flat Economic MLP / TabM-like | Агрегаты рынка + лаги + action, ensemble | Supervised | Мало данных, минимальная задержка, сильный контрольный вариант |
| B. EconoFormer V1 | MLP + Set Attention + Temporal Transformer + fusion | Supervised multi-task | Базовая проверяемая авторская модель |
| C. Action-conditioned Set Attention | Action token как query к токенам конкурентов, cross-attention | Supervised, затем ranking | Значимость конкурента зависит от выбранной цены, качества, рекламы; V1 сжимает рынок до action, может терять детали |
| D. Relational Economic GNN | Узлы предприятий, связи конкурентной близости, message passing | Supervised, multi-task | Есть значимые связи и идентификаторы участников во времени; для текущего полного рынка может быть избыточно |
| E. Retrieval EconoFormer | V1 + поиск похожих прошлых состояний/результатов (TabR-like) | Supervised retrieval | Много разнообразных игр, локальные закономерности; индексы только train, контроль latency |
| F. Decision-focused EconoFormer | B/C + candidate set + pairwise/listwise regret-aware loss | Контрфактические симуляции | Целевой следующий шаг: ранжировать реальные альтернативы в одном состоянии |
| G. Economic World Model | Прогноз распределения next state/reward + MPC | Trajectory training | Длинный горизонт, реальный симулятор дорог. Проверить compounding error и сравнить с точным Java engine |
| H. Direct Policy / Offline RL | Policy/value сети, IQL/CQL или PPO с engine | Offline / online RL | Есть полноценные траектории, action masks, данные разнообразных стратегий; риск OOD и reward hacking |
| I. Economic ICL / DPT | Контекст состояний, действий, наград + query state/action | Meta-pretraining на множестве независимых задач | Доказана адаптация к неизвестным рынкам без изменения весов; только тогда рассматривать foundation model |

A–C рассматриваются для GPU с 8 ГБ; G–I требуют более сложной генерации и оценки, а не обязательно огромных весов. Функция потерь для F реализована как `--objective rank`. Для обучения нужны альтернативные наблюдения: существующий журнал содержит одно применённое действие на состояние. Нельзя автоматически объявлять все отклонённые планы проигрышными.

## Существующие модели как конкуренты

| Модель | Как применять к e-game | Плюсы | Минусы/ресурсы |
|---|---|---|---|
| CatBoost/LightGBM/XGBoost | Обучить с нуля на агрегатах и action, отдельные heads или multioutput | Зрелый, быстрый CPU, сильный baseline | Структуру истории и множества нужно подготовить вручную |
| RealMLP (NeurIPS 2024) | Обучить на своих данных | Сильный компактный DL baseline | Не pretrained foundation; нужны агрегаты |
| TabM (ICLR 2025) | Обучить на своих данных, parameter-efficient ensemble | Сильный и простой DL baseline | Не готовые универсальные веса; структурные входы нужно преобразовать |
| TabR (ICLR 2024) | Обучить с retrieval по train | Использует похожие экономические ситуации | Индекс и latency; утечка между играми опасна |
| FT-Transformer (2021) | Обучить на плоской таблице | Attention по признакам | Нет встроенной временной или multi-agent семантики |
| TabPFN v2/v3/v3.5 (2025–2026) | In-context regression/classification, затем fine-tuning если версия поддерживает | Сильное синтетическое предобучение, особенно при малых данных | Context/VRAM; веса современных версий имеют отдельные non-commercial лицензии; проверить ограничения и доступ |
| TabICLv2 (ICML 2026) | ICL regression, quantile; доступен fine-tuning по upstream API | Open модель, хороший кандидат для сравнения | Context и память, flatten структуры; тестировать малые контексты на 8 GB |
| TabDPT, Mitra, TabFM, Kumo-Tabular, LimiX | Дополнительный поиск по конкретным версиям, регрессии и лицензии | Идеи pretraining/retrieval/ICL | Не assume наличие локальных весов или fine-tuning; не приоритет до первого baseline |

CatBoost не устарел. TabM показал, что attention и retrieval не всегда оправдывают сложность на обычных таблицах. Предпочтение B — инженерная гипотеза о структуре e-game, а не утверждение, что он победит. Если A/TabM/CatBoost лучше, выбрать их для production и сохранить B как исследовательский результат.

TabPFN/TabICL имеют два разных режима: ICL использует labeled training rows как контекст без изменения весов; fine-tuning меняет веса. Сравнивать оба только при официальной поддержке выбранной версии. Не путать обучение обычного TabM с fine-tuning предобученной модели. Для GPU 8 GB уменьшить context, batch/ensemble; сообщать фактическое качество и задержку. Версии и лицензии перепроверить перед установкой.

## Протокол научного сравнения

1. Зафиксировать dataset hash, seed splits, контракт входов/меток, версии симулятора. Группировать по seed, не по строкам.
2. Сначала сравнить Ridge, CatBoost, MLP/pooled, TabM, full EconoFormer на одинаковой информации. Для плоского представления использовать count/min/max/mean/std конкурентов и фиксированные лаги с missing masks. Сравнение full vs pooled изолирует attention, no_history и no_competitors — вклад источников данных.
3. Сравнить TabICLv2 и TabPFN на одинаковом train/test; если контекст ограничен, явно записать размер/схему выборки и использовать только train. Fine-tuning выбирать по validation.
4. MAE/RMSE, Brier/calibration, время inference для 500 действий, peak VRAM, параметры, время обучения. Повторить несколько seed обучения; bootstrap по играм, срезы по типу рынка и числу конкурентов. Не подбирать гиперпараметры на test.
5. Следующая научная фаза — вмешательства: независимые копии состояния, несколько допустимых действий, одинаковые начальные условия и сопоставимые сценарии конкурентов (common random numbers), единый горизонт оценки. Разделить копии одного состояния по одной группе. Считать decision regret, итоговый net capital, долю побед, дефицит денег и долю допустимых рекомендаций. Сравнить с правилами, поиском по настоящему симулятору и оптимизацией прогноза CatBoost.
6. Ranking loss: если истинная полезность a_i > a_j, оптимизировать softplus(-(pred_i-pred_j)); при равенстве пропуск или soft targets. Нормировать по масштабу финансов и учитывать неопределённость. Этот loss включается для лучших вариантов и менее выгодных альтернатив одного состояния.
7. Для долгосрочной стратегии: фиксированный горизонт или SMDP с длительностью цикла, terminal objective balance-debt. Не максимизировать только выручку. Не использовать скрытые данные покупателя в inference.

## Источники

- Attention Is All You Need (2017): https://arxiv.org/abs/1706.03762
- Deep Sets (2017): https://arxiv.org/abs/1703.06114
- Set Transformer (ICML 2019): https://proceedings.mlr.press/v97/lee19d.html
- Revisiting Deep Learning Models for Tabular Data (NeurIPS 2021): https://arxiv.org/abs/2106.11959
- Decision Transformer (2021): https://arxiv.org/abs/2106.01345
- Decision-Pretrained Transformer (NeurIPS 2023): https://proceedings.neurips.cc/paper_files/paper/2023/hash/8644b61a9bc87bf7844750a015feb600-Abstract.html
- TabR (ICLR 2024): https://arxiv.org/abs/2307.14338
- RealMLP (NeurIPS 2024): https://proceedings.neurips.cc/paper_files/paper/2024/hash/2ee1c87245956e3eaa71aaba5f5753eb-Abstract.html
- TabM (ICLR 2025): https://arxiv.org/abs/2410.24210
- TabPFN (Nature 2025): https://www.nature.com/articles/s41586-024-08328-6 ; current code and license: https://github.com/PriorLabs/TabPFN
- TabICLv2 (2026): https://arxiv.org/abs/2602.11139 ; https://github.com/soda-inria/tabicl
- Decision-Focused Learning survey: https://arxiv.org/abs/2307.13565
- TabArena (NeurIPS 2025): https://arxiv.org/abs/2506.16791

Бенчмарки обычных таблиц не доказывают качество экономических решений. Научная новизна требует отдельного обзора аналогов и ablation study; сборка известных блоков сама по себе недостаточна.
