package grafioschtrader.gtnet;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import grafiosch.gnet.dataset.GNetDataset;
import grafiosch.gnet.dataset.GNetDatasetAnswer;
import grafiosch.gnet.dataset.IGNetDatasetProvider;
import grafioschtrader.common.DateBusinessHelper;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.generic.GenericFeedConnector;
import grafioschtrader.entities.BankruptSecurity;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.Answer;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.Feed;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.FeedUse;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.Listing;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.Query;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.State;
import grafioschtrader.repository.BankruptSecurityJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository;
import grafioschtrader.service.GlobalparametersService;

/**
 * Answers peers that ask how this instance carries some securities. A private, a derived and an unknown security are
 * all missing in the answer, so that nobody learns which one it is. A pending correction or the statement of another
 * peer is never part of the answer, and neither is the note of a marked security, because it may name somebody.
 */
@Component
public class SecurityStateDatasetProvider implements IGNetDatasetProvider<Query, Answer> {

  private final SecurityJpaRepository securities;
  private final BankruptSecurityJpaRepository bankruptSecurities;
  private final SecuritycurrencyDefectJpaRepository defects;
  private final SecurityActionJpaRepository actions;
  private final GlobalparametersService globalparametersService;

  public SecurityStateDatasetProvider(SecurityJpaRepository securities,
      BankruptSecurityJpaRepository bankruptSecurities, SecuritycurrencyDefectJpaRepository defects,
      SecurityActionJpaRepository actions, GlobalparametersService globalparametersService) {
    this.securities = securities;
    this.bankruptSecurities = bankruptSecurities;
    this.defects = defects;
    this.actions = actions;
    this.globalparametersService = globalparametersService;
  }

  @Override
  public GNetDataset<Query, Answer> dataset() {
    return SecurityStateDatasetV1.DATASET;
  }

  @Override
  public int entryCount(Query query) {
    return query.listings().size();
  }

  @Override
  public GNetDatasetAnswer<Answer> answer(Query query) {
    Set<Listing> asked = new HashSet<>(query.listings());
    Set<String> isins = asked.stream().filter(Objects::nonNull).map(Listing::isin).filter(Objects::nonNull)
        .collect(Collectors.toSet());
    List<Security> found = isins.isEmpty() ? List.of()
        : securities.findPublicWithExchangeByIsinIn(isins).stream().filter(security -> !security.isDerivedInstrument()
            && asked.contains(new Listing(security.getIsin(), security.getCurrency()))).toList();
    if (found.isEmpty()) {
      return new GNetDatasetAnswer<>(new Answer(List.of()), 0, 0);
    }
    List<Integer> ids = found.stream().map(Security::getIdSecuritycurrency).toList();
    Map<Integer, BankruptSecurity> marked = bankruptSecurities.findByIdSecuritycurrencyIn(ids).stream()
        .collect(Collectors.toMap(BankruptSecurity::getIdSecuritycurrency, Function.identity()));
    Map<Integer, LocalDate> lastPrices = new HashMap<>();
    defects.findLastConnectorHistoryDates(ids)
        .forEach(row -> lastPrices.put(((Number) row[0]).intValue(), DateBusinessHelper.toLocalDate(row[1])));
    Set<Integer> replaced = actions.findReplacedIds(ids);
    Map<String, IFeedConnector> connectors = securities.getFeedConnectors().stream()
        .collect(Collectors.toMap(IFeedConnector::getID, Function.identity(), (first, _) -> first));
    Limits limits = new Limits(globalparametersService.getMaxHistoryRetry(), globalparametersService.getMaxIntraRetry(),
        globalparametersService.getMaxDividendRetry());
    List<State> states = found.stream().map(security -> {
      Integer id = security.getIdSecuritycurrency();
      BankruptSecurity marker = marked.get(id);
      return new State(security.getIsin(), security.getCurrency(), security.getStockexchange().getMic(),
          security.getActiveToDate(), lastPrices.get(id), nameOf(security.getDistributionFrequency()),
          marker == null ? null : marker.getNoDataSince(), marker == null ? null : marker.getNoTradingSince(),
          replaced.contains(id) ? true : null, feeds(security, connectors, limits));
    }).toList();
    return new GNetDatasetAnswer<>(new Answer(states), states.size(), states.size());
  }

  /** The numbers of failed attempts at which this instance reports a connector as defective; 0 for never. */
  private record Limits(short history, short intraday, short dividend) {
  }

  private static String nameOf(Enum<?> value) {
    return value == null ? null : value.name();
  }

  private static List<Feed> feeds(Security security, Map<String, IFeedConnector> connectors, Limits limits) {
    List<Feed> feeds = new ArrayList<>();
    addFeed(feeds, FeedUse.HISTORY, connectors.get(security.getIdConnectorHistory()), security.getUrlHistoryExtend(),
        security.getRetryHistoryLoad(), limits.history());
    addFeed(feeds, FeedUse.INTRADAY, connectors.get(security.getIdConnectorIntra()), security.getUrlIntraExtend(),
        security.getRetryIntraLoad(), limits.intraday());
    addFeed(feeds, FeedUse.DIVIDEND, connectors.get(security.getIdConnectorDividend()), security.getUrlDividendExtend(),
        security.getRetryDividendLoad(), limits.dividend());
    return feeds;
  }

  /** A connector this instance does not have any more is no address anybody could use. */
  private static void addFeed(List<Feed> feeds, FeedUse use, IFeedConnector connector, String urlExtension, Short retry,
      short limit) {
    if (connector == null) {
      return;
    }
    GenericConnectorDef generic = connector instanceof GenericFeedConnector gfc ? gfc.getConnectorDef() : null;
    boolean failing = limit > 0 && retry != null && retry >= limit;
    feeds.add(new Feed(use.name(), connector.getID().substring(BaseFeedConnector.ID_PREFIX.length()), urlExtension,
        generic == null ? null : generic.getDomainUrl(), generic == null ? null : generic.getRegexUrlPattern(),
        failing ? true : null));
  }
}
