package grafioschtrader.repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

import org.springframework.data.jpa.repository.JpaRepository;

import grafiosch.entities.TaskDataChange;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.entities.Dividend;
import grafioschtrader.entities.DividendSplit;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.TaskTypeExtended;

public abstract class DividendSplitsHelper {

  /** Days after a split until a provider of split-adjusted dividends is expected to have converted them. */
  private static final int DAYS_UNTIL_DIVIDENDS_REFLECT_SPLIT = 7;

  /**
   * Splits or dividends are only added if they are not already present in the database. The distinction is made by the
   * date of the event, e.g. split date or ex-date for dividends.
   *
   * @param <S>
   * @param security                The security concerned
   * @param dividendSplitsRead      Splits or dividends that may be added.
   * @param existingDividendsSplits Split or dividend of persistence
   * @param jpaRepository           Repository for saving to the persistence.
   * @return The new dividends or splits saved on the persistency.
   */
  public static <S extends DividendSplit> List<S> updateDividendSplitData(Security security, List<S> dividendSplitsRead,
      List<S> existingDividendsSplits, JpaRepository<S, Integer> jpaRepository) {

    List<S> canCreateDividendSplits = dividendSplitsRead.stream().filter(ns -> existingDividendsSplits.stream()
        .filter(es -> es.getEventDate().isEqual(ns.getEventDate())).findFirst().isEmpty()).peek(ns -> {
          ns.setCreateType(CreateType.CONNECTOR_CREATED);
          ns.setCreateModifyTime(LocalDateTime.now());
        }).collect(Collectors.toList());
    return jpaRepository.saveAll(canCreateDividendSplits);
  }

  /**
   * Completes the amount as paid and the split-adjusted amount of each dividend from the one that was delivered.
   * Without it the dividend yield per share would not be correct after a split.
   *
   * @param splits        the splits of the security
   * @param dividends     the dividends of the connector, possibly followed by newer ones of a dividend calendar
   * @param connector     the connector which delivered the dividends
   * @param lastDelivered the most recent ex-date delivered by the connector; a later dividend comes from a calendar,
   *                      which states the amount as paid. Null when the connector delivered none.
   */
  static void splitAdjustDividends(List<Securitysplit> splits, List<Dividend> dividends, IFeedConnector connector,
      LocalDate lastDelivered) {
    double notReflected = lastDelivered == null || connector.isSplitAfterLastDividendReflected() ? 1
        : Securitysplit.calcSplitFatorForFromDate(splits, lastDelivered);
    for (Dividend dividend : dividends) {
      double factor = Securitysplit.calcSplitFatorForFromDate(splits, dividend.getExDate());
      if (connector.isDividendSplitAdjusted() && lastDelivered != null
          && !dividend.getExDate().isAfter(lastDelivered)) {
        dividend.setAmountAdjusted(dividend.getAmountAdjusted() / notReflected);
        dividend.setAmount(dividend.getAmountAdjusted() * factor);
      } else {
        dividend.setAmountAdjusted(dividend.getAmount() / factor);
      }
    }
  }

  /**
   * Queues a reload of the dividends after the splits of a security have changed, because their split-adjusted amounts
   * are calculated when they are loaded. Those of a GTNet peer are adjusted by a task of their own. After a recent
   * split they are loaded once more a few days later, since a provider of split-adjusted amounts does not convert them
   * on the day of the split.
   *
   * @param security                    the security whose splits have changed
   * @param splits                      its splits after the change
   * @param taskDataChangeJpaRepository the queue of the background tasks
   */
  public static void queueDividendReload(Security security, List<Securitysplit> splits,
      TaskDataChangeJpaRepository taskDataChangeJpaRepository) {
    LocalDateTime now = LocalDateTime.now();
    queuePeerDividends(security, now.plusMinutes(1), taskDataChangeJpaRepository);
    if (security.getIdConnectorDividend() == null) {
      return;
    }
    taskDataChangeJpaRepository.save(dividendReload(security, now.plusMinutes(1)));
    splits.stream().map(Securitysplit::getSplitDate).max(LocalDate::compareTo)
        .map(splitDate -> splitDate.plusDays(DAYS_UNTIL_DIVIDENDS_REFLECT_SPLIT))
        .filter(reflected -> reflected.isAfter(now.toLocalDate())).ifPresent(reflected -> taskDataChangeJpaRepository
            .save(dividendReload(security, reflected.atTime(now.toLocalTime()))));
  }

