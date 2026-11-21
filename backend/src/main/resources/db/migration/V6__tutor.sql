-- Ôn tập với AI: AI tự đặt câu hỏi tự luận ngẫu nhiên, chấm, gợi ý, rồi mới đưa đáp án.
-- Đáp án mẫu và gợi ý do AI sinh cùng lúc với câu hỏi, lưu ở đây và không trả cho người dùng tới khi cần.
create table tutor_session (
    id              uuid        primary key,
    user_id         uuid        not null references app_user (id) on delete cascade,
    status          varchar(20) not null,             -- ACTIVE | ENDED
    question_count  integer     not null default 0,   -- số câu đã kết thúc (đạt / xem đáp án / bỏ qua)
    passed_count    integer     not null default 0,
    started_at      timestamptz not null,
    ended_at        timestamptz
);
create index ix_tutor_session_user on tutor_session (user_id, started_at desc);

create table tutor_question (
    id               uuid         primary key,
    session_id       uuid         not null references tutor_session (id) on delete cascade,
    user_id          uuid         not null references app_user (id) on delete cascade,
    seq              integer,                            -- thứ tự hiển thị; null khi còn nằm chờ (sinh trước)
    status           varchar(20)  not null,              -- QUEUED | ASKED | HINT1 | HINT2 | DONE
    outcome          varchar(20),                        -- PASSED | PASSED_WITH_HINT | REVEALED | SKIPPED
    topic            varchar(30)  not null,
    level            varchar(20)  not null,
    angle            varchar(30)  not null,
    question_md      text         not null,
    reference        jsonb        not null,              -- ý chính, ý cộng điểm, lỗi hay gặp, đáp án mẫu
    hints            jsonb        not null,              -- [gợi ý 1, gợi ý 2]
    hints_used       integer      not null default 0,
    best_score       integer,
    provider         varchar(20)  not null,
    model            varchar(60)  not null,
    used_fallback    boolean      not null default false,
    input_tokens     integer      not null default 0,
    output_tokens    integer      not null default 0,
    created_at       timestamptz  not null,
    asked_at         timestamptz,
    finished_at      timestamptz
);
create index ix_tutor_question_session on tutor_question (session_id, seq);
create index ix_tutor_question_user on tutor_question (user_id, created_at desc);

create table tutor_answer (
    id               uuid         primary key,
    question_id      uuid         not null references tutor_question (id) on delete cascade,
    user_id          uuid         not null references app_user (id) on delete cascade,
    attempt_no       integer      not null,
    answer_text      text         not null,
    input_mode       varchar(10)  not null,              -- TEXT | VOICE
    verdict          varchar(20)  not null,              -- CORRECT | PARTIAL | INCORRECT | NO_ANSWER
    score            integer      not null,
    covered          jsonb        not null,
    missing          jsonb        not null,
    misconceptions   jsonb        not null,
    feedback         text         not null,
    passed           boolean      not null,
    provider         varchar(20),                        -- null khi không gọi AI ("Tôi không biết")
    model            varchar(60),
    used_fallback    boolean      not null default false,
    input_tokens     integer      not null default 0,
    output_tokens    integer      not null default 0,
    created_at       timestamptz  not null
);
create index ix_tutor_answer_question on tutor_answer (question_id, attempt_no);
create index ix_tutor_answer_user on tutor_answer (user_id, created_at desc);

create table tutor_report (
    id           uuid         primary key,
    question_id  uuid         not null references tutor_question (id) on delete cascade,
    user_id      uuid         not null references app_user (id) on delete cascade,
    reason       varchar(1000) not null,
    created_at   timestamptz  not null,
    unique (question_id, user_id)
);
