<!DOCTYPE html>
<html lang="ru">
<head><meta charset="UTF-8"><meta name="viewport" content="width=device-width, initial-scale=1">
    <title>Стратегии</title><link href="https://cdn.jsdelivr.net/npm/bootstrap@5.3.0-alpha1/dist/css/bootstrap.min.css" rel="stylesheet">
</head>
<body class="container my-4">
<a href="/game/${gameId}">← Вернуться в игру</a>
<h1>Торговые стратегии</h1>
<p>День ${snapshot.getDay()}; выбранный курс: <strong>${owner.selectedStrategy!"пока не выбран"}</strong>.
    Советы не меняют производство, кредит или настройки игры.</p>
<#if !snapshot.isOpened()><p>Партия — число изделий за цикл; мощность — сколько можно выпустить за день.
    Ассортимент — число видов продукции. Качество и реклама повышают расходы и не гарантируют спрос.
    Для открытия предприятия проверяйте расчёт в форме самостоятельно.</p></#if>
<form method="post" action="/game/${gameId}/strategies/recommend" class="my-3"><#if csrfToken??><input type="hidden" name="${csrfToken.parameterName}" value="${csrfToken.token}"></#if>
    <input type="hidden" name="requestKey" value="${requestKey}">
    <button class="btn btn-primary">${snapshot.isOpened()?then('Обновить рекомендацию', 'Обновить стартовый план')}</button>
</form>
<form method="post" action="/game/${gameId}/strategies/history-preference" class="my-3"><#if csrfToken??><input type="hidden" name="${csrfToken.parameterName}" value="${csrfToken.token}"></#if>
    <label><input type="checkbox" name="enabled" value="true" <#if owner.saveRecommendationHistory?? && owner.saveRecommendationHistory>checked</#if>> Сохранять советы при обновлении</label>
    <button class="btn btn-outline-secondary btn-sm">Сохранить настройку</button>
</form>
<#if advice??>
    <h2>Рекомендация на день ${advice.gameDay}</h2>
    <#if adviceRefreshed??><p class="alert alert-info">Состояние игры изменилось. Совет обновлён.</p></#if>
    <#if advice.courseMismatch??><p class="alert alert-warning">${advice.courseMismatch}</p></#if>
    <#if historical??><p>Сохранённый совет. Для нового хода обновите рекомендацию.</p></#if>
    <#assign missingRecommendation = !(advice.recommendedKey??)>
    <div class="row">
    <#list advice.recommendations as card>
        <#assign primary = advice.recommendedKey?? && advice.recommendedKey == card.key>
        <#if !primary && !missingRecommendation && !card.key?starts_with("PERSONAL:")><#continue></#if>
        <div class="col-lg-8 mb-3"><div class="card h-100"><div class="card-body">
            <h3 class="h5">${card.name}</h3>
            <p>${card.reason}</p>
            <p>Партия: ${card.productCount}, мощность: ${card.capacity}/день; цикл: ${card.cycleDays} дн.<br>
                Цена: ${card.price}; качество: ${card.quality}; ассортимент: ${card.assortment}.<br>
                Реклама: уровень ${card.advertisingIntensity}, ${card.advertisingDays} дн.</p>
            <p>Расходы: ${card.costs}; <#if !(card.reserve??)>ориентир стартового кредита: ${card.credit}<#else>
                оборотный кредит: ${card.credit}; остаток после затрат: ${card.remaining}; резерв: ${card.reserve}</#if>.</p>
            <#if card.forecast??>
                <p>EconoFormer прогнозирует продажи ${card.forecast.sales()?string["0.##"]} шт.,
                    изменение чистого капитала ${card.forecast.capitalChange()?string["0.##"]},
                    остаток ${card.forecast.stock()?string["0.##"]} шт.
                    и риск падения баланса до нуля или ниже ${card.forecast.cashRisk()?string.percent}.</p>
                <#if (card.forecast.capitalQuantiles())??>
                    <p>Прогнозный интервал P10–P90 для изменения капитала:
                        ${card.forecast.capitalQuantiles().p10()?string["0.##"]} – ${card.forecast.capitalQuantiles().p90()?string["0.##"]};
                        медиана ${card.forecast.capitalQuantiles().p50()?string["0.##"]}.</p>
                </#if>
                <#if (card.forecast.strategicValue())??>
                    <p>IQL: оценка дисконтированного будущего изменения капитала
                        ${card.forecast.strategicValue()?string["0.##"]} (не гарантированный результат).</p>
                </#if>
            <#else>
                <p><#if card.key == "ML_POLICY">План сформирован ML-моделью; численная вероятность риска не рассчитана. Оценка по игровым правилам<#else>Совет по игровым правилам. Риск</#if>: <strong>${card.riskLevel}</strong>.</p>
            </#if>
            <p>${card.risk}</p>
            <#if advice.opening?? && advice.gameDay == snapshot.getDay() && advice.opening == !snapshot.isOpened()>
                <form method="post" action="/game/${gameId}/strategies/production-form"><#if csrfToken??><input type="hidden" name="${csrfToken.parameterName}" value="${csrfToken.token}"></#if>
                    <input type="hidden" name="adviceDay" value="${advice.gameDay?c}">
                    <input type="hidden" name="opening" value="${(!snapshot.isOpened())?c}">
                    <input type="hidden" name="productCount" value="${card.productCount?c}">
                    <input type="hidden" name="capacity" value="${card.capacity?c}">
                    <input type="hidden" name="price" value="${card.price?c}">
                    <input type="hidden" name="quality" value="${card.quality?c}">
                    <input type="hidden" name="assortment" value="${card.assortment?c}">
                    <input type="hidden" name="advertisingIntensity" value="${card.advertisingIntensity?c}">
                    <input type="hidden" name="advertisingDays" value="${card.advertisingDays?c}">
                    <#if snapshot.isOpened()><input type="hidden" name="businessCreditAmount" value="${card.credit?c}"></#if>
                    <button class="btn btn-primary">Перенести в форму производства</button>
                </form>
            </#if>
        </div></div></div>
    <#else><p>Для текущего состояния подходящий план не найден.</p></#list>
    </div>
