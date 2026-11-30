import { ResponseCache, etagMatches, weakEtag } from "./cache.ts";

Deno.test("weakEtag is deterministic and matches weak or strong If-None-Match", async () => {
 const a = await weakEtag('{"data":{"places":[]}}');
 const b = await weakEtag('{"data":{"places":[]}}');
 const c = await weakEtag('{"data":{"places":[1]}}');
 if (a !== b) throw new Error("expected deterministic ETag");
 if (a === c) throw new Error("expected distinct ETag for distinct payload");
 if (!etagMatches(a, a)) throw new Error("expected exact weak match");
 if (!etagMatches(a.slice(2), a)) throw new Error("expected strong/weak equivalence");
 if (!etagMatches(`"other", ${a}`, a)) throw new Error("expected match in list");
 if (!etagMatches("*", a)) throw new Error("expected wildcard match");
 if (etagMatches(c, a)) throw new Error("unexpected mismatch match");
 if (etagMatches(null, a)) throw new Error("unexpected null match");
});

Deno.test("ResponseCache caches within TTL, deduplicates inflight loads, and invalidates", async () => {
 let clock = 1000;
 let calls = 0;
 const getCalls = () => calls;
 const cache = new ResponseCache(5000);
 const loader = async () => {
  calls++;
  return { version: calls };
 };
 const first = await cache.getOrLoad(loader, () => clock);
 const second = await cache.getOrLoad(loader, () => clock + 2000);
 if (getCalls() !== 1) throw new Error(`expected 1 load within TTL, got ${getCalls()}`);
 if (first.etag !== second.etag || first.bodyText !== second.bodyText) throw new Error("expected identical cached payload");

 cache.invalidate();
 const third = await cache.getOrLoad(loader, () => clock + 2500);
 if (getCalls() !== 2) throw new Error(`expected reload after invalidate, got ${getCalls()}`);
 if (third.etag === first.etag) throw new Error("expected new ETag after reload");

 clock += 10000;
 const fourth = await cache.getOrLoad(loader, () => clock);
 if (getCalls() !== 3 || fourth.etag === third.etag) throw new Error("expected reload after TTL expiry");
});

Deno.test("ResponseCache deduplicates concurrent inflight loads and drops stale writes after invalidate", async () => {
 let calls = 0;
 const getCalls = () => calls;
 let releaseFirst!: (value: unknown) => void;
 const firstGate = new Promise<unknown>((resolve) => { releaseFirst = resolve; });
 const cache = new ResponseCache(5000);

 const p1 = cache.getOrLoad(() => {
  calls++;
  return firstGate;
 }, () => 1000);
 const p2 = cache.getOrLoad(() => {
  calls++;
  return Promise.resolve({ version: 99 });
 }, () => 1000);
 if (getCalls() !== 1) throw new Error(`expected 1 concurrent inflight load, got ${getCalls()}`);

 // Invalidate while first load is still in flight; its result must not populate cache.
 cache.invalidate();
 releaseFirst({ version: 1 });
 const [r1, r2] = await Promise.all([p1, p2]);
 if (r1.etag !== r2.etag) throw new Error("expected concurrent callers to receive same response");

 const fresh = await cache.getOrLoad(() => {
  calls++;
  return Promise.resolve({ version: 2 });
 }, () => 1500);
 if (getCalls() !== 2) throw new Error(`expected fresh load after mid-inflight invalidate, got ${getCalls()}`);
 if (fresh.etag === r1.etag) throw new Error("expected fresh payload after mid-inflight invalidate");
});
