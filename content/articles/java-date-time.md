---
id: art-java-date-time
slug: java-date-time
title: "Ngày giờ trong Java: Instant, LocalDateTime, ZonedDateTime và múi giờ"
summary: "Chọn đúng kiểu của java.time cho thời điểm, ngày lịch và lịch hẹn; tính ngày theo giờ Việt Nam khi server chạy UTC; lưu xuống database, gửi qua JSON và viết test không phụ thuộc đồng hồ."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 34
tags: [java-time, instant, zoneddatetime, timezone, clock, datetimeformatter]
updatedAt: 2026-11-28
relatedQuestions: [q-java-38, q-java-39]
relatedArticles: [java-types-and-values, java-core-essentials]
---

Lỗi ngày giờ là loại lỗi khó chịu nhất trong backend: code chạy đúng trên máy bạn, sai trên server; đúng 17 tiếng mỗi ngày, sai 7 tiếng còn lại; đúng 11 tháng, sai đúng tháng có ngày 31. Nguyên nhân gần như luôn là dùng sai kiểu để biểu diễn thời gian, hoặc để múi giờ mặc định của máy quyết định thay bạn. Bài này giới thiệu gói `java.time` (Java 8+) và các quy tắc giúp code ngày giờ chạy đúng ở mọi nơi.

## 1. Tổng quan: java.time là gì và tại sao cần

Mục này trả lời: thời gian trong phần mềm có những "loại" nào, Java biểu diễn từng loại bằng kiểu gì, và vì sao `Date` cũ gây ra nhiều lỗi đến vậy.

### 1.1 Vấn đề cần giải quyết

Ba lỗi trong cùng một tháng ở **ShopNow**, tất cả liên quan tới ngày giờ:

- **Báo cáo doanh thu ngày lệch.** Đơn đặt lúc 6 giờ 30 sáng ngày 28/11 (giờ Việt Nam) bị tính vào doanh thu ngày 27/11. Service chạy trong container có múi giờ UTC, nên `LocalDate.now()` trên server chậm hơn Việt Nam 7 tiếng.
- **Flash sale mở sớm.** Admin nhập "bắt đầu 20:00 ngày 11/11". Hệ thống lưu `20:00` dưới dạng UTC, tức 3 giờ sáng ngày 12/11 giờ Việt Nam... hoặc ngược lại, tuỳ server nào đọc. Khách thấy sale mở lúc 13:00.
- **Gói thành viên hết hạn sai.** Khách mua gói 1 tháng ngày 31/01, hệ thống cộng 30 ngày, gói hết hạn ngày 02/03 thay vì cuối tháng 2. Một bạn sửa thành "cộng 1 tháng", lại có khách hỏi vì sao gói mua 31/01 hết hạn 28/02 còn gói mua 28/01 cũng hết hạn 28/02.

Cả ba lỗi đều có chung nguồn gốc: **không phân biệt "thời điểm" với "giờ trên đồng hồ treo tường"**, và để múi giờ của máy chủ quyết định ngầm.

### 1.2 `java.time` là gì

**`java.time`** là bộ API ngày giờ có từ Java 8 (dựa trên đặc tả JSR-310, thiết kế bởi tác giả thư viện Joda-Time). Nó thay thế `java.util.Date`, `Calendar` và `SimpleDateFormat`. Mọi class trong gói đều **bất biến** (immutable) và **an toàn đa luồng**.

Ý tưởng cốt lõi của `java.time`: thời gian trong phần mềm có **hai loại khác hẳn nhau**, và mỗi loại có kiểu riêng.

1. **Thời điểm** (instant): một khoảnh khắc duy nhất trên dòng thời gian của cả thế giới. "Đơn hàng #42 được tạo" xảy ra tại **một** khoảnh khắc, dù người ở Hà Nội nhìn đồng hồ thấy 13:00 còn người ở London thấy 06:00. Kiểu tương ứng: `Instant`.
2. **Giờ trên đồng hồ treo tường** (local date-time): ngày và giờ **như con người đọc**, chưa gắn với nơi nào. "Sinh nhật 15/03", "cửa hàng mở cửa 8:00" là các giá trị loại này. Kiểu tương ứng: `LocalDate`, `LocalTime`, `LocalDateTime`.

Cầu nối giữa hai loại là **múi giờ** (`ZoneId`): "20:00 ngày 11/11 **tại Việt Nam**" mới xác định được một thời điểm. Kiểu gộp cả ba: `ZonedDateTime`.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một trận bóng đá được truyền hình trực tiếp toàn cầu. Tiếng còi khai cuộc vang lên tại **một** khoảnh khắc (đó là `Instant`). Lịch phát sóng ở mỗi nước in một giờ khác nhau: 02:00 ở Việt Nam, 20:00 ở London (đó là `LocalDateTime` kèm múi giờ). Một tờ lịch chỉ ghi "02:00" mà không ghi nước nào thì vô dụng: bạn không biết phải bật TV lúc nào.

Phép so sánh này đúng ở điểm "một khoảnh khắc, nhiều cách đọc". Nó bỏ qua một chi tiết: múi giờ không cố định. Một nước có thể đổi giờ theo mùa (giờ mùa hè) hoặc đổi luật giờ, và `java.time` cập nhật các quy tắc đó qua cơ sở dữ liệu múi giờ đi kèm JDK.

**Vị trí trong hệ thống.** Thời gian đi qua nhiều tầng, mỗi tầng một dạng biểu diễn:

```text
 App mobile        API (JSON)                Service            PostgreSQL
 giờ máy khách ─▶ "2026-11-28T13:00:00+07:00" ─▶ Instant ─▶ timestamptz (UTC)
                                                   │
                     Báo cáo / hiển thị  ◀─────────┘ đổi sang Asia/Ho_Chi_Minh
```

Quy tắc chung: **lưu và tính toán bằng thời điểm, chỉ đổi sang giờ địa phương ở rìa hệ thống** (lúc nhận đầu vào, lúc hiển thị, lúc tính ranh giới "một ngày" cho báo cáo).

### 1.3 Dùng để làm gì

- **Ghi nhận sự kiện:** thời điểm tạo đơn, thanh toán, đăng nhập. Dùng `Instant`.
- **Ngày lịch không có giờ:** ngày sinh, ngày lễ, ngày hiệu lực của bảng giá. Dùng `LocalDate`.
- **Lịch hẹn theo giờ địa phương:** flash sale 20:00 giờ Việt Nam, giờ mở cửa kho. Dùng `LocalDateTime` + `ZoneId`, hoặc `ZonedDateTime`.
- **Khoảng thời gian:** mã giảm giá hết hạn sau 15 phút (`Duration`), gói thành viên 1 tháng (`Period`).
- **Báo cáo theo ngày, theo tháng:** tính ranh giới ngày theo múi giờ của doanh nghiệp, rồi đổi sang thời điểm để truy vấn.

