-- Dashboard: mục tiêu học theo phút, ngày phỏng vấn, tiến độ đọc dở từng bài, thời gian học thực tế mỗi ngày.
alter table app_user add column daily_goal_minutes integer not null default 30;
alter table app_user add column interview_date date;

create table article_progress (
    id         uuid primary key,
    user_id    uuid         not null references app_user (id) on delete cascade,
    article_id varchar(100) not null,
    percent    integer      not null,
    updated_at timestamptz  not null,
    unique (user_id, article_id)
);
create index ix_article_progress_user_time on article_progress (user_id, updated_at desc);

create table study_time (
    user_id uuid    not null references app_user (id) on delete cascade,
    day     date    not null,
    seconds integer not null default 0,
    primary key (user_id, day)
);
