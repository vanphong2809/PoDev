---
id: art-system-design-bulkhead
slug: system-design-bulkhead
title: "Bulkhead pattern chuyên sâu: cô lập tài nguyên theo phụ thuộc, theo loại tải và theo tenant"
summary: "Chia tài nguyên thành khoang để một phần hỏng không kéo cả hệ thống: semaphore và thread pool bulkhead, định luật Little, tách connection pool, bulkhead theo tenant, cell và virtual thread."
topic: system-design
subtopic: "Core"
level: intermediate
readTimeMin: 35
tags: [bulkhead, isolation, littles-law, resilience4j, connection-pool, cell-architecture]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-61, q-system-design-62]
relatedArticles: [system-design-resilience, system-design-circuit-breaker]
---

Một con tàu có thân chia thành nhiều khoang kín nước: thủng một khoang, nước chỉ tràn vào khoang đó, tàu vẫn nổi. Trong phần mềm, "nước" là các request đang chờ một phụ thuộc chậm, và "khoang" là phần tài nguyên (thread, connection, hàng đợi, instance) được dành riêng cho từng loại công việc. Không có khoang, một phụ thuộc phụ chậm đi là đủ làm cạn thread của cả service, và trang sản phẩm chết theo service đánh giá. Bài [Resilience](system-design-resilience) đã giới thiệu bulkhead; bài này đi sâu vào các loại bulkhead, cách tính giới hạn từ số liệu thật, và bulkhead ở các tầng khác nhau của hệ thống.

## 1. Tổng quan: bulkhead là gì và tại sao cần

Mục này trả lời: tài nguyên dùng chung làm lỗi lan ra thế nào, bulkhead cô lập cái gì, và khi nào cô lập là thừa.

### 1.1 Vấn đề cần giải quyết

Product service của **ShopNow** chạy trên Tomcat với 200 thread, gọi bốn phụ thuộc: giá (40 ms), tồn kho (30 ms), đánh giá (60 ms), gợi ý (80 ms). Lúc bình thường, mỗi request dùng thread khoảng 250 ms, 200 thread phục vụ thoải mái 300 request mỗi giây. Ba sự cố:

- **Service gợi ý chậm lên 3 giây** do một lần deploy lỗi. Mọi request trang sản phẩm phải chờ gợi ý (timeout 3 giây); mỗi request giữ thread hơn 3 giây; 300 request mỗi giây cần hơn 900 thread. 200 thread cạn trong chưa tới một giây, và **toàn bộ** API của product service (kể cả API giá cho trang giỏ hàng, không liên quan gì tới gợi ý) trả lỗi.
- **Báo cáo của admin chiếm hết connection.** Product service dùng một pool HikariCP 20 connection cho cả API khách hàng và trang báo cáo của admin. Một admin chạy báo cáo 3 tháng giữ 15 connection mỗi lần 40 giây; API khách hàng chờ connection và timeout.
- **Một người bán lớn đồng bộ 500.000 sản phẩm** qua API nhập hàng. Hàng đợi xử lý chung bị lấp đầy bởi việc của một người bán; 2.000 người bán khác chờ hàng giờ mới thấy sản phẩm mới của mình được cập nhật.

Ba sự cố, cùng một gốc: **tài nguyên dùng chung không có giới hạn theo người dùng tài nguyên**. Một bên tham lam (hoặc một bên đang hỏng) chiếm hết, mọi bên khác chết theo.

### 1.2 Bulkhead là gì

**Bulkhead** là việc chia một tài nguyên hữu hạn thành các **phần riêng có giới hạn** cho từng loại công việc, để khi một loại công việc chiếm hết phần của nó, các loại khác vẫn còn phần của mình. "Tài nguyên" có thể là:

- **Số lời gọi đồng thời** tới một phụ thuộc (semaphore bulkhead).
- **Thread** chạy các lời gọi đó (thread pool bulkhead).
- **Connection** tới database (pool riêng).
- **Hàng đợi** công việc (hàng đợi riêng theo loại hoặc theo khách).
- **Instance, pod, cụm máy** (deployment riêng, cell riêng).

Câu hỏi bulkhead trả lời không phải "phụ thuộc này có hỏng không" (đó là việc của circuit breaker) mà là "**khi** nó hỏng hoặc khi một bên dùng quá nhiều, **thiệt hại dừng lại ở đâu**".

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới các quầy thu ngân ở siêu thị. Nếu mọi khách xếp một hàng chung trước 10 quầy, một khách thanh toán bằng 50 phiếu giảm giá làm cả hàng đứng lại. Siêu thị chia quầy: 2 quầy "dưới 10 món", 1 quầy cho khách doanh nghiệp, 7 quầy chung. Khách mua ít đồ không bao giờ phải chờ sau một xe đẩy đầy hàng.

Phép so sánh đúng ở chỗ chia tài nguyên theo loại khách để một loại không làm chặn loại khác. Nó thiếu một điểm: chia quá nhỏ thì lãng phí (quầy doanh nghiệp đứng không trong khi hàng chung dài dằng dặc). Bulkhead luôn là đánh đổi giữa **cô lập** và **tận dụng**.

**Vị trí trong hệ thống.**

```text
 Product service (200 thread Tomcat)
 ┌──────────────────────────────────────────────────────────────────┐
 │ request ─┬─▶ [bulkhead pricing    ≤ 40 đồng thời] ─▶ PricingSvc  │
 │          ├─▶ [bulkhead inventory  ≤ 30]           ─▶ InventorySvc│
 │          ├─▶ [bulkhead reviews    ≤ 30]           ─▶ ReviewSvc   │
 │          └─▶ [bulkhead recommend  ≤ 30] ──đầy──▶ bỏ qua gợi ý    │
 │ HikariCP: pool "api" 15 connection │ pool "report" 5 connection  │
 └──────────────────────────────────────────────────────────────────┘
   recommend chậm 3 s: tối đa 30 thread kẹt ở đó, 170 thread còn lại phục vụ bình thường
```

### 1.3 Dùng để làm gì

