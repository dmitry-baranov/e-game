package ru.itis.diploma.experiment.analytics;

import lombok.RequiredArgsConstructor;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;
import ru.itis.diploma.experiment.model.ExperimentRun;
import ru.itis.diploma.experiment.repository.ExperimentRunRepository;
import ru.itis.diploma.experiment.service.ExperimentScenarios;
import ru.itis.diploma.experiment.repository.ExperimentSeriesRepository;

import java.util.List;
import java.util.Map;

/**
 * Администраторские страницы чтения результатов: серия → отфильтрованные игры
 * → выбранный бот → его дни, реальные циклы, предложенные решения и платежи.
 * Страница серии выводит агрегаты ВСЕХ COMPLETED игр; фильтр статус/рынок
 * действует только на пагинированную таблицу отдельных попыток.
 */
@Controller @RequiredArgsConstructor
@RequestMapping("/admin/bot-analytics")
@PreAuthorize("hasAuthority('ADMIN')")
@ConditionalOnProperty(name = "experiment.enabled", havingValue = "true")
public class BotAnalyticsController {
    private final ExperimentRunRepository runs;
    private final ExperimentSeriesRepository series;
    private final ExperimentReports reports;
    private final BotAnalyticsReadRepository analytics;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper;

    /**
     * Показывает страницу серий с фильтрами по статусу и режиму.
     *
     * @param status фильтр статуса серии
     * @param mode фильтр режима серии
     * @param page номер страницы, начиная с нуля
     * @param model модель представления
     * @return имя шаблона списка серий
     * @throws ResponseStatusException если фильтр или номер страницы недопустим
     */
    @GetMapping
    public String index(@RequestParam(defaultValue = "") String status,
                        @RequestParam(defaultValue = "") String mode,
                        @RequestParam(defaultValue = "0") int page, Model model) {
        if (page < 0 || page > 100000 || !List.of("", "RUNNING", "PAUSED", "DONE", "EXHAUSTED", "STOPPED").contains(status) ||
            !List.of("", "COLLECT", "EVALUATE").contains(mode))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        model.addAttribute("title", "Аналитика ботов и моделей");
        model.addAttribute("series", analytics.series(status, mode, page * 50));
        long count = analytics.seriesCount(status, mode);
        model.addAttribute("statusFilter", status);
        model.addAttribute("modeFilter", mode);
        model.addAttribute("page", page);
        model.addAttribute("count", count);
        model.addAttribute("hasNext", count > (long) (page + 1) * 50);
        return "bot_analytics";
    }

    /**
     * Показывает агрегаты и страницу попыток выбранной серии.
     *
     * @param id идентификатор серии
     * @param page номер страницы попыток, начиная с нуля
     * @param status фильтр статуса попытки
     * @param market фильтр рынка
     * @param model модель представления
     * @return имя шаблона аналитики серии
     * @throws ResponseStatusException если серия не найдена или параметры фильтрации недопустимы
     */
    @GetMapping("/series/{id}")
    public String series(@PathVariable Long id, @RequestParam(defaultValue = "0") int page,
                         @RequestParam(defaultValue = "") String status,
                         @RequestParam(defaultValue = "") String market, Model model) {
        var group = series.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (page < 0 || page > 100000) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if (!List.of("", "COMPLETED", "INCOMPLETE", "ERROR", "CANCELLED", "RUNNING", "QUEUED", "WAITING_PAIR").contains(status) ||
            !marketAllowed(market))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        model.addAttribute("title", "Серия #" + id);
        model.addAttribute("group", group);
        model.addAttribute("coverage", reports.report(id));
        // Срез по рынку и политике вычисляется по завершённым играм; нулевые/неполные
        // попытки остаются в счётчиках статусов, но не превращаются в финансовые итоги.
        model.addAttribute("marketPolicies", analytics.marketPolicies(id));
        model.addAttribute("games", analytics.runs(id, status, market, page * 50));
        model.addAttribute("page", page);
        long count = analytics.runCount(id, status, market);
        model.addAttribute("count", count);
        model.addAttribute("statusFilter", status);
        model.addAttribute("marketFilter", market);
        model.addAttribute("markets", ExperimentScenarios.MARKET_NAMES);
        model.addAttribute("hasNext", count > (long) (page + 1) * 50);
        return "bot_analytics_series";
    }

