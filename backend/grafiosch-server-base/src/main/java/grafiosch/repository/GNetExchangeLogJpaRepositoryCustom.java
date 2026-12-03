package grafiosch.repository;

import java.time.LocalDate;
import java.util.List;

import grafiosch.entities.GNet;
import grafiosch.gnet.GNetExchangeLogPeriodType;
import grafiosch.gnet.IExchangeKindType;
import grafiosch.gnet.model.GNetExchangeLogTreeDTO;

/**
 * Custom repository methods for GTNet exchange log operations.
 */
public interface GNetExchangeLogJpaRepositoryCustom {

  /**
   * Logs an exchange operation. Creates an INDIVIDUAL period log entry.
   *
   * @param gnet               the remote GTNet domain
   * @param entityKind         the type of data exchanged
   * @param asSupplier         true if logging as supplier, false if as consumer
   * @param entitiesSent       number of entities sent or received
   * @param entitiesUpdated    number of entities successfully updated
   * @param entitiesInResponse number of entities in the response
   */
  void logExchange(GNet gnet, IExchangeKindType entityKind, boolean asSupplier, int entitiesSent, int entitiesUpdated,
      int entitiesInResponse);

  /**
   * Aggregates log entries from one period type to the next. Groups entries by (idGNet, entityKind, logAsSupplier) and
   * sums statistics.
   *
   * @param fromPeriod the source period type to aggregate from
   * @param toPeriod   the target period type to aggregate to
   * @param beforeDate only aggregate entries with periodStart before this date
   * @return number of source entries that were aggregated
   */
  int aggregateLogs(GNetExchangeLogPeriodType fromPeriod, GNetExchangeLogPeriodType toPeriod, LocalDate beforeDate);

  /**
   * Gets the exchange log tree structure for a specific GTNet and entity kind. Returns hierarchical data with supplier
   * and consumer totals.
   *
   * @param idGNet     the GTNet identifier
   * @param entityKind the entity kind to filter by
   * @return tree structure DTO for frontend display
   */
  GNetExchangeLogTreeDTO getExchangeLogTree(Integer idGNet, IExchangeKindType entityKind);

  /**
   * Gets all log entries for all GTNet peers that support communication for the specified entity kind. Only returns
   * GTNet peers where the corresponding GNetEntity has exchange enabled.
   *
   * @param entityKind the entity kind to filter by
   * @return list of tree DTOs, one per GTNet with communication enabled for this entity kind
   */
  List<GNetExchangeLogTreeDTO> getAllExchangeLogTrees(IExchangeKindType entityKind);
}
