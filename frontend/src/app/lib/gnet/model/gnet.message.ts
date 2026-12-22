import { ClassDescriptorInputAndShow } from '../../dynamicfield/field.descriptor.input.and.show';
import { BaseParam } from '../../entities/base.param';
import { AcceptRequestTypes, ExchangeKindTypeInfo, GNet, GNetEntity } from './gnet';

export class GNetMessage {
  idGNetMessage?: number;
  idGNet: number | null = null;
  timestamp?: number;
  sendRecv: SendReceivedType | string | null = null;
  replyTo: number | null = null;
  messageCode: GTNetMessageCodeType | string | null = null;
  gnetMessageParamMap?: Record<string, BaseParam>;
  message: string | null = null;
  visibility: MessageVisibility | string = MessageVisibility.ALL_USERS;
  hasBeenRead: boolean = false;
  deliveryStatus: DeliveryStatus | string = DeliveryStatus.PENDING;
  waitDaysApply: number = 0;
  canDelete: boolean = false;
}

/** Narrows a stored message before reply, acknowledgement or deletion requests. */
export function hasGNetMessageId(message: GNetMessage): message is GNetMessage & { idGNetMessage: number } {
  return message.idGNetMessage != null;
}

/**
 * Visibility levels for GTNet admin messages.
 * Controls who can see a message:
 * - ALL_USERS (0): visible to everyone
 * - ADMIN_ONLY (1): visible only to administrators
 */
export enum MessageVisibility {
  ALL_USERS = 0,
  ADMIN_ONLY = 1
}

export enum DeliveryStatus {
  PENDING = 0,
  DELIVERED = 1,
  FAILED = 2
}

export class MsgCallParam {
  /**
   * Pre-selected message code for the dialog. Used by admin messages component
   * to default to admin message codes.
   */
  public preselectedMessageCode: GTNetMessageCodeType | null = null;

  /**
   * If true, admin message codes (GT_NET_ADMIN_MESSAGE_*) are excluded from the dropdown.
   * Used when calling from GNetSetupTableComponent to ensure admin messages are only
   * sent from the dedicated GNetAdminMessagesComponent.
   */
  public excludeAdminMessages: boolean = false;

  /**
   * List of target GTNet IDs for multi-target admin messages.
   * When set, the edit dialog will use submitMsgToMultiple() instead of submitMsg().
   */
  public targetIds: number[] | null = null;

  /** The target GTNet object when a specific remote peer is selected. Null for broadcast mode. */
  public targetGNet: GNet | null = null;

  /** ID of an open maintenance message, if one exists. */
  public idOpenMaintenanceMessage: number | null = null;

  /** Metadata about all registered exchange kind types from the backend. */
  public exchangeKindTypes: ExchangeKindTypeInfo[] = [];

  constructor(
    public formDefinitions: { [type: string]: ClassDescriptorInputAndShow },
    public idGNet: number | null,
    public replyTo: number | null,
    public gnetMessage: GNetMessage | null,
    public isAllMessage: boolean = false,
    public validResponseCodes: GTNetMessageCodeType[] | null = null,
    public idOpenDiscontinuedMessage: number | null = null,
    public parentVisibility: MessageVisibility | null = null
  ) {}
}

export enum SendReceivedType {
  SEND = 0,
  RECEIVE = 1,
  ANSWER = 2
}

/**
 * Every GTNet message code, core protocol and application payload band in one enum.
 *
 * The numeric values are all this mirror carries. What a code means — its category, the answers it accepts, whether an
 * administrator may send it, whether it may appear in an auto-answer rule — is served by
 * `GET /api/gtnetmessage/protocol` and read through `GNetProtocolService`.
 *
 * Corresponds to backend: grafiosch-base/src/main/java/grafiosch/gnet/GNetCoreMessageCode.java,
 * grafioschtrader-common/src/main/java/grafioschtrader/gtnet/GTNetMessageCodeType.java
 * Mirrored enum: GTNetMessageCodeType
 */
