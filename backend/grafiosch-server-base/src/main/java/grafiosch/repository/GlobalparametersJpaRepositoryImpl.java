package grafiosch.repository;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.security.core.context.SecurityContextHolder;

import grafiosch.BaseConstants;
import grafiosch.GlobalParamKeyBaseDefault;
import grafiosch.common.GlobalparameterListRegistry;
import grafiosch.common.PropertyStringParser;
import grafiosch.common.PublicBaseUrl;
import grafiosch.common.UiLanguages;
import grafiosch.common.UserAccessHelper;
import grafiosch.config.BaseFeatureConfig;
import grafiosch.dto.IPropertiesSelfCheck;
import grafiosch.dto.InputRule;
import grafiosch.dto.PasswordRegexProperties;
import grafiosch.dto.TenantLimit;
import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafiosch.entities.Globalparameters;
import grafiosch.entities.User;
import grafiosch.limit.LimitKeyRegistration;
import grafiosch.limit.LimitKeyRegistry;
import grafiosch.service.EntityLimitService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Implementation of custom global parameters repository operations. Provides access to system-wide configuration
 * parameters with database storage, caching mechanisms, and blob-based property validation. Handles
 * internationalization support and admin-only modifications.
 */
public class GlobalparametersJpaRepositoryImpl implements GlobalparametersJpaRepositoryCustom {
  @Override
  public PublicBaseUrl getPublicBaseUrl() {
    return PublicBaseUrl
        .parse(globalparametersJpaRepository.findById(GlobalParamKeyBaseDefault.GLOB_KEY_PUBLIC_BASE_URL)
            .map(Globalparameters::getPropertyString).orElse(null));
  }

  final static public Map<String, Class<?>> propertiesClassMap = new HashMap<>();
  static {
    propertiesClassMap.put(GlobalParamKeyBaseDefault.GLOB_KEY_PASSWORT_REGEX, PasswordRegexProperties.class);
  }

  @PersistenceContext
  private EntityManager entityManager;

  @Autowired
  private GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  private MessageSource messages;

  @Autowired
  private BaseFeatureConfig baseFeatureConfig;

  @Autowired
  private EntityLimitService entityLimitService;

  @Override
  public EntityManager getEntityManager() {
    return entityManager;
  }

