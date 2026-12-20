import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, api } from '../api/client';
import type { PermissionGroupInfo, PermissionInfo, PermissionMatrix, RoleInfo } from '../api/types';
import { useAuth } from '../auth/AuthContext';
import { Async, Button, cx } from '../components/ui';
import { P, diffPerms, groupState, type CellState } from '../lib/permissions';

/*
 * Tab "Phân quyền" (thiết kế Subframe: Web/Admin/Phân quyền và Web/Admin/Phân quyền – Hộp thoại).
 * Hàng: nhóm chức năng (mục menu) và chức năng; cột: vai trò. Sửa trên bảng, xem lại rồi lưu từng vai trò kèm version.
 */

const CARD = 'rounded-xl border border-neutral-border bg-surface-card';
const INPUT = 'h-10 w-full rounded-md border border-strong-border bg-default-background px-3 text-body text-default-font placeholder:text-tertiary-font focus:border-brand-600 focus:outline focus:outline-2 focus:outline-brand-200';
const COL = 'flex w-28 flex-none items-center justify-center';
const errMsg = (e: unknown) => (e instanceof ApiError ? e.message : 'Có lỗi xảy ra, vui lòng thử lại.');

const SA = 'SUPER_ADMIN';
const GUEST = 'GUEST';
const ON_PATH = 'M9 16.2l-3.5-3.5L4 14.2l5 5 11-11-1.5-1.5z';

type Edits = Record<string, Set<string>>;

// ---------------------------------------------------------------- ô của ma trận

function Box({ state, locked, changed, disabled, onClick, label }: {
  state: CellState; locked?: boolean; changed?: boolean; disabled?: boolean; onClick?: () => void; label: string;
}) {
  const filled = state !== 'none';
  const box = (
    <span aria-hidden className={cx('flex h-5 w-5 flex-none items-center justify-center rounded-sm',
      locked ? 'bg-neutral-400' : filled ? 'bg-brand-600' : cx('border bg-default-background', changed ? 'border-warning-600' : 'border-neutral-300'))}>
      {state === 'all' && <svg viewBox="0 0 24 24" width={14} height={14} className="text-on-brand"><path d={ON_PATH} fill="currentColor" /></svg>}
      {state === 'some' && <span className="h-0.5 w-2.5 bg-on-brand" />}
    </span>
  );
  const wrapped = <span className={cx('flex items-center justify-center rounded-md p-1.5', changed && 'bg-warning-100')}>{box}</span>;
  if (locked || !onClick) return <span className={COL} title={locked ? 'Super Admin luôn có toàn quyền' : undefined}>{wrapped}</span>;
  return (
    <span className={COL}>
      <button type="button" role="checkbox" aria-checked={state === 'all' ? true : state === 'some' ? 'mixed' : false}
        aria-label={label} disabled={disabled} onClick={onClick}
        className="rounded-md hover:bg-neutral-100 disabled:cursor-not-allowed disabled:opacity-50">{wrapped}</button>
    </span>
  );
}

const NotApplicable = () => <span className={cx(COL, 'text-body text-tertiary-font')} title="Khách không dùng được (cần đăng nhập)">—</span>;

const Chevron = ({ open }: { open: boolean }) => (
  <svg viewBox="0 0 24 24" width={16} height={16} aria-hidden className="flex-none text-subtext-color">
    <path d={open ? 'M6 9l6 6 6-6-1.4-1.4L12 12.2 7.4 7.6z' : 'M9 6l6 6-6 6-1.4-1.4 4.6-4.6-4.6-4.6z'} fill="currentColor" />
  </svg>
);

const Sensitive = () => <span className="rounded-md bg-error-100 px-2 py-0.5 text-caption-bold text-error-800">Nhạy cảm</span>;

// ---------------------------------------------------------------- tab chính

export default function PermissionMatrixTab() {
  const q = useQuery({ queryKey: ['admin-matrix'], queryFn: api.adminMatrix });
  return <Async q={q} rows={6}>{(m) => <MatrixEditor m={m} />}</Async>;
}