export enum GTNetMessageCodeType {
  GT_NET_PING = 0,

  GT_NET_FIRST_HANDSHAKE_SEL_RR_S = 1,
  GT_NET_FIRST_HANDSHAKE_ACCEPT_S = 2,
  GT_NET_FIRST_HANDSHAKE_REJECT_S = 3,
  GT_NET_FIRST_HANDSHAKE_REJECT_NOT_IN_LIST_S = 4,

  GT_NET_TOKEN_REFRESH_SEL_RR_C = 5,
  GT_NET_TOKEN_REFRESH_ACCEPT_S = 6,
  GT_NET_TOKEN_REFRESH_REJECTED_S = 7,

  GT_NET_UPDATE_SERVERLIST_SEL_RR_C = 10,
  GT_NET_UPDATE_SERVERLIST_ACCEPT_S = 11,
  GT_NET_UPDATE_SERVERLIST_REJECTED_S = 12,
  GT_NET_UPDATE_SERVERLIST_REVOKE_SEL_C = 13,

  GT_NET_OFFLINE_ALL_C = 20,

  // Protocol outcomes (21-23): what the transport answers when there is no semantic answer
  GT_NET_ACK_S = 21,
  GT_NET_DEFERRED_S = 22,
  GT_NET_ERROR_S = 23,

  GT_NET_MAINTENANCE_ALL_C = 24,
  GT_NET_OPERATION_DISCONTINUED_ALL_C = 25,
  GT_NET_MAINTENANCE_CANCEL_ALL_C = 26,
  GT_NET_OPERATION_DISCONTINUED_CANCEL_ALL_C = 27,
  GT_NET_SETTINGS_UPDATED_ALL_C = 28,

  // Rate limiting (29)
  GT_NET_DAILY_REQUEST_LIMIT_EXCEEDED_S = 29,

  // Admin messages (30)
  // Note: value 31 was used by GT_NET_ADMIN_MESSAGE_ALL_C (deprecated) - do not reuse
  GT_NET_ADMIN_MESSAGE_SEL_C = 30,

  // Data exchange (50–59)
  GT_NET_DATA_REQUEST_SEL_RR_C = 50,
  GT_NET_DATA_REQUEST_ACCEPT_S = 52,
  GT_NET_DATA_REQUEST_REJECTED_S = 53,
  GT_NET_DATA_REVOKE_SEL_C = 54,
  GT_NET_DATASET_SEL_C = 55,
  GT_NET_DATASET_RESPONSE_S = 56,

  // Lastprice exchange (60–69)
  GT_NET_LASTPRICE_EXCHANGE_SEL_C = 60,
  GT_NET_LASTPRICE_EXCHANGE_RESPONSE_S = 61,
  GT_NET_LASTPRICE_PUSH_SEL_C = 62,
  GT_NET_LASTPRICE_PUSH_ACK_S = 63,
  GT_NET_LASTPRICE_MAX_LIMIT_EXCEEDED_S = 64,

  // Exchange sync (70–79)
  GT_NET_EXCHANGE_SYNC_SEL_RR_C = 70,
  GT_NET_EXCHANGE_SYNC_RESPONSE_S = 71,

  // Historyquote exchange (80–86)
  GT_NET_HISTORYQUOTE_EXCHANGE_SEL_C = 80,
  GT_NET_HISTORYQUOTE_EXCHANGE_RESPONSE_S = 81,
  GT_NET_HISTORYQUOTE_PUSH_SEL_C = 82,
  GT_NET_HISTORYQUOTE_PUSH_ACK_S = 83,
  GT_NET_HISTORYQUOTE_MAX_LIMIT_EXCEEDED_S = 84,
  GT_NET_HISTORYQUOTE_COVERAGE_SEL_C = 85,
  GT_NET_HISTORYQUOTE_COVERAGE_RESPONSE_S = 86,