  @Override
  public int getTaskDataDaysPreserve() {
    return globalparametersJpaRepository.findById(GlobalParamKeyBaseDefault.GLOB_KEY_TASK_DATA_DAYS_PRESERVE)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyBaseDefault.DEFAULT_TASK_DATA_DAYS_PRESERVE);
  }

  @Override
  public List<TenantLimit> getMaxTenantLimitsByMsgKeys(List<String> msgKeys) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    return msgKeys.stream().map(msgKey -> {
      LimitKeyRegistration registration = LimitKeyRegistry.findByMsgKey(msgKey)
          .orElseThrow(() -> new IllegalArgumentException("No registered limit key for message key: " + msgKey));
      // An unlimited key is reported with Integer.MAX_VALUE: the contract is an int and the consumers compare
      // "actual >= limit", so this keeps an unconfigured key from reading as a cap of zero.
      int limit = entityLimitService.resolve(user, registration.limitKey()).orElse(Integer.MAX_VALUE);
      return new TenantLimit(msgKey, limit, entityLimitService.count(user, registration.limitKey(), null),
          registration.entityClass().getSimpleName());
    }).toList();
  }

  @Override
  public int getAlertBitmap() {
    return globalparametersJpaRepository.findById(GlobalParamKeyBaseDefault.GLOB_KEY_ALERT_MAIL)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyBaseDefault.DEFAULT_ALERT_MAIL);
  }

  @Override
  public int getMaxLimitExceededCount() {
    return globalparametersJpaRepository.findById(BaseConstants.GLOB_KEY_MAX_LIMIT_EXCEEDED_COUNT)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyBaseDefault.DEFAULT_MAX_LIMIT_EXCEEDED_COUNT);
  }

  @Override
  public int getJWTExpirationMinutes() {
    return globalparametersJpaRepository.findById(GlobalParamKeyBaseDefault.GLOB_KEY_JWT_EXPIRATION_MINUTES)
        .map(Globalparameters::getPropertyInt)
        .orElse(GlobalParamKeyBaseDefault.DEFAULT_GLOB_KEY_JWT_EXPIRATION_MINUTES);
  }

  @Override
  public Integer getGNetMyEntryID() {
    return globalparametersJpaRepository.findById(GlobalParamKeyBaseDefault.GLOB_KEY_GTNET_MY_ENTRY_ID)
        .map(Globalparameters::getPropertyInt).orElse(null);
  }

  /**
   * Checks whether GTNet functionality is enabled.
   *
   * Two gates must both pass. First the deployment-level property {@code g.use.gtnet} (default true), which can be set
   * to false as a launch argument to switch GTNet off for a single run without touching the database. Second the global
   * parameter 'g.gnet.use', which is enabled when it has a non-zero property_int value; if the parameter is not
   * configured in the database, the default value (disabled) applies.
   *
   * @return true if GTNet is enabled, false otherwise
   */
  @Override
  public boolean isGNetEnabled() {
    return baseFeatureConfig.isGtnet() && globalparametersJpaRepository
        .findById(GlobalParamKeyBaseDefault.GLOB_KEY_GTNET_USE).flatMap(g -> Optional.ofNullable(g.getPropertyInt()))
        .orElse(GlobalParamKeyBaseDefault.DEFAULT_GTNET_USE) != 0;
  }

  @Override
  public boolean isWebPushEnabled() {
    return globalparametersJpaRepository.findById(GlobalParamKeyBaseDefault.GLOB_KEY_WEBPUSH_USE)
        .flatMap(g -> Optional.ofNullable(g.getPropertyInt()))
        .orElse(GlobalParamKeyBaseDefault.DEFAULT_WEBPUSH_USE) != 0;
  }

  /**
   * Checks whether GTNet is not only enabled but also operable on this instance.
   *
   * In addition to {@link #isGNetEnabled()} the global parameter 'g.gnet.my.entry.id' must name this instance's own
   * GTNet entry. Without it no message can be sent, addressed or attributed, so every GTNet background task would have
   * nothing to do. Prefer this over {@link #isGNetEnabled()} wherever a GTNet background task is queued or executed, so
   * that no task data change is written for an instance that has not completed its GTNet setup.
   *
   * @return true if GTNet is enabled and this instance has its own GTNet entry configured
   */
  @Override
  public boolean isGNetOperational() {
    return isGNetEnabled() && getGNetMyEntryID() != null;
  }

  @Override
  public int getGNetConnectionTimeout() {
    return globalparametersJpaRepository.findById(GlobalParamKeyBaseDefault.GLOB_KEY_GTNET_CONNECTION_TIMEOUT)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyBaseDefault.DEFAULT_GTNET_CONNECTION_TIMEOUT);
  }

  @Override
  public boolean isGNetLogEnabled() {
    return globalparametersJpaRepository.findById(GlobalParamKeyBaseDefault.GLOB_KEY_GTNET_USE_LOG)
        .flatMap(g -> Optional.ofNullable(g.getPropertyInt()))
        .orElse(GlobalParamKeyBaseDefault.DEFAULT_GTNET_USE_LOG) != 0;
  }

  @Override
  public boolean isUserNicknameVisible() {
    return globalparametersJpaRepository.findById(GlobalParamKeyBaseDefault.GLOB_KEY_USER_NICKNAME_VISIBLE)
        .flatMap(g -> Optional.ofNullable(g.getPropertyInt()))
        .orElse(GlobalParamKeyBaseDefault.DEFAULT_USER_NICKNAME_VISIBLE) != 0;
  }

  @Override
  public PropertyStringParser getGNetLogAggregationConfig() {
    return PropertyStringParser.parse(globalparametersJpaRepository
        .findById(GlobalParamKeyBaseDefault.GLOB_KEY_GTNET_LOG_AGGREGATE_DAYS).map(Globalparameters::getPropertyString)
        .orElse(GlobalParamKeyBaseDefault.DEFAULT_GTNET_LOG_AGGREGATE_DAYS));
  }

  @Override
  public PropertyStringParser getGNetMessageDeletionConfig() {
    return PropertyStringParser
        .parse(globalparametersJpaRepository.findById(GlobalParamKeyBaseDefault.GLOB_KEY_GTNET_DEL_MESSAGE_RECV)
            .map(Globalparameters::getPropertyString).orElse(GlobalParamKeyBaseDefault.DEFAULT_GTNET_DEL_MESSAGE_RECV));
  }

  @Override
  public int getMaxSecurityBreachCount() {
    return globalparametersJpaRepository.findById(BaseConstants.GLOB_KEY_MAX_SECURITY_BREACH_COUNT)
        .map(Globalparameters::getPropertyInt).orElse(GlobalParamKeyBaseDefault.DEFAULT_MAX_SECURITY_BREACH_COUNT);
  }

  @Override
  public List<ValueKeyHtmlSelectOptions> getCountriesForSelectBox() {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    String[] locales = Locale.getISOCountries();
    List<ValueKeyHtmlSelectOptions> valueKeyHtmlSelectOptions = new ArrayList<>();
    Locale userLocale = user.createAndGetJavaLocale();
    for (String countryCode : locales) {
      Locale obj = Locale.of("", countryCode);
      valueKeyHtmlSelectOptions.add(new ValueKeyHtmlSelectOptions(obj.getCountry(), obj.getDisplayCountry(userLocale)));
    }
    Collections.sort(valueKeyHtmlSelectOptions);
    return valueKeyHtmlSelectOptions;
  }

  @Override
  public List<ValueKeyHtmlSelectOptions> getAllZoneIds() {
    final List<ValueKeyHtmlSelectOptions> dropdownValues = new ArrayList<>();
    final LocalDateTime dt = LocalDateTime.now();

    for (final String zoneId : ZoneId.getAvailableZoneIds()) {
      final ZoneId zone = ZoneId.of(zoneId);
      final ZonedDateTime zdt = dt.atZone(zone);
      final ZoneOffset zos = zdt.getOffset();
      final String offset = zos.getId().replaceAll("Z", "+00:00");
      dropdownValues.add(new ValueKeyHtmlSelectOptions(zone.toString(), zone.toString() + " (UTC" + offset + ")"));
    }
    return dropdownValues.stream().sorted((zone1, zone2) -> zone1.value.compareTo(zone2.value))
        .collect(Collectors.toList());
  }

  @Override
  public List<ValueKeyHtmlSelectOptions> getSupportedLocales() {
    final List<ValueKeyHtmlSelectOptions> dropdownValues = new ArrayList<>();
    for (final Locale loc : Locale.getAvailableLocales()) {
      if (UiLanguages.isSupported(loc.getLanguage())) {
        final String localeString = loc.toString().replace("_", "-");
        if (localeString.length() <= 5) {
          dropdownValues.add(new ValueKeyHtmlSelectOptions(localeString, localeString));
        }
      }
    }
    return dropdownValues.stream().sorted((x, y) -> x.value.compareTo(y.value)).collect(Collectors.toList());
  }

  @Override
  public Globalparameters saveOnlyAttributes(Globalparameters updGp) throws Exception {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    if (UserAccessHelper.isAdmin(user)) {
      Optional<Globalparameters> existingGpOpt = globalparametersJpaRepository.findById(updGp.getPropertyName());
      if (existingGpOpt.isPresent()) {
        Globalparameters existingGp = existingGpOpt.get();
        checkBlobPropertyBeforeSave(updGp);
        validateListOptions(existingGp, updGp, user);
        validateInputRule(existingGp, updGp, user);
        existingGp.replaceExistingPropertyValue(updGp);
        existingGp = globalparametersJpaRepository.save(existingGp);
        return existingGp;
      }
    }
    throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
  }

  @Override
  public Globalparameters saveGNetMyEntryID(Integer idGNet) {
    Globalparameters gp = new Globalparameters(GlobalParamKeyBaseDefault.GLOB_KEY_GTNET_MY_ENTRY_ID);
    gp.setPropertyInt(idGNet);
    gp.setChangedBySystem(true);
    return globalparametersJpaRepository.save(gp);
  }

  /**
   * Validates blob properties before saving by deserializing and checking configuration objects. Uses
   * propertiesClassMap to determine the appropriate validation class for blob properties. Performs syntax validation
   * and completeness checks using the IPropertiesSelfCheck interface.
   *
   * @param updGp the global parameters entity containing blob property data to validate
   * @throws Exception if blob property validation fails, object instantiation fails, or localized error message
   *                   retrieval fails
   */
  private void checkBlobPropertyBeforeSave(Globalparameters updGp) throws Exception {
    if (updGp.getPropertyName().endsWith(BaseConstants.BLOB_PROPERTIES)) {
      Class<?> clazz = propertiesClassMap.get(updGp.getPropertyName());
      String errorMsg = updGp
          .checkBlobPropertyBeforeSave((IPropertiesSelfCheck) clazz.getDeclaredConstructor().newInstance());
      if (errorMsg != null) {
        final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
        throw new IllegalArgumentException(messages.getMessage(errorMsg, null, user.createAndGetJavaLocale()));
      }
    }
  }

  /**
   * Refuses a name that the parameter does not admit when its value is a comma-separated selection.
   *
   * @param existingGp the existing global parameter
   * @param updGp      the updated global parameter with the new selection
   * @param user       the current user for locale-specific error messages
   * @throws IllegalArgumentException if the selection is not valid, with a localized error message
   */
  private void validateListOptions(Globalparameters existingGp, Globalparameters updGp, User user) {
    List<ValueKeyHtmlSelectOptions> options = GlobalparameterListRegistry.getOptions(existingGp.getPropertyName());
    if (options != null && !GlobalparameterListRegistry.isValid(options, updGp.getPropertyString())) {
      String names = options.stream().map(option -> option.key).collect(Collectors.joining(", "));
      throw new IllegalArgumentException(
          messages.getMessage("g.input.rule.list.violation", new Object[] { names }, user.createAndGetJavaLocale()));
    }
  }

  /**
   * Validates property values against input rules defined in the existing global parameter. Parses the inputRule DSL
   * string and validates the updated property value (integer or string) accordingly.
   *
   * @param existingGp the existing global parameter containing the inputRule
   * @param updGp      the updated global parameter with new property value
   * @param user       the current user for locale-specific error messages
   * @throws IllegalArgumentException if validation fails with localized error message
   */
  private void validateInputRule(Globalparameters existingGp, Globalparameters updGp, User user) {
    if (existingGp.getInputRule() == null || existingGp.getInputRule().isBlank()) {
      return;
    }

    InputRule rule = InputRule.parse(existingGp.getInputRule());
    if (rule == null) {
      return;
    }

    String errorMsgKey = null;
    if (updGp.getPropertyInt() != null) {
      errorMsgKey = rule.validate(updGp.getPropertyInt());
    } else if (rule.isNumeric() && existingGp.hasNoValue()) {
      // A typeless row takes whatever type its first value has, so a numeric rule must keep a string out of it.
      errorMsgKey = "g.input.rule.number.required";
    } else if (updGp.getPropertyString() != null) {
      errorMsgKey = rule.validate(updGp.getPropertyString());
    }

    if (errorMsgKey != null) {
      String errorMsg = messages.getMessage(errorMsgKey, new Object[] { rule.getDescription() },
          user.createAndGetJavaLocale());
      throw new IllegalArgumentException(errorMsg);
    }
  }

  @Override
  public PasswordRegexProperties getPasswordRegexProperties() throws Exception {
    Optional<Globalparameters> globalparametersOpt = globalparametersJpaRepository
        .findById(GlobalParamKeyBaseDefault.GLOB_KEY_PASSWORT_REGEX);
    PasswordRegexProperties prp = new PasswordRegexProperties();
    if (globalparametersOpt.isEmpty()) {
      prp = new PasswordRegexProperties(BaseConstants.STANDARD_PASSWORD_REGEX,
          UiLanguages.codes().stream().collect(Collectors.toMap(lang -> lang,
              lang -> messages.getMessage("g.password.regex.default", null, Locale.of(lang)))),
          false);
      Globalparameters gp = new Globalparameters(GlobalParamKeyBaseDefault.GLOB_KEY_PASSWORT_REGEX);
      gp.transformClassIntoBlobPropertis(prp);
      globalparametersJpaRepository.save(gp);
    } else {
      prp = (PasswordRegexProperties) globalparametersOpt.get().transformBlobPropertiesIntoClass(prp);
    }

    return prp;
  }

}
