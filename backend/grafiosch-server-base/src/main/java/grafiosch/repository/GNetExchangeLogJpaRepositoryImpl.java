package grafiosch.repository;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.time.temporal.TemporalAdjusters;
import java.time.temporal.WeekFields;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfigEntity;
import grafiosch.entities.GNetEntity;
import grafiosch.entities.GNetExchangeLog;
import grafiosch.gnet.GNetExchangeLogPeriodType;
import grafiosch.gnet.IExchangeKindType;
import grafiosch.gnet.SupplierConsumerLogTypes;
import grafiosch.gnet.model.GNetExchangeLogNodeDTO;
import grafiosch.gnet.model.GNetExchangeLogTreeDTO;
import grafiosch.rest.helper.RestHelper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Implementation of custom GTNet exchange log repository methods.
 */
public class GNetExchangeLogJpaRepositoryImpl implements GNetExchangeLogJpaRepositoryCustom {

  @PersistenceContext
  private EntityManager entityManager;

  @Autowired
  private GNetExchangeLogJpaRepository gnetExchangeLogJpaRepository;

  @Autowired
  private GNetJpaRepository gnetJpaRepository;

  @Autowired
  private GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  private MessageSource messageSource;

  @Override
  @Transactional
  public void logExchange(GNet gnet, IExchangeKindType entityKind, boolean asSupplier, int entitiesSent,
      int entitiesUpdated, int entitiesInResponse) {
    // Check if global logging is enabled
    if (!globalparametersJpaRepository.isGNetLogEnabled()) {
      return;
    }

    // Check if logging is enabled for this entity type and role
    Optional<GNetEntity> entityOpt = gnet.getEntityByKind(entityKind.getValue());
    if (entityOpt.isEmpty()) {
      return;
    }
    GNetConfigEntity config = entityOpt.get().getGnetConfigEntity();
    if (config == null) {
      return;
    }
    SupplierConsumerLogTypes logLevel = asSupplier ? config.getSupplierLog() : config.getConsumerLog();
    if (logLevel == null || !logLevel.isLoggingEnabled()) {
      return;
    }

    GNetExchangeLog log = new GNetExchangeLog(gnet.getIdGNet(), entityKind, asSupplier, entitiesSent, entitiesUpdated,
        entitiesInResponse);
    entityManager.persist(log);
  }

  @Override
  @Transactional
  public int aggregateLogs(GNetExchangeLogPeriodType fromPeriod, GNetExchangeLogPeriodType toPeriod,
      LocalDate beforeDate) {
    List<GNetExchangeLog> sourceLogs = gnetExchangeLogJpaRepository
        .findByPeriodTypeAndPeriodStartBefore(fromPeriod.getValue(), beforeDate);

    if (sourceLogs.isEmpty()) {
      return 0;
    }

    // Group by (idGNet, entityKind, logAsSupplier, targetPeriodStart)
    Map<String, List<GNetExchangeLog>> grouped = sourceLogs.stream().collect(Collectors.groupingBy(log -> {
      LocalDate targetPeriodStart = calculatePeriodStart(log.getPeriodStart(), toPeriod);
      return log.getIdGNet() + "-" + log.getEntityKindValue() + "-" + log.isLogAsSupplier() + "-" + targetPeriodStart;
    }));

    List<Integer> idsToDelete = new ArrayList<>();

    for (Map.Entry<String, List<GNetExchangeLog>> entry : grouped.entrySet()) {
      List<GNetExchangeLog> logs = entry.getValue();
      GNetExchangeLog first = logs.get(0);

      // Create aggregated log entry
      GNetExchangeLog aggregated = new GNetExchangeLog();
      aggregated.setIdGNet(first.getIdGNet());
      aggregated.setEntityKindValue(first.getEntityKindValue());
      aggregated.setLogAsSupplier(first.isLogAsSupplier());
      aggregated.setPeriodType(toPeriod);
      aggregated.setPeriodStart(calculatePeriodStart(first.getPeriodStart(), toPeriod));
      aggregated.setTimestamp(first.getTimestamp());

      // Sum all statistics
      for (GNetExchangeLog log : logs) {
        aggregated.aggregate(log);
        idsToDelete.add(log.getIdGNetExchangeLog());
      }

      entityManager.persist(aggregated);
    }

    // Delete source logs
    if (!idsToDelete.isEmpty()) {
      gnetExchangeLogJpaRepository.deleteByIds(idsToDelete);
    }

    return sourceLogs.size();
  }

  @Override
  public GNetExchangeLogTreeDTO getExchangeLogTree(Integer idGNet, IExchangeKindType entityKind) {
    GNet gnet = gnetJpaRepository.findById(idGNet).orElse(null);
    if (gnet == null) {
      return null;
    }

    GNetExchangeLogTreeDTO tree = new GNetExchangeLogTreeDTO(idGNet, gnet.getDomainRemoteName());

    // Get logs for this GTNet filtered by entityKind
    List<GNetExchangeLog> allLogs = gnetExchangeLogJpaRepository.findByIdGNetAndEntityKindOrderByTimestampDesc(idGNet,
        entityKind.getValue());

    Locale locale = RestHelper.getUserLocale();

    // Build supplier tree
    List<GNetExchangeLog> supplierLogs = allLogs.stream().filter(GNetExchangeLog::isLogAsSupplier)
        .collect(Collectors.toList());
    buildTree(tree.supplierTotal, supplierLogs, locale);

    // Build consumer tree
    List<GNetExchangeLog> consumerLogs = allLogs.stream().filter(log -> !log.isLogAsSupplier())
        .collect(Collectors.toList());
    buildTree(tree.consumerTotal, consumerLogs, locale);

    return tree;
  }