  /**
   * Queues the first load of the splits and dividends of a security that was created without passing through the
   * regular save of a security, which queues them itself. The dividends follow the splits, because their split-adjusted
   * amounts are calculated from the stored splits. Splits stored before this call have already queued the dividends.
   * Without a dividend connector the GTNet peers are asked for them.
   *
   * @param security                    the new security; a kind of data without a connector is left out
   * @param loadSplits                  false when the splits of the security are already complete
   * @param taskDataChangeJpaRepository the queue of the background tasks
   */
  public static void queueFirstLoad(Security security, boolean loadSplits,
      TaskDataChangeJpaRepository taskDataChangeJpaRepository) {
    LocalDateTime now = LocalDateTime.now();
    boolean splitJob = loadSplits && security.getIdConnectorSplit() != null;
    if (splitJob) {
      taskDataChangeJpaRepository.save(
          new TaskDataChange(TaskTypeExtended.SECURITY_SPLIT_UPDATE_FOR_SECURITY, TaskDataExecPriority.PRIO_NORMAL,
              now.plusMinutes(1), security.getIdSecuritycurrency(), Security.class.getSimpleName()));
    }
    if (security.getIdConnectorDividend() != null
        && (splitJob || !taskDataChangeJpaRepository.existsByIdTaskAndIdEntityAndProgressStateType(
            TaskTypeExtended.SECURITY_DIVIDEND_UPDATE_FOR_SECURITY.getValue(), security.getIdSecuritycurrency(),
            ProgressStateType.PROG_WAITING.getValue()))) {
      taskDataChangeJpaRepository.save(dividendReload(security, now.plusMinutes(5)));
    }
    if (needsPeerWithoutConnector(security)) {
      queuePeerDividends(security, now.plusMinutes(5), taskDataChangeJpaRepository);
    }
  }

  /**
   * Tells whether only a GTNet peer can supply the dividends of a security, because no dividend connector is set.
   *
   * @param security the security
   * @return true when it has no dividend connector and may be named to a peer
   */
  static boolean needsPeerWithoutConnector(Security security) {
    return security.getIdConnectorDividend() == null && security.canHaveDividendConnector()
        && SecurityActionHintService.isEligible(security);
  }

  /**
   * Queues the load of the dividends of one security from the GTNet peers unless it is waiting already. The task also
   * adjusts the dividends of a peer to the present splits, and finds out itself whether there is anything to do.
   *
   * @param security                    the security
   * @param earliestStart               when the task may start
   * @param taskDataChangeJpaRepository the queue of the background tasks
   */
  static void queuePeerDividends(Security security, LocalDateTime earliestStart,
      TaskDataChangeJpaRepository taskDataChangeJpaRepository) {
    if (!taskDataChangeJpaRepository.existsByIdTaskAndIdEntityAndProgressStateType(
        TaskTypeExtended.SECURITY_DIVIDEND_PEER_LOAD.getValue(), security.getIdSecuritycurrency(),
        ProgressStateType.PROG_WAITING.getValue())) {
      taskDataChangeJpaRepository
          .save(new TaskDataChange(TaskTypeExtended.SECURITY_DIVIDEND_PEER_LOAD, TaskDataExecPriority.PRIO_NORMAL,
              earliestStart, security.getIdSecuritycurrency(), Security.class.getSimpleName()));
    }
  }

  private static TaskDataChange dividendReload(Security security, LocalDateTime earliestStart) {
    return new TaskDataChange(TaskTypeExtended.SECURITY_DIVIDEND_UPDATE_FOR_SECURITY, TaskDataExecPriority.PRIO_NORMAL,
        earliestStart, security.getIdSecuritycurrency(), Security.class.getSimpleName());
  }

}
