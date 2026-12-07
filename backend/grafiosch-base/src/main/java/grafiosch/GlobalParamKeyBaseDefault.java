package grafiosch;

/**
 * Global parameter keys and default values for system configuration and tenant regulations.
 *
 * <p>
 * This class defines configuration parameter keys and their default values used throughout the application for security
 * settings, rate limiting, email configuration, and tenant regulations. It centralizes global parameter management and
 * provides default values for various system limits and security policies to ensure system stability and prevent abuse.
 * The default values can be overwritten in the global parameter entity. The access key is also the parameter name and
 * the key for NLS messages.
 * </p>
 */
public class GlobalParamKeyBaseDefault {

  public static final String GLOB_KEY_PUBLIC_BASE_URL = BaseConstants.G_PREFIX + "public.base.url";

  /** Default JWT token expiration time in minutes (24 hours). */
  public static final int DEFAULT_GLOB_KEY_JWT_EXPIRATION_MINUTES = 1440;

  /** Default maximum allowed limit exceeded count before enforcement action. */
  public static final int DEFAULT_MAX_LIMIT_EXCEEDED_COUNT = 20;

  /** Default number of days to preserve task data before cleanup. */
  public static final int DEFAULT_TASK_DATA_DAYS_PRESERVE = 10;

  /** Default maximum allowed security breach count before enforcement action. */
  public static final int DEFAULT_MAX_SECURITY_BREACH_COUNT = 5;

  /** Default alert email bitmap value (all alerts enabled). */
  public static final int DEFAULT_ALERT_MAIL = Integer.MAX_VALUE;

  /** Access key for global parameters. Set expiration time for the JWT token in minutes. */
  public static final String GLOB_KEY_JWT_EXPIRATION_MINUTES = BaseConstants.G_PREFIX + "jwt.expiration.minutes";

  /** Access key for global parameters. Alert bitmap for sending email notifications. */
  public static final String GLOB_KEY_ALERT_MAIL = BaseConstants.G_PREFIX + "alert.mail.bitmap";

  /**
   * Access key for global parameters. Password regular expression properties stored as blob. A property of a blob of
   * global parameters is automatically converted to StandardCharsets.UTF_8 if the suffix matches BLOB_PROPERTIES.
   */
  public static final String GLOB_KEY_PASSWORT_REGEX = BaseConstants.G_PREFIX + "password.regex"
      + BaseConstants.BLOB_PROPERTIES;

  /** Access key for global parameters. Task data preservation period in days before cleanup. */
  public static final String GLOB_KEY_TASK_DATA_DAYS_PRESERVE = BaseConstants.G_PREFIX + "task.data.days.preserve";

  /**
   * Access key for global parameters. Decides whether every user of this instance sees the nickname of another user (1)
   * or only the user id (0). Without it a user without the admin role cannot tell who created shared data.
   */
  public static final String GLOB_KEY_USER_NICKNAME_VISIBLE = BaseConstants.G_PREFIX + "user.nickname.visible";
  /** Default: the nickname stays hidden, only the user id is shown. */
  public static final int DEFAULT_USER_NICKNAME_VISIBLE = 0;

  /** The idGNet for this Server in GTNet */
  public static final String GNET = BaseConstants.G_PREFIX + "gnet.";
  public static final String GLOB_KEY_GTNET_MY_ENTRY_ID = GNET + "my.entry.id";

  /** Flag to enable/disable GTNet functionality. 0 = disabled, non-zero = enabled. */
  public static final String GLOB_KEY_GTNET_USE = GNET + "use";
  /** Default value for GTNet enabled flag (disabled by default). */
  public static final int DEFAULT_GTNET_USE = 0;

  /**
   * Switch of the Web Push notifications. 0 stops all sending while the subscriptions of the devices are kept; any other
   * value, and a missing row, allows sending when the remaining preconditions hold.
   */
  public static final String GLOB_KEY_WEBPUSH_USE = BaseConstants.G_PREFIX + "webpush.use";
  /** Default of the Web Push switch (enabled). */
  public static final int DEFAULT_WEBPUSH_USE = 1;

  /** Flag to enable/disable GTNet exchange logging. 0 = disabled, non-zero = enabled. */
  public static final String GLOB_KEY_GTNET_USE_LOG = GNET + "use.log";
  /** Default value for GTNet logging enabled flag (disabled by default). */
  public static final int DEFAULT_GTNET_USE_LOG = 0;

  /** TCP connection timeout in seconds for GTNet peer communication. Used as fallback when per-peer timeout is null. */
  public static final String GLOB_KEY_GTNET_CONNECTION_TIMEOUT = GNET + "connection.timeout";
  /** Default GTNet connection timeout: 30 seconds. */
  public static final int DEFAULT_GTNET_CONNECTION_TIMEOUT = 30;

  /** GTNet message deletion retention (PropertyString: KEY=days pairs, range 1-10). */
  public static final String GLOB_KEY_GTNET_DEL_MESSAGE_RECV = GNET + "del.message.recv";
  /** Default retention: LP=1 day, HP=5 days, SL=5 days, SS=10 days. */
  public static final String DEFAULT_GTNET_DEL_MESSAGE_RECV = "LP=1,HP=5,SL=5,SS=10";
  /** GTNet log aggregation days (PropertyString: D=days,W=days,M=days,Y=days). */
  public static final String GLOB_KEY_GTNET_LOG_AGGREGATE_DAYS = GNET + "log.aggregate.days";
  /**
   * Default aggregation: D=1 (daily after 1 day), W=7 (weekly after 7 days), M=30 (monthly after 30 days), Y=365
   * (yearly after 365 days).
   */
  public static final String DEFAULT_GTNET_LOG_AGGREGATE_DAYS = "D=1,W=7,M=30,Y=365";

}
