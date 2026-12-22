import { BaseID } from '../../entities/base.id';
import { MessageComType } from '../../mail/model/mail.send.recv';
import { BaseParam } from '../../entities/base.param';
import { GNetServerOnlineStatusTypes } from './gnet.server.online.status.types';

export { GNetServerOnlineStatusTypes };

// Re-exported for the components that import the kind type together with the GTNet models.
export { GNetExchangeKindType } from './gnet-exchange-kind.type';

/**
 * Metadata about an exchange kind type, provided by the backend.
 * Allows the frontend to dynamically build entity kind lists without hardcoding enum values.
 */
export interface ExchangeKindTypeInfo {
  name: string;
  value: number;
  supportsPush: boolean;
  syncable: boolean;
  /** Whether a peer needs an accepted data request before its dataset queries of this kind are answered. */
  requiresGrant: boolean;
  /** Whether only an administrator opens this kind; accepting a data request never does. */
  opensOnlyManually: boolean;
}

/**
 * Defines the acceptance modes for incoming GTNet data exchange requests.
 * AC_CLOSED: No requests accepted, data exchange disabled
 * AC_OPEN: Accepts incoming requests, provides data to remote instances
 * AC_PUSH_OPEN: Accepts requests AND actively receives pushed updates (for both LAST_PRICE and HISTORICAL_PRICES)
 */
export enum AcceptRequestTypes {
  AC_CLOSED = 0,
  AC_OPEN = 1,
  AC_PUSH_OPEN = 2
}

/**
 * Defines logging levels for GTNet exchange operations, separate for supplier and consumer roles.
 * SCL_OFF: Logging is disabled for this role.
 * SCL_OVERVIEW: Exchange statistics are recorded to GNetExchangeLog.
 */
export enum SupplierConsumerLogTypes {
  SCL_OFF = 0,
  SCL_OVERVIEW = 1
}

/**
 * Represents a data type configuration for a specific GTNet connection.
 * Each GTNet can have multiple GNetEntity entries (one per data type).
 */
export interface GNetEntity {
  idGNetEntity?: number;
  idGNet?: number;
  entityKind: number | string;
  serverState: GNetServerStateTypes;
  acceptRequest: AcceptRequestTypes | string;
  /**
   * Maximum number of instruments (securities or currency pairs) that can be transferred in a single request.
   * For example, 300 for LAST_PRICE means a maximum of 300 instruments per request.
   */
  maxLimit?: number;
  gnetConfigEntity?: GNetConfigEntity;
}

/**
 * Entity-specific configuration for exchange settings, logging, and consumer usage.
 * Primary key is shared with GNetEntity (idGNetEntity).
 */
export interface GNetConfigEntity {
  idGNetEntity: number;
  exchange: boolean;
  supplierLog: SupplierConsumerLogTypes | string;
  consumerLog: SupplierConsumerLogTypes | string;
  consumerUsage: number;
}

/**
 * GTNet configuration containing connection settings and token presence indicators.
 * Created after a successful handshake with a remote GT instance.
 * Primary key is shared with GTNet (idGNet).
 */
export interface GNetConfig {
  idGNet: number;
  dailyRequestLimitCount?: number;
  dailyRequestLimitRemoteCount?: number;
  dailyRequestLimitDate?: string;
  authorizedRemoteEntry?: boolean;
  /**
   * Counter that tracks the number of request violations from this remote domain.
   * Incremented when the remote sends a request that exceeds the configured max_limit.
   */
  requestViolationCount?: number;
  /** Whether the remote is allowed to receive our server list. Set via GT_NET_UPDATE_SERVERLIST_ACCEPT_S. */
  serverlistAccessGranted?: boolean;
  /** Timestamp of the last successful supplier detail update from the exchange sync job. */
  supplierLastUpdate?: string;
  /** TCP connection timeout in seconds for this peer (5-40). Null = use global default. */
  connectionTimeout?: number;
}

