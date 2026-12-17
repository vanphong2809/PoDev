---
id: art-java-date-time
slug: java-date-time
title: "Ngày giờ trong Java: Instant, LocalDateTime, ZonedDateTime và múi giờ"
summary: "Chọn đúng kiểu java.time cho thời điểm, ngày lịch và lịch hẹn; tính báo cáo theo giờ Việt Nam trên server UTC, phân biệt Duration/Period, lưu PostgreSQL/JSON chuẩn và test thời gian bằng Clock."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 24
tags: [java-time, instant, zoneddatetime, timezone, clock, datetimeformatter]
updatedAt: 2026-12-12
relatedQuestions: [q-java-38, q-java-39]
relatedArticles: [java-types-and-values, java-core-essentials]
---

Lỗi ngày giờ là cơn ác mộng khó tái hiện nhất trong backend: chạy đúng trên laptop cá nhân nhưng lệch 7 tiếng trên container production, chạy ổn suốt 11 tháng rồi bỗng in sai năm vào đúng ngày 29/12, hay gói thành viên mua ngày 31/01 hết hạn sai ngày. Gốc rễ gần như luôn là dùng sai kiểu thời gian hoặc để múi giờ mặc định của JVM tự quyết. Bài này đi theo từng kịch bản thực tế trong Spring Boot 3 / PostgreSQL với bộ API `java.time` (Java 8+) để bạn chấm dứt dứt điểm nhóm lỗi này.

*(Đã rành `Instant` và `LocalDateTime`? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 2–4 để xem xử lý giờ mùa hè (DST), `Duration` vs `Period`, lưu PostgreSQL `timestamptz` và test bằng `Clock`.)*

## 1. Bài toán thực tế và bản chất của `java.time`

### 1.1 Nỗi đau trong codebase thực tế

Chỉ trong một tháng, hệ thống **ShopNow** dính liền ba sự cố ngày giờ khi triển khai lên Kubernetes container chạy múi giờ UTC:

```java
// TRƯỚC KHI SỬA: 3 kiểu code "chạy ngon trên máy dev" nhưng nổ trên production
@Service
public class LegacyScheduleService {
    // Lỗi 1: Container chạy UTC -> đơn 06:30 sáng 28/11 giờ VN bị tính vào ngày 27/11!
    public long todayRevenueVnd() {
        LocalDate today = LocalDate.now(); // phụ thuộc múi giờ mặc định JVM
        return orderRepo.sumBetween(today.atStartOfDay(), today.atTime(23, 59, 59));
    }

    // Lỗi 2: Admin nhập 20:00 11/11 giờ VN, lưu LocalDateTime trần -> mở sale sai 7 tiếng
    public boolean isFlashSaleActive(LocalDateTime startsAt, LocalDateTime endsAt) {
        LocalDateTime now = LocalDateTime.now();
        return !now.isBefore(startsAt) && now.isBefore(endsAt);
    }

    // Lỗi 3: Cộng 30 ngày khiến gói 1 tháng mua 31/01 hết hạn 02/03; cộng dồn thì trượt ngày
    public LocalDate renewByDays(LocalDate startDate) {
        return startDate.plusDays(30);
    }
}
```

Không một dòng nào ở trên báo lỗi lúc biên dịch hay khi chạy test ban ngày trên máy dev (`Asia/Ho_Chi_Minh`). Tất cả đều bắt nguồn từ một sai lầm nền tảng: **đánh đồng "thời điểm xảy ra sự kiện" với "giờ trên đồng hồ treo tường"** và để JVM mặc định quyết định múi giờ thay bạn.

### 1.2 Bản chất và mô hình tư duy: hai trục và một cây cầu

**`java.time`** (ra đời từ Java 8 theo JSR-310) thay thế hoàn toàn `java.util.Date`, `Calendar` và `SimpleDateFormat` cũ (vốn mutable, tháng đếm từ 0 và không an toàn đa luồng). Mọi kiểu trong `java.time` đều **bất biến** (immutable) và **thread-safe** (xem thêm [Kiểu dữ liệu trong Java](java-types-and-values)).

Để không bao giờ chọn nhầm kiểu, hãy giữ mô hình **hai trục và một cây cầu**:

```text
  Trục máy móc (tuyệt đối, UTC)       Trục con người (tương đối, lịch)
  +-----------------------------+     +-------------------------------+
  | Instant  (giây+nano / 1970) |     | LocalDate / LocalTime / LDT   |
  | Duration (khoảng giây/nano) |     | Period    (năm, tháng, ngày)  |
  +--------------+--------------+     +---------------+---------------+
                 |      Cây cầu: ZoneId (tzdb)        |
                 +---------> ZonedDateTime <----------+
                   instant.atZone(z)    ldt.atZone(z)
```

