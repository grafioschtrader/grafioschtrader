package grafioschtrader.sector;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.dto.sector.SectorAdminDto.CompanyIssueDto;
import grafioschtrader.entities.BondIssuer;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.repository.BondIssuerJpaRepository;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.types.CompanyKeyOrigin;
import grafioschtrader.types.SectorSource;

/**
 * Lets an administrator group shares and issuers into companies, split a proposed group, withdraw decisions and retry a
 * merge that conflicting manual decisions blocked. Company keys change no sector weight, so only a merge requires a
 * recalculation of the funds, listings and proxies that hold the issue.
 */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class CompanyKeyService {
  private static final int MAX_ISSUES = 50;
  private static final int MIN_QUERY = 2;

  private final SectorAccessService access;
  private final EquityIssueJpaRepository issues;
  private final BondIssuerJpaRepository issuers;
  private final EquityIssueService resolver;
  private final SectorManualService manual;

  public CompanyKeyService(SectorAccessService access, EquityIssueJpaRepository issues, EquityIssueService resolver,
      SectorManualService manual, BondIssuerJpaRepository issuers) {
    this.issuers = issuers;
    this.access = access;
    this.issues = issues;
    this.resolver = resolver;
    this.manual = manual;
  }

  /**
   * Sets, splits or withdraws the company grouping of an issue. Withdrawing restores the automatic proposal, the CUSIP
   * issuer number of a US or Canadian ISIN.
   *
   * @param idEquityIssue issue to group
   * @param companyKey    key shared with the other share classes, or blank
   * @param split         keep the issue apart from every group; requires a blank key
   * @param reason        reason, required when a key is set or the issue is split
   */
  public void saveCompanyKey(Integer idEquityIssue, String companyKey, boolean split, String reason) {
    User user = admin();
    String key = checkedKey(companyKey, split);
    EquityIssue issue = issues.findForUpdate(idEquityIssue).orElseThrow();
    if (key != null || split) {
      issue.setCompanyKey(key);
      issue.setCompanyKeyOrigin(split ? CompanyKeyOrigin.MANUAL_SPLIT : CompanyKeyOrigin.MANUAL);
      issue.setManualReason(SectorManualService.requireReason(reason));
      issue.setManualIdUser(user.getIdUser());
    } else {
      issue.setCompanyKey(null);
      issue.setCompanyKeyOrigin(null);
      CompanyKeys.propose(issue);
      if (issue.getSectorSource() != SectorSource.MANUAL) {
        issue.setManualReason(null);
        issue.setManualIdUser(null);
      }
    }
    issue.setUpdatedTime(LocalDateTime.now(ZoneOffset.UTC));
  }

  /**
   * Sets or splits a bond issuer's company. Withdrawing either decision restores the CUSIP proposal where available.
   *
   * @param idBondIssuer issuer in the shared directory
   * @param companyKey   manual key or blank
   * @param split        keep this issuer separate from a proposed group
   * @param reason       required for a manual key or split
   */
  public void saveBondCompanyKey(Integer idBondIssuer, String companyKey, boolean split, String reason) {
    admin();
    String key = checkedKey(companyKey, split);
    var issuer = issuers.findForUpdate(idBondIssuer).orElseThrow();
    if (key != null || split) {
      issuer.setCompanyKey(key);
      issuer.setCompanyKeyOrigin(split ? CompanyKeyOrigin.MANUAL_SPLIT : CompanyKeyOrigin.MANUAL);
      issuer.setManualReason(SectorManualService.requireReason(reason));
    } else {
      issuer.setCompanyKey(CompanyKeys.bondCompanyKey(issuer.getIssuerKey()));
      issuer.setCompanyKeyOrigin(issuer.getCompanyKey() == null ? null : CompanyKeyOrigin.CUSIP_ISSUER);
      issuer.setManualReason(null);
    }
  }

  private static String checkedKey(String companyKey, boolean split) {
    String key = CompanyKeys.normalize(companyKey);
    if (companyKey != null && !companyKey.isBlank() && (key == null || split)) {
      throw new DataViolationException("company.key", "gt.sector.company.key", new Object[] { CompanyKeys.MAX_LENGTH });
    }
    return key;
  }

  /**
   * Retries a blocked merge after the administrator withdrew a conflicting manual sector or company key. For an issue
   * with ISIN every blocked listing-only issue that resolves to it is retried. A merge that is no longer possible
   * because the index links the issues no more releases the block. The funds, listings and proxies marked by a merge
   * are recalculated in the same transaction.
   *
   * @param idEquityIssue one of the two issues of the blocked merge
   */
  public void retryMerge(Integer idEquityIssue) {
    admin();
    boolean index = resolver.loadIndex();
    EquityIssue issue = issues.findForUpdate(idEquityIssue).orElseThrow();
    List<EquityIssue> listingOnly = issue.getIsin() == null ? List.of(issue) : partnersOf(idEquityIssue);
    for (EquityIssue candidate : listingOnly) {
      Integer partner = resolver.mergePartner(candidate);
      EquityIssue result = resolver.resolveAfterRefresh(candidate.getIdEquityIssue());
      if (result == null) {
        continue;
      }
      if (index && partner == null) {
        result.setMergeBlocked(false);
      }
      manual.recomputeDependents(result.getIdEquityIssue());
    }
    if (index && issue.getIsin() != null && partnersOf(idEquityIssue).isEmpty()) {
      issue.setMergeBlocked(false);
    }
  }

  /**
   * Searches by ISIN, issuer or company key prefix or by name. A hit in either directory expands the entire company.
   *
   * @param query search text of at least two characters
   * @return up to 50 hits per directory plus their company groups
   */
  @Transactional(readOnly = true)
  public List<CompanyIssueDto> searchIssues(String query) {
    admin();
    String text = query == null ? "" : query.strip().toUpperCase(Locale.ROOT);
    if (text.length() < MIN_QUERY) {
      return List.of();
    }
    var page = PageRequest.of(0, MAX_ISSUES);
    var shares = issues.searchCompanyIssues(text + "%", "%" + text + "%", page);
    var bonds = issuers.search(text + "%", "%" + text + "%", page);
    Map<String, CompanyIssueDto> result = new LinkedHashMap<>();
    addGroup(result, shares, bonds);
    List<String> keys = result.values().stream().map(CompanyIssueDto::companyKey).filter(Objects::nonNull).distinct()
        .toList();
    if (!keys.isEmpty()) {
      addGroup(result, issues.findByCompanyKeyIn(keys), issuers.findByCompanyKeyIn(keys));
    }
    Comparator<String> order = Comparator.nullsLast(Comparator.naturalOrder());
    return result.values().stream()
        .sorted(Comparator.comparing(CompanyIssueDto::companyKey, order).thenComparing(CompanyIssueDto::isin, order)
            .thenComparing(CompanyIssueDto::issuerKey, order).thenComparing(CompanyIssueDto::getRowId))
        .toList();
  }

  private static void addGroup(Map<String, CompanyIssueDto> result, List<EquityIssue> shares, List<BondIssuer> bonds) {
    Stream.concat(shares.stream().map(CompanyKeyService::dto), bonds.stream().map(CompanyKeyService::dto))
        .forEach(row -> result.put(row.getRowId(), row));
  }

  private List<EquityIssue> partnersOf(Integer idEquityIssue) {
    return issues.findByMergeBlockedTrueAndIsinIsNull().stream()
        .filter(candidate -> idEquityIssue.equals(resolver.mergePartner(candidate))).toList();
  }

  private User admin() {
    User user = access.editor();
    if (!UserAccessHelper.isAdmin(user)) {
      throw new AccessDeniedException("Only an administrator groups issues and issuers into companies");
    }
    return user;
  }

  private static CompanyIssueDto dto(EquityIssue issue) {
    return new CompanyIssueDto(issue.getIdEquityIssue(), null, null, issue.getIsin(), issue.getName(),
        issue.getCompanyKey(), issue.getCompanyKeyOrigin(), issue.getSector(), issue.getCountryCode(),
        issue.getManualReason(), issue.isMergeBlocked());
  }

  private static CompanyIssueDto dto(BondIssuer issuer) {
    return new CompanyIssueDto(null, issuer.getIdBondIssuer(), issuer.getIssuerKey(), null, issuer.getName(),
        issuer.getCompanyKey(), issuer.getCompanyKeyOrigin(), issuer.getSector(), issuer.getCountryCode(),
        issuer.getManualReason(), false);
  }
}
