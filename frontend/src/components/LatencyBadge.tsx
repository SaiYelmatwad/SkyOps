import { useState } from 'react';
import { request, type Allocation, type Timed } from '../api';

interface Props {
  last: Timed<unknown> | null;
  from: string;
  to: string;
}

interface Comparison { db: number; redis: number }

export default function LatencyBadge({ last, from, to }: Props) {
  const [comparison, setComparison] = useState<Comparison | null>(null);
  const [busy, setBusy] = useState(false);

  const runComparison = async () => {
    setBusy(true);
    const url = `/api/v1/flights/schedule?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`;
    try {
      const db = await request<Allocation[]>(`${url}&cache=false`);
      await request<Allocation[]>(url); // warm the cache
      const hit = await request<Allocation[]>(url);
      setComparison({ db: db.serverMs ?? db.clientMs, redis: hit.serverMs ?? hit.clientMs });
    } finally {
      setBusy(false);
    }
  };

  const isHit = last?.cache === 'HIT';
  const ms = last?.serverMs ?? null;

  return (
    <div className="flex flex-wrap items-center gap-3 text-sm">
      <span
        className={`rounded-full border px-3 py-1 font-medium ${
          last === null
            ? 'border-slate-700 text-slate-400'
            : isHit
              ? 'border-emerald-500 text-emerald-300'
              : 'border-amber-500 text-amber-300'
        }`}
        role="status"
      >
        {last === null ? 'No reads yet' : isHit ? `Redis cache hit, ${ms?.toFixed(2)} ms` : `Database query, ${ms?.toFixed(2)} ms`}
      </span>
      <button
        onClick={runComparison}
        disabled={busy}
        className="rounded border border-slate-700 px-3 py-1 text-slate-200 hover:border-amber-400 disabled:opacity-50"
      >
        {busy ? 'Measuring' : 'Compare cache and database'}
      </button>
      {comparison && (
        <span className="text-slate-300">
          Database {comparison.db.toFixed(2)} ms, Redis {comparison.redis.toFixed(2)} ms
        </span>
      )}
    </div>
  );
}