function MatrixEditor({ m }: { m: PermissionMatrix }) {
  const qc = useQueryClient();
  const { can, user } = useAuth();
  const canManage = can(P.ADMIN_ROLES_MANAGE);
  const actorIsSa = user?.role === SA;
  const [edits, setEdits] = useState<Edits>({});
  const [collapsed, setCollapsed] = useState<Set<string>>(new Set());
  const [search, setSearch] = useState('');
  const [dialog, setDialog] = useState<'create' | 'review' | 'manage' | null>(null);

  // Ma trận tải lại (sau khi lưu hoặc người khác sửa) thì bỏ phần đang sửa của vai trò đã đổi version.
  const versions = useRef<Record<string, number>>({});
  useEffect(() => {
    const changed = m.roles.filter((r) => versions.current[r.code] !== undefined && versions.current[r.code] !== r.version).map((r) => r.code);
    versions.current = Object.fromEntries(m.roles.map((r) => [r.code, r.version]));
    if (changed.length) setEdits((e) => Object.fromEntries(Object.entries(e).filter(([k]) => !changed.includes(k))));
  }, [m]);

  const original = useMemo(() => Object.fromEntries(m.roles.map((r) => [r.code, new Set(r.permissions)])), [m]);
  const permsOf = (code: string) => edits[code] ?? original[code];
  const setPerms = (code: string, next: Set<string>) => setEdits((e) => ({ ...e, [code]: next }));

  /** Quyền người đang sửa được cấp/thu: Super Admin mọi quyền, người khác chỉ quyền mình có (backend kiểm tra lại). */
  const grantable = (p: PermissionInfo, role: string) => canManage && (actorIsSa || can(p.code)) && (role !== GUEST || p.guestAllowed);

  const changes = m.roles
    .map((r) => ({ role: r, ...diffPerms(original[r.code], permsOf(r.code)) }))
    .filter((c) => c.add.length + c.remove.length > 0);
  const changeCount = changes.reduce((n, c) => n + c.add.length + c.remove.length, 0);

  const term = search.trim().toLowerCase();
  const groups = m.groups
    .map((g) => ({ ...g, permissions: term ? g.permissions.filter((p) => p.label.toLowerCase().includes(term) || p.code.includes(term)) : g.permissions }))
    .filter((g) => g.permissions.length > 0 || g.label.toLowerCase().includes(term));

  const toggleCell = (role: RoleInfo, p: PermissionInfo) => {
    const next = new Set(permsOf(role.code));
    if (next.has(p.code)) next.delete(p.code); else next.add(p.code);
    setPerms(role.code, next);
  };
  const toggleGroupCell = (role: RoleInfo, g: PermissionGroupInfo) => {
    const editable = g.permissions.filter((p) => grantable(p, role.code));
    const cur = permsOf(role.code);
    const turnOn = editable.some((p) => !cur.has(p.code));
    const next = new Set(cur);
    for (const p of editable) if (turnOn) next.add(p.code); else next.delete(p.code);
    setPerms(role.code, next);
  };

  const onSaved = () => {
    setEdits({}); setDialog(null);
    for (const k of ['admin-matrix', 'admin-roles', 'admin-audit', 'permissions', 'admin-users']) qc.invalidateQueries({ queryKey: [k] });
  };

  return (
    <div className="flex flex-col gap-4">
      <div className="flex w-full flex-wrap items-end justify-between gap-4">
        <div className="flex min-w-0 flex-col gap-1">
          <h2 className="text-section-header text-default-font">Ma trận phân quyền</h2>
          <p className="text-body text-subtext-color">Mỗi nhóm là một mục trên menu. Bỏ hết quyền trong nhóm thì mục menu bị ẩn với vai trò đó.</p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <input type="search" value={search} onChange={(e) => setSearch(e.target.value)} placeholder="Tìm chức năng hoặc mã quyền"
            aria-label="Tìm chức năng" className={cx(INPUT, 'h-8 w-64 mobile:w-full')} />
          <Button size="sm" onClick={() => setDialog('manage')}>Quản lý vai trò</Button>
          {canManage && <Button size="sm" onClick={() => setDialog('create')}>Thêm vai trò</Button>}
        </div>
      </div>

      {changeCount > 0 && (
        <div className="flex w-full flex-wrap items-center justify-between gap-4 rounded-lg border border-warning-600 bg-warning-50 px-4 py-3">
          <div className="flex min-w-0 flex-col">
            <span className="text-body-bold text-default-font">
              {changeCount} thay đổi chưa lưu ở {changes.length === 1 ? `vai trò ${changes[0].role.name}` : `${changes.length} vai trò`}
            </span>
            <span className="text-caption text-subtext-color">Người dùng thuộc vai trò này nhận quyền mới trong vòng 30 giây sau khi lưu.</span>
          </div>
          <div className="flex items-center gap-2">
            <Button size="sm" variant="ghost" onClick={() => setEdits({})}>Huỷ thay đổi</Button>
            <Button size="sm" variant="primary" onClick={() => setDialog('review')}>Xem lại và lưu</Button>
          </div>
        </div>
      )}

      <div className={cx(CARD, 'w-full overflow-x-auto')}>
        <div className="flex min-w-[880px] flex-col" role="table" aria-label="Ma trận phân quyền">
          <div role="row" className="flex w-full items-center gap-2 border-b border-neutral-border bg-subtle-background px-5 py-3">
            <span role="columnheader" className="min-w-0 flex-1 text-caption-bold text-subtext-color">Nhóm chức năng (menu) và chức năng</span>
            {m.roles.map((r) => (
              <span role="columnheader" key={r.code} className="flex w-28 flex-none flex-col items-center gap-0.5 text-center">
                <span className="text-body-bold text-default-font">{r.name}</span>
                <span className="text-caption text-tertiary-font">
                  {r.code === GUEST ? 'chưa đăng nhập' : `${r.userCount} người${r.code === SA ? ' · cố định' : ''}`}
                </span>
              </span>
            ))}
          </div>

          {groups.map((g) => {
            const open = !collapsed.has(g.code) || !!term;
            return (
              <div key={g.code} role="rowgroup" className="flex w-full flex-col">
                <div role="row" className={cx('flex w-full items-center gap-2 border-b border-neutral-border px-5 py-3', open && 'bg-subtle-background')}>
                  <button type="button" aria-expanded={open} onClick={() => setCollapsed((c) => {
                    const n = new Set(c); if (n.has(g.code)) n.delete(g.code); else n.add(g.code); return n;
                  })} className="flex min-w-0 flex-1 items-center gap-3 text-left">
                    <Chevron open={open} />
                    <span className="flex min-w-0 flex-col">
                      <span className="text-body-bold text-default-font">{g.label}</span>
                      <span className="text-caption text-tertiary-font">Mục menu · {g.permissions.length} chức năng</span>
                    </span>
                  </button>
                  {m.roles.map((r) => {
                    const guest = r.code === GUEST;
                    if (guest && !g.permissions.some((p) => p.guestAllowed)) return <NotApplicable key={r.code} />;
                    const state = groupState(permsOf(r.code), g, guest);
                    const before = groupState(original[r.code], g, guest);
                    const editable = r.editable && g.permissions.some((p) => grantable(p, r.code));
                    return <Box key={r.code} state={r.code === SA ? 'all' : state} locked={r.code === SA}
                      changed={state !== before} disabled={!editable} onClick={canManage ? () => toggleGroupCell(r, g) : undefined}
                      label={`${g.label} – ${r.name}`} />;
                  })}
                </div>
                {open && g.permissions.map((p) => (
                  <div role="row" key={p.code} className="flex w-full items-center gap-2 border-b border-neutral-border px-5 py-2.5">
                    <div className="flex min-w-0 flex-1 flex-col items-start pl-7">
                      <span className="flex flex-wrap items-center gap-2"><span className="text-body text-default-font">{p.label}</span>{p.sensitive && <Sensitive />}</span>
                      <span className="font-mono text-[13px] leading-5 text-tertiary-font">{p.code}</span>
                    </div>
                    {m.roles.map((r) => {
                      if (r.code === GUEST && !p.guestAllowed) return <NotApplicable key={r.code} />;
                      const on = permsOf(r.code).has(p.code);
                      return <Box key={r.code} state={r.code === SA || on ? 'all' : 'none'} locked={r.code === SA}
                        changed={on !== original[r.code].has(p.code)} disabled={!grantable(p, r.code)}
                        onClick={canManage ? () => toggleCell(r, p) : undefined} label={`${p.label} – ${r.name}`} />;
                    })}
                  </div>
                ))}
              </div>
            );
          })}
          {groups.length === 0 && <p className="px-5 py-10 text-center text-body text-tertiary-font">Không có chức năng nào khớp “{search}”.</p>}
        </div>
      </div>

      <Legend readOnly={!canManage} showLocked={actorIsSa} />

      {dialog === 'review' && <ReviewDialog m={m} changes={changes} original={original} edited={permsOf} onClose={() => setDialog(null)} onSaved={onSaved} />}
      {dialog === 'create' && <CreateRoleDialog roles={m.roles} onClose={() => setDialog(null)} onCreated={onSaved} />}
      {dialog === 'manage' && <ManageRolesDialog roles={m.roles} canManage={canManage} onClose={() => setDialog(null)} onChanged={onSaved} />}
    </div>
  );
}

