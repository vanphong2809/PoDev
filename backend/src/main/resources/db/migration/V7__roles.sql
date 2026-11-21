-- Phân quyền 4 vai trò: SUPER_ADMIN, ADMIN, DEVELOPER (người học đã đăng ký); khách = chưa đăng nhập.
update app_user set role = 'SUPER_ADMIN' where role = 'ADMIN';
update app_user set role = 'DEVELOPER' where role <> 'SUPER_ADMIN';
alter table app_user alter column role set default 'DEVELOPER';
alter table app_user add constraint ck_app_user_role check (role in ('SUPER_ADMIN', 'ADMIN', 'DEVELOPER'));

alter table app_user
    add column locked            boolean      not null default false,
    add column locked_at         timestamptz,
    add column locked_reason     varchar(500),
    add column last_login_at     timestamptz,
    add column ai_quota_reset_at timestamptz;   -- lượt AI trong ngày chỉ đếm từ thời điểm này (đặt lại hạn mức)

-- Nhật ký thao tác quản trị: ai làm, làm gì, với ai, lúc nào.
create table admin_audit_log (
    id             uuid          primary key,
    actor_id       uuid          not null,
    actor_email    varchar(255)  not null,
    actor_role     varchar(20)   not null,
    action         varchar(40)   not null,
    target_user_id uuid,
    target_email   varchar(255),
    detail         varchar(1000),
    created_at     timestamptz   not null
);
create index ix_audit_created on admin_audit_log (created_at desc);
create index ix_audit_actor on admin_audit_log (actor_id, created_at desc);

-- Cài đặt hệ thống chỉnh được lúc chạy (ví dụ bật/tắt AI, hạn mức AI mặc định).
create table app_setting (
    key        varchar(60)  primary key,
    value      varchar(500) not null,
    updated_at timestamptz  not null,
    updated_by uuid
);

-- Xử lý báo cáo "câu hỏi AI sai".
alter table tutor_report
    add column status          varchar(20)   not null default 'OPEN',   -- OPEN | RESOLVED | DISMISSED
    add column resolved_by     uuid,
    add column resolved_at     timestamptz,
    add column resolution_note varchar(1000);
create index ix_tutor_report_status on tutor_report (status, created_at desc);
