import { BaseID } from '../../entities/base.id';

/**
 * A device of the user that receives Web Push notifications, as `GET /api/webpush/subscription` returns it. Devices are
 * activated only on the device itself, in the mobile application; the desktop renames, switches the content and deletes.
 */
export class WebPushDevice implements BaseID {
  id: number | null = null;
  deviceName: string | null = null;
  /** Whether notifications on this device carry the full text instead of the short one. */
  fullContent = false;
  /** Push service of the device: APPLE, GOOGLE, MOZILLA, MICROSOFT or OTHER. */
  platform: string | null = null;
  createdAt: string | null = null;
  lastSeenAt: string | null = null;
  /** Last time the push service accepted a message for this device; null when it never did. */
  lastSuccessAt: string | null = null;
  failureCount = 0;
  thisDevice = false;

  getId(): number | null {
    return this.id;
  }
}
