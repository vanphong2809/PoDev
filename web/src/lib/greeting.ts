export function greeting(hour: number): string {
  if (hour < 11) return 'Chào buổi sáng';
  if (hour < 14) return 'Chào buổi trưa';
  if (hour < 18) return 'Chào buổi chiều';
  return 'Chào buổi tối';
}

/** Tên gọi: từ cuối của tên hiển thị ("Nguyễn Văn Nam" → "Nam"). */
export function callName(displayName: string): string {
  const parts = displayName.trim().split(/\s+/);
  return parts[parts.length - 1] || displayName;
}

/** "Nguyễn Văn Nam" → "NN"; một từ → hai chữ cái đầu. */
export function initials(name: string): string {
  const w = name.trim().split(/\s+/).filter(Boolean);
  if (w.length === 0) return '?';
  const s = w.length === 1 ? w[0].slice(0, 2) : w[0][0] + w[w.length - 1][0];
  return s.toUpperCase();
}