- **Cô lập phụ thuộc chậm:** phụ thuộc phụ chậm không làm cạn thread của luồng chính.
- **Tách tải tương tác và tải nền:** API khách hàng và báo cáo, job nhập hàng có pool connection, executor, hàng đợi riêng.
- **Công bằng giữa khách hàng (tenant):** một khách hàng lớn không chiếm hết hàng đợi của mọi khách khác.
- **Ưu tiên lưu lượng quan trọng:** thanh toán có phần tài nguyên riêng không bị lưu lượng duyệt sản phẩm chiếm.
- **Giới hạn bán kính ảnh hưởng ở quy mô hạ tầng:** chia hệ thống thành các cell độc lập, một cell hỏng chỉ ảnh hưởng một phần khách.

### 1.4 Vì sao chọn bulkhead (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Tài nguyên dùng chung, không giới hạn | Tận dụng tối đa lúc bình thường | Một bên hỏng hoặc tham lam làm chết mọi bên | Hệ thống nhỏ, một loại tải |
| **Semaphore bulkhead** | Rẻ, không thêm thread, chạy trên thread của caller | Thread caller vẫn bị chặn trong lời gọi; không giúp nếu bản thân lời gọi không có timeout | Lời gọi đồng bộ có timeout; virtual thread |
| **Thread pool bulkhead** | Thread riêng; caller có thể bỏ chờ | Thêm thread, chuyển ngữ cảnh, mất `ThreadLocal`; code bất đồng bộ | Lời gọi blocking không tin cậy timeout, cần cách ly mạnh |
| **Tách pool connection, hàng đợi, executor** | Cô lập theo loại tải ngay ở tài nguyên khan hiếm | Tổng tài nguyên bị chia nhỏ | Tải tương tác và tải nền cùng service |
| **Tách deployment/cell** | Cô lập mạnh nhất (bộ nhớ, CPU, lỗi tiến trình) | Chi phí hạ tầng và vận hành | Quy mô lớn, yêu cầu availability cao |

**Khi nào không nên thêm bulkhead:**

- **Service chỉ có một loại tải và một phụ thuộc**: không có ai để cô lập với ai; một giới hạn tổng (connection pool, thread pool) là đủ.
- **Chia quá nhỏ khi lưu lượng thấp**: 5 khoang mỗi khoang 4 thread làm mỗi khoang dễ đầy do dao động ngẫu nhiên, trong khi tổng 20 thread dùng chung vẫn thừa. Chỉ tách khi có bằng chứng một loại tải gây hại cho loại khác.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Resilience: retry, circuit breaker, bulkhead](system-design-resilience). Bài [Circuit breaker chuyên sâu](system-design-circuit-breaker) giúp hiểu mục 3.5.

- **Mục 2**: thuật ngữ và mô hình tư duy "giới hạn = lưu lượng × thời gian".
- **Mục 3**: lỗi lan qua tài nguyên dùng chung thế nào, semaphore và thread pool bulkhead hoạt động ra sao, tính giới hạn bằng định luật Little, bulkhead ở tầng connection và hàng đợi, bulkhead với virtual thread, quan hệ với circuit breaker.
- **Mục 4**: bulkhead cho từng phụ thuộc của trang sản phẩm, tách pool connection, executor riêng theo loại việc, công bằng theo tenant, giới hạn tự thích ứng, cell.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn tính được giới hạn cho mỗi khoang từ lưu lượng và độ trễ thật, chọn đúng loại bulkhead, và biết đặt bulkhead ở tầng nào của hệ thống.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy để tính kích thước mỗi khoang.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Concurrency** (độ đồng thời) | Số việc đang được xử lý cùng lúc | 18 lời gọi tới reviews đang chờ phản hồi |
| **Semaphore** | Bộ đếm giấy phép: lấy một giấy phép trước khi làm, trả khi xong | Tối đa 30 giấy phép |
| **Thread pool bulkhead** | Pool thread và hàng đợi riêng cho một loại lời gọi | 10 thread, hàng đợi 50 |
| **`maxWaitDuration`** | Thời gian tối đa chờ giấy phép trước khi bị từ chối | 0: từ chối ngay |
| **`BulkheadFullException`** | Exception khi không lấy được giấy phép / chỗ trong hàng đợi | Kích hoạt fallback |
| **Little's law** | Định luật: số việc đang xử lý = tốc độ đến × thời gian xử lý | L = λ × W |
| **Load shedding** | Chủ động từ chối một phần tải khi quá sức để phần còn lại được phục vụ | Trả 503 cho lưu lượng không quan trọng |
| **Noisy neighbor** | Một khách hàng/tenant dùng nhiều tài nguyên làm ảnh hưởng người khác | Người bán đồng bộ 500.000 sản phẩm |
| **Cell** | Một bản sao đầy đủ, độc lập của hệ thống phục vụ một phần khách hàng | Cell 1 phục vụ người bán có id chẵn |
| **Blast radius** | Phạm vi bị ảnh hưởng khi một thành phần hỏng | Một cell trong 10: 10% khách |

**Mô hình tư duy: giới hạn = lưu lượng × thời gian, cộng khoảng dự phòng.**

```text
 Định luật Little:  số lời gọi đồng thời  L = λ (lời gọi/giây) × W (giây mỗi lời gọi)

 reviews bình thường:   λ = 300/s,  W = 0,06 s  → L ≈ 18
 reviews lúc sale:      λ = 2.000/s, W = 0,06 s → L ≈ 120
 reviews lúc hỏng:      λ = 300/s,  W = 3 s     → L ≈ 900   ← không khoang nào nên chứa nổi

 Giới hạn của khoang = L lúc cao điểm bình thường × hệ số dự phòng (1,5–3)
   → đủ rộng cho tải thật, đủ hẹp để lúc hỏng chỉ một phần nhỏ thread bị kẹt
```

Bulkhead hoạt động đúng khi giới hạn **lớn hơn** độ đồng thời lúc khoẻ và **nhỏ hơn nhiều** độ đồng thời lúc hỏng. Khoảng giữa hai con số đó là nơi đặt giới hạn.

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: lỗi lan qua tài nguyên dùng chung ra sao, semaphore bulkhead, thread pool bulkhead, tính giới hạn bằng định luật Little, bulkhead ở tầng connection và hàng đợi, và bulkhead khi dùng virtual thread cùng quan hệ với circuit breaker.

