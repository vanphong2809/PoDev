import { createContext, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { useColorScheme } from 'react-native';
import AsyncStorage from '@react-native-async-storage/async-storage';

// Indigo Ink — cùng token với web (light/dark).
export interface Colors {
  bg: string; subtle: string; card: string; border: string; text: string; subtext: string; tertiary: string;
  brand: string; brandSoft: string; brandText: string; onBrand: string;
  success: string; successBg: string; warning: string; warningBg: string; error: string; errorBg: string; info: string; infoBg: string;
  codeBg: string; codeBorder: string; codeText: string; codeMuted: string;
}
export const LIGHT: Colors = {
  bg: '#ffffff', subtle: '#fafafa', card: '#ffffff', border: '#e4e4e7', text: '#18181b', subtext: '#52525b', tertiary: '#71717a',
  brand: '#4f46e5', brandSoft: '#eef2ff', brandText: '#4338ca', onBrand: '#ffffff',
  success: '#15803d', successBg: '#dcfce7', warning: '#b45309', warningBg: '#fef3c7', error: '#b91c1c', errorBg: '#fee2e2', info: '#1d4ed8', infoBg: '#dbeafe',
  codeBg: '#18181b', codeBorder: '#27272a', codeText: '#e4e4e7', codeMuted: '#8e8e98',
};
export const DARK: Colors = {
  bg: '#09090b', subtle: '#111113', card: '#18181b', border: '#27272a', text: '#f4f4f5', subtext: '#a1a1aa', tertiary: '#8e8e98',
  brand: '#4f46e5', brandSoft: '#1e1b4b', brandText: '#a5b4fc', onBrand: '#ffffff',
  success: '#4ade80', successBg: '#14532d', warning: '#fbbf24', warningBg: '#451a03', error: '#f87171', errorBg: '#450a0a', info: '#60a5fa', infoBg: '#172554',
  codeBg: '#111113', codeBorder: '#27272a', codeText: '#e4e4e7', codeMuted: '#8e8e98',
};

export type ThemeMode = 'light' | 'dark' | 'system';
interface Ctx { mode: ThemeMode; setMode: (m: ThemeMode) => void; isDark: boolean; c: Colors }
const ThemeCtx = createContext<Ctx>({ mode: 'system', setMode: () => {}, isDark: false, c: LIGHT });
const KEY = 'iv-theme';

export function ThemeProvider({ children }: { children: ReactNode }) {
  const sys = useColorScheme();
  const [mode, setModeState] = useState<ThemeMode>('system');
  useEffect(() => { AsyncStorage.getItem(KEY).then((v) => { if (v === 'light' || v === 'dark' || v === 'system') setModeState(v); }).catch(() => {}); }, []);
  const isDark = mode === 'dark' || (mode === 'system' && sys === 'dark');
  const value = useMemo<Ctx>(() => ({
    mode, isDark, c: isDark ? DARK : LIGHT,
    setMode: (m) => { setModeState(m); AsyncStorage.setItem(KEY, m).catch(() => {}); },
  }), [mode, isDark]);
  return <ThemeCtx.Provider value={value}>{children}</ThemeCtx.Provider>;
}
export const useTheme = () => useContext(ThemeCtx);
