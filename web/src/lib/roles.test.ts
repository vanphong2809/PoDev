import { describe, expect, it } from 'vitest';
import { isStaff, isSuperAdmin, roleLabel } from './roles';

describe('roles', () => {
  it('chỉ Super Admin và Admin vào được khu Quản trị', () => {
    expect(isStaff('SUPER_ADMIN')).toBe(true);
    expect(isStaff('ADMIN')).toBe(true);
    expect(isStaff('DEVELOPER')).toBe(false);
    expect(isStaff(undefined)).toBe(false);
  });
  it('nhãn vai trò', () => {
    expect(roleLabel('DEVELOPER')).toBe('Developer');
    expect(roleLabel(null)).toBe('Khách');
    expect(isSuperAdmin('ADMIN')).toBe(false);
  });
});