function Legend({ readOnly, showLocked }: { readOnly: boolean; showLocked: boolean }) {
  const item = (box: ReactNode, text: string) => <span className="flex items-center gap-2">{box}<span className="text-caption text-subtext-color">{text}</span></span>;
  return (
    <div className="flex flex-wrap items-center gap-x-5 gap-y-2">
      {item(<span className="flex h-4 w-4 items-center justify-center rounded-sm bg-brand-600"><svg viewBox="0 0 24 24" width={12} height={12} className="text-on-brand"><path d={ON_PATH} fill="currentColor" /></svg></span>, 'Có quyền')}
      {item(<span className="flex h-4 w-4 items-center justify-center rounded-sm bg-brand-600"><span className="h-0.5 w-2 bg-on-brand" /></span>, 'Có một phần chức năng trong nhóm')}
      {showLocked && item(<span className="flex h-4 w-4 items-center justify-center rounded-sm bg-neutral-400"><svg viewBox="0 0 24 24" width={12} height={12} className="text-on-brand"><path d={ON_PATH} fill="currentColor" /></svg></span>, 'Cố định, không sửa được')}
      {item(<span className="text-caption text-tertiary-font">—</span>, 'Khách không dùng được (cần đăng nhập)')}
      {item(<span className="h-4 w-4 rounded-sm bg-warning-100" />, 'Đã đổi, chưa lưu')}
      {readOnly && <span className="text-caption text-tertiary-font">Bạn đang xem ở chế độ chỉ đọc.</span>}
    </div>
  );
}