### 1.4 Vì sao chọn `java.time` (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| `java.util.Date`, `Calendar` | Có từ Java 1.0, thư viện cũ còn dùng | Mutable, tháng đếm từ 0, `Date` thực chất là thời điểm nhưng `toString` in theo múi giờ máy | Chỉ khi buộc phải tương tác với API cũ |
| `long` epoch millis | Gọn, dễ lưu, dễ so sánh | Không rõ đơn vị (giây hay mili-giây?), không tự đổi múi giờ, không có phép cộng tháng | Giao thức nhị phân, metric |
| **`java.time`** | Bất biến, tách rõ thời điểm/giờ địa phương/khoảng, có quy tắc múi giờ, API dễ đọc | Nhiều kiểu, phải chọn đúng | Mặc định cho mọi code mới |

**Khi nào không cần `java.time` đầy đủ:**

- **Đo thời gian thực thi một đoạn code** (benchmark, timeout nội bộ): dùng `System.nanoTime()`. Nó đo khoảng trôi qua bằng đồng hồ đơn điệu, không bị ảnh hưởng khi giờ hệ thống bị chỉnh; `Instant.now()` thì có thể nhảy lùi khi NTP đồng bộ lại đồng hồ.
- **Giá trị chỉ dùng để máy so sánh và không bao giờ hiển thị**, ví dụ thời điểm hết hạn trong token JWT: chuẩn quy định dạng số giây epoch (`exp`), giữ nguyên dạng số ở biên giới đó và đổi sang `Instant` khi vào code.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kiểu dữ liệu trong Java](java-types-and-values) (giá trị bất biến, `long`).

- **Mục 2**: bảng các kiểu chính và thuật ngữ múi giờ.
- **Mục 3**: `Instant` được lưu thế nào, đổi giữa thời điểm và giờ địa phương ra sao, giờ mùa hè gây ra điều gì, `Duration` khác `Period` thế nào, format và parse hoạt động ra sao.
- **Mục 4**: sửa ba lỗi của ShopNow, lưu xuống database, gửi qua JSON, viết test với `Clock`.
- **Mục 5–6**: bẫy kinh điển và bảng chọn kiểu.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn chọn đúng kiểu cho từng loại dữ liệu thời gian, tính được "hôm nay" theo giờ Việt Nam trên server UTC, và viết được test cho logic hết hạn.

## 2. Khái niệm nền và thuật ngữ

Mục này cho bạn một bảng tra các kiểu trong `java.time` và các thuật ngữ về múi giờ dùng xuyên suốt bài.

| Kiểu | Chứa gì | Ví dụ in ra | Dùng cho |
|---|---|---|---|
| `Instant` | Thời điểm trên dòng thời gian UTC, độ chính xác nano giây | `2026-11-28T06:00:00Z` | Sự kiện, log, lưu trữ |
| `LocalDate` | Ngày lịch, không giờ, không múi giờ | `2026-11-28` | Ngày sinh, ngày lễ |
| `LocalTime` | Giờ trong ngày, không ngày | `20:00` | Giờ mở cửa |
| `LocalDateTime` | Ngày + giờ, **không** múi giờ | `2026-11-11T20:00` | Giờ do người nhập, chưa biết ở đâu |
| `ZonedDateTime` | Ngày + giờ + `ZoneId` (có quy tắc giờ mùa hè) | `2026-11-11T20:00+07:00[Asia/Ho_Chi_Minh]` | Lịch hẹn theo địa phương |
| `OffsetDateTime` | Ngày + giờ + độ lệch cố định so với UTC | `2026-11-11T20:00+07:00` | Trao đổi qua API, JDBC |
| `Duration` | Khoảng thời gian tính bằng giây và nano giây | `PT15M` (15 phút) | Timeout, hạn mã OTP |
| `Period` | Khoảng tính bằng năm, tháng, ngày | `P1M` (1 tháng) | Gói thành viên, kỳ hạn |

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **UTC** | Giờ chuẩn quốc tế, mốc chung để quy đổi mọi múi giờ | `Z` ở cuối chuỗi nghĩa là UTC |
| **Offset** | Độ lệch so với UTC tại một thời điểm | Việt Nam là `+07:00` |
| **Time zone** (`ZoneId`) | Một vùng địa lý với **lịch sử và quy tắc** offset của nó | `Asia/Ho_Chi_Minh`, `Europe/Berlin` |
| **DST** (Daylight Saving Time) | Giờ mùa hè: một số nước vặn đồng hồ nhanh 1 giờ vào mùa hè | Mỹ, châu Âu; Việt Nam không có |
| **Epoch** | Mốc 00:00:00 UTC ngày 01/01/1970; `Instant` đếm thời gian từ mốc này | `Instant.ofEpochSecond(0)` |
| **ISO-8601** | Chuẩn quốc tế viết ngày giờ dạng chuỗi | `2026-11-28T13:00:00+07:00` |
| **tzdb** | Cơ sở dữ liệu múi giờ IANA, đi kèm JDK, cập nhật khi các nước đổi luật | Phiên bản như `2025b` |

Khác biệt giữa **offset** và **time zone** rất quan trọng: offset chỉ là một con số (`+07:00`), còn time zone là cả một bộ luật ("Berlin dùng `+01:00` vào mùa đông và `+02:00` vào mùa hè, đổi vào Chủ nhật cuối tháng 3 và cuối tháng 10"). Một time zone có thể có nhiều offset ở các thời điểm khác nhau.

**Mô hình tư duy: hai trục và một cây cầu.**

```text
  Trục máy móc (tuyệt đối)          Trục con người (tương đối)
  ┌──────────────────────┐          ┌───────────────────────────┐
  │ Instant              │          │ LocalDate / LocalDateTime │
  │ "giây thứ N từ 1970" │          │ "20:00 ngày 11/11"        │
  └──────────┬───────────┘          └─────────────┬─────────────┘
             │        ZoneId (Asia/Ho_Chi_Minh)   │
             └─────────▶  ZonedDateTime  ◀────────┘
                 instant.atZone(zone)   ldt.atZone(zone)
```

Mọi phép đổi giữa hai trục **bắt buộc** phải đi qua một `ZoneId`. Khi bạn không truyền zone, Java lấy múi giờ mặc định của máy, và đó là nơi mọi lỗi ở mục 1.1 bắt đầu.

## 3. Cơ chế hoạt động

