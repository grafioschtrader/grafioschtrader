package grafioschtrader.securityaction.research;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.research.SourceReader;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.service.SecurityActionChainService;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.service.SecurityActionStepCheck;
import grafioschtrader.udffill.http.UDFFillHttp;
import grafioschtrader.udffill.http.UDFFillHttp.FetchResult;
import grafioschtrader.udffill.http.UDFFillHttpException;

/**
 * Reads the current notices of Nasdaq and opens a case for every security of this installation whose ISIN a reverse
 * split replaces. The feed holds the notices of about two weeks. Off by default, because the terms of the website allow
 * a personal and non-commercial use only, which the operator has to judge.
 */
@Service
public class NasdaqNoticeFeedService {

  static final String FEED = "https://www.nasdaqtrader.com/rss.aspx?feed=currentheadlines&categorylist=105";

  private static final Logger log = LoggerFactory.getLogger(NasdaqNoticeFeedService.class);

  private static final Pattern REVERSE_SPLIT = Pattern.compile("(?i)reverse (?:stock )?split");
  private static final Pattern TICKER = Pattern.compile("\\(([A-Z][A-Z.]{0,9})\\)");

  private final UDFFillHttp http;
  private final SourceReader sourceReader;
  private final SecurityJpaRepository securities;
  private final SecurityActionChainService chain;
  private final SecurityActionHintService hintService;
  private final SecurityActionStepCheck stepCheck;
  private final GlobalparametersService globalparametersService;

  public NasdaqNoticeFeedService(UDFFillHttp http, SourceReader sourceReader, SecurityJpaRepository securities,
      SecurityActionChainService chain, SecurityActionHintService hintService, SecurityActionStepCheck stepCheck,
      GlobalparametersService globalparametersService) {
    this.http = http;
    this.sourceReader = sourceReader;
    this.securities = securities;
    this.chain = chain;
    this.hintService = hintService;
    this.stepCheck = stepCheck;
    this.globalparametersService = globalparametersService;
  }

  /** An entry of the feed that may concern a security of this installation. */
  record Entry(String id, Set<String> tickers) {
  }

  /** Checks the current notices when the operator has switched this on. A failure ends it without an exception. */
  public void checkAll() {
    if (globalparametersService.isNasdaqNoticesUsed()) {
      try {
        check();
      } catch (UDFFillHttpException | RuntimeException e) {
        log.error("The notices of Nasdaq could not be checked", e);
      }
    }
  }

  void check() throws UDFFillHttpException {
    FetchResult feed = http.fetchXml(FEED);
    if (!feed.isSuccess()) {
      log.warn("The feed of Nasdaq answered status {}", feed.status());
      return;
    }
    List<Entry> entries = entries(feed.body());
    Set<String> tickers = new HashSet<>();
    entries.forEach(entry -> tickers.addAll(entry.tickers()));
    List<Security> concerned = tickers.isEmpty() ? List.of()
        : securities.findByTickerSymbolInOrderByIdSecuritycurrency(tickers).stream()
            .filter(NasdaqNoticeFeedService::isWatched).toList();
    Set<String> ownTickers = new HashSet<>();
    concerned.forEach(security -> ownTickers.add(security.getTickerSymbol()));
    List<NasdaqNotice> notices = entries.stream()
        .filter(entry -> entry.tickers().stream().anyMatch(ownTickers::contains))
        .map(entry -> sourceReader.read(entry.id(), NasdaqNotice.address(entry.id()))
            .flatMap(document -> NasdaqNotice.parse(entry.id(), document)))
        .flatMap(Optional::stream).toList();
    for (Security security : concerned) {
      try {
        report(security, notices);
      } catch (RuntimeException e) {
        log.error("The notice of Nasdaq on instrument {} could not be recorded", security.getIdSecuritycurrency(), e);
      }
    }
  }

  static List<Entry> entries(String feed) {
    List<Entry> entries = new ArrayList<>();
    for (Element item : Jsoup.parse(feed, "", Parser.xmlParser()).select("item")) {
      String title = item.select("> title").text();
      Optional<String> id = NasdaqNotice.idOf(item.select("> link").text().strip());
      if (id.isPresent() && REVERSE_SPLIT.matcher(title).find()) {
        Set<String> tickers = new HashSet<>();
        Matcher matcher = TICKER.matcher(title);
        while (matcher.find()) {
          tickers.add(matcher.group(1));
        }
        entries.add(new Entry(id.get(), tickers));
      }
    }
    return entries;
  }

  private static boolean isWatched(Security security) {
    return SecurityActionHintService.isEligible(security) && NasdaqNoticeChain.canHaveNotices(security)
        && !security.getActiveToDate().isBefore(LocalDate.now(ZoneOffset.UTC));
  }

  private void report(Security security, List<NasdaqNotice> notices) {
    NasdaqNoticeChain.Result result = NasdaqNoticeChain.follow(security, security.getCreationTime().toLocalDate(),
        notices, chain.reverseSplits(security));
    if (result.presentIsin() != null && !stepCheck.isPrivateHere(result.presentIsin(), null)) {
      List<SecurityActionStep> steps = result.steps().stream().filter(stepCheck::isPlausible).toList();
      hintService.reportNotice(security.getIdSecuritycurrency(), security.getIsin(), result.presentIsin(), steps);
    }
  }
}
