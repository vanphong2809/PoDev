---
id: art-system-design-interview-approach
slug: system-design-interview-approach
title: "Giải bài phỏng vấn system design: quy trình 6 bước qua bài URL shortener"
summary: "Quy trình giải một bài system design trong 45 phút: làm rõ yêu cầu, ước lượng, API và dữ liệu, thiết kế tổng thể, đi sâu, điểm nghẽn; áp dụng trọn vẹn cho dịch vụ rút gọn URL."
topic: system-design
subtopic: "Nâng cao"
level: advanced
readTimeMin: 29
tags: [system-design-interview, url-shortener, estimation, id-generation, base62, caching, analytics]
updatedAt: 2026-11-13
relatedQuestions: [q-system-design-29, q-system-design-30]
relatedArticles: [system-design-fundamentals, system-design-consistency-cap, system-design-observability]
---

Bài phỏng vấn system design không có đáp án đúng duy nhất, nên ứng viên hay rơi vào hai thái cực: vẽ ngay một sơ đồ với Kafka, Redis, Cassandra mà không hỏi gì, hoặc hỏi mãi không dám chốt. Người phỏng vấn chấm **cách bạn đi tới thiết kế**: làm rõ bài toán, dùng con số để quyết định, nêu trade-off, và đi sâu đúng chỗ khó. Bài này đưa ra một quy trình 6 bước có phân bổ thời gian, rồi áp dụng trọn vẹn cho bài kinh điển: dịch vụ rút gọn URL của ShopNow.

## 1. Tổng quan: bài phỏng vấn system design chấm gì

Mục này trả lời: buổi phỏng vấn system design diễn ra thế nào, người phỏng vấn tìm tín hiệu gì, và vì sao cần một quy trình.

### 1.1 Vấn đề cần giải quyết

Ba ứng viên cùng nhận đề "thiết kế dịch vụ rút gọn URL":

- Ứng viên A vẽ ngay load balancer, 10 service, Kafka, Cassandra, Elasticsearch. Khi được hỏi "hệ thống cần chịu bao nhiêu request", A không biết; khi hỏi "vì sao Cassandra", A nói "vì nó scale tốt".
- Ứng viên B hỏi 15 phút về yêu cầu, rồi hết giờ khi mới vẽ xong ba ô.
- Ứng viên C hỏi 4 câu then chốt, ước lượng ra 40 lượt tạo và 4.000 lượt chuyển hướng mỗi giây, kết luận "bài toán đọc nhiều, cache là trọng tâm", vẽ thiết kế đơn giản chạy được, rồi dành 15 phút đi sâu vào cách sinh mã ngắn và đếm lượt truy cập, nêu hai phương án và lý do chọn.

C không biết nhiều công nghệ hơn A; C có **quy trình**.

### 1.2 Bài phỏng vấn system design là gì

Một buổi kéo dài 45–60 phút, đề bài mở ("thiết kế X"), bạn và người phỏng vấn cùng xây thiết kế trên bảng. Người phỏng vấn đóng vai vừa là khách hàng (trả lời câu hỏi về yêu cầu) vừa là đồng nghiệp kỹ thuật (chất vấn lựa chọn).

Hình dung buổi tư vấn với một kiến trúc sư xây nhà. Kiến trúc sư giỏi không vẽ ngay biệt thự ba tầng; họ hỏi gia đình mấy người, ngân sách bao nhiêu, đất rộng bao nhiêu, rồi phác mặt bằng tổng thể, sau đó mới đi vào chi tiết chỗ khó (móng trên nền đất yếu). Họ cũng nói rõ "chọn mái bằng thì rẻ hơn nhưng dễ thấm". Người phỏng vấn tìm đúng những phẩm chất đó.

### 1.3 Người phỏng vấn tìm tín hiệu gì

- **Làm rõ vấn đề**: hỏi đúng câu để thu hẹp phạm vi, không giả định ngầm.
- **Tư duy định lượng**: dùng con số (QPS, dung lượng) để quyết định kiến trúc.
- **Thiết kế chạy được trước**: một phiên bản đơn giản, đúng, rồi mới tối ưu.
- **Chiều sâu**: hiểu cơ chế của thành phần mình chọn (cache hết hạn thế nào, database khoá ra sao), không chỉ biết tên.
- **Trade-off**: mỗi lựa chọn có giá; nói được giá đó và vì sao chấp nhận.
- **Giao tiếp**: nói to suy nghĩ, dẫn dắt nhưng lắng nghe gợi ý.

Mức kỳ vọng tăng theo cấp: Middle cần thiết kế tổng thể hợp lý; Senior phải tự chọn chỗ đi sâu và xử lý lỗi, mở rộng; Senior+ cần thêm vận hành, chi phí, và tiến hoá hệ thống.

### 1.4 Khi nào quy trình không nên áp dụng cứng nhắc