Mục này đi qua năm cơ chế: `Instant` lưu gì, đổi qua lại giữa hai trục thế nào, giờ mùa hè tạo ra giờ "không tồn tại" và giờ "lặp lại" ra sao, `Duration` và `Period` cộng khác nhau thế nào, và format/parse hoạt động ra sao.

### 3.1 `Instant` và đồng hồ hệ thống

Bên trong, `Instant` chỉ có hai field: số **giây** từ epoch (`long`) và phần **nano giây** lẻ (`int`, từ 0 đến 999.999.999). Không có múi giờ, không có lịch. Đó là lý do `Instant` là kiểu an toàn nhất để lưu và so sánh: hai `Instant` bằng nhau khi và chỉ khi là cùng một khoảnh khắc.

Khi gọi `Instant.now()`, các bước diễn ra:

1. `Instant.now()` gọi `Clock.systemUTC().instant()`.
2. Đồng hồ hệ thống hỏi hệ điều hành thời gian hiện tại. Từ Java 9, độ phân giải có thể tới micro giây trên Linux (Java 8 chỉ tới mili giây), tuỳ hệ điều hành.
3. Kết quả được đóng gói thành `Instant` bất biến.

Hai hệ quả từ việc dựa vào đồng hồ hệ thống:

- **Đồng hồ có thể nhảy.** Khi NTP chỉnh giờ máy, `Instant.now()` có thể lùi lại vài mili giây. Đừng dùng hiệu hai lần `Instant.now()` để đo hiệu năng; dùng `System.nanoTime()`.
- **Code gọi thẳng `Instant.now()` khó test.** Logic "mã giảm giá hết hạn chưa" phụ thuộc vào lúc test chạy. Giải pháp là truyền vào một `Clock` (mục 4.5): `Instant.now(clock)`, `LocalDate.now(clock)`.

**`java.util.Date` cũ cũng là một thời điểm.** Bên trong `Date` chỉ là một `long` mili giây từ epoch, giống `Instant` thô sơ. Gây nhầm lẫn là `Date.toString()` in theo múi giờ mặc định của máy (`Sat Nov 28 13:00:00 ICT 2026`), khiến người đọc tưởng `Date` "có múi giờ". Đổi qua lại: `date.toInstant()` và `Date.from(instant)`.

**Hệ quả thực tế:** mọi thời điểm sự kiện trong domain (tạo đơn, thanh toán, giao hàng) nên là `Instant`. Kiểu này không có gì để hiểu sai.

### 3.2 Đổi giữa thời điểm và giờ địa phương

Đây là cơ chế đứng sau hai lỗi đầu ở mục 1.1. Có hai chiều đổi.

**Chiều 1: từ thời điểm sang giờ địa phương** (`instant.atZone(zone)`), dùng khi hiển thị hoặc khi cần biết "đơn này thuộc ngày nào":

1. Java tra bộ quy tắc (`ZoneRules`) của zone trong tzdb.
2. Với một thời điểm cho trước, **luôn có đúng một** offset hợp lệ. Ví dụ `Asia/Ho_Chi_Minh` hiện luôn là `+07:00`.
3. Cộng offset vào thời điểm để ra ngày giờ địa phương: `2026-11-27T23:30:00Z` cộng 7 giờ là `2026-11-28T06:30`.
4. Kết quả là `ZonedDateTime`; lấy `.toLocalDate()` để biết ngày, ở đây là **28/11**.

Chiều này không bao giờ mơ hồ. Đơn đặt lúc 23:30 UTC ngày 27/11 thuộc ngày 28/11 theo giờ Việt Nam, và thuộc ngày 27/11 theo giờ London. "Đơn thuộc ngày nào" là câu hỏi **phải kèm múi giờ** mới có câu trả lời.

**Chiều 2: từ giờ địa phương sang thời điểm** (`localDateTime.atZone(zone)`), dùng khi admin nhập giờ:

1. Java tra quy tắc của zone để tìm offset của giờ địa phương đó.
2. **Trường hợp thường**: có đúng một offset (Việt Nam luôn như vậy). `20:00 ngày 11/11` tại `Asia/Ho_Chi_Minh` là `13:00:00Z`.
3. **Trường hợp biên**: ở zone có giờ mùa hè, một giờ địa phương có thể **không tồn tại** hoặc **xuất hiện hai lần** (mục 3.3). Java có quy tắc mặc định cho cả hai.
4. Kết quả là `ZonedDateTime`; `.toInstant()` cho thời điểm để lưu.

**Múi giờ mặc định ở đâu ra.** Các method không nhận zone như `LocalDate.now()`, `LocalDateTime.now()`, `ZoneId.systemDefault()` đều dùng múi giờ mặc định của JVM, được xác định lúc JVM khởi động:

1. Nếu có tham số `-Duser.timezone=...`, dùng giá trị đó.
2. Nếu không, đọc từ hệ điều hành: biến môi trường `TZ`, rồi tới cấu hình hệ thống (`/etc/localtime` trên Linux).
3. Image container tối giản thường không cấu hình gì, nên mặc định là **UTC**.

Đó chính là lỗi báo cáo của ShopNow: trên laptop của lập trình viên, mặc định là `Asia/Ho_Chi_Minh`; trong container, mặc định là UTC. Cùng code `LocalDate.now()`, hai kết quả khác nhau suốt 7 tiếng mỗi ngày (từ 0:00 tới 7:00 sáng giờ Việt Nam).

Sơ đồ dưới đây theo giờ bắt đầu flash sale mà admin nhập, qua cả hai chiều đổi: từ giờ trên đồng hồ sang thời điểm khi lưu, và từ thời điểm về giờ địa phương khi hiển thị cho khách ở hai nơi khác nhau.

```flow
title: Giờ flash sale đi qua hai chiều đổi
actors: Admin (Hà Nội), FlashSaleService, PostgreSQL, App khách
Admin (Hà Nội) -> FlashSaleService: startsAtLocal = 2026-11-11T20:00, zone = Asia/Ho_Chi_Minh | Giờ trên đồng hồ, kèm rõ múi giờ của người nhập.
FlashSaleService -> FlashSaleService: atZone(zone).toInstant() = 13:00:00Z | Chiều 2: giờ địa phương sang thời điểm. Việt Nam luôn +07:00 nên không mơ hồ.
FlashSaleService -> PostgreSQL: INSERT starts_at (timestamptz) = 13:00Z | Lưu thời điểm, không lưu "20:00" trần.
App khách -> FlashSaleService: GET /flash-sales/11-11 | Khách ở Việt Nam và khách ở Sydney cùng mở app.
FlashSaleService -> PostgreSQL: SELECT starts_at
PostgreSQL --> FlashSaleService: 2026-11-11T13:00:00Z
FlashSaleService --> App khách: "startsAt": "2026-11-11T13:00:00Z" | API trả thời điểm, app tự đổi theo múi giờ của máy khách.
App khách -> App khách: hiển thị 20:00 (Hà Nội) / 00:00 ngày 12/11 (Sydney) | Chiều 1: thời điểm sang giờ địa phương, luôn có đúng một kết quả.
note: Nếu service gọi LocalDateTime.now() trong container UTC để so với 20:00 trần, sale sẽ mở lúc 03:00 sáng 12/11 giờ Việt Nam.
```

