package grafioschtrader.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import grafioschtrader.defect.TradingVenueService;
import grafioschtrader.defect.TradingVenueService.Lookup;
import grafioschtrader.dto.OtherListing;
import grafioschtrader.dto.RecordedSplit;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.SecurityActionHintJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;

/**
 * Finds the securities that still have the ISIN from before a reverse split. In most countries the split replaces the
 * ISIN, but the split alone is recorded by GT, while the ISIN change needs an administrator who knows of it. Each of
 * these securities gets a case, unless a data provider still quotes it under its ISIN.
 */
@Service
public class ReverseSplitHintService {

  /** Days after a split until the data providers know the new ISIN and quote the old one no longer. */
  static final int SETTLING_DAYS = 7;
  /** A price this many days after the split shows that the ISIN is still in use; exchanges may lag behind a little. */
  static final int LAST_PRICE_DAYS = 3;
  /** Days after a split until the case is opened although a data provider did not answer. */
  static final int WAIT_FOR_PROVIDER_DAYS = 30;

  private static final Logger log = LoggerFactory.getLogger(ReverseSplitHintService.class);

  private final SecurityActionHintJpaRepository hints;
  private final SecurityJpaRepository securities;
  private final SecurityActionChainService chain;
  private final SecurityActionHintService hintService;
  private final TradingVenueService tradingVenueService;

  public ReverseSplitHintService(SecurityActionHintJpaRepository hints, SecurityJpaRepository securities,
      SecurityActionChainService chain, SecurityActionHintService hintService,
      TradingVenueService tradingVenueService) {
    this.hints = hints;
    this.securities = securities;
    this.chain = chain;
    this.hintService = hintService;
    this.tradingVenueService = tradingVenueService;
  }

  /** Checks all candidates, see {@code findReverseSplitIds}. A failure of one does not stop the others. */
  public void checkAll() {
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    for (Integer id : hints.findReverseSplitIds(today, today.minusDays(SETTLING_DAYS))) {
      try {
        check(id, today);
      } catch (RuntimeException e) {
        log.error("The reverse split of instrument {} could not be checked", id, e);
      }
    }
  }

  void check(Integer idSecuritycurrency, LocalDate today) {
    Security security = securities.findById(idSecuritycurrency).filter(SecurityActionHintService::isEligible)
        .orElse(null);
    RecordedSplit split = security == null ? null
        : chain.latestReverseSplit(security, today.minusDays(SETTLING_DAYS)).orElse(null);
    if (split == null) {
      return;
    }
    LocalDateTime startedAt = SecurityActionHintService.now();
    Lookup lookup = tradingVenueService.lookUp(security, today);
    OtherListing listing = lookup.otherListing();
    if (isStillQuoted(lookup, split) || listing == null && !lookup.venues().failedProviders().isEmpty()
        && split.date().isAfter(today.minusDays(WAIT_FOR_PROVIDER_DAYS))) {
      return;
    }
    hintService.reportReverseSplit(security.getIdSecuritycurrency(), security.getIsin(),
        listing == null ? null : listing.isin(), startedAt);
  }

  private static boolean isStillQuoted(Lookup lookup, RecordedSplit split) {
    return lookup.lastPrice() != null && lookup.lastPrice().isAfter(split.date().plusDays(LAST_PRICE_DAYS));
  }
}