- **Trục máy móc (`Instant`):** Một khoảnh khắc duy nhất trên dòng thời gian toàn cầu tính từ mốc **epoch** `1970-01-01T00:00:00Z` (gồm `long` giây và `int` nano giây). Tiếng còi khai cuộc trận bóng vang lên tại **đúng một** `Instant`, dù Hà Nội thấy 02:00 còn London thấy 19:00.
- **Trục con người (`LocalDate`, `LocalTime`, `LocalDateTime`):** Ngày/giờ đọc trên lịch và đồng hồ treo tường, **không gắn nơi nào**. Tự nó không xác định được một khoảnh khắc nếu thiếu múi giờ.
- **Cây cầu (`ZoneId` → `ZonedDateTime`):** Phân biệt rõ **offset** (độ lệch tĩnh so với UTC như `+07:00`, biểu diễn bằng `OffsetDateTime`) và **time zone** (`ZoneId` như `Asia/Ho_Chi_Minh` hay `America/New_York` — chứa cả lịch sử và quy tắc chuyển **giờ mùa hè (DST)** trong cơ sở dữ liệu **tzdb** đi kèm JDK).

Quy tắc vàng cho backend: **lưu trữ và so sánh sự kiện bằng `Instant`, chỉ đổi sang giờ địa phương ở rìa hệ thống** (lúc nhận input, lúc tính ranh giới ngày báo cáo và lúc hiển thị cho người dùng).

## 2. Múi giờ, báo cáo theo ngày và giờ mùa hè (DST)

Mục này giải quyết hai lỗi đầu của ShopNow: tránh múi giờ mặc định của JVM, đổi hai chiều giữa `Instant` và `LocalDateTime`, và xử lý các trường hợp biên của giờ mùa hè.

### 2.1 Múi giờ mặc định ở đâu ra và hai chiều quy đổi

Mọi method không nhận zone như `LocalDate.now()`, `LocalDateTime.now()`, `ZoneId.systemDefault()` lấy múi giờ mặc định của JVM theo thứ tự: cờ `-Duser.timezone` → biến môi trường `TZ` / `/etc/localtime` của hệ điều hành → **UTC** trong hầu hết image Docker/Kubernetes tối giản. Vì vậy cùng một dòng `LocalDate.now()`, máy dev ở Việt Nam và pod trên Kubernetes lệch nhau suốt 7 tiếng mỗi ngày (từ 00:00 đến 07:00 sáng giờ Việt Nam).

Hai chiều quy đổi qua `ZoneId`:

1. **Từ thời điểm sang giờ địa phương (`instant.atZone(zone)`):** Luôn duy nhất, không bao giờ mơ hồ. Đơn đặt lúc `2026-11-27T23:30:00Z` đổi sang `Asia/Ho_Chi_Minh` (`+07:00`) thành `2026-11-28T06:30`, nên `.toLocalDate()` là **28/11**.
2. **Từ giờ địa phương sang thời điểm (`localDateTime.atZone(zone)`):** Bình thường cho đúng 1 offset (Việt Nam luôn `+07:00`), nhưng ở các zone có **giờ mùa hè (DST)** như `America/New_York` năm 2026 sẽ xuất hiện hai tình huống biên:
   - **Gap (giờ không tồn tại):** 08/03/2026, đồng hồ nhảy từ 02:00 lên 03:00 (ngày chỉ dài **23 giờ**). Java đẩy `02:30` sang sau khoảng trống thành `03:30-04:00`.
   - **Overlap (giờ lặp lại):** 01/11/2026, đồng hồ lùi từ 02:00 về 01:00 (ngày dài **25 giờ**). Java mặc định chọn offset sớm hơn (`-04:00`); gọi `.withLaterOffsetAtOverlap()` nếu muốn chọn lần sau (`-05:00`).

Sơ đồ dưới đây theo dõi luồng giờ flash sale đi qua cả hai chiều đổi một cách tường minh:

```flow
title: Giờ flash sale đi qua hai chiều đổi với ZoneId tường minh
actors: Admin (Hà Nội), FlashSaleService, PostgreSQL, App khách
Admin (Hà Nội) -> FlashSaleService: startsAtLocal=2026-11-11T20:00, zone=Asia/Ho_Chi_Minh | Giờ đồng hồ kèm múi giờ người nhập.
FlashSaleService -> FlashSaleService: atZone(zone).toInstant() = 13:00:00Z | Chiều 2: đổi giờ địa phương sang thời điểm.
FlashSaleService -> PostgreSQL: INSERT starts_at (timestamptz) = 13:00:00Z | Lưu thời điểm UTC, không lưu 20:00 trần.
App khách -> FlashSaleService: GET /flash-sales/11-11 | Khách ở Hà Nội và Sydney cùng xem.
FlashSaleService -> PostgreSQL: SELECT starts_at
PostgreSQL --> FlashSaleService: 2026-11-11T13:00:00Z
FlashSaleService --> App khách: "startsAt": "2026-11-11T13:00:00Z" | API trả chuẩn ISO-8601 có Z.
App khách -> App khách: hiển thị 20:00 (Hà Nội) / 00:00 ngày 12/11 (Sydney) | Chiều 1: thời điểm sang giờ địa phương.
note: Nếu service dùng LocalDateTime.now() trên container UTC so với 20:00 trần, sale sẽ mở lệch 7 tiếng.
```

