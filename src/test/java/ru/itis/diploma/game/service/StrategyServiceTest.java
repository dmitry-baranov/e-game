package ru.itis.diploma.game.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import ru.itis.diploma.game.model.Manufacturer;
import ru.itis.diploma.game.repository.ManufacturerRepository;
import ru.itis.diploma.game.repository.PersonalScenarioRepository;
import ru.itis.diploma.game.repository.RecommendationHistoryRepository;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class StrategyServiceTest {
    @Test
    void cannotChooseAnotherPlayersPersonalScenario() {
        var snapshots = mock(StrategySnapshotService.class);
        var manufacturers = mock(ManufacturerRepository.class);
        var plans = mock(PersonalScenarioRepository.class);
        var history = mock(RecommendationHistoryRepository.class);
        var own = Manufacturer.builder().id(3L).build();
        when(snapshots.owner(1L, 2L)).thenReturn(own);
        when(plans.findByIdAndManufacturerId(7L, 3L)).thenReturn(Optional.empty());
        var service = new StrategyService(snapshots, mock(StrategyCoordinator.class), manufacturers,
            plans, history, new ObjectMapper());
        assertThrows(AccessDeniedException.class, () -> service.select(1L, 2L, "PERSONAL:7", null));
        verifyNoInteractions(manufacturers);
    }

}
