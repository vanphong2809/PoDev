-- InterviewVault schema v1
-- Lưu ý: dùng varchar (không dùng char) để Hibernate `ddl-auto: validate` khớp kiểu.

create table app_user (
    id            uuid primary key,
    email         varchar(255) not null,
    password_hash varchar(255) not null,
    display_name  varchar(100) not null,
    role          varchar(20)  not null default 'USER',
    created_at    timestamptz  not null default now()
);
create unique index uq_app_user_email on app_user (lower(email));

create table refresh_token (
    id         uuid primary key,
    user_id    uuid         not null references app_user (id) on delete cascade,
    family_id  uuid         not null,
    token_hash varchar(64)  not null unique,
    expires_at timestamptz  not null,
    revoked_at timestamptz,
    created_at timestamptz  not null default now()
);
create index ix_refresh_token_user   on refresh_token (user_id);
create index ix_refresh_token_family on refresh_token (family_id);

-- ---------------------------------------------------------------- content
create table article (
    id               varchar(100) primary key,
    slug             varchar(100) not null unique,
    title            varchar(300) not null,
    summary          varchar(500) not null,
    topic            varchar(30)  not null,
    subtopic         varchar(100) not null,
    level            varchar(20)  not null,
    level_rank       integer      not null,
    read_time_min    integer      not null,
    tags             jsonb        not null default '[]'::jsonb,
    body_md          text         not null,
    key_takeaways    jsonb        not null default '[]'::jsonb,
    related_articles jsonb        not null default '[]'::jsonb,
    updated_on       date         not null,
    content_hash     varchar(64)  not null,
    imported_at      timestamptz  not null default now()
);
create index ix_article_topic_level on article (topic, level_rank);

create table question (
    id                varchar(100) primary key,
    topic             varchar(30)  not null,
    subtopic          varchar(100) not null,
    title             varchar(500) not null,
    level             varchar(20)  not null,
    level_rank        integer      not null,
    frequent          boolean      not null default false,
    tags              jsonb        not null default '[]'::jsonb,
    estimated_seconds integer      not null,
    article_id        varchar(100),
    short_answer      text         not null,
    detail_md         text         not null,
    code_language     varchar(30),
    code_text         text,
    followups         jsonb        not null default '[]'::jsonb,
    pitfalls          jsonb        not null default '[]'::jsonb,
    imported_at       timestamptz  not null default now()
);
create index ix_question_topic_level on question (topic, level_rank);
create index ix_question_article     on question (article_id);

-- ------------------------------------------------------------ user state
create table user_question_progress (
    id               uuid primary key,
    user_id          uuid             not null references app_user (id) on delete cascade,
    question_id      varchar(100)     not null,
    ease             double precision not null,
    interval_days    integer          not null,
    repetitions      integer          not null,
    lapses           integer          not null,
    review_count     integer          not null,
    last_grade       integer          not null,
    due_at           timestamptz      not null,
    last_reviewed_at timestamptz      not null,
    unique (user_id, question_id)
);
create index ix_uqp_user_due on user_question_progress (user_id, due_at);

create table review_log (
    id               bigserial primary key,
    user_id          uuid         not null references app_user (id) on delete cascade,
    question_id      varchar(100) not null,
    grade            integer      not null,
    duration_seconds integer,
    source           varchar(20)  not null,
    reviewed_at      timestamptz  not null default now()
);
create index ix_review_log_user_time on review_log (user_id, reviewed_at desc);

create table bookmark (
    id         uuid primary key,
    user_id    uuid         not null references app_user (id) on delete cascade,
    item_type  varchar(20)  not null,
    item_id    varchar(100) not null,
    created_at timestamptz  not null default now(),
    unique (user_id, item_type, item_id)
);

create table article_read (
    id            uuid primary key,
    user_id       uuid         not null references app_user (id) on delete cascade,
    article_id    varchar(100) not null,
    first_read_at timestamptz  not null,
    last_read_at  timestamptz  not null,
    unique (user_id, article_id)
);

-- ------------------------------------------------------------ mock interview
create table mock_session (
    id              uuid primary key,
    user_id         uuid        not null references app_user (id) on delete cascade,
    topic           varchar(30),
    level           varchar(20),
    frequent_only   boolean     not null default false,
    total_questions integer     not null,
    status          varchar(20) not null,
    started_at      timestamptz not null,
    finished_at     timestamptz
);
create index ix_mock_session_user on mock_session (user_id, started_at desc);

create table mock_session_item (
    id               uuid primary key,
    session_id       uuid         not null references mock_session (id) on delete cascade,
    seq              integer      not null,
    question_id      varchar(100) not null,
    grade            integer,
    duration_seconds integer,
    answered_at      timestamptz,
    unique (session_id, seq)
);
