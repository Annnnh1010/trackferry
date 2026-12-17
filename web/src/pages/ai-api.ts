import { ApiError } from '../api';

const path = '/api/ai-mode';
export async function send(method: string, route = '', data?: unknown, signal?: AbortSignal) {
  const response = await fetch(path + route, { method, signal, headers: { 'X-Requested-With': 'trackferry', 'Content-Type': 'application/json' }, body: data === undefined ? undefined : JSON.stringify(data) });
  if (!response.ok) {
    const result = await response.json().catch(() => ({}));
    throw new ApiError(response.status, result.error, result.message ?? '无法连接 TrackFerry');
  }
  return response;
}
export const aiJSON = async <T,>(method: string, route = '', data?: unknown, signal?: AbortSignal): Promise<T> => (await send(method, route, data, signal)).json();
