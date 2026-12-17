import { useState } from 'react';
import type { Allocation, Gate } from '../api';

interface Props {
  rows: Allocation[];
  gates: Gate[];
  onDelay: (a: Allocation, minutes: number) => void;
  onCancel: (a: Allocation) => void;
}

const fmt = (iso: string) =>
  new Date(iso).toLocaleString([], { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' });

export default function ScheduleTable({ rows, gates, onDelay, onCancel }: Props) {
  const [drafts, setDrafts] = useState<Record<number, string>>({});
  const codeOf = (id: number) => gates.find((g) => g.id === id)?.code ?? String(id);

  if (rows.length === 0) {
    return <p className="text-slate-400">No flights in this window yet. Assign one with the form.</p>;
  }

  return (
    <div className="overflow-x-auto">
      <table className="w-full min-w-[640px] border-collapse text-left text-sm">
        <thead className="text-slate-400">
          <tr>
            <th className="p-2 font-medium">Flight</th>
            <th className="p-2 font-medium">Gate</th>
            <th className="p-2 font-medium">Status</th>
            <th className="p-2 font-medium">Arrives</th>
            <th className="p-2 font-medium">Leaves</th>
            <th className="p-2 font-medium">Delay (min)</th>
            <th className="p-2" />
          </tr>
        </thead>
        <tbody>
          {rows.map((a) => (
            <tr key={a.id} className="border-t border-slate-800">
              <td className="p-2 font-semibold text-amber-300">{a.flightNumber}</td>
              <td className="p-2">{codeOf(a.gateId)}</td>
              <td className="p-2">
                <span className={a.status === 'DELAYED' ? 'text-amber-300' : 'text-emerald-300'}>
                  {a.status === 'DELAYED' ? `Delayed ${a.delayMinutes} min` : 'On time'}
                </span>
              </td>
              <td className="p-2">{fmt(a.startTime)}</td>
              <td className="p-2">{fmt(a.endTime)}</td>
              <td className="p-2">
                <span className="flex items-center gap-2">
                  <input
                    type="number" min={0} max={1440} aria-label={`Delay for ${a.flightNumber}`}
                    className="w-20 rounded border border-slate-700 bg-slate-900 px-2 py-1"
                    value={drafts[a.id] ?? String(a.delayMinutes)}
                    onChange={(e) => setDrafts({ ...drafts, [a.id]: e.target.value })}
                  />
                  <button
                    className="rounded border border-slate-700 px-2 py-1 hover:border-amber-400"
                    onClick={() => onDelay(a, Number(drafts[a.id] ?? a.delayMinutes))}
                  >
                    Update delay
                  </button>
                </span>
              </td>
              <td className="p-2">
                <button className="text-slate-400 underline hover:text-slate-100" onClick={() => onCancel(a)}>
                  Cancel flight
                </button>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
