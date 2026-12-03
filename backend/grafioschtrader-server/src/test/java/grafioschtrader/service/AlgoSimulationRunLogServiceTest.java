package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import grafioschtrader.repository.AlgoSimulationRunLogJpaRepository;

class AlgoSimulationRunLogServiceTest {

  @Test
  @DisplayName("A failure while writing the run log never reaches the caller, whose run outcome is already settled")
  void writeFailureIsSwallowed() {
    AlgoSimulationRunLogJpaRepository runLogs = mock(AlgoSimulationRunLogJpaRepository.class);
    when(runLogs.save(any())).thenThrow(new IllegalStateException("database gone"));
    PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
    var service = new AlgoSimulationRunLogService(runLogs, mock(GlobalparametersService.class), transactionManager,
        Optional.empty());

    assertThatCode(() -> service.record(new AlgoReplayRunMeasurement(), AlgoSimulationRunLogService.OUTCOME_COMPLETED))
        .doesNotThrowAnyException();
  }
}