Quy trình là khung, không phải kịch bản. Nếu người phỏng vấn nói ngay "giả sử yêu cầu đã rõ, hãy tập trung vào cách sinh mã", bỏ qua bước đầu. Nếu đề là một thành phần hẹp (thiết kế rate limiter), phần thiết kế tổng thể rất ngắn và phần đi sâu chiếm gần hết thời gian. Lắng nghe tín hiệu của người phỏng vấn quan trọng hơn đi đủ bước.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** các bài nấc 1 và 2 của chủ đề, đặc biệt [Nền tảng system design](system-design-fundamentals) (ước lượng, con số độ trễ), [Caching](system-design-caching), [Message queue](system-design-message-queues), [Consistent hashing](system-design-consistent-hashing).

- **Mục 2**: thuật ngữ.
- **Mục 3**: sáu bước của quy trình, mỗi bước làm gì, mất bao lâu, ra kết quả gì.
- **Mục 4**: áp dụng trọn vẹn cho dịch vụ rút gọn URL: yêu cầu, ước lượng, API, dữ liệu, sinh mã, chuyển hướng và cache, đếm lượt truy cập, mở rộng.
- **Mục 5–7**: lỗi thường gặp của ứng viên; các phương án sinh mã; vận hành dịch vụ thật.
- **Mục 8**: cách trả lời hai câu hỏi phỏng vấn.

Đọc xong, bạn có một khung dùng được cho mọi đề, và một lời giải mẫu đủ sâu cho đề URL shortener.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Yêu cầu chức năng** | Hệ thống phải làm gì | Tạo link ngắn, chuyển hướng |
| **Yêu cầu phi chức năng** | Hệ thống phải tốt tới mức nào | Chuyển hướng p99 dưới 50 ms, sẵn sàng 99,99% |
| **Back-of-the-envelope** | Ước lượng nhanh bằng số tròn | 100 triệu link mỗi tháng ≈ 40 link mỗi giây |
| **Read-heavy** | Tỉ lệ đọc lớn hơn ghi nhiều lần | 100 lượt chuyển hướng cho mỗi link tạo |
| **High-level design** | Sơ đồ các thành phần chính và luồng dữ liệu | Client, LB, service, cache, database |
| **Deep dive** | Đi sâu vào một thành phần khó | Cách sinh mã ngắn không trùng |
| **Base62** | Mã hoá số bằng 62 ký tự `0-9a-zA-Z` | `125` → `21` |
| **Single point of failure** | Thành phần mà hỏng là cả hệ thống hỏng | Một máy cấp id duy nhất |

**Mô hình tư duy:** đi từ **rộng tới sâu** và từ **con số tới kiến trúc**. Con số quyết định hình dạng thiết kế (đọc nhiều thì cache, ghi nhiều thì phân mảnh, dữ liệu lớn thì chọn kho lưu); thiết kế tổng thể phải đúng trước khi tối ưu bất kỳ ô nào.

## 3. Cơ chế hoạt động

Mục này mô tả sáu bước của quy trình cho một buổi 45 phút. Thời gian ghi kèm là gợi ý; điều quan trọng là thứ tự và kết quả của mỗi bước.

### 3.1 Bước 1: làm rõ yêu cầu (khoảng 5 phút)

Mục tiêu: biến đề bài mơ hồ thành một danh sách yêu cầu **ngắn và đã chốt**, viết lên bảng.

1. **Yêu cầu chức năng**: liệt kê 3–5 chức năng cốt lõi, hỏi xác nhận, và **nói rõ cái gì để ngoài phạm vi**. Với URL shortener: tạo link ngắn từ link dài; chuyển hướng; tuỳ chọn alias tự đặt và thời hạn; thống kê lượt truy cập. Để ngoài: quản lý tài khoản, giao diện web.
2. **Yêu cầu phi chức năng**: quy mô (bao nhiêu người dùng, bao nhiêu link mỗi ngày), độ trễ chấp nhận được, độ sẵn sàng, mức nhất quán cần thiết (link vừa tạo phải dùng được ngay hay chậm vài giây cũng được), dữ liệu giữ bao lâu.
3. **Ràng buộc đặc biệt**: mã ngắn tối đa bao nhiêu ký tự, có được đoán trước không (bảo mật), có cần chống lạm dụng không.

Câu hỏi tốt là câu hỏi **làm thay đổi thiết kế**. "Thống kê cần thời gian thực hay trễ vài phút cũng được?" quyết định có cần ghi đồng bộ hay không; "dùng ngôn ngữ gì" thì không.

Nếu người phỏng vấn đáp "bạn tự giả định", hãy nêu giả định cụ thể và viết lên bảng: "Tôi giả định 100 triệu link mới mỗi tháng, tỉ lệ đọc ghi 100:1, giữ dữ liệu 5 năm".

### 3.2 Bước 2: ước lượng (khoảng 5 phút)

Mục tiêu: có vài con số đủ để quyết định kiến trúc, không cần chính xác. Dùng số tròn: một ngày khoảng `10^5` giây (86.400), một tháng khoảng `2,5 × 10^6` giây.

