---
id: art-system-design-circuit-breaker
slug: system-design-circuit-breaker
title: "Circuit breaker chuyên sâu: cửa sổ đo, ngưỡng, half-open, phạm vi và vận hành"
summary: "Circuit breaker mở bằng dữ liệu gì: cửa sổ theo số lần và theo thời gian, ngưỡng lỗi và gọi chậm, half-open thăm dò, phạm vi breaker, kết hợp retry và fallback, vận hành production."
topic: system-design
subtopic: "Nâng cao"
level: advanced
readTimeMin: 37
tags: [circuit-breaker, resilience4j, fail-fast, half-open, fallback, outlier-detection]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-59, q-system-design-60]
relatedArticles: [system-design-resilience, system-design-retry-pattern, system-design-bulkhead]
---

Timeout giới hạn thời gian chờ một lần gọi; retry cho lời gọi thêm cơ hội. Nhưng khi một phụ thuộc đã hỏng thật, cả hai đều tiếp tục gửi request vào chỗ hỏng: mỗi request chờ đủ timeout rồi mới lỗi, thread bị giữ, phụ thuộc không có thời gian hồi phục. Circuit breaker là công cụ nhận ra "phụ thuộc này đang hỏng" từ dữ liệu, ngừng gọi nó trong một thời gian, rồi thận trọng thử lại. Bài [Resilience](system-design-resilience) đã giới thiệu ba trạng thái; bài này đi sâu vào cách breaker đo, quyết định, thăm dò, đặt ở phạm vi nào, và những cấu hình làm breaker mở sai hoặc không bao giờ mở.

## 1. Tổng quan: circuit breaker là gì và tại sao cần làm kỹ

Mục này trả lời: breaker giải quyết vấn đề gì mà timeout và retry không giải quyết được, nó quyết định dựa trên gì, và khi nào breaker không phải công cụ đúng.

### 1.1 Vấn đề cần giải quyết

Trang chi tiết sản phẩm của **ShopNow** gọi service đánh giá để hiển thị 3 đánh giá nổi bật. Service đánh giá được viết lại, và bản mới có một truy vấn thiếu index. Trong đợt sale:

- **Service đánh giá không lỗi, chỉ chậm**: mỗi request mất 4–6 giây thay vì 40 ms. Timeout của product service là 2 giây, nên mọi lời gọi lỗi sau đúng 2 giây.
- **Product service có 200 thread**. Với 300 request mỗi giây, mỗi request giữ thread 2 giây vì chờ đánh giá, product service cần 600 thread: nó cạn thread trong chưa tới một giây, và cả trang sản phẩm (kể cả phần giá, tồn kho không liên quan) trả lỗi.
- **Đội đã cấu hình circuit breaker từ trước**, nhưng nó không mở: cấu hình chỉ tính exception, còn các lời gọi chậm mà vẫn kịp trả về trong 2 giây (một phần nhỏ) được tính là thành công, và cửa sổ đo 100 lời gọi với ngưỡng tối thiểu 100 lời gọi làm breaker phản ứng chậm.
- **Ở một service khác**, breaker lại mở quá dễ: service tra cứu mã giảm giá trả 404 cho mã không tồn tại, mỗi 404 bị tính là lỗi; một đợt người dùng thử mã ngẫu nhiên làm breaker mở, và cả người dùng có mã thật cũng không áp dụng được.

Breaker có mặt, nhưng **đo sai thứ** và **cấu hình không khớp lưu lượng**.

### 1.2 Circuit breaker là gì

**Circuit breaker** (cầu dao) là một lớp bọc quanh lời gọi tới một phụ thuộc. Nó **đếm kết quả** của các lời gọi gần đây và chuyển giữa các trạng thái:

- **CLOSED** (đóng, bình thường): lời gọi đi qua, kết quả được ghi vào cửa sổ đo.
- **OPEN** (mở): lời gọi **không** được gửi đi; breaker trả lỗi ngay (fail fast) hoặc giao cho fallback. Sau một thời gian chờ, chuyển sang thăm dò.
- **HALF_OPEN** (nửa mở): cho một số lượng nhỏ lời gọi đi qua để thăm dò. Đủ tốt thì về CLOSED; chưa tốt thì về OPEN.

Tên gọi lấy từ cầu dao điện: khi dòng điện quá tải, cầu dao ngắt để bảo vệ toàn bộ hệ thống điện, thay vì để dây dẫn cháy. Ý tưởng được Michael Nygard phổ biến trong cuốn "Release It!" (2007), và Netflix Hystrix (nay ở chế độ bảo trì từ năm 2018) đưa nó vào hệ sinh thái Java; Resilience4j là thư viện thay thế phổ biến hiện nay.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một quản lý cửa hàng gọi nhà cung cấp để đặt hàng. Gọi 10 lần thì 6 lần không ai bắt máy, hoặc bắt máy rồi để chờ 5 phút. Người quản lý giỏi sẽ **ngừng gọi** trong một giờ (OPEN), tạm bán hàng còn trong kho (fallback), rồi sau một giờ **thử gọi một vài cuộc** (HALF_OPEN). Ổn thì quay lại đặt hàng bình thường; vẫn tệ thì chờ thêm.

Phép so sánh đúng ở cả ba trạng thái và lý do dừng gọi: bảo vệ thời gian của chính mình và cho nhà cung cấp thời gian xử lý sự cố. Nó thiếu một chi tiết: người quản lý tự nhận ra "không ai bắt máy" hay "chờ quá lâu"; breaker chỉ biết những gì nó được cấu hình để đếm. Nếu nó chỉ đếm "không ai bắt máy" mà bỏ qua "chờ 5 phút", nó sẽ không bao giờ ngừng gọi một nhà cung cấp chậm.

**Vị trí trong hệ thống.**

```text
 ProductService
 ┌──────────────────────────────────────────────────────────────────────┐
 │  request → [Retry] → [CircuitBreaker "reviews"] → [Timeout] → HTTP ──┼──▶ ReviewService
 │                            │ OPEN                                     │
 │                            └──▶ fallback: không hiện đánh giá         │
 │           [CircuitBreaker "pricing"] → [Timeout] → HTTP ──────────────┼──▶ PricingService
 └──────────────────────────────────────────────────────────────────────┘
   mỗi phụ thuộc một breaker riêng; breaker của reviews mở không ảnh hưởng pricing
```

### 1.3 Dùng để làm gì

- **Fail fast** khi phụ thuộc hỏng: không giữ thread chờ đủ timeout cho từng request.
- **Ngăn lỗi dây chuyền** (cascading failure): phụ thuộc phụ (đánh giá, gợi ý) hỏng không kéo theo luồng chính.
- **Cho phụ thuộc thời gian hồi phục**: ngừng gửi tải vào một dịch vụ đang quá tải.
- **Kích hoạt fallback có chủ đích**: dữ liệu cache, giá trị mặc định, ẩn một phần giao diện.
- **Tín hiệu vận hành**: breaker chuyển sang OPEN là một sự kiện rõ ràng để cảnh báo.

