package grafioschtrader.sector;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.config.FeatureConfig;
import grafioschtrader.gtnet.GTNetFundExchangeService;
import grafioschtrader.repository.BankruptSecurityJpaRepository;
import grafioschtrader.repository.BondIssuerJpaRepository;
import grafioschtrader.repository.SecuritySectorConfigJpaRepository;
import grafioschtrader.sector.SectorConfigService.Request;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.CompanyKeyOrigin;

/**
 * Coordinates a sector load without keeping a transaction open during provider requests. The two recomputation passes
 * complete changes from an interrupted run and then apply the classifications obtained in this run.
 */
@Service
@Transactional(propagation = Propagation.NEVER)
public class SectorLoadService {
  private final FeatureConfig features;
  private final GlobalparametersService parameters;
  private final SecuritySectorConfigJpaRepository configs;
  private final SectorConfigService configuration;
  private final SectorProfileService profiles;
  private final EquityClassificationService classification;
  private final EquityIssueService issues;
  private final BondIssuerJpaRepository bondIssuers;
  private final ProductLinkNoticeSender productLinkNotices;
  private final GTNetFundExchangeService peerFunds;
  private final BankruptSecurityJpaRepository bankruptSecurities;

  public SectorLoadService(FeatureConfig features, GlobalparametersService parameters,
      SecuritySectorConfigJpaRepository configs, SectorConfigService configuration, SectorProfileService profiles,
      EquityClassificationService classification, EquityIssueService issues, BondIssuerJpaRepository bondIssuers,
      ProductLinkNoticeSender productLinkNotices, GTNetFundExchangeService peerFunds,
      BankruptSecurityJpaRepository bankruptSecurities) {
    this.bankruptSecurities = bankruptSecurities;
    this.peerFunds = peerFunds;
    this.productLinkNotices = productLinkNotices;
    this.bondIssuers = bondIssuers;
    this.features = features;
    this.parameters = parameters;
    this.configs = configs;
    this.configuration = configuration;
    this.profiles = profiles;
    this.classification = classification;
    this.issues = issues;
  }

  /**
   * @param idSecuritycurrency instrument of a task that would overlap another load, null for the weekly task
   */
  public void defer(Integer idSecuritycurrency) {
    if (features.isSector() && idSecuritycurrency != null) {
      configuration.defer(idSecuritycurrency);
    }
  }

  /**
   * Loads what is due. Besides an expired interval, everything obtained after the load date of
   * {@code gt.sector.load.date} is due, so an administrator repeats the loads since a day by resetting that date and
   * starting the task again, as with the dividend and split calendars. A completed load of all securities sets the date
   * to the day it finished. That day is taken at the end, so data obtained after midnight in a long run is not due
   * again.
   *
   * @param idSecuritycurrency selected instrument, or null for all active securities in use
   * @return provider results for the task monitor
   * @throws InterruptedException when the worker cancels the run
   */
  public SectorLoadRun load(Integer idSecuritycurrency) throws InterruptedException {
    if (!features.isSector()) {
      return new SectorLoadRun();
    }
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    var run = new SectorLoadRun(parameters.getSectorRefreshFundHoldingsDays(),
        parameters.getSectorRefreshFundOtherDays(), today, parameters.getSectorLoadDate());
    int equityDays = parameters.getSectorRefreshEquityDays();
    profiles.recomputePending();
    List<Request> requests = requests(idSecuritycurrency, today);
    // One message covers all due funds. The compositions follow only where the local sources supply nothing usable.
    run.setPeerFunds(peerFunds.offers(
        requests.stream().filter(request -> SectorProfileService.asksPeers(request, run)).map(Request::id).toList()));
    try {
      for (Request request : requests) {
        profiles.refresh(request, run);
      }
    } finally {
      // The notice stamps are already stored, so a cancelled run still sends what it decided.
      productLinkNotices.send(run.productLinkNotices());
    }
    classification.classifyDue(today, equityDays, run, idSecuritycurrency);
    profiles.recomputePending();
    issues.deleteUnreferenced();
    bondIssuers.deleteUnreferenced(CompanyKeyOrigin.CUSIP_ISSUER.getValue());
    if (idSecuritycurrency == null) {
      parameters.setSectorLoadDate(LocalDate.now(ZoneOffset.UTC));
    }
    return run;
  }

  /**
   * Both scopes drain durable requests. Include unheld targets once even when several chains share them. An instrument
   * marked as no longer receiving price data takes part only when it is the selected instrument itself; a durable
   * request for it waits until the marker is removed.
   */
  private List<Request> requests(Integer id, LocalDate today) {
    var queue = new ArrayDeque<>(id == null ? configs.findScopeIds(today) : List.of(id));
    queue.addAll(configs.findRequestedIds());
    // Marked instruments count as already seen, except the selected one.
    Set<Integer> seen = new HashSet<>(bankruptSecurities.findMarkedIds());
    if (id != null) {
      seen.remove(id);
    }
    List<Request> requests = new ArrayList<>();
    while (!queue.isEmpty()) {
      Integer candidate = queue.removeFirst();
      if (seen.add(candidate)) {
        Request request = configuration.prepare(candidate);
        if (request != null) {
          requests.add(request);
          Integer target = request.config().getIdProxySecuritycurrency();
          if (target != null) {
            queue.addLast(target);
          }
        }
      }
    }
    requests.sort(Comparator.comparing(SectorProfileService::phase));
    return requests;
  }
}
