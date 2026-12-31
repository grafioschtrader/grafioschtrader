package grafioschtrader.gtnet;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import grafiosch.gnet.dataset.GNetDataset;
import grafiosch.gnet.dataset.GNetDatasetAnswer;
import grafiosch.gnet.dataset.IGNetDatasetProvider;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.entities.Dividend;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1.Answer;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1.Listing;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1.Payment;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1.Query;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1.Series;
import grafioschtrader.repository.DividendJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.CreateType;

/**
 * Answers peers that ask for the past dividends of some securities. Only dividends this instance has obtained itself
 * are sent, and only of securities whose dividend connector works, because the series of any other one may have ended.
 * An unknown, a private and a derived security and one without a series are all missing in the answer, so that nobody
 * learns which one it is.
 */
@Component
public class SecurityDividendDatasetProvider implements IGNetDatasetProvider<Query, Answer> {

  /** Most payments of one series. Decades of weekly payments stay below it. */
  static final int MAX_PAYMENTS = 2000;

  private final SecurityJpaRepository securities;
  private final DividendJpaRepository dividends;
  private final GlobalparametersService globalparametersService;

  public SecurityDividendDatasetProvider(SecurityJpaRepository securities, DividendJpaRepository dividends,
      GlobalparametersService globalparametersService) {
    this.securities = securities;
    this.dividends = dividends;
    this.globalparametersService = globalparametersService;
  }

  @Override
  public GNetDataset<Query, Answer> dataset() {
    return SecurityDividendDatasetV1.DATASET;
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
    List<Security> found = isins.isEmpty() ? List.of() : securitiesToSend(asked, isins);
    if (found.isEmpty()) {
      return new GNetDatasetAnswer<>(new Answer(List.of()), 0, 0);
    }
    Map<Integer, List<Dividend>> stored = dividends
        .findPastWithAmount(found.stream().map(Security::getIdSecuritycurrency).toList(),
            CreateType.CONNECTOR_CREATED.getValue(), LocalDate.now(ZoneOffset.UTC))
        .stream().collect(Collectors.groupingBy(Dividend::getIdSecuritycurrency));
    List<Series> series = found.stream().filter(security -> {
      List<Dividend> ofSecurity = stored.get(security.getIdSecuritycurrency());
      return ofSecurity != null && ofSecurity.size() <= MAX_PAYMENTS;
    }).map(security -> new Series(security.getIsin(), security.getCurrency(),
        stored.get(security.getIdSecuritycurrency()).stream().map(SecurityDividendDatasetProvider::toPayment).toList()))
        .toList();
    return new GNetDatasetAnswer<>(new Answer(series), series.size(),
        series.stream().mapToInt(s -> s.payments().size()).sum());
  }

  private List<Security> securitiesToSend(Set<Listing> asked, Set<String> isins) {
    Set<String> sendingConnectors = securities.getFeedConnectors().stream().filter(IFeedConnector::isGtNetSendAllowed)
        .map(IFeedConnector::getID).collect(Collectors.toSet());
    short maxRetry = globalparametersService.getMaxDividendRetry();
    return securities.findPublicWithExchangeByIsinIn(isins).stream()
        .filter(security -> !security.isDerivedInstrument()
            && asked.contains(new Listing(security.getIsin(), security.getCurrency()))
            && security.hasWorkingDividendConnector(maxRetry)
            && sendingConnectors.contains(security.getIdConnectorDividend()))
        .toList();
  }

  private static Payment toPayment(Dividend dividend) {
    return new Payment(dividend.getExDate(), dividend.getPayDate(), dividend.getAmount(), dividend.getAmountAdjusted(),
        dividend.getCurrency());
  }
}
