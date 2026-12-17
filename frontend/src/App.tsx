import { useCallback, useEffect, useRef, useState } from 'react';
import {
  cancelAllocation, request, setDelay,
  type Allocation, type Gate, type GateAvailability, type Timed,
} from './api';
import AllocationForm from './components/AllocationForm';
import GateGrid from './components/GateGrid';
import LatencyBadge from './components/LatencyBadge';
import ScheduleTable from './components/ScheduleTable';

const pad = (n: number) => String(n).padStart(2, '0');
const toLocalInput = (d: Date) =>
  `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;

function defaultWindow(): [string, string] {
  const start = new Date();
  start.setMinutes(0, 0, 0);
  start.setHours(start.getHours() + 1);
  return [toLocalInput(start), toLocalInput(new Date(start.getTime() + 60 * 60 * 1000))];
}

export default function App() {
  const [initialStart, initialEnd] = defaultWindow();
  const [start, setStart] = useState(initialStart);
  const [end, setEnd] = useState(initialEnd);
  const [gates, setGates] = useState<GateAvailability[]>([]);
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [schedule, setSchedule] = useState<Allocation[]>([]);
  const [lastRead, setLastRead] = useState<Timed<unknown> | null>(null);
  const [live, setLive] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const windowRef = useRef({ start, end });
  windowRef.current = { start, end };

  const validWindow = new Date(end).getTime() > new Date(start).getTime();

  const refresh = useCallback(async () => {
    const { start: s, end: e } = windowRef.current;
    const from = new Date(s);
    const to = new Date(e);
    if (!(to.getTime() > from.getTime())) return;
    // Schedule board covers one hour before the window through one day after, so nearby flights are visible.
    const boardFrom = new Date(from.getTime() - 60 * 60 * 1000).toISOString();
    const boardTo = new Date(from.getTime() + 24 * 60 * 60 * 1000).toISOString();
    try {
      const [avail, board] = await Promise.all([
        request<GateAvailability[]>(`/api/v1/gates/availability?start=${from.toISOString()}&end=${to.toISOString()}`),
        request<Allocation[]>(`/api/v1/flights/schedule?from=${boardFrom}&to=${boardTo}`),
      ]);
      setGates(avail.data);
      setSchedule(board.data);
      setLastRead(board);
      setSelectedId((cur) => cur ?? avail.data[0]?.id ?? null);
      setError(null);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not load data');
    }
  }, []);

  useEffect(() => { void refresh(); }, [start, end, refresh]);

  // Live updates pushed by the server whenever any dashboard changes a gate.
  useEffect(() => {
    const source = new EventSource('/api/v1/events');
    source.onopen = () => setLive(true);
    source.onerror = () => setLive(false); // the browser reconnects on its own
    source.addEventListener('gate-update', () => { void refresh(); });
    return () => source.close();
  }, [refresh]);

  const act = async (work: () => Promise<unknown>) => {
    try {
      await work();
      setError(null);
      await refresh();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Request failed');
    }
  };

  const boardFrom = new Date(new Date(start).getTime() - 60 * 60 * 1000).toISOString();
  const boardTo = new Date(new Date(start).getTime() + 24 * 60 * 60 * 1000).toISOString();
  const selected: Gate | undefined = gates.find((g) => g.id === selectedId);

  return (
    <main className="mx-auto max-w-5xl space-y-8 px-5 py-8 text-slate-100">
      <header className="flex flex-wrap items-baseline justify-between gap-3">
        <h1 className="text-3xl font-bold text-amber-300">SkyOps operations</h1>
        <span className="text-sm text-slate-400" role="status">
          <span className={`mr-2 inline-block h-2 w-2 rounded-full ${live ? 'bg-emerald-400' : 'bg-red-400'}`} />
          {live ? 'Live: changes appear instantly' : 'Reconnecting to live updates'}
        </span>
      </header>

      {validWindow && <LatencyBadge last={lastRead} from={boardFrom} to={boardTo} />}
      {error && <p role="alert" className="text-red-300">{error}</p>}

      <section className="space-y-3">
        <h2 className="text-xl font-semibold">Gate status</h2>
        {!validWindow && <p className="text-amber-300">The gate must be left after it is reached. Fix the times below.</p>}
        <GateGrid gates={gates} selectedId={selectedId} onSelect={setSelectedId} />
      </section>

      <section className="space-y-3">
        <h2 className="text-xl font-semibold">Assign a flight{selected ? ` to gate ${selected.code}` : ''}</h2>
        <AllocationForm
          gateId={selectedId}
          gateCode={selected?.code ?? ''}
          start={start}
          end={end}
          onWindowChange={(s, e) => { setStart(s); setEnd(e); }}
          onChanged={() => { void refresh(); }}
        />
      </section>

      <section className="space-y-3">
        <h2 className="text-xl font-semibold">Flight schedule</h2>
        <ScheduleTable
          rows={schedule}
          gates={gates}
          onDelay={(a, minutes) => void act(() => setDelay(a.id, minutes))}
          onCancel={(a) => void act(() => cancelAllocation(a.id))}
        />
      </section>
    </main>
  );
}