### 1.4 Vì sao chọn circuit breaker (và khi nào không)

| Cơ chế | Giải quyết | Không giải quyết |
|---|---|---|
| Timeout | Một lời gọi không chờ mãi | Mỗi request vẫn chờ đủ timeout khi phụ thuộc hỏng |
| Retry | Lỗi thoáng qua | Phụ thuộc hỏng lâu: retry làm tệ hơn |
| Bulkhead | Một phụ thuộc không chiếm hết thread | Vẫn gửi request vào chỗ hỏng |
| **Circuit breaker** | Ngừng gọi phụ thuộc đã hỏng, fail fast, tự thăm dò | Không tự sửa phụ thuộc; cần fallback để có ý nghĩa với người dùng |

Bốn công cụ bổ sung cho nhau; breaker không thay thế timeout (breaker cần timeout để biến "chậm vô hạn" thành kết quả có thể đếm).

**Khi nào breaker không phải công cụ đúng:**

- **Lưu lượng rất thấp**: vài request mỗi phút không đủ dữ liệu cho cửa sổ đo; breaker hoặc không bao giờ mở, hoặc mở vì 2 lỗi ngẫu nhiên. Timeout và retry có giới hạn là đủ.
- **Luồng không có fallback và không có việc khác để làm**: breaker trả lỗi nhanh hơn, nhưng nếu người dùng chỉ chờ đúng phụ thuộc đó (thanh toán), lợi ích chính là bảo vệ thread và phụ thuộc, không phải trải nghiệm. Vẫn đáng dùng, nhưng phải hiểu đúng mục đích.
- **Lỗi của từng request do dữ liệu** (404, 422): không phải dấu hiệu phụ thuộc hỏng; tính chúng là lỗi làm breaker mở sai (sự cố mã giảm giá ở mục 1.1).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Resilience: retry, circuit breaker, bulkhead](system-design-resilience), [Retry pattern chuyên sâu](system-design-retry-pattern).

- **Mục 2**: thuật ngữ và mô hình tư duy "breaker quyết định bằng thống kê".
- **Mục 3**: máy trạng thái chi tiết, cửa sổ theo số lần và theo thời gian, đếm cái gì là lỗi (exception, kết quả, gọi chậm), half-open thăm dò, phạm vi của breaker, thứ tự với retry/timeout/bulkhead.
- **Mục 4**: cấu hình breaker cho ShopNow bằng Resilience4j theo lưu lượng thật, phân loại kết quả, fallback cho từng phần trang, breaker theo instance, test chuyển trạng thái.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: metric, cảnh báo, điều khiển breaker lúc sự cố.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn chọn được cửa sổ và ngưỡng phù hợp lưu lượng, biết breaker nên đếm gì, đặt breaker ở đúng phạm vi, và vận hành nó như một tín hiệu sự cố.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy về cách breaker ra quyết định.

| Thuật ngữ | Giải thích | Ví dụ (Resilience4j) |
|---|---|---|
| **Sliding window** | Tập kết quả gần đây breaker dùng để tính tỉ lệ | 100 lời gọi gần nhất, hoặc 60 giây gần nhất |
| **`COUNT_BASED` / `TIME_BASED`** | Cửa sổ theo số lần gọi / theo thời gian | `slidingWindowType` |
| **Failure rate threshold** | Tỉ lệ lỗi (%) mà từ đó breaker mở | Mặc định 50 |
| **Minimum number of calls** | Số lời gọi tối thiểu trong cửa sổ trước khi được tính tỉ lệ | Mặc định 100 |
| **Slow call** | Lời gọi thành công nhưng lâu hơn ngưỡng | `slowCallDurationThreshold` mặc định 60 giây |
| **Slow call rate threshold** | Tỉ lệ gọi chậm (%) mà từ đó breaker mở | Mặc định 100 |
| **Wait duration in open state** | Thời gian ở OPEN trước khi cho phép thăm dò | Mặc định 60 giây |
| **Permitted calls in half-open** | Số lời gọi thăm dò ở HALF_OPEN | Mặc định 10 |
| **`CallNotPermittedException`** | Exception khi breaker từ chối lời gọi | Dùng để chọn fallback |
| **Fallback** | Hành vi thay thế khi lời gọi bị từ chối hoặc lỗi | Ẩn khối đánh giá |
| **Outlier detection** | Loại riêng một instance hỏng khỏi danh sách phân tải | Tính năng của Envoy, service mesh |

Các giá trị mặc định ở cột phải đã được kiểm tra trên Resilience4j 2.2.0 (`CircuitBreakerConfig.ofDefaults()`): tỉ lệ lỗi 50%, cửa sổ 100 lời gọi theo số lần, tối thiểu 100 lời gọi, 10 lời gọi thăm dò, ngưỡng gọi chậm 100% với thời gian 60 giây, chờ 60 giây ở OPEN, và không tự chuyển sang HALF_OPEN.

**Mô hình tư duy: breaker quyết định bằng thống kê trên một mẫu.**

```text
 Quyết định mở = f( mẫu kết quả gần đây )
   mẫu đủ lớn?          minimumNumberOfCalls        → mẫu nhỏ: không quyết định (tỉ lệ = -1)
   mẫu đủ mới?          kích thước cửa sổ            → cửa sổ quá dài: phản ứng chậm
   đếm đúng thứ?        lỗi nào tính, chậm bao nhiêu → đếm sai: mở sai hoặc không bao giờ mở
   ngưỡng hợp lý?       failure / slow rate          → quá thấp: chập chờn; quá cao: vô dụng

 Mọi cấu hình breaker là trả lời 4 câu hỏi này cho một phụ thuộc với lưu lượng cụ thể.
```

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: máy trạng thái chi tiết, hai loại cửa sổ đo, đếm cái gì là lỗi, half-open thăm dò, phạm vi của breaker, và thứ tự với các cơ chế khác.

### 3.1 Máy trạng thái chi tiết

Sơ đồ dưới đây theo breaker `reviews` của product service trong sự cố ở mục 1.1, với cấu hình đã sửa (cửa sổ 10 lời gọi, tối thiểu 5, ngưỡng lỗi 50%, chờ ở OPEN 30 giây, 3 lời gọi thăm dò).

