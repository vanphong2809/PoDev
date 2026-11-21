import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { api, session } from '../api/client';
import type { UserDto } from '../api/types';

interface Ctx {
  user: UserDto | null; loading: boolean;
  login: (e: string, p: string) => Promise<void>;
  register: (e: string, p: string, n: string) => Promise<void>;
  logout: () => Promise<void>;
}
const AuthCtx = createContext<Ctx | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const qc = useQueryClient();
  const [user, setUser] = useState<UserDto | null>(null);
  const [loading, setLoading] = useState(true);

  useEffect(() => session.subscribe(setUser), []);
  useEffect(() => {
    let alive = true;
    api.restore().finally(() => { if (alive) setLoading(false); });
    return () => { alive = false; };
  }, []);
  const uid = user?.id ?? null;
  useEffect(() => { qc.invalidateQueries(); }, [uid, qc]);

  const login = useCallback(async (e: string, p: string) => { await api.login(e, p); }, []);
  const register = useCallback(async (e: string, p: string, n: string) => { await api.register(e, p, n); }, []);
  const logout = useCallback(async () => { await api.logout(); qc.clear(); }, [qc]);
  const value = useMemo(() => ({ user, loading, login, register, logout }), [user, loading, login, register, logout]);
  return <AuthCtx.Provider value={value}>{children}</AuthCtx.Provider>;
}
export function useAuth(): Ctx {
  const c = useContext(AuthCtx);
  if (!c) throw new Error('useAuth ngoài AuthProvider');
  return c;
}
