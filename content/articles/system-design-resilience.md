---
id: art-system-design-resilience
slug: system-design-resilience
title: "Resilience: retry có backoff và jitter, circuit breaker, bulkhead, fallback"
summary: "Giữ hệ thống sống khi phụ thuộc lỗi: thử lại đúng lúc và đúng mức, backoff kèm jitter chống retry storm, circuit breaker ba trạng thái, bulkhead giới hạn đồng thời, fallback; cấu hình bằng Resilience4j."
topic: system-design
subtopic: "Core"
level: intermediate
readTimeMin: 27
tags: [resilience, retry, backoff, jitter, circuit-breaker, bulkhead, fallback, resilience4j]
updatedAt: 2026-11-13
relatedQuestions: [q-system-design-19, q-system-design-20, q-system-design-21]
relatedArticles: [system-design-communication, system-design-idempotency, distributed-rate-limiter, system-design-observability, spring-rest-client, spring-cloud-microservices, system-design-notification-system, system-design-retry-pattern, system-design-circuit-breaker, system-design-bulkhead]
---

Timeout ngăn một lời gọi chờ mãi (bài [Giao tiếp giữa các service](system-design-communication)), nhưng chưa trả lời câu hỏi tiếp theo: hết thời gian rồi thì làm gì. Thử lại có thể cứu một lỗi thoáng qua, cũng có thể nhân tải lên gấp nhiều lần và dìm chết một service vừa kịp hồi phục. Bài này đi qua bốn công cụ giữ hệ thống sống khi phụ thuộc gặp sự cố, cách chúng phối hợp, và những con số cấu hình cụ thể.

## 1. Tổng quan: resilience là gì và tại sao cần

Mục này trả lời: các phụ thuộc hỏng theo những kiểu nào, resilience nghĩa là gì, và bốn công cụ chính giải quyết gì.

### 1.1 Vấn đề cần giải quyết

Trang sản phẩm của **ShopNow** gọi bốn service: giá, tồn kho, đánh giá, gợi ý sản phẩm. Ba sự cố:

- Service đánh giá chập chờn 2 phút (cứ ba request lỗi một). Thư viện HTTP tự thử lại 3 lần; gateway phía trước cũng thử lại 3 lần; app mobile thử thêm 2 lần. Lượng request tới service đánh giá tăng gần 18 lần, và nó sập hẳn thay vì tự hồi phục.
- Service gợi ý chết hoàn toàn. Mỗi lần gọi chờ đủ 2 giây timeout rồi mới lỗi; trang sản phẩm vốn 200 ms thành hơn 2 giây cho **mọi** khách, dù không ai cần gợi ý để mua hàng.
- Service đánh giá chậm (không lỗi, chỉ chậm 5 giây). Mọi thread của product service lần lượt kẹt chờ nó; trang sản phẩm ngừng trả lời cả những phần không liên quan tới đánh giá.

### 1.2 Resilience là gì

**Resilience** (khả năng chịu lỗi) là khả năng của một service tiếp tục phục vụ, có thể ở mức suy giảm, khi các phụ thuộc của nó chậm hoặc lỗi; và **không làm** sự cố của người khác thành sự cố của mình, cũng không làm sự cố của mình tệ hơn. Bốn công cụ chính:

- **Retry** (thử lại): lặp lại lời gọi thất bại vì lỗi thoáng qua, có giới hạn và có khoảng chờ.
- **Circuit breaker** (cầu dao): khi phụ thuộc lỗi liên tục, ngừng gọi nó một thời gian, trả lỗi ngay; định kỳ thử lại để biết nó đã hồi phục chưa.
- **Bulkhead** (vách ngăn): giới hạn số lời gọi đồng thời tới mỗi phụ thuộc, để một phụ thuộc chậm không chiếm hết thread.
- **Fallback** (phương án dự phòng): khi không gọi được, trả một giá trị thay thế có chủ đích (danh sách rỗng, dữ liệu cũ) thay vì lỗi.

Hình dung hệ thống điện trong nhà. Retry là bật lại công tắc đèn khi nó chập chờn. Cầu dao tự ngắt khi một đường dây chập, để không cháy cả nhà; sau một lúc bạn thử bật lại, nếu vẫn chập thì nó ngắt tiếp. Vách ngăn là chia điện thành nhiều nhánh: bếp quá tải không làm mất điện phòng ngủ. Đèn pin là fallback: không có điện thì vẫn có ánh sáng, dù yếu hơn.

### 1.3 Dùng để làm gì

- **Vượt qua lỗi thoáng qua**: một gói tin mất, một instance khởi động lại, database chuyển primary.
- **Lỗi nhanh khi phụ thuộc chết**: không bắt khách chờ 2 giây cho một lời gọi chắc chắn thất bại.
- **Cô lập sự cố**: phụ thuộc chậm chỉ ảnh hưởng phần chức năng dùng nó.
- **Suy giảm có kiểm soát**: trang sản phẩm vẫn bán được hàng khi không có đánh giá và gợi ý.
- **Cho phụ thuộc thời gian hồi phục**: không dội thêm tải vào service đang quá tải.

