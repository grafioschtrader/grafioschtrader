package grafioschtrader.repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.EquityIssue;
import jakarta.persistence.LockModeType;

/** Shared identity and canonical sector of an equity, independent of a tradable security. */
public interface EquityIssueJpaRepository extends JpaRepository<EquityIssue, Integer> {

  Optional<EquityIssue> findByIsin(String isin);

  Optional<EquityIssue> findByIdSecuritycurrency(Integer idSecuritycurrency);

  /** Issues of the ISINs of directly held equities; every GT security of an ISIN belongs to its issue. */
  List<EquityIssue> findByIsinIn(Collection<String> isins);

  /** Every share class of the given companies. */
  List<EquityIssue> findByCompanyKeyIn(Collection<String> companyKeys);

  /** Listing-only issues whose merge with an ISIN issue is blocked by conflicting manual decisions. */
  List<EquityIssue> findByMergeBlockedTrueAndIsinIsNull();

  /**
   * Issues for the company key administration whose ISIN or company key starts with the search text or whose name
   * contains it.
   *
   * @param prefix   upper-case search text followed by %
   * @param contains upper-case search text enclosed in %
   * @param page     maximum number of issues
   * @return the issues ordered by company key and ISIN
   */
  @Query("SELECT i FROM EquityIssue i WHERE i.isin LIKE ?1 OR i.companyKey LIKE ?1 OR UPPER(i.name) LIKE ?2 "
      + "ORDER BY i.companyKey, i.isin, i.idEquityIssue")
  List<EquityIssue> searchCompanyIssues(String prefix, String contains, Pageable page);

  /**
   * Issues for the conflict list: sources disagree, a merge is blocked or a listing is blocked.
   *
   * @param conflict value of SectorCheck.CONFLICT
   * @return the issues ordered by name
   */
  @Query("SELECT i FROM EquityIssue i WHERE i.sectorCheck = ?1 OR i.mergeBlocked = true OR EXISTS "
      + "(SELECT l FROM EquityIssueListing l WHERE l.idEquityIssue = i.idEquityIssue AND l.blocked = true) "
      + "ORDER BY i.name, i.idEquityIssue")
  List<EquityIssue> findConflicts(byte conflict);

  /** Locks the ISIN owner during resolution of a new listing. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT i FROM EquityIssue i WHERE i.isin = ?1")
  Optional<EquityIssue> findByIsinForUpdate(String isin);

  /** Serialises classification writes with merges and manual edits of the same issue. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT i FROM EquityIssue i WHERE i.idEquityIssue = ?1")
  Optional<EquityIssue> findForUpdate(Integer idEquityIssue);

  /** One global listing for navigation. Multiple currencies may share the ISIN. */
  @Query("SELECT MIN(s.idSecuritycurrency) FROM Security s WHERE s.isin = ?1 AND s.idTenantPrivate IS NULL")
  Integer findGlobalSecurity(String isin);

  /**
   * Named query EquityIssue.findDueForClassification. Issues without a sector come first, then the largest absolute
   * holding, oldest due date and smallest id. Column two marks public use for network eligibility. An issue is left out
   * when it is used only by instruments of {@code bankrupt_security}, that is when no fund holds it and none of its
   * other securities is unmarked.
   *
   * @param today        inclusive due date
   * @param manualSource source excluded from the automatic load
   * @param reloadAfter  due dates after this day belong to classifications obtained after the reset load date and are
   *                     due again; null when nothing is reset
   * @param idSelected   instrument whose issue is included in spite of its marker; null for none
   * @return issue id and public use flag as numbers
   */
  @Query(nativeQuery = true)
  List<Object[]> findDueForClassification(LocalDate today, byte manualSource, LocalDate reloadAfter,
      Integer idSelected);

  /**
   * Named query EquityIssue.findPublicUse. An issue is in public use if a public fund holds it, if it belongs to the
   * profile of a public security, or if its own security is public and occurs in a watchlist or a transaction. Only
   * such an issue may be named to a provider or a GTNet peer.
   *
   * @param issueIds issues to check, not empty; use {@link #publicUse(Collection)} for a list that may be empty
   * @return those of the given issues that are in public use now
   */
  @Query(nativeQuery = true)
  Set<Integer> findPublicUse(Collection<Integer> issueIds);

  /** @return those of the given issues that are in public use now, see {@link #findPublicUse(Collection)} */
  default Set<Integer> publicUse(Collection<Integer> issueIds) {
    return issueIds.isEmpty() ? Set.of() : findPublicUse(issueIds);
  }

  /** Named query EquityIssue.findPublicMarkets. Includes public fund listings without a GT security. */
  @Query(nativeQuery = true)
  Set<String> findPublicMarkets();

  /** Named query EquityIssue.deleteUnreferenced. Preserve manual sectors, company keys and explicit splits. */
  @Transactional
  @Modifying(flushAutomatically = true)
  @Query(nativeQuery = true)
  int deleteUnreferenced(byte manualSource, byte automaticCompanyKey);
}
