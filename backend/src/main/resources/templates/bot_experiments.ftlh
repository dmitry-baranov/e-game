<#ftl auto_esc=false>
<!doctype html>
<html lang="ru"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>Создать серию ботов</title><link rel="stylesheet" href="/css/bot-experiments.css"></head>
<body><nav aria-label="Эксперименты"><a href="/profile">Профиль</a><a href="/admin/bot-analytics">Обзор серий</a><a href="/admin/bot-experiments" aria-current="page">Создать серию</a></nav><h1>Создать серию игр</h1><p>Проверьте условия и состав ближайших игр в предпросмотре перед запуском.</p>
<#if error??><p role="alert" class="error">${error?html}</p></#if>
<form method="post" id="settings"><#if csrfToken??><input type="hidden" name="${csrfToken.parameterName?html}" value="${csrfToken.token?html}"></#if>
<fieldset><legend>Цель и выполнение</legend>
<label>Завершённых игр <input name="target" type="number" min="1" max="10000" value="${config.target?c}" required></label>
<label>Одновременно <input name="parallel" type="number" min="1" max="10" value="${config.parallel?c}" required></label>
<label>Лимит попыток (0 = автоматически) <input name="maxAttempts" type="number" min="0" value="${config.maxAttempts?c}" required></label></fieldset>
<fieldset><legend>Участники и длительность игры</legend>
<label>Ботов от <input name="minBots" type="number" min="4" max="50" value="${config.minBots?c}" required></label>
<label>до <input name="maxBots" type="number" min="4" max="50" value="${config.maxBots?c}" required></label><br>
<label>Дней от <input name="minDays" type="number" min="30" max="200" value="${config.minDays?c}" required></label>
<label>до <input name="maxDays" type="number" min="30" max="200" value="${config.maxDays?c}" required></label><br>
<p class="muted">Основной исследовательский диапазон: 100–200 дней. Более короткий горизонт (от 30) — только для пилотных проверок.</p><label>Seed <input name="seed" type="number" value="${config.seed?c}" required></label><p class="muted">При тех же настройках и seed сценарии воспроизводятся.</p></fieldset>
<fieldset><legend>Режим</legend><label>Назначение серии <select name="mode"><option value="COLLECT" selected>Сбор данных</option></select></label></fieldset>
<fieldset><legend>Рынки (можно выбрать несколько)</legend>
<#list markets!['BUDGET','COMPETITIVE','ADVERTISING'] as m><label><input type="checkbox" class="market-option" value="${m?html}" <#if config.marketMix?split(',')?seq_contains(m)>checked</#if>>${(marketNames!['Бюджетный','Конкурентный','Дорогая реклама'])[m?index]?html} <small>(${m?html})</small></label></#list>
<input type="hidden" name="marketMix" id="marketMix" value="${config.marketMix?html}"><p class="muted">Выбор влияет на параметры игры, а не на алгоритм покупателя. <a href="#markets">Чем отличаются рынки?</a></p>
<details id="markets"><summary>Чем отличаются рынки</summary><ul>
<li>Бюджетный — ограничены бюджет и ориентир замещающего спроса;</li>
<li>Конкурентный — более высокий ориентир замещающего спроса и бюджет;</li>
<li>Дорогая реклама — выше диапазоны стоимости и веса рекламы; остальные параметры варьируются.</li>
</ul></details></fieldset><fieldset><legend>Политики ботов</legend>
<label>Политики ботов (через запятую, по умолчанию все доступные; между играми состав чередуется)<br>
<textarea name="policyMix" rows="5" maxlength="1200" required>${config.policyMix?html}</textarea></label><br>
<label>SHA-256 модели (только для отдельной оценки ML_V1)<input name="modelSha256" value="${(config.modelSha256!'')?html}" maxlength="64"></label><p class="muted">Для оценки допишите ML_V1 в список политик и укажите SHA-256. Серия не попадёт в обучающий экспорт.</p><details><summary>Все ${policyNames?size} политик и их смысл</summary><p>Когда для стратегии пока нет нужной истории, она сохраняет допустимый текущий план. Предпросмотр ниже показывает состав ближайших игр.</p><ul><#list policyNames as name><li><code>${name?html}</code> — ${policyDescriptions[name]?html}</li></#list></ul></details></fieldset>
<div class="actions"><button type="button" onclick="preview()">Предпросмотр пяти игр</button><button type="submit">Запустить серию</button></div>
</form><p id="error" role="alert"></p><div class="table-wrap"><table><thead><tr><th>№</th><th>Seed</th><th>Рынок</th><th>Боты</th><th>Дни</th><th>Себестоимость</th><th>Спрос / бюджет</th><th>Политики</th></tr></thead><tbody id="preview"></tbody></table></div>
<h2>Последние серии</h2><ul id="series"></ul><p><a href="/admin/bot-analytics">Все серии с фильтрами и результатами →</a></p>
<script><#noparse>
function syncMarkets(){document.querySelector('#marketMix').value=[...document.querySelectorAll('.market-option:checked')].map(el=>el.value).join(',')}
document.querySelectorAll('.market-option').forEach(el=>el.addEventListener('change',syncMarkets));
document.querySelector('#settings').addEventListener('submit',syncMarkets);
fetch('/admin/bot-experiments/series').then(r=>r.json()).then(items=>{
 const list=document.querySelector('#series');for(const item of items){
  const li=document.createElement('li'),link=document.createElement('a');link.href='/admin/bot-experiments/'+item.id;
  link.textContent=`Серия #${item.id}: ${item.status} (${item.mode})`;li.append(link);list.append(li);
 }
});
async function preview(){
  syncMarkets();
 const url='/admin/bot-experiments/preview?'+new URLSearchParams(new FormData(document.querySelector('#settings')));
 const response=await fetch(url);const body=document.querySelector('#preview');body.replaceChildren();
 if(!response.ok){document.querySelector('#error').textContent=await response.text();return}
 document.querySelector('#error').textContent='';
 for(const s of await response.json()){
  const row=body.insertRow();for(const value of [s.number,s.seed,s.market,s.bots,s.horizon,s.baseCost,s.purchaseLimit+' / '+s.dailyBudget,s.policies])row.insertCell().textContent=value;
 }
}
</#noparse></script></body></html>