    /**
     * Показывает подробную аналитику попытки и выбранного в её игре бота.
     * Параметр {@code from} и фильтры нужны только для возврата в исходный список;
     * они проверяются сервером, а бот должен принадлежать выбранной игре.
     *
     * @param id идентификатор попытки
     * @param bot идентификатор анализируемого производителя или {@code null} для выбора первого
     * @param compareBot идентификатор производителя для сравнения продаж
     * @param from тип исходной страницы
     * @param page номер страницы исходного списка
     * @param status фильтр статуса исходного списка
     * @param market фильтр рынка исходного списка
     * @param model модель представления
     * @return имя шаблона аналитики попытки
     * @throws ResponseStatusException если попытка, игра или бот не найдены либо параметры недопустимы
     */
    @GetMapping("/runs/{id}")
    public String run(@PathVariable Long id, @RequestParam(required = false) Long bot,
                      @RequestParam(required = false) Long compareBot,
                      @RequestParam(defaultValue = "series") String from,
                      @RequestParam(defaultValue = "0") int page,
                      @RequestParam(defaultValue = "") String status,
                      @RequestParam(defaultValue = "") String market, Model model) {
        var run = runs.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (run.getGame() == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (!List.of("series", "game", "status").contains(from) || page < 0 || page > 100000 ||
            !List.of("", "COMPLETED", "INCOMPLETE", "ERROR", "CANCELLED", "RUNNING", "QUEUED", "WAITING_PAIR").contains(status) ||
            !marketAllowed(market))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        Long game = run.getGame().getId();
        String seriesUrl = UriComponentsBuilder.fromPath("/admin/bot-analytics/series/{id}")
            .queryParam("page", page).queryParam("status", status).queryParam("market", market)
            .buildAndExpand(run.getSeries().getId()).encode().toUriString();
        String backUrl = switch (from) {
            case "game" -> "/game/" + game;
            case "status" -> "/admin/bot-experiments/" + run.getSeries().getId();
            default -> seriesUrl;
        };
        model.addAttribute("backUrl", backUrl);
        model.addAttribute("from", from);
        model.addAttribute("page", page);
        model.addAttribute("statusFilter", status);
        model.addAttribute("marketFilter", market);
        model.addAttribute("backLabel", switch (from) {
            case "game" -> "К странице игры";
            case "status" -> "К управлению серией";
            default -> "К списку игр серии";
        });
        model.addAttribute("seriesUrl", seriesUrl);
        model.addAttribute("botSelectionUrl", UriComponentsBuilder.fromPath("/admin/bot-analytics/runs/{id}")
            .queryParam("from", from).queryParam("page", page).queryParam("status", status)
            .queryParam("market", market).buildAndExpand(id).encode().toUriString());
        var players = analytics.players(game);
        if (bot == null && !players.isEmpty()) {
            bot = ((Number) players.get(0).get("id")).longValue();
        }
        if (bot != null && !containsPlayer(players, bot)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        if (compareBot != null && (compareBot.equals(bot) || !containsPlayer(players, compareBot))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        model.addAttribute("title", "Игра #" + run.getNumber());
        model.addAttribute("run", run);
        model.addAttribute("game", analytics.game(game));
        model.addAttribute("players", players);
        model.addAttribute("seriesMode", run.getSeries().getMode());
        model.addAttribute("bot", bot);
        model.addAttribute("compareBot", compareBot);
        model.addAttribute("compareDays", compareBot == null ? List.of() : analytics.salesDays(compareBot));
        if (bot != null) {
            model.addAttribute("days", analytics.days(bot));
            // Продажи цикла — сумма за наблюдаемые дни (start_date, start_date+duration].
            // Если дней меньше duration, метка неполная: не выдавать её за прибыль цикла.
            List<Map<String, Object>> cycles = analytics.cycles(bot).stream()
                .map(BotAnalyticsReadRepository.CycleRow::templateModel).toList();
            model.addAttribute("cycles", cycles);
            model.addAttribute("ads", analytics.advertisements(bot));
            model.addAttribute("investmentPayments", analytics.investmentPayments(bot));
            model.addAttribute("businessPayments", analytics.businessPayments(bot));
            model.addAttribute("taxes", analytics.taxes(bot));
            model.addAttribute("trades", analytics.trades(bot));
            var decisions = analytics.decisions(id, bot);
            // Вверху хронологии показываем смысл плана; исходный JSON остаётся в деталях.
            for (Map<String, Object> decision : decisions) {
                String actionJson = (String) decision.get("proposed_action_json");
                decision.put("plan", describePlan(actionJson));
            }
            model.addAttribute("decisions", decisions);
        }
        return "bot_analytics_run";
    }

    @GetMapping("/runs/{id}/decisions/{decisionId}") @ResponseBody
    public Map<String, Object> decisionDetails(@PathVariable Long id, @PathVariable Long decisionId) {
        return analytics.decisionDetails(id, decisionId).stream().findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @GetMapping("/series/{id}/training-coverage") @ResponseBody
    public List<Map<String, Object>> trainingCoverage(@PathVariable Long id) {
        if (!series.existsById(id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return analytics.trainingCoverage(id);
    }

    private static boolean containsPlayer(List<Map<String, Object>> players, long manufacturerId) {
        for (Map<String, Object> player : players) {
            long playerId = ((Number) player.get("id")).longValue();
            if (playerId == manufacturerId) {
                return true;
            }
        }
        return false;
    }

    private String describePlan(String actionJson) {
        try {
            JsonNode action = mapper.readTree(actionJson);
            return "Партия " + action.path("productCount").asText("—") +
                ", цена " + action.path("price").asText("—") +
                ", качество " + action.path("qualityIndex").asText("—") +
                ", ассортимент " + action.path("assortment").asText("—") +
                ", реклама " + action.path("advertisingIntensityIndex").asText("—") +
                " × " + action.path("advertisingDays").asText("—") + " дн.";
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return "План доступен в исходной записи";
        }
    }

    /**
     * Проверяет, допустимо ли имя рынка в фильтре аналитики.
     *
     * @param name имя рынка или пустая строка без фильтрации
     * @return {@code true}, если рынок известен либо фильтр не задан
     */
    private static boolean marketAllowed(String name) {
        return name.isEmpty() || ExperimentScenarios.MARKET_NAMES.contains(name);
    }

}