### 2.2 Refactor báo cáo doanh thu ngày và Flash Sale (Java 21 / Spring Boot 3)

Khai báo múi giờ doanh nghiệp một nơi duy nhất bằng `@ConfigurationProperties`:

```java
@ConfigurationProperties(prefix = "shopnow")
public record BusinessTimeProperties(ZoneId businessZone) {} // Asia/Ho_Chi_Minh
```

Với báo cáo doanh thu theo ngày, thay vì chuyển múi giờ từng dòng trong SQL (làm mất index) hay dùng `23:59:59` (bỏ sót `23:59:59.5`), ta đổi ngày lịch sang **khoảng thời điểm nửa mở** `[fromInclusive, toExclusive)`:

```java
public record InstantRange(Instant fromInclusive, Instant toExclusive) {
    public static InstantRange ofDay(LocalDate day, ZoneId zone) {
        // Dùng atStartOfDay(zone) thay vì atTime(0, 0) để an toàn cả với zone có DST lúc nửa đêm
        Instant from = day.atStartOfDay(zone).toInstant();
        Instant to = day.plusDays(1).atStartOfDay(zone).toInstant();
        return new InstantRange(from, to);
    }
}
```

Với ngày `2026-11-28` tại `Asia/Ho_Chi_Minh`, `InstantRange.ofDay` tạo khoảng `[2026-11-27T17:00:00Z, 2026-11-28T17:00:00Z)`. Query JPA so sánh trực tiếp trên cột `created_at` nên tận dụng trọn vẹn B-Tree index:

```java
@Query("""
        select coalesce(sum(o.totalVnd), 0)
        from OrderEntity o
        where o.createdAt >= :from and o.createdAt < :to and o.status = 'PAID'
        """)
long sumPaidBetween(@Param("from") Instant from, @Param("to") Instant to);
```

Sơ đồ luồng truy vấn báo cáo doanh thu trên container UTC cho thấy vì sao cách này cho kết quả giống hệt nhau bất kể múi giờ máy chủ:

```flow
title: Báo cáo doanh thu ngày VN chạy đúng trên container UTC
actors: ReportService, Clock (VN zone), InstantRange, PostgreSQL
ReportService -> Clock (VN zone): LocalDate.now(clock) | Dù JVM là UTC, Clock mang zone Asia/Ho_Chi_Minh.
Clock (VN zone) --> ReportService: 2026-11-28 | Lúc 06:30 VN (23:30 UTC ngày 27), vẫn ra đúng 28/11.
ReportService -> InstantRange: ofDay(2026-11-28, Asia/Ho_Chi_Minh)
InstantRange --> ReportService: [2026-11-27T17:00Z, 2026-11-28T17:00Z) | Khoảng nửa mở không mất mili giây cuối ngày.
ReportService -> PostgreSQL: WHERE created_at >= :from AND created_at < :to | Dùng trực tiếp index trên cột timestamptz.
PostgreSQL --> ReportService: tổng doanh thu chính xác | Đơn 06:30 VN (23:30Z) nằm trọn trong ngày 28/11.
```

Với **Flash Sale**, làm rõ múi giờ ngay tại DTO đầu vào và giữ lại `zone` để hiển thị lại đúng ý admin:

```java
public record CreateFlashSaleRequest(
        String name, LocalDateTime startsAtLocal, LocalDateTime endsAtLocal, ZoneId zone) {}

public FlashSale create(CreateFlashSaleRequest req) {
    Instant startsAt = req.startsAtLocal().atZone(req.zone()).toInstant();
    Instant endsAt = req.endsAtLocal().atZone(req.zone()).toInstant();
    if (!endsAt.isAfter(startsAt)) {
        throw new IllegalArgumentException("Thời điểm kết thúc phải sau thời điểm bắt đầu");
    }
    return repository.save(new FlashSale(req.name(), startsAt, endsAt, req.zone()));
}
```

