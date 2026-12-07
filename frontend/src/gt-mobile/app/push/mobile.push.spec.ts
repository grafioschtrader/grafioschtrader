import { describe, expect, it } from 'vitest';
import { endpointHash, isIos, isIpad, isStandalone, proposeDeviceName } from './mobile.push';

const IPHONE =
  'Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1';
const IPAD_DESKTOP_UA =
  'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15';
const ANDROID_CHROME =
  'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36';
const ANDROID_FIREFOX = 'Mozilla/5.0 (Android 14; Mobile; rv:127.0) Gecko/127.0 Firefox/127.0';

describe('mobile push helpers', () => {
  it('recognises an iPad behind a desktop user agent by its touch points', () => {
    expect(isIpad({ userAgent: IPAD_DESKTOP_UA, maxTouchPoints: 5 })).toBe(true);
    expect(isIpad({ userAgent: IPAD_DESKTOP_UA, maxTouchPoints: 0 })).toBe(false);
    expect(isIos({ userAgent: IPHONE, maxTouchPoints: 5 })).toBe(true);
    expect(isIos({ userAgent: ANDROID_CHROME, maxTouchPoints: 5 })).toBe(false);
  });

  it('proposes platform and browser as device name', () => {
    expect(proposeDeviceName({ userAgent: IPHONE, maxTouchPoints: 5 })).toBe('iPhone · Safari');
    expect(proposeDeviceName({ userAgent: IPAD_DESKTOP_UA, maxTouchPoints: 5 })).toBe('iPad · Safari');
    expect(proposeDeviceName({ userAgent: ANDROID_CHROME, maxTouchPoints: 5 })).toBe('Android · Chrome');
    expect(proposeDeviceName({ userAgent: ANDROID_FIREFOX, maxTouchPoints: 5 })).toBe('Android · Firefox');
  });

  it('counts Safari standalone and the display mode as installed', () => {
    expect(isStandalone({ userAgent: IPHONE, maxTouchPoints: 5, standalone: true }, false)).toBe(true);
    expect(isStandalone({ userAgent: ANDROID_CHROME, maxTouchPoints: 5 }, true)).toBe(true);
    expect(isStandalone({ userAgent: IPHONE, maxTouchPoints: 5, standalone: false }, false)).toBe(false);
  });

  it('hashes the endpoint as hex SHA-256 like the server', async () => {
    expect(await endpointHash('abc')).toBe('ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad');
  });
});
