package com.interviewvault.web;

import com.interviewvault.articlechat.ArticleChatService;
import com.interviewvault.web.dto.ArticleChatDtos.AskRequest;
import com.interviewvault.web.dto.ArticleChatDtos.AskResponse;
import com.interviewvault.web.dto.ArticleChatDtos.ChatOptions;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Hỏi đáp AI theo bài viết đang đọc. Cần đăng nhập và quyền {@code articles.ai.chat}. */
@RestController
@RequestMapping("/api")
public class ArticleChatController {

    private final ArticleChatService chat;

    public ArticleChatController(ArticleChatService chat) {
        this.chat = chat;
    }

    @PreAuthorize("@perm.has('articles.ai.chat')")
    @GetMapping("/article-chat/options")
    public ChatOptions options(@AuthenticationPrincipal Jwt jwt) {
        return chat.options(CurrentUser.id(jwt));
    }

    @PreAuthorize("@perm.has('articles.ai.chat')")
    @PostMapping("/articles/{slug}/chat")
    public AskResponse ask(@PathVariable String slug, @Valid @RequestBody AskRequest req, @AuthenticationPrincipal Jwt jwt) {
        return chat.ask(CurrentUser.id(jwt), slug, req);
    }
}