**Khi nào lưu `LocalDateTime` + `ZoneId` thay vì `Instant`?** Với lịch **lặp lại** hoặc **lịch hẹn xa trong tương lai** ở quốc gia có thể thay đổi luật DST (ví dụ "kho Berlin mở cửa 08:00 mỗi sáng"), hãy lưu `LocalTime`/`LocalDateTime` + `ZoneId` và chỉ đổi sang `Instant` khi đến gần thời điểm chạy (nhớ cập nhật JDK / `tzupdater` định kỳ để tzdb luôn mới).

## 3. `Duration` vs `Period` và `DateTimeFormatter` an toàn

Mục này giải quyết lỗi thứ ba của ShopNow (gói thành viên 1 tháng) và các lỗi parse/format ngày tháng khó phát hiện.

### 3.1 `Duration` (đồng hồ) khác `Period` (lịch) và bẫy cộng tháng

Hai kiểu khoảng thời gian gắn chặt với hai trục ở Mục 1.2:

- **`Duration`** đo theo **trục máy móc** (giây và nano giây cố định): `Duration.ofDays(1)` luôn là đúng 86.400 giây. Dùng cho OTP, timeout, giữ giỏ hàng 15 phút trên `Instant`.
- **`Period`** đo theo **trục con người** (năm, tháng, ngày trên lịch): `Period.ofDays(1)` là "cùng giờ ngày hôm sau", có thể dài 23, 24 hoặc 25 giờ qua ngày đổi giờ mùa hè.

Ví dụ bắt đầu từ `2026-03-07T09:00` tại `America/New_York` (ngay trước ngày chuyển giờ):
- `.plus(Period.ofDays(1))` → `2026-03-08T09:00-04:00` (giữ đúng 09:00 đồng hồ, thực tế trôi 23 giờ).
- `.plus(Duration.ofDays(1))` → `2026-03-08T10:00-04:00` (đủ 24 giờ, đồng hồ nhảy thành 10:00).

`Instant` không có lịch nên `instant.plus(Period.ofMonths(1))` ném ngay `UnsupportedTemporalTypeException`.

Còn với **cộng tháng vào ngày cuối tháng**: `LocalDate.of(2026, 1, 31).plusMonths(1)` trả `2026-02-28` (`2028-02-29` nếu năm nhuận). Bẫy tinh vi là **cộng dồn từng tháng một**: `LocalDate.of(2026, 1, 31).plusMonths(1).plusMonths(1)` ra `2026-03-28`, khác hẳn `.plusMonths(2)` (`2026-03-31`)! Vì vậy khi gia hạn gói thành viên, **luôn tính từ ngày bắt đầu gốc `startDate.plusMonths(totalMonths)`**:

```java
public record Membership(LocalDate startDate, int months, ZoneId zone) {
    public LocalDate lastValidDate() {
        // Tính từ startDate gốc để kỳ thứ 2 không bị trượt về ngày 28
        return startDate.plusMonths(months).minusDays(1);
    }

    public Instant expiresAt() {
        return lastValidDate().plusDays(1).atStartOfDay(zone).toInstant();
    }

    public boolean isActive(Instant now) {
        return now.isBefore(expiresAt());
    }
}
```

### 3.2 `DateTimeFormatter`: `STRICT` vs `SMART` và ký tự dễ nhầm

`DateTimeFormatter` là **bất biến**, chia sẻ qua hằng số `static final` an toàn đa luồng (khác hẳn `SimpleDateFormat`). Tuy nhiên, formatter tạo bằng `DateTimeFormatter.ofPattern(...)` mặc định dùng `ResolverStyle.SMART`, nên `LocalDate.parse("2026-02-30", DateTimeFormatter.ofPattern("yyyy-MM-dd"))` **không ném lỗi** mà âm thầm sửa thành `2026-02-28`! Ngược lại, `LocalDate.parse("2026-02-30")` (dùng `ISO_LOCAL_DATE` mặc định `STRICT`) sẽ ném `DateTimeParseException`.

Bảng ký tự pattern hay gây bug nhất khi viết tay:

| Ký tự | Ý nghĩa thật | Bẫy hay gặp |
|---|---|---|
| `uuuu` | Năm lịch (proleptic year) | **An toàn nhất**, dùng tốt với `ResolverStyle.STRICT` |
| `yyyy` | Năm theo kỷ nguyên (year-of-era) | Với `STRICT` bắt buộc kèm `G`, nếu thiếu sẽ ném lỗi parse |
| `YYYY` | Năm theo **tuần** (week-based year) | `2026-12-29` bị format thành **`2027`**! |
| `MM` / `mm` | Tháng / **Phút** | Gõ nhầm `dd/mm/uuuu` cho ra số phút thay vì tháng |
| `HH` / `hh` | Giờ 0–23 / Giờ 1–12 | `hh` thiếu `a` (AM/PM) làm 13:00 in thành `01` |
| `dd` / `DD` | Ngày trong tháng / Ngày trong **năm** | `DD` ngày 28/11 in ra `332` |

