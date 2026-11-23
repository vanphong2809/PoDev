-- Ma trận phân quyền theo chức năng (docs/PERMISSION_MATRIX_PLAN.md).
-- Danh mục chức năng nằm trong code (security/Permission.java); database chỉ lưu vai trò và mã quyền được bật.
-- Super Admin luôn đủ quyền trong code nên không có dòng nào trong role_permission.

create table app_role (
    code        varchar(30)   primary key,
    name        varchar(60)   not null,
    description varchar(300),
    is_system   boolean       not null default false,
    version     integer       not null default 0,
    created_at  timestamptz   not null default now(),
    updated_at  timestamptz   not null default now(),
    constraint ck_app_role_code check (code ~ '^[A-Z][A-Z0-9_]{1,29}$')
);
create unique index ux_app_role_name on app_role (lower(name));

insert into app_role (code, name, description, is_system) values
    ('SUPER_ADMIN', 'Super Admin', 'Toàn quyền, không sửa được', true),
    ('ADMIN',       'Admin',       'Quản trị nội dung và người học', true),
    ('DEVELOPER',   'Developer',   'Người học tự đăng ký', true),
    ('GUEST',       'Khách',       'Người chưa đăng nhập', true);

create table role_permission (
    role_code       varchar(30) not null references app_role (code) on delete cascade,
    permission_code varchar(60) not null,
    primary key (role_code, permission_code)
);

-- Quyền mặc định theo docs/PERMISSION_MATRIX.xlsx do chủ dự án duyệt (2026-11-24):
-- Developer không có Luyện tự luận với AI; Admin không nạp lại nội dung, không đặt lại lượt AI.
insert into role_permission (role_code, permission_code)
select 'ADMIN', p from unnest(array[
    'dashboard.view', 'dashboard.goal',
    'articles.read', 'articles.track', 'articles.save',
    'questions.view', 'questions.answer', 'questions.save',
    'quiz.take', 'exams.view', 'exams.take', 'mock.run',
    'tutor.chat', 'tutor.report', 'review.run', 'progress.view', 'saved.view',
    'admin.overview', 'admin.users.view', 'admin.users.lock', 'admin.reports.resolve',
    'admin.ai.view', 'admin.audit.own', 'admin.roles.view'
]) as p;

insert into role_permission (role_code, permission_code)
select 'DEVELOPER', p from unnest(array[
    'dashboard.view', 'dashboard.goal',
    'articles.read', 'articles.track', 'articles.save',
    'questions.view', 'questions.answer', 'questions.save',
    'quiz.take', 'exams.view', 'exams.take', 'mock.run',
    'review.run', 'progress.view', 'saved.view'
]) as p;

insert into role_permission (role_code, permission_code) values
    ('GUEST', 'articles.read'),
    ('GUEST', 'quiz.take');

-- Người dùng mang một vai trò bất kỳ trong app_role (trừ GUEST, kiểm tra ở code).
alter table app_user drop constraint ck_app_user_role;
alter table app_user alter column role type varchar(30);
alter table app_user add constraint fk_app_user_role foreign key (role) references app_role (code);

alter table admin_audit_log alter column actor_role type varchar(30);