### 3.1 Lỗi lan qua tài nguyên dùng chung

Sơ đồ dưới đây so sánh sự cố gợi ý chậm của ShopNow khi không có và khi có bulkhead.

```flow
title: Gợi ý chậm 3 giây: không có và có bulkhead
actors: Khách (300 req/s), Tomcat (200 thread), Bulkhead recommend (30), RecommendService
Khách (300 req/s) -> Tomcat (200 thread): request trang sản phẩm | Mỗi request cần gọi gợi ý.
note: Không có bulkhead
Tomcat (200 thread) -> RecommendService: mỗi thread chờ 3 s | 300 req/s × 3 s = 900 thread cần dùng.
Tomcat (200 thread) -x Khách (300 req/s): sau ~0,7 s hết thread: mọi API đều chậm hoặc lỗi | Kể cả API giá cho giỏ hàng.
note: Có bulkhead 30 cho gợi ý (maxWait = 0)
Tomcat (200 thread) -> Bulkhead recommend (30): xin giấy phép
Bulkhead recommend (30) -> RecommendService: tối đa 30 lời gọi cùng lúc | 30 thread bị kẹt 3 s ở đây.
Bulkhead recommend (30) -x Tomcat (200 thread): BulkheadFullException ngay cho các request khác | Không chờ.
Tomcat (200 thread) --> Khách (300 req/s): trang sản phẩm không có gợi ý, trong ~250 ms | 170 thread còn lại phục vụ bình thường.
```

Các bước của sự lan truyền khi không có bulkhead:

1. Phụ thuộc chậm làm **thời gian giữ thread** của mỗi request tăng (W tăng).
2. Với cùng tốc độ request đến (λ), số thread cần dùng tăng tỉ lệ (L = λ × W).
3. L vượt số thread có trong pool: request mới phải xếp hàng chờ thread (hàng đợi của Tomcat, `server.tomcat.accept-count`), rồi bị từ chối kết nối.
4. **Mọi** endpoint dùng chung pool thread đó đều bị ảnh hưởng, kể cả endpoint không gọi phụ thuộc chậm.
5. Các service gọi product service cũng chờ, và chuỗi lặp lại ở tầng trên: lỗi dây chuyền.

Bulkhead cắt chuỗi ở bước 2: số thread có thể kẹt ở phụ thuộc chậm bị chặn trên bởi giới hạn của khoang, bất kể W tăng bao nhiêu.

**Hệ quả thực tế:** mỗi phụ thuộc có thể chậm (gần như mọi phụ thuộc qua mạng) cần một giới hạn đồng thời riêng; giới hạn tổng của Tomcat không bảo vệ được endpoint này khỏi endpoint kia.

### 3.2 Semaphore bulkhead

Semaphore bulkhead giới hạn số lời gọi đồng thời **trên chính thread của caller**. Các bước khi một lời gọi đi qua:

1. Caller xin một giấy phép từ semaphore.
2. Còn giấy phép: lấy, gọi phụ thuộc **trên thread hiện tại**, trả giấy phép khi xong (kể cả khi lỗi).
3. Hết giấy phép: chờ tối đa `maxWaitDuration`; có giấy phép trong lúc chờ thì tiếp tục, hết thời gian thì ném `BulkheadFullException`.

Với Resilience4j 2.2.0, mặc định là 25 lời gọi đồng thời và **không chờ** (`maxWaitDuration = 0`), đã kiểm tra bằng `BulkheadConfig.ofDefaults()`. Đã chạy thử với giới hạn 3: 10 thread cùng gọi một lời gọi đang bị giữ, 3 lời gọi được vào, 7 lời gọi bị từ chối **ngay lập tức** với `BulkheadFullException`; khi 3 lời gọi đầu xong, cả 3 đều thành công.

Ưu điểm: gần như không tốn gì thêm (không thread mới, không chuyển ngữ cảnh), `ThreadLocal` (MDC, security context, transaction) vẫn nguyên. Giới hạn: thread của caller **vẫn bị chặn** trong suốt lời gọi. Nếu lời gọi không có timeout, 30 thread kẹt mãi; vì vậy semaphore bulkhead luôn đi cùng timeout của client.

`maxWaitDuration` > 0 làm bulkhead trở thành một hàng đợi ngắn: hấp thụ dao động nhỏ (giấy phép được trả sau vài mili giây), nhưng trong lúc phụ thuộc hỏng, mọi request đều chờ đủ thời gian đó trước khi bị từ chối. Giữ giá trị này nhỏ (vài chục mili giây) hoặc bằng 0.

**Hệ quả thực tế:** semaphore bulkhead là lựa chọn mặc định cho lời gọi đồng bộ có timeout; nó giới hạn thiệt hại mà gần như không thêm chi phí.

### 3.3 Thread pool bulkhead

Thread pool bulkhead chạy lời gọi trên **pool thread riêng** của khoang:

1. Caller gửi lời gọi vào executor của khoang, nhận về `CompletableFuture`.
2. Pool có thread rảnh: chạy ngay. Không có: lời gọi vào **hàng đợi** có giới hạn. Hàng đợi đầy: `BulkheadFullException`.
3. Caller chờ future với timeout của riêng nó; hết thời gian thì caller **bỏ đi** (thread của caller được giải phóng), dù thread trong pool có thể vẫn đang kẹt.

Mặc định của Resilience4j 2.2.0 (`ThreadPoolBulkheadConfig.ofDefaults()`, đã kiểm tra trên máy 10 CPU): `maxThreadPoolSize` bằng số CPU (10), `coreThreadPoolSize` bằng số CPU trừ 1 (9), hàng đợi 100, keep-alive 20 ms. Số thread mặc định theo CPU hợp với việc tính toán, **không** hợp với lời gọi I/O; luôn cấu hình theo định luật Little (mục 3.4).

So với semaphore bulkhead:

| | Semaphore | Thread pool |
|---|---|---|
| Thread của caller khi phụ thuộc chậm | Bị chặn tới timeout | Được giải phóng khi caller hết kiên nhẫn |
| Chi phí | Gần như không | Thread riêng, chuyển ngữ cảnh, hàng đợi |
| `ThreadLocal` (MDC, security, transaction) | Giữ nguyên | Mất; phải truyền thủ công (`ContextPropagator`) |
| Lời gọi không có timeout | Không bảo vệ được thread caller | Bảo vệ được thread caller (thread trong pool vẫn kẹt) |
| Code | Đồng bộ | Bất đồng bộ (`CompletionStage`) |

**Hệ quả thực tế:** dùng thread pool bulkhead khi cần cách ly mạnh với một thư viện blocking không tin được timeout (SDK của bên thứ ba), hoặc khi đã viết code bất đồng bộ; còn lại dùng semaphore.

### 3.4 Tính giới hạn bằng định luật Little

Định luật Little (`L = λ × W`) đúng với mọi hệ thống ổn định có việc đến và việc đi, nên cho phép tính giới hạn từ số liệu có sẵn trên dashboard:

1. Lấy **λ**: tốc độ lời gọi tới phụ thuộc ở cao điểm bình thường (ví dụ đợt sale năm trước), theo **từng instance** của service gọi.
2. Lấy **W**: thời gian một lời gọi ở **p99** lúc khoẻ (không dùng trung bình, vì đuôi chậm chiếm thread lâu).
3. Tính `L = λ × W`: độ đồng thời cần cho tải bình thường.
4. Nhân hệ số dự phòng 1,5–3 cho dao động và tăng trưởng: đó là giới hạn của khoang.
5. Kiểm tra lại: lúc phụ thuộc hỏng (W bằng timeout), số thread kẹt tối đa bằng giới hạn này. Cộng giới hạn của mọi khoang phụ phải nhỏ hơn nhiều so với tổng thread, để luồng chính còn thread.

Ví dụ cho product service (6 instance, số liệu minh hoạ):

| Phụ thuộc | λ mỗi instance (sale) | W p99 | L | Giới hạn (× 2) | Lúc hỏng: thread kẹt tối đa |
|---|---|---|---|---|---|
| pricing | 330/s | 0,05 s | 16,5 | 35 | 35 |
| inventory | 330/s | 0,04 s | 13 | 30 | 30 |
| reviews | 330/s | 0,08 s | 26 | 50 | 50 |
| recommend | 330/s | 0,10 s | 33 | 60 | 60 |

Nếu cả recommend và reviews cùng hỏng, tối đa 110 trong 200 thread bị kẹt; 90 thread còn lại vẫn phục vụ được phần còn lại. Muốn chắc hơn, giảm giới hạn của khoang phụ (recommend 40) và chấp nhận từ chối sớm hơn lúc tải cao bất thường.

**Hệ quả thực tế:** giới hạn đến từ số liệu, không đoán; tính lại sau mỗi đợt thay đổi lớn về lưu lượng hoặc độ trễ, và theo dõi tỉ lệ bị từ chối lúc bình thường (phải gần 0).

### 3.5 Bulkhead ở tầng connection, hàng đợi, executor

Bulkhead không chỉ là semaphore quanh lời gọi HTTP. Mọi tài nguyên hữu hạn dùng chung đều có thể là nơi lỗi lan:

1. **Connection pool database.** Một pool cho mọi việc: báo cáo dài giữ connection, API ngắn chờ connection (sự cố thứ hai của ShopNow). Bulkhead ở đây là **nhiều pool** (`DataSource` riêng cho API và cho báo cáo, hoặc báo cáo chạy trên replica có pool riêng), mỗi pool có giới hạn và timeout lấy connection riêng.
2. **Executor cho việc bất đồng bộ.** `@Async` dùng chung một executor cho gửi email, xuất báo cáo, đồng bộ đối tác: báo cáo chiếm hết thread, email chờ. Mỗi loại việc một executor có kích thước và hàng đợi riêng.
3. **Hàng đợi công việc.** Một hàng đợi chung cho mọi người bán: một người bán đẩy 500.000 việc vào, người khác chờ (sự cố thứ ba). Bulkhead là chia hàng đợi theo **mức ưu tiên** hoặc **theo tenant**, hoặc có hạn mức mỗi tenant (mục 4.4).
4. **Partition/consumer của message broker.** Một topic chung cho sự kiện quan trọng và sự kiện thống kê: consumer chậm vì thống kê làm trễ sự kiện quan trọng. Tách topic và consumer group.
5. **Tài nguyên tính toán.** Hai loại tải trong cùng pod tranh CPU, bộ nhớ; tách deployment (pod riêng cho API và cho worker) để giới hạn của Kubernetes cô lập chúng.

**Hệ quả thực tế:** khi phân tích một sự cố "một thứ làm chết mọi thứ", tìm tài nguyên dùng chung trên đường đi; đó là nơi cần khoang.

### 3.6 Bulkhead khi dùng virtual thread, và quan hệ với circuit breaker

**Với virtual thread** (Java 21, `spring.threads.virtual.enabled=true`), thread không còn là tài nguyên khan hiếm: 900 request kẹt chờ gợi ý chỉ là 900 virtual thread, tốn rất ít bộ nhớ. Nhưng điều đó **không** làm bulkhead thừa:

- Tài nguyên khan hiếm chuyển sang chỗ khác: **connection pool** (20 connection), **phụ thuộc phía sau** (service gợi ý đang yếu nhận 900 request đồng thời thay vì 200), **bộ nhớ** của các request đang giữ dữ liệu.
- Không còn giới hạn tự nhiên của pool thread, nên lượng request đồng thời tăng không giới hạn cho tới khi một tài nguyên khác cạn, thường là theo cách khó chẩn đoán hơn.

Vì vậy với virtual thread, semaphore bulkhead quanh mỗi phụ thuộc còn **quan trọng hơn**: nó là giới hạn đồng thời duy nhất còn lại. Bài virtual thread trong chủ đề Java đi chi tiết về giới hạn tải khi dùng virtual thread.

