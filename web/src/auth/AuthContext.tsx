import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { api, session } from '../api/client';
import type { PermissionGroupInfo, UserDto } from '../api/types';
import { GUEST_FALLBACK, hasGroup, type GroupCode } from '../lib/permissions';

interface Ctx {
  user: UserDto | null;
  loading: boolean; // đang khôi phục phiên bằng cookie refresh
  /** Đã tải xong quyền của người dùng hiện tại (hoặc của khách). */
  permsReady: boolean;
  /** Tên vai trò để hiển thị (vai trò tự tạo có tên riêng). */
  roleName: string;
  groups: PermissionGroupInfo[];
  can: (code: string) => boolean;
  canGroup: (group: GroupCode) => boolean;
  login: (email: string, password: string) => Promise<void>;
  register: (email: string, password: string, displayName: string) => Promise<void>;
  logout: () => Promise<void>;
}
const AuthCtx = createContext<Ctx | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const qc = useQueryClient();
  const [user, setUser] = useState<UserDto | null>(null);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    const unsubscribe = session.subscribe((_t, u) => setUser(u));
    return () => { unsubscribe(); };
  }, []);
  useEffect(() => {
    let alive = true;
    api.restore().finally(() => { if (alive) setLoading(false); });
    return () => { alive = false; };
  }, []);

  // Đổi người dùng → dữ liệu `state` cá nhân trong cache không còn đúng.
  const userId = user?.id ?? null;
  useEffect(() => { qc.invalidateQueries(); }, [userId, qc]);

  // Quyền theo ma trận phân quyền; khách cũng gọi được. Đổi người dùng thì tải lại (khoá theo userId).
  const permsQuery = useQuery({
    queryKey: ['permissions', userId],
    queryFn: api.permissions,
    enabled: !loading,
    staleTime: 60_000,
    refetchOnWindowFocus: true,
  });
  const data = permsQuery.data;
  const perms = useMemo(() => new Set(data?.permissions ?? (user ? [] : GUEST_FALLBACK)), [data, user]);
  const groups = useMemo(() => data?.groups ?? [], [data]);

  const can = useCallback((code: string) => perms.has(code), [perms]);
  const canGroup = useCallback((group: GroupCode) => hasGroup(perms, groups, group), [perms, groups]);

  const login = useCallback(async (e: string, p: string) => { await api.login(e, p); }, []);
  const register = useCallback(async (e: string, p: string, n: string) => { await api.register(e, p, n); }, []);
  const logout = useCallback(async () => { await api.logout(); qc.clear(); }, [qc]);

  const permsReady = !loading && !!data;
  const roleName = data?.roleName ?? (user ? user.role : 'Khách');
  const value = useMemo(() => ({ user, loading, permsReady, roleName, groups, can, canGroup, login, register, logout }),
    [user, loading, permsReady, roleName, groups, can, canGroup, login, register, logout]);
  return <AuthCtx.Provider value={value}>{children}</AuthCtx.Provider>;
}

export function useAuth(): Ctx {
  const c = useContext(AuthCtx);
  if (!c) throw new Error('useAuth ngoài AuthProvider');
  return c;
}
