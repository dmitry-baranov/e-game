<#ftl auto_esc=false>
<!doctype html><html lang="ru"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>${title?html}</title><link rel="stylesheet" href="/css/bot-experiments.css"></head><body>
<nav aria-label="Эксперименты"><a href="/admin/bot-analytics">Обзор серий</a><a href="/admin/bot-experiments">Создать серию</a><a href="/admin/bot-experiments/${group.id?c}">Ход серии #${group.id?c}</a><a href="/admin/bot-analytics/series/${group.id?c}" aria-current="page">Результаты серии</a></nav>
<h1>${title?html}</h1><p>Режим: ${(group.mode!'нет данных')?html}; состояние: ${group.status?html}. Генератор: ${(group.generatorVersion!'нет данных')?html}; политики: ${(group.policyVersion!'нет данных')?html}.</p>
<h2>Производственные циклы</h2><div class="cards"><div class="card"><strong>${coverage.coverage.total_cycles?c}</strong>Всего циклов</div><div class="card"><strong>${coverage.coverage.complete_cycles?c}</strong>Полных циклов</div><div class="card"><strong>${coverage.coverage.incomplete_cycles?c}</strong>Неполных циклов</div><div class="card"><strong>${coverage.coverage.zero_sales_cycles?c}</strong>Полных циклов без продаж</div></div><p>Показатели рассчитаны для завершённых игр всей серии; фильтр списка игр их не меняет.</p>
<h2>Политики: завершённые игры</h2><p>Итог после долгов — конечный финансовый результат в игровых денежных единицах, не прибыль за день. Средний итог / день — нормировка конечного итога по горизонту, не дневной заработок. Малая выборка не означает устойчивое преимущество.</p>
<div class="table-wrap"><table><thead><tr><th>Политика</th><th>Ботов, n</th><th>Средний итог после долгов</th><th>Q1 / медиана / Q3</th><th>Положительный итог, n</th><th>Итог / день</th><th>Средний конечный остаток</th></tr></thead><tbody>
<#list coverage.policies as p><tr><td>${(p.policy!'нет данных')?html}</td><td>${p.players?c}</td><td>${(p.mean_result_after_debt!'нет данных')?string?html}</td><td>${(p.q1_result!'—')?string?html} / ${(p.median_result!'—')?string?html} / ${(p.q3_result!'—')?string?html}</td><td>${p.positive_results?c}</td><td>${(p.mean_result_per_day!'нет данных')?string?html}</td><td>${(p.mean_stock!'нет данных')?string?html}</td></tr><#else><tr><td colspan="7">Пока нет завершённых игр с финансовыми результатами.</td></tr></#list>
</tbody></table></div>
<details><summary>Политики по рынкам (описательное сравнение)</summary><p>Только завершённые игры; сравнивайте группы с достаточным количеством игр и одинаковым горизонтом. Медиана — итог после долгов, доля положительных исходов приведена со знаменателем. Этот срез не изменяет общий отчёт выше.</p><label>Рынок для сравнения<select id="slice-market"><option value="">Все</option><#list markets![] as m><option value="${m?html}">${m?html}</option></#list></select></label><label>Политика для сравнения<select id="slice-policy"><option value="">Все</option><#list coverage.policies as p><option value="${(p.policy!'')?html}">${(p.policy!'нет данных')?html}</option></#list></select></label><p id="slice-count" role="status"></p><div class="table-wrap"><table><thead><tr><th>Рынок</th><th>Политика</th><th>Игр</th><th>Ботов</th><th>Медиана</th><th>Положительный итог</th></tr></thead><tbody><#list marketPolicies![] as m><tr class="market-policy" data-market="${m.market?html}" data-policy="${(m.policy!'')?html}"><td>${m.market?html}</td><td>${(m.policy!'нет данных')?html}</td><td>${m.games?c}</td><td>${m.players?c}</td><td>${(m.median_result!'—')?string?html}</td><td>${m.positive?c} / ${m.players?c}</td></tr><#else><tr><td colspan="6">Нет завершённых игр.</td></tr></#list></tbody></table></div></details>
<h2>Качество данных для ML</h2>
<p>По завершённым COLLECT-играм: журнал решений, пригодные для EconoFormer циклы (SQL-фильтр экспорта), разнообразие действий и финансовые риски. Подсчёт выполняется только по запросу; на большой серии может занять время. Seed по политикам могут повторяться.</p>
<button type="button" id="training-load" data-url="/admin/bot-analytics/series/${group.id?c}/training-coverage">Рассчитать покрытие</button>
<p id="training-status" role="status"></p>
<div class="table-wrap"><table id="training-table" hidden><thead><tr><th>Политика</th><th>Игры / seed</th><th>Решения / принятые</th><th>Пропуски склад / кредит</th><th>Строки ML</th><th>Без продаж / с рекламой / риск</th><th>Цена min–max</th><th>Качество min–max</th><th>Ассортимент min–max</th></tr></thead><tbody></tbody></table></div>
<h2>Игры серии</h2><form method="get"><label>Статус<select name="status"><#list ['', 'COMPLETED', 'INCOMPLETE', 'ERROR', 'CANCELLED', 'RUNNING', 'QUEUED', 'WAITING_PAIR'] as s><option value="${s}" <#if statusFilter == s>selected</#if>>${s?has_content?then(s, 'Все')}</option></#list></select></label>
<label>Рынок<select name="market"><option value="">Все</option><#list markets!['Бюджетный', 'Конкурентный', 'Дорогая реклама'] as m><option value="${m?html}" <#if marketFilter == m>selected</#if>>${m?html}</option></#list></select></label><button type="submit">Фильтровать</button><a href="/admin/bot-analytics/series/${group.id?c}">Сбросить</a></form><p>Найдено ${count?c} игр; страница ${page+1}, по 50 игр. Сводки выше рассчитаны для всей серии.</p>
<div class="table-wrap"><table><thead><tr><th>№</th><th>Seed (точная строка)</th><th>Рынок</th><th>Статус</th><th>Ботов</th><th>Дни</th><th>Циклы</th><th>Пропуски: склад / кредит</th><th>Лучший итог после долгов</th></tr></thead><tbody>
<#list games as g><tr><td><a href="/admin/bot-analytics/runs/${g.id?c}?from=series&amp;page=${page?c}&amp;status=${statusFilter?url('UTF-8')}&amp;market=${marketFilter?url('UTF-8')}">Игра № ${g.number?c}</a></td><td>${g.seed?html}</td><td>${g.market?html}</td><td>${g.status?html}</td><td>${g.bots?c}</td><td>${g.completed_days?c} / ${g.horizon?c}</td><td>${g.cycles?c}</td><td>${(g.stock_skips!0)?c} / ${(g.credit_skips!0)?c}</td><td>${(g.best_result!'нет данных')?string?html}</td></tr><#else><tr><td colspan="9">По этому фильтру игр нет.</td></tr></#list></tbody></table></div>
<#if page gt 0><a href="?page=${(page-1)?c}&amp;status=${statusFilter?url('UTF-8')}&amp;market=${marketFilter?url('UTF-8')}">← Предыдущие</a></#if> <#if hasNext><a href="?page=${(page+1)?c}&amp;status=${statusFilter?url('UTF-8')}&amp;market=${marketFilter?url('UTF-8')}">Следующие →</a></#if>
<script><#noparse>
document.querySelector('#training-load').addEventListener('click', async (event) => {
 const button=event.currentTarget, status=document.querySelector('#training-status'), table=document.querySelector('#training-table');
 const body=table.tBodies[0]; button.disabled=true; status.textContent='Выполняется подсчёт…'; table.hidden=true;
 try {
  const response=await fetch(button.dataset.url,{headers:{Accept:'application/json'}});
  if(!response.ok)throw new Error('HTTP '+response.status);
  const rows=await response.json(); body.replaceChildren();
  const range=(a,b)=>a==null||b==null?'—':a+' – '+b;
  let eligible=0, accepted=0;
  for(const r of rows){
   eligible+=Number(r.eligible); accepted+=Number(r.accepted);
   const row=body.insertRow();
   for(const v of [r.policy??'—',r.games+' / '+r.seeds,r.decisions+' / '+r.accepted,r.stock_skips+' / '+r.credit_skips,r.eligible,
    r.zero_sales+' / '+r.advertised+' / '+r.risk_positive,range(r.min_price,r.max_price),range(r.min_quality,r.max_quality),
    range(r.min_assortment,r.max_assortment)])row.insertCell().textContent=v;
  }
  table.hidden=false;status.textContent='SQL-пригодных строк: '+eligible+' из '+accepted+' принятых решений. Первый цикл и неполные наблюдения исключены.';
 }catch(_){status.textContent='Не удалось рассчитать покрытие. Повторите запрос.';}
 finally{button.disabled=false;}
});

function filterSlices(){const market=document.querySelector('#slice-market').value,policy=document.querySelector('#slice-policy').value;
 let groups=0,games=0,players=0;
 for(const row of document.querySelectorAll('.market-policy')){row.hidden=!!((market&&row.dataset.market!==market)||(policy&&row.dataset.policy!==policy));if(!row.hidden){groups++;games+=Number(row.cells[2].textContent);players+=Number(row.cells[3].textContent)}}
 document.querySelector('#slice-count').textContent=`В срезе: ${groups} групп, ${games} игр по группам, ${players} ботов. Одна игра может входить в несколько групп политик.`;
}
document.querySelectorAll('#slice-market, #slice-policy').forEach(el=>el.addEventListener('change',filterSlices));filterSlices();
</#noparse></script></body></html>