Mọi phép đổi trong sơ đồ đều có `ZoneId` tường minh; chỗ duy nhất có thể sai là dòng ghi chú cuối, nơi múi giờ mặc định của máy chủ được dùng ngầm.

**Hệ quả thực tế:** không gọi method nào dựa vào múi giờ mặc định trong code nghiệp vụ. Khai báo múi giờ của doanh nghiệp một lần (`ZoneId.of("Asia/Ho_Chi_Minh")`) và truyền nó vào mọi phép đổi.

### 3.3 Giờ mùa hè: giờ không tồn tại và giờ lặp lại

Việt Nam không dùng giờ mùa hè, nhưng ShopNow có khách và đối tác ở Mỹ, châu Âu, Úc. Ở các zone đó, mỗi năm có hai ngày đặc biệt. Lấy `America/New_York` năm 2026 làm ví dụ (đã chạy thử trên JDK 21):

| Ngày | Chuyện gì xảy ra | Giờ địa phương bị ảnh hưởng | Java xử lý mặc định |
|---|---|---|---|
| 08/03/2026 (chuyển sang giờ mùa hè) | 2:00 sáng đồng hồ nhảy thẳng lên 3:00, offset từ `-05:00` thành `-04:00` | 2:00–2:59 **không tồn tại** (gap) | Đẩy tới sau khoảng trống: `02:30` thành `03:30-04:00` |
| 01/11/2026 (về giờ chuẩn) | 2:00 sáng đồng hồ lùi về 1:00 | 1:00–1:59 **xuất hiện hai lần** (overlap) | Chọn offset sớm hơn (`-04:00`); `withLaterOffsetAtOverlap()` chọn lần sau (`-05:00`) |

Cơ chế khi gọi `ZonedDateTime.of(2026, 3, 8, 2, 30, 0, 0, newYork)`:

1. Java tra quy tắc và thấy `02:30` nằm trong một **gap** dài 1 giờ.
2. Thay vì ném exception, nó dịch giờ địa phương về phía sau đúng bằng độ dài gap: `03:30`.
3. Kết quả: `2026-03-08T03:30-04:00[America/New_York]`.

Trong ngày chuyển giờ, "một ngày" ở New York chỉ dài **23 giờ** (tháng 3) hoặc **25 giờ** (tháng 11). Đây là lý do có hai kiểu khoảng thời gian khác nhau ở mục 3.4.

Quy tắc múi giờ cũng thay đổi theo chính sách của mỗi nước. JDK mang theo một bản tzdb; khi một nước đổi luật mà JDK của bạn cũ, giờ tính ra sẽ sai. Cập nhật JDK thường xuyên (hoặc dùng công cụ `tzupdater` của Oracle) là cách giữ tzdb mới.

**Hệ quả thực tế:** với zone có giờ mùa hè, không giả định một ngày có 24 giờ, và không lưu lịch hẹn tương lai dưới dạng `Instant` nếu luật giờ có thể đổi trước ngày đó (mục 4.2 bàn cách lưu).

### 3.4 `Duration` khác `Period` thế nào

Cả hai đều là "khoảng thời gian", nhưng đo theo hai trục khác nhau ở mục 2:

- **`Duration`** đo theo **trục máy móc**: một số giây và nano giây cố định. `Duration.ofDays(1)` luôn là đúng 86.400 giây.
- **`Period`** đo theo **trục con người**: số năm, tháng, ngày trên lịch. `Period.ofDays(1)` là "cùng giờ vào ngày hôm sau", có thể dài 23, 24 hoặc 25 giờ.

Ví dụ đã chạy thử, bắt đầu từ `2026-03-07T09:00` tại New York, trước ngày chuyển giờ:

| Phép cộng | Kết quả | Giải thích |
|---|---|---|
| `plus(Period.ofDays(1))` | `2026-03-08T09:00-04:00` | Giữ nguyên giờ đồng hồ 09:00; thực tế chỉ trôi qua 23 giờ |
| `plus(Duration.ofDays(1))` | `2026-03-08T10:00-04:00` | Trôi qua đúng 24 giờ; đồng hồ đã nhảy nên thành 10:00 |

**Cộng tháng với ngày cuối tháng.** `Period.ofMonths(1)` cộng vào tháng, giữ nguyên ngày nếu có thể; nếu tháng mới không có ngày đó, lấy **ngày cuối tháng**:

| Phép tính | Kết quả |
|---|---|
| `LocalDate.of(2026, 1, 31).plusMonths(1)` | `2026-02-28` |
| `LocalDate.of(2028, 1, 31).plusMonths(1)` | `2028-02-29` (năm nhuận) |
| `LocalDate.of(2026, 1, 31).plusMonths(1).plusMonths(1)` | `2026-03-28` (không quay về 31) |

Dòng cuối là bẫy tinh vi: cộng từng tháng một khác với cộng hai tháng một lần (`plusMonths(2)` cho `2026-03-31`). Muốn kỳ hạn thứ `n` luôn đúng, hãy tính từ **ngày gốc**: `start.plusMonths(n)`, không cộng dồn từ kỳ trước.

`Instant` chỉ cộng được `Duration` (và các đơn vị cố định như giây, phút, giờ, ngày-24-giờ). `instant.plus(Period.ofMonths(1))` ném `UnsupportedTemporalTypeException`, vì không có lịch thì không biết "một tháng" dài bao nhiêu.

**Hệ quả thực tế:** hạn tính theo đồng hồ (OTP 5 phút, giữ hàng trong giỏ 15 phút, timeout) dùng `Duration` trên `Instant`. Hạn tính theo lịch (gói 1 tháng, kỳ thanh toán hằng tháng, "hết hạn cuối ngày") dùng `Period` trên `LocalDate` hoặc `ZonedDateTime`, kèm quy tắc nghiệp vụ rõ ràng cho ngày cuối tháng.

### 3.5 Format và parse

`DateTimeFormatter` đổi giữa đối tượng ngày giờ và chuỗi. Khác với `SimpleDateFormat` cũ (mutable, **không** an toàn đa luồng), `DateTimeFormatter` bất biến, dùng chung bằng một hằng số `static final` được.

Khi gọi `LocalDate.parse("2026-11-28", formatter)`, các bước diễn ra:

1. **Phân tích chuỗi** theo mẫu (pattern), tách ra các trường: năm, tháng, ngày...
2. **Giải quyết** (resolve) các trường thành một ngày hợp lệ theo **resolver style**:
   - `STRICT`: trường không hợp lệ thì ném exception.
   - `SMART` (mặc định cho formatter tạo bằng `ofPattern`): sửa "hợp lý" một số giá trị. Ví dụ ngày `30/02` bị đổi thành ngày cuối tháng 2 **mà không báo lỗi**.
   - `LENIENT`: cho phép tràn, ví dụ `32/01` thành `01/02`.
3. **Tạo đối tượng** kết quả. Nếu thiếu trường bắt buộc (parse `LocalDateTime` từ chuỗi không có giờ), ném `DateTimeParseException`.

Các formatter dựng sẵn như `DateTimeFormatter.ISO_LOCAL_DATE` (dùng khi gọi `LocalDate.parse(s)` không tham số) dùng `STRICT`. Đã chạy thử: `LocalDate.parse("2026-02-30")` ném lỗi "Invalid date 'FEBRUARY 30'", còn `LocalDate.parse("2026-02-30", DateTimeFormatter.ofPattern("yyyy-MM-dd"))` trả về `2026-02-28`.

**Ký tự mẫu dễ nhầm:**

| Ký tự | Nghĩa | Bẫy |
|---|---|---|
| `yyyy` | Năm theo kỷ nguyên (year-of-era) | Đi với `STRICT` phải kèm kỷ nguyên `G`; dùng `uuuu` để tránh |
| `uuuu` | Năm (proleptic year) | An toàn nhất cho năm |
| `YYYY` | Năm theo **tuần** (week-based year) | Ngày 29/12/2026 in ra `2027` |
| `MM` / `mm` | Tháng / **phút** | Nhầm là sai cả giá trị |
| `HH` / `hh` | Giờ 0–23 / giờ 1–12 | `hh` không có `a` (AM/PM) thì 13:00 in ra `01` |
| `dd` / `DD` | Ngày trong tháng / ngày trong năm | `DD` ngày 28/11 in ra `332` |

**Hệ quả thực tế:** với dữ liệu trao đổi giữa hệ thống, dùng định dạng ISO-8601 và formatter dựng sẵn (vừa chuẩn vừa `STRICT`). Chỉ tự viết pattern cho hiển thị, và khi parse đầu vào của người dùng thì dùng `uuuu` kèm `.withResolverStyle(ResolverStyle.STRICT)`.

## 4. Sử dụng trong thực tế

Mục này sửa ba lỗi của ShopNow ở mục 1.1, rồi đi qua cách lưu xuống database, gửi qua JSON và viết test. Code dùng Java 21, Spring Boot 3.x, PostgreSQL.

### 4.1 Báo cáo doanh thu theo ngày Việt Nam trên server UTC

Bối cảnh: lỗi thứ nhất. Báo cáo "doanh thu ngày 28/11" phải gồm mọi đơn tạo từ 0:00 tới trước 0:00 hôm sau **theo giờ Việt Nam**, bất kể server chạy múi giờ nào.

Đầu tiên, khai báo múi giờ của doanh nghiệp một lần, trong cấu hình chứ không rải rác trong code:

```java
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "shopnow")
public record BusinessTimeProperties(ZoneId businessZone) {}   // shopnow.business-zone=Asia/Ho_Chi_Minh
```

Spring Boot tự đổi chuỗi `Asia/Ho_Chi_Minh` trong `application.yml` thành `ZoneId`. Nhớ đăng ký record bằng `@EnableConfigurationProperties(BusinessTimeProperties.class)` hoặc `@ConfigurationPropertiesScan`.

Tiếp theo, đổi "một ngày lịch" thành **khoảng thời điểm nửa mở** `[bắt đầu, kết thúc)`. Để ý: kết thúc là đầu ngày hôm sau, không phải `23:59:59`.

```java
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

public record InstantRange(Instant fromInclusive, Instant toExclusive) {

    public static InstantRange ofDay(LocalDate day, ZoneId zone) {
        Instant from = day.atStartOfDay(zone).toInstant();
        Instant to = day.plusDays(1).atStartOfDay(zone).toInstant();
        return new InstantRange(from, to);
    }
}
```

Với ngày `2026-11-28` và `Asia/Ho_Chi_Minh`, kết quả là `[2026-11-27T17:00:00Z, 2026-11-28T17:00:00Z)` (đã chạy thử). Repository truy vấn theo hai thời điểm này:

```java
@Query("select coalesce(sum(o.totalVnd), 0) from OrderEntity o " +
       "where o.createdAt >= :from and o.createdAt < :to and o.status = 'PAID'")
long sumPaidBetween(@Param("from") Instant from, @Param("to") Instant to);
```

Ba quyết định trong code này:

- **`atStartOfDay(zone)`** thay vì `atTime(0, 0)`: ở một số zone, ngày chuyển giờ mùa hè không có 0:00 (gap rơi vào nửa đêm), `atStartOfDay` tự trả giờ hợp lệ đầu tiên.
- **Khoảng nửa mở** `>= from and < to`: không mất đơn ở giây cuối cùng `23:59:59.5`, không tính trùng đơn đúng 0:00 vào hai ngày.
- **So sánh trên cột `Instant`**: database dùng được index trên `created_at`, không phải đổi múi giờ từng dòng.

Còn "hôm nay" thì lấy theo zone của doanh nghiệp: `LocalDate.now(clock.withZone(props.businessZone()))`, hoặc gọn hơn là `LocalDate.now(clock)` nếu `Clock` đã được tạo với zone đó (mục 4.5).

**Cách kiểm chứng:** test tạo đơn lúc `2026-11-27T23:30:00Z` (6:30 sáng 28/11 giờ Việt Nam), khẳng định nó nằm trong báo cáo ngày 28/11 và không nằm trong ngày 27/11. Chạy test với `-Duser.timezone=UTC` và `-Duser.timezone=Asia/Ho_Chi_Minh`, kết quả phải giống nhau.

### 4.2 Flash sale: lưu giờ do admin nhập

Bối cảnh: lỗi thứ hai. Admin nhập "20:00 ngày 11/11" trên trang quản trị. Giá trị đó thực chất là `LocalDateTime` (giờ trên đồng hồ) **cộng với** ngầm định "giờ Việt Nam".

Nguyên tắc: **làm rõ múi giờ ngay ở chỗ nhận đầu vào**. API nhận chuỗi có offset hoặc nhận riêng múi giờ, và service đổi thành thời điểm.

