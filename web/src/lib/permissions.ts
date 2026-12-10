/**
 * Mã quyền (khớp backend security/Permission.java) và các hàm thuần cho menu, route và ma trận phân quyền.
 * Web chỉ dùng để ẩn/hiện; backend kiểm tra lại ở từng API.
 */
import type { PermissionGroupInfo } from '../api/types';

export const P = {
  DASHBOARD_VIEW: 'dashboard.view',
  DASHBOARD_GOAL: 'dashboard.goal',
  ARTICLES_READ: 'articles.read',
  ARTICLES_TRACK: 'articles.track',
  ARTICLES_SAVE: 'articles.save',
  ARTICLES_AI_CHAT: 'articles.ai.chat',
  QUESTIONS_VIEW: 'questions.view',
  QUESTIONS_ANSWER: 'questions.answer',
  QUESTIONS_SAVE: 'questions.save',
  QUIZ_TAKE: 'quiz.take',
  EXAMS_VIEW: 'exams.view',
  EXAMS_TAKE: 'exams.take',
  MOCK_RUN: 'mock.run',
  TUTOR_CHAT: 'tutor.chat',
  TUTOR_REPORT: 'tutor.report',
  REVIEW_RUN: 'review.run',
  PROGRESS_VIEW: 'progress.view',
  SAVED_VIEW: 'saved.view',
  ADMIN_OVERVIEW: 'admin.overview',
  ADMIN_CONTENT_RELOAD: 'admin.content.reload',
  ADMIN_USERS_VIEW: 'admin.users.view',
  ADMIN_USERS_ACTIVITY: 'admin.users.activity',
  ADMIN_USERS_LOCK: 'admin.users.lock',
  ADMIN_USERS_QUOTA: 'admin.users.quota',
  ADMIN_USERS_ROLE: 'admin.users.role',
  ADMIN_REPORTS_RESOLVE: 'admin.reports.resolve',
  ADMIN_AI_VIEW: 'admin.ai.view',
  ADMIN_AI_EDIT: 'admin.ai.edit',
  ADMIN_AUDIT_OWN: 'admin.audit.own',
  ADMIN_AUDIT_ALL: 'admin.audit.all',
  ADMIN_ROLES_VIEW: 'admin.roles.view',
  ADMIN_ROLES_MANAGE: 'admin.roles.manage',
} as const;

export type PermCode = (typeof P)[keyof typeof P];

/** Mã nhóm (khớp backend security/PermissionGroup.java). */
export type GroupCode = 'DASHBOARD' | 'ARTICLES' | 'QUESTIONS' | 'QUIZ' | 'EXAMS' | 'MOCK' | 'TUTOR' | 'REVIEW' | 'PROGRESS' | 'SAVED' | 'ADMIN';

/** Quyền mặc định của khách, dùng tạm khi chưa tải xong /api/permissions (tránh menu nhấp nháy). */
export const GUEST_FALLBACK: readonly string[] = [P.ARTICLES_READ, P.QUIZ_TAKE];

/** Nhóm có ít nhất một quyền trong `perms` → mục menu hiện, route vào được. */
export function hasGroup(perms: ReadonlySet<string>, groups: readonly PermissionGroupInfo[], group: GroupCode): boolean {
  const g = groups.find((x) => x.code === group);
  if (!g) return prefixFallback(perms, group);
  return g.permissions.some((p) => perms.has(p.code));
}

/** Khi chưa có danh mục từ API: suy nhóm từ tiền tố mã quyền. */
function prefixFallback(perms: ReadonlySet<string>, group: GroupCode): boolean {
  const prefix: Record<GroupCode, string> = {
    DASHBOARD: 'dashboard.', ARTICLES: 'articles.', QUESTIONS: 'questions.', QUIZ: 'quiz.', EXAMS: 'exams.', MOCK: 'mock.',
    TUTOR: 'tutor.', REVIEW: 'review.', PROGRESS: 'progress.', SAVED: 'saved.', ADMIN: 'admin.',
  };
  for (const p of perms) if (p.startsWith(prefix[group])) return true;
  return false;
}

// ---------------- Ma trận phân quyền ----------------

export type CellState = 'all' | 'some' | 'none';

/** Trạng thái ô nhóm của một vai trò: đủ / một phần / không có. Với khách, chỉ tính quyền khách dùng được. */
export function groupState(perms: ReadonlySet<string>, group: PermissionGroupInfo, guest = false): CellState {
  const codes = group.permissions.filter((p) => !guest || p.guestAllowed).map((p) => p.code);
  const on = codes.filter((c) => perms.has(c)).length;
  if (codes.length === 0 || on === 0) return 'none';
  return on === codes.length ? 'all' : 'some';
}

/** Bấm ô nhóm: đang đủ → tắt hết; còn lại → bật hết (chỉ những quyền sửa được). */
export function toggleGroup(perms: ReadonlySet<string>, group: PermissionGroupInfo, guest = false): Set<string> {
  const next = new Set(perms);
  const codes = group.permissions.filter((p) => !guest || p.guestAllowed).map((p) => p.code);
  const turnOn = groupState(perms, group, guest) !== 'all';
  for (const c of codes) if (turnOn) next.add(c); else next.delete(c);
  return next;
}

/** Phần thay đổi giữa quyền gốc và quyền đang sửa (gửi lên PUT /api/admin/roles/{code}/permissions). */
export function diffPerms(original: ReadonlySet<string>, edited: ReadonlySet<string>): { add: string[]; remove: string[] } {
  const add = [...edited].filter((c) => !original.has(c)).sort();
  const remove = [...original].filter((c) => !edited.has(c)).sort();
  return { add, remove };
}
