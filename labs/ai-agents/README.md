# ShopNow AI Agents Labs

Dự án thực hành đi kèm chủ đề **AI & Agents** của InterviewVault. Mỗi bài viết có một gói `labNN`;
làm lần lượt từ lab 01 tới capstone, bạn có một hệ thống multi-agent chạy được:
nhận mục tiêu công việc, lập kế hoạch, chia việc cho các agent chuyên trách, tự động chạy theo kế hoạch đã duyệt.

Lộ trình đầy đủ: `docs/CONTENT_PLAN.md` mục 28.

## Yêu cầu

- Java 21, Maven 3.9+
- API key Claude: tạo trong Claude Console, đặt **giới hạn chi tiêu** trước khi chạy lab có vòng lặp.

```bash
export ANTHROPIC_API_KEY=sk-ant-...          # không ghi key vào code, không commit
cd labs/ai-agents
mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab01.HelloLlm
```

Biến môi trường tuỳ chọn:

| Biến | Mặc định | Ý nghĩa |
|---|---|---|
| `SHOPNOW_MODEL` | `claude-opus-5-5` | Model cho việc cần suy luận |
| `SHOPNOW_FAST_MODEL` | `claude-haiku-5-5` | Model nhỏ cho việc đơn giản |
| `VOYAGE_API_KEY` | (không có) | Chỉ cần cho lab05 (embedding của Voyage AI) |

Nếu `~/.m2/settings.xml` của bạn trỏ mọi repository qua một mirror nội bộ không truy cập được từ mạng hiện tại,
Maven sẽ không tải được `com.anthropic:anthropic-java`. Khi đó chạy Maven với một file settings riêng
không khai báo mirror (ví dụ `mvn -s <file-settings-rieng> ...`), hoặc nhờ quản trị mirror thêm Maven Central.

## Danh sách lab

| Lab | Bài viết | Lớp chính | Nội dung |
|---|---|---|---|
| lab01 | `ai-llm-fundamentals` | `HelloLlm`, `TokenCounter`, `GroundingDemo` | Lần gọi đầu, token, chi phí, hallucination và grounding |
| lab02 | `ai-llm-api-java` | `ChatSession`, `StreamingReply`, `SafeLlmCall` | Hội thoại không trạng thái, streaming, xử lý lỗi |
| lab03 | `ai-prompt-engineering` | `TicketTriage`, `TriageEval` | Prompt có cấu trúc, structured output, đo prompt bằng bộ mẫu |
| lab04 | `ai-tool-use` | `OrderTools`, `ToolUseLoop` | Định nghĩa tool (strict), vòng tool_use → tool_result, chạy song song, lỗi `is_error` |
| lab05 | `ai-embeddings-vector-search`, `ai-rag` | `VoyageEmbedder`, `SimilarityDemo`, `Retrieval`, `PolicyRag` | Embedding (cần `VOYAGE_API_KEY`), BM25, hybrid + RRF, RAG có trích dẫn kiểm chứng |
| lab06 | `ai-agent-fundamentals` | `Agent`, `SupportAgent`, `ToolRunnerDemo` | Agent có giới hạn lượt/tiền/thời gian, cổng duyệt, trace; tool runner của SDK |
| lab07 | `ai-workflow-patterns` | `Workflows` (tham số `chain`, `route`, `parallel`, `vote`, `orchestrate`, `refine`) | Năm mẫu workflow với virtual thread và structured output |
| lab08 | `ai-mcp` | `ShopNowMcpServer` | MCP server stdio viết tay, hỗ trợ cả legacy (`initialize`) và spec 2026-07-28 (`server/discover`) |
| lab09 | `ai-context-engineering-memory` | `CachingDemo`, `Compactor`, `CustomerMemory`, `MemoryAgentDemo` | Prompt caching có kiểm chứng, compaction có khung, bộ nhớ khách hàng chống nhiễm độc |
| lab10 | `ai-multi-agent-architecture` | `Specialists`, `LeadAgent` | Lead agent giao việc song song cho agent chuyên trách qua hợp đồng giao việc |
| lab11 | `ai-agent-planning` | `Plan`, `Planner`, `PlanExecutor`, `WeeklyOpsJob` | Kế hoạch là DAG, validator (Kahn), duyệt, thực thi song song, kiểm chứng, replan |
| lab12 | `ai-agent-production-reliability` | `RunStore`, `DurableOpsRunner` (lệnh `start`, `status`, `approve`, `resume`; `CRASH_AFTER=t2`) | Lưu trạng thái, chạy tiếp sau sự cố, duyệt bất đồng bộ, run idempotent theo tuần |
| lab13 | `ai-agent-evals-observability` | `AgentEval`, `JsonlTracer` | Eval k trial, grader code + LLM, pass@k/pass^k, baseline (exit 1 khi hồi quy), trace gen_ai |
| lab14 | `ai-agent-security` | `InjectionLab` | Prompt injection gián tiếp: agent ngây thơ và phòng thủ nhiều lớp |
| capstone | `ai-capstone-work-orchestrator` | `WorkOrchestrator` (lệnh `start`, `status`, `approve`, `resume`; `CRASH_AFTER`, `SHOPNOW_AGENTS_ENABLED=false`), `ActionPlanner`, `ModelGateway`, `Outbox`, `Backlog`; test `ActionPlannerCheckTest` (không cần API) | ShopNow AI Work Orchestrator: kế hoạch mẫu, code kiểm tra quyết định rồi sinh task, duyệt hoàn tiền, chạy tiếp sau sự cố, outbox, gateway ngân sách/công tắc/dự phòng, báo cáo số do code đếm |

Chạy MCP server (lab08) ngoài Maven, vì stdout phải sạch cho giao thức:

```bash
mvn -q package dependency:copy-dependencies
java -cp "target/classes:target/dependency/*" com.shopnow.ai.lab08.ShopNowMcpServer
claude mcp add shopnow-orders -- java -cp "target/classes:target/dependency/*" com.shopnow.ai.lab08.ShopNowMcpServer
```

## Lớp dùng chung (`common`)

- `Llm`: một client cho cả ứng dụng (retry 3 lần, timeout 2 phút), hằng số model, `ask`, `structured`, nối lượt assistant.
- `CostMeter`: quy token ra USD theo bảng giá 11/2026, gồm đọc/ghi cache (kiểm tra lại trang giá trước khi dùng cho báo cáo).
- `ShopNowData`: "backend" giả lập (đơn hàng, vận chuyển, yêu cầu hoàn tiền idempotent có giới hạn cứng).
- `Policies`: đọc tài liệu chính sách trong `src/main/resources/policies` và tách theo mục.
- `ToolSpec`: dựng định nghĩa tool có JSON Schema, bật `strict`.

## Lưu ý

- Mọi lần chạy đều tốn tiền thật (thường dưới vài xu mỗi lab ở Nấc 1).
- Output của model không cố định; số liệu trong bài viết là minh hoạ, hãy đo lại bằng lab.
