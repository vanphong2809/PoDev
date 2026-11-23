import { describe, expect, it } from 'vitest';
import type { PermissionGroupInfo } from '../api/types';
import { diffPerms, groupState, hasGroup, toggleGroup } from './permissions';

const perm = (code: string, guestAllowed = false) => ({ code, label: code, sensitive: false, guestAllowed });
const ARTICLES: PermissionGroupInfo = {
  code: 'ARTICLES', label: 'Bài viết', menuPath: '/articles',
  permissions: [perm('articles.read', true), perm('articles.track'), perm('articles.save')],
};
const TUTOR: PermissionGroupInfo = { code: 'TUTOR', label: 'AI', menuPath: '/tutor', permissions: [perm('tutor.chat'), perm('tutor.report')] };

describe('permissions', () => {
  it('vào được nhóm khi có ít nhất một quyền trong nhóm', () => {
    expect(hasGroup(new Set(['articles.read']), [ARTICLES, TUTOR], 'ARTICLES')).toBe(true);
    expect(hasGroup(new Set(['articles.read']), [ARTICLES, TUTOR], 'TUTOR')).toBe(false);
    // chưa có danh mục: suy từ tiền tố
    expect(hasGroup(new Set(['admin.overview']), [], 'ADMIN')).toBe(true);
    expect(hasGroup(new Set(['quiz.take']), [], 'ADMIN')).toBe(false);
  });

  it('trạng thái ô nhóm: đủ, một phần, không có', () => {
    expect(groupState(new Set(['articles.read', 'articles.track', 'articles.save']), ARTICLES)).toBe('all');
    expect(groupState(new Set(['articles.read']), ARTICLES)).toBe('some');
    expect(groupState(new Set(), ARTICLES)).toBe('none');
    // khách chỉ tính quyền khách dùng được
    expect(groupState(new Set(['articles.read']), ARTICLES, true)).toBe('all');
    expect(groupState(new Set(), TUTOR, true)).toBe('none');
  });

  it('bấm ô nhóm: đủ thì tắt hết, còn lại bật hết', () => {
    expect([...toggleGroup(new Set(['articles.read']), ARTICLES)].sort()).toEqual(['articles.read', 'articles.save', 'articles.track']);
    expect([...toggleGroup(new Set(['articles.read', 'articles.track', 'articles.save', 'x']), ARTICLES)]).toEqual(['x']);
    expect([...toggleGroup(new Set(), ARTICLES, true)]).toEqual(['articles.read']);
  });

  it('chỉ gửi phần thay đổi', () => {
    expect(diffPerms(new Set(['a', 'b']), new Set(['b', 'c']))).toEqual({ add: ['c'], remove: ['a'] });
    expect(diffPerms(new Set(['a']), new Set(['a']))).toEqual({ add: [], remove: [] });
  });
});
