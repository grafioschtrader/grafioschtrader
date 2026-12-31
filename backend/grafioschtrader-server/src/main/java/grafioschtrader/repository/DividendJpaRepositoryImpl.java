package grafioschtrader.repository;

import java.text.ParseException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;

import grafiosch.entities.Globalparameters;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafioschtrader.GlobalConstants;
import grafioschtrader.GlobalParamKeyDefault;
import grafioschtrader.connector.ConnectorHelper;
import grafioschtrader.connector.calendar.IDividendCalendarFeedConnector;
import grafioschtrader.connector.calendar.IDividendCalendarFeedConnector.CalendarDividends;
import grafioschtrader.connector.instrument.BaseFeedApiKeyConnector;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.IsinRedirectException;
import grafioschtrader.defect.DefectField;
import grafioschtrader.dto.SecurityKeyISINCurrency;
import grafioschtrader.entities.Dividend;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.TradingDaysPlus;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.types.CreateType;

public class DividendJpaRepositoryImpl implements DividendJpaRepositoryCustom {

  @Autowired
  @Lazy
  private SecurityActionHintService securityActionHintService;

  @Autowired
  private DividendJpaRepository dividendJpaRepository;

  @Autowired
  private BankruptSecurityJpaRepository bankruptSecurityJpaRepository;

  @Autowired(required = false)
  private List<IFeedConnector> feedConnectors = new ArrayList<>();

  @Autowired(required = false)
  private List<IDividendCalendarFeedConnector> dividendCalendarFeedConnectors = new ArrayList<>();

  @Autowired
  private TradingDaysPlusJpaRepository tradingDaysPlusJpaRepository;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private GlobalparametersService globalparametersService;

  @Autowired
  private GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  private SecuritysplitJpaRepository securitysplitJpaRepository;

  @Autowired
  private SecuritycurrencyDefectJpaRepository securitycurrencyDefectJpaRepository;

  private final Logger log = LoggerFactory.getLogger(this.getClass());

  @Override
  public List<Security> appendThruDividendCalendar() {
    Map<Integer, Security> missingConnectorSecurities = new HashMap<>();
    Optional<Globalparameters> gpLastAppend = globalparametersJpaRepository
        .findById(GlobalParamKeyDefault.GLOB_KEY_YOUNGEST_DIVIDEND_APPEND_DATE);
    gpLastAppend.ifPresentOrElse(gp -> loadDividendData(gp.getPropertyDate().plusDays(1), missingConnectorSecurities),
        () -> loadDividendData(LocalDate.now(), missingConnectorSecurities));
    return missingConnectorSecurities.values().stream().sorted(Comparator.comparing(Security::getName))
        .collect(Collectors.toList());
  }

  private void loadDividendData(LocalDate fromDate, Map<Integer, Security> missingConnectorSecurities) {
    LocalDate now = LocalDate.now();
    if (!fromDate.isAfter(now)) {
      List<TradingDaysPlus> tradingDaysPlusList = tradingDaysPlusJpaRepository
          .findByTradingDateBetweenOrderByTradingDate(fromDate, now);
      if (!tradingDaysPlusList.isEmpty()) {
        dividendCalendarFeedConnectors.sort(Comparator.comparingInt(IDividendCalendarFeedConnector::getPriority));
        stepThruEveryCalendarDay(tradingDaysPlusList, missingConnectorSecurities);
      }
    }

  }

  private void stepThruEveryCalendarDay(List<TradingDaysPlus> tradingDaysPlusList,
      Map<Integer, Security> missingConnectorSecurities) {
    for (TradingDaysPlus tradingDaysPlus : tradingDaysPlusList) {
      for (IDividendCalendarFeedConnector calendarFeedConnector : dividendCalendarFeedConnectors) {
        try {
          List<CalendarDividends> cd = calendarFeedConnector.getExDateDividend(tradingDaysPlus.getTradingDate());
          if (calendarFeedConnector.supportISIN()) {
            addDividendsByISIN(cd, missingConnectorSecurities);
          }
        } catch (Exception ex) {
          log.error(ex.getMessage(), ex);
        }
      }
    }
    Globalparameters gp = new Globalparameters(GlobalParamKeyDefault.GLOB_KEY_YOUNGEST_DIVIDEND_APPEND_DATE);
    gp.setPropertyDate(tradingDaysPlusList.getLast().getTradingDate());
    gp.setChangedBySystem(true);
    globalparametersJpaRepository.save(gp);
  }