### 1.4 Vì sao cần (và khi nào không dùng từng công cụ)

| Công cụ | Giải quyết | Không dùng khi |
|---|---|---|
| Retry | Lỗi thoáng qua | Thao tác không idempotent và không có khoá idempotency; lỗi do dữ liệu (400, 422); phụ thuộc đang quá tải |
| Circuit breaker | Phụ thuộc chết hoặc lỗi kéo dài | Lời gọi rất hiếm (không đủ số liệu để quyết định) |
| Bulkhead | Phụ thuộc chậm chiếm hết tài nguyên | Chỉ có một phụ thuộc và nó là bắt buộc |
| Fallback | Giữ chức năng chính khi phụ thuộc phụ lỗi | Dữ liệu bắt buộc phải đúng (giá, số dư); fallback sai còn tệ hơn lỗi |

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Giao tiếp giữa các service](system-design-communication) (timeout, cascading failure); [Idempotency](system-design-idempotency) (thử lại an toàn).

- **Mục 2**: thuật ngữ.
- **Mục 3**: các kiểu hỏng của phụ thuộc; retry, backoff, jitter và retry storm; circuit breaker; bulkhead và fallback; thứ tự kết hợp.
- **Mục 4**: cấu hình Resilience4j cho trang sản phẩm ShopNow, retry có jitter, chọn fallback cho từng phụ thuộc, kiểm chứng circuit breaker bằng test.
- **Mục 5–6**: các bẫy; chọn công cụ.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn cấu hình được retry không gây retry storm, circuit breaker với ngưỡng có lý do, và chọn đúng fallback cho từng phụ thuộc.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Transient failure** | Lỗi thoáng qua, tự hết sau thời gian ngắn | Timeout do một gói tin mất |
| **Exponential backoff** | Khoảng chờ giữa các lần thử tăng theo cấp số nhân | 100 ms, 200 ms, 400 ms |
| **Jitter** | Thêm ngẫu nhiên vào khoảng chờ để các client không thử lại cùng lúc | Chờ ngẫu nhiên trong 0–400 ms |
| **Retry storm** | Thử lại đồng loạt làm tải tăng vọt, dìm phụ thuộc đang yếu | Tải gấp 18 lần ở mục 1.1 |
| **Retry amplification** | Thử lại ở nhiều tầng nhân với nhau | 3 tầng × 3 lần = 27 lần |
| **Circuit breaker** | Ngừng gọi phụ thuộc lỗi một thời gian, rồi thử lại có kiểm soát | Trạng thái CLOSED, OPEN, HALF_OPEN |
| **Failure rate threshold** | Tỉ lệ lỗi để cầu dao mở | 50% |
| **Bulkhead** | Giới hạn số lời gọi đồng thời tới một phụ thuộc | Tối đa 20 lời gọi tới service đánh giá |
| **Fallback** | Kết quả thay thế khi lời gọi thất bại | Danh sách đánh giá rỗng |
| **Graceful degradation** | Hệ thống giảm chức năng thay vì ngừng hẳn | Trang sản phẩm không có gợi ý |

**Mô hình tư duy:** mỗi phụ thuộc là một **nguồn rủi ro có ngân sách**: ngân sách thời gian (timeout), ngân sách số lần thử (retry), ngân sách tài nguyên (bulkhead), và một quyết định trước cho trường hợp vượt ngân sách (circuit breaker mở, fallback). Thiết kế resilience là đặt các ngân sách đó **trước** khi sự cố xảy ra.

## 3. Cơ chế hoạt động

Mục này phân loại cách phụ thuộc hỏng, rồi đi qua từng công cụ: retry, circuit breaker, bulkhead và fallback, và thứ tự kết hợp chúng.

### 3.1 Phụ thuộc hỏng theo những kiểu nào

Mỗi công cụ hợp với một kiểu hỏng:

| Kiểu hỏng | Biểu hiện | Công cụ chính |
|---|---|---|
| **Thoáng qua** | Một vài lời gọi lỗi rời rạc, lần sau thành công | Retry có backoff |
| **Chết hẳn** | Mọi lời gọi lỗi hoặc timeout trong vài phút | Circuit breaker + fallback |
| **Chậm** | Lời gọi không lỗi nhưng mất nhiều giây | Timeout + bulkhead + circuit breaker theo tỉ lệ chậm |
| **Quá tải** | Lỗi tăng dần theo tải, trả 429/503 | **Không** retry ồ ạt; backoff, circuit breaker, giảm tải |
| **Lỗi do dữ liệu** | 400, 422: request sai | Không retry, không mở cầu dao; sửa request |

Kiểu **chậm** nguy hiểm nhất vì không có lỗi nào để phát hiện: thread vẫn bận "làm việc", chỉ là bận chờ. Đó là sự cố thứ ba ở mục 1.1, và là lý do circuit breaker hiện đại đếm cả **lời gọi chậm**, không chỉ lời gọi lỗi.