export class GNet implements BaseID {
  idGNet?: number;
  domainRemoteName: string | null = null;
  timeZone: string | null = null;
  spreadCapability = true;
  dailyRequestLimit: number | null = null;
  serverBusy = false;
  serverOnline: number | GNetServerOnlineStatusTypes = GNetServerOnlineStatusTypes.SOS_UNKNOWN;
  /** Announced day this peer goes out of operation, null when no discontinuation is pending. */
  closeStartDate: string | null = null;
  allowServerCreation = false;
  // Collection of entity-specific configurations
  gnetEntities: GNetEntity[] = [];
  // Connection configuration with token presence indicators
  gnetConfig: GNetConfig | null = null;

  getId(): number | undefined {
    return this.idGNet;
  }
}

export class MsgRequest {
  public gnetMessageParamMap?: Record<string, BaseParam>;
  public waitDaysApply: number | null = null;
  /**
   * ID of the original message being cancelled. Only used for cancellation messages
   * (GT_NET_MAINTENANCE_CANCEL_ALL_C, GT_NET_OPERATION_DISCONTINUED_CANCEL_ALL_C).
   */
  public idOriginalMessage: number | null = null;
  /**
   * Visibility level for admin messages. Controls who can see the message:
   * ALL_USERS = visible to everyone, ADMIN_ONLY = visible only to administrators.
   */
  public visibility: string | null = null;

  constructor(
    public idGNetTargetDomain: number | null,
    public replyTo: number | null,
    public messageCode: MessageComType | string,
    public message: string | null
  ) {}
}

export interface GNetWithMessages {
  gnetList: GNet[];
  /** Message count per idGNet - used to determine if expander should show */
  gnetMessageCountMap: { [key: number]: number };
  /** Outgoing pending replies grouped by idGNet - used for "Answer expected" column */
  outgoingPendingReplies: { [key: number]: number[] };
  /** Incoming pending replies grouped by idGNet - used for "To be answered" column */
  incomingPendingReplies: { [key: number]: number[] };
  gnetMyEntryId: number;
  /**
   * ID of an open GT_NET_OPERATION_DISCONTINUED_ALL_C message if one exists.
   * Only one such message can be open at a time per instance.
   */
  idOpenDiscontinuedMessage: number;
  /**
   * ID of an open GT_NET_MAINTENANCE_ALL_C message if one exists, the earliest when there are several.
   * An open maintenance message has toDateTime in the future and has not been cancelled. Several windows may be
   * announced at once, so this does not gate the announcement option.
   */
  idOpenMaintenanceMessage: number;
  /** Number of announced maintenance windows per idGNet - lets the panel header show its count unopened. */
  gnetMaintenanceWindowCountMap: { [key: number]: number };
  /** Administrator-only delivery-attempt count per source idGNet. */
  gnetMessageAttemptCountMap: { [key: number]: number };
  /** Metadata about all registered exchange kind types from the backend. */
  exchangeKindTypes: ExchangeKindTypeInfo[];
}

export enum GNetServerStateTypes {
  SS_NONE = 0,
  SS_OPEN = 1,
  SS_CLOSED = 2,
  SS_MAINTENANCE = 3
}

/**
 * One announced maintenance window of a remote GTNet instance. While the current time lies inside a window the remote
 * is not contacted.
 */
export interface GNetMaintenanceWindow {
  idGNetMaintenanceWindow: number;
  idGNet: number;
  /** The received announcement this window was read from. */
  idGNetMessage: number;
  fromDateTime: string;
  toDateTime: string;
}

/**
 * Represents a detail entry for what entity kinds a supplier offers.
 */
export interface GNetSupplierDetail {
  idGNetSupplierDetail: number;
  idGNet: number;
  idEntity: number;
  entityKind: number;
}

export interface GNetCallParam {
  gnet: GNet | null;
  isMyEntry: boolean;
  exchangeKindTypes: ExchangeKindTypeInfo[];
}
