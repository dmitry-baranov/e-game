package ru.itis.diploma.game.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.itis.diploma.game.dto.CreateGameDto;
import ru.itis.diploma.game.dto.GameDto;
import ru.itis.diploma.exception.EntityNotFoundException;
import ru.itis.diploma.game.model.Game;
import ru.itis.diploma.game.model.GameResult;
import ru.itis.diploma.game.model.Manufacturer;
import ru.itis.diploma.game.model.enums.GameStatus;
import ru.itis.diploma.game.repository.GameRepository;
import ru.itis.diploma.game.repository.GameResultRepository;
import ru.itis.diploma.game.repository.ManufacturerRepository;
import ru.itis.diploma.game.service.AccountService;
import ru.itis.diploma.game.service.GameService;
import ru.itis.diploma.game.service.ManufacturerService;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;


@Service
@RequiredArgsConstructor
public class GameServiceImpl implements GameService {

    private final AccountService accountService;
    private final GameRepository gameRepository;
    private final GameResultRepository gameResultRepository;
    private final ManufacturerService manufacturerService;
    private final ManufacturerRepository manufacturerRepository;
    private final ru.itis.diploma.game.service.PaymentService paymentService;

    @Override
    public Game getGameById(Long id) {
        return gameRepository.findById(id).orElseThrow(() -> new EntityNotFoundException("Игра не найдена"));
    }

    @Override
    @Transactional
    public void createGame(CreateGameDto gameDto) {
        createGameForParticipants(gameDto);
    }

    /** Создаёт игру с явно выбранными участниками независимо от того, люди это или боты. */
    public Game createGameForParticipants(CreateGameDto gameDto) {
        validate(gameDto);
        var newGame = Game.builder()
            .name(gameDto.getName())
            .timeUnit(gameDto.getTimeUnit())
            .startDate(LocalDateTime.now())
            .status(GameStatus.CREATED)
            .currentDay(0)
            .interestRateInvestmentCredit(gameDto.getInterestRateInvestmentCredit())
            .interestRateBusinessCredit(gameDto.getInterestRateBusinessCredit())
            .investmentCreditTermMonths(gameDto.getInvestmentCreditTermMonths())
            .salesTax(gameDto.getSalesTax())
            .baseCostPrice(gameDto.getBaseCostPrice())
            .baseAdvertisementPrice(gameDto.getBaseAdvertisementPrice())
            .productPower(gameDto.getProductPower())
            .assortmentWeight(gameDto.getAssortmentWeight())
            .advertisementWeight(gameDto.getAdvertisementWeight())
            .qualityWeight(gameDto.getQualityWeight())
            .purchaseLimit(gameDto.getPurchaseLimit())
            .habitWeight(gameDto.getHabitWeight())
            .dailySpendingLimit(gameDto.getDailySpendingLimit())
            .absoluteQualityProductLife(gameDto.getAbsoluteQualityProductLife())
            .habitTrackingDays(gameDto.getHabitTrackingDays())
            .build();
        gameRepository.save(newGame);
        createManufacturers(newGame, gameDto.getAccountIds());
        return newGame;
    }

    private void createManufacturers(Game newGame, List<Long> accountIds) {
        List<Manufacturer> manufacturers = accountIds.stream()
            .map(userId -> Manufacturer.builder()
                .game(newGame)
                .account(accountService.getById(userId))
                .investmentCreditDebt(BigDecimal.ZERO)
                .currentProductCount(0)
                .investmentCreditIsRepaid(false)
                .build())
            .toList();
        manufacturerRepository.saveAll(manufacturers);
    }

    @Override
    public List<GameDto> getAccountGames(Long accountId) {
        List<Manufacturer> accountManufacturers = manufacturerRepository.findByAccount_Id(accountId);
        return GameDto.from(gameRepository.findByIdIn(
            accountManufacturers.stream()
                .map(manufacturer -> manufacturer.getGame().getId())
                .toList()));
    }

