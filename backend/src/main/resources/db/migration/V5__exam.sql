-- Bài thi trắc nghiệm tổng hợp (nội dung từ content/exams/*.yml, nạp khi khởi động) và kết quả làm bài của người dùng.
create table exam (
    id             varchar(30)  primary key,
    title          varchar(200) not null,
    description    varchar(500) not null,
    question_count integer      not null,
    imported_at    timestamptz  not null default now()
);

create table exam_question (
    id             varchar(30)  primary key,
    exam_id        varchar(30)  not null references exam (id) on delete cascade,
    seq            integer      not null,
    topic          varchar(30)  not null,
    level          varchar(20)  not null,
    kind           varchar(10)  not null,
    must_know      boolean      not null default false,
    source_quiz    varchar(100),
    question_md    text         not null,
    options        jsonb        not null,
    answers        jsonb        not null,
    explanation_md text         not null,
    unique (exam_id, seq)
);

create table exam_attempt (
    id               uuid        primary key,
    user_id          uuid        not null references app_user (id) on delete cascade,
    exam_id          varchar(30) not null references exam (id) on delete cascade,
    status           varchar(20) not null,
    started_at       timestamptz not null,
    submitted_at     timestamptz,
    answers          jsonb       not null default '{}'::jsonb,
    correct_count    integer,
    total_questions  integer     not null,
    passed           boolean,
    failed_must_know boolean,
    duration_seconds integer
);
create index ix_exam_attempt_user on exam_attempt (user_id, started_at desc);
create index ix_exam_attempt_user_exam on exam_attempt (user_id, exam_id);