1. **QPS ghi và đọc**, trung bình và đỉnh (thường gấp 2–5 lần trung bình).
2. **Dung lượng lưu trữ** trong thời gian giữ dữ liệu: số bản ghi × kích thước mỗi bản ghi.
3. **Băng thông** nếu dữ liệu mỗi request lớn (ảnh, video).
4. **Bộ nhớ cache** cho phần dữ liệu nóng.

Sau khi tính, **rút ra kết luận** thành lời; con số không kèm kết luận là phí thời gian. Ví dụ: "40 lần ghi mỗi giây thì một PostgreSQL thừa sức; 4.000 lần đọc, đỉnh 12.000, mỗi lần đọc chỉ cần tra một khoá: đây là bài toán đọc nhiều, cache là trọng tâm". Bài [Nền tảng system design](system-design-fundamentals) có bảng con số độ trễ và các mẹo ước lượng.

### 3.3 Bước 3: API và mô hình dữ liệu (khoảng 5 phút)

Mục tiêu: chốt **hợp đồng** của hệ thống trước khi vẽ bên trong.

- **API**: mỗi chức năng cốt lõi một endpoint, kèm tham số chính và mã trả về. Nêu những điểm hay bị hỏi: xác thực, idempotency cho thao tác ghi, phân trang cho danh sách.
- **Mô hình dữ liệu**: các thực thể chính, trường quan trọng, khoá chính, và **mẫu truy cập** (truy vấn nào chạy nhiều nhất, theo khoá nào). Mẫu truy cập quyết định chọn kho lưu: tra cứu theo một khoá duy nhất hợp với key-value store hoặc bảng có khoá chính; truy vấn phức tạp, giao dịch nhiều bảng hợp với database quan hệ.

Đừng sa vào chi tiết kiểu dữ liệu từng cột; vài dòng là đủ.

### 3.4 Bước 4: thiết kế tổng thể (khoảng 10 phút)

Mục tiêu: một sơ đồ **đơn giản nhất chạy được** cho mọi yêu cầu chức năng, rồi **đi qua từng luồng chính** trên sơ đồ.

Vẽ các ô: client, load balancer, service (có thể tách service ghi và service đọc nếu tải rất khác nhau), cache, database, và thành phần bất đồng bộ nếu cần. Sau đó kể lại từng luồng như kể một request đi qua hệ thống. Luồng tạo link rút gọn:

```flow
title: Luồng tạo link rút gọn trên thiết kế tổng thể
actors: Client, LinkService, PostgreSQL, Redis
Client -> LinkService: POST /api/links {longUrl, alias?, expiresAt?} | Kèm Idempotency-Key để gửi lại khi timeout không tạo hai link.
LinkService -> LinkService: kiểm tra URL hợp lệ, không nằm trong danh sách độc hại | Từ chối sớm trước khi tốn chỗ lưu.
LinkService -> LinkService: sinh mã 7 ký tự base62 | Cách sinh là chỗ cần đi sâu (mục 4.4).
LinkService -> PostgreSQL: INSERT links(code, long_url, ...) ON CONFLICT DO NOTHING | Ràng buộc khoá chính là lớp bảo đảm cuối cùng chống trùng.
PostgreSQL --> LinkService: 1 dòng được ghi | Trùng mã (0 dòng): sinh mã khác và thử lại.
LinkService -> Redis: SET link:aB3xK9p long_url EX 86400 | Ghi sẵn vào cache vì link mới thường được chia sẻ và mở ngay.
LinkService --> Client: 201 {shortUrl: "https://shn.vn/aB3xK9p"}
```

Mỗi mũi tên là một quyết định có thể bị hỏi lại; đi qua luồng giúp bạn và người phỏng vấn phát hiện chỗ thiếu (chưa kiểm tra URL độc hại, chưa xử lý trùng mã) trước khi đi sâu.

Ở bước này **không tối ưu sớm**: chưa sharding, chưa multi-region. Nói rõ "thiết kế này chạy được cho quy mô đã ước lượng; tôi sẽ quay lại phần mở rộng ở bước 6".

### 3.5 Bước 5: đi sâu (khoảng 15 phút)

Mục tiêu: chứng tỏ chiều sâu ở **2–3 chỗ khó nhất** của bài toán. Chọn chỗ đi sâu theo rủi ro, hoặc hỏi người phỏng vấn muốn đi vào đâu.

Với mỗi chỗ, đi theo mẫu:

1. **Nêu vấn đề cụ thể**: "Sinh mã ngắn phải không trùng, không đoán được, và không thành nút thắt khi chạy nhiều instance".
2. **Đưa 2–3 phương án** kèm ưu nhược điểm.
3. **Chọn một và nói lý do** gắn với yêu cầu và con số ở bước 1–2.
4. **Nêu cơ chế** đủ chi tiết: cấu trúc dữ liệu, lệnh, xử lý lỗi.

Các chỗ hay được chọn để đi sâu: sinh id duy nhất, khoá nóng, cache và invalidation, phân mảnh dữ liệu, nhất quán giữa các bản sao, xử lý bất đồng bộ và trùng lặp message, chống quá tải.

