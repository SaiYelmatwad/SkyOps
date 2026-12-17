import { useState, type FormEvent } from 'react';
import { ApiError, createAllocation } from '../api';

interface Props {
  gateId: number | null;
  gateCode: string;
  start: string; // datetime-local value
  end: string;
  onWindowChange: (start: string, end: string) => void;
  onChanged: () => void;
}

interface StressResult { created: number; conflicts: number; other: number; ms: number }

const STRESS_REQUESTS = 20;
const iso = (local: string) => new Date(local).toISOString();

export default function AllocationForm({ gateId, gateCode, start, end, onWindowChange, onChanged }: Props) {
  const [flight, setFlight] = useState('');
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null);
  const [stress, setStress] = useState<StressResult | null>(null);
  const [running, setRunning] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (gateId === null) return;
    setMessage(null);
    try {
      await createAllocation(
        { gateId, flightNumber: flight.trim(), startTime: iso(start), endTime: iso(end) },
        crypto.randomUUID(), // a retry of this exact submit would be deduplicated server side
      );
      setMessage({ ok: true, text: `${flight.trim()} assigned to gate ${gateCode}` });
      setFlight('');
      onChanged();
    } catch (err) {
      setMessage({ ok: false, text: err instanceof Error ? err.message : 'Request failed' });
    }
  };

  const simulate = async () => {
    if (gateId === null) return;
    setRunning(true);
    setStress(null);
    const started = performance.now();
    const outcomes = await Promise.all(
      Array.from({ length: STRESS_REQUESTS }, (_, i) =>
        createAllocation(
          { gateId, flightNumber: `STRESS${i + 1}`, startTime: iso(start), endTime: iso(end) },
          crypto.randomUUID(),
        ).then(
          () => 201,
          (err: unknown) => (err instanceof ApiError ? err.status : 0),
        ),
      ),
    );
    setStress({
      created: outcomes.filter((s) => s === 201).length,
      conflicts: outcomes.filter((s) => s === 409).length,
      other: outcomes.filter((s) => s !== 201 && s !== 409).length,
      ms: performance.now() - started,
    });
    setRunning(false);
    onChanged();
  };

  const input = 'rounded border border-slate-700 bg-slate-900 px-3 py-2 text-slate-100';

  return (
    <form onSubmit={submit} className="grid max-w-md gap-3">
      <label className="grid gap-1 text-sm text-slate-300">
        Flight number
        <input required maxLength={12} className={input} value={flight} onChange={(e) => setFlight(e.target.value)} />
      </label>
      <label className="grid gap-1 text-sm text-slate-300">
        Arrives at gate
        <input required type="datetime-local" className={input} value={start}
               onChange={(e) => onWindowChange(e.target.value, end)} />
      </label>
      <label className="grid gap-1 text-sm text-slate-300">
        Leaves gate
        <input required type="datetime-local" className={input} value={end}
               onChange={(e) => onWindowChange(start, e.target.value)} />
      </label>

      <div className="flex flex-wrap gap-2">
        <button type="submit" disabled={gateId === null}
                className="rounded bg-amber-400 px-4 py-2 font-semibold text-slate-900 disabled:opacity-50">
          Assign to gate {gateCode}
        </button>
        <button type="button" onClick={simulate} disabled={gateId === null || running}
                className="rounded border border-slate-600 px-4 py-2 text-slate-100 hover:border-amber-400 disabled:opacity-50">
          {running ? 'Sending 20 requests' : 'Simulate 20 Concurrent Requests'}
        </button>
      </div>

      {message && (
        <p role="alert" className={message.ok ? 'text-emerald-300' : 'text-red-300'}>{message.text}</p>
      )}
      {stress && (
        <p role="status" className="rounded border border-slate-700 bg-slate-900 p-3 text-sm text-slate-200">
          {STRESS_REQUESTS} requests for the same gate and time, sent at once in {stress.ms.toFixed(0)} ms:{' '}
          <strong className="text-emerald-300">{stress.created} booked</strong>,{' '}
          <strong className="text-amber-300">{stress.conflicts} rejected with 409</strong>
          {stress.other > 0 && <>, <strong className="text-red-300">{stress.other} failed</strong></>}.
          {stress.created === 1 ? ' No double booking.' : ''}
        </p>
      )}
    </form>
  );
}