### 3.2 Retry: khi nào, bao nhiêu lần, chờ bao lâu

Một chính sách retry đúng trả lời bốn câu:

1. **Lỗi nào được thử lại?** Chỉ lỗi thoáng qua: lỗi kết nối, timeout, 502/503/504, 429 (kèm tôn trọng header `Retry-After`). **Không** thử lại 400, 401, 403, 404, 409, 422: gửi lại cùng request cũng nhận cùng lỗi.
2. **Thao tác có an toàn để làm lại không?** `GET`, `PUT`, thao tác có khoá idempotency: có. `POST` tạo đơn không có khoá: không (bài [Idempotency](system-design-idempotency)).
3. **Bao nhiêu lần?** Thường 2–3 lần thử tổng cộng. Nhiều hơn hiếm khi cứu thêm được gì mà chỉ kéo dài thời gian khách chờ và nhân tải.
4. **Chờ bao lâu giữa các lần?** Exponential backoff có jitter.

**Vì sao cần jitter.** Không có jitter, 10.000 client cùng gặp lỗi lúc 20:00:00 sẽ cùng thử lại lúc 20:00:00,1, rồi cùng lúc 20:00:00,3: các đợt tải dồn thành từng nhịp đúng lúc service đang yếu nhất. Sơ đồ dưới đây so sánh:

```flow
title: Retry đồng loạt dìm service đang hồi phục, so với backoff có jitter
actors: 10.000 client, Gateway, ReviewService
ReviewService -> ReviewService: một node khởi động lại, 30% request lỗi trong 20 giây | Lỗi thoáng qua, đáng lẽ tự hết.
10.000 client -> Gateway: request lỗi, thử lại ngay | App thử 2 lần, mỗi lần ngay lập tức.
Gateway -> ReviewService: mỗi request thử thêm 3 lần | Thử lại ở nhiều tầng nhân với nhau.
note ReviewService: tải gấp nhiều lần bình thường, lỗi tăng lên 90% | Lỗi sinh thêm retry, retry sinh thêm lỗi: vòng xoáy.
ReviewService -x Gateway: sập hẳn | Sự cố 20 giây thành sự cố 20 phút.
note: Với backoff có jitter và chỉ thử lại ở một tầng
10.000 client -> Gateway: thử lại sau 0–200 ms ngẫu nhiên, rồi 0–400 ms | Các lần thử trải đều theo thời gian thay vì dồn thành nhịp.
Gateway -> ReviewService: tải chỉ tăng khoảng 30% so với bình thường | Đủ thấp để service tự hồi phục.
ReviewService --> Gateway: phần lớn lần thử lại thành công
```

Công thức thường dùng là **full jitter**: lần thử thứ `n` chờ một khoảng ngẫu nhiên đều trong `[0, min(cap, base × 2^n)]`. Với `base = 100 ms`, `cap = 2 s`: lần 1 chờ 0–200 ms, lần 2 chờ 0–400 ms, lần 3 chờ 0–800 ms.

**Thử lại ở đúng một tầng.** Mỗi tầng thử 3 lần, ba tầng chồng nhau là 27 lời gọi cho một ý định của khách. Quy tắc: chỉ tầng **gần phụ thuộc nhất** (client gọi trực tiếp) thử lại; các tầng phía trên không thử lại, hoặc chỉ thử khi biết chắc tầng dưới không thử.

**Ngân sách retry.** Một cách chặn retry storm có hệ thống: số lần thử lại không vượt một tỉ lệ của số lời gọi gốc (ví dụ 10%). Khi lỗi lan rộng, ngân sách cạn và client ngừng thử lại, tự động giảm tải. Envoy và gRPC có cơ chế này; với Resilience4j, circuit breaker đóng vai trò tương tự (mục 3.3).

Hệ quả thực tế: retry là công cụ cho lỗi **hiếm và rời rạc**. Khi lỗi trở thành **phổ biến**, retry phải tự tắt, và đó là việc của circuit breaker.

### 3.3 Circuit breaker: ba trạng thái

Circuit breaker là một máy trạng thái đứng trước lời gọi tới phụ thuộc:

```flow
title: Circuit breaker mở khi phụ thuộc lỗi, thử lại ở half-open rồi đóng lại
actors: ProductService, Circuit breaker, RecommendationService
ProductService -> Circuit breaker: gọi gợi ý (CLOSED) | Bình thường: mọi lời gọi đi qua, cầu dao ghi lại kết quả.
Circuit breaker -> RecommendationService: request
RecommendationService -x Circuit breaker: lỗi (58 trên 100 lời gọi gần nhất) | Vượt ngưỡng tỉ lệ lỗi 50%.
Circuit breaker -> Circuit breaker: chuyển sang OPEN trong 30 giây
ProductService -> Circuit breaker: gọi gợi ý (OPEN)
Circuit breaker --> ProductService: từ chối ngay, CallNotPermittedException | Không chờ timeout; product service dùng fallback trong vài micro giây.
Circuit breaker -> Circuit breaker: hết 30 giây, chuyển sang HALF_OPEN
Circuit breaker -> RecommendationService: cho qua 5 lời gọi thử | Chỉ một số ít, để không dội tải vào service đang hồi phục.
RecommendationService --> Circuit breaker: 5/5 thành công
Circuit breaker -> Circuit breaker: chuyển về CLOSED | Nếu các lời gọi thử vẫn lỗi: quay lại OPEN thêm 30 giây.
```

