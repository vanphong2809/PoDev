import { createContext, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';

export type ThemeMode = 'light' | 'dark' | 'system';
interface Ctx { mode: ThemeMode; setMode: (m: ThemeMode) => void; isDark: boolean }
const ThemeCtx = createContext<Ctx | null>(null);

const KEY = 'iv-theme';
const prefersDark = () => typeof matchMedia !== 'undefined' && matchMedia('(prefers-color-scheme: dark)').matches;

export function ThemeProvider({ children }: { children: ReactNode }) {
  const [mode, setModeState] = useState<ThemeMode>(() => {
    try { return (localStorage.getItem(KEY) as ThemeMode) || 'system'; } catch { return 'system'; }
  });
  const [sysDark, setSysDark] = useState(prefersDark);

  useEffect(() => {
    const mq = matchMedia('(prefers-color-scheme: dark)');
    const on = () => setSysDark(mq.matches);
    mq.addEventListener('change', on);
    return () => mq.removeEventListener('change', on);
  }, []);

  const isDark = mode === 'dark' || (mode === 'system' && sysDark);
  useEffect(() => { document.documentElement.classList.toggle('dark', isDark); }, [isDark]);

  const value = useMemo<Ctx>(() => ({
    mode, isDark,
    setMode: (m) => { setModeState(m); try { localStorage.setItem(KEY, m); } catch { /* private mode */ } },
  }), [mode, isDark]);
  return <ThemeCtx.Provider value={value}>{children}</ThemeCtx.Provider>;
}

export function useTheme(): Ctx {
  const c = useContext(ThemeCtx);
  if (!c) throw new Error('useTheme ngoài ThemeProvider');
  return c;
}