```flow
title: Breaker "reviews" đi qua ba trạng thái
actors: ProductService, CircuitBreaker reviews, ReviewService
ProductService -> CircuitBreaker reviews: 4 lời gọi đầu, đều timeout | CLOSED; mới 4 kết quả, dưới mức tối thiểu 5 nên chưa tính tỉ lệ.
ProductService -> CircuitBreaker reviews: lời gọi thứ 5, timeout | Đủ 5 kết quả, tỉ lệ lỗi 100% >= 50%.
CircuitBreaker reviews -> CircuitBreaker reviews: CLOSED -> OPEN | Phát sự kiện chuyển trạng thái; bắt đầu đếm 30 giây.
ProductService -> CircuitBreaker reviews: các lời gọi tiếp theo
CircuitBreaker reviews -x ProductService: CallNotPermittedException ngay lập tức | Không gửi tới ReviewService; fallback ẩn khối đánh giá.
note: Hết 30 giây. Lời gọi kế tiếp tới breaker.
CircuitBreaker reviews -> CircuitBreaker reviews: OPEN -> HALF_OPEN | Mặc định chuyển khi có lời gọi đầu tiên sau thời gian chờ.
CircuitBreaker reviews -> ReviewService: 3 lời gọi thăm dò được phép đi qua | Các lời gọi khác trong lúc này vẫn bị từ chối.
ReviewService --> CircuitBreaker reviews: 3 lần thành công, nhanh
CircuitBreaker reviews -> CircuitBreaker reviews: HALF_OPEN -> CLOSED, xoá cửa sổ cũ | Lưu lượng trở lại bình thường.
```

Đã chạy thử đúng cấu hình này với Resilience4j 2.2.0: sau 4 lỗi breaker vẫn CLOSED và tỉ lệ lỗi báo `-1` (chưa đủ mẫu); lỗi thứ 5 chuyển sang OPEN; lời gọi tiếp theo nhận `CallNotPermittedException`; hết thời gian chờ, breaker **vẫn báo OPEN** cho tới khi có lời gọi đầu tiên, lúc đó mới chuyển HALF_OPEN; ba lời gọi thành công chuyển về CLOSED.

Các bước bên trong khi một lời gọi tới breaker:

1. **Xin phép** (`acquirePermission`): CLOSED luôn cho phép; OPEN kiểm tra thời gian chờ đã hết chưa (chưa thì từ chối, hết thì chuyển HALF_OPEN); HALF_OPEN chỉ cho phép khi còn lượt thăm dò.
2. **Gọi** phụ thuộc (bên trong có timeout).
3. **Ghi kết quả** vào cửa sổ: thành công, lỗi, hoặc chậm (mục 3.3), kèm thời gian thực hiện.
4. **Đánh giá** sau mỗi lần ghi: nếu số kết quả trong cửa sổ đạt tối thiểu và tỉ lệ lỗi hoặc tỉ lệ chậm vượt ngưỡng, chuyển sang OPEN.

Resilience4j còn có ba trạng thái đặc biệt điều khiển bằng tay: `FORCED_OPEN` (luôn từ chối, dùng khi biết phụ thuộc đang bảo trì), `DISABLED` (luôn cho qua, không đo), `METRICS_ONLY` (cho qua nhưng vẫn đo, dùng để thử cấu hình mới mà không ảnh hưởng lưu lượng).

**Hệ quả thực tế:** việc chuyển OPEN → HALF_OPEN mặc định là "lười" (chỉ khi có lời gọi). Nếu bạn cảnh báo dựa trên trạng thái OPEN kéo dài, breaker của phụ thuộc ít được gọi có thể báo OPEN rất lâu dù phụ thuộc đã ổn; bật `automaticTransitionFromOpenToHalfOpenEnabled` nếu cần trạng thái phản ánh thời gian thực.

### 3.2 Hai loại cửa sổ đo

**Cửa sổ theo số lần** (`COUNT_BASED`, kích thước N):

1. Breaker giữ một **mảng vòng** N ô, mỗi ô là kết quả của một lời gọi.
2. Lời gọi mới ghi đè ô cũ nhất; các tổng (số lỗi, số chậm) được cập nhật bằng cách trừ ô bị ghi đè và cộng ô mới, nên chi phí mỗi lần ghi là O(1).
3. Tỉ lệ lỗi = số lỗi / số kết quả đang có trong cửa sổ.

**Cửa sổ theo thời gian** (`TIME_BASED`, kích thước N giây):

1. Breaker giữ N **bucket**, mỗi bucket gom kết quả của một giây (số lời gọi, số lỗi, số chậm, tổng thời gian).
2. Lời gọi mới cộng vào bucket của giây hiện tại; khi sang giây mới, bucket cũ nhất bị xoá và trừ khỏi tổng.
3. Tỉ lệ được tính trên mọi lời gọi trong N giây gần nhất, dù có bao nhiêu lời gọi.

Chọn loại theo lưu lượng:

| Lưu lượng tới phụ thuộc | `COUNT_BASED` 100 | `TIME_BASED` 10 giây |
|---|---|---|
| 1.000 req/s | Cửa sổ chỉ là 0,1 giây gần nhất: rất nhạy, dễ chập chờn | 10.000 kết quả: ổn định |
| 10 req/s | 10 giây gần nhất | 100 kết quả: ổn định |
| 1 req/phút | 100 phút gần nhất: phản ứng cực chậm | Thường dưới mức tối thiểu: không quyết định |
| Lưu lượng dao động mạnh (sale) | Cửa sổ thời gian co giãn theo tải | Số mẫu co giãn theo tải |

`minimumNumberOfCalls` tác dụng với cả hai loại: với `TIME_BASED`, nó yêu cầu số lời gọi **trong cửa sổ thời gian** đạt mức tối thiểu. Mặc định 100 là quá cao cho phụ thuộc chỉ có vài chục lời gọi mỗi phút: breaker không bao giờ đủ mẫu để mở (một nguyên nhân của sự cố ở mục 1.1).

**Hệ quả thực tế:** với lưu lượng cao và dao động, `TIME_BASED` cho hành vi ổn định hơn và dễ suy luận theo thời gian ("lỗi 50% trong 10 giây"); `minimumNumberOfCalls` đặt theo lưu lượng thấp nhất mà bạn vẫn muốn breaker hoạt động.

### 3.3 Đếm cái gì là lỗi

Breaker chỉ thông minh bằng định nghĩa "lỗi" của nó. Ba loại kết quả cần cấu hình:

**1. Exception nào là lỗi.** Mặc định Resilience4j tính **mọi** exception là lỗi. Hai cấu hình điều chỉnh:

- `recordExceptions(...)`: chỉ các exception này được tính là lỗi.
- `ignoreExceptions(...)`: các exception này **không tính** gì cả (không phải lỗi, cũng không phải thành công).

Lỗi do request sai (404 mã giảm giá không tồn tại, 422 dữ liệu sai) **không** nói gì về sức khoẻ của phụ thuộc; chúng phải nằm trong `ignoreExceptions` hoặc không được đổi thành exception. Đã chạy thử: 10 lời gọi ném exception nằm trong `ignoreExceptions` để breaker ở CLOSED với **0** kết quả được ghi vào cửa sổ.

