/** Vai trò người dùng (khớp backend domain/Role). Khách = chưa đăng nhập. */
export type RoleName = 'SUPER_ADMIN' | 'ADMIN' | 'DEVELOPER';

export const ROLE_LABEL: Record<RoleName, string> = { SUPER_ADMIN: 'Super Admin', ADMIN: 'Admin', DEVELOPER: 'Developer' };

export const roleLabel = (r?: string | null) => (r && r in ROLE_LABEL ? ROLE_LABEL[r as RoleName] : r ?? 'Khách');

/** Vào được khu Quản trị (Super Admin hoặc Admin). */
export const isStaff = (r?: string | null) => r === 'SUPER_ADMIN' || r === 'ADMIN';

export const isSuperAdmin = (r?: string | null) => r === 'SUPER_ADMIN';