Với đầu vào người dùng theo định dạng tùy chỉnh, luôn viết `DateTimeFormatter.ofPattern("dd/MM/uuuu").withResolverStyle(ResolverStyle.STRICT)`. Với dữ liệu trao đổi giữa các service, ưu tiên dùng chuẩn ISO-8601 dựng sẵn.

## 4. Lưu PostgreSQL, JSON, giao tiếp API cũ và test bằng `Clock`

### 4.1 Ánh xạ PostgreSQL, Hibernate 6 và JSON trong Spring Boot 3

Tên cột `timestamptz` (`timestamp with time zone`) trong PostgreSQL hay bị hiểu nhầm: **nó không lưu tên múi giờ**, mà quy đổi đầu vào về UTC khi ghi và hiển thị theo múi giờ phiên kết nối khi đọc. Spring Boot 3 (Hibernate 6 + `jackson-datatype-jsr310` mặc định tắt `WRITE_DATES_AS_TIMESTAMPS`) ánh xạ thẳng các kiểu `java.time` không cần custom converter:

```java
@Entity
@Table(name = "orders")
public class OrderEntity {
    @Id
    private Long id;

    @Column(name = "created_at", nullable = false) // cột PostgreSQL: timestamptz -> JSON "...Z"
    private Instant createdAt;

    @Column(name = "delivery_date")                // cột PostgreSQL: date -> JSON "2026-11-28"
    private LocalDate deliveryDate;
}
```

Cố định múi giờ JDBC của Hibernate về UTC trong `application.yml` để thao tác đọc/ghi không bao giờ lệ thuộc múi giờ JVM:

```yaml
spring:
  jpa:
    properties:
      hibernate:
        jdbc:
          time_zone: UTC
```

**Làm việc với thư viện cũ nhận `java.util.Date`:** áp dụng nguyên tắc **đổi ở rìa** — chỉ gọi `Date.from(instant)` hoặc `Timestamp.from(instant)` (giữ được nano giây, còn `Date.from` cắt xuống mili giây) và `java.sql.Date.valueOf(localDate)` ngay sát lời gọi thư viện, tuyệt đối không để `java.util.Date` lọt vào domain.

### 4.2 Test logic thời gian tức thời với `java.time.Clock`

Code gọi thẳng `Instant.now()` hay `LocalDate.now()` buộc người viết test phải `Thread.sleep` hoặc mock static nặng nề. Thay vào đó, đăng ký `Clock` làm Spring bean và inject qua constructor:

```java
@Configuration
class TimeConfig {
    @Bean
    Clock clock(BusinessTimeProperties props) {
        return Clock.system(props.businessZone());
    }
}

@Service
public class CouponService {
    private static final Duration HOLD = Duration.ofMinutes(15);
    private final Clock clock;

    public CouponService(Clock clock) {
        this.clock = clock;
    }

    public Instant reserveUntil() {
        return Instant.now(clock).plus(HOLD);
    }

    public boolean isExpired(Instant reservedUntil) {
        return !Instant.now(clock).isBefore(reservedUntil);
    }
}
```

Trong JUnit 5, dùng `Clock.fixed` để "đóng băng" thời gian và `Clock.offset` để "tua nhanh" 14–15 phút trong vài mili giây (với test tích hợp Spring Boot, khai báo bean `Clock` cố định trong `@TestConfiguration` kèm `@Primary`):

```java
@Test
void couponExpiresExactlyAfter15Minutes() {
    ZoneId vn = ZoneId.of("Asia/Ho_Chi_Minh");
    Clock t0 = Clock.fixed(Instant.parse("2026-11-28T13:00:00Z"), vn);

    Instant until = new CouponService(t0).reserveUntil();
    Clock after14m = Clock.offset(t0, Duration.ofMinutes(14));
    Clock after15m = Clock.offset(t0, Duration.ofMinutes(15));

    assertThat(new CouponService(after14m).isExpired(until)).isFalse();
    assertThat(new CouponService(after15m).isExpired(until)).isTrue();
}
```

:::tip Mẹo kiểm chứng sạch lỗi múi giờ trên CI
Chạy thử bộ test với `-Duser.timezone=UTC` và `-Duser.timezone=America/New_York`. Nếu kết quả khác khi chạy trên máy Việt Nam, codebase chắc chắn đang còn chỗ gọi `now()` hoặc `systemDefault()` ngầm.
:::

## 5. Bẫy thường gặp và over-engineering

Mỗi lỗi dưới đây đều biên dịch bình thường và qua trót lọt nếu chỉ test ban ngày trên máy dev.

