import { afterEach, describe, expect, it, vi } from 'vitest';
import { createUuid } from './uuid.helper';

describe('createUuid', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('creates version 4 UUIDs without crypto.randomUUID, as over plain HTTP', () => {
    const { crypto } = globalThis;
    vi.stubGlobal('crypto', { getRandomValues: (array: Uint8Array<ArrayBuffer>) => crypto.getRandomValues(array) });
    const uuids = Array.from({ length: 200 }, () => createUuid());
    uuids.forEach((uuid) =>
      expect(uuid).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/)
    );
    expect(new Set(uuids).size).toBe(200);
  });
});