Chi tiết cách Resilience4j (thư viện phổ biến cho Spring Boot) quyết định:

1. **Cửa sổ trượt**: cầu dao ghi kết quả của N lời gọi gần nhất (*count-based*, mặc định 100) hoặc các lời gọi trong N giây gần nhất (*time-based*).
2. **Số lời gọi tối thiểu** (`minimumNumberOfCalls`, mặc định 100): chưa đủ số lời gọi thì không tính tỉ lệ, tránh mở cầu dao vì 2 lỗi trên 3 lời gọi lúc mới khởi động.
3. **Ngưỡng tỉ lệ lỗi** (`failureRateThreshold`, mặc định 50%) và **ngưỡng tỉ lệ chậm** (`slowCallRateThreshold`, mặc định 100%, với `slowCallDurationThreshold` mặc định 60 giây): vượt một trong hai thì mở. Ngưỡng chậm mặc định gần như không bao giờ chạm; muốn bắt kiểu hỏng "chậm" (mục 3.1) phải hạ nó xuống (ví dụ 50% lời gọi chậm hơn 1 giây).
4. **Thời gian mở** (`waitDurationInOpenState`, mặc định 60 giây): trong lúc mở, mọi lời gọi bị từ chối ngay.
5. **Half-open** (`permittedNumberOfCallsInHalfOpenState`, mặc định 10): cho qua một số lời gọi thử; tỉ lệ lỗi của chúng quyết định đóng lại hay mở tiếp.
6. **Exception nào được tính là lỗi**: mặc định mọi exception; nên loại các lỗi do dữ liệu (`ignoreExceptions`), vì khách gửi request sai không có nghĩa phụ thuộc đang hỏng.

Mỗi instance của product service có **cầu dao riêng** trong bộ nhớ của nó; 20 instance mở cầu dao vào những thời điểm hơi khác nhau, và điều đó chấp nhận được. Cầu dao không cần đồng bộ giữa các instance.

Hệ quả thực tế: circuit breaker biến "phụ thuộc chết" từ **chậm** (chờ timeout ở mọi lời gọi) thành **nhanh** (từ chối ngay), giải phóng thread và cho phụ thuộc thời gian hồi phục. Nó vô dụng nếu không có fallback hoặc cách xử lý lỗi nhanh phía sau: từ chối ngay rồi trả 500 cho khách vẫn là lỗi, chỉ là lỗi nhanh hơn.

### 3.4 Bulkhead và fallback

**Bulkhead** giới hạn số lời gọi **đồng thời** tới một phụ thuộc. Cơ chế (bài [Concurrency toolkit](java-concurrency-toolkit), mục bulkhead):

1. Mỗi phụ thuộc có một số "chỗ" (Resilience4j: `maxConcurrentCalls`, mặc định 25).
2. Lời gọi lấy một chỗ trước khi đi; hết chỗ thì chờ tối đa `maxWaitDuration` (mặc định 0, tức từ chối ngay).
3. Xong lời gọi thì trả chỗ.

Với 200 thread và bulkhead 20 chỗ cho service đánh giá, service đánh giá chậm tới đâu cũng chỉ giữ tối đa 20 thread; 180 thread còn lại phục vụ phần còn lại của trang. Resilience4j có hai loại: **semaphore** (giới hạn trên thread đang gọi, nhẹ, hợp với mọi kiểu code kể cả virtual thread) và **thread pool** (chạy lời gọi trên pool riêng, cô lập mạnh hơn nhưng tốn thread và đổi kiểu trả về thành `CompletableFuture`).

**Fallback** là quyết định nghiệp vụ, không phải kỹ thuật. Với mỗi phụ thuộc, hỏi "không có dữ liệu này thì khách còn làm được việc chính không":

| Phụ thuộc | Fallback hợp lý | Vì sao |
|---|---|---|
| Đánh giá sản phẩm | Ẩn phần đánh giá, hoặc bản cache cũ | Không cần để mua hàng |
| Gợi ý sản phẩm | Danh sách bán chạy dựng sẵn | Giá trị phụ, có dữ liệu thay thế tốt |
| Phí vận chuyển | Phí mặc định theo vùng, ghi rõ "ước tính" | Chấp nhận được nếu đối soát sau |
| **Giá sản phẩm** | **Không có**: báo lỗi | Giá sai còn tệ hơn không bán được |
| **Kiểm tra gian lận** | **Không**: từ chối hoặc chuyển duyệt tay | Fallback "cho qua" là lỗ hổng |