**2. Kết quả trả về nào là lỗi.** Có client không ném exception mà trả object kèm mã lỗi (ví dụ response `503` khi tắt cơ chế ném lỗi của client HTTP). `recordResult(predicate)` cho phép tính một kết quả trả về là lỗi.

**3. Gọi chậm.** Đây là phần thiếu trong sự cố của ShopNow. Lời gọi thành công nhưng mất hơn `slowCallDurationThreshold` được tính là **chậm**; tỉ lệ chậm vượt `slowCallRateThreshold` cũng làm breaker mở. Đã chạy thử: với ngưỡng chậm 50 ms và tỉ lệ 60%, năm lời gọi **thành công** mỗi lời 70 ms làm breaker mở (tỉ lệ chậm 100%).

Mặc định ngưỡng chậm là 60 giây và tỉ lệ chậm là 100%, tức là gần như không bao giờ có tác dụng. Đặt `slowCallDurationThreshold` dưới timeout của lời gọi (ví dụ timeout 2 giây, ngưỡng chậm 1 giây) để breaker phát hiện phụ thuộc đang **chậm dần** trước khi nó chạm timeout hàng loạt.

**Hệ quả thực tế:** breaker phải đếm (a) lỗi hạ tầng và lỗi tạm thời, (b) gọi chậm hơn mức chấp nhận được, và bỏ qua (c) lỗi do request của người dùng. Cấu hình mặc định làm đúng (a) nhưng sai cả (b) và (c).

### 3.4 Half-open: thăm dò thận trọng

Khi chuyển sang HALF_OPEN, breaker cần trả lời "phụ thuộc đã hồi phục chưa" mà không đổ ngay toàn bộ lưu lượng vào:

1. Cho phép đúng `permittedNumberOfCallsInHalfOpenState` lời gọi (mặc định 10) đi qua; các lời gọi khác trong lúc đó bị từ chối như OPEN.
2. Ghi kết quả của các lời gọi thăm dò vào một cửa sổ riêng.
3. Khi đủ số lời gọi thăm dò: tỉ lệ lỗi/chậm dưới ngưỡng thì về CLOSED (cửa sổ được làm mới); vượt ngưỡng thì về OPEN và chờ lại.
4. Nếu lời gọi thăm dò không hoàn thành trong `maxWaitDurationInHalfOpenState` (mặc định 0 = chờ vô hạn), breaker quay về OPEN.

Thời gian chờ ở OPEN có thể **tăng dần** sau mỗi lần thăm dò thất bại (`waitIntervalFunctionInOpenState` với exponential backoff): phụ thuộc hỏng lâu không bị thăm dò mỗi 30 giây mãi mãi.

Một chi tiết quan trọng khi có nhiều instance: mỗi instance của product service có breaker **riêng**. Với 20 instance, mỗi instance thăm dò 3 lời gọi, phụ thuộc nhận 60 lời gọi thăm dò gần như cùng lúc khi hết thời gian chờ. Thường không sao; nhưng với phụ thuộc vừa sập vì quá tải, nên giữ số lời gọi thăm dò nhỏ và có jitter cho thời gian chờ.

**Hệ quả thực tế:** half-open là thử nghiệm nhỏ có kiểm soát; số lời gọi thăm dò đủ để có ý nghĩa thống kê (vài lời gọi), không đủ để làm phụ thuộc sập lại.

### 3.5 Phạm vi của breaker

"Một breaker cho mỗi phụ thuộc" là điểm khởi đầu, nhưng phạm vi đúng phụ thuộc vào cách phụ thuộc hỏng:

| Phạm vi | Khi nào hợp | Rủi ro |
|---|---|---|
| Một breaker cho cả service phụ thuộc | Phụ thuộc hỏng toàn bộ (database của nó chết) | Một endpoint hỏng làm chặn mọi endpoint khác |
| Theo endpoint/thao tác | Endpoint có đặc tính khác nhau (`/reviews/top` nhanh, `/reviews/search` nặng) | Nhiều breaker hơn, mỗi cái ít mẫu hơn |
| Theo instance của phụ thuộc | Một instance hỏng (GC, ổ đĩa) trong khi các instance khác tốt | Thường làm ở tầng load balancer (outlier detection) thay vì trong code |
| Theo tenant/đối tác | Gọi API của nhiều đối tác khác nhau qua cùng một client | Số breaker tăng theo số đối tác |

**Outlier detection** của Envoy (và các service mesh dựa trên nó) là breaker **theo instance** ở tầng proxy: instance nào trả nhiều 5xx liên tiếp hoặc tỉ lệ lỗi cao hơn hẳn các instance khác thì bị loại khỏi danh sách phân tải trong một thời gian. Nó bổ sung cho breaker trong code: mesh xử lý "một instance hỏng", breaker trong code xử lý "cả phụ thuộc hỏng" và kích hoạt fallback nghiệp vụ.

**Hệ quả thực tế:** chọn phạm vi theo **đơn vị hỏng**: nếu phụ thuộc thường hỏng theo endpoint, breaker theo endpoint; nếu theo instance, để load balancer hoặc mesh loại instance.

### 3.6 Thứ tự với retry, timeout, bulkhead

Khi bọc nhiều cơ chế quanh một lời gọi, thứ tự quyết định hành vi. Thứ tự mặc định của các annotation Resilience4j trong Spring Boot, từ ngoài vào trong, là:

```text
Retry ( CircuitBreaker ( RateLimiter ( TimeLimiter ( Bulkhead ( lời gọi ) ) ) ) )
```

Hệ quả của thứ tự này:

1. **Retry ở ngoài breaker**: mỗi lần thử lại đi qua breaker và được breaker đếm. Khi breaker mở, lần thử lại nhận `CallNotPermittedException` ngay. Retry phải được cấu hình **không** thử lại exception này, nếu không nó chờ backoff rồi lại bị từ chối, vô ích.
2. **Timeout ở trong breaker**: lời gọi quá thời gian thành `TimeoutException`, breaker đếm nó là lỗi (hoặc lời gọi chậm). Không có timeout bên trong, breaker không bao giờ thấy kết quả của lời gọi treo.
3. **Bulkhead ở trong cùng**: giới hạn số lời gọi đồng thời; bị từ chối bởi bulkhead (`BulkheadFullException`) có thể được breaker đếm là lỗi nếu không cấu hình bỏ qua. Thường nên bỏ qua: bulkhead đầy là do **chính mình** quá tải, không phải phụ thuộc hỏng.

**Hệ quả thực tế:** cấu hình retry bỏ qua `CallNotPermittedException`; breaker bỏ qua `BulkheadFullException`; luôn có timeout bên trong breaker.

## 4. Sử dụng trong thực tế