### 3.6 Bước 6: điểm nghẽn, lỗi và mở rộng (khoảng 5 phút)

Mục tiêu: cho thấy bạn nghĩ tới hệ thống **khi chạy thật**.

- **Điểm lỗi đơn lẻ**: mỗi ô trên sơ đồ hỏng thì sao? Cache chết thì database có chịu nổi không? Database chính chết thì chuyển sang bản sao thế nào?
- **Quy mô gấp 10 lần**: ô nào gãy trước? Cần sharding ở đâu, theo khoá nào?
- **Vận hành**: đo gì (SLO của luồng chính), cảnh báo gì, deploy thế nào (bài [Observability](system-design-observability)).
- **Bảo mật và lạm dụng**: giới hạn tần suất, chống spam.

### 3.7 Cách giao tiếp trong suốt buổi

- **Nói to suy nghĩ**: người phỏng vấn chấm quá trình, không thể chấm điều bạn nghĩ mà không nói.
- **Viết lên bảng** yêu cầu, con số, API: làm "bộ nhớ chung" để quay lại.
- **Kiểm tra định kỳ**: "Tôi định đi sâu vào phần sinh mã, anh có muốn tôi tập trung chỗ khác không?"
- **Coi gợi ý là tín hiệu**: người phỏng vấn hỏi "nếu cache chết thì sao" thường có nghĩa họ muốn thấy bạn xử lý chỗ đó.
- **Thừa nhận khi không biết**, rồi suy luận từ nguyên lý: "Tôi không nhớ chính xác giới hạn của DynamoDB, nhưng với tải này tôi sẽ kiểm tra số đơn vị ghi cần thiết...".

### 3.8 Nhận diện dạng đề để biết chỗ cần đi sâu

Sau bước ước lượng, phần lớn đề rơi vào một vài dạng quen thuộc. Nhận ra dạng đề giúp chọn đúng chỗ đi sâu ở bước 5 thay vì dàn trải:

| Dạng đề | Ví dụ | Dấu hiệu từ con số | Chỗ thường phải đi sâu |
|---|---|---|---|
| Đọc nhiều, tra theo khoá | URL shortener, trang sản phẩm, hồ sơ người dùng | Đọc gấp 10–1.000 lần ghi | Cache, khoá nóng, bản sao đọc, CDN |
| Ghi nhiều | Thu thập log, sự kiện click, dữ liệu cảm biến | Hàng trăm nghìn lần ghi mỗi giây | Phân mảnh, ghi theo lô, hàng đợi, kho lưu tối ưu cho ghi |
| Tranh chấp tài nguyên | Flash sale, đặt vé, đặt phòng | Nhiều người cùng ghi vào một bản ghi | Khoá, trừ nguyên tử, chống bán vượt, hàng đợi |
| Phân phối nội dung theo người theo dõi | News feed, timeline | Một bài viết tới hàng triệu người | Fan-out khi ghi hay khi đọc, xử lý tài khoản nổi tiếng |
| Thời gian thực | Chat, thông báo đẩy, vị trí tài xế | Kết nối giữ lâu, độ trễ thấp | WebSocket, định tuyến tới đúng máy chủ giữ kết nối, trạng thái online |
| Tìm kiếm | Tìm sản phẩm, gợi ý tự động | Truy vấn văn bản, xếp hạng | Chỉ mục ngược, cập nhật chỉ mục, trie cho gợi ý |
| Giao dịch nhiều bước | Thanh toán, đặt hàng qua nhiều service | Tính đúng quan trọng hơn tốc độ | Idempotency, saga, outbox, đối soát |

Một đề thật thường kết hợp hai dạng: dịch vụ rút gọn URL là "đọc nhiều" cho luồng chuyển hướng, nhưng phần thống kê là "ghi nhiều" (mỗi lượt chuyển hướng sinh một sự kiện). Nhận ra điều này là lý do lời giải ở mục 4 tách đường đọc khỏi đường ghi thống kê.

Mỗi dạng đề cũng có một vài **câu hỏi bắt buộc** người phỏng vấn gần như chắc chắn sẽ hỏi. Với dạng đọc nhiều: "cache chết thì sao", "dữ liệu thay đổi thì cache cũ bao lâu". Với dạng tranh chấp: "hai người cùng mua món cuối cùng thì sao". Với dạng giao dịch: "service thứ ba lỗi sau khi đã trừ tiền thì sao". Chuẩn bị sẵn câu trả lời cho những câu hỏi này trong lúc vẽ thiết kế tổng thể, và chủ động nhắc tới trước khi bị hỏi, là cách thể hiện kinh nghiệm rõ nhất.

Cuối cùng, nhớ rằng mỗi dạng đề đã có bài nền tương ứng trong chủ đề này: cache ở [Caching](system-design-caching), tranh chấp ở [Flash sale](system-design-flash-sale), giao dịch nhiều bước ở [Saga và outbox](system-design-saga-outbox). Bài phỏng vấn là nơi ghép các mảnh đó lại theo đúng yêu cầu của đề.