**Quan hệ với circuit breaker:**

| | Bulkhead | Circuit breaker |
|---|---|---|
| Câu hỏi | Bao nhiêu lời gọi được chạy cùng lúc? | Phụ thuộc có đang hỏng không? |
| Phản ứng khi phụ thuộc chậm | Giới hạn số thread bị kẹt ngay lập tức | Sau khi đủ mẫu, ngừng gọi hẳn |
| Phản ứng khi tải tăng nhưng phụ thuộc khoẻ | Có thể từ chối phần vượt giới hạn | Không làm gì |

Hai cơ chế bổ sung nhau: bulkhead bảo vệ **ngay từ giây đầu** của sự cố (trước khi breaker có đủ dữ liệu), breaker giảm tải cho phụ thuộc và cho fail fast sau đó. `BulkheadFullException` nên nằm trong `ignoreExceptions` của breaker: khoang đầy là do caller quá tải, không phải phụ thuộc hỏng.

**Hệ quả thực tế:** đặt cả hai quanh mỗi phụ thuộc quan trọng; chuyển sang virtual thread là lúc kiểm tra lại mọi giới hạn đồng thời, không phải lúc bỏ chúng.

## 4. Sử dụng trong thực tế

Mục này sửa ba sự cố của ShopNow ở mục 1.1 và thêm các dạng bulkhead ở tầng cao hơn. Code dùng Java 21, Resilience4j 2.2 (`resilience4j-bulkhead`), Spring Boot 3.x, HikariCP; hành vi bulkhead đã chạy thử với Resilience4j 2.2.0.

### 4.1 Semaphore bulkhead cho từng phụ thuộc của trang sản phẩm

Bối cảnh: sự cố thứ nhất. Giới hạn lấy từ bảng ở mục 3.4.

```yaml
resilience4j:
  bulkhead:
    configs:
      default:
        maxWaitDuration: 0ms           # không chờ: đầy là từ chối ngay
    instances:
      pricing:    { maxConcurrentCalls: 35 }
      inventory:  { maxConcurrentCalls: 30 }
      reviews:    { maxConcurrentCalls: 50 }
      recommend:  { maxConcurrentCalls: 40 }
```

```java
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import java.util.List;

@Service
class RecommendationBlock {
    private final Bulkhead bulkhead;
    private final RecommendClient client;            // RestClient có connect/read timeout 300 ms
    private final TopSellersCache topSellers;

    RecommendationBlock(BulkheadRegistry registry, RecommendClient client, TopSellersCache topSellers) {
        this.bulkhead = registry.bulkhead("recommend");
        this.client = client;
        this.topSellers = topSellers;
    }

    List<ProductCard> forProduct(long productId, long categoryId) {
        try {
            return bulkhead.executeSupplier(() -> client.forProduct(productId, 6));
        } catch (BulkheadFullException e) {
            return topSellers.forCategory(categoryId);   // khoang đầy: dùng danh sách bán chạy đã cache
        } catch (TransientDownstreamException e) {
            return topSellers.forCategory(categoryId);
        }
    }
}
```

Các quyết định:

- **Timeout ở client là bắt buộc**: semaphore bulkhead chỉ giới hạn số thread kẹt, không giải phóng chúng; timeout 300 ms bảo đảm mỗi thread kẹt tối đa 300 ms.
- **`maxWaitDuration: 0`**: lúc phụ thuộc hỏng, request không mất thêm thời gian chờ giấy phép.
- **Fallback khi khoang đầy** giống fallback khi lời gọi lỗi: người dùng thấy gợi ý chung thay vì trang lỗi.

Với cấu hình này, sự cố gợi ý chậm 3 giây chỉ làm tối đa 40 thread kẹt mỗi lần tối đa 300 ms; trang sản phẩm vẫn trả về, phần gợi ý dùng danh sách chung.

**Cách kiểm chứng:** load test 300 req/s trên một instance trong khi service gợi ý giả lập chậm 3 giây (proxy gây trễ hoặc WireMock); khẳng định p99 của API giá (không gọi gợi ý) không đổi, và metric `resilience4j_bulkhead_available_concurrent_calls{name="recommend"}` chạm 0 trong khi các bulkhead khác vẫn còn chỗ.

### 4.2 Tách pool connection cho API và báo cáo

Bối cảnh: sự cố thứ hai. Báo cáo của admin chạy trên pool riêng, nhỏ, trỏ vào read replica.

```java
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

@Configuration
class DataSourceBulkheads {

    @Bean @Primary
    DataSource apiDataSource(DbProps p) {
        HikariConfig c = base(p.primaryUrl(), p);
        c.setPoolName("api");
        c.setMaximumPoolSize(15);
        c.setConnectionTimeout(500);               // API không chờ connection quá 0,5 s
        return new HikariDataSource(c);
    }

    @Bean
    DataSource reportDataSource(DbProps p) {
        HikariConfig c = base(p.replicaUrl(), p);   // báo cáo đọc replica
        c.setPoolName("report");
        c.setMaximumPoolSize(4);                   // tối đa 4 báo cáo chạy cùng lúc
        c.setConnectionTimeout(10_000);            // báo cáo chờ được
        return new HikariDataSource(c);
    }

    @Bean
    JdbcClient reportJdbc(@Qualifier("reportDataSource") DataSource ds) { return JdbcClient.create(ds); }
}
```

Báo cáo giờ chỉ dùng tối đa 4 connection trên **replica**; API khách hàng có 15 connection riêng trên primary với timeout lấy connection ngắn. Báo cáo thứ 5 chờ tối đa 10 giây rồi lỗi, thay vì làm API khách hàng lỗi. Cộng số connection của mọi pool trên mọi instance phải nằm trong `max_connections` của database (ví dụ 6 instance × (15 + 4) = 114).

Cách tách tương tự cho executor của việc nền:

```java
@Bean("emailExecutor")    ThreadPoolTaskExecutor email()    { return bounded("email-", 4, 500); }
@Bean("reportExecutor")   ThreadPoolTaskExecutor report()   { return bounded("report-", 2, 20); }
@Bean("partnerExecutor")  ThreadPoolTaskExecutor partner()  { return bounded("partner-", 4, 200); }

private ThreadPoolTaskExecutor bounded(String prefix, int threads, int queue) {
    var ex = new ThreadPoolTaskExecutor();
    ex.setCorePoolSize(threads);
    ex.setMaxPoolSize(threads);
    ex.setQueueCapacity(queue);                   // hàng đợi có giới hạn: đầy thì từ chối
    ex.setThreadNamePrefix(prefix);
    return ex;
}
```

`@Async("emailExecutor")` gửi email không bao giờ phải chờ sau báo cáo. Hàng đợi có giới hạn biến "dồn việc vô hạn trong bộ nhớ" thành lỗi rõ ràng (`TaskRejectedException`) để xử lý.

### 4.3 Thread pool bulkhead cho SDK không tin được

Bối cảnh: ShopNow tích hợp SDK của một đối tác vận chuyển; SDK dùng thư viện HTTP riêng và đôi khi treo dù đã đặt timeout.

```java
import io.github.resilience4j.bulkhead.ThreadPoolBulkhead;
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadConfig;
import java.time.Duration;
import java.util.concurrent.*;

class PartnerShippingGateway {
    private final ThreadPoolBulkhead bulkhead = ThreadPoolBulkhead.of("partner-x",
            ThreadPoolBulkheadConfig.custom()
                    .coreThreadPoolSize(8)
                    .maxThreadPoolSize(8)
                    .queueCapacity(20)
                    .build());
    private final PartnerSdk sdk;

    ShippingQuote quote(ShipmentRequest req) {
        CompletionStage<ShippingQuote> stage = bulkhead.executeSupplier(() -> sdk.quote(req));   // chạy trên pool riêng
        try {
            return stage.toCompletableFuture().get(2, TimeUnit.SECONDS);   // caller chỉ chờ 2 s
        } catch (TimeoutException e) {
            throw new TransientDownstreamException("partner-x chậm", null, e);
        } catch (ExecutionException e) {
            throw new TransientDownstreamException("partner-x lỗi", null, e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
```

Sơ đồ dưới đây theo ba request khi SDK của đối tác bắt đầu treo.

```flow
title: SDK đối tác treo: thread pool bulkhead giữ thread của request
actors: Thread request (Tomcat), Bulkhead partner-x, SDK đối tác
Thread request (Tomcat) -> Bulkhead partner-x: quote() đơn 7001 | Việc được đưa sang 1 trong 8 thread của pool.
Bulkhead partner-x -> SDK đối tác: sdk.quote() | SDK treo, không tôn trọng timeout của chính nó.
Thread request (Tomcat) -x Thread request (Tomcat): get(2s) hết giờ | Thread request được giải phóng, trả lỗi tạm thời; thread của pool vẫn kẹt.
Thread request (Tomcat) -> Bulkhead partner-x: các quote() tiếp theo | 8 thread kẹt dần, việc mới vào hàng đợi 20 chỗ.
Bulkhead partner-x -x Thread request (Tomcat): BulkheadFullException ngay | Pool và hàng đợi đầy: từ chối tức thì, không chờ 2 giây.
Thread request (Tomcat) -> Thread request (Tomcat): fallback: ẩn lựa chọn partner-x | Trang thanh toán vẫn hiện các hãng vận chuyển khác.
note: Tối đa 8 thread và 20 việc bị giữ bởi partner-x; 200 thread của Tomcat không bị ảnh hưởng
```

Nếu SDK treo, tối đa 8 thread của pool `partner-x` kẹt (cùng 20 việc trong hàng đợi); thread của request được giải phóng sau 2 giây. Khi pool và hàng đợi đầy, `executeSupplier` ném `BulkheadFullException` ngay. Đánh đổi: MDC và security context không tự đi theo sang thread của pool; dùng `ContextPropagator` của Resilience4j hoặc tự chép giá trị cần thiết vào lambda.

### 4.4 Công bằng theo tenant: hạn mức đồng thời cho mỗi người bán

Bối cảnh: sự cố thứ ba. Mọi người bán dùng chung worker nhập hàng; một người bán lớn chiếm hết.

Hai lớp bảo vệ:

1. **Hạn mức đồng thời theo người bán** tại worker: mỗi người bán tối đa 2 việc nhập hàng chạy cùng lúc.
2. **Lấy việc công bằng** từ hàng đợi: luân phiên giữa các người bán thay vì lấy theo thứ tự thời gian.

```java
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

class PerTenantLimiter {
    private final ConcurrentHashMap<Long, Semaphore> permits = new ConcurrentHashMap<>();
    private final int perTenant;

    PerTenantLimiter(int perTenant) { this.perTenant = perTenant; }

    boolean tryRun(long sellerId, Runnable task) {
        Semaphore s = permits.computeIfAbsent(sellerId, id -> new Semaphore(perTenant));
        if (!s.tryAcquire()) return false;          // người bán này đã đủ việc đang chạy: để lần sau
        try {
            task.run();
            return true;
        } finally {
            s.release();
        }
    }
}
```

Với hàng đợi trên PostgreSQL (bài job nền trong chủ đề này), lấy việc công bằng bằng cách chọn **việc cũ nhất của mỗi người bán**, rồi mới lấy trong số đó:

```sql
WITH per_seller AS (
    SELECT DISTINCT ON (seller_id) id, seller_id, run_at
    FROM import_jobs
    WHERE status = 'READY' AND run_at <= now()
    ORDER BY seller_id, run_at
)
SELECT id FROM import_jobs
WHERE id IN (SELECT id FROM per_seller ORDER BY run_at LIMIT 10)
FOR UPDATE SKIP LOCKED;
```

Mỗi lần nhận việc, mỗi người bán đóng góp tối đa một việc; người bán có 500.000 việc chỉ được một suất ngang với người bán có 1 việc. Bản rút gọn: `DISTINCT ON` trên bảng lớn cần index `(seller_id, run_at) WHERE status = 'READY'`; với hàng chục nghìn người bán, cân nhắc giữ danh sách người bán đang có việc ở bảng riêng.

