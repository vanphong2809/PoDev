import { describe, expect, it } from 'vitest';
import { isSuperAdmin, roleLabel } from './roles';

describe('roles', () => {
  it('nhãn vai trò: tên từ API, rồi tên hệ thống, rồi mã', () => {
    expect(roleLabel('DEVELOPER')).toBe('Developer');
    expect(roleLabel('BIEN_TAP_VIEN', 'Biên tập viên')).toBe('Biên tập viên');
    expect(roleLabel('BIEN_TAP_VIEN')).toBe('BIEN_TAP_VIEN');
    expect(roleLabel(null)).toBe('Khách');
  });
  it('Super Admin', () => {
    expect(isSuperAdmin('SUPER_ADMIN')).toBe(true);
    expect(isSuperAdmin('ADMIN')).toBe(false);
  });
});