  // Security lookup (90–95)
  GT_NET_SECURITY_LOOKUP_SEL_C = 90,
  GT_NET_SECURITY_LOOKUP_RESPONSE_S = 91,
  GT_NET_SECURITY_LOOKUP_NOT_FOUND_S = 92,
  GT_NET_SECURITY_LOOKUP_REJECTED_S = 93,
  GT_NET_SECURITY_BATCH_LOOKUP_SEL_C = 94,
  GT_NET_SECURITY_BATCH_LOOKUP_RESPONSE_S = 95
}

/** Maps announcement codes to their cancellation codes */
export const REVERSE_CODE_MAP: { [key: number]: GTNetMessageCodeType } = {
  [GTNetMessageCodeType.GT_NET_MAINTENANCE_ALL_C]: GTNetMessageCodeType.GT_NET_MAINTENANCE_CANCEL_ALL_C,
  [GTNetMessageCodeType.GT_NET_OPERATION_DISCONTINUED_ALL_C]:
    GTNetMessageCodeType.GT_NET_OPERATION_DISCONTINUED_CANCEL_ALL_C
};

/** Gets the cancel code for a reversible announcement message */
export function getReverseCode(
  messageCode: GTNetMessageCodeType | string | null | undefined
): GTNetMessageCodeType | null {
  if (messageCode == null) return null;
  const codeValue =
    typeof messageCode === 'string'
      ? GTNetMessageCodeType[messageCode as keyof typeof GTNetMessageCodeType]
      : messageCode;
  return REVERSE_CODE_MAP[codeValue] ?? null;
}

/**
 * Set of message codes that should NOT show the waitDaysApply field.
 * These are typically informal messages where delayed application doesn't make sense.
 */
export const HIDE_WAIT_DAYS_APPLY_CODES: Set<GTNetMessageCodeType> = new Set([
  GTNetMessageCodeType.GT_NET_ADMIN_MESSAGE_SEL_C
]);

/** Checks if the waitDaysApply field should be shown for a given message code */
export function shouldShowWaitDaysApply(messageCode: GTNetMessageCodeType | string): boolean {
  const codeValue =
    typeof messageCode === 'string'
      ? GTNetMessageCodeType[messageCode as keyof typeof GTNetMessageCodeType]
      : messageCode;
  return !HIDE_WAIT_DAYS_APPLY_CODES.has(codeValue);
}

/**
 * Returns the list of message codes available for the user to select, based on current state.
 * Replaces the old suffix-based filtering with state-aware rules.
 */
export function getAvailableMessageCodes(params: MsgCallParam): GTNetMessageCodeType[] {
  if (params.isAllMessage) {
    return getBroadcastCodes(params);
  }
  return getRemotePeerCodes(params);
}

/** Returns broadcast codes (own server status announcements). */
function getBroadcastCodes(params: MsgCallParam): GTNetMessageCodeType[] {
  const codes: GTNetMessageCodeType[] = [];
  codes.push(GTNetMessageCodeType.GT_NET_OFFLINE_ALL_C);
  // Several maintenance windows may be announced at once, so an already open one does not suppress the option. The
  // backend rejects a window that overlaps one that is still open.
  codes.push(GTNetMessageCodeType.GT_NET_MAINTENANCE_ALL_C);
  // A discontinuation is different: there is only ever one shutdown, so a pending one hides the option.
  if (params.idOpenDiscontinuedMessage == null) {
    codes.push(GTNetMessageCodeType.GT_NET_OPERATION_DISCONTINUED_ALL_C);
  }
  return codes;
}

