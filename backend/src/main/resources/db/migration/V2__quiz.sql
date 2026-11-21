-- Câu hỏi trắc nghiệm (nội dung từ content/quizzes/*.yml, nạp lại khi khởi động như bài viết và câu hỏi)
create table quiz_question (
    id           varchar(100) primary key,
    topic        varchar(30)  not null,
    subtopic     varchar(100) not null,
    level        varchar(20)  not null,
    level_rank   integer      not null,
    kind         varchar(10)  not null,
    tags         jsonb        not null default '[]'::jsonb,
    question_md  text         not null,
    code_language varchar(30),
    code_text    text,
    options      jsonb        not null,
    answers      jsonb        not null,
    explanation_md text       not null,
    article_id   varchar(100),
    imported_at  timestamptz  not null default now()
);
create index ix_quiz_topic_level on quiz_question (topic, level_rank, id);