// ---------------------------------------------------------------- hộp thoại

function Dialog({ label, width = 'max-w-lg', children, onClose }: { label: string; width?: string; children: ReactNode; onClose: () => void }) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [onClose]);
  return (
    <div role="dialog" aria-modal="true" aria-label={label} className="fixed inset-0 z-40 grid place-items-center bg-black/40 p-4" onMouseDown={onClose}>
      <div className={cx('flex max-h-[90vh] w-full flex-col gap-5 overflow-y-auto rounded-xl border border-neutral-border bg-surface-card p-6 shadow-overlay', width)}
        onMouseDown={(e) => e.stopPropagation()}>
        {children}
      </div>
    </div>
  );
}

const DialogHead = ({ title, text }: { title: string; text: string }) => (
  <div className="flex flex-col gap-1">
    <h2 className="text-section-header text-default-font">{title}</h2>
    <p className="text-body text-subtext-color">{text}</p>
  </div>
);

const ErrorBox = ({ error }: { error: unknown }) => <div role="alert" className="rounded-md bg-error-50 px-3 py-2 text-body text-error-800">{errMsg(error)}</div>;

type Change = { role: RoleInfo; add: string[]; remove: string[] };

function ReviewDialog({ m, changes, original, edited, onClose, onSaved }: {
  m: PermissionMatrix; changes: Change[]; original: Record<string, Set<string>>; edited: (code: string) => Set<string>;
  onClose: () => void; onSaved: () => void;
}) {
  const byCode = new Map(m.groups.flatMap((g) => g.permissions.map((p) => [p.code, { g, p }] as const)));
  const save = useMutation({
    // Lưu lần lượt từng vai trò; mỗi lệnh kèm version lúc tải ma trận (khác thì backend trả 409).
    mutationFn: async () => { for (const c of changes) await api.adminUpdateRolePermissions(c.role.code, c.role.version, c.add, c.remove); },
    onSuccess: onSaved,
  });
  const users = changes.reduce((n, c) => n + (c.role.code === GUEST ? 0 : c.role.userCount), 0);
  const menuNotes = changes.flatMap((c) => m.groups.flatMap((g) => {
    const guest = c.role.code === GUEST;
    const before = groupState(original[c.role.code], g, guest) !== 'none';
    const after = groupState(edited(c.role.code), g, guest) !== 'none';
    if (before === after) return [];
    return [`${c.role.name}: mục "${g.label}" sẽ ${after ? 'hiện' : 'bị ẩn'} trên menu.`];
  }));
  const sensitive = changes.some((c) => [...c.add, ...c.remove].some((code) => byCode.get(code)?.p.sensitive));
  const total = changes.reduce((n, c) => n + c.add.length + c.remove.length, 0);

  return (
    <Dialog label="Xem lại thay đổi phân quyền" width="max-w-xl" onClose={onClose}>
      <DialogHead title="Xem lại thay đổi phân quyền"
        text={`Áp dụng cho ${users} người dùng thuộc ${changes.map((c) => c.role.name).join(', ')}. Thay đổi được ghi vào Nhật ký.`} />
      <div className="flex flex-col gap-3">
        {changes.map((c) => (
          <div key={c.role.code} className="flex flex-col overflow-hidden rounded-lg border border-neutral-border">
            {changes.length > 1 && <span className="border-b border-neutral-border bg-subtle-background px-4 py-2 text-caption-bold text-subtext-color">{c.role.name}</span>}
            {[...c.add.map((code) => ['add', code] as const), ...c.remove.map((code) => ['remove', code] as const)].map(([kind, code]) => {
              const it = byCode.get(code);
              return (
                <div key={kind + code} className="flex items-center gap-3 border-b border-neutral-border px-4 py-3 last:border-b-0">
                  <span className={cx('w-14 flex-none rounded-md px-2 py-0.5 text-center text-caption-bold',
                    kind === 'add' ? 'bg-success-100 text-success-800' : 'bg-error-100 text-error-800')}>{kind === 'add' ? 'Thêm' : 'Bỏ'}</span>
                  <span className="flex min-w-0 flex-col">
                    <span className="text-body text-default-font">{it ? `${it.g.label} › ${it.p.label}` : code}</span>
                    <span className="font-mono text-[13px] leading-5 text-tertiary-font">{code}</span>
                  </span>
                </div>
              );
            })}
          </div>
        ))}
      </div>
      {(menuNotes.length > 0 || sensitive) && (
        <div className="flex flex-col gap-1 rounded-md bg-info-50 px-3 py-2.5 text-caption text-info-800">
          {menuNotes.map((n) => <span key={n}>{n}</span>)}
          {sensitive && <span>Có thay đổi ở chức năng nhạy cảm (khoá tài khoản, gán vai trò, cài đặt AI hoặc phân quyền).</span>}
        </div>
      )}
      {save.isError && <ErrorBox error={save.error} />}
      <div className="flex justify-end gap-2 border-t border-neutral-border pt-4">
        <Button onClick={onClose} disabled={save.isPending}>Quay lại sửa</Button>
        <Button variant="primary" loading={save.isPending} onClick={() => save.mutate()}>Lưu {total} thay đổi</Button>
      </div>
    </Dialog>
  );
}