### 5.1 Dựa vào múi giờ mặc định của JVM

- **Triệu chứng:** Báo cáo doanh thu, logic "hôm nay" hay lịch hẹn lệch đúng 7 tiếng trên staging/production, chỉ lộ ra trong khung 00:00–07:00 sáng giờ Việt Nam.
- **Nguyên nhân:** Gọi `LocalDate.now()`, `LocalDateTime.now()`, `ZoneId.systemDefault()`, `new Date().toString()` không truyền `Clock`/`ZoneId` trong khi container chạy UTC.
- **Cách phát hiện:** Tìm toàn bộ lời gọi `.now()` không tham số trong codebase; chạy test với nhiều giá trị `-Duser.timezone`.
- **Cách sửa:** Inject bean `Clock` mang `businessZone` vào service; đặt biến `TZ` trong container chỉ để log dễ đọc, không dùng thay cho `ZoneId` tường minh trong code.

### 5.2 Dùng `LocalDateTime` để lưu thời điểm sự kiện

- **Triệu chứng:** Khi deploy thêm region mới hoặc đồng bộ với service khác múi giờ, thứ tự sự kiện bị đảo lộn và thời gian tạo đơn lệch vài tiếng.
- **Nguyên nhân:** `LocalDateTime` không chứa múi giờ; mỗi server hiểu "13:00" theo đồng hồ riêng của nó.
- **Cách phát hiện:** Entity có field `LocalDateTime createdAt` hoặc cột DB kiểu `timestamp` (without time zone) chứa thời điểm nghiệp vụ.
- **Cách sửa:** Chuyển sang `Instant` và cột `timestamptz` kèm `hibernate.jdbc.time_zone=UTC`.

### 5.3 Pattern `YYYY` thay cho `uuuu`/`yyyy`

- **Triệu chứng:** Hóa đơn và mã chứng từ ngày 29–31/12 đột ngột in ra năm tiếp theo; lỗi chỉ xuất hiện đúng 2–3 ngày cuối năm.
- **Nguyên nhân:** `YYYY` là năm theo tuần (week-based year) — tuần chứa ngày 01/01 thuộc năm mới, nên `2026-12-29` in ra `2027`.
- **Cách phát hiện:** Grep chuỗi `"YYYY"` trong toàn bộ repo; bổ sung test case cho các ngày 29–31/12.
- **Cách sửa:** Đổi sang `uuuu` (kèm `ResolverStyle.STRICT`) hoặc formatter ISO dựng sẵn.

### 5.4 So sánh hai thời điểm bằng `equals()` thay vì `isEqual()`

- **Triệu chứng:** Kiểm tra hai mốc `OffsetDateTime` hoặc `ZonedDateTime` có trùng nhau không trả về `false` dù cùng một khoảnh khắc.
- **Nguyên nhân:** `OffsetDateTime.equals()` và `ZonedDateTime.equals()` so sánh cả giờ địa phương lẫn offset/zone (`13:00+07:00` và `06:00Z` có `equals == false`, nhưng `isEqual == true`).
- **Cách phát hiện:** Rà các phép `.equals()` trên `OffsetDateTime`/`ZonedDateTime` đọc từ hai nguồn khác nhau (DB và HTTP request).
- **Cách sửa:** Dùng `.isEqual()`, `.isBefore()`, `.isAfter()`, hoặc quy cả hai về `Instant` rồi so sánh.

:::pitfall `ofPattern` mặc định sửa ngày `30/02` thành `28/02` mà không báo lỗi
`DateTimeFormatter.ofPattern("yyyy-MM-dd")` dùng `ResolverStyle.SMART`, nên chuỗi `"2026-02-30"` bị âm thầm đổi thành `2026-02-28`. Khi parse đầu vào từ người dùng, luôn dùng `ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT)`.
:::

## 6. Trade-off và khi nào không dùng

Bảng ánh xạ chuẩn giữa câu hỏi nghiệp vụ, kiểu Java, cột PostgreSQL và JSON:

| Câu hỏi nghiệp vụ | Kiểu Java | Cột PostgreSQL | JSON (ISO-8601) |
|---|---|---|---|
| Sự kiện xảy ra lúc nào? | `Instant` | `timestamptz` | `"2026-11-28T06:00:00Z"` |
| Ngày lịch không giờ (sinh nhật, ngày lễ)? | `LocalDate` | `date` | `"2026-11-28"` |
| Lịch hẹn theo giờ đồng hồ ở một nơi? | `LocalDateTime` + `ZoneId` | `timestamp` + `zone` | chuỗi có offset + `timeZone` |
| Trao đổi API / JDBC giữ nguyên offset? | `OffsetDateTime` | `timestamptz` | `"2026-11-28T13:00:00+07:00"` |
| Khoảng thời gian theo đồng hồ / theo lịch? | `Duration` / `Period` | `bigint` hoặc `interval` | `"PT15M"` / `"P1M"` |

