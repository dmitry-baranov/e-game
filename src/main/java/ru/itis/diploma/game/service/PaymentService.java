package ru.itis.diploma.game.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.itis.diploma.game.model.*;
import ru.itis.diploma.game.repository.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Map;


@Service
@RequiredArgsConstructor
public class PaymentService {

    private static final int MONTH = 30;
    private final BusinessCreditPaymentRepository businessCreditPaymentRepository;
    private final ProductionParametersRepository productionParametersRepository;
    private final InvestmentCreditPaymentRepository investmentCreditPaymentRepository;
    private final SalesTaxPaymentRepository salesTaxPaymentRepository;
    private final ManufacturerRepository manufacturerRepository;
    private final ManufacturerService manufacturerService;
    private final TradingSessionResultsRepository tradingSessionResultsRepository;

    public void makePayments(Game game, Map<Long, StatisticsInfo> statistics) {
        if (game.getCurrentDay() % MONTH == 0) settleSalesTax(game, statistics);
        makeInvestmentCreditPayments(game, statistics);
        makeBusinessCreditPayments(game, statistics);
    }

    public void settleSalesTax(Game game, Map<Long, StatisticsInfo> statistics) {
        var manufacturers = manufacturerService.getGameManufacturers(game.getId());
        BigDecimal salesTax = game.getSalesTax();
        if (game.getCurrentDay() > 0) {
            ArrayList<SalesTaxPayment> salesTaxPayments = new ArrayList<>();
            for (Manufacturer manufacturer : manufacturers) {
                Optional<SalesTaxPayment> lastPayment = salesTaxPaymentRepository.findLastByManufacturerId(manufacturer.getId());
                int lastPaymentDate = lastPayment.isPresent() ? lastPayment.get().getDate() : 0;

                if (lastPaymentDate >= game.getCurrentDay()) continue;
                BigDecimal purchasesTotal = tradingSessionResultsRepository.getPurchasesTotal(manufacturer.getId(), lastPaymentDate, game.getCurrentDay());
                StatisticsInfo statisticsInfo = statistics.get(manufacturer.getId());
                if (purchasesTotal != null) {
                    var taxAmount = purchasesTotal.multiply(salesTax).divide(BigDecimal.valueOf(100), 2, RoundingMode.UP);
                    var payment = SalesTaxPayment.builder()
                        .amount(taxAmount)
                        .date(game.getCurrentDay())
                        .manufacturer(manufacturer)
                        .build();
                    salesTaxPayments.add(payment);
                    if (statisticsInfo != null) statisticsInfo.setPaidTaxesAmount(taxAmount);
                    manufacturer.setBalance(manufacturer.getBalance().subtract(taxAmount));
                    manufacturerRepository.save(manufacturer);
                } else {
                    if (statisticsInfo != null) statisticsInfo.setPaidTaxesAmount(BigDecimal.ZERO);
                }
            }
            salesTaxPaymentRepository.saveAll(salesTaxPayments);
        }
    }

    private void makeBusinessCreditPayments(Game game, Map<Long, StatisticsInfo> statistics) {
        var payments = businessCreditPaymentRepository.findByProductionParameters_Manufacturer_Game_IdAndNextDate(game.getId(),game.getCurrentDay());
        for (BusinessCreditPayment payment : payments) {
                var manufacturer = payment.getProductionParameters().getManufacturer();
                var nextAmount = payment.getNextAmount();
                var paymentProductionParameters = payment.getProductionParameters();
                var newPayment = BusinessCreditPayment.builder()
                    .productionParameters(paymentProductionParameters)
                    .date(game.getCurrentDay())
                    .build();
                if (nextAmount.compareTo(EconomicRules.available(manufacturer.getBalance())) <= 0) {
                    newPayment.setAmount(nextAmount);
                    manufacturer.setBalance(manufacturer.getBalance().subtract(nextAmount));
                } else {
                    newPayment.setAmount(EconomicRules.available(manufacturer.getBalance()));
                    paymentProductionParameters.setInterestRateBusinessCredit(paymentProductionParameters.getInterestRateBusinessCredit().add(BigDecimal.ONE));
                    productionParametersRepository.save(paymentProductionParameters);
                    var amount = nextAmount.subtract(newPayment.getAmount());
                    newPayment.setNextAmount(amount.add(calculateBusinessCreditInterestAmount(
                        amount,
                        paymentProductionParameters.getInterestRateBusinessCredit(),
                        paymentProductionParameters.getTimeToMarket())));
                    newPayment.setNextDate(game.getCurrentDay() + 2 * paymentProductionParameters.getTimeToMarket());
                    manufacturer.setBalance(manufacturer.getBalance().min(BigDecimal.ZERO));
                }
                businessCreditPaymentRepository.save(newPayment);
                manufacturerRepository.save(manufacturer);
                StatisticsInfo statisticsInfo = statistics.get(manufacturer.getId());
                statisticsInfo.setRepaidBusinessCreditAmount(statisticsInfo.getRepaidBusinessCreditAmount().add(newPayment.getAmount()));
        }
    }

