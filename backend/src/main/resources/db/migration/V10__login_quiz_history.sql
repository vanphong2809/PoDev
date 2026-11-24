-- Lịch sử đăng nhập và kết quả trắc nghiệm (docs/USER_ACTIVITY_PLAN.md mục 4.1, 4.2).

-- Mỗi lần đăng nhập bằng email + mật khẩu thành công. Không lưu IP; giữ 90 ngày (xoá bản ghi cũ khi khởi động
-- và khi người đó đăng nhập lại).
create table login_event (
    id          bigserial     primary key,
    user_id     uuid          not null references app_user (id) on delete cascade,
    at          timestamptz   not null,
    client      varchar(10)   not null,   -- web | mobile
    user_agent  varchar(300)
);
create index ix_login_event_user_at on login_event (user_id, at desc);
create index ix_login_event_at on login_event (at);

-- Kết quả một lần làm trắc nghiệm theo chủ đề (chấm ở trình duyệt; chỉ người đã đăng nhập mới lưu).
create table quiz_attempt (
    id                uuid          primary key,
    user_id           uuid          not null references app_user (id) on delete cascade,
    topic             varchar(40)   not null,
    level             varchar(20),
    total             integer       not null check (total between 1 and 200),
    correct           integer       not null check (correct between 0 and total),
    duration_seconds  integer       check (duration_seconds between 0 and 86400),
    finished_at       timestamptz   not null
);
create index ix_quiz_attempt_user_finished on quiz_attempt (user_id, finished_at desc);
