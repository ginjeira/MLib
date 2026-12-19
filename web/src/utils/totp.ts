const BASE32_ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
const DEFAULT_PERIOD_SECONDS = 30;
const DEFAULT_DIGITS = 6;
const DEFAULT_WINDOW = 1;

export interface TotpCodeOptions {
  timeMs?: number;
  periodSeconds?: number;
  digits?: number;
}

export interface VerifyTotpOptions extends TotpCodeOptions {
  window?: number;
}

export function normalizeTotpCode(input: string): string {
  return input.replace(/\s+/g, '');
}

export function isTotpCodeFormat(input: string, digits = DEFAULT_DIGITS): boolean {
  const normalized = normalizeTotpCode(input);
  return normalized.length === digits && /^\d+$/.test(normalized);
}

export function decodeBase32(secret: string): Uint8Array<ArrayBuffer> {
  const clean = secret.trim().toUpperCase().replace(/\s+/g, '').replace(/=+$/, '');
  if (!clean) throw new Error('Invalid base32 TOTP secret');
  const bytes: number[] = [];
  let buffer = 0;
  let bits = 0;
  for (const char of clean) {
    const value = BASE32_ALPHABET.indexOf(char);
    if (value < 0) throw new Error('Invalid base32 TOTP secret');
    buffer = (buffer << 5) | value;
    bits += 5;
    if (bits >= 8) {
      bits -= 8;
      bytes.push((buffer >>> bits) & 0xff);
    }
  }
  if (bytes.length === 0) throw new Error('Invalid base32 TOTP secret');
  return new Uint8Array(bytes);
}

function constantTimeEqual(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let index = 0; index < a.length; index += 1) {
    diff |= a.charCodeAt(index) ^ b.charCodeAt(index);
  }
  return diff === 0;
}

async function codeForCounter(
  key: Uint8Array<ArrayBuffer>,
  counter: number,
  digits: number,
): Promise<string> {
  const subtle = globalThis.crypto?.subtle;
  if (!subtle) throw new Error('Web Crypto API unavailable');
  const message = new Uint8Array(8);
  let remaining = BigInt(counter);
  for (let index = 7; index >= 0; index -= 1) {
    message[index] = Number(remaining & 0xffn);
    remaining >>= 8n;
  }
  const cryptoKey = await subtle.importKey(
    'raw',
    key,
    { name: 'HMAC', hash: 'SHA-1' },
    false,
    ['sign'],
  );
  const signature = new Uint8Array(await subtle.sign('HMAC', cryptoKey, message));
  const offset = (signature[signature.length - 1] ?? 0) & 0x0f;
  const b0 = signature[offset] ?? 0;
  const b1 = signature[offset + 1] ?? 0;
  const b2 = signature[offset + 2] ?? 0;
  const b3 = signature[offset + 3] ?? 0;
  const binary =
    (((b0 & 0x7f) << 24) | ((b1 & 0xff) << 16) | ((b2 & 0xff) << 8) | (b3 & 0xff)) >>> 0;
  return String(binary % 10 ** digits).padStart(digits, '0');
}

export async function generateTotpCode(
  secret: string,
  options: TotpCodeOptions = {},
): Promise<string> {
  const periodSeconds = options.periodSeconds ?? DEFAULT_PERIOD_SECONDS;
  const digits = options.digits ?? DEFAULT_DIGITS;
  const timeMs = options.timeMs ?? Date.now();
  const key = decodeBase32(secret);
  const counter = Math.floor(timeMs / 1000 / periodSeconds);
  if (counter < 0) throw new Error('Invalid TOTP time');
  return codeForCounter(key, counter, digits);
}

export async function verifyTotpCode(
  secret: string,
  input: string,
  options: VerifyTotpOptions = {},
): Promise<boolean> {
  const periodSeconds = options.periodSeconds ?? DEFAULT_PERIOD_SECONDS;
  const digits = options.digits ?? DEFAULT_DIGITS;
  const window = options.window ?? DEFAULT_WINDOW;
  const timeMs = options.timeMs ?? Date.now();
  if (!isTotpCodeFormat(input, digits)) return false;
  let key: Uint8Array<ArrayBuffer>;
  try {
    key = decodeBase32(secret);
  } catch {
    return false;
  }
  const code = normalizeTotpCode(input);
  const counter = Math.floor(timeMs / 1000 / periodSeconds);
  let matched = false;
  for (let delta = -window; delta <= window; delta += 1) {
    const step = counter + delta;
    if (step < 0) continue;
    const expected = await codeForCounter(key, step, digits);
    if (constantTimeEqual(code, expected)) matched = true;
  }
  return matched;
}