    private void makeInvestmentCreditPayments(Game game, Map<Long, StatisticsInfo> statistics) {
        var manufacturers = manufacturerService.getGameManufacturers(game.getId());
        List<InvestmentCreditPayment> allPayments = investmentCreditPaymentRepository
            .findAllByManufacturerIdInAndNextDate(manufacturers.stream().map(Manufacturer::getId)
                .toList(), game.getCurrentDay());
        var counts = new java.util.HashMap<Long,Long>();
        for(var p:investmentCreditPaymentRepository.findAllByManufacturer_Game_Id(game.getId()))
            counts.merge(p.getManufacturer().getId(),1L,Long::sum);
        for (InvestmentCreditPayment payment : allPayments) {
            var manufacturer = payment.getManufacturer();
            var debt = manufacturer.getInvestmentCreditDebt();
            if (debt.compareTo(BigDecimal.ZERO) > 0) {
                var newPayment = InvestmentCreditPayment.builder()
                    .manufacturer(manufacturer)
                    .date(game.getCurrentDay())
                    .nextDate(game.getCurrentDay() + MONTH)
                    .build();
                var monthlyPrincipalPayment = debt
                    .divide(manufacturer.getInvestmentCreditTermMonths()
                            .subtract(
                                BigDecimal.valueOf(counts.getOrDefault(manufacturer.getId(),1L))
                                    .subtract(BigDecimal.ONE)).max(BigDecimal.ONE),
                        2, RoundingMode.UP).min(debt);
                var interestAmount = EconomicRules.interest(debt, game.getInterestRateInvestmentCredit(),game.getCurrentDay()-payment.getDate());
                var cash = EconomicRules.available(manufacturer.getBalance());
                var fullPayment = monthlyPrincipalPayment.add(interestAmount);
                if (fullPayment.compareTo(cash) <= 0) {
                    newPayment.setPrincipalPayment(monthlyPrincipalPayment);
                    newPayment.setInterestAmount(interestAmount);
                    manufacturer.setBalance(manufacturer.getBalance().subtract(fullPayment));
                    manufacturer.setInvestmentCreditDebt(debt.subtract(monthlyPrincipalPayment));
                } else {
                    if (interestAmount.compareTo(cash) <= 0) {
                        newPayment.setInterestAmount(interestAmount);
                        newPayment.setPrincipalPayment(cash.subtract(interestAmount));
                        if (newPayment.getPrincipalPayment().compareTo(BigDecimal.ZERO) > 0) {
                            manufacturer.setInvestmentCreditDebt(debt.subtract(newPayment.getPrincipalPayment()));
                        }
                    } else {
                        newPayment.setInterestAmount(cash);
                        newPayment.setPrincipalPayment(BigDecimal.ZERO);
                        manufacturer.setInvestmentCreditDebt(debt.add(interestAmount.subtract(cash)));
                    }
                    manufacturer.setBalance(manufacturer.getBalance().min(BigDecimal.ZERO));
                    manufacturer.setInvestmentCreditTermMonths(manufacturer.getInvestmentCreditTermMonths().add(BigDecimal.ONE));
                }
                if (manufacturer.getInvestmentCreditDebt().signum() == 0) { newPayment.setNextDate(null); manufacturer.setInvestmentCreditIsRepaid(true); }
                manufacturerRepository.save(manufacturer);
                investmentCreditPaymentRepository.save(newPayment);
                StatisticsInfo statisticsInfo = statistics.get(manufacturer.getId());
                statisticsInfo.setRepaidInvestmentCreditAmount(newPayment.getPrincipalPayment().add(newPayment.getInterestAmount()));
            }
        }
    }

    public static BigDecimal calculateBusinessCreditInterestAmount(BigDecimal amount,
                                                                   BigDecimal interestRateBusinessCredit,
                                                                   Integer timeToMarket) {
        return EconomicRules.interest(amount, interestRateBusinessCredit, timeToMarket * 2);
    }
}
