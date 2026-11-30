import { GTNetMessageCodeType } from './gnet.message';

/**
 * Corresponds to backend: grafiosch-base/src/main/java/grafiosch/gnet/GNetMessageAttemptStatus.java
 * Mirrored enum: GNetMessageAttemptStatus
 */
export enum GNetMessageAttemptStatus {
  QUEUED = 0,
  WAITING_HANDSHAKE = 1,
  RETRYABLE_FAILURE = 2,
  DELIVERED = 3,
  PEER_OUT_OF_SERVICE = 4,
  EXPIRED = 5
}

/** Administrator-facing per-target outcome of one outgoing background message. */
export interface GNetMessageAttemptView {
  idGNetMessageAttempt: number;
  idGNetMessage: number;
  messageCode: GTNetMessageCodeType | string;
  messageTimestamp: string;
  idGNet: number;
  targetDomain: string;
  attemptStatus: GNetMessageAttemptStatus | string;
  tryCount: number;
  lastAttemptTimestamp?: string;
  sendTimestamp?: string;
  lastError?: string;
}