```java
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

public record CreateFlashSaleRequest(String name, LocalDateTime startsAtLocal, LocalDateTime endsAtLocal, ZoneId zone) {}

public FlashSale create(CreateFlashSaleRequest req) {
    Instant startsAt = req.startsAtLocal().atZone(req.zone()).toInstant();  // 20:00 +07:00 -> 13:00Z
    Instant endsAt = req.endsAtLocal().atZone(req.zone()).toInstant();
    if (!endsAt.isAfter(startsAt)) {
        throw new IllegalArgumentException("Thời điểm kết thúc phải sau thời điểm bắt đầu");
    }
    return repository.save(new FlashSale(req.name(), startsAt, endsAt, req.zone()));
}

public boolean isActive(FlashSale sale, Instant now) {
    return !now.isBefore(sale.startsAt()) && now.isBefore(sale.endsAt());   // [start, end)
}
```

Lưu cả `zone` cùng thời điểm có hai lợi ích: hiển thị lại đúng giờ admin đã nhập (`startsAt.atZone(zone)`), và biết sale này "thuộc" múi giờ nào khi làm báo cáo.

**Khi nào lưu giờ địa phương thay vì `Instant`.** Với lịch **lặp lại** hoặc **xa trong tương lai** ở zone có giờ mùa hè (ví dụ "kho Berlin mở cửa 8:00 mỗi sáng"), nên lưu `LocalTime`/`LocalDateTime` cộng `ZoneId` và chỉ đổi ra `Instant` lúc cần. Lý do: nếu nước đó đổi luật giờ, `Instant` đã tính sẵn sẽ lệch một giờ so với ý định "8:00 theo đồng hồ". Với sự kiện đã xảy ra (đơn hàng, thanh toán), luôn lưu `Instant`.

**Biến thể:** nếu frontend đã gửi chuỗi ISO có offset (`2026-11-11T20:00:00+07:00`), nhận thẳng bằng `OffsetDateTime` và gọi `.toInstant()`. Đừng nhận `LocalDateTime` từ client rồi ngầm coi là giờ server.

### 4.3 Gói thành viên một tháng

Bối cảnh: lỗi thứ ba. Gói thành viên mua ngày nào thì hết hạn "cùng ngày tháng sau", và hết hạn vào **cuối ngày** theo giờ Việt Nam.

Quy tắc nghiệp vụ phải được viết rõ trước khi viết code. ShopNow chọn: hạn là `ngày mua + n tháng` theo `plusMonths` (ngày 31 rơi vào tháng ngắn thì lấy ngày cuối tháng), gói còn hiệu lực hết ngày hạn đó.

```java
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

public record Membership(LocalDate startDate, int months, ZoneId zone) {

    public LocalDate lastValidDate() {
        return startDate.plusMonths(months).minusDays(1);    // tính từ ngày gốc, không cộng dồn
    }

    public Instant expiresAt() {
        return lastValidDate().plusDays(1).atStartOfDay(zone).toInstant();   // 0:00 ngày kế tiếp
    }

    public boolean isActive(Instant now) {
        return now.isBefore(expiresAt());
    }
}
```

Với gói mua ngày 31/01/2026, 1 tháng: `plusMonths(1)` cho `28/02`, trừ 1 ngày là `27/02`. Nếu nghiệp vụ muốn gói này dùng **hết** ngày 28/02, bỏ `minusDays(1)` và đổi tên method cho đúng ý nghĩa. Điểm quan trọng: chọn một quy tắc, ghi vào test, và không để `plusDays(30)` quyết định thay.

Khi gia hạn thêm, tính từ `startDate` với số tháng mới (`new Membership(startDate, months + 1, zone)`), không cộng thêm một tháng vào `lastValidDate()`. Lý do ở bảng cuối mục 3.4: cộng dồn từ ngày 28/02 sẽ kéo mọi kỳ sau về ngày 28.

**Cách kiểm chứng:** test tham số hoá với các ngày bắt đầu 28/01, 29/01, 30/01, 31/01, năm thường và năm nhuận, khẳng định `lastValidDate` đúng bảng mong đợi mà đội nghiệp vụ đã duyệt.

### 4.4 Lưu xuống PostgreSQL và gửi qua JSON

**Database.** PostgreSQL có hai kiểu thời gian ngày-giờ:

| Kiểu cột | Lưu gì | Ánh xạ Java nên dùng |
|---|---|---|
| `timestamptz` (`timestamp with time zone`) | Thời điểm, quy về UTC khi lưu; hiển thị theo múi giờ của phiên kết nối | `Instant` hoặc `OffsetDateTime` |
| `timestamp` (`timestamp without time zone`) | Ngày giờ "trên đồng hồ", không múi giờ | `LocalDateTime` |
| `date` | Ngày lịch | `LocalDate` |

Tên `timestamp with time zone` dễ gây hiểu lầm: nó **không lưu múi giờ**, chỉ dùng múi giờ để quy đổi lúc ghi và đọc. Cột cho thời điểm sự kiện luôn chọn `timestamptz`.

Entity dùng thẳng kiểu `java.time`; Hibernate 6 (Spring Boot 3) hỗ trợ sẵn, không cần converter:

```java
@Entity
@Table(name = "orders")
public class OrderEntity {
    @Id private Long id;

    @Column(name = "created_at", nullable = false)   // cột timestamptz
    private Instant createdAt;

    @Column(name = "delivery_date")                  // cột date
    private LocalDate deliveryDate;
}
```

Để không phụ thuộc múi giờ của JVM khi Hibernate đọc ghi, cố định múi giờ JDBC về UTC:

```yaml
spring:
  jpa:
    properties:
      hibernate:
        jdbc:
          time_zone: UTC
```

**JSON.** Spring Boot đăng ký sẵn module `jackson-datatype-jsr310` và tắt `WRITE_DATES_AS_TIMESTAMPS`, nên các kiểu `java.time` được ghi thành chuỗi ISO-8601:

| Kiểu Java | JSON |
|---|---|
| `Instant` | `"2026-11-28T06:00:00Z"` |
| `OffsetDateTime` | `"2026-11-28T13:00:00+07:00"` |
| `LocalDate` | `"2026-11-28"` |
| `Duration` | `"PT15M"` |

API công khai nên trả thời điểm dạng có offset hoặc `Z`, để client tự hiển thị theo múi giờ người dùng. Nếu cần trả cả giờ địa phương cho tiện hiển thị, thêm một trường riêng có tên rõ nghĩa, ví dụ `createdAtLocal` kèm `timeZone`, thay vì trả `LocalDateTime` trần và để client đoán.