/** Returns single-target codes for a remote peer based on relationship state. */
function getRemotePeerCodes(params: MsgCallParam): GTNetMessageCodeType[] {
  const codes: GTNetMessageCodeType[] = [];
  const target = params.targetGNet;
  if (!target) {
    return codes;
  }

  // A configuration row alone is no connection: a reset handshake keeps the row but discards both tokens. The first
  // contact is therefore offered whenever the tokens are missing, and a token refresh, which is authenticated with the
  // existing tokens, only while they are present.
  if (target.gnetConfig?.authorizedRemoteEntry) {
    codes.push(GTNetMessageCodeType.GT_NET_TOKEN_REFRESH_SEL_RR_C);
  } else {
    codes.push(GTNetMessageCodeType.GT_NET_FIRST_HANDSHAKE_SEL_RR_S);
  }

  // Always available for remote peers
  codes.push(GTNetMessageCodeType.GT_NET_UPDATE_SERVERLIST_SEL_RR_C);

  // Revoke serverlist: only if previously granted
  if (target.gnetConfig?.serverlistAccessGranted) {
    codes.push(GTNetMessageCodeType.GT_NET_UPDATE_SERVERLIST_REVOKE_SEL_C);
  }

  // Admin message: only if not excluded
  if (!params.excludeAdminMessages) {
    codes.push(GTNetMessageCodeType.GT_NET_ADMIN_MESSAGE_SEL_C);
  }

  // Data request: only if target has requestable kinds
  if (hasRequestableKinds(target)) {
    codes.push(GTNetMessageCodeType.GT_NET_DATA_REQUEST_SEL_RR_C);
  }

  // Data revoke: only if at least one kind has active exchange
  if (hasActiveExchange(target)) {
    codes.push(GTNetMessageCodeType.GT_NET_DATA_REVOKE_SEL_C);
  }

  return codes;
}

/**
 * Returns requestable kind names for filtering the entityKinds MultiSelect.
 * A kind is requestable when the target accepts requests for it AND exchange is not yet active.
 * Maps entity kind values to their ExchangeKindTypeInfo names.
 */
export function getRequestableKindNames(target: GNet, exchangeKindTypes: ExchangeKindTypeInfo[]): string[] {
  return kindNamesOf(target, exchangeKindTypes, (entity) => isAccepting(entity) && !isExchangeActive(entity));
}

/**
 * Returns revocable kind names for filtering the entityKinds MultiSelect of a data revoke.
 * A kind is revocable while its exchange is active; a revoke of any other kind would end nothing.
 */
export function getRevocableKindNames(target: GNet, exchangeKindTypes: ExchangeKindTypeInfo[]): string[] {
  return kindNamesOf(target, exchangeKindTypes, (entity) => isExchangeActive(entity));
}

/** Maps the entity kind values of the target's entities that pass the filter to their ExchangeKindTypeInfo names. */
function kindNamesOf(
  target: GNet,
  exchangeKindTypes: ExchangeKindTypeInfo[],
  filter: (entity: GNetEntity) => boolean
): string[] {
  return (
    target.gnetEntities
      ?.filter(filter)
      .map((entity) => {
        const kindValue = typeof entity.entityKind === 'number' ? entity.entityKind : Number(entity.entityKind);
        return exchangeKindTypes.find((k) => k.value === kindValue)?.name;
      })
      .filter((name): name is string => name != null) ?? []
  );
}

function hasRequestableKinds(target: GNet): boolean {
  return target.gnetEntities?.some((entity) => isAccepting(entity) && !isExchangeActive(entity)) ?? false;
}

function isAccepting(entity: { acceptRequest: AcceptRequestTypes | string }): boolean {
  const ar =
    typeof entity.acceptRequest === 'string'
      ? AcceptRequestTypes[entity.acceptRequest as keyof typeof AcceptRequestTypes]
      : entity.acceptRequest;
  return ar === AcceptRequestTypes.AC_OPEN || ar === AcceptRequestTypes.AC_PUSH_OPEN;
}

function isExchangeActive(entity: { gnetConfigEntity?: { exchange: boolean } }): boolean {
  return entity.gnetConfigEntity?.exchange === true;
}

function hasActiveExchange(target: GNet): boolean {
  return target.gnetEntities?.some((entity) => isExchangeActive(entity)) ?? false;
}
