import { createContext, useContext, type ReactNode } from 'react';
import type { Session } from './api';
import { resolveSessionCapabilities, type SessionCapabilities } from './permissions';

export type SessionInfo = SessionCapabilities;
export const buildSessionInfo = resolveSessionCapabilities;

const SessionCtx = createContext<SessionInfo>(resolveSessionCapabilities(null));

export function SessionProvider({ session, children }: { session: Session | null; children: ReactNode }) {
  return <SessionCtx.Provider value={resolveSessionCapabilities(session)}>{children}</SessionCtx.Provider>;
}

export function useSession(): SessionInfo {
  return useContext(SessionCtx);
}
