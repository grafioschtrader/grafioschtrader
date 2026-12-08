/**
 * Pure helpers of the Web Push notifications of the mobile application: platform recognition, the proposed device name
 * and the endpoint hash by which a browser names its subscription towards the server.
 */

/** Availability of push on the instance, as `GET /api/webpush/config` answers it. */
export interface WebPushConfig {
  available: boolean;
  reason: 'DISABLED' | 'NO_PUBLIC_HTTPS_URL' | 'KEY_UNAVAILABLE' | 'DEMO_ACCOUNT' | null;
  publicKey: string | null;
}

/** A device of the user that receives notifications. */
export interface WebPushDevice {
  id: number;
  deviceName: string;
  fullContent: boolean;
  platform: 'APPLE' | 'GOOGLE' | 'MOZILLA' | 'MICROSOFT' | 'OTHER';
  createdAt: string;
  lastSeenAt: string;
  lastSuccessAt: string | null;
  failureCount: number;
  thisDevice: boolean;
}

/** Whose subscription the browser holds, the answer of the confirmation after a sign-in. */
export type ConfirmState = 'OWN' | 'UNKNOWN' | 'OTHER_USER';

/** Answer of the push service to a test notification. */
export type WebPushOutcome = 'ACCEPTED' | 'GONE' | 'REJECTED' | 'TRANSIENT' | null;

/** The parts of `navigator` the helpers read, so they can be called with plain values. */
export interface NavigatorInfo {
  userAgent: string;
  maxTouchPoints: number;
  /** Safari's own flag of a web app started from the home screen. */
  standalone?: boolean;
}

/** iPadOS reports a desktop user agent; a Macintosh with a touch screen is an iPad. */
export function isIpad(nav: NavigatorInfo): boolean {
  return /iPad/.test(nav.userAgent) || (/Macintosh/.test(nav.userAgent) && nav.maxTouchPoints > 1);
}

/** iPhone, iPod or iPad, where push works only in the app installed to the home screen. */
export function isIos(nav: NavigatorInfo): boolean {
  return /iPhone|iPod/.test(nav.userAgent) || isIpad(nav);
}

/**
 * Whether the application runs from the home screen.
 *
 * @param nav - the navigator values
 * @param displayModeStandalone - result of `matchMedia('(display-mode: standalone)').matches`
 */
export function isStandalone(nav: NavigatorInfo, displayModeStandalone: boolean): boolean {
  return nav.standalone === true || displayModeStandalone;
}

/** The device name proposed on activation, platform and browser, for example `iPhone · Safari`. */
export function proposeDeviceName(nav: NavigatorInfo): string {
  const ua = nav.userAgent;
  const platform = isIpad(nav)
    ? 'iPad'
    : /iPhone|iPod/.test(ua)
      ? 'iPhone'
      : /Android/.test(ua)
        ? 'Android'
        : /Windows/.test(ua)
          ? 'Windows'
          : /Macintosh/.test(ua)
            ? 'Mac'
            : /Linux/.test(ua)
              ? 'Linux'
              : 'Device';
  const browser = /Firefox|FxiOS/.test(ua)
    ? 'Firefox'
    : /EdgA?\//.test(ua)
      ? 'Edge'
      : /SamsungBrowser/.test(ua)
        ? 'Samsung Internet'
        : /OPR\//.test(ua)
          ? 'Opera'
          : /Chrome|CriOS/.test(ua)
            ? 'Chrome'
            : /Safari/.test(ua)
              ? 'Safari'
              : 'Browser';
  return `${platform} · ${browser}`;
}

/** Hex SHA-256 of the endpoint, as the server stores it. */
export async function endpointHash(endpoint: string): Promise<string> {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(endpoint));
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, '0')).join('');
}