## 4. Sử dụng trong thực tế

Phần này áp dụng quy trình cho đề "thiết kế dịch vụ rút gọn URL" của ShopNow (dùng cho link khuyến mãi trong SMS, email, mạng xã hội), viết như một lời giải đầy đủ.

### 4.1 Yêu cầu đã chốt

**Chức năng:**

1. Tạo link ngắn từ link dài; tuỳ chọn alias tự đặt (`shn.vn/sale1111`) và thời hạn hết hiệu lực.
2. Truy cập link ngắn thì chuyển hướng tới link dài.
3. Thống kê lượt truy cập theo link, theo ngày; trễ vài phút chấp nhận được.

**Phi chức năng:**

- 100 triệu link mới mỗi tháng; tỉ lệ chuyển hướng so với tạo khoảng 100:1.
- Chuyển hướng nhanh: p99 dưới 50 ms phía server; sẵn sàng 99,99% (link nằm trong SMS đã gửi, không thể sửa).
- Link vừa tạo phải chuyển hướng được ngay (người tạo thường bấm thử).
- Mã không đoán được theo thứ tự (tránh bị dò toàn bộ link khuyến mãi chưa công bố).
- Giữ dữ liệu 5 năm.

### 4.2 Ước lượng

| Đại lượng | Tính | Kết quả |
|---|---|---|
| Ghi trung bình | `10^8 / (2,5 × 10^6 s)` | khoảng 40 / giây |
| Đọc trung bình | `40 × 100` | khoảng 4.000 / giây |
| Đọc đỉnh | `× 3` (chiến dịch khuyến mãi) | khoảng 12.000 / giây |
| Số link sau 5 năm | `10^8 × 12 × 5` | 6 tỉ |
| Dung lượng | `6 × 10^9 × 500 byte` | khoảng 3 TB (chưa tính chỉ mục, bản sao) |
| Độ dài mã | `62^7 ≈ 3,5 × 10^12` | 7 ký tự dư cho 6 tỉ link (lấp chưa tới 0,2%) |
| Cache | 20% link được truy cập mỗi ngày tạo 80% lượt đọc; giả sử 10 triệu link nóng × 500 byte | khoảng 5 GB, vừa một Redis |

**Kết luận**: ghi ít, đọc nhiều; mỗi lần đọc là tra một khoá. Cache gánh phần lớn lượt đọc; 3 TB sau 5 năm cần tính tới phân mảnh hoặc một kho key-value phân tán, nhưng năm đầu (600 GB) một PostgreSQL với bản sao đọc là đủ.

### 4.3 API và mô hình dữ liệu

```text
POST /api/links                  Header: Idempotency-Key
  body: { "longUrl": "...", "alias": "sale1111"?, "expiresAt": "2026-12-31T23:59:59Z"? }
  201: { "code": "aB3xK9p", "shortUrl": "https://shn.vn/aB3xK9p" }
  409: alias đã được dùng

GET /{code}
  302 Location: <longUrl>        (404 nếu không có, 410 nếu đã hết hạn)

GET /api/links/{code}/stats?from=2026-11-01&to=2026-11-13
  200: { "total": 182340, "daily": [ { "date": "2026-11-11", "clicks": 120004 }, ... ] }
```

```sql
CREATE TABLE links (
    code        varchar(16) PRIMARY KEY,       -- 7 ký tự sinh tự động, alias tự đặt tối đa 16
    long_url    text        NOT NULL,
    owner_id    bigint      NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    expires_at  timestamptz
);

CREATE TABLE link_clicks_daily (
    code   varchar(16) NOT NULL,
    day    date        NOT NULL,
    clicks bigint      NOT NULL,
    PRIMARY KEY (code, day)
);
```

Mẫu truy cập chính: tra `long_url` theo `code` (khoá chính). Bảng thống kê tách riêng, được ghi theo lô bởi job tổng hợp (mục 4.6), không bị cập nhật ở mỗi lượt chuyển hướng.

### 4.4 Đi sâu 1: sinh mã ngắn

Ba phương án:

1. **Băm link dài** (MD5, SHA-256) rồi lấy 7 ký tự base62 đầu. Cùng link cho cùng mã (gộp trùng miễn phí), nhưng hai link khác nhau vẫn có thể trùng 7 ký tự đầu, phải kiểm tra và xử lý; và hai người dùng tạo cùng link dài sẽ dùng chung mã, chung thống kê, thường không mong muốn.
2. **Bộ đếm tăng dần + base62**: không bao giờ trùng, nhưng mã đoán được theo thứ tự (`aB3xK9p` rồi `aB3xK9q`), vi phạm yêu cầu; bộ đếm chung là điểm nghẽn và điểm lỗi đơn lẻ nếu không chia theo dải.
3. **Ngẫu nhiên 7 ký tự base62 + ràng buộc khoá chính**: không đoán được, không cần phối hợp giữa các instance. Xác suất trùng khi đã có 6 tỉ link là `6 × 10^9 / 3,5 × 10^12 ≈ 0,17%` mỗi lần thử: thử lại một lần là gần như chắc chắn thành công.