function CreateRoleDialog({ roles, onClose, onCreated }: { roles: RoleInfo[]; onClose: () => void; onCreated: () => void }) {
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [copyFrom, setCopyFrom] = useState('DEVELOPER');
  const create = useMutation({ mutationFn: () => api.adminCreateRole(name.trim(), description.trim(), copyFrom || null), onSuccess: onCreated });
  const sources = roles.filter((r) => r.code !== GUEST && r.code !== SA);
  return (
    <Dialog label="Thêm vai trò" onClose={onClose}>
      <DialogHead title="Thêm vai trò" text="Vai trò mới xuất hiện thành một cột trong ma trận. Sau khi tạo, gán người dùng ở tab Người dùng." />
      <form className="flex flex-col gap-5" onSubmit={(e) => { e.preventDefault(); if (name.trim()) create.mutate(); }}>
        <label className="flex flex-col gap-1 text-body-bold text-default-font">Tên vai trò
          <input autoFocus required maxLength={60} value={name} onChange={(e) => setName(e.target.value)} placeholder="Ví dụ: Biên tập viên" className={cx(INPUT, 'font-normal')} />
          <span className="text-caption font-normal text-tertiary-font">Mã vai trò tự sinh từ tên và không đổi được sau khi tạo.</span>
        </label>
        <label className="flex flex-col gap-1 text-body-bold text-default-font">Mô tả
          <input maxLength={300} value={description} onChange={(e) => setDescription(e.target.value)} placeholder="Vai trò này dùng để làm gì" className={cx(INPUT, 'font-normal')} />
        </label>
        <label className="flex flex-col gap-1 text-body-bold text-default-font">Bắt đầu từ quyền của
          <select value={copyFrom} onChange={(e) => setCopyFrom(e.target.value)} className={cx(INPUT, 'font-normal')}>
            <option value="">Không có gì (bắt đầu trống)</option>
            {sources.map((r) => <option key={r.code} value={r.code}>{r.name} ({r.permissions.length} chức năng)</option>)}
          </select>
          <span className="text-caption font-normal text-tertiary-font">Chép quyền của vai trò này rồi chỉnh tiếp trong ma trận.</span>
        </label>
        {create.isError && <ErrorBox error={create.error} />}
        <div className="flex justify-end gap-2 border-t border-neutral-border pt-4">
          <Button type="button" onClick={onClose}>Huỷ</Button>
          <Button type="submit" variant="primary" disabled={!name.trim()} loading={create.isPending}>Tạo vai trò</Button>
        </div>
      </form>
    </Dialog>
  );
}