Kết hợp thêm **hạn mức tần suất** ở API nhập hàng (mỗi người bán tối đa N việc mỗi phút) để người bán lớn biết trước giới hạn thay vì bị chậm âm thầm.

### 4.5 Giới hạn tự thích ứng

Bối cảnh: giới hạn cố định tính từ số liệu cũ trở nên sai khi phụ thuộc được nâng cấp (nhanh hơn) hoặc khi lưu lượng đổi hình dạng.

**Giới hạn đồng thời tự thích ứng** (adaptive concurrency limit) điều chỉnh giới hạn theo độ trễ quan sát được, tương tự cách TCP điều chỉnh cửa sổ gửi:

1. Ghi nhận độ trễ tốt nhất gần đây (độ trễ khi không có hàng đợi).
2. Nếu độ trễ hiện tại gần độ trễ tốt nhất: phụ thuộc còn sức, **tăng** giới hạn từ từ.
3. Nếu độ trễ hiện tại cao hơn hẳn: đang có hàng đợi ở phía sau, **giảm** giới hạn.
4. Từ chối lời gọi vượt giới hạn hiện tại.

Thư viện `concurrency-limits` mã nguồn mở của Netflix cài đặt các thuật toán này (Vegas, Gradient, AIMD) cho Java. Đánh đổi: hành vi khó dự đoán hơn giới hạn cố định, cần theo dõi giới hạn hiện tại như một metric. Dùng khi lưu lượng và độ trễ thay đổi nhiều, đội có đủ công cụ quan sát; còn lại, giới hạn cố định có tính toán là đủ.

### 4.6 Cell: bulkhead ở tầng hạ tầng

Bối cảnh: ShopNow lớn lên, và một sự cố database (hoặc một lần deploy lỗi) làm toàn bộ người bán không quản lý được cửa hàng. Đội chia nền tảng người bán thành các **cell**.

```text
              Cell router (định tuyến theo sellerId → cell, lưu trong bảng ánh xạ)
            ┌──────────────┬──────────────┬──────────────┐
            ▼              ▼              ▼              ▼
        Cell 1          Cell 2          Cell 3          Cell 4
   (service + DB    (service + DB    (service + DB    (service + DB
    + cache riêng)   + cache riêng)   + cache riêng)   + cache riêng)
    25% người bán    25% người bán    25% người bán    25% người bán
```

Mỗi cell là một bản sao đầy đủ, độc lập của các service quản lý người bán, có database và cache riêng. Một cell hỏng (database chết, deploy lỗi) chỉ ảnh hưởng người bán trong cell đó: blast radius giảm từ 100% xuống 25%. Deploy cũng đi theo từng cell (cell 1 trước, chờ, rồi các cell khác), nên lỗi của bản mới được phát hiện khi mới ảnh hưởng một phần.

Đánh đổi: chi phí hạ tầng cao hơn, router là thành phần quan trọng phải cực kỳ đơn giản và ổn định, dữ liệu chéo cell (báo cáo toàn sàn) phải gom từ nhiều nơi, và chuyển một người bán giữa các cell là một thao tác chuyển dữ liệu. Kiến trúc cell thường chỉ đáng làm ở quy mô lớn với yêu cầu availability cao; AWS mô tả cách tiếp cận này trong tài liệu về "cell-based architecture".

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây làm bulkhead hoặc không bảo vệ được gì, hoặc tự gây ra lỗi.

### 5.1 Bulkhead không có timeout bên trong

- **Triệu chứng:** khoang của một phụ thuộc đầy và không bao giờ trống lại; mọi lời gọi tới phụ thuộc đó bị từ chối kể cả khi nó đã hồi phục.
- **Nguyên nhân:** semaphore bulkhead giữ giấy phép cho tới khi lời gọi xong; lời gọi không có timeout thì không bao giờ xong.
- **Cách phát hiện:** `available_concurrent_calls` bằng 0 kéo dài; thread dump thấy thread kẹt trong lời gọi tới phụ thuộc.
- **Cách sửa:** timeout kết nối và đọc ở client cho mọi lời gọi; với thư viện không tin được, dùng thread pool bulkhead và timeout phía caller.

### 5.2 Giới hạn đoán, không tính

- **Triệu chứng:** lúc bình thường đã có request bị từ chối (giới hạn quá nhỏ); hoặc lúc sự cố vẫn cạn thread (giới hạn quá lớn, tổng các khoang lớn hơn pool chính).
- **Nguyên nhân:** giới hạn đặt theo cảm tính hoặc để mặc định (25 lời gọi, thread pool theo số CPU).
- **Cách phát hiện:** tỉ lệ `BulkheadFullException` lúc bình thường lớn hơn 0; cộng giới hạn các khoang so với số thread.
- **Cách sửa:** tính theo định luật Little từ λ và p99 thật, nhân hệ số dự phòng; kiểm tra tổng (mục 3.4).

### 5.3 Một tài nguyên dùng chung còn sót

- **Triệu chứng:** đã có bulkhead cho mọi lời gọi HTTP, nhưng một báo cáo vẫn làm API chậm, hoặc một loại việc nền vẫn làm việc khác chờ.
- **Nguyên nhân:** tài nguyên dùng chung ở tầng khác: connection pool, executor `@Async` mặc định, một topic Kafka chung, CPU của pod (mục 3.5).
- **Cách phát hiện:** trong sự cố, theo dõi mức sử dụng của mọi pool (Hikari `active`, `pending`; executor queue size); tìm tài nguyên bão hoà đầu tiên.
- **Cách sửa:** tách pool, executor, hàng đợi, deployment theo loại tải.

### 5.4 Bỏ bulkhead khi chuyển sang virtual thread

- **Triệu chứng:** sau khi bật virtual thread, một phụ thuộc chậm không còn làm cạn thread, nhưng làm cạn connection pool, làm phụ thuộc phía sau sập hẳn, hoặc làm heap tăng vọt.
- **Nguyên nhân:** giới hạn tự nhiên của pool thread biến mất; số request đồng thời tăng không giới hạn (mục 3.6).
- **Cách phát hiện:** số virtual thread đang hoạt động, Hikari `pending`, độ đồng thời tới phụ thuộc tăng vọt trong sự cố.
- **Cách sửa:** giữ semaphore bulkhead cho mỗi phụ thuộc và giới hạn tổng số request đồng thời ở đầu vào.