Lưu ý khi chọn `OffsetDateTime` vs `ZonedDateTime`: `OffsetDateTime` chỉ giữ offset cố định (`+07:00`), không hiểu DST nên phù hợp ở tầng giao thức (API, JDBC); `ZonedDateTime` giữ `ZoneId` đầy đủ và tự điều chỉnh offset khi cộng `Period` qua ngày đổi giờ, phù hợp cho tính lịch địa phương.

**Hai trường hợp không dùng `Instant.now()` / `java.time`:**

- **Đo thời gian thực thi (latency, timeout nội bộ, benchmark):** Dùng `System.nanoTime()` (đồng hồ đơn điệu). `Instant.now()` đọc đồng hồ hệ thống nên có thể **nhảy lùi** vài mili giây khi NTP đồng bộ lại giờ.
- **Giao thức chuẩn hóa dạng số nguyên (ví dụ `exp` trong JWT):** Giữ nguyên `long` epoch seconds ở rìa giao thức rồi đổi sang `Instant.ofEpochSecond(exp)` khi đi vào domain.

Cây quyết định nhanh chọn kiểu `java.time`:

```text
Giá trị thời gian này biểu diễn gì?
├─ Sự kiện tại 1 khoảnh khắc toàn cầu    -> Instant (+ timestamptz)
├─ Ngày trên lịch, không cần giờ         -> LocalDate (+ date)
├─ Giờ hẹn theo đồng hồ địa phương
│  ├─ 1 lần, sắp tới, không lo đổi luật  -> Instant + lưu kèm ZoneId
│  └─ Lặp lại / xa ở vùng có DST         -> LocalDateTime/LocalTime + ZoneId
├─ Khoảng thời gian (phút/giờ vs tháng)  -> Duration vs Period
└─ Đo độ trễ thực thi một đoạn code      -> System.nanoTime()
```

## 7. Checklist khi Review PR

Năm điểm soi nhanh mỗi khi PR có động tới ngày giờ:

- **Có lời gọi `.now()` không truyền `Clock` hoặc `ZoneId` không?** Yêu cầu inject `Clock` để tránh lệ thuộc múi giờ JVM và giúp viết unit test sạch.
- **Entity/DTO có dùng `LocalDateTime` cho `createdAt`, `updatedAt`, `paidAt` không?** Đề nghị đổi sang `Instant` và cột `timestamptz`.
- **Truy vấn theo ngày có dùng `BETWEEN 00:00:00 AND 23:59:59` hay hàm SQL chuyển múi giờ lên cột không?** Chuyển sang khoảng nửa mở `[atStartOfDay, nextDay.atStartOfDay)` trên `Instant`.
- **Có dùng `SimpleDateFormat`, `YYYY`, `hh` không có `a`, hoặc `ofPattern` parse input người dùng thiếu `ResolverStyle.STRICT` không?** Sửa sang `DateTimeFormatter` + `uuuu` + `STRICT`.
- **Có cộng dồn `plusMonths(1)` nhiều lần từ ngày đã làm tròn, hay dùng `equals()` so hai `OffsetDateTime` không?** Đổi sang `startDate.plusMonths(n)` và `.isEqual()`.

## 8. Góc phỏng vấn

Câu hỏi ngày giờ rất dễ lộ ứng viên đã từng dính lỗi production thật hay mới chỉ nhớ tên class.

:::interview "`Instant`, `LocalDateTime` và `ZonedDateTime` khác nhau thế nào? Lưu thời điểm tạo đơn bằng kiểu nào?"
**Trả lời thực chiến:**
- `Instant` là một khoảnh khắc tuyệt đối trên dòng thời gian UTC (không múi giờ) — hai `Instant` bằng nhau là cùng một khoảnh khắc ở mọi nơi.
- `LocalDateTime` chỉ là ngày giờ đọc trên đồng hồ treo tường, không biết thuộc múi giờ nào nên tự nó không xác định được một thời điểm.
- `ZonedDateTime = LocalDateTime + ZoneId` (có quy tắc lịch sử và giờ mùa hè DST), đóng vai trò cầu nối giữa hai trục.
- Thời điểm tạo đơn bắt buộc lưu bằng `Instant`, ánh xạ cột `timestamptz` trong PostgreSQL (cố định `hibernate.jdbc.time_zone=UTC`), trả ISO-8601 kết thúc bằng `Z`, và chỉ đổi sang `Asia/Ho_Chi_Minh` khi hiển thị hoặc tính ranh giới ngày báo cáo.