    @Override
    public List<GameDto> getAllGames() {
        return GameDto.from(gameRepository.findAll());
    }

    @Override
    public Game save(Game game) {
        return gameRepository.save(game);
    }

    @Override
    @Transactional
    public void setStatus(Long gameId, GameStatus status) {
        Game game = gameRepository.lockById(gameId).orElseThrow();
        if (game.getStatus() != GameStatus.FINISHED) game.setStatus(status);
    }

    @Override
    @Transactional
    public void finishGame(Long id) {
        Game game = gameRepository.lockById(id).orElseThrow();
        if (game.getStatus() == GameStatus.FINISHED) return;
        paymentService.settleSalesTax(game, java.util.Map.of());
        game.setStatus(GameStatus.FINISHED);
        game.setEndDate(LocalDateTime.now());
        save(game);

        var manufacturers = manufacturerService.getGameManufacturers(game.getId());
        var gameResults = manufacturers.stream()
            .map(m -> GameResult.builder()
                .game(game)
                .manufacturer(m)
                .result(calculateFinishFinancialStatus(m, game))
                .build())
            .toList();
        gameResultRepository.saveAll(gameResults);
    }

    public List<GameResult> getGameResults(Game game) {
        return gameResultRepository.findByGameId(game.getId());
    }

    @Override
    public boolean existActiveGame() {
        return gameRepository.findFirstByStatusNot(GameStatus.FINISHED).isPresent();
    }

    private static void validate(CreateGameDto d) {
        if(d.getName()==null || d.getName().isBlank() || d.getName().length()>200 ||
            d.getAccountIds()==null || d.getAccountIds().isEmpty() || d.getAccountIds().size()>1000 ||
            d.getAccountIds().stream().anyMatch(x->x==null || x<=0) ||
            new java.util.HashSet<>(d.getAccountIds()).size()!=d.getAccountIds().size())
            throw new IllegalArgumentException("Некорректное имя или участники игры");
        positive(d.getTimeUnit(),1440); positive(d.getHabitTrackingDays(),3650);
        positive(d.getPurchaseLimit(),10000000); positive(d.getAbsoluteQualityProductLife(),3650);
        range(d.getBaseCostPrice(),"0.01","1000000"); range(d.getBaseAdvertisementPrice(),"0","1000000");
        range(d.getProductPower(),"0","1000000"); range(d.getDailySpendingLimit(),"0.01","1000000000000");
        range(d.getInterestRateInvestmentCredit(),"0","1000"); range(d.getInterestRateBusinessCredit(),"0","1000");
        range(d.getInvestmentCreditTermMonths(),"1","120");
        if(d.getInvestmentCreditTermMonths().stripTrailingZeros().scale()>0) throw new IllegalArgumentException("Срок кредита должен быть целым");
        range(d.getSalesTax(),"0","100");
        for(var w:java.util.Arrays.asList(d.getAssortmentWeight(),d.getQualityWeight(),d.getAdvertisementWeight(),d.getHabitWeight()))
            range(w,"0","1000");
    }
    private static void positive(Integer x,int max) {
        if(x==null || x<1 || x>max) throw new IllegalArgumentException("Некорректный целочисленный параметр игры");
    }
    private static void range(BigDecimal x,String min,String max) {
        if(x==null || x.compareTo(new BigDecimal(min))<0 || x.compareTo(new BigDecimal(max))>0)
            throw new IllegalArgumentException("Экономический параметр вне допустимого диапазона");
    }

    private BigDecimal calculateFinishFinancialStatus(Manufacturer manufacturer, Game game) {
        var debts = manufacturerService.calculateManufacturerInvestmentCreditDebt(manufacturer, game)
            .add(manufacturerService.calculateManufacturerBusinessCreditDebt(manufacturer));
        return manufacturer.getBalance().subtract(debts);
    }

}