Hệ quả thực tế: fallback phải được **ghi lại** (log, metric "đang dùng fallback") và **hiển thị trung thực** khi ảnh hưởng tới khách ("phí vận chuyển ước tính"). Fallback âm thầm che sự cố tới mức không ai biết hệ thống đang chạy ở chế độ suy giảm suốt ba ngày.

### 3.5 Kết hợp các công cụ theo thứ tự nào

Các công cụ bọc lẫn nhau như decorator (bài [Decorator](decorator-pattern)), và thứ tự quyết định hành vi. Resilience4j trong Spring Boot mặc định áp dụng theo thứ tự (ngoài cùng tới trong cùng):

```text
Retry ( CircuitBreaker ( RateLimiter ( TimeLimiter ( Bulkhead ( lời gọi thật ) ) ) ) )
```

Hệ quả của thứ tự này:

1. **Retry ngoài cùng**: mỗi lần thử lại đi qua circuit breaker; khi cầu dao đã mở, lần thử lại bị từ chối ngay (nên cấu hình retry **không** thử lại `CallNotPermittedException`, nếu không retry chỉ lặp lại lời từ chối).
2. **Circuit breaker thấy từng lần thử** riêng lẻ, nên tỉ lệ lỗi phản ánh đúng tình trạng phụ thuộc.
3. **Bulkhead trong cùng**: lời gọi bị circuit breaker từ chối không chiếm chỗ của bulkhead.
4. **Timeout** đặt ở client HTTP (bài [Giao tiếp giữa các service](system-design-communication)) hoặc bằng TimeLimiter cho code bất đồng bộ; tổng `số lần thử × timeout + các khoảng chờ` phải nằm trong ngân sách thời gian của request.

Fallback nằm **ngoài cùng**, sau khi mọi lần thử đều thất bại hoặc cầu dao từ chối.

## 4. Sử dụng trong thực tế

Phần này cấu hình resilience cho trang sản phẩm của ShopNow bằng Resilience4j: client cho từng phụ thuộc, retry có jitter, fallback theo nghiệp vụ, và test kiểm chứng.

### 4.1 Cài đặt và cấu hình Resilience4j

```xml
<dependency>
    <groupId>io.github.resilience4j</groupId>
    <artifactId>resilience4j-spring-boot3</artifactId>
</dependency>
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-aop</artifactId>      <!-- annotation hoạt động qua proxy -->
</dependency>
```

```yaml
resilience4j:
  circuitbreaker:
    instances:
      reviews:
        sliding-window-type: COUNT_BASED
        sliding-window-size: 50
        minimum-number-of-calls: 20             # đủ số liệu trước khi quyết định
        failure-rate-threshold: 50
        slow-call-duration-threshold: 800ms     # chậm hơn 0,8 s tính là chậm
        slow-call-rate-threshold: 50            # một nửa lời gọi chậm: mở cầu dao
        wait-duration-in-open-state: 30s
        permitted-number-of-calls-in-half-open-state: 5
        ignore-exceptions:
          - vn.shopnow.review.InvalidReviewRequestException
  bulkhead:
    instances:
      reviews:
        max-concurrent-calls: 20                # tối đa 20 thread chờ service đánh giá
        max-wait-duration: 0                    # hết chỗ: từ chối ngay, dùng fallback
  retry:
    instances:
      reviews:
        max-attempts: 2                         # 1 lần gốc + 1 lần thử lại
        retry-exceptions:
          - org.springframework.web.client.ResourceAccessException
        ignore-exceptions:
          - io.github.resilience4j.circuitbreaker.CallNotPermittedException
          - io.github.resilience4j.bulkhead.BulkheadFullException
```

```java
@Service
public class ReviewClient {
    private final RestClient http;                // read timeout 1 s, connect timeout 300 ms

    @Retry(name = "reviews")
    @CircuitBreaker(name = "reviews", fallbackMethod = "noReviews")
    @Bulkhead(name = "reviews")
    public ReviewSummary summary(long productId) {
        return http.get().uri("/products/{id}/reviews/summary", productId).retrieve().body(ReviewSummary.class);
    }

    private ReviewSummary noReviews(long productId, Throwable cause) {
        log.debug("Không lấy được đánh giá cho {}: {}", productId, cause.toString());
        return ReviewSummary.unavailable();       // trang sản phẩm ẩn phần đánh giá
    }
}
```

Các điểm quyết định:

1. **Ngưỡng chậm 800 ms**: trang sản phẩm có ngân sách 300 ms ở p99 cho phần nội dung chính; đánh giá chậm hơn 800 ms không còn giá trị với khách.
2. **Ngân sách thời gian**: 2 lần thử × 1 giây timeout cộng khoảng chờ vẫn có thể vượt ngân sách trang; vì vậy phần đánh giá được tải **song song** với phần chính hoặc tải sau bằng request riêng từ trình duyệt.
3. **Không thử lại khi cầu dao mở hoặc bulkhead đầy** (mục 3.5): hai exception đó nghĩa là "đừng gọi lúc này".
4. **Fallback có cùng tham số cộng `Throwable`**: Resilience4j tìm method theo tên và chữ ký. Fallback chạy cho **mọi** lỗi, kể cả lỗi lập trình, nên log ở mức phù hợp để không che lỗi thật.
5. **Annotation chỉ có tác dụng khi gọi qua proxy** (bài [AOP và proxy](spring-aop-proxy)).

### 4.2 Retry với exponential backoff và jitter

Cấu hình YAML ở trên thử lại ngay. Đặt khoảng chờ có jitter bằng cách tuỳ biến cấu hình trong Java:

```java
@Configuration
class RetryIntervalConfig {
    @Bean
    RetryConfigCustomizer reviewsBackoff() {
        return RetryConfigCustomizer.of("reviews", builder -> builder.intervalFunction(
                IntervalFunction.ofExponentialRandomBackoff(
                        Duration.ofMillis(100),      // khoảng chờ khởi đầu
                        2.0,                         // nhân đôi mỗi lần
                        0.5)));                      // dao động ngẫu nhiên ±50%
    }
}
```

Với payment service, nơi thao tác có tác dụng phụ, retry chỉ được bật **kèm** khoá idempotency gửi trong header (bài [Idempotency](system-design-idempotency)), và chỉ thử lại lỗi kết nối, không thử lại timeout đọc nếu cổng thanh toán không hỗ trợ khoá (timeout đọc nghĩa là request có thể đã được xử lý).

Ở tầng gateway (Nginx, Spring Cloud Gateway) phía trước product service: **tắt** thử lại cho các route đã có retry bên trong, theo quy tắc "thử lại ở đúng một tầng" (mục 3.2). Với app mobile, thử lại chỉ cho lỗi mạng của chính thiết bị, có backoff, và không thử lại khi server đã trả lời (kể cả 503).

### 4.3 Fallback cho từng phần của trang sản phẩm

Áp dụng bảng ở mục 3.4 cho bốn phụ thuộc:

```java
public ProductPage load(long productId) {
    ProductCore core = productCore.get(productId);                       // giá, tên, tồn kho: không fallback
    CompletableFuture<ReviewSummary> reviews =
            CompletableFuture.supplyAsync(() -> reviewClient.summary(productId), ioExecutor);
    CompletableFuture<List<ProductCard>> recs =
            CompletableFuture.supplyAsync(() -> recommendationClient.forProduct(productId), ioExecutor);

    return new ProductPage(core,
            reviews.completeOnTimeout(ReviewSummary.unavailable(), 300, TimeUnit.MILLISECONDS).join(),
            recs.completeOnTimeout(bestsellers.cached(), 300, TimeUnit.MILLISECONDS).join());
}
```

Các điểm quyết định:

1. **Phần chính không có fallback**: giá và tồn kho lỗi thì trang báo lỗi rõ ràng; hiển thị giá cũ có thể bán sai giá.
2. **Phần phụ chạy song song** với giới hạn 300 ms, dùng fallback khi chậm (`completeOnTimeout`) hoặc khi client của nó trả fallback (mục 4.1).
3. **Fallback của gợi ý là dữ liệu thật** (danh sách bán chạy được tính trước mỗi giờ), không phải danh sách rỗng: khách vẫn thấy gợi ý hợp lý.
4. **Metric cho mỗi fallback**: đếm số lần trang được trả với phần nào bị thay thế; dashboard cho thấy tỉ lệ trang suy giảm theo thời gian.

### 4.4 Quan sát và kiểm chứng

Resilience4j xuất trạng thái qua Actuator và Micrometer:

```yaml
management:
  endpoints:
    web:
      exposure:
        include: health,prometheus,circuitbreakers
  health:
    circuitbreakers:
      enabled: false        # không để cầu dao của phụ thuộc phụ làm readiness thất bại
```

Các metric cần dashboard và cảnh báo: `resilience4j_circuitbreaker_state` (cầu dao nào đang mở), `resilience4j_circuitbreaker_failure_rate`, `resilience4j_bulkhead_available_concurrent_calls` (bulkhead sắp đầy), `resilience4j_retry_calls_total` theo `kind` (thành công không cần thử lại, thành công sau thử lại, thất bại). Tỉ lệ "thành công sau thử lại" tăng là dấu hiệu sớm phụ thuộc bắt đầu chập chờn.

Kiểm chứng cầu dao mở và fallback bằng test với WireMock làm service đánh giá lỗi:

```java
@SpringBootTest
@WireMockTest(httpPort = 8098)
@TestPropertySource(properties = "shopnow.reviews.base-url=http://localhost:8098")
class ReviewClientResilienceTest {
    @Autowired ReviewClient reviews;
    @Autowired CircuitBreakerRegistry breakers;

    @Test
    void opensAfterFailuresAndServesFallbackFast() {
        stubFor(get(urlPathMatching("/products/.*/reviews/summary")).willReturn(serverError()));

        for (int i = 0; i < 25; i++) {
            assertThat(reviews.summary(101)).isEqualTo(ReviewSummary.unavailable());   // fallback mỗi lần
        }
        assertThat(breakers.circuitBreaker("reviews").getState()).isEqualTo(CircuitBreaker.State.OPEN);

        long start = System.nanoTime();
        reviews.summary(101);                                                           // cầu dao mở: từ chối ngay
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(50);
        verify(lessThan(60), getRequestedFor(urlPathMatching("/products/.*")));         // không dội thêm tải
    }
}
```

Trên staging, diễn tập bằng cách làm service gợi ý chết hẳn 5 phút trong lúc load test: trang sản phẩm phải giữ p99 trong mục tiêu, tỉ lệ lỗi gần 0, và metric cho thấy cầu dao mở rồi đóng lại sau khi service hồi phục.

### 4.5 Tự bảo vệ khi chính mình quá tải: từ chối sớm

Ba công cụ trên bảo vệ product service khỏi phụ thuộc. Chiều ngược lại cũng cần: khi chính product service nhận nhiều request hơn sức xử lý, xếp hàng thêm chỉ làm mọi request cùng chậm và cùng timeout ở phía client, rồi client thử lại, làm tải tăng thêm. Cách xử lý là **từ chối sớm** (*load shedding*): vượt một mức đồng thời thì trả 503 ngay, kèm `Retry-After`, để những request được nhận vẫn xong trong mục tiêu.

```java
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class InFlightLimitFilter extends OncePerRequestFilter {
    private final Semaphore inFlight = new Semaphore(400);          // đo từ load test: vượt mức này p99 vỡ mục tiêu
    private final Counter shed;

    InFlightLimitFilter(MeterRegistry registry) {
        this.shed = registry.counter("http.requests.shed");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (req.getRequestURI().startsWith("/actuator")) {          // không chặn health check
            chain.doFilter(req, res);
            return;
        }
        if (!inFlight.tryAcquire()) {
            shed.increment();
            res.setStatus(503);
            res.setHeader("Retry-After", "1");                      // client có backoff sẽ chờ ít nhất 1 giây
            return;
        }
        try {
            chain.doFilter(req, res);
        } finally {
            inFlight.release();
        }
    }
}
```

Các điểm quyết định:

1. **Giới hạn theo số request đang xử lý**, không theo số request mỗi giây: cùng 1.000 RPS, khi phụ thuộc chậm đi thì số request đồng thời tăng, và đó mới là đại lượng làm cạn thread và connection.
2. **Con số 400 lấy từ load test**: tăng tải tới khi p99 vượt mục tiêu, ghi lại số request đồng thời lúc đó, đặt giới hạn thấp hơn một chút.
3. **Từ chối rẻ hơn xử lý**: 503 trả trong micro giây, không chạm database; một phần khách nhận lỗi thay vì mọi khách cùng chờ rồi cùng lỗi.
4. **Ưu tiên request quan trọng**: phiên bản nâng cao dành riêng một phần chỗ cho luồng đặt hàng, để trang danh sách sản phẩm bị từ chối trước.
5. Thư viện có sẵn giới hạn thích nghi (tự điều chỉnh mức đồng thời theo độ trễ đo được, như concurrency-limits của Netflix) là bước tiếp theo khi giới hạn cố định khó chọn.

Kiểm chứng bằng load test vượt sức chịu (ví dụ gấp 2 lần đỉnh dự kiến): với bộ lọc, p99 của các request được nhận vẫn nằm trong mục tiêu, phần dư nhận 503 nhanh và metric `http.requests.shed` tăng; không có bộ lọc, p99 của mọi request tăng vọt và tỉ lệ lỗi do timeout cao hơn tổng số request bị từ chối khi có bộ lọc.

## 5. Bẫy thường gặp và sự cố

### 5.1 Thử lại ở mọi tầng

- **Triệu chứng:** phụ thuộc chập chờn vài giây trở thành sập hoàn toàn; log cho thấy cùng một request được gửi hàng chục lần.
- **Nguyên nhân:** client, gateway, service mesh và app đều thử lại; số lần nhân với nhau.
- **Cách phát hiện:** so số request phụ thuộc nhận được với số request gốc trong lúc sự cố.
- **Cách sửa:** thử lại ở đúng một tầng, có backoff và jitter, có ngân sách.

### 5.2 Thử lại lỗi do dữ liệu hoặc thao tác không idempotent

- **Triệu chứng:** đơn tạo hai lần; log có cùng lỗi 422 lặp ba lần.
- **Nguyên nhân:** retry cho mọi exception.
- **Cách sửa:** danh sách exception được thử lại tường minh (`retry-exceptions`), khoá idempotency cho thao tác có tác dụng phụ.

### 5.3 Fallback sai về nghiệp vụ