  private void addDividendsByISIN(List<CalendarDividends> calendarDividends,
      Map<Integer, Security> missingConnectorSecurities) {
    Set<String> isinSet = calendarDividends.stream().map(c -> c.isin).collect(Collectors.toSet());
    Set<Integer> markedIds = bankruptSecurityJpaRepository.findMarkedIds();
    Map<SecurityKeyISINCurrency, Security> securitiesMap = securityJpaRepository.findAllByIsinIn(isinSet).stream()
        .filter(security -> !markedIds.contains(security.getIdSecuritycurrency())).collect(Collectors.toMap(
            security -> new SecurityKeyISINCurrency(security.getIsin(), security.getCurrency()), Function.identity()));
    if (!securitiesMap.isEmpty()) {
      Map<SecurityKeyISINCurrency, List<CalendarDividends>> cdMap = calendarDividends.stream()
          .collect(Collectors.groupingBy(cd -> new SecurityKeyISINCurrency(cd.isin, cd.currency)));
      for (Map.Entry<SecurityKeyISINCurrency, List<CalendarDividends>> entry : cdMap.entrySet()) {
        if (securitiesMap.containsKey(entry.getKey())) {
          Security security = securitiesMap.get(entry.getKey());
          if (security.getIdConnectorDividend() != null) {
            loadAllDividendDataFromConnector(security, entry.getValue().stream()
                .map(c -> c.getDivident(security.getIdSecuritycurrency())).collect(Collectors.toList()));
          } else if (security.isDividendCapableInstrument()) {
            missingConnectorSecurities.put(security.getIdSecuritycurrency(), security);
            // The defect stays until a save sets a dividend connector; an existing row keeps its old value.
            securitycurrencyDefectJpaRepository.recordDefect(security.getIdSecuritycurrency(),
                DefectField.ID_CONNECTOR_DIVIDEND.getColumn(), null, null);
          }

        }
      }
    }
  }

  @Override
  public List<String> periodicallyUpdate() {
    List<String> errorMessages = new ArrayList<>();
    List<Integer> securityIds = dividendJpaRepository.getIdSecurityForPeriodicallyUpdate(
        GlobalConstants.DIVIDEND_FREQUENCY_PLUS_DAY, globalparametersService.getMaxDividendRetry());
    List<Security> securities = securityJpaRepository.findAllById(securityIds);
    Map<Integer, List<Dividend>> idSecurityDividendsMap = dividendJpaRepository
        .findByIdSecuritycurrencyInAndCreateTypeOrderByIdSecuritycurrencyAscExDateAsc(securityIds,
            CreateType.ADD_MODIFIED_USER.getValue())
        .stream().collect(Collectors.groupingBy(Dividend::getIdSecuritycurrency, Collectors.toList()));
    List<Integer> idsSplitYoungerAsDividendList = dividendJpaRepository
        .getIdSecuritySplitAfterDividendWhenAdjusted(getDividendAdjustedConnectorsId(), securityIds);

    for (Security security : securities) {
      List<String> errorMessagesSecurity = loadAllDividendDataFromConnectorAndUpdate(security,
          idSecurityDividendsMap.getOrDefault(security.getIdSecuritycurrency(), new ArrayList<>()),
          idsSplitYoungerAsDividendList.contains(security.getIdSecuritycurrency()), new ArrayList<>());
      if (!errorMessagesSecurity.isEmpty()) {
        errorMessages.add("Name: " + security.getName() + " ISIN:" + security.getIsin());
        errorMessages.addAll(errorMessagesSecurity);
      }
    }
    return errorMessages;
  }

  private List<String> getDividendAdjustedConnectorsId() {
    return feedConnectors.stream().filter(IFeedConnector::isDividendSplitAdjusted).map(IFeedConnector::getID)
        .collect(Collectors.toList());
  }

  @Override
  public List<String> loadAllDividendDataFromConnector(Security security) {
    return loadAllDividendDataFromConnector(security, Collections.emptyList());
  }

  private List<String> loadAllDividendDataFromConnector(Security security, List<Dividend> youngestDividends) {
    List<Dividend> userCreatedDividends = dividendJpaRepository.findByIdSecuritycurrencyAndCreateTypeOrderByExDateAsc(
        security.getIdSecuritycurrency(), CreateType.ADD_MODIFIED_USER.getValue());
    List<String> errorMessages = loadAllDividendDataFromConnectorAndUpdate(security, userCreatedDividends, true,
        youngestDividends);
    return errorMessages;
  }

