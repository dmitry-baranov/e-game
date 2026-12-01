package ru.itis.diploma.game.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.itis.diploma.game.model.*;
import ru.itis.diploma.game.model.enums.GameStatus;
import ru.itis.diploma.game.repository.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class TradingSessionService {

    private final ManufacturerService manufacturerService;
    private final TradingSessionResultsRepository tradingSessionResultsRepository;
    private final BuyerService buyerService;
    private final PaymentService paymentService;
    private final StatisticsInfoRepository statisticsInfoRepository;
    private final GameRepository gameRepository;
    private final CycleObservationService cycleObservations;
    private final ProductionParametersRepository productions;
    private final AdvertisementRepository advertisements;
    private final InvestmentCreditPaymentRepository investments;
    private final BusinessCreditPaymentRepository business;

    @Transactional
    public void doDaysActivities(Game requestedGame) {
        Game game = gameRepository.lockById(requestedGame.getId()).orElseThrow();
        if (game.getStatus() != GameStatus.STARTED ||
            !game.getCurrentDay().equals(requestedGame.getCurrentDay())) return;
        game.setCurrentDay(game.getCurrentDay() + 1);
        Map<Long, StatisticsInfo> statistics = new HashMap<>();
        var manufacturers = manufacturerService.getGameManufacturers(game.getId()).stream().filter(Manufacturer::isEnteredInitialProductionParameters).toList();
        var purchaseCountsByManufacturerId = getPurchaseCountsByManufacturerId(
            manufacturers.stream()
                .map(Manufacturer::getId)
                .toList(), game.getHabitTrackingDays(), game.getCurrentDay());
        Map<Long, ProductionParameters> latest = new HashMap<>();
        for (var p : productions.findByManufacturer_Game_IdOrderByStartDateAscIdAsc(game.getId()))
            latest.put(p.getManufacturer().getId(), p);
        Map<Long,Integer> activeAds = new HashMap<>();
        for (var a : advertisements.findByManufacturer_Game_IdOrderByStartDateAscIdAsc(game.getId())) {
            int intensity = EconomicRules.activeAdvertising(a.getStartDate(),a.getEndDate(),a.getIntensityIndex(),game.getCurrentDay());
            if (intensity > 0) activeAds.put(a.getManufacturer().getId(), intensity);
        }
        var productionParametersList = manufacturers.stream().sorted(Comparator.comparing(Manufacturer::getId))
            .map(m -> java.util.Objects.requireNonNull(latest.get(m.getId()), "Missing production plan")).toList();
        Map<Long,Double> scores = new HashMap<>();
        for (var p : productionParametersList) {
            long id = p.getManufacturer().getId();
            scores.put(id, calculateValue(game,p,purchaseCountsByManufacturerId.getOrDefault(id,0),activeAds.getOrDefault(id,0)));
        }
        produceManufacturersProductsToMarket(game, productionParametersList, statistics);
        buyerService.makePurchases(game, productionParametersList, statistics, scores);
        paymentService.makePayments(game, statistics);
        setCurrentCreditDebtsAndBalanceToStatisticsInfo(game, statistics);
        statisticsInfoRepository.saveAllAndFlush(statistics.values());
        cycleObservations.refresh(game.getId());
        gameRepository.save(game);
    }

    private void setCurrentCreditDebtsAndBalanceToStatisticsInfo(Game game, Map<Long, StatisticsInfo> statistics) {
        var manufacturers = manufacturerService.getGameManufacturers(game.getId());
        var latestPayment = new HashMap<Long,Integer>();
        for(var p: investments.findAllByManufacturer_Game_Id(game.getId()))
            if(p.getDate()!=null) latestPayment.merge(p.getManufacturer().getId(),p.getDate(),Math::max);
        var operatingDebt=new HashMap<Long,BigDecimal>();
        for(var p: business.findByProductionParameters_Manufacturer_Game_IdAndNextDateGreaterThan(game.getId(),game.getCurrentDay()))
            if(p.getNextAmount()!=null) operatingDebt.merge(p.getProductionParameters().getManufacturer().getId(),p.getNextAmount(),BigDecimal::add);
        manufacturers.forEach(m -> {
            var row=statistics.get(m.getId());
            if (row == null) return;
            row.setProductsInStock(m.getCurrentProductCount());
            row.setBalance(m.getBalance());
            var debt=m.getInvestmentCreditDebt()==null ? BigDecimal.ZERO : m.getInvestmentCreditDebt();
            row.setCurrentInvestmentCreditDebtAmount(debt.add(EconomicRules.interest(debt,
                game.getInterestRateInvestmentCredit(),game.getCurrentDay()-latestPayment.getOrDefault(m.getId(),game.getCurrentDay()))));
            row.setCurrentBusinessCreditDebtAmount(operatingDebt.getOrDefault(m.getId(),BigDecimal.ZERO));
        });
    }

    private void produceManufacturersProductsToMarket(Game game, List<ProductionParameters> productionParametersList,
                                                       Map<Long, StatisticsInfo> statistics) {
        for (ProductionParameters productionParameters : productionParametersList) {
            var statisticsInfo = new StatisticsInfo();
            statisticsInfo.setManufacturer(productionParameters.getManufacturer());
            statisticsInfo.setProductionCapacityPerDay(productionParameters.getProductionCapacityPerDay());
            var timeToMarket = productionParameters.getTimeToMarket();
            var productsProduced = 0;
            Manufacturer manufacturer = productionParameters.getManufacturer();
            if ((game.getCurrentDay() - productionParameters.getStartDate()) <= timeToMarket) {
                if ((productionParameters.getStartDate() + timeToMarket) == game.getCurrentDay()) {
                    productsProduced = productionParameters.getProductCount() - (timeToMarket - 1) *
                        productionParameters.getProductionCapacityPerDay();
                } else {
                    productsProduced = productionParameters.getProductionCapacityPerDay();
                }
            }
            manufacturer.setCurrentProductCount(manufacturer.getCurrentProductCount() + productsProduced);
            statisticsInfo.setProductsProduced(productsProduced);
            statisticsInfo.setTradeDate(game.getCurrentDay());
            statisticsInfo.setPaidTaxesAmount(BigDecimal.ZERO);
            statisticsInfo.setCurrentInvestmentCreditDebtAmount(BigDecimal.ZERO);
            statisticsInfo.setCurrentBusinessCreditDebtAmount(BigDecimal.ZERO);
            statisticsInfo.setRepaidInvestmentCreditAmount(BigDecimal.ZERO);
            statisticsInfo.setRepaidBusinessCreditAmount(BigDecimal.ZERO);
            statistics.put(manufacturer.getId(), statisticsInfo);
        }
    }

    public Map<Long, Integer> getPurchaseCountsByManufacturerId(List<Long> manufacturerIds, int habitTrackingDays, int currentDay) {
        int startDate = currentDay - habitTrackingDays > 0 ? currentDay - habitTrackingDays : 1;
        Map<Long, Integer> counts = new HashMap<>();
        if (manufacturerIds.isEmpty()) return counts;
        for (Object[] row : tradingSessionResultsRepository.sumProductsByManufacturerSince(startDate, manufacturerIds))
            counts.put((Long) row[0], Math.toIntExact((Long) row[1]));
        return counts;
    }

    private double calculateValue(Game game, ProductionParameters p, int purchases, int intensity) {
        double habit = purchases / ((double) game.getPurchaseLimit() * game.getHabitTrackingDays());
        return EconomicRules.attractiveness(p.getQualityIndex(),game.getQualityWeight(),intensity,
            game.getAdvertisementWeight(),p.getAssortment(),p.getProductCount(),game.getAssortmentWeight(),
            habit,game.getHabitWeight(),p.getPrice());
    }
}