- **Triệu chứng:** dịch vụ kiểm tra gian lận lỗi 2 giờ, mọi đơn được "cho qua"; hoặc giá cũ trong cache được hiển thị sau khi đổi giá.
- **Nguyên nhân:** fallback được chọn vì tiện, không theo câu hỏi "không có dữ liệu này thì làm gì là an toàn".
- **Cách sửa:** quyết định fallback cùng người làm nghiệp vụ; dữ liệu bắt buộc thì không có fallback.

### 5.4 Cầu dao không bao giờ mở với lỗi chậm

- **Triệu chứng:** phụ thuộc chậm 5 giây, thread kẹt, cầu dao vẫn đóng.
- **Nguyên nhân:** ngưỡng lời gọi chậm mặc định (60 giây, 100%) gần như không chạm.
- **Cách sửa:** đặt `slow-call-duration-threshold` và `slow-call-rate-threshold` theo ngân sách thật (mục 4.1), kèm bulkhead.

:::pitfall Cầu dao của phụ thuộc phụ trong health check
Bật health indicator cho mọi circuit breaker làm readiness thất bại khi cầu dao của service gợi ý mở; Kubernetes rút **mọi** pod khỏi traffic, và trang sản phẩm ngừng hẳn chỉ vì phần gợi ý. Chỉ đưa vào readiness những gì mà thiếu nó thì instance thật sự không phục vụ được.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Tình huống | Công cụ | Cấu hình gợi ý |
|---|---|---|
| Lỗi mạng rời rạc với thao tác idempotent | Retry | 2–3 lần, backoff 100 ms nhân 2, jitter |
| Phụ thuộc phụ có thể chết | Circuit breaker + fallback | Ngưỡng lỗi 50%, mở 30 giây |
| Phụ thuộc có thể chậm | Timeout + bulkhead + ngưỡng chậm | Bulkhead theo số thread chấp nhận mất |
| Phụ thuộc bắt buộc (giá, thanh toán) | Timeout + retry có idempotency, **không** fallback | Lỗi rõ ràng cho khách |
| Phụ thuộc trả 429 | Backoff tôn trọng `Retry-After`, giảm tốc | Không thử lại dồn dập |

Mỗi công cụ thêm một tầng cấu hình phải hiểu và theo dõi. Một service gọi hai phụ thuộc nội bộ ổn định với timeout hợp lý có thể chưa cần circuit breaker; nhưng mọi lời gọi ra hệ thống bên ngoài (cổng thanh toán, hãng vận chuyển) đều nên có timeout, retry có giới hạn và cầu dao.

## 7. Góc phỏng vấn

:::interview "Retry với exponential backoff và jitter: vì sao retry có thể làm sập hệ thống?"
Thử lại nhân tải đúng lúc phụ thuộc yếu; nhiều client thử lại cùng nhịp tạo các đỉnh dồn dập; thử lại ở nhiều tầng nhân với nhau (3 × 3 × 3 = 27). Cách làm đúng: chỉ thử lỗi thoáng qua và thao tác idempotent, 2–3 lần, backoff nhân đôi kèm jitter (full jitter), một tầng duy nhất, có ngân sách retry, và để circuit breaker tắt retry khi lỗi lan rộng. Điểm cộng: tôn trọng `Retry-After` của 429.
:::

:::interview "Circuit breaker hoạt động thế nào? Bulkhead và fallback là gì?"
Ba trạng thái: CLOSED đếm lỗi trong cửa sổ trượt, vượt ngưỡng (và đủ số lời gọi tối thiểu) thì OPEN, từ chối ngay trong một khoảng; hết khoảng thì HALF_OPEN cho vài lời gọi thử để quyết định đóng hay mở lại. Đếm cả lời gọi chậm. Bulkhead giới hạn lời gọi đồng thời để phụ thuộc chậm không chiếm hết thread. Fallback là quyết định nghiệp vụ: dữ liệu phụ thì thay thế, dữ liệu bắt buộc (giá, gian lận) thì báo lỗi. Điểm cộng: thứ tự kết hợp Retry ngoài CircuitBreaker, không thử lại khi cầu dao mở.
:::

## Key takeaways

- Phụ thuộc hỏng theo nhiều kiểu (thoáng qua, chết, chậm, quá tải); kiểu chậm nguy hiểm nhất vì không có lỗi để phát hiện.
- Retry chỉ cho lỗi thoáng qua và thao tác idempotent, 2–3 lần, exponential backoff kèm jitter, ở đúng một tầng.
- Circuit breaker mở khi tỉ lệ lỗi hoặc tỉ lệ chậm vượt ngưỡng, từ chối ngay, rồi thử lại ít lời gọi ở half-open trước khi đóng.
- Bulkhead giới hạn số lời gọi đồng thời tới mỗi phụ thuộc để một phụ thuộc chậm không chiếm hết thread.
- Fallback là quyết định nghiệp vụ: thay thế cho dữ liệu phụ, báo lỗi rõ ràng cho dữ liệu bắt buộc, và luôn được đo đếm.