  /**
   * Dividends are only ever added using this method. Existing dividends in the persistence are deleted and then newly
   * created. When the connector fails or delivers nothing, the existing ones stay and only those of the calendar are
   * added, because a calendar day is read once only.
   *
   * @param security                  The security concerned
   * @param userCreatedDividends      Dividends created by the user
   * @param replaceAlways
   * @param youngestCalendarDividends Dividends of the calendar, which the connector may not know yet
   * @return the error messages, empty when the connector has answered
   */
  private List<String> loadAllDividendDataFromConnectorAndUpdate(Security security, List<Dividend> userCreatedDividends,
      boolean replaceAlways, List<Dividend> youngestCalendarDividends) {
    List<String> errorMessages = new ArrayList<>();
    short retryDividendLoad = security.getRetryDividendLoad();
    IFeedConnector connector = ConnectorHelper.getConnectorByConnectorId(feedConnectors,
        security.getIdConnectorDividend(), IFeedConnector.FeedSupport.FS_DIVIDEND);
    LocalDateTime startedAt = SecurityActionHintService.now();
    List<Dividend> dividendsConnectorRead = null;
    try {
      dividendsConnectorRead = connector.getDividendHistory(security,
          LocalDate.parse(GlobalConstants.OLDEST_TRADING_DAY));
      retryDividendLoad = 0;
      LocalDate firstDelivered = dividendsConnectorRead.stream().map(Dividend::getExDate).min(Comparator.naturalOrder())
          .orElse(null);
      LocalDate lastDelivered = dividendsConnectorRead.stream().map(Dividend::getExDate).max(Comparator.naturalOrder())
          .orElse(null);
      if (dividendsConnectorRead.isEmpty()) {
        addMissingCalendarDividends(security, youngestCalendarDividends);
      } else {
        combineConnectorReadsWithCalendar(dividendsConnectorRead, youngestCalendarDividends);
      }
      security.setDividendEarliestNextCheck(
          LocalDate.now().plusDays(GlobalConstants.DIVIDEND_FROM_NOW_FOR_NEXT_CHECK_IN_DAYS).atStartOfDay());
      List<Dividend> peerDividends = dividendJpaRepository.findByIdSecuritycurrencyAndCreateTypeOrderByExDateAsc(
          security.getIdSecuritycurrency(), CreateType.PEER_CREATED.getValue());
      boolean sameAsUserCreated = !replaceAlways && dividendsConnectorRead.size() == userCreatedDividends.size()
          || !userCreatedDividends.isEmpty() && !dividendsConnectorRead.isEmpty()
              && dividendsConnectorRead.getLast().getExDate().equals(userCreatedDividends.getLast().getExDate());
      if (dividendsConnectorRead.isEmpty() || peerDividends.isEmpty() && sameAsUserCreated) {
        security.setRetryDividendLoad(retryDividendLoad);
        securityJpaRepository.save(security);
        return errorMessages;
      }
      DividendSplitsHelper.splitAdjustDividends(
          securitysplitJpaRepository.findByIdSecuritycurrencyOrderBySplitDateAsc(security.getIdSecuritycurrency()),
          dividendsConnectorRead, connector, lastDelivered);
      deleteReplacedPeerDividends(peerDividends, dividendsConnectorRead, firstDelivered, lastDelivered);
      updateDividendData(security, dividendsConnectorRead, userCreatedDividends);
    } catch (ParseException pe) {
      log.error(pe.getMessage() + "Offset: " + pe.getErrorOffset(), pe);
      errorMessages.add(pe.getMessage());
    } catch (final Exception ex) {
      retryDividendLoad++;
      log.error(ex.getMessage() + " " + security, ex);
      if (ex instanceof IsinRedirectException redirect) {
        securityActionHintService.reportRedirect(security, redirect, SecurityActionHint.SOURCE_DIVIDEND, startedAt);
      }
      // Only the message: the task keeps 4096 characters of all securities, one stack trace would fill them alone.
      // The stack trace is in the log.
      errorMessages.add(ex.getMessage() != null ? ex.getMessage() : ex.getClass().getName());
    }
    if (dividendsConnectorRead == null && !isLoadRepeatedDaily(security, retryDividendLoad)) {
      addMissingCalendarDividends(security, youngestCalendarDividends);
    }
    security.setRetryDividendLoad(retryDividendLoad);
    securityJpaRepository.save(security);
    return replaceApiKey(connector, errorMessages);
  }

