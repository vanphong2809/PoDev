/**
 * Vai trò có sẵn của hệ thống (khớp backend RolePermissions). Vai trò tự tạo có mã và tên riêng, lấy từ API;
 * quyền của mọi vai trò nằm trong ma trận phân quyền (lib/permissions.ts), không suy từ tên vai trò.
 */
export const SYSTEM_ROLE_LABEL: Record<string, string> = {
  SUPER_ADMIN: 'Super Admin', ADMIN: 'Admin', DEVELOPER: 'Developer', GUEST: 'Khách',
};

/** Tên hiển thị: ưu tiên tên từ API, rồi tên vai trò hệ thống, cuối cùng là mã. */
export const roleLabel = (code?: string | null, name?: string | null) =>
  name || (code ? SYSTEM_ROLE_LABEL[code] ?? code : 'Khách');

export const isSuperAdmin = (r?: string | null) => r === 'SUPER_ADMIN';