ShopNow chọn phương án 3:

```java
@Service
public class LinkService {
    private static final char[] ALPHABET =
            "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ".toCharArray();
    private static final int CODE_LENGTH = 7;
    private static final int MAX_ATTEMPTS = 5;

    private final SecureRandom random = new SecureRandom();
    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;

    public String create(String longUrl, long ownerId, Instant expiresAt) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            String code = randomCode();
            int inserted = jdbc.update("""
                    INSERT INTO links(code, long_url, owner_id, expires_at)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT (code) DO NOTHING
                    """, code, longUrl, ownerId, expiresAt == null ? null : Timestamp.from(expiresAt));
            if (inserted == 1) {
                redis.opsForValue().set("link:" + code, longUrl, Duration.ofDays(1));
                return code;
            }
        }
        throw new IllegalStateException("Không sinh được mã sau " + MAX_ATTEMPTS + " lần");
    }

    private String randomCode() {
        char[] buf = new char[CODE_LENGTH];
        for (int i = 0; i < CODE_LENGTH; i++) {
            buf[i] = ALPHABET[random.nextInt(ALPHABET.length)];
        }
        return new String(buf);
    }
}
```

Các điểm quyết định:

1. **`ON CONFLICT DO NOTHING`** trả 0 dòng khi trùng, không ném lỗi và không làm hỏng transaction đang chạy; vòng lặp thử mã khác.
2. **`SecureRandom`** để mã không bị suy ra từ các mã trước (`Random` thường dự đoán được khi biết vài giá trị liên tiếp).
3. **Alias tự đặt** đi cùng bảng, cùng ràng buộc: `INSERT` không có `ON CONFLICT`, trùng thì trả 409.
4. **Giới hạn số lần thử**: cảnh báo khi tỉ lệ thử lại tăng, dấu hiệu không gian mã sắp đầy, lúc đó tăng lên 8 ký tự.

Nếu người phỏng vấn yêu cầu không được phép có vòng thử lại (ví dụ kho lưu không có ràng buộc duy nhất), phương án thay thế là **bộ đếm theo dải**: mỗi instance lấy một dải 10.000 số từ một sequence (`nextval` với bước 10.000), cấp dần trong bộ nhớ, rồi **xáo trộn** số bằng một hoán vị khả nghịch (ví dụ một vòng Feistel nhỏ với khoá bí mật) trước khi mã hoá base62, để mã không lộ thứ tự.

### 4.5 Đi sâu 2: chuyển hướng nhanh và đếm lượt truy cập

Luồng đọc chiếm 99% tải, phải nhanh và không phụ thuộc vào phần thống kê:

```flow
title: Chuyển hướng với cache và đếm lượt truy cập bất đồng bộ
actors: Trình duyệt, RedirectService, Redis, Kafka
Trình duyệt -> RedirectService: GET /aB3xK9p
RedirectService -> Redis: GET link:aB3xK9p | Khoảng 95% lượt đọc trúng cache nhờ dữ liệu rất lệch về link nóng.
Redis --> RedirectService: https://shopnow.vn/sale/1111?utm=sms
RedirectService -> Kafka: gửi ClickEvent{code, ts, referrer} không chờ ack | Gửi bất đồng bộ: Kafka chậm không làm chậm chuyển hướng.
RedirectService --> Trình duyệt: 302 Location: https://shopnow.vn/sale/1111?utm=sms | 302 để mọi lượt đều đi qua server và được đếm.
note Redis: trượt cache: đọc bản sao PostgreSQL theo khoá chính rồi ghi lại cache | Mã không tồn tại: cache giá trị rỗng 60 giây để chặn dò mã.
Kafka -> Kafka: job tổng hợp đếm theo code và phút | Ghi link_clicks_daily theo lô mỗi phút, thay vì UPDATE từng lượt.
```

Các quyết định trên sơ đồ:

- **302 thay vì 301**: 301 là chuyển hướng vĩnh viễn, trình duyệt lưu lại và lần sau không hỏi server nữa: nhanh hơn, tải nhẹ hơn, nhưng mất thống kê và không đổi được đích. Yêu cầu có thống kê nên chọn 302. Nếu không cần thống kê, 301 là lựa chọn rẻ hơn.
- **Không `UPDATE links SET clicks = clicks + 1`** ở mỗi lượt: link khuyến mãi nóng nhận hàng nghìn lượt mỗi giây vào **cùng một dòng**, các transaction xếp hàng chờ khoá dòng. Sự kiện vào Kafka, job tổng hợp cộng dồn trong bộ nhớ theo `(code, phút)` rồi ghi một lệnh `INSERT ... ON CONFLICT (code, day) DO UPDATE SET clicks = link_clicks_daily.clicks + EXCLUDED.clicks` mỗi phút. Thống kê trễ khoảng một phút, đúng yêu cầu.
- **Gửi sự kiện không chặn**: mất một ít sự kiện khi Kafka gặp sự cố được chấp nhận (thống kê không phải tiền); nếu cần chính xác tuyệt đối, ghi vào bộ đệm cục bộ và gửi lại.
- **Link hết hạn**: lưu `expires_at` cùng giá trị cache (hoặc đặt TTL cache không vượt quá thời điểm hết hạn) để không chuyển hướng link đã hết hạn từ cache.