Mục này cấu hình lại breaker cho ShopNow sau sự cố ở mục 1.1. Code dùng Java 21, Resilience4j 2.2 (`resilience4j-circuitbreaker`, `resilience4j-spring-boot3` cho cấu hình YAML), Spring Boot 3.x; các hành vi chính đã chạy thử với Resilience4j 2.2.0.

### 4.1 Cấu hình theo lưu lượng thật

Bối cảnh: lấy số liệu lưu lượng từ dashboard rồi chọn cửa sổ và ngưỡng cho từng phụ thuộc (số liệu minh hoạ).

| Phụ thuộc | Lưu lượng | p99 bình thường | Timeout | Vai trò |
|---|---|---|---|---|
| reviews | 300 req/s (sale: 2.000) | 60 ms | 800 ms | Phụ, có fallback |
| pricing | 300 req/s | 40 ms | 500 ms | Bắt buộc |
| voucher-lookup | 20 req/s | 30 ms | 500 ms | Bắt buộc khi khách nhập mã |
| shipping-partner (API ngoài) | 2 req/phút | 900 ms | 3 s | Bắt buộc khi tính phí |

```yaml
resilience4j:
  circuitbreaker:
    configs:
      internal-default:
        slidingWindowType: TIME_BASED
        slidingWindowSize: 10                    # giây
        minimumNumberOfCalls: 20                 # 20 lời gọi trong 10 giây mới quyết định
        failureRateThreshold: 50
        slowCallDurationThreshold: 400ms         # dưới timeout, trên p99 bình thường nhiều lần
        slowCallRateThreshold: 60
        waitDurationInOpenState: 20s
        permittedNumberOfCallsInHalfOpenState: 5
        automaticTransitionFromOpenToHalfOpenEnabled: true   # trạng thái phản ánh thời gian thực
        recordExceptions:
          - com.shopnow.client.TransientDownstreamException
          - java.util.concurrent.TimeoutException
          - java.io.IOException
        ignoreExceptions:
          - com.shopnow.client.PermanentDownstreamException   # 4xx do request: không phải phụ thuộc hỏng
          - io.github.resilience4j.bulkhead.BulkheadFullException
    instances:
      reviews:
        baseConfig: internal-default
      pricing:
        baseConfig: internal-default
        slowCallDurationThreshold: 250ms
      voucher-lookup:
        baseConfig: internal-default
        minimumNumberOfCalls: 10
        slidingWindowSize: 30
```

Các quyết định:

- **`TIME_BASED` 10 giây** cho lưu lượng cao và dao động: mẫu lớn, hành vi tính theo thời gian.
- **`minimumNumberOfCalls: 20`** thay cho mặc định 100: đủ mẫu, nhưng breaker vẫn hoạt động khi lưu lượng giảm.
- **Gọi chậm được đếm**: ngưỡng 400 ms cho reviews (p99 bình thường 60 ms, timeout 800 ms). Sự cố "service đánh giá chậm 4–6 giây" giờ làm breaker mở sau vài giây thay vì để thread cạn.
- **`recordExceptions` là allow-list** và 4xx nằm trong `ignoreExceptions`: sự cố mã giảm giá (404 làm breaker mở) không lặp lại.
- **`voucher-lookup`** có lưu lượng thấp hơn: cửa sổ 30 giây, tối thiểu 10.

Với `shipping-partner` (2 lời gọi mỗi phút), breaker không có đủ mẫu để có ý nghĩa; dùng timeout, retry có giới hạn, và cache kết quả phí vận chuyển thay vì breaker.

### 4.2 Fallback cho từng phần trang

Bối cảnh: breaker chỉ có ý nghĩa với người dùng khi có fallback. Trang sản phẩm định nghĩa fallback cho từng phần theo vai trò.

```java
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.List;

@Service
class ProductPageService {
    private final CircuitBreaker reviewsCb;
    private final ReviewClient reviews;
    private final ReviewSnapshotCache snapshotCache;          // bản chụp đánh giá gần nhất, cập nhật nền

    ProductPageService(CircuitBreakerRegistry registry, ReviewClient reviews, ReviewSnapshotCache cache) {
        this.reviewsCb = registry.circuitBreaker("reviews");
        this.reviews = reviews;
        this.snapshotCache = cache;
    }

    ReviewBlock reviewBlock(long productId) {
        try {
            return reviewsCb.executeSupplier(() -> ReviewBlock.live(reviews.top(productId, 3)));
        } catch (CallNotPermittedException e) {
            return fallback(productId, "breaker-open");      // breaker mở: không gọi, trả ngay
        } catch (TransientDownstreamException e) {
            return fallback(productId, "call-failed");       // lời gọi này lỗi (breaker vẫn đóng)
        }
    }

    private ReviewBlock fallback(long productId, String reason) {
        List<ReviewSnippet> cached = snapshotCache.get(productId);
        return cached != null ? ReviewBlock.stale(cached) : ReviewBlock.hidden(reason);
    }
}
```

Bảng fallback cho trang sản phẩm:

| Phần | Vai trò | Fallback khi breaker mở |
|---|---|---|
| Thông tin sản phẩm | Bắt buộc | Không có: trả lỗi trang (nhưng nhanh) |
| Giá | Bắt buộc | Không có: không hiển thị nút mua (không bán với giá đoán) |
| Đánh giá | Phụ | Bản chụp gần nhất, hoặc ẩn khối |
| Gợi ý | Phụ | Danh sách bán chạy chung của danh mục (cache) |
| Tồn kho hiển thị | Phụ | "Liên hệ" thay vì số lượng; kiểm tra thật khi đặt hàng |

Nguyên tắc: fallback **không được sai về nghiệp vụ**. Hiển thị giá cũ từ cache để khách đặt hàng là sai (bán sai giá); hiển thị đánh giá cũ vài giờ là chấp nhận được. Bài [Resilience](system-design-resilience) có thêm ví dụ fallback đúng và sai.

### 4.3 Retry và breaker cùng nhau

Bối cảnh: lời gọi pricing có cả retry (bài [Retry pattern](system-design-retry-pattern)) và breaker. Cấu hình để chúng không đánh nhau.

```java
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.decorators.Decorators;
import java.util.function.Supplier;

Supplier<PriceQuote> call = () -> pricingClient.quote(request);   // bên trong có timeout của RestClient

Supplier<PriceQuote> protectedCall = Decorators.ofSupplier(call)
        .withCircuitBreaker(pricingCb)        // trong: mỗi lần thử đi qua breaker
        .withRetry(pricingRetry)              // ngoài: thử lại lỗi tạm thời
        .decorate();
```

```java
RetryConfig.custom()
        .maxAttempts(3)
        .retryOnException(e -> e instanceof TransientDownstreamException)   // CallNotPermittedException không nằm trong đây
        ...
```

