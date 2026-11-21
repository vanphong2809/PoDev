-- Phiên ôn tập (flashcard): lưu tiến độ "đã ôn / tổng" và số lượng theo từng mức chấm để tải lại trang không mất.
create table review_session (
    id          uuid primary key,
    user_id     uuid        not null references app_user (id) on delete cascade,
    topic       varchar(30),
    total_cards integer     not null,
    answered    integer     not null default 0,
    forgot      integer     not null default 0,
    hard        integer     not null default 0,
    good        integer     not null default 0,
    easy        integer     not null default 0,
    started_at  timestamptz not null,
    updated_at  timestamptz not null,
    finished_at timestamptz
);
create index ix_review_session_user_active on review_session (user_id, updated_at desc);
