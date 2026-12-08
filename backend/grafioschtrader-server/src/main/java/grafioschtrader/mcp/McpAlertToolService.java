package grafioschtrader.mcp;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.User;
import grafiosch.service.DailyLimitService;
import grafiosch.types.OperationType;
import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.common.PropertyOnlyCreation;
import grafioschtrader.algo.strategy.model.AlgoStrategyImplementationType;
import grafioschtrader.algo.strategy.model.alerts.AbsoluteValuePriceAlert;
import grafioschtrader.algo.strategy.model.alerts.AlertConfigAdapter;
import grafioschtrader.algo.strategy.model.alerts.HoldingGainLosePercentAlert;
import grafioschtrader.algo.strategy.model.alerts.PeriodPriceGainLosePercentAlert;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.entities.AlgoRuleStrategy.AlgoRuleStrategyParam;
import grafioschtrader.entities.AlgoSecurity;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.mcp.McpToolResults.AlertDeleted;
import grafioschtrader.mcp.McpToolResults.AlertItem;
import grafioschtrader.mcp.McpToolResults.AlertList;
import grafioschtrader.mcp.McpToolResults.AlertOutcome;
import grafioschtrader.mcp.McpToolResults.AlertState;
import grafioschtrader.mcp.McpToolResults.PositionAlert;
import grafioschtrader.mcp.McpToolResults.PriceAlert;
import grafioschtrader.mcp.McpToolResults.PriceChangeAlert;
import grafioschtrader.repository.AlgoSecurityJpaRepository;
import grafioschtrader.repository.AlgoStrategyJpaRepository;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.service.AlgoAlarmDeliveryService;
import grafioschtrader.service.AlgoAlertStateService;
import grafioschtrader.service.AlgoHoldingGainLossService;
import grafioschtrader.service.AlgoHoldingGainLossService.HoldingObservation;
import grafioschtrader.service.AlgoMonitoringService;
import jakarta.validation.ValidationException;

/**
 * The work behind the alert tools of the MCP server: creating a price, position or price change alert as a standalone
 * alert, listing and deleting such alerts. An alert changes no financial data and only produces messages to the user,
 * so a tool with {@code WRITE} creates it directly, without an approval in the GT user interface.
 *
 * <p>
 * A create tool runs one transaction through fixed steps: alert feature, current write right of the home tenant,
 * parameters, instrument, checks of the type, lock of the tenant row, search for an identical alert, and only then the
 * daily limits and the writes. The writes go through the same repository methods as the user interface, so the
 * lifetime limits, the placement rules and the validation of the configuration apply unchanged. An identical alert is
 * returned instead of a second one; switched off, it is armed again only on request.
 * </p>
 *
 * <p>
 * The day an instrument must be active on is the UTC day, the day the evaluation uses, not the day of the client.
 * </p>
 */
@Service
@ConditionalOnProperty(prefix = "gt.use", name = "mcp", havingValue = "true")
public class McpAlertToolService {

  public static final String TYPE_PRICE = "price";
  public static final String TYPE_POSITION = "position";
  public static final String TYPE_PRICE_CHANGE = "price_change";
  static final List<String> TYPES = List.of(TYPE_PRICE, TYPE_POSITION, TYPE_PRICE_CHANGE);

  private static final Map<AlgoStrategyImplementationType, String> TYPE_NAMES = Map.of(
      AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_ABSOLUTE_PRICE, TYPE_PRICE,
      AlgoStrategyImplementationType.AS_HOLDING_TOP_GAIN_LOSE, TYPE_POSITION,
      AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_PERIOD_PRICE_GAIN_LOSE_PERCENT, TYPE_PRICE_CHANGE);

  private static final String ENTITY_STRATEGY = AlgoStrategy.class.getSimpleName();
  private static final String ENTITY_SECURITY = AlgoSecurity.class.getSimpleName();
  private static final int MAX_PERCENTAGE = 500;
  private static final int MAX_DAYS = 999;

