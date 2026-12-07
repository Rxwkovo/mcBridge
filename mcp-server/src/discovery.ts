/**
 * Finds the running game without MCPFABRIC_TOKEN: the mod writes `~/.mcpfabric/bridge.json`
 * (address and token, readable only by the user) while the bridge runs, and removes it when the
 * game stops. The file is read again on every call, so the MCP server can start before the game
 * and follows a restart. An explicit MCPFABRIC_TOKEN always wins.
 */
import { readFileSync, statSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";

export interface BridgeTarget {
  url: string;
  token: string | undefined;
}

export function defaultDiscoveryPath(env: NodeJS.ProcessEnv = process.env): string {
  return env.MCPFABRIC_DISCOVERY || join(homedir(), ".mcpfabric", "bridge.json");
}

function alive(pid: unknown): boolean {
  if (typeof pid !== "number" || !Number.isInteger(pid) || pid <= 0) return true; // unknown: trust the file
  try {
    process.kill(pid, 0);
    return true;
  } catch (err) {
    // EPERM: the process exists but belongs to someone else.
    return (err as NodeJS.ErrnoException).code === "EPERM";
  }
}

function hasAmbiguousUrlChars(raw: string): boolean {
  return /[\u0000-\u001f\u007f\s@\\?#]/.test(raw);
}

function isCanonicalIpv4Loopback(host: string): boolean {
  const parts = host.split(".");
  if (parts.length !== 4) return false;
  const nums: number[] = [];
  for (const part of parts) {
    if (!/^(0|[1-9]\d{0,2})$/.test(part)) return false;
    const n = Number(part);
    if (n < 0 || n > 255) return false;
    nums.push(n);
  }
  return nums[0] === 127;
}

/**
 * Accepts only strictly validated HTTP loopback endpoints (`127.x.x.x`, `localhost`, `[::1]`)
 * with optional non-zero port and no path, query, fragment, userinfo, or ambiguous authority.
 */
export function validateDiscoveryUrl(raw: unknown): string | undefined {
  if (typeof raw !== "string" || raw.length === 0 || hasAmbiguousUrlChars(raw)) return undefined;
  const sep = raw.indexOf("://");
  if (sep < 0) return undefined;
  const scheme = raw.slice(0, sep);
  const authority = raw.slice(sep + 3);
  if (scheme.toLowerCase() !== "http" || authority.length === 0 || authority.includes("/")) return undefined;

  let rawHost: string;
  let rawPort: string | undefined;
  if (authority.startsWith("[")) {
    const close = authority.indexOf("]");
    if (close < 0) return undefined;
    rawHost = authority.slice(0, close + 1);
    const rest = authority.slice(close + 1);
    if (rest.length > 0) {
      if (!rest.startsWith(":")) return undefined;
      rawPort = rest.slice(1);
    }
  } else {
    if (authority.includes("]")) return undefined;
    const colon = authority.indexOf(":");
    if (colon >= 0) {
      if (authority.indexOf(":", colon + 1) >= 0) return undefined;
      rawHost = authority.slice(0, colon);
      rawPort = authority.slice(colon + 1);
    } else {
      rawHost = authority;
    }
  }

  if (rawPort !== undefined) {
    if (!/^[1-9]\d{0,4}$/.test(rawPort)) return undefined;
    const portNum = Number(rawPort);
    if (portNum < 1 || portNum > 65535) return undefined;
  }

  let parsed: URL;
  try {
    parsed = new URL(raw);
  } catch {
    return undefined;
  }
  if (
    parsed.protocol !== "http:" ||
    parsed.username !== "" ||
    parsed.password !== "" ||
    parsed.pathname !== "/" ||
    parsed.search !== "" ||
    parsed.hash !== ""
  ) {
    return undefined;
  }

  const lowerHost = rawHost.toLowerCase();
  if (lowerHost === "localhost") {
    return parsed.hostname === "localhost" ? raw : undefined;
  }
  if (rawHost === "[::1]") {
    return parsed.hostname === "[::1]" ? raw : undefined;
  }
  if (isCanonicalIpv4Loopback(rawHost)) {
    return parsed.hostname === rawHost ? raw : undefined;
  }
  return undefined;
}

/** Reads the discovery file; caches it by modification time. */
export class Discovery {
  private cached: { mtimeMs: number; target: BridgeTarget | undefined } | undefined;

  constructor(readonly path: string) {}

  read(): BridgeTarget | undefined {
    let mtimeMs: number;
    try {
      const st = statSync(this.path);
      if (!st.isFile() || st.size > 16 * 1024) {
        this.cached = undefined;
        return undefined;
      }
      mtimeMs = st.mtimeMs;
    } catch {
      this.cached = undefined;
      return undefined;
    }
    if (!this.cached || this.cached.mtimeMs !== mtimeMs) {
      this.cached = { mtimeMs, target: parse(readSafe(this.path)) };
    }
    const target = this.cached.target;
    return target && alive((target as BridgeTarget & { pid?: number }).pid) ? target : undefined;
  }
}

function readSafe(path: string): string | undefined {
  try {
    return readFileSync(path, "utf8");
  } catch {
    return undefined;
  }
}

export function parse(text: string | undefined): (BridgeTarget & { pid?: number }) | undefined {
  if (!text) return undefined;
  let o: unknown;
  try {
    o = JSON.parse(text);
  } catch {
    return undefined;
  }
  if (!o || typeof o !== "object" || Array.isArray(o)) return undefined;
  const { url, token, pid } = o as Record<string, unknown>;
  const validUrl = validateDiscoveryUrl(url);
  if (!validUrl) return undefined;
  return {
    url: validUrl,
    token: typeof token === "string" && token.length > 0 ? token : undefined,
    ...(typeof pid === "number" ? { pid } : {}),
  };
}