**Kiểm chứng:** test `@JsonTest` serialize một `OrderResponse` và khẳng định chuỗi `createdAt` kết thúc bằng `Z`; truy vấn `SELECT created_at FROM orders` trong `psql` với `SET TIME ZONE 'Asia/Ho_Chi_Minh'` để thấy cùng giá trị hiển thị theo `+07`.

### 4.5 Test logic thời gian bằng `Clock`

Bối cảnh: test "mã giảm giá hết hạn sau 15 phút" không thể chờ 15 phút, và không được phụ thuộc vào giờ máy chạy CI.

`java.time.Clock` là một đối tượng cung cấp "bây giờ". Mọi method `now()` đều có phiên bản nhận `Clock`. Đăng ký nó thành bean để code nghiệp vụ dùng, còn test thì thay bằng đồng hồ cố định.

```java
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class TimeConfig {
    @Bean
    Clock clock(BusinessTimeProperties props) {
        return Clock.system(props.businessZone());   // đồng hồ thật, zone của doanh nghiệp
    }
}
```

```java
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

public class CouponService {
    private static final Duration HOLD = Duration.ofMinutes(15);
    private final Clock clock;

    public CouponService(Clock clock) { this.clock = clock; }

    public Instant reserveUntil() { return Instant.now(clock).plus(HOLD); }

    public boolean isExpired(Instant reservedUntil) {
        return !Instant.now(clock).isBefore(reservedUntil);
    }
}
```

Test dùng `Clock.fixed` để "đóng băng" thời gian, và `Clock.offset` để "tua nhanh":

```java
import java.time.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class CouponServiceTest {
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private final Clock t0 = Clock.fixed(Instant.parse("2026-11-28T13:00:00Z"), VN);

    @Test
    void expires_exactly_after_15_minutes() {
        Instant until = new CouponService(t0).reserveUntil();

        Clock after14 = Clock.offset(t0, Duration.ofMinutes(14));
        Clock after15 = Clock.offset(t0, Duration.ofMinutes(15));

        assertThat(new CouponService(after14).isExpired(until)).isFalse();
        assertThat(new CouponService(after15).isExpired(until)).isTrue();
    }
}
```

Test chạy trong vài mili giây, kết quả giống nhau ở mọi máy. `LocalDateTime.now(t0)` cho `2026-11-28T20:00` (đã chạy thử), nên cùng đồng hồ cũng dùng được để test logic "hôm nay" theo giờ Việt Nam ở mục 4.1.

**Biến thể:** với Spring, tạo một `@TestConfiguration` khai báo bean `Clock` cố định và đánh dấu `@Primary`, các test tích hợp dùng chung.

### 4.6 Làm việc với API cũ dùng `Date`

Bối cảnh: thư viện xuất hoá đơn PDF của ShopNow vẫn nhận `java.util.Date`, và một bảng cũ được đọc bằng `java.sql.Timestamp`.

```java
Instant createdAt = order.createdAt();

java.util.Date legacyDate = java.util.Date.from(createdAt);          // Instant -> Date
Instant back = legacyDate.toInstant();                               // Date -> Instant

java.sql.Timestamp ts = java.sql.Timestamp.from(createdAt);          // giữ được nano giây
LocalDate day = createdAt.atZone(ZoneId.of("Asia/Ho_Chi_Minh")).toLocalDate();
java.sql.Date sqlDate = java.sql.Date.valueOf(day);                  // LocalDate -> java.sql.Date
```

Nguyên tắc: **đổi ở rìa**. Chỉ tạo `Date` ngay trước khi gọi thư viện cũ, và đổi về `java.time` ngay khi nhận kết quả. Đừng để `Date` lan vào domain. `Date.from(instant)` mất phần dưới mili giây; điều này hầu như không ảnh hưởng tới hoá đơn, nhưng cần nhớ nếu so sánh lại với `Instant` gốc.

Nếu buộc phải dùng `SimpleDateFormat` trong code cũ, đừng khai báo nó `static` dùng chung: nó giữ trạng thái bên trong và cho kết quả sai khi nhiều thread cùng format. Cách sửa tốt nhất là chuyển sang `DateTimeFormatter`.

## 5. Bẫy thường gặp và sự cố

Mỗi bẫy dưới đây đều qua được compiler và test chạy ban ngày trên máy lập trình viên.

### 5.1 Dựa vào múi giờ mặc định của JVM

- **Triệu chứng:** báo cáo, lịch hẹn, "hôm nay" lệch 7 tiếng giữa môi trường dev và production; lỗi chỉ xuất hiện trong khung 0:00–7:00 sáng giờ Việt Nam.
- **Nguyên nhân:** gọi `LocalDate.now()`, `LocalDateTime.now()`, `new Date().toString()`, `ZoneId.systemDefault()`; container chạy UTC còn máy dev chạy `Asia/Ho_Chi_Minh` (mục 3.2).
- **Cách phát hiện:** grep các lời gọi `now()` không có tham số; chạy bộ test với `-Duser.timezone=UTC` và một múi giờ khác để thấy khác biệt.
- **Cách sửa:** truyền `Clock` có zone của doanh nghiệp vào mọi nơi cần "bây giờ"; khai báo zone trong cấu hình. Đặt `TZ` cho container giúp log dễ đọc nhưng **không** thay được việc truyền zone tường minh.

### 5.2 Dùng `LocalDateTime` cho thời điểm sự kiện

- **Triệu chứng:** sau khi chuyển server sang region khác, hoặc có service thứ hai ở múi giờ khác, thứ tự sự kiện bị đảo; dữ liệu cũ và mới lệch nhau vài giờ.
- **Nguyên nhân:** `LocalDateTime` không chứa múi giờ, nên "13:00" không biết là 13:00 ở đâu. Mỗi service ghi theo giờ máy của mình.
- **Cách phát hiện:** cột `timestamp` (không time zone) chứa thời điểm sự kiện; entity có field `LocalDateTime createdAt`.
- **Cách sửa:** dùng `Instant` và cột `timestamptz`. Migration dữ liệu cũ cần biết chắc múi giờ đã dùng khi ghi (thường là múi giờ server lúc đó).

### 5.3 Pattern `YYYY` thay vì `yyyy`

- **Triệu chứng:** hoá đơn ngày 29–31/12 in năm sau; lỗi chỉ xuất hiện vài ngày mỗi năm.
- **Nguyên nhân:** `YYYY` là năm theo tuần (week-based year). Tuần chứa ngày 1/1 được tính cho năm mới, nên 29/12/2026 in ra `2027` (đã chạy thử).
- **Cách phát hiện:** grep chuỗi `"YYYY"` trong code; test format các ngày cuối tháng 12.
- **Cách sửa:** dùng `uuuu` hoặc `yyyy`; với dữ liệu trao đổi, dùng formatter ISO dựng sẵn.

