-- Hỏi đáp AI theo bài viết đang đọc (docs/ARTICLE_CHAT.md).

-- Mỗi câu hỏi AI đã trả lời: chỉ để tính hạn mức lượt AI mỗi ngày (dùng chung với Luyện tự luận) và thống kê.
-- Không lưu nội dung hội thoại; lịch sử chỉ nằm ở trình duyệt.
create table article_chat_usage (
    id             uuid          primary key,
    user_id        uuid          not null references app_user (id) on delete cascade,
    article_id     varchar(200)  not null,
    model          varchar(60)   not null,
    used_fallback  boolean       not null default false,
    web_search     boolean       not null default false,
    input_tokens   integer       not null default 0,
    output_tokens  integer       not null default 0,
    created_at     timestamptz   not null
);
create index ix_article_chat_usage_user_created on article_chat_usage (user_id, created_at);

-- Quyền mới articles.ai.chat: mặc định bật cho Admin (giống Luyện tự luận với AI). Bật cho vai trò khác ở tab Phân quyền.
insert into role_permission (role_code, permission_code) values ('ADMIN', 'articles.ai.chat')
on conflict do nothing;
