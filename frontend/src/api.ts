export interface Gate { id: number; code: string; terminal: string }
export type GateState = 'AVAILABLE' | 'OCCUPIED' | 'MAINTENANCE';
export interface GateAvailability extends Gate { status: GateState }
export interface Allocation {
  id: number;
  gateId: number;
  flightNumber: string;
  startTime: string;
  endTime: string;
  status: 'ON_TIME' | 'DELAYED';
  delayMinutes: number;
}
export interface Timed<T> {
  data: T;
  cache: 'HIT' | 'MISS' | null; // X-Cache header
  serverMs: number | null;      // X-Query-Time-Ms header
  clientMs: number;             // full round trip measured in the browser
}
export interface AllocationBody { gateId: number; flightNumber: string; startTime: string; endTime: string }

export class ApiError extends Error {
  constructor(public status: number, message: string) {
    super(message);
  }
}

export async function request<T>(path: string, init?: RequestInit): Promise<Timed<T>> {
  const started = performance.now();
  const res = await fetch(path, { headers: { 'Content-Type': 'application/json' }, ...init });
  const clientMs = performance.now() - started;
  if (!res.ok) {
    const problem = (await res.json().catch(() => ({}))) as { detail?: string };
    throw new ApiError(res.status, problem.detail ?? `Request failed (${res.status})`);
  }
  const cache = res.headers.get('X-Cache');
  const server = res.headers.get('X-Query-Time-Ms');
  const data = (res.status === 204 ? null : await res.json()) as T;
  return {
    data,
    cache: cache === 'HIT' || cache === 'MISS' ? cache : null,
    serverMs: server === null ? null : Number(server),
    clientMs,
  };
}

export const createAllocation = (body: AllocationBody, idempotencyKey?: string) =>
  request<Allocation>('/api/v1/assignments', {
    method: 'POST',
    body: JSON.stringify(body),
    headers: { 'Content-Type': 'application/json', ...(idempotencyKey ? { 'Idempotency-Key': idempotencyKey } : {}) },
  });

export const setDelay = (id: number, delayMinutes: number) =>
  request<Allocation>(`/api/v1/assignments/${id}/delay`, { method: 'PUT', body: JSON.stringify({ delayMinutes }) });

export const cancelAllocation = (id: number) => request<null>(`/api/v1/assignments/${id}`, { method: 'DELETE' });