  private List<String> replaceApiKey(IFeedConnector connector, List<String> errorMessages) {
    if (connector instanceof BaseFeedApiKeyConnector keyConnector) {
      for (int i = 0; i < errorMessages.size(); i++) {
        errorMessages.set(i, keyConnector.hideApiKeyForError(errorMessages.get(i)));
      }
    }
    return errorMessages;
  }

  /**
   * Completes the delivered dividends with those of the calendar when these are more recent.
   *
   * @param dividendsConnectorRead    the dividends of the connector, at least one; the ones of the calendar are added
   * @param youngestCalendarDividends the dividends of the calendar, possibly none
   */
  private void combineConnectorReadsWithCalendar(List<Dividend> dividendsConnectorRead,
      List<Dividend> youngestCalendarDividends) {
    LocalDate lastDelivered = dividendsConnectorRead.stream().map(Dividend::getExDate).max(Comparator.naturalOrder())
        .orElseThrow();
    if (!youngestCalendarDividends.isEmpty()
        && lastDelivered.isBefore(youngestCalendarDividends.getFirst().getExDate())) {
      dividendsConnectorRead.addAll(youngestCalendarDividends);
    }
  }

  /**
   * Tells whether the periodic update repeats a failed load every day, which it does until the attempts are used up as
   * long as the security has no dividend. A single stored dividend would postpone the missing history to the next
   * expected payment.
   */
  private boolean isLoadRepeatedDaily(Security security, short retryDividendLoad) {
    return retryDividendLoad < globalparametersService.getMaxDividendRetry()
        && dividendJpaRepository.countByIdSecuritycurrency(security.getIdSecuritycurrency()) == 0;
  }

  /**
   * Deletes the dividends of a GTNet peer a connector now delivers itself: those within the delivered period and those
   * outside it the connector knows on a slightly different ex-date. The others stay, because the history of the
   * connector may be shorter than the one of the peer.
   */
  private void deleteReplacedPeerDividends(List<Dividend> peerDividends, List<Dividend> delivered,
      LocalDate firstDelivered, LocalDate lastDelivered) {
    if (peerDividends.isEmpty()) {
      return;
    }
    List<Dividend> kept = DividendMatcher.withoutCounterpart(peerDividends, delivered).stream()
        .filter(
            dividend -> dividend.getExDate().isBefore(firstDelivered) || dividend.getExDate().isAfter(lastDelivered))
        .toList();
    dividendJpaRepository.deleteAll(peerDividends.stream().filter(dividend -> !kept.contains(dividend)).toList());
  }

  /**
   * Adds the dividends of the calendar that are not stored yet. All stored dividends stay. A stored dividend of a GTNet
   * peer may state a slightly different ex-date for the same payment.
   *
   * @param security          the security concerned
   * @param calendarDividends the dividends of the calendar with the amount as paid, possibly none
   */
  private void addMissingCalendarDividends(Security security, List<Dividend> calendarDividends) {
    if (calendarDividends.isEmpty()) {
      return;
    }
    List<Securitysplit> splits = securitysplitJpaRepository
        .findByIdSecuritycurrencyOrderBySplitDateAsc(security.getIdSecuritycurrency());
    calendarDividends.forEach(dividend -> dividend.setAmountAdjusted(
        dividend.getAmount() / Securitysplit.calcSplitFatorForFromDate(splits, dividend.getExDate())));
    List<Dividend> stored = dividendJpaRepository
        .findByIdSecuritycurrencyOrderByExDateAsc(security.getIdSecuritycurrency());
    DividendSplitsHelper.updateDividendSplitData(security,
        DividendMatcher.withoutCounterpart(calendarDividends, stored), stored, dividendJpaRepository);
  }

  private void updateDividendData(Security security, List<Dividend> dividendsRead,
      List<Dividend> userCreatedDividends) {
    dividendJpaRepository.deleteByIdSecuritycurrencyAndCreateType(security.getIdSecuritycurrency(),
        CreateType.CONNECTOR_CREATED.getValue());

    DividendSplitsHelper.updateDividendSplitData(security, dividendsRead, userCreatedDividends,
        this.dividendJpaRepository);
  }
}
