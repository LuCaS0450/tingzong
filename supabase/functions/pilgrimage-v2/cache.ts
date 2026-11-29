export async function weakEtag(input: string | Uint8Array): Promise<string> {
 const bytes = typeof input === "string" ? new TextEncoder().encode(input) : new Uint8Array(input);
 const digest = await crypto.subtle.digest("SHA-256", bytes);
 const hex = Array.from(new Uint8Array(digest).subarray(0, 12), (b) => b.toString(16).padStart(2, "0")).join("");
 return `W/"${hex}"`;
}

function normalizeTag(tag: string): string {
 const trimmed = tag.trim();
 return trimmed.startsWith("W/") || trimmed.startsWith("w/") ? trimmed.slice(2).trim() : trimmed;
}

export function etagMatches(ifNoneMatch: string | null, etag: string): boolean {
 if (!ifNoneMatch) return false;
 const target = normalizeTag(etag);
 for (const part of ifNoneMatch.split(",")) {
  const token = part.trim();
  if (token === "*" || normalizeTag(token) === target) return true;
 }
 return false;
}

export interface CachedPayload {
 bodyText: string;
 etag: string;
}

export class ResponseCache {
 private entry: (CachedPayload & { expiresAt: number }) | null = null;
 private inflight: Promise<CachedPayload> | null = null;

 constructor(private readonly ttlMs: number = 60_000) {}

 invalidate(): void {
  this.entry = null;
 }

 async getOrLoad(loader: () => Promise<unknown>, now: () => number = Date.now): Promise<CachedPayload> {
  const cached = this.entry;
  if (cached && cached.expiresAt > now()) {
   return { bodyText: cached.bodyText, etag: cached.etag };
  }
  if (!this.inflight) {
   this.inflight = (async () => {
    const data = await loader();
    const bodyText = JSON.stringify({ data });
    const etag = await weakEtag(bodyText);
    const next = { bodyText, etag, expiresAt: now() + this.ttlMs };
    this.entry = next;
    return { bodyText, etag };
   })().finally(() => {
    this.inflight = null;
   });
  }
  return await this.inflight;
 }
}
