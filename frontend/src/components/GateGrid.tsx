import type { GateAvailability, GateState } from '../api';

interface Props {
  gates: GateAvailability[];
  selectedId: number | null;
  onSelect: (id: number) => void;
}

const STYLES: Record<GateState, string> = {
  AVAILABLE: 'border-emerald-600 bg-emerald-950 text-emerald-200',
  OCCUPIED: 'border-amber-500 bg-amber-950 text-amber-200',
  MAINTENANCE: 'border-slate-600 bg-slate-900 text-slate-400',
};
const LABELS: Record<GateState, string> = { AVAILABLE: 'Available', OCCUPIED: 'Occupied', MAINTENANCE: 'Maintenance' };

export default function GateGrid({ gates, selectedId, onSelect }: Props) {
  return (
    <div>
      <ul className="grid grid-cols-2 gap-2 sm:grid-cols-4 lg:grid-cols-5">
        {gates.map((g) => (
          <li key={g.id}>
            <button
              onClick={() => onSelect(g.id)}
              aria-pressed={g.id === selectedId}
              className={`w-full rounded border px-3 py-2 text-left ${STYLES[g.status]} ${
                g.id === selectedId ? 'ring-2 ring-white' : ''
              }`}
            >
              <span className="block text-lg font-semibold">{g.code}</span>
              <span className="block text-xs">{LABELS[g.status]}</span>
            </button>
          </li>
        ))}
      </ul>
      <p className="mt-2 text-xs text-slate-400">
        Status is for the time window in the booking form below.
      </p>
    </div>
  );
}