  @Override
  public List<GNetExchangeLogTreeDTO> getAllExchangeLogTrees(IExchangeKindType entityKind) {
    List<GNetExchangeLogTreeDTO> result = new ArrayList<>();
    Integer myEntryId = globalparametersJpaRepository.getGNetMyEntryID();

    // Get all GTNet peers that have the specified entity kind enabled for exchange
    List<GNet> gnets = gnetJpaRepository.findAll();
    for (GNet gnet : gnets) {
      // Skip own peer - no exchange logs with self
      if (myEntryId != null && myEntryId.equals(gnet.getIdGNet())) {
        continue;
      }
      // Check if this GTNet has communication enabled for this entity kind
      Optional<GNetEntity> entityOpt = gnet.getEntityByKind(entityKind.getValue());
      if (entityOpt.isEmpty()) {
        continue;
      }
      GNetEntity entity = entityOpt.get();
      // Check if exchange is enabled (not ES_NO_EXCHANGE) via the config entity
      GNetConfigEntity config = entity.getGnetConfigEntity();
      if (config == null) {
        continue;
      }
      // Only show peers with logging enabled for at least one role
      SupplierConsumerLogTypes supplierLog = config.getSupplierLog();
      SupplierConsumerLogTypes consumerLog = config.getConsumerLog();
      if ((supplierLog == null || !supplierLog.isLoggingEnabled())
          && (consumerLog == null || !consumerLog.isLoggingEnabled())) {
        continue;
      }

      GNetExchangeLogTreeDTO tree = getExchangeLogTree(gnet.getIdGNet(), entityKind);
      if (tree != null) {
        result.add(tree);
      }
    }

    return result;
  }

  /**
   * Builds a hierarchical tree from log entries. Groups by period type, with shortest periods (most recent) at top.
   */
  private void buildTree(GNetExchangeLogNodeDTO root, List<GNetExchangeLog> logs, Locale locale) {
    if (logs.isEmpty()) {
      return;
    }

    // Group logs by period type
    Map<GNetExchangeLogPeriodType, List<GNetExchangeLog>> byPeriodType = logs.stream()
        .collect(Collectors.groupingBy(GNetExchangeLog::getPeriodType));

    // Process from shortest to longest period
    for (GNetExchangeLogPeriodType periodType : GNetExchangeLogPeriodType.values()) {
      List<GNetExchangeLog> periodLogs = byPeriodType.get(periodType);
      if (periodLogs == null || periodLogs.isEmpty()) {
        continue;
      }

      // Group by period start within each period type
      Map<LocalDate, List<GNetExchangeLog>> byPeriodStart = periodLogs.stream()
          .collect(Collectors.groupingBy(GNetExchangeLog::getPeriodStart));

      for (Map.Entry<LocalDate, List<GNetExchangeLog>> entry : byPeriodStart.entrySet()) {
        LocalDate periodStart = entry.getKey();
        List<GNetExchangeLog> periodStartLogs = entry.getValue();

        GNetExchangeLogNodeDTO node = new GNetExchangeLogNodeDTO(formatPeriodLabel(periodStart, periodType, locale),
            periodType, periodStart);

        // Sum statistics for this period
        for (GNetExchangeLog log : periodStartLogs) {
          node.entitiesSent += log.getEntitiesSent();
          node.entitiesUpdated += log.getEntitiesUpdated();
          node.entitiesInResponse += log.getEntitiesInResponse();
          node.requestCount += log.getRequestCount();
        }

        root.children.add(node);
        root.addStats(node);
      }
    }

    // Sort children: most recent first, then by period type (shortest first)
    root.children.sort((a, b) -> {
      if (a.periodStart != null && b.periodStart != null) {
        int dateCompare = b.periodStart.compareTo(a.periodStart);
        if (dateCompare != 0)
          return dateCompare;
      }
      if (a.periodType != null && b.periodType != null) {
        return a.periodType.getValue() - b.periodType.getValue();
      }
      return 0;
    });
  }

  /**
   * Calculates the period start date for aggregation.
   */
  private LocalDate calculatePeriodStart(LocalDate date, GNetExchangeLogPeriodType periodType) {
    return switch (periodType) {
    case INDIVIDUAL, DAILY -> date;
    case WEEKLY -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    case MONTHLY -> date.withDayOfMonth(1);
    case YEARLY -> date.withDayOfYear(1);
    };
  }

  /**
   * Formats a period label for display.
   */
  private String formatPeriodLabel(LocalDate date, GNetExchangeLogPeriodType periodType, Locale locale) {
    if (date == null) {
      return messageSource.getMessage("g.gtnet.log.period.total", null, locale);
    }
    return switch (periodType) {
    case INDIVIDUAL, DAILY -> date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale));
    case WEEKLY -> messageSource.getMessage("g.gtnet.log.period.week",
        new Object[] { date.get(WeekFields.of(locale).weekOfYear()), String.valueOf(date.getYear()) }, locale);
    case MONTHLY -> date.format(DateTimeFormatter.ofPattern("MMMM yyyy", locale));
    case YEARLY -> String.valueOf(date.getYear());
    };
  }
}
