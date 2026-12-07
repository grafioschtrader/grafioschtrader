package grafiosch.repository;

import java.util.List;

import grafiosch.common.PropertyStringParser;
import grafiosch.common.PublicBaseUrl;
import grafiosch.dto.PasswordRegexProperties;
import grafiosch.dto.TenantLimit;
import grafiosch.dto.ValueKeyHtmlSelectOptions;
import grafiosch.entities.Globalparameters;
import jakarta.persistence.EntityManager;

public interface GlobalparametersJpaRepositoryCustom {

  PublicBaseUrl getPublicBaseUrl();

  EntityManager getEntityManager();

  /**
   * How many days of background task history are kept. Uses GLOB_KEY_TASK_DATA_DAYS_PRESERVE with default fallback to
   * DEFAULT_TASK_DATA_DAYS_PRESERVE (10 days).
   *
   * @return the number of days to preserve task data history
   */
  int getTaskDataDaysPreserve();

  /**
   * Retrieves the configured caps and the current usage for a set of limit message keys, for the screens that warn a
   * user before they run into a cap.
   *
   * <p>
   * A message key such as {@code MAX_CASH_ACCOUNT} is looked up in the limit key registry, which carries it explicitly
   * because it cannot be derived from the entity name. The cap comes from the limit resolver and the usage from the
   * key's counter, so a per-role or per-user override is reflected here as well.
   * </p>
   *
   * @param msgKeys message keys of registered MAX limit keys
   * @return one entry per message key, with the resolved cap and the current usage of the authenticated user
   * @throws IllegalArgumentException when a message key belongs to no registered limit key
   */
  List<TenantLimit> getMaxTenantLimitsByMsgKeys(List<String> msgKeys);

  /**
   * Gets the password validation regex properties from blob storage. Creates default configuration if not exists, using
   * STANDARD_PASSWORD_REGEX and localized error messages. Validates configuration completeness including regex syntax
   * and language coverage.
   *
   * @return the password regex configuration with validation rules and error messages
   * @throws Exception if blob properties cannot be parsed or are invalid
   */
  PasswordRegexProperties getPasswordRegexProperties() throws Exception;

  /**
   * Gets the JWT token expiration time in minutes. Uses GLOB_KEY_JWT_EXPIRATION_MINUTES with default fallback to 1440
   * minutes (24 hours).
   *
   * @return the JWT token expiration time in minutes
   */
  int getJWTExpirationMinutes();

  /**
   * Gets a list of countries formatted for HTML select box options. Uses ISO country codes and displays country names
   * in the authenticated user's locale. Results are sorted alphabetically by display name.
   *
   * @return list of country options with ISO codes as keys and localized names as values
   */
  List<ValueKeyHtmlSelectOptions> getCountriesForSelectBox();

  /**
   * Gets the alert notification bitmap configuration. Uses GLOB_KEY_ALERT_MAIL with default fallback to
   * Integer.MAX_VALUE (all alerts enabled).
   *
   * @return the alert bitmap value for email notification configuration
   */
  int getAlertBitmap();

  /**
   * Maximum number of violations against request limit before blocking the user. Uses GLOB_KEY_MAX_LIMIT_EXCEEDED_COUNT
   * with default fallback to 20 violations.
   *
   * @return the maximum limit exceeded count before user blocking
   */
  int getMaxLimitExceededCount();

  /**
   * Gets the maximum number of security breaches allowed before action is taken. Uses
   * GLOB_KEY_MAX_SECURITY_BREACH_COUNT with default fallback to 5 breaches.
   *
   * @return the maximum security breach count before enforcement action
   */
  int getMaxSecurityBreachCount();

  /**
   * Gets all available time zone IDs formatted for select boxes. Includes UTC offset information for each zone
   * calculated from current LocalDateTime. Results are sorted alphabetically by display value including offset.
   *
   * @return list of time zone options with zone IDs as keys and "ZoneId (UTC±offset)" as values
   */
  List<ValueKeyHtmlSelectOptions> getAllZoneIds();

  /**
   * Gets all supported locales formatted for select boxes. Filters available locales to the user interface languages of
   * the application ({@code g.languages}). Converts locale format from underscore to hyphen and limits to 5 characters
   * or less.
   *
   * @return list of locale options sorted alphabetically (e.g., "en-US", "de-DE")
   */
  List<ValueKeyHtmlSelectOptions> getSupportedLocales();

  Globalparameters saveGNetMyEntryID(Integer idGNet);

  Integer getGNetMyEntryID();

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
  boolean isGNetEnabled();

  /**
   * Whether the global parameter {@code g.webpush.use} allows Web Push; a missing row or value counts as enabled.
   */
  boolean isWebPushEnabled();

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
  boolean isGNetOperational();

  /**
   * Gets the global GTNet connection timeout in seconds. Uses GLOB_KEY_GTNET_CONNECTION_TIMEOUT with default fallback
   * to 30 seconds.
   *
   * @return the connection timeout in seconds
   */
  int getGNetConnectionTimeout();

  /**
   * Checks whether GTNet exchange logging is enabled.
   *
   * @return true if GTNet logging is enabled, false otherwise
   */
  boolean isGNetLogEnabled();

  /**
   * Checks whether users of this instance may see the nickname of other users. Uses GLOB_KEY_USER_NICKNAME_VISIBLE with
   * the default fallback 0.
   *
   * @return true if the nickname is visible to every user, false if only the user id is shown
   */
  boolean isUserNicknameVisible();

  /**
   * Gets the GTNet log aggregation configuration.
   *
   * @return PropertyStringParser with D, W, M, Y aggregation threshold values
   */
  PropertyStringParser getGNetLogAggregationConfig();

  /**
   * Gets the GTNet message deletion retention configuration.
   *
   * @return PropertyStringParser with retention day values per message group key
   */
  PropertyStringParser getGNetMessageDeletionConfig();

  Globalparameters saveOnlyAttributes(Globalparameters globalparameters) throws Exception;

}