**Follow-up hay gặp:**
- *"Container chạy UTC thì `LocalDate.now()` gây lỗi gì cho báo cáo doanh thu Việt Nam?"* → Từ 00:00 đến 07:00 sáng giờ Việt Nam, `LocalDate.now()` trên container UTC vẫn trả về ngày hôm qua, khiến mọi đơn buổi sáng sớm bị cộng nhầm vào doanh thu ngày trước. Phải dùng `Clock` gắn `ZoneId.of("Asia/Ho_Chi_Minh")` và truy vấn khoảng nửa mở `[from, to)` theo `Instant`.
- *"Cột `timestamp with time zone` trong PostgreSQL có lưu tên múi giờ không? Khi nào cần lưu `LocalDateTime` + `ZoneId` thay vì `Instant`?"* → `timestamptz` **không** lưu múi giờ, chỉ quy đổi về UTC. Cần lưu `LocalDateTime`/`LocalTime` + `ZoneId` cho lịch lặp lại hoặc lịch hẹn xa trong tương lai ở vùng có DST (vì luật giờ mùa hè có thể thay đổi trước ngày diễn ra).

**Bị trừ điểm:** Nói "dùng `LocalDateTime` vì nó thay thế `Date`" hoặc "lưu theo giờ server là được".
:::

:::interview "Code ngày giờ hay sai ở đâu (`Duration` vs `Period`, DST, format) và bạn test logic hết hạn như thế nào?"
**Trả lời thực chiến:**
- **Phân biệt khoảng thời gian:** `Duration` đo theo đồng hồ máy móc (số giây cố định, `ofDays(1)` luôn 24 giờ), dùng cho timeout/OTP trên `Instant`; `Period` đo theo lịch (năm/tháng/ngày, 1 ngày qua DST có thể 23 hoặc 25 giờ), dùng cho kỳ hạn gói thành viên trên `LocalDate`/`ZonedDateTime` (và luôn tính từ ngày gốc `startDate.plusMonths(n)` để tránh trượt ngày 31 → 28).
- **Format/parse:** Tránh `YYYY` (week-based year in `2026-12-29` thành `2027`) và `SMART` resolver (parse `2026-02-30` thành `2026-02-28`); dùng `uuuu` + `ResolverStyle.STRICT`.
- **Test không phụ thuộc đồng hồ:** Không gọi `Instant.now()` trực tiếp mà inject `java.time.Clock` (bean `Clock.system(zone)` ở production). Trong test dùng `Clock.fixed(...)` đóng băng thời gian và `Clock.offset(t0, Duration.ofMinutes(15))` tua nhanh trong vài mili giây; chạy CI thêm với `-Duser.timezone=UTC`.

**Follow-up hay gặp:**
- *"`OffsetDateTime.equals()` khác `isEqual()` thế nào?"* → `equals()` so cả giờ địa phương lẫn offset nên `13:00+07:00` và `06:00Z` trả `false`; `isEqual()` so thời điểm thực tế nên trả `true`.
- *"Vì sao không dùng hai lần `Instant.now()` để đo độ trễ thực thi một hàm?"* → Vì `Instant.now()` lấy từ wall-clock hệ điều hành, có thể nhảy lùi khi NTP đồng bộ; đo thời gian trôi qua luôn phải dùng đồng hồ đơn điệu `System.nanoTime()`.

**Bị trừ điểm:** Dùng `Thread.sleep` trong test, mock static `Instant.now()` khi chỉ cần inject `Clock`, hoặc khẳng định một ngày luôn có đúng 24 giờ.
:::

## Key takeaways

- Tách bạch thời điểm tuyệt đối (`Instant`) với ngày giờ trên đồng hồ (`LocalDate`, `LocalDateTime`); mọi quy đổi giữa hai trục bắt buộc đi qua `ZoneId`.
- Không phụ thuộc múi giờ mặc định của JVM; khai báo zone doanh nghiệp, inject `Clock` và chạy test với nhiều `-Duser.timezone`.
- Lưu sự kiện bằng `Instant` + cột `timestamptz` (`hibernate.jdbc.time_zone=UTC`); truy vấn theo ngày dùng khoảng nửa mở `[atStartOfDay, nextDay.atStartOfDay)`.
- `Duration` đo giây cố định (timeout/OTP), `Period` đo lịch (kỳ hạn tháng); tính gia hạn từ ngày gốc `startDate.plusMonths(n)` để tránh trượt cuối tháng.
- Dùng `DateTimeFormatter` chuẩn ISO hoặc `uuuu` + `ResolverStyle.STRICT`; tránh `YYYY`, `SimpleDateFormat` dùng chung và `Instant.now()` để đo độ trễ.