  private final FeatureConfig features;
  private final McpInstrumentAccess instrumentAccess;
  private final CurrencypairJpaRepository currencypairs;
  private final TenantJpaRepository tenants;
  private final AlgoSecurityJpaRepository algoSecurities;
  private final AlgoStrategyJpaRepository strategies;
  private final AlgoMonitoringService monitoring;
  private final AlgoAlertStateService alertStates;
  private final AlgoHoldingGainLossService holdings;
  private final HistoryquoteJpaRepository historyquotes;
  private final AlgoAlarmDeliveryService delivery;
  private final DailyLimitService dailyLimits;

  public McpAlertToolService(FeatureConfig features, McpInstrumentAccess instrumentAccess,
      CurrencypairJpaRepository currencypairs, TenantJpaRepository tenants, AlgoSecurityJpaRepository algoSecurities,
      AlgoStrategyJpaRepository strategies, AlgoMonitoringService monitoring, AlgoAlertStateService alertStates,
      AlgoHoldingGainLossService holdings, HistoryquoteJpaRepository historyquotes, AlgoAlarmDeliveryService delivery,
      DailyLimitService dailyLimits) {
    this.features = features;
    this.instrumentAccess = instrumentAccess;
    this.currencypairs = currencypairs;
    this.tenants = tenants;
    this.algoSecurities = algoSecurities;
    this.strategies = strategies;
    this.monitoring = monitoring;
    this.alertStates = alertStates;
    this.holdings = holdings;
    this.historyquotes = historyquotes;
    this.delivery = delivery;
    this.dailyLimits = dailyLimits;
  }

  // ---------------------------------------------------------------------------------------------------------------
  // create_price_alert
  // ---------------------------------------------------------------------------------------------------------------

  /**
   * Creates a price alert, or returns the identical one. A new or reactivated alert stores its crossing baselines with
   * the last price, so the first evaluation measures against the price named to the user.
   */
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public PriceAlert createPriceAlert(McpCaller caller, Integer idSecuritycurrency, String currency, Double lowerValue,
      Double upperValue, Boolean notifyOnce, Boolean reactivate) throws Exception {
    User user = requireWritable();
    LocalDate utcToday = LocalDate.now(ZoneOffset.UTC);
    if (lowerValue == null && upperValue == null) {
      throw McpToolException.invalidArgument("lowerValue", "lowerValue or upperValue is required");
    }
    requireNonNegative("lowerValue", lowerValue);
    requireNonNegative("upperValue", upperValue);
    if (lowerValue != null && upperValue != null && !(lowerValue < upperValue)) {
      throw McpToolException.invalidArgument("upperValue", "must be greater than lowerValue");
    }
    if (currency == null || currency.isBlank()) {
      throw McpToolException.invalidArgument("currency", "the ISO currency code of the thresholds is required");
    }
    Security security = requireAlertableSecurity(caller, idSecuritycurrency, utcToday);
    if (!currency.trim().equalsIgnoreCase(security.getCurrency())) {
      throw new McpToolException(McpErrorCode.INVALID_ARGUMENT, "gt.mcp.alert.currency.mismatch", currency.trim(),
          security.getCurrency()).with("securityCurrency", security.getCurrency());
    }
    AbsoluteValuePriceAlert wanted = new AbsoluteValuePriceAlert();
    wanted.setLowerValue(lowerValue);
    wanted.setUpperValue(upperValue);
    Map<String, String> params = new LinkedHashMap<>();
    putIfSet(params, "lowerValue", lowerValue);
    putIfSet(params, "upperValue", upperValue);
    Saved saved = findOrCreate(caller, user, security,
        AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_ABSOLUTE_PRICE, AbsoluteValuePriceAlert.class,
        existing -> Objects.equals(existing.getLowerValue(), lowerValue)
            && Objects.equals(existing.getUpperValue(), upperValue),
        params, notifyOnce, reactivate);
    Double price = security.getSLast();
    Double baseline = null;
    if (price != null && (saved.created() || saved.reactivated())) {
      String fingerprint = AlertConfigAdapter.fingerprint(saved.strategy());
      Integer idStrategy = saved.strategy().getIdAlgoRuleStrategy();
      if (lowerValue != null) {
        alertStates.observe(caller.idTenant(), idStrategy, security.getIdSecuritycurrency(),
            AlgoAlertStateService.BOUND_LOWER, fingerprint, price, lowerValue);
      }
      if (upperValue != null) {
        alertStates.observe(caller.idTenant(), idStrategy, security.getIdSecuritycurrency(),
            AlgoAlertStateService.BOUND_UPPER, fingerprint, price, upperValue);
      }
      baseline = price;
    }
    return new PriceAlert(state(caller, saved.strategy(), security), outcome(caller, saved), lowerValue, upperValue,
        baseline, isBeyond(price, lowerValue, upperValue));
  }