### 4.6 Đi sâu 3: mở rộng lưu trữ và chống lỗi

- **Năm đầu**: một PostgreSQL chính và hai bản sao đọc; dịch vụ chuyển hướng đọc từ bản sao khi trượt cache. Link vừa tạo đã được ghi sẵn vào cache (mục 3.4), nên độ trễ sao chép không làm hỏng yêu cầu "dùng được ngay".
- **Khi vượt 1–2 TB**: phân mảnh theo `hash(code)`, vì mọi truy vấn chính đều có `code`. Với mã ngẫu nhiên, dữ liệu phân bố đều tự nhiên. Có thể dùng consistent hashing hoặc số shard cố định lớn (ví dụ 256 shard logic ánh xạ lên vài node vật lý) để thêm node chỉ cần chuyển shard (bài [Consistent hashing](system-design-consistent-hashing)). Một lựa chọn khác là kho key-value phân tán (DynamoDB, Cassandra) vì mẫu truy cập chỉ là tra theo khoá.
- **Cache chết**: 12.000 lượt đọc mỗi giây dồn xuống database. Chạy Redis có bản sao và tự chuyển đổi; thêm cache cục bộ trong mỗi instance (Caffeine, vài trăm nghìn link nóng nhất, TTL 1 phút) để lớp cache thứ nhất vẫn gánh phần lớn tải.
- **Sẵn sàng 99,99%**: dịch vụ chuyển hướng chạy ở nhiều vùng, mỗi vùng có cache và bản sao đọc riêng; tạo link chỉ ở vùng chính (ghi ít, chấp nhận kém sẵn sàng hơn). Đây là lựa chọn AP cho luồng đọc, CP cho luồng ghi (bài [CAP và các mô hình nhất quán](system-design-consistency-cap)).

### 4.7 Tóm tắt lời giải trên bảng

Ở phút thứ 40, bảng nên có: danh sách yêu cầu đã chốt; bảng ước lượng và kết luận "đọc nhiều"; ba endpoint; bảng `links`; sơ đồ hai luồng ghi và đọc; phương án sinh mã đã chọn và hai phương án bị loại; lý do chọn 302 và đếm bất đồng bộ; kế hoạch mở rộng. Dành hai phút cuối tóm tắt lại các quyết định và trade-off chính, rồi hỏi người phỏng vấn muốn đào thêm chỗ nào.

## 5. Bẫy thường gặp của ứng viên

### 5.1 Nhảy vào giải pháp trước khi hiểu bài toán

- **Triệu chứng:** sơ đồ đầy công nghệ nhưng không trả lời được hệ thống phục vụ bao nhiêu người, chịu được trễ bao nhiêu.
- **Nguyên nhân:** lo hết giờ, muốn thể hiện biết nhiều công nghệ.
- **Cách sửa:** luôn dành 5 phút đầu cho yêu cầu và giả định; viết chúng lên bảng.

### 5.2 Ước lượng mà không dùng kết quả

- **Triệu chứng:** tính ra 4.000 QPS rồi vẫn đề xuất sharding 20 node "cho chắc".
- **Nguyên nhân:** coi ước lượng là thủ tục.
- **Cách sửa:** sau mỗi con số, nói thành lời nó dẫn tới quyết định gì.

### 5.3 Nêu công nghệ thay cho cơ chế

- **Triệu chứng:** "dùng Kafka để đảm bảo không mất dữ liệu", "dùng Cassandra vì scale tốt", không giải thích được bằng cách nào.
- **Nguyên nhân:** học tên công nghệ, không học cơ chế.
- **Cách sửa:** với mỗi thành phần, nói được nó giải quyết vấn đề gì bằng cơ chế nào, và cái giá phải trả.

### 5.4 Thiết kế quá phức tạp ngay từ đầu

- **Triệu chứng:** microservice, multi-region, event sourcing cho một hệ thống 40 lần ghi mỗi giây.
- **Cách sửa:** thiết kế đơn giản nhất đáp ứng yêu cầu trước, phần mở rộng để bước 6, kèm điều kiện kích hoạt ("khi vượt 2 TB thì...").

:::pitfall Không chừa thời gian cho đi sâu
Dành 25 phút cho yêu cầu và sơ đồ tổng thể thì chỉ còn 10 phút cho phần người phỏng vấn chấm nhiều nhất ở cấp Senior. Đặt mốc: phút thứ 20 phải bắt đầu đi sâu.
:::

## 6. Trade-off, so sánh và khi nào không dùng

So sánh các phương án sinh mã ở mục 4.4:

| Tiêu chí | Băm link dài | Bộ đếm theo dải + base62 | Ngẫu nhiên + ràng buộc duy nhất |
|---|---|---|---|
| Trùng mã | Có thể, phải xử lý | Không bao giờ | Hiếm, thử lại |
| Đoán được | Không (nếu biết link dài thì tính ra mã) | Có, trừ khi xáo trộn | Không |
| Phối hợp giữa instance | Không | Cần nguồn cấp dải | Không |
| Gộp link trùng | Tự nhiên | Phải tra thêm | Phải tra thêm |
| Phụ thuộc kho lưu | Cần kiểm tra trùng | Không cần ràng buộc duy nhất | Cần ràng buộc duy nhất |

Và hai lựa chọn chuyển hướng:

| | 301 | 302 / 307 |
|---|---|---|
| Trình duyệt lưu lại | Có | Không |
| Tải server | Thấp | Mọi lượt đều tới server |
| Thống kê, đổi đích | Không | Có |

Quy trình 6 bước cũng có lúc không hợp: đề thiết kế một thành phần hẹp (rate limiter, bộ đếm phân tán) hay đề "hãy cải thiện hệ thống hiện tại của bạn" cần rút ngắn bước tổng thể và dành thời gian cho phân tích sâu.

## 7. Vận hành production

Khi dịch vụ rút gọn URL chạy thật, những việc mà buổi phỏng vấn ít nhắc tới lại chiếm nhiều công sức:

- **Chống lạm dụng**: link rút gọn hay bị dùng để che link lừa đảo. Kiểm tra link đích với danh sách độc hại khi tạo và định kỳ quét lại; giới hạn tần suất tạo link theo tài khoản (bài [Distributed rate limiter](distributed-rate-limiter)); cơ chế báo cáo và vô hiệu hoá link.
- **SLO cho luồng chuyển hướng**: tỉ lệ chuyển hướng thành công dưới 50 ms, cảnh báo theo burn rate; luồng tạo link có SLO riêng, lỏng hơn.
- **Dọn link hết hạn**: job xoá theo lô theo `expires_at`, chạy giờ thấp điểm; xoá cả trong cache.
- **Theo dõi không gian mã**: tỉ lệ thử lại khi sinh mã; khi vượt ngưỡng thì tăng độ dài mã.
- **Phục hồi thảm hoạ**: bản sao ở vùng khác, sao lưu định kỳ và diễn tập khôi phục; mất bảng `links` là mất mọi link đã gửi trong SMS.
- **Không cho đổi đích tuỳ tiện**: đổi long_url của link đã phát tán là đường tấn công phổ biến; ghi nhật ký kiểm toán mọi thay đổi.

## 8. Góc phỏng vấn

:::interview "Thiết kế dịch vụ rút gọn URL."
Chốt yêu cầu (tạo, chuyển hướng, alias, hết hạn, thống kê trễ được; 100 triệu link mỗi tháng, đọc ghi 100:1, mã không đoán được), ước lượng (40 ghi và 4.000 đọc mỗi giây, đỉnh 12.000; 3 TB sau 5 năm; 7 ký tự base62), API và bảng `links` khoá theo `code`. Sinh mã ngẫu nhiên bằng `SecureRandom` + ràng buộc khoá chính và thử lại (hoặc bộ đếm theo dải có xáo trộn). Chuyển hướng qua cache, 302 để có thống kê, sự kiện click qua Kafka và tổng hợp theo lô thay vì `UPDATE` từng lượt. Mở rộng: bản sao đọc, phân mảnh theo `hash(code)`, cache cục bộ, nhiều vùng cho luồng đọc.
:::

:::interview "Trong 45 phút phỏng vấn system design, bạn đi qua những bước nào?"
Sáu bước: làm rõ yêu cầu chức năng, phi chức năng và phạm vi (5 phút); ước lượng QPS, dung lượng và rút ra kết luận (5 phút); API và mô hình dữ liệu theo mẫu truy cập (5 phút); thiết kế tổng thể đơn giản nhất chạy được, đi qua từng luồng (10 phút); đi sâu 2–3 chỗ khó với phương án, trade-off và cơ chế (15 phút); điểm lỗi, mở rộng, vận hành (5 phút). Suốt buổi nói to suy nghĩ, viết giả định lên bảng và kiểm tra hướng đi với người phỏng vấn.
:::

## Key takeaways

- Người phỏng vấn chấm quá trình: làm rõ bài toán, dùng con số, nêu trade-off, đi sâu đúng chỗ khó.
- Sáu bước: yêu cầu, ước lượng, API và dữ liệu, tổng thể, đi sâu, điểm nghẽn; phút thứ 20 phải bắt đầu đi sâu.
- Mỗi con số ước lượng phải dẫn tới một quyết định thiết kế, nói thành lời.
- URL shortener: mã ngẫu nhiên 7 ký tự + ràng buộc duy nhất, cache cho luồng đọc, 302 và đếm lượt truy cập bất đồng bộ theo lô.
- Thiết kế đơn giản nhất chạy được trước; phần mở rộng kèm điều kiện kích hoạt cụ thể.
