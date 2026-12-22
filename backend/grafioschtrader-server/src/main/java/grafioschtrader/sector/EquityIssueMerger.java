package grafioschtrader.sector;

import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.EquityIssueObservation;
import grafioschtrader.entities.EquityIssueObservation.EquityIssueObservationKey;
import grafioschtrader.entities.FundHolding;
import grafioschtrader.entities.FundHolding.FundHoldingKey;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueListingJpaRepository;
import grafioschtrader.repository.EquityIssueObservationJpaRepository;
import grafioschtrader.repository.FundHoldingJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.types.CompanyKeyOrigin;
import grafioschtrader.types.SectorSource;

/** Consolidates a listing-only issue into the issue with the ISIN, under the resolver's transaction and locks. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
class EquityIssueMerger {

  private final EquityIssueJpaRepository issues;
  private final EquityIssueListingJpaRepository listings;
  private final EquityIssueObservationJpaRepository observations;
  private final FundHoldingJpaRepository holdings;
  private final SecuritySectorProfileJpaRepository profiles;
  private final EquityObservationService classification;

  EquityIssueMerger(EquityIssueJpaRepository issues, EquityIssueListingJpaRepository listings,
      EquityIssueObservationJpaRepository observations, FundHoldingJpaRepository holdings,
      SecuritySectorProfileJpaRepository profiles, EquityObservationService classification) {
    this.issues = issues;
    this.listings = listings;
    this.observations = observations;
    this.holdings = holdings;
    this.profiles = profiles;
    this.classification = classification;
  }

  /** Returns false without moving a single child when the two manual decisions cannot be reconciled. */
  boolean merge(EquityIssue from, EquityIssue into) {
    if (conflictingDecisions(from, into)) {
      from.setMergeBlocked(true);
      into.setMergeBlocked(true);
      return false;
    }
    Integer oldId = from.getIdEquityIssue();
    Integer newId = into.getIdEquityIssue();
    retainDecisions(from, into);
    CompanyKeys.propose(into);
    classification.markDependentProfiles(oldId);
    classification.markDependentProfiles(newId);
    for (var profile : profiles.findByIssueOrHolding(oldId)) {
      if (oldId.equals(profile.getIdEquityIssue())) {
        profile.setIdEquityIssue(newId);
      }
    }
    listings.findByIdEquityIssue(oldId).forEach(listing -> listing.setIdEquityIssue(newId));
    moveHoldings(oldId, newId);
    moveObservations(oldId, newId);
    Integer security = from.getIdSecuritycurrency();
    // Flush all reassignments before the delete cascades, then free the unique navigation link before reusing it.
    issues.flush();
    issues.delete(from);
    issues.flush();
    if (into.getIdSecuritycurrency() == null) {
      into.setIdSecuritycurrency(security);
    }
    into.setMergeBlocked(false);
    classification.select(into);
    return true;
  }

  private static boolean conflictingDecisions(EquityIssue from, EquityIssue into) {
    boolean sectors = from.getSectorSource() == SectorSource.MANUAL && into.getSectorSource() == SectorSource.MANUAL
        && from.getSector() != into.getSector();
    boolean companies = manualCompany(from) && manualCompany(into)
        && !Objects.equals(from.getCompanyKey(), into.getCompanyKey());
    return sectors || companies;
  }

  private static boolean manualCompany(EquityIssue issue) {
    return issue.getCompanyKeyOrigin() == CompanyKeyOrigin.MANUAL
        || issue.getCompanyKeyOrigin() == CompanyKeyOrigin.MANUAL_SPLIT;
  }

  private static void retainDecisions(EquityIssue from, EquityIssue into) {
    if (from.getSectorSource() == SectorSource.MANUAL) {
      into.setSector(from.getSector());
      into.setSectorSource(SectorSource.MANUAL);
      into.setSectorAsOf(from.getSectorAsOf());
    }
    if (manualCompany(from)) {
      into.setCompanyKey(from.getCompanyKey());
      into.setCompanyKeyOrigin(from.getCompanyKeyOrigin());
    }
    if (manualCompany(from) || from.getSectorSource() == SectorSource.MANUAL) {
      into.setManualReason(from.getManualReason());
      into.setManualIdUser(from.getManualIdUser());
    }
    if (into.getName() == null) {
      into.setName(from.getName(), from.getNameSource());
    }
    if (into.getCountryCode() == null) {
      into.setCountryCode(from.getCountryCode());
      into.setCountrySource(from.getCountrySource());
      into.setCountryKind(from.getCountryKind());
    }
    if (from.getClassifyDue() != null
        && (into.getClassifyDue() == null || from.getClassifyDue().isBefore(into.getClassifyDue()))) {
      into.setClassifyDue(from.getClassifyDue());
    }
  }

  private void moveHoldings(Integer oldId, Integer newId) {
    for (FundHolding source : holdings.findByIdEquityIssue(oldId)) {
      Integer fund = source.getIdSecuritycurrency();
      FundHolding target = holdings.findById(new FundHoldingKey(fund, newId)).orElseGet(FundHolding::new);
      target.setIdSecuritycurrency(fund);
      target.setIdEquityIssue(newId);
      target.setWeight(target.getWeight() + source.getWeight());
      target.setGrossWeight(target.getGrossWeight() + source.getGrossWeight());
      if (target.getFileName() == null) {
        target.setFileName(source.getFileName());
      }
      if (target.getFileSector() == null) {
        target.setFileSector(source.getFileSector());
      }
      holdings.save(target);
      holdings.delete(source);
    }
  }

  /** An observation belongs to a source and dataset. Keep the later answer as a whole when both issues have one. */
  private void moveObservations(Integer oldId, Integer newId) {
    for (EquityIssueObservation source : observations.findByIdEquityIssue(oldId)) {
      var key = new EquityIssueObservationKey(newId, source.getSource().getValue(), source.getDataset());
      var target = observations.findById(key).orElseGet(EquityIssueObservation::new);
      if (replaces(source, target)) {
        target.setIdEquityIssue(newId);
        target.setSource(source.getSource());
        target.setDataset(source.getDataset());
        target.setAttemptTime(source.getAttemptTime());
        target.setAnswerTime(source.getAnswerTime());
        target.setAsOfDate(source.getAsOfDate());
        target.setOutcome(source.getOutcome());
        target.setRawKey(source.getRawKey());
        target.setSector(source.getSector());
        target.setCountryCode(source.getCountryCode());
        target.setCountryKind(source.getCountryKind());
        target.setCountryKey(source.getCountryKey());
        target.setHttpStatus(source.getHttpStatus());
        target.setOriginSource(source.getOriginSource());
        target.setIdGNet(source.getIdGNet());
        observations.save(target);
      }
      observations.delete(source);
    }
  }

  /** An answer beats a row that never had one, however late its last failed attempt was. */
  private static boolean replaces(EquityIssueObservation source, EquityIssueObservation target) {
    if (target.getAttemptTime() == null) {
      return true;
    }
    if (source.getAnswerTime() == null && target.getAnswerTime() == null) {
      return source.getAttemptTime().isAfter(target.getAttemptTime());
    }
    return source.getAnswerTime() != null
        && (target.getAnswerTime() == null || source.getAnswerTime().isAfter(target.getAnswerTime()));
  }
}