  // ---------------------------------------------------------------------------------------------------------------
  // create_position_alert
  // ---------------------------------------------------------------------------------------------------------------

  /**
   * Creates an alert on the open return of the tenant's position in one security, or returns the identical one. The
   * position is valued once with the last price, with the rules of the evaluation; without an open position or with an
   * undefined percentage the alert could never fire and is refused.
   */
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public PositionAlert createPositionAlert(McpCaller caller, Integer idSecuritycurrency, Double gainPercentage,
      Double losePercentage, Boolean notifyOnce, Boolean reactivate) throws Exception {
    User user = requireWritable();
    LocalDate utcToday = LocalDate.now(ZoneOffset.UTC);
    Integer gain = wholeNumber("gainPercentage", gainPercentage, 1, MAX_PERCENTAGE);
    Integer lose = wholeNumber("losePercentage", losePercentage, 1, MAX_PERCENTAGE);
    if (gain == null && lose == null) {
      throw McpToolException.invalidArgument("gainPercentage", "gainPercentage or losePercentage is required");
    }
    Security security = requireAlertableSecurity(caller, idSecuritycurrency, utcToday);
    Double price = security.getSLast();
    if (price == null) {
      throw new McpToolException(McpErrorCode.DOMAIN_ERROR, "gt.mcp.alert.no.price", security.getName());
    }
    HoldingObservation holding = holdings.observe(caller.idTenant(), security, price);
    if (!holding.open()) {
      throw new McpToolException(McpErrorCode.DOMAIN_ERROR, "gt.mcp.alert.no.position", security.getName());
    }
    if (holding.gainLossPercentage() == null) {
      throw new McpToolException(McpErrorCode.DOMAIN_ERROR, "gt.mcp.alert.position.percentage.undefined",
          security.getName());
    }
    Map<String, String> params = new LinkedHashMap<>();
    putIfSet(params, "gainPercentage", gain);
    putIfSet(params, "losePercentage", lose);
    Saved saved = findOrCreate(caller, user, security, AlgoStrategyImplementationType.AS_HOLDING_TOP_GAIN_LOSE,
        HoldingGainLosePercentAlert.class,
        existing -> Objects.equals(existing.getGainPercentage(), gain)
            && Objects.equals(existing.getLosePercentage(), lose) && existing.getUpperValue() == null
            && existing.getLowerValue() == null,
        params, notifyOnce, reactivate);
    double percentage = holding.gainLossPercentage();
    boolean reached = (gain != null && percentage >= gain) || (lose != null && percentage <= -lose);
    return new PositionAlert(state(caller, saved.strategy(), security), outcome(caller, saved), gain, lose,
        DataBusinessHelper.roundPercentage(percentage), reached, holding.shortPosition());
  }

  // ---------------------------------------------------------------------------------------------------------------
  // create_price_change_alert
  // ---------------------------------------------------------------------------------------------------------------