Với `Decorators`, decorator thêm sau bọc bên ngoài decorator thêm trước, nên thứ tự trên cho `Retry(CircuitBreaker(call))`, giống thứ tự mặc định của annotation. Vì `retryOnException` chỉ chấp nhận `TransientDownstreamException`, khi breaker mở, `CallNotPermittedException` đi thẳng ra ngoài, không bị thử lại. Module `resilience4j-all` cung cấp `Decorators`; nếu không dùng module đó, lồng trực tiếp `Retry.decorateSupplier(retry, CircuitBreaker.decorateSupplier(cb, call))`.

Sơ đồ dưới đây theo hai request tới pricing: request đầu khi breaker còn đóng nhưng pricing đã lỗi, request sau khi breaker vừa mở.

```flow
title: Retry bọc ngoài circuit breaker: thử lại khi đóng, dừng ngay khi mở
actors: ProductService, Retry pricing, Breaker pricing, Pricing service
ProductService -> Retry pricing: quote(sku 1001), request A
Retry pricing -> Breaker pricing: lần thử 1 | Breaker CLOSED: cho qua, bắt đầu đo.
Breaker pricing -> Pricing service: GET /quote
Pricing service -x Breaker pricing: 503 | Breaker ghi 1 lỗi; Retry thấy TransientDownstreamException.
Retry pricing -> Breaker pricing: lần thử 2, rồi lần 3 sau backoff có jitter | Cả hai cũng lỗi: request A đóng góp 3 lỗi vào cửa sổ.
Breaker pricing -> Breaker pricing: tỉ lệ lỗi vượt 50% trên cửa sổ: OPEN | Lỗi của nhiều request cộng lại làm breaker mở.
Retry pricing -x ProductService: hết 3 lần thử: lỗi tạm thời | ProductService dùng fallback giá trong cache.
ProductService -> Retry pricing: quote(sku 1002), request B
Retry pricing -> Breaker pricing: lần thử 1
Breaker pricing -x Retry pricing: CallNotPermittedException | Không gọi pricing; không tốn thread chờ timeout.
Retry pricing -x ProductService: ném thẳng ra, không thử lại | retryOnException không nhận CallNotPermittedException.
note: Nếu đảo thứ tự (breaker bọc ngoài retry), breaker chỉ thấy một lỗi cho mỗi 3 lần thử và mở chậm gấp ba
```

Sơ đồ cho thấy hai điều phải kiểm tra trong review. Thứ nhất, request B kết thúc gần như ngay lập tức: khi breaker mở, chi phí của một request tới phụ thuộc hỏng chỉ còn là một lần kiểm tra trạng thái trong bộ nhớ, nên thread của Tomcat không bị giữ và fallback được trả trong vài mili giây. Thứ hai, nếu điều kiện thử lại được viết rộng (`retryExceptions(Exception.class)`), request B sẽ thử lại `CallNotPermittedException` ba lần với backoff, tốn khoảng một giây chờ vô ích cho mỗi request trong suốt thời gian breaker mở; ở 400 request mỗi giây, đó là hàng trăm thread nằm ngủ. Một test đơn vị đơn giản bắt được lỗi này: chuyển breaker sang `OPEN` bằng `transitionToOpenState()`, gọi `protectedCall`, và kiểm tra rằng `pricingClient` không được gọi lần nào và số lần thử của retry bằng 1.

Mỗi lần thử lại được breaker đếm như một lời gọi riêng: 1 request gốc lỗi 3 lần đóng góp 3 lỗi vào cửa sổ. Điều này có lợi (breaker mở nhanh hơn khi phụ thuộc hỏng thật) và là một lý do nữa để giữ retry có giới hạn.

### 4.4 Breaker cho từng đối tác vận chuyển

Bối cảnh: ShopNow tích hợp 4 đối tác giao hàng qua cùng một interface. Một đối tác sập không được làm chặn ba đối tác còn lại, và hệ thống nên tự chọn đối tác khác.

```java
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

@Service
class ShippingQuoteService {
    private final CircuitBreakerRegistry registry;
    private final Map<String, ShippingPartnerClient> partners;     // "ghn", "ghtk", "vtp", "jt"

    List<ShippingQuote> quotes(ShipmentRequest req) {
        List<ShippingQuote> result = new ArrayList<>();
        for (var entry : partners.entrySet()) {
            CircuitBreaker cb = registry.circuitBreaker("shipping-" + entry.getKey(), "partner-default");
            if (!cb.tryAcquirePermission()) continue;               // đối tác đang mở: bỏ qua, không chờ
            long start = System.nanoTime();
            try {
                ShippingQuote q = entry.getValue().quote(req);
                cb.onSuccess(System.nanoTime() - start, TimeUnit.NANOSECONDS);
                result.add(q);
            } catch (Exception e) {
                cb.onError(System.nanoTime() - start, TimeUnit.NANOSECONDS, e);
            }
        }
        return result;                                              // trả các đối tác còn hoạt động
    }
}
```

`registry.circuitBreaker(name, configName)` tạo (hoặc lấy) breaker theo tên với cấu hình chung `partner-default`, nên thêm đối tác mới không cần khai báo thêm. Dùng API cấp thấp (`tryAcquirePermission`, `onSuccess`, `onError`) cho phép **bỏ qua** đối tác đang mở thay vì ném exception, phù hợp với logic "chọn trong số các đối tác đang khả dụng". Thực tế nên gọi các đối tác song song có timeout riêng thay vì tuần tự như ví dụ rút gọn này.

### 4.5 Test chuyển trạng thái

Bối cảnh: cấu hình breaker là code; một thay đổi YAML vô tình (ví dụ xoá `ignoreExceptions`) làm breaker mở sai. Viết test khẳng định hành vi.

```java
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import io.github.resilience4j.circuitbreaker.*;
import org.junit.jupiter.api.Test;

class ReviewsBreakerTest {
    private final CircuitBreakerConfig config = ShopNowBreakerConfigs.internalDefault();   // cùng cấu hình với production

    @Test
    void client_errors_never_open_the_breaker() {
        var cb = CircuitBreaker.of("t", config);
        for (int i = 0; i < 100; i++) {
            try { cb.executeSupplier(() -> { throw new PermanentDownstreamException("404", null); }); }
            catch (PermanentDownstreamException ignored) {}
        }
        assertThat(cb.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(cb.getMetrics().getNumberOfBufferedCalls()).isZero();
    }

    @Test
    void sustained_failures_open_and_reject_fast() {
        var cb = CircuitBreaker.of("t", config);
        for (int i = 0; i < 25; i++) {
            try { cb.executeSupplier(() -> { throw new TransientDownstreamException("503", null, null); }); }
            catch (TransientDownstreamException ignored) {}
        }
        assertThat(cb.getState()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThatThrownBy(() -> cb.executeSupplier(() -> "x")).isInstanceOf(CallNotPermittedException.class);
    }
}
```