function ManageRolesDialog({ roles, canManage, onClose, onChanged }: { roles: RoleInfo[]; canManage: boolean; onClose: () => void; onChanged: () => void }) {
  return (
    <Dialog label="Quản lý vai trò" width="max-w-2xl" onClose={onClose}>
      <DialogHead title="Quản lý vai trò" text="Vai trò có sẵn của hệ thống không đổi tên hay xoá được. Chỉ xoá được vai trò không còn người dùng." />
      <div className="flex flex-col overflow-hidden rounded-lg border border-neutral-border">
        {roles.map((r) => <RoleRow key={r.code} r={r} canManage={canManage} onChanged={onChanged} />)}
      </div>
      <div className="flex justify-end border-t border-neutral-border pt-4"><Button onClick={onClose}>Đóng</Button></div>
    </Dialog>
  );
}

function RoleRow({ r, canManage, onChanged }: { r: RoleInfo; canManage: boolean; onChanged: () => void }) {
  const [editing, setEditing] = useState(false);
  const [name, setName] = useState(r.name);
  const [description, setDescription] = useState(r.description ?? '');
  const save = useMutation({ mutationFn: () => api.adminUpdateRole(r.code, r.version, name.trim(), description.trim()), onSuccess: () => { setEditing(false); onChanged(); } });
  const del = useMutation({ mutationFn: () => api.adminDeleteRole(r.code), onSuccess: onChanged });
  const editable = canManage && !r.system;
  return (
    <div className="flex flex-col gap-2 border-b border-neutral-border px-4 py-3 last:border-b-0">
      {editing ? (
        <div className="flex flex-col gap-2">
          <input aria-label="Tên vai trò" maxLength={60} value={name} onChange={(e) => setName(e.target.value)} className={INPUT} />
          <input aria-label="Mô tả" maxLength={300} value={description} onChange={(e) => setDescription(e.target.value)} placeholder="Mô tả" className={INPUT} />
          <div className="flex justify-end gap-2">
            <Button size="sm" variant="ghost" onClick={() => { setEditing(false); setName(r.name); setDescription(r.description ?? ''); }}>Huỷ</Button>
            <Button size="sm" variant="primary" disabled={!name.trim()} loading={save.isPending} onClick={() => save.mutate()}>Lưu</Button>
          </div>
        </div>
      ) : (
        <div className="flex flex-wrap items-center gap-3">
          <div className="flex min-w-0 flex-1 flex-col">
            <span className="flex flex-wrap items-center gap-2">
              <span className="text-body-bold text-default-font">{r.name}</span>
              <span className="font-mono text-[13px] leading-5 text-tertiary-font">{r.code}</span>
              {r.system && <span className="rounded-md bg-neutral-100 px-2 py-0.5 text-caption-bold text-neutral-700">Hệ thống</span>}
            </span>
            <span className="text-caption text-subtext-color">
              {r.description ? `${r.description} · ` : ''}{r.code === GUEST ? 'người chưa đăng nhập' : `${r.userCount} người dùng`} · {r.code === SA ? 'toàn quyền' : `${r.permissions.length} chức năng`}
            </span>
          </div>
          {editable && (
            <div className="flex items-center gap-1">
              <Button size="sm" variant="ghost" onClick={() => setEditing(true)}>Đổi tên</Button>
              <Button size="sm" variant="ghost" disabled={r.userCount > 0} loading={del.isPending}
                title={r.userCount > 0 ? 'Chuyển người dùng sang vai trò khác trước khi xoá' : undefined}
                onClick={() => { if (confirm(`Xoá vai trò "${r.name}"?`)) del.mutate(); }}>Xoá</Button>
            </div>
          )}
        </div>
      )}
      {(save.isError || del.isError) && <ErrorBox error={save.error ?? del.error} />}
    </div>
  );
}