  /**
   * Creates an alert on the price change against the close a number of calendar days ago, or returns the identical one.
   * The reference is determined like in the evaluation, here for the UTC day of the call; without one the evaluation
   * could never compute the change and the alert is refused.
   */
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public PriceChangeAlert createPriceChangeAlert(McpCaller caller, Integer idSecuritycurrency, Double days,
      Double gainPercentage, Double losePercentage, Boolean notifyOnce, Boolean reactivate) throws Exception {
    User user = requireWritable();
    LocalDate utcToday = LocalDate.now(ZoneOffset.UTC);
    Integer period = wholeNumber("days", days, 1, MAX_DAYS);
    if (period == null) {
      throw McpToolException.invalidArgument("days", "a whole number between 1 and " + MAX_DAYS + " is required");
    }
    Integer gain = wholeNumber("gainPercentage", gainPercentage, 1, MAX_PERCENTAGE);
    Integer lose = wholeNumber("losePercentage", losePercentage, 1, MAX_PERCENTAGE);
    if (gain == null && lose == null) {
      throw McpToolException.invalidArgument("gainPercentage", "gainPercentage or losePercentage is required");
    }
    Security security = requireAlertableSecurity(caller, idSecuritycurrency, utcToday);
    LocalDate lookback = utcToday.minusDays(period);
    Optional<Historyquote> reference = historyquotes
        .findFirstByIdSecuritycurrencyAndDateLessThanEqualOrderByDateDesc(security.getIdSecuritycurrency(), lookback);
    if (reference.isEmpty() || reference.get().getClose() == 0.0) {
      throw new McpToolException(McpErrorCode.DOMAIN_ERROR, "gt.mcp.alert.no.reference", lookback.toString());
    }
    Map<String, String> params = new LinkedHashMap<>();
    putIfSet(params, "daysInPeriod", period);
    putIfSet(params, "gainPercentage", gain);
    putIfSet(params, "losePercentage", lose);
    Saved saved = findOrCreate(caller, user, security,
        AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_PERIOD_PRICE_GAIN_LOSE_PERCENT,
        PeriodPriceGainLosePercentAlert.class,
        existing -> Objects.equals(existing.getDaysInPeriod(), period)
            && Objects.equals(existing.getGainPercentage(), gain)
            && Objects.equals(existing.getLosePercentage(), lose),
        params, notifyOnce, reactivate);
    double referenceClose = reference.get().getClose();
    Double price = security.getSLast();
    Double change = price == null ? null : (price - referenceClose) / referenceClose * 100.0;
    boolean reached = change != null
        && ((gain != null && change >= gain) || (lose != null && change <= -lose));
    return new PriceChangeAlert(state(caller, saved.strategy(), security), outcome(caller, saved), period, gain, lose,
        reference.get().getDate(), referenceClose,
        change == null ? null : DataBusinessHelper.roundPercentage(change), reached);
  }

  // ---------------------------------------------------------------------------------------------------------------
  // list_alerts
  // ---------------------------------------------------------------------------------------------------------------

  /**
   * The standalone alerts of the three types of the home tenant, sorted by security name, type and id. Works with the
   * alert feature switched off; a configuration that can no longer be read is listed without parameters.
   */
  @Transactional(readOnly = true)
  public AlertList listAlerts(McpCaller caller, Integer idSecuritycurrency, String type, Integer limit,
      Integer offset) {
    if (type != null && !type.isBlank()) {
      McpReadToolService.requireOneOf("type", type.trim(), TYPES);
    }
    String wantedType = type == null || type.isBlank() ? null : type.trim();
    McpReadToolService.PageRequest pageRequest = McpReadToolService.pageRequest(limit, offset);
    Map<Integer, Security> nodes = new HashMap<>();
    for (AlgoSecurity node : algoSecurities.findByIdTenantAndIdAlgoSecurityParentIsNull(caller.idTenant())) {
      if (node.getSecurity() != null && (idSecuritycurrency == null
          || idSecuritycurrency.equals(node.getSecurity().getIdSecuritycurrency()))) {
        nodes.put(node.getIdAlgoAssetclassSecurity(), node.getSecurity());
      }
    }
    List<AlertItem> rows = new ArrayList<>();
    if (!nodes.isEmpty()) {
      for (AlgoStrategy strategy : strategies
          .findByIdTenantAndIdAlgoAssetclassSecurityInOrderByIdAlgoRuleStrategy(caller.idTenant(), nodes.keySet())) {
        String name = TYPE_NAMES.get(strategy.getAlgoStrategyImplementations());
        if (name != null && (wantedType == null || wantedType.equals(name))) {
          rows.add(toItem(caller, strategy, nodes.get(strategy.getIdAlgoAssetclassSecurity())));
        }
      }
    }
    rows.sort(Comparator
        .comparing((AlertItem i) -> i.alert().security().name(), Comparator.nullsLast(String::compareToIgnoreCase))
        .thenComparing(i -> TYPES.indexOf(i.alert().type())).thenComparing(i -> i.alert().idAlgoStrategy()));
    return new AlertList(pageRequest.slice(rows), pageRequest.page(rows.size(), "security,type,idAlgoStrategy"));
  }