Test không cần chờ thời gian thật cho cửa sổ thời gian khi đủ lời gọi được ghi ngay. Để test HALF_OPEN mà không chờ 20 giây, tạo cấu hình test với `waitDurationInOpenState` ngắn, hoặc gọi `transitionToHalfOpenState()`. Ở mức tích hợp, dùng một proxy gây lỗi (như Toxiproxy) hoặc WireMock trả chậm/lỗi để chứng minh breaker mở và fallback chạy trong ứng dụng thật.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây làm breaker hoặc không bao giờ mở khi cần, hoặc mở khi không nên.

### 5.1 Breaker không mở với phụ thuộc chậm

- **Triệu chứng:** phụ thuộc chậm làm cạn thread của service gọi; breaker vẫn CLOSED suốt sự cố.
- **Nguyên nhân:** chỉ đếm exception; ngưỡng gọi chậm mặc định 60 giây, tỉ lệ 100%; timeout quá dài hoặc không có (mục 3.3).
- **Cách phát hiện:** metric tỉ lệ gọi chậm của breaker luôn 0 dù p99 của phụ thuộc tăng vọt; đối chiếu thời điểm cạn thread với trạng thái breaker.
- **Cách sửa:** `slowCallDurationThreshold` dưới timeout và trên p99 bình thường; `slowCallRateThreshold` hợp lý (50–80%); timeout bên trong breaker.

### 5.2 Breaker mở vì lỗi của người dùng

- **Triệu chứng:** một lượng request sai (mã không tồn tại, dữ liệu không hợp lệ) làm breaker mở, chặn cả người dùng hợp lệ.
- **Nguyên nhân:** mọi exception được tính là lỗi, kể cả 4xx (mục 3.3).
- **Cách phát hiện:** breaker mở trong khi phụ thuộc vẫn khoẻ (latency, 5xx bình thường ở phía phụ thuộc); log cho thấy lỗi là 404/422.
- **Cách sửa:** `recordExceptions` là allow-list lỗi hạ tầng/tạm thời; 4xx vào `ignoreExceptions`; test như mục 4.5.

### 5.3 Cửa sổ và ngưỡng không khớp lưu lượng

- **Triệu chứng:** breaker chập chờn đóng mở liên tục (lưu lượng cao, cửa sổ đếm nhỏ); hoặc không bao giờ mở (lưu lượng thấp, `minimumNumberOfCalls` cao).
- **Nguyên nhân:** dùng giá trị mặc định (cửa sổ 100 lời gọi, tối thiểu 100) cho mọi phụ thuộc (mục 3.2).
- **Cách phát hiện:** số lần chuyển trạng thái mỗi giờ; tỉ lệ lỗi của breaker luôn `-1` (chưa đủ mẫu).
- **Cách sửa:** cửa sổ theo thời gian cho lưu lượng cao; tối thiểu theo lưu lượng thấp nhất; không dùng breaker cho phụ thuộc quá ít lưu lượng.

### 5.4 Retry thử lại khi breaker đã mở

- **Triệu chứng:** khi breaker mở, request vẫn chậm (chờ đủ các khoảng backoff) rồi mới lỗi; log đầy `CallNotPermittedException` được thử lại.
- **Nguyên nhân:** retry ở ngoài breaker và thử lại mọi exception (mục 3.6).
- **Cách phát hiện:** metric retry có nhiều lần thử với exception `CallNotPermittedException`.
- **Cách sửa:** retry allow-list không gồm `CallNotPermittedException`; hoặc kiểm tra trạng thái breaker trước khi thử lại.

:::pitfall Một breaker dùng chung cho mọi phụ thuộc
Đặt một breaker tên "downstream" quanh mọi lời gọi ra ngoài: service gợi ý hỏng làm breaker mở, và lời gọi tới pricing, inventory cũng bị từ chối. Mỗi phụ thuộc (và nếu cần, mỗi endpoint có đặc tính riêng) phải có breaker riêng; đó chính là ý nghĩa của "cô lập lỗi".
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi cấu hình và đặt breaker.

**Cửa sổ:**

| Tiêu chí | `COUNT_BASED` | `TIME_BASED` |
|---|---|---|
| Ý nghĩa | N lời gọi gần nhất | N giây gần nhất |
| Hợp với | Lưu lượng ổn định, vừa phải | Lưu lượng cao hoặc dao động |
| Bộ nhớ | N ô | N bucket (mỗi giây một bucket) |
| Rủi ro | Lưu lượng cao: cửa sổ quá ngắn theo thời gian | Lưu lượng thấp: không đủ mẫu |

**Breaker trong code hay ở tầng hạ tầng:**

| Tiêu chí | Breaker trong code (Resilience4j) | Outlier detection / mesh (Envoy) |
|---|---|---|
| Đơn vị | Phụ thuộc, endpoint, đối tác | Instance của phụ thuộc |
| Fallback nghiệp vụ | Có | Không (chỉ loại instance khỏi phân tải) |
| Ngôn ngữ | Mỗi ngôn ngữ một thư viện | Chung cho mọi ngôn ngữ |
| Hợp khi | Cần fallback, phân loại lỗi theo nghiệp vụ | Một instance hỏng trong cụm khoẻ |

**Cây quyết định nhanh:**

```text
Lời gọi tới phụ thuộc X có cần breaker không?
├─ Lưu lượng < vài lời gọi/phút        → không: timeout + retry giới hạn + cache
└─ Có lưu lượng đều
    ├─ Breaker riêng cho X (riêng endpoint nếu đặc tính khác hẳn)
    ├─ Đếm: lỗi hạ tầng/tạm thời + gọi chậm (ngưỡng < timeout); bỏ qua 4xx và BulkheadFull
    ├─ Cửa sổ: TIME_BASED cho lưu lượng cao; minimumNumberOfCalls theo lưu lượng thấp nhất
    ├─ Có fallback không sai nghiệp vụ? → có thì dùng; không thì fail fast
    └─ Retry bên ngoài không thử lại CallNotPermittedException; timeout bên trong
Một instance hỏng trong cụm khoẻ? → outlier detection ở load balancer/mesh
```

## 7. Vận hành production

Mục này nêu những gì cần đo, cảnh báo và điều khiển để breaker là công cụ vận hành, không chỉ là một dòng cấu hình.

**Metric** (`resilience4j-micrometer`, tên theo định dạng Prometheus):

