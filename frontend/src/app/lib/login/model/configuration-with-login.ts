/**
 * Base configuration data transfer object returned with successful login responses.
 *
 * <p>This interface contains comprehensive configuration information that frontend applications
 * need for proper operation after successful authentication. It provides essential metadata about
 * entities, field constraints, user preferences, authorization levels, and system configuration
 * that enables the client to operate correctly with the backend services.</p>
 */
export interface ConfigurationWithLogin {
  /**
   * Set of enabled features for controlling partially implemented functionality.
   * Certain functionality is only partially implemented and can be switched on or off
   * through feature configuration to control user access to incomplete features.
   */
  useFeatures: FeatureType[];

  /**
   * Whether GTNet exchange logging is globally enabled via the g.gnet.use.log parameter.
   */
  gnetLogEnabled: boolean;

  /**
   * Whether this instance shows the nickname of other users to every user (g.user.nickname.visible).
   * When false only the user id is shown and no nickname is requested.
   */
  userNicknameVisible: boolean;

  /**
   * List of entity names and their primary key field names.
   * The frontend may need to know the key field of individual information classes.
   */
  entityNameWithKeyNameList: EntityNameWithKeyName[];

  /**
   * Standard precision configuration for numeric field formatting.
   * Filled with the standard decimal places of numbers, see definition of "FID_*" constants.
   * This mapping provides formatting precision for various numeric fields throughout the application.
   */
  standardPrecision: { [typename: string]: number };

  /**
   * Map of field size constraints from application constants.
   * Return of all members with the prefix "FIELD_SIZE" from the BaseConstants class and its derived classes.
   */
  fieldSize: { [fieldSize: string]: number };

  standardTimeZone: string;

  /**
   * Flag indicating whether an entity's ownership of shared data should be visible.
   * For example, a bold font in the table view.
   */
  uiShowMyProperty: boolean;

  /**
   * The user's highest privilege role for authorization decisions.
   */
  mostPrivilegedRole: string;

  /**
   * Whether the user has read-only access to the tenant they log into (a managed client account). When true the
   * frontend hides create/update/delete actions. Refreshed on each tenant switch via the switch response.
   */
  tenantReadOnly: boolean;

  /**
   * Whether the user is a shared demo account, whose password is public. When true the frontend hides the functions the
   * backend refuses for such an account: password and nickname change, sign-in security, account deletion, creating
   * clients, sharing and access tokens.
   */
  demoAccount: boolean;

  /** The published release newer than the installed version; set only for the main administrator. */
  releaseUpdate?: ReleaseUpdate | null;

  /**
   * Current password policy compliance status.
   * Regular expression to check the password for the security aspect.
   * For example, minimum length of required characters.
   */
  passwordRegexOk: boolean;

  /**
   * Configuration for User-Defined Fields (UDF) functionality.
   * Contains comprehensive configuration for custom field support including which entities
   * support user-defined fields and the formatting rules for different UDF data types.
   */
  udfConfig: UDFConfig;
}

/**
 * A published release that is newer than the installed version.
 */
export interface ReleaseUpdate {
  /** Version of the release, without the leading V */
  version: string;
  /** Version the server runs */
  installedVersion: string;
  /** Public page with the release notes */
  url: string;
}

/**
 * Entity name and primary key field name pair.
 */
export interface EntityNameWithKeyName {
  /** The JPA entity name for database and API operations */
  entityName: string;
  /** The primary key field name for the entity */
  keyName: string;
}

/**
 * Configuration class for User-Defined Fields (UDF) functionality.
 *
 * <p>This interface encapsulates all configuration related to the application's User-Defined Fields
 * feature, including which entities support custom fields and the formatting rules for different
 * data types. This enables dynamic field management and customization capabilities throughout
 * the application.</p>
 */
export interface UDFConfig {
  /** Set of entity names that support User-Defined Fields */
  udfGeneralSupportedEntities: string[];
  /** Mapping of UDF data types to their formatting prefix and suffix rules */
  uDFPrefixSuffixMap: { [udfDatatype: string]: UDFPrefixSuffix };
}

/**
 * Prefix and suffix formatting configuration for User-Defined Fields.
 */
export interface UDFPrefixSuffix {
  /** Prefix formatting rule */
  prefix: number;
  /** Suffix formatting rule */
  suffix: number;
  /** Combined prefix and suffix formatting rule */
  together: number;
}

/**
 * Enum constants for feature types controlling partially implemented functionality.
 * Certain functionality is only partially implemented. Therefore, this should not be visible
 * in the frontend unless explicitly enabled.
 */
export enum FeatureType {
  /** Real-time data transmission. For example, the transmission of stock prices */
  WEBSOCKET,
  /** Algorithm for trading. For example, the automatic execution of a trading */
  ALGO,
  /**
   * Alarm for security and portfolio events. For example, if the price of a security
   * falls below a previously determined value.
   */
  ALERT,
  /**
   * GTNet peer-to-peer network for data sharing between Grafioschtrader instances.
   * Enables discovery of other instances, trust token exchange, data sharing negotiation,
   * and intraday price distribution.
   */
  GTNET,
  /**
   * Manage clients: a user (advisor) can create additional tenants with a read-only client login,
   * switch between the tenants they manage, and return to their own tenant. Library-level feature
   * (g.use.manageclient).
   */
  MANAGECLIENT,
  /** Personal dashboard, controlled by the library flag g.use.dashboard. */
  DASHBOARD,
  /** Personal access tokens for machine clients such as AI assistants; deployed and currently allowed. */
  ACCESSTOKEN,
  /** MCP server for AI assistants under /api/mcp: deployed (gt.use.mcp) and opened by the admin (gt.mcp.use). */
  MCP,
  /** Economic sectors of securities and the composition of funds. */
  SECTOR
}
