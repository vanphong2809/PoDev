import type { SVGProps } from 'react';

// Bộ icon nội bộ (stroke 1.75, 24x24) — không phụ thuộc thư viện icon.
type P = SVGProps<SVGSVGElement> & { size?: number };
const base = (size = 18): SVGProps<SVGSVGElement> => ({
  width: size, height: size, viewBox: '0 0 24 24', fill: 'none', stroke: 'currentColor',
  strokeWidth: 1.75, strokeLinecap: 'round', strokeLinejoin: 'round', 'aria-hidden': true,
});
const mk = (d: string) => ({ size, ...p }: P) => <svg {...base(size)} {...p}><path d={d} /></svg>;

export const IconHome = mk('M3 11l9-8 9 8M5 10v10h5v-6h4v6h5V10');
export const IconBook = mk('M4 5a2 2 0 012-2h13v16H6a2 2 0 00-2 2V5zM4 19a2 2 0 002 2h13');
export const IconHelp = mk('M12 22a10 10 0 100-20 10 10 0 000 20zM9.5 9a2.5 2.5 0 114 2c-1 .7-1.5 1.2-1.5 2.5M12 17h.01');
export const IconRepeat = mk('M17 2l4 4-4 4M3 11V9a3 3 0 013-3h15M7 22l-4-4 4-4M21 13v2a3 3 0 01-3 3H3');
export const IconChart = mk('M4 20V10M10 20V4M16 20v-7M22 20H2');
export const IconBookmark = mk('M6 3h12v18l-6-4-6 4V3z');
export const IconSettings = mk('M12 15a3 3 0 100-6 3 3 0 000 6zM19.4 15a1.7 1.7 0 00.3 1.8l.1.1a2 2 0 11-2.8 2.8l-.1-.1a1.7 1.7 0 00-1.8-.3 1.7 1.7 0 00-1 1.5V21a2 2 0 11-4 0v-.1a1.7 1.7 0 00-1.1-1.5 1.7 1.7 0 00-1.8.3l-.1.1a2 2 0 11-2.8-2.8l.1-.1a1.7 1.7 0 00.3-1.8 1.7 1.7 0 00-1.5-1H3a2 2 0 110-4h.1a1.7 1.7 0 001.5-1.1 1.7 1.7 0 00-.3-1.8l-.1-.1a2 2 0 112.8-2.8l.1.1a1.7 1.7 0 001.8.3H9a1.7 1.7 0 001-1.5V3a2 2 0 114 0v.1a1.7 1.7 0 001 1.5 1.7 1.7 0 001.8-.3l.1-.1a2 2 0 112.8 2.8l-.1.1a1.7 1.7 0 00-.3 1.8V9a1.7 1.7 0 001.5 1H21a2 2 0 110 4h-.1a1.7 1.7 0 00-1.5 1z');
export const IconSearch = mk('M11 19a8 8 0 100-16 8 8 0 000 16zM21 21l-4.3-4.3');
export const IconSun = mk('M12 17a5 5 0 100-10 5 5 0 000 10zM12 1v2M12 21v2M4.2 4.2l1.4 1.4M18.4 18.4l1.4 1.4M1 12h2M21 12h2M4.2 19.8l1.4-1.4M18.4 5.6l1.4-1.4');
export const IconMoon = mk('M21 12.8A9 9 0 1111.2 3a7 7 0 009.8 9.8z');
export const IconCheck = mk('M20 6L9 17l-5-5');
export const IconX = mk('M18 6L6 18M6 6l12 12');
export const IconChevronRight = mk('M9 18l6-6-6-6');
export const IconChevronLeft = mk('M15 18l-6-6 6-6');
export const IconClock = mk('M12 22a10 10 0 100-20 10 10 0 000 20zM12 6v6l4 2');
export const IconFlame = mk('M12 22c4 0 7-2.7 7-7 0-3-1.6-5-3-6.5-.4 1.4-1.2 2.3-2.2 2.8C14 8 12.5 4.5 9 2c.5 3-1 4.6-2.5 6.5C5.3 10 5 12 5 15c0 4.3 3 7 7 7z');
export const IconStar = mk('M12 2l3.1 6.3 6.9 1-5 4.9 1.2 6.8-6.2-3.3-6.2 3.3L8 14.2 3 9.3l6.9-1L12 2z');
export const IconLogOut = mk('M9 21H5a2 2 0 01-2-2V5a2 2 0 012-2h4M16 17l5-5-5-5M21 12H9');
export const IconPlay = mk('M6 4l14 8-14 8V4z');
export const IconPause = mk('M8 4v16M16 4v16');
export const IconLink = mk('M10 13a5 5 0 007.5.5l3-3a5 5 0 00-7-7l-1.7 1.7M14 11a5 5 0 00-7.5-.5l-3 3a5 5 0 007 7l1.7-1.7');
export const IconLightbulb = mk('M9 18h6M10 22h4M12 2a7 7 0 00-4 12.7c.6.5 1 1.3 1 2.1V17h6v-.2c0-.8.4-1.6 1-2.1A7 7 0 0012 2z');
export const IconAlert = mk('M12 9v4M12 17h.01M10.3 3.9L1.8 18a2 2 0 001.7 3h17a2 2 0 001.7-3L13.7 3.9a2 2 0 00-3.4 0z');
export const IconMessage = mk('M21 15a2 2 0 01-2 2H7l-4 4V5a2 2 0 012-2h14a2 2 0 012 2v10z');
export const IconMenu = mk('M3 6h18M3 12h18M3 18h18');
export const IconList = mk('M8 6h13M8 12h13M8 18h13M3 6h.01M3 12h.01M3 18h.01');
export const IconRefresh = mk('M21 12a9 9 0 11-3-6.7L21 8M21 3v5h-5');