  private AlertItem toItem(McpCaller caller, AlgoStrategy strategy, Security security) {
    AlertState state = state(caller, strategy, security);
    try {
      switch (strategy.getAlgoStrategyImplementations()) {
      case AS_OBSERVED_SECURITY_ABSOLUTE_PRICE -> {
        AbsoluteValuePriceAlert c = AlertConfigAdapter.read(strategy, AbsoluteValuePriceAlert.class);
        Double lower = c == null ? null : c.getLowerValue();
        Double upper = c == null ? null : c.getUpperValue();
        return new AlertItem(state, lower, upper, null, null, null, isBeyond(security.getSLast(), lower, upper));
      }
      case AS_HOLDING_TOP_GAIN_LOSE -> {
        HoldingGainLosePercentAlert c = AlertConfigAdapter.read(strategy, HoldingGainLosePercentAlert.class);
        return c == null ? new AlertItem(state, null, null, null, null, null, null)
            : new AlertItem(state, c.getLowerValue(), c.getUpperValue(), c.getGainPercentage(), c.getLosePercentage(),
                null, null);
      }
      default -> {
        PeriodPriceGainLosePercentAlert c = AlertConfigAdapter.read(strategy, PeriodPriceGainLosePercentAlert.class);
        return c == null ? new AlertItem(state, null, null, null, null, null, null)
            : new AlertItem(state, null, null, c.getGainPercentage(), c.getLosePercentage(), c.getDaysInPeriod(),
                null);
      }
      }
    } catch (ValidationException e) {
      return new AlertItem(state, null, null, null, null, null, null);
    }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // delete_alert
  // ---------------------------------------------------------------------------------------------------------------

  /**
   * Deletes one standalone alert of the three types of the home tenant. Any other id, including one that no longer
   * exists, is answered with NOT_OWNED and reveals nothing about it. The node stays, as when deleting in the user
   * interface.
   */
  @Transactional
  public AlertDeleted deleteAlert(McpCaller caller, Integer idAlgoStrategy) {
    User user = requireWritable();
    if (idAlgoStrategy == null) {
      throw McpToolException.invalidArgument("idAlgoStrategy", "is required");
    }
    AlgoStrategy strategy = strategies.findById(idAlgoStrategy)
        .filter(s -> caller.idTenant().equals(s.getIdTenant()))
        .filter(s -> TYPE_NAMES.containsKey(s.getAlgoStrategyImplementations()))
        .filter(s -> algoSecurities.existsByIdAlgoAssetclassSecurityAndIdTenantAndIdAlgoSecurityParentIsNull(
            s.getIdAlgoAssetclassSecurity(), caller.idTenant()))
        .orElseThrow(() -> McpToolException.notOwned("idAlgoStrategy"));
    dailyLimits.check(user, ENTITY_STRATEGY, 1);
    strategies.delEntityWithTenant(strategy.getIdAlgoRuleStrategy(), caller.idTenant());
    dailyLimits.log(user.getIdUser(), ENTITY_STRATEGY, OperationType.DELETE, 1);
    return new AlertDeleted(true, idAlgoStrategy);
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Common steps
  // ---------------------------------------------------------------------------------------------------------------

  /** A stored strategy and how the call got it. */
  private record Saved(AlgoStrategy strategy, boolean created, boolean reactivated) {
  }

  /**
   * Steps 1 and 2: the alert feature and the current write right of the home tenant. A token can outlive the write
   * right of its user, so its scope alone does not decide.
   */
  private User requireWritable() {
    if (!features.isAlert()) {
      throw new McpToolException(McpErrorCode.DOMAIN_ERROR, "gt.mcp.alert.feature.off");
    }
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    if (user.isHomeTenantReadOnly() || user.isTenantAccessReadOnly()) {
      throw new McpToolException(McpErrorCode.DOMAIN_ERROR, "gt.mcp.tenant.read.only");
    }
    return user;
  }

  /** Step 4: a security, not a currency pair, visible to the tenant and active on the UTC day. */
  private Security requireAlertableSecurity(McpCaller caller, Integer idSecuritycurrency, LocalDate utcToday) {
    if (idSecuritycurrency == null) {
      throw McpToolException.invalidArgument("idSecuritycurrency", "is required");
    }
    if (currencypairs.existsById(idSecuritycurrency)) {
      throw new McpToolException(McpErrorCode.INVALID_ARGUMENT, "algo.alert.currencypair.not.supported");
    }
    Security security = instrumentAccess.requireVisibleSecurity(caller, idSecuritycurrency, "idSecuritycurrency");
    if ((security.getActiveFromDate() != null && security.getActiveFromDate().isAfter(utcToday))
        || (security.getActiveToDate() != null && security.getActiveToDate().isBefore(utcToday))) {
      throw new McpToolException(McpErrorCode.DOMAIN_ERROR, "gt.mcp.alert.security.inactive", security.getName());
    }
    return security;
  }

  /**
   * Steps 6 to 8: lock the tenant, return an identical alert or create a new one. The create tools run with READ
   * COMMITTED: under REPEATABLE READ the snapshot is taken by the first read, before the lock, and a call that waited for
   * the lock would not see the alert the other call has just committed.
   *
   * <p>
   * Identity compares every field of the model as {@link AlertConfigAdapter#read} reads it, so flat parameters and an
   * older JSON configuration mean the same; notifyOnce is not part of it and an existing alert keeps its own value.
   * </p>
   */
  private <T> Saved findOrCreate(McpCaller caller, User user, Security security, AlgoStrategyImplementationType type,
      Class<T> modelClass, Function<T, Boolean> identical, Map<String, String> params, Boolean notifyOnce,
      Boolean reactivate) throws Exception {
    tenants.lockMonitoringTenant(caller.idTenant()).orElseThrow();
    AlgoSecurity node = algoSecurities.findBySecurity_idSecuritycurrencyAndIdTenantAndIdAlgoSecurityParentIsNull(
        security.getIdSecuritycurrency(), caller.idTenant());
    if (node != null) {
      Optional<AlgoStrategy> existing = strategies
          .findByIdAlgoAssetclassSecurityAndIdTenant(node.getIdAlgoAssetclassSecurity(), caller.idTenant()).stream()
          .filter(s -> s.getAlgoStrategyImplementations() == type && matches(s, modelClass, identical))
          .min(Comparator.comparing(AlgoStrategy::getIdAlgoRuleStrategy));
      if (existing.isPresent()) {
        return existing(user, existing.get(), Boolean.TRUE.equals(reactivate));
      }
    }
    dailyLimits.check(user, ENTITY_STRATEGY, 1);
    if (node == null) {
      dailyLimits.check(user, ENTITY_SECURITY, 1);
      node = algoSecurities.getAlgoSecurityStrategyImplTypeByIdSecuritycurrency(security.getIdSecuritycurrency())
          .algoSecurity;
      dailyLimits.log(user.getIdUser(), ENTITY_SECURITY, OperationType.ADD, 1);
    }
    AlgoStrategy strategy = new AlgoStrategy();
    strategy.setIdAlgoAssetclassSecurity(node.getIdAlgoAssetclassSecurity());
    strategy.setIdTenant(caller.idTenant());
    strategy.setAlgoStrategyImplementations(type);
    strategy.setNotifyOnce(notifyOnce == null || notifyOnce);
    Map<String, AlgoRuleStrategyParam> paramMap = new HashMap<>();
    params.forEach((name, value) -> {
      AlgoRuleStrategyParam param = new AlgoRuleStrategyParam();
      param.setParamValue(value);
      paramMap.put(name, param);
    });
    strategy.setAlgoRuleStrategyParamMap(paramMap);
    AlgoStrategy saved = strategies.saveOnlyAttributes(strategy, null,
        Set.of(PropertyAlwaysUpdatable.class, PropertyOnlyCreation.class));
    dailyLimits.log(user.getIdUser(), ENTITY_STRATEGY, OperationType.ADD, 1);
    return new Saved(saved, true, false);
  }

  private Saved existing(User user, AlgoStrategy strategy, boolean reactivate) {
    if (strategy.isAlertEnabled() || !reactivate) {
      return new Saved(strategy, false, false);
    }
    dailyLimits.check(user, ENTITY_STRATEGY, 1);
    AlgoStrategy armed = monitoring.setAlertEnabled(strategy.getIdAlgoRuleStrategy(), true);
    dailyLimits.log(user.getIdUser(), ENTITY_STRATEGY, OperationType.UPDATE, 1);
    return new Saved(armed, false, true);
  }

  private static <T> boolean matches(AlgoStrategy strategy, Class<T> modelClass, Function<T, Boolean> identical) {
    try {
      T model = AlertConfigAdapter.read(strategy, modelClass);
      return model != null && identical.apply(model);
    } catch (ValidationException e) {
      // A stored configuration the evaluation cannot use either is never the alert the user asks for
      return false;
    }
  }

  private AlertState state(McpCaller caller, AlgoStrategy strategy, Security security) {
    return new AlertState(strategy.getIdAlgoRuleStrategy(), TYPE_NAMES.get(strategy.getAlgoStrategyImplementations()),
        strategy.isAlertEnabled(), strategy.isNotifyOnce(), strategy.getNotifiedOnceAt(),
        McpReadToolService.toInstrumentItem(caller, security), security.getSLast(), security.getSTimestamp(),
        security.getIdConnectorIntra() != null || security.isDerivedInstrument());
  }

  private AlertOutcome outcome(McpCaller caller, Saved saved) {
    return new AlertOutcome(saved.created(), saved.reactivated(), delivery.previewNotification(caller.idTenant()));
  }

  private static boolean isBeyond(Double price, Double lower, Double upper) {
    return price != null && ((lower != null && price < lower) || (upper != null && price > upper));
  }

  private static void requireNonNegative(String parameter, Double value) {
    if (value != null && (!Double.isFinite(value) || value < 0)) {
      throw McpToolException.invalidArgument(parameter, "a price of 0 or more is required");
    }
  }

  /**
   * A whole number within bounds. The parameter is a JSON number, because an integer parameter would fail in the MCP
   * SDK before the tool could explain anything; a fraction is refused, never rounded.
   */
  static Integer wholeNumber(String parameter, Double value, int min, int max) {
    if (value == null) {
      return null;
    }
    if (!Double.isFinite(value) || value != Math.rint(value)) {
      throw new McpToolException(McpErrorCode.INVALID_ARGUMENT, "gt.mcp.alert.whole.number", parameter)
          .with("parameter", parameter);
    }
    if (value < min || value > max) {
      throw McpToolException.invalidArgument(parameter, "between " + min + " and " + max);
    }
    return value.intValue();
  }

  private static void putIfSet(Map<String, String> params, String name, Object value) {
    if (value != null) {
      params.put(name, String.valueOf(value));
    }
  }
}
