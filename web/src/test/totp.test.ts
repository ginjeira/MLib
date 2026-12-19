import { describe, expect, it } from 'vitest';
import {
  decodeBase32,
  generateTotpCode,
  isTotpCodeFormat,
  normalizeTotpCode,
  verifyTotpCode,
} from '../utils/totp';

const RFC_SECRET_BYTES = '12345678901234567890';
const RFC_SECRET_BASE32 = 'GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ';
const RFC_TIME_MS = 1_234_567_890_000;

describe('TOTP utility', () => {
  it('decodes Base32 secrets and accepts spaces', () => {
    expect(Array.from(decodeBase32(RFC_SECRET_BASE32))).toHaveLength(
      RFC_SECRET_BYTES.length,
    );
    expect(Array.from(decodeBase32('gezd gnbv gy3t qojq gezd gnbv gy3t qojq'))).toEqual(
      Array.from(decodeBase32(RFC_SECRET_BASE32)),
    );
    expect(() => decodeBase32('INVALID-0189')).toThrow(/Invalid base32/);
  });

  it('matches RFC 6238 SHA-1 vectors', async () => {
    expect(await generateTotpCode(RFC_SECRET_BASE32, { timeMs: 59_000 })).toBe('287082');
    expect(await generateTotpCode(RFC_SECRET_BASE32, { timeMs: 1_111_111_109_000 })).toBe(
      '081804',
    );
    expect(await generateTotpCode(RFC_SECRET_BASE32, { timeMs: 1_234_567_890_000 })).toBe(
      '005924',
    );
  });

  it('accepts the current step and one adjacent step, rejecting expired steps', async () => {
    const current = await generateTotpCode(RFC_SECRET_BASE32, { timeMs: RFC_TIME_MS });
    const previous = await generateTotpCode(RFC_SECRET_BASE32, {
      timeMs: RFC_TIME_MS - 30_000,
    });
    const next = await generateTotpCode(RFC_SECRET_BASE32, {
      timeMs: RFC_TIME_MS + 30_000,
    });
    const expired = await generateTotpCode(RFC_SECRET_BASE32, {
      timeMs: RFC_TIME_MS - 2 * 30_000,
    });

    expect(await verifyTotpCode(RFC_SECRET_BASE32, current, { timeMs: RFC_TIME_MS })).toBe(true);
    expect(await verifyTotpCode(RFC_SECRET_BASE32, previous, { timeMs: RFC_TIME_MS })).toBe(true);
    expect(await verifyTotpCode(RFC_SECRET_BASE32, next, { timeMs: RFC_TIME_MS })).toBe(true);
    expect(await verifyTotpCode(RFC_SECRET_BASE32, expired, { timeMs: RFC_TIME_MS })).toBe(false);
  });

  it('accepts spaced 6-digit codes and rejects malformed input or secrets', async () => {
    const code = await generateTotpCode(RFC_SECRET_BASE32, { timeMs: RFC_TIME_MS });
    const spaced = ` ${code.slice(0, 3)} ${code.slice(3)} `;

    expect(normalizeTotpCode(spaced)).toBe(code);
    expect(isTotpCodeFormat(spaced)).toBe(true);
    expect(await verifyTotpCode(RFC_SECRET_BASE32, spaced, { timeMs: RFC_TIME_MS })).toBe(true);

    for (const invalid of ['', '12345', '1234567', 'abcdef', '123 45']) {
      expect(isTotpCodeFormat(invalid)).toBe(false);
      expect(await verifyTotpCode(RFC_SECRET_BASE32, invalid, { timeMs: RFC_TIME_MS })).toBe(
        false,
      );
    }
    expect(
      await verifyTotpCode('NOT-BASE32-0189', code, { timeMs: RFC_TIME_MS }),
    ).toBe(false);
  });
});