</#if>
<details class="mt-4" <#if plan.id?? || plan.name??>open</#if>><summary>Мои сценарии</summary>
<p>Сохранённые планы остаются доступными при выключенной истории советов. Расчёты пересчитываются по текущим данным при сравнении.</p>
<ul><#list plans as saved>
    <li><a href="/game/${gameId}/strategies?planId=${saved.id}">${saved.name}</a> —
        <form class="d-inline" method="post" action="/game/${gameId}/strategies/delete/${saved.id}"><#if csrfToken??><input type="hidden" name="${csrfToken.parameterName}" value="${csrfToken.token}"></#if>
            <button class="btn btn-link btn-sm">Удалить</button></form></li>
</#list></ul>
<h3><#if plan.id??>Изменить сценарий<#else>Создать свой сценарий</#if></h3>
<p>Сравнение выполняется без сохранения. Сохранение не создаёт партию и не берёт кредит.</p>
<form method="post" class="row g-2"><#if csrfToken??><input type="hidden" name="${csrfToken.parameterName}" value="${csrfToken.token}"></#if>
    <#if plan.id??><input type="hidden" name="id" value="${plan.id}"></#if>
    <div class="col-md-6"><label>Название <input class="form-control" name="name" maxlength="100" required value="${plan.name!}"></label></div>
    <div class="col-md-3"><label>Партия <input class="form-control" name="productCount" type="number" min="1" required value="${plan.productCount!}"></label></div>
    <div class="col-md-3"><label>Мощность <input class="form-control" name="capacity" type="number" min="1" required value="${plan.capacity!(snapshot.getCapacity()!1)}"></label></div>
    <div class="col-md-3"><label>Цена <input class="form-control" name="price" type="number" step="0.01" min="0.01" required value="${plan.price!}"></label></div>
    <div class="col-md-3"><label>Качество (0–1) <input class="form-control" name="quality" type="number" step="0.01" min="0" max="1" required value="${plan.quality!}"></label></div>
    <div class="col-md-2"><label>Ассортимент <input class="form-control" name="assortment" type="number" min="1" required value="${plan.assortment!}"></label></div>
    <div class="col-md-2"><label>Уровень рекламы <input class="form-control" name="advertisingIntensity" type="number" min="0" max="7" required value="${plan.advertisingIntensity!0}"></label></div>
    <div class="col-md-2"><label>Дни рекламы <input class="form-control" name="advertisingDays" type="number" min="0" required value="${plan.advertisingDays!0}"></label></div>
    <#if snapshot.isOpened()><div class="col-md-3"><label>Новый оборотный кредит <input class="form-control" name="businessCreditAmount" type="number" min="0" step="0.01" value="${plan.businessCreditAmount!0}"></label></div></#if>
    <div><button class="btn btn-outline-primary" formaction="/game/${gameId}/strategies/compare">Сравнить</button>
        <button class="btn btn-outline-secondary" formaction="/game/${gameId}/strategies/save">Сохранить план</button></div>
</form>
</details>
<h2 class="mt-4">История рекомендаций</h2>
<#list history as entry><p>День ${entry.gameDay}, ${entry.createdAtText}; курс при расчёте: ${entry.selectedStrategy!"не выбран"};
    выбран после совета: ${entry.chosenStrategy!"не выбран"}. <a href="/game/${gameId}/strategies/history/${entry.id}">Посмотреть совет</a></p>
<#else><p>Сохранённых советов нет.</p></#list>
</body></html>