:::pitfall Tính BulkheadFullException là lỗi của phụ thuộc
Nếu circuit breaker đếm `BulkheadFullException` là lỗi, một đợt tăng tải bình thường (khoang đầy vì nhiều khách) làm breaker mở, và phụ thuộc hoàn toàn khoẻ bị ngừng gọi. Thêm `BulkheadFullException` vào `ignoreExceptions` của breaker; khoang đầy là tín hiệu về chính bạn, không phải về phụ thuộc.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các loại bulkhead và cách chọn.

**Các tầng bulkhead:**

| Tầng | Cô lập | Chi phí | Dùng khi |
|---|---|---|---|
| Semaphore quanh lời gọi | Số thread kẹt ở một phụ thuộc | Gần như không | Mặc định cho lời gọi đồng bộ có timeout |
| Thread pool quanh lời gọi | Thread caller khỏi lời gọi treo | Thread, chuyển ngữ cảnh, mất `ThreadLocal` | SDK blocking không tin timeout |
| Pool connection riêng | Connection DB theo loại tải | Tổng connection bị chia | Tải tương tác và báo cáo/batch cùng service |
| Executor, hàng đợi riêng | Việc nền theo loại, theo ưu tiên | Tài nguyên bị chia | Nhiều loại việc nền |
| Hạn mức theo tenant | Khách hàng với nhau | Logic lấy việc phức tạp hơn | Đa tenant, khách hàng có quy mô rất khác nhau |
| Deployment/pod riêng | CPU, bộ nhớ, lỗi tiến trình | Thêm pod, pipeline | Loại tải khác hẳn nhau (API và worker) |
| Cell | Toàn bộ hạ tầng | Rất cao | Quy mô lớn, availability rất cao |

**Giới hạn cố định hay tự thích ứng:**

| | Cố định (tính theo Little) | Tự thích ứng |
|---|---|---|
| Dự đoán được | Có | Khó hơn |
| Theo kịp thay đổi | Phải tính lại tay | Tự điều chỉnh |
| Hợp khi | Lưu lượng và độ trễ ổn định | Thay đổi nhiều, có công cụ quan sát tốt |

**Cây quyết định nhanh:**

```text
Có tài nguyên dùng chung giữa các loại công việc không?
├─ Lời gọi tới phụ thuộc có thể chậm       → semaphore bulkhead (giới hạn theo Little) + timeout
│     └─ Thư viện không tôn trọng timeout   → thread pool bulkhead + timeout phía caller
├─ Connection pool, executor, hàng đợi chung giữa tải tương tác và tải nền → tách theo loại
├─ Khách hàng có quy mô rất khác nhau        → hạn mức đồng thời + lấy việc công bằng theo tenant
└─ Một sự cố hạ tầng ảnh hưởng 100% khách là không chấp nhận được → cell
Luôn: fallback khi khoang đầy; breaker bỏ qua BulkheadFullException; giữ bulkhead khi dùng virtual thread
```

## 7. Góc phỏng vấn

Bulkhead thường được hỏi cùng circuit breaker. Người phỏng vấn muốn nghe bạn tìm tài nguyên dùng chung và tính được giới hạn.

:::interview "Bulkhead là gì? Bạn chọn giới hạn cho một bulkhead thế nào?"
**Ý chính:**

1. Bulkhead chia tài nguyên hữu hạn (lời gọi đồng thời, thread, connection, hàng đợi, instance) thành các khoang có giới hạn, để một phụ thuộc chậm hay một bên tham lam chỉ dùng hết khoang của mình.
2. Hai dạng trong code: semaphore (giới hạn lời gọi đồng thời trên thread caller, rẻ, cần timeout) và thread pool (pool riêng, caller bỏ chờ được, mất `ThreadLocal`).
3. Giới hạn theo định luật Little: `L = λ × W` với λ là tốc độ lời gọi lúc cao điểm, W là p99 lúc khoẻ; nhân hệ số dự phòng; tổng các khoang phụ nhỏ hơn nhiều so với tổng thread.
4. Khoang đầy thì từ chối ngay và dùng fallback.

**Điểm cộng:** nêu bulkhead ở tầng connection pool, executor, hàng đợi theo tenant, cell; giải thích vì sao virtual thread không làm bulkhead thừa; breaker bỏ qua `BulkheadFullException`.

**Câu trả lời bị trừ điểm:** "bulkhead là thread pool riêng" mà không nói tới việc tính giới hạn và các tầng khác.
:::

:::interview "Một khách hàng lớn làm chậm hệ thống của mọi khách hàng khác. Bạn thiết kế thế nào?"
**Trả lời:** đây là noisy neighbor trên tài nguyên dùng chung. Các lớp: rate limit theo tenant ở đầu vào; hạn mức đồng thời theo tenant ở worker; lấy việc công bằng (luân phiên theo tenant thay vì theo thời gian); tách hàng đợi theo mức ưu tiên hoặc gói dịch vụ; với khách cực lớn hoặc yêu cầu cao, đưa vào cell hoặc tài nguyên riêng.

**Câu trả lời bị trừ điểm:** "thêm server" (khách lớn sẽ chiếm luôn phần thêm).
:::

## Key takeaways

- Bulkhead chia tài nguyên dùng chung thành khoang có giới hạn để thiệt hại dừng lại ở một khoang.
- Semaphore bulkhead rẻ nhưng cần timeout bên trong; thread pool bulkhead cho thư viện blocking không tin được.
- Tính giới hạn bằng định luật Little từ lưu lượng cao điểm và p99 thật; tổng khoang phụ nhỏ hơn nhiều tổng thread.
- Bulkhead còn ở connection pool, executor, hàng đợi theo tenant, deployment và cell, không chỉ quanh lời gọi HTTP.
- Virtual thread không thay bulkhead; khoang đầy thì fallback, và breaker không đếm `BulkheadFullException`.