### 5.4 So sánh bằng `equals` thay vì `isEqual`

- **Triệu chứng:** kiểm tra "hai thời điểm có trùng không" trả `false` dù cùng một khoảnh khắc.
- **Nguyên nhân:** `OffsetDateTime.equals` và `ZonedDateTime.equals` so sánh **cả** giờ địa phương lẫn offset/zone. `13:00+07:00` và `06:00Z` là cùng một khoảnh khắc nhưng `equals` trả `false`; `isEqual` trả `true` (đã chạy thử).
- **Cách phát hiện:** tìm `equals` giữa hai giá trị `OffsetDateTime`/`ZonedDateTime` có nguồn gốc khác nhau (một từ database, một từ request).
- **Cách sửa:** dùng `isEqual`, `isBefore`, `isAfter`, hoặc đổi cả hai về `Instant` rồi so sánh.

:::pitfall Parse ngày không hợp lệ mà không báo lỗi
`LocalDate.parse("2026-02-30", DateTimeFormatter.ofPattern("yyyy-MM-dd"))` trả về `2026-02-28`, vì formatter tạo bằng `ofPattern` dùng resolver `SMART`. Với đầu vào từ người dùng, dùng `ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT)` để nhận exception thay vì một ngày bị sửa ngầm.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại cách chọn kiểu cho từng loại dữ liệu thời gian và cách lưu tương ứng.

**Chọn kiểu theo câu hỏi nghiệp vụ:**

| Câu hỏi | Kiểu Java | Cột PostgreSQL | JSON |
|---|---|---|---|
| "Việc này xảy ra lúc nào?" | `Instant` | `timestamptz` | `"...Z"` |
| "Ngày nào trên lịch?" (không giờ) | `LocalDate` | `date` | `"2026-11-28"` |
| "Mấy giờ theo đồng hồ, ở đâu?" (lịch hẹn) | `LocalDateTime` + `ZoneId` | `timestamp` + cột `zone` | chuỗi có offset + tên zone |
| "Bao lâu theo đồng hồ?" | `Duration` | `bigint` (giây) hoặc `interval` | `"PT15M"` |
| "Bao lâu theo lịch?" | `Period` | `int` số tháng/ngày hoặc `interval` | `"P1M"` |

**`OffsetDateTime` hay `ZonedDateTime`:**

| Tiêu chí | `OffsetDateTime` | `ZonedDateTime` |
|---|---|---|
| Chứa | Offset cố định (`+07:00`) | Zone đầy đủ (`Asia/Ho_Chi_Minh`) |
| Biết giờ mùa hè | Không | Có |
| Cộng `Period` qua ngày chuyển giờ | Giữ offset cũ, có thể sai giờ địa phương | Tính lại offset đúng |
| Chọn khi | Trao đổi qua API, JDBC, log | Tính lịch theo địa phương |

**Cây quyết định nhanh:**

```text
Giá trị thời gian này là gì?
├─ Một sự kiện đã/sẽ xảy ra tại một khoảnh khắc → Instant
├─ Một ngày trên lịch, không quan tâm giờ        → LocalDate
├─ Một giờ hẹn theo đồng hồ của một nơi
│   ├─ Một lần, sắp diễn ra, zone không đổi giờ → đổi ngay ra Instant, lưu kèm ZoneId
│   └─ Lặp lại hoặc xa trong tương lai           → lưu LocalDateTime/LocalTime + ZoneId
└─ Một khoảng thời gian
    ├─ Theo đồng hồ (phút, giờ)                  → Duration
    └─ Theo lịch (tháng, năm)                     → Period
```

## 7. Góc phỏng vấn

Câu hỏi về ngày giờ kiểm tra xem bạn đã từng gặp lỗi múi giờ thật chưa. Câu trả lời tốt luôn bắt đầu từ việc phân biệt thời điểm và giờ địa phương.

:::interview "Instant, LocalDateTime và ZonedDateTime khác nhau thế nào? Lưu thời điểm tạo đơn bằng kiểu nào?"
**Ý chính:**

1. `Instant` là một khoảnh khắc trên dòng thời gian UTC, không múi giờ; hai `Instant` bằng nhau là cùng một khoảnh khắc ở mọi nơi.
2. `LocalDateTime` là ngày giờ trên đồng hồ, không biết ở đâu; tự nó không xác định được thời điểm.
3. `ZonedDateTime` = `LocalDateTime` + `ZoneId` (có quy tắc giờ mùa hè), là cầu nối giữa hai loại.
4. Thời điểm tạo đơn lưu bằng `Instant`, cột `timestamptz`; chỉ đổi sang giờ Việt Nam khi hiển thị hoặc tính ranh giới ngày cho báo cáo.

**Điểm cộng:** kể lỗi `LocalDate.now()` lệch ngày khi container chạy UTC và cách sửa bằng `Clock` có zone; biết `Duration` khác `Period` ở ngày chuyển giờ.

**Câu trả lời bị trừ điểm:** "dùng `LocalDateTime` vì nó hiện đại hơn `Date`", hoặc "lưu theo giờ server là được".
:::

:::interview "Làm sao test được code phụ thuộc thời gian hiện tại?"
**Trả lời:** không gọi `Instant.now()` trực tiếp trong logic; inject `java.time.Clock` (bean `Clock.system(zone)` ở production). Trong test dùng `Clock.fixed` để đóng băng thời gian và `Clock.offset` để tua nhanh, nên kiểm tra được "hết hạn sau 15 phút" trong vài mili giây.

**Điểm cộng:** nhắc chạy test với nhiều `-Duser.timezone` để bắt code ngầm dùng múi giờ mặc định.

**Câu trả lời bị trừ điểm:** dùng `Thread.sleep` trong test, hoặc mock static `Instant.now()` khi chỉ cần truyền `Clock`.
:::

## Key takeaways

- Phân biệt thời điểm (`Instant`) với giờ trên đồng hồ (`LocalDate`, `LocalDateTime`); đổi giữa hai loại luôn cần `ZoneId`.
- Không dựa vào múi giờ mặc định của JVM; khai báo zone doanh nghiệp và inject `Clock` để tính "hôm nay", "bây giờ".
- Lưu sự kiện bằng `Instant` và `timestamptz`; truy vấn theo ngày bằng khoảng nửa mở `[đầu ngày, đầu ngày hôm sau)`.
- `Duration` đo theo đồng hồ, `Period` đo theo lịch; cộng tháng từ ngày gốc để tránh trượt ngày cuối tháng.
- Dùng formatter ISO hoặc `uuuu` + `STRICT`; tránh `YYYY`, `hh` không có AM/PM, và `SimpleDateFormat` dùng chung.
