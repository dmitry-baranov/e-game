package ru.itis.diploma.game.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.itis.diploma.game.model.StatisticsInfo;
import java.util.List;
import org.springframework.data.domain.Pageable;

public interface StatisticsInfoRepository extends JpaRepository<StatisticsInfo, Long> {
    long countByManufacturer_Game_Id(Long gameId);
    List<StatisticsInfo> findByManufacturerIdOrderByTradeDateDesc(Long manufacturerId);
    List<StatisticsInfo> findByManufacturerIdOrderByTradeDateDesc(Long manufacturerId, Pageable page);
    List<StatisticsInfo> findByManufacturer_Game_IdOrderByTradeDateAscIdAsc(Long gameId);
    List<StatisticsInfo> findByManufacturer_Game_IdAndTradeDateGreaterThanEqualOrderByTradeDateAscIdAsc(Long gameId, int fromDay);
}