| Metric | Ý nghĩa | Cảnh báo |
|---|---|---|
| `resilience4j_circuitbreaker_state{name, state}` | Trạng thái hiện tại (gauge 0/1 theo từng state) | OPEN kéo dài hơn vài phút |
| `resilience4j_circuitbreaker_failure_rate{name}` | Tỉ lệ lỗi hiện tại (`-1` nếu chưa đủ mẫu) | Gần ngưỡng: sắp mở |
| `resilience4j_circuitbreaker_slow_call_rate{name}` | Tỉ lệ gọi chậm | Tăng dần: phụ thuộc đang suy giảm |
| `resilience4j_circuitbreaker_not_permitted_calls_total{name}` | Số lời gọi bị từ chối | Tăng: người dùng đang nhận fallback |
| `resilience4j_circuitbreaker_calls_seconds{name, kind}` | Số lượng và thời gian theo loại kết quả | So sánh với metric của chính phụ thuộc |

**Dashboard** cho mỗi breaker quan trọng: trạng thái theo thời gian, tỉ lệ lỗi và chậm cùng ngưỡng, số lời gọi bị từ chối, và **tỉ lệ fallback được phục vụ** (đếm riêng trong code fallback). Đặt cạnh metric độ trễ và 5xx của chính phụ thuộc, để khi breaker mở biết ngay đó là phụ thuộc hỏng thật hay breaker cấu hình sai.

**Sự kiện chuyển trạng thái** nên được log ở mức WARN kèm tên breaker, trạng thái cũ và mới, tỉ lệ lỗi/chậm tại thời điểm chuyển:

```java
registry.getAllCircuitBreakers().forEach(cb ->
    cb.getEventPublisher().onStateTransition(e ->
        log.warn("Circuit breaker {} {} (failureRate={}, slowRate={})",
                cb.getName(), e.getStateTransition(),
                cb.getMetrics().getFailureRate(), cb.getMetrics().getSlowCallRate())));
```

**Điều khiển lúc sự cố.** Đội vận hành nên có cách chuyển breaker bằng tay mà không deploy:

- `transitionToForcedOpenState()`: biết trước phụ thuộc sẽ bảo trì 30 phút, mở breaker chủ động để mọi request dùng fallback ngay.
- `transitionToMetricsOnlyState()`: breaker mở sai vì cấu hình, chuyển sang chỉ đo trong lúc sửa cấu hình.
- `transitionToClosedState()`: đóng lại sau khi xác nhận phụ thuộc đã ổn.

Spring Boot Actuator có endpoint `/actuator/circuitbreakers` để xem trạng thái; việc chuyển trạng thái thường được bọc trong một endpoint quản trị riêng có phân quyền chặt, vì đây là thao tác ảnh hưởng toàn bộ lưu lượng.

**Diễn tập.** Định kỳ gây lỗi có kiểm soát trên staging (hoặc production với phạm vi nhỏ): làm chậm service đánh giá 3 giây bằng proxy gây trễ, xác nhận breaker mở trong khoảng thời gian dự kiến, fallback hiển thị đúng, product service không cạn thread, và breaker đóng lại sau khi bỏ trễ.

**Checklist cấu hình:**

- [ ] Mỗi phụ thuộc một breaker; cấu hình theo lưu lượng và p99 thật.
- [ ] Đếm gọi chậm với ngưỡng dưới timeout.
- [ ] 4xx và `BulkheadFullException` nằm trong `ignoreExceptions`.
- [ ] Retry không thử lại `CallNotPermittedException`.
- [ ] Fallback cho phần phụ; fail fast cho phần bắt buộc; fallback không sai nghiệp vụ.
- [ ] Metric, log chuyển trạng thái, cảnh báo OPEN kéo dài; có cách điều khiển bằng tay.
- [ ] Test hành vi breaker trong CI; diễn tập định kỳ.

## 8. Góc phỏng vấn

Câu hỏi circuit breaker thường bắt đầu bằng ba trạng thái. Người phỏng vấn muốn đi tiếp: breaker quyết định dựa trên dữ liệu gì, và bạn cấu hình nó cho lưu lượng thật thế nào.

:::interview "Circuit breaker hoạt động thế nào? Bạn cấu hình nó cho một phụ thuộc cụ thể ra sao?"
**Ý chính:**

1. Ba trạng thái: CLOSED (đo kết quả trong cửa sổ trượt), OPEN (từ chối ngay, fallback, chờ một thời gian), HALF_OPEN (cho vài lời gọi thăm dò rồi quyết định đóng hoặc mở lại).
2. Quyết định dựa trên thống kê: cửa sổ theo số lần hoặc theo thời gian, số lời gọi tối thiểu, ngưỡng tỉ lệ lỗi và tỉ lệ gọi chậm.
3. Cấu hình theo lưu lượng và p99: cửa sổ thời gian cho lưu lượng cao; tối thiểu theo lưu lượng thấp nhất; ngưỡng chậm dưới timeout; chỉ đếm lỗi hạ tầng, bỏ qua 4xx.
4. Kết hợp: timeout bên trong, retry bên ngoài không thử lại khi breaker mở, fallback không sai nghiệp vụ.

**Điểm cộng:** nêu breaker không mở với phụ thuộc chậm nếu không đếm slow call; mỗi phụ thuộc một breaker; outlier detection ở mesh cho lỗi theo instance; vận hành bằng metric và chuyển trạng thái bằng tay.

**Câu trả lời bị trừ điểm:** chỉ kể ba trạng thái và "mở khi lỗi nhiều".
:::

:::interview "Breaker đã cấu hình nhưng trong sự cố nó không mở. Có thể do đâu?"
**Trả lời theo các nguyên nhân:** phụ thuộc chậm nhưng không lỗi, và breaker không đếm slow call (ngưỡng mặc định 60 giây); không có timeout bên trong nên lời gọi treo không bao giờ được ghi kết quả; `minimumNumberOfCalls` cao hơn lưu lượng trong cửa sổ nên tỉ lệ luôn chưa được tính; exception thật bị đổi thành kết quả trả về mà breaker không kiểm tra (`recordResult`); breaker đặt sai phạm vi (theo instance trong khi lỗi theo endpoint, hoặc ngược lại).

**Câu trả lời bị trừ điểm:** "thư viện có lỗi".
:::

## Key takeaways

- Breaker quyết định bằng thống kê trên cửa sổ trượt: đủ mẫu, đủ mới, đếm đúng thứ, ngưỡng hợp lý.
- Đếm cả gọi chậm với ngưỡng dưới timeout; mặc định 60 giây làm breaker mù trước phụ thuộc chậm.
- Chỉ đếm lỗi hạ tầng và tạm thời; 4xx và bulkhead đầy không phải dấu hiệu phụ thuộc hỏng.
- Cửa sổ theo thời gian cho lưu lượng cao; `minimumNumberOfCalls` theo lưu lượng thấp nhất; breaker riêng cho mỗi phụ thuộc.
- Timeout bên trong, retry bên ngoài không thử lại `CallNotPermittedException`, fallback không sai nghiệp vụ.
- Vận hành bằng metric trạng thái, tỉ lệ lỗi/chậm, log chuyển trạng thái, và điều khiển bằng tay lúc sự cố.
