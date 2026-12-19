---
id: art-database-data-types
slug: database-data-types
title: "Chọn kiểu dữ liệu trong database: số, tiền, chuỗi, thời gian, id và JSON"
summary: "Giải phẫu từng kiểu cột dưới tầng đĩa: số byte và căn lề (padding) trên page, NUMERIC vs DOUBLE PRECISION cho tiền, INTEGER vs BIGINT, VARCHAR vs TEXT, TIMESTAMPTZ vs TIMESTAMP, UUIDv4 vs UUIDv7 và JSON vs JSONB."
topic: database
subtopic: "Data modeling"
level: basic
readTimeMin: 32
tags: [database, data-types, numeric, timestamptz, uuid, postgresql, mysql]
updatedAt: 2026-12-19
relatedQuestions: [q-database-35, q-database-36]
relatedArticles: [database-relational-basics, database-schema-design, database-null-semantics, database-upsert-batch-writes, database-jdbc-basics]
---

Kiểu dữ liệu của một cột thường được chọn vội trong 5 giây lúc viết file Flyway đầu tiên, rồi đeo bám hệ thống suốt mười năm sau. Chọn sai không làm app chết ngay lúc chạy thử, mà âm thầm nổ thành những sự cố đắt đỏ nhất: doanh thu lệch vài đồng vì dùng `double`, ID chạm trần 2,1 tỉ ở bảng `int` làm chết toàn bộ lệnh `INSERT`, giờ đặt hàng lệch 7 tiếng giữa hai service, hay bảng phình gấp đôi dung lượng chỉ vì lưu UUID bằng chuỗi và xếp thứ tự cột lệch căn lề bộ nhớ. Nắm rõ từng kiểu dữ liệu tốn bao nhiêu byte trên đĩa và vận hành ra sao sẽ giúp bạn đặt đúng nền móng ngay từ migration V1.

*(Đã rành `numeric` và `timestamptz`? Bạn có thể lướt nhanh Mục 1 rồi xem Mục 2.1 về byte alignment/padding trên page, Mục 3.2 về `UUIDv4` vs `UUIDv7`, và Mục 4 để lấy bộ test CI quét `information_schema` cho Spring Boot.)*

## 1. Tổng quan: kiểu dữ liệu quyết định gì trên đĩa và bộ nhớ

Mục này giải thích vì sao kiểu cột là ràng buộc rẻ nhất nhưng lại đắt nhất nếu phải đổi về sau, và cách dữ liệu đi qua 3 tầng Java, JDBC và Database.

### 1.1 Sáu sự cố thực tế tại ShopNow chỉ vì chọn sai kiểu cột

Sau ba năm vận hành, hệ thống **ShopNow** gom đủ sáu sự cố kinh điển mà gốc rễ đều nằm ở dòng `CREATE TABLE` ban đầu:

- **Doanh thu lệch vài đồng so với cổng thanh toán:** Cột `amount` khai báo `double precision`; cộng dồn hàng triệu giao dịch làm tích luỹ sai số nhị phân.
- **ID đơn hàng suýt chạm trần 2,1 tỉ:** Bảng `order_events` dùng `serial` (số nguyên 32-bit); sau ba năm `last_value` chạm 1,9 tỉ, chỉ còn vài tháng nữa là vỡ trần `2.147.483.647`.
- **Giờ đặt hàng lệch 7 tiếng:** Cột `created_at` dùng `timestamp` không múi giờ; khi một microservice mới đặt phiên là `UTC` thay vì `Asia/Ho_Chi_Minh`, dữ liệu bị trộn hai múi giờ không cách nào tự tách lại.
- **MySQL từ chối ngày hết hạn bảo hành:** Cột `warranty_until` kiểu `TIMESTAMP` văng lỗi với mọi đơn có bảo hành sau tháng 1/2038.
- **Mã sản phẩm bị cắt mất 2 ký tự cuối:** Một bảng MySQL cũ chạy chế độ không strict đã âm thầm cắt mã 12 ký tự nhét vào `varchar(10)` mà không ném bất kỳ exception nào.
- **Bảng sự kiện phình to và ghi chậm dần:** Khoá chính dùng UUID ngẫu nhiên (`UUIDv4`) lại lưu dưới dạng `varchar(36)`, khiến cả bảng lẫn index nặng gấp nhiều lần.

### 1.2 Kiểu dữ liệu là gì và đường đi Java → JDBC → Database

**Kiểu dữ liệu** (*Data Type*) không chỉ là "cái nhãn cho cột", mà quyết định trực tiếp 4 thứ ở tầng lưu trữ: **(1) tập giá trị hợp lệ**, **(2) thuật toán so sánh và tính toán**, **(3) số byte chiếm dụng trên đĩa & RAM buffer pool**, và **(4) phản ứng khi gặp giá trị vượt ngưỡng** (chặn bằng lỗi hay âm thầm cắt/làm tròn).

Hơn nữa, chọn kiểu đúng ở DB mới chỉ là một nửa; nếu kiểu phía Java/JDBC lệch pha (như ánh xạ `numeric` sang `double` hay `timestamptz` sang `LocalDateTime`), lỗi sai số và lệch múi giờ vẫn tái diễn nguyên vẹn:

```text
Java 21            JDBC                 PostgreSQL
-------            ----                 ----------
BigDecimal total   setBigDecimal()      numeric(14,0) (chính xác)
Instant createdAt  setObject(OffsetDT)  timestamptz   (8B, UTC)
long id            getLong()            bigint        (8B, dư tràn)
UUID publicId      setObject(UUID)      uuid          (16B nhị phân)
String sku         setString()          varchar(20)   (giới hạn)
Map attrs          @JdbcTypeCode(JSON)  jsonb         (nhị phân+GIN)
```

Kiểu cột là **ràng buộc rẻ nhất** (database tự kiểm tra trên mọi đường ghi không cần viết thêm dòng code Java nào), nhưng lại là thứ **khó sửa nhất**: một lệnh `ALTER TABLE ... ALTER COLUMN ... TYPE` trên bảng vài trăm triệu dòng thường phải viết lại toàn bộ bảng và giữ khoá `ACCESS EXCLUSIVE` gây downtime hàng giờ.

## 2. Giải phẫu lưu trữ: byte trên đĩa, căn lề (Padding) và từng nhóm kiểu

Mục này mổ xẻ chính xác từng kiểu dữ liệu chiếm bao nhiêu byte vật lý bên trong một page 8 KB của PostgreSQL, vì sao thứ tự khai báo cột có thể đốt hàng gigabyte dung lượng, và cách hoạt động của các nhóm số, tiền, chuỗi, JSON và enum.

### 2.1 Cách một dòng xếp byte trên Heap Page và bẫy Padding (Alignment)

Trên PostgreSQL, mỗi dòng dữ liệu (tuple) nằm trong một page 8 KB gồm **24 byte header** (chứa thông tin transaction MVCC như `xmin`, `xmax`, null bitmap...) theo sau là các cột dữ liệu nối tiếp nhau. Tuy nhiên, CPU 64-bit đọc bộ nhớ nhanh nhất khi mỗi kiểu dữ liệu nằm ở **địa chỉ chia hết cho kích thước căn lề (alignment)** của nó:

- **Căn lề 8 byte:** `bigint`, `double precision`, `timestamp`, `timestamptz` (phải bắt đầu ở offset `0, 8, 16, 24...`).
- **Căn lề 4 byte:** `integer`, `real`, `date`, `enum` (offset chia hết cho 4).
- **Căn lề 2 byte:** `smallint` (offset chia hết cho 2).
- **Căn lề 1 byte:** `boolean`, chuỗi ngắn `varchar`/`text` ≤ 126 byte (đặt ở đâu cũng được).

Nếu bạn khai báo cột xen kẽ `boolean` (1B) rồi tới `bigint` (8B), PostgreSQL bắt buộc phải chèn thêm **7 byte trống (padding)** vô ích vào giữa để đẩy cột `bigint` về đúng mốc chia hết cho 8! Hãy nhìn thẳng sự chênh lệch trên cùng một bảng chỉ khác thứ tự cột:

```text
XẾP CỘT KÉM (xen kẽ 1B - 8B - 1B - 8B -> tốn 32 byte dữ liệu):
Offset: 0     1..7        8..15       16    17..23      24..31
       +-----+-----------+-----------+-----+-----------+-----------+
       |bool | 7B trống! |  bigint   |bool | 7B trống! |  bigint   |
       +-----+-----------+-----------+-----+-----------+-----------+
       Tổng = 18B dữ liệu thật + 14B padding (lãng phí 44%!)

XẾP CỘT TỐI ƯU ("Column Tetris": 8B -> 4B -> 2B -> 1B -> biến đổi):
Offset: 0..7        8..15       16    17    18..23 (đuôi tuple)
       +-----------+-----------+-----+-----+-----------------------+
       |  bigint   |  bigint   |bool |bool | (tối đa 6B căn đuôi)  |
       +-----------+-----------+-----+-----+-----------------------+
       Chỉ tốn 24 byte (tiết kiệm 8 byte mỗi dòng)
```

Tiết kiệm 8–16 byte cho một dòng nghe có vẻ nhỏ, nhưng trên một bảng **200 triệu dòng** sự kiện, chỉ riêng việc sắp xếp cột từ kích thước lớn xuống nhỏ (8B → 4B → 2B → 1B → `text`/`jsonb`) đã giúp tiết kiệm **1,6–3,2 GB** dung lượng ổ đĩa, giảm kích thước backup và nhét thêm được hàng trăm nghìn dòng vào RAM buffer pool miễn phí!

### 2.2 Số nguyên (`SMALLINT`, `INTEGER`, `BIGINT`) và tràn sequence

| Kiểu | Kích thước đĩa | Căn lề | Khoảng giá trị | Khi nào dùng |
|---|---|---|---|---|
| `smallint` (`int2`) | **2 byte** | 2B | −32.768 tới 32.767 | Số lượng nhỏ (`line_no`, số tầng, năm) |
| `integer` (`int4`) | **4 byte** | 4B | Khoảng **±2,14 tỉ** (`2.147.483.647`) | Đếm số lượng trong giỏ, PK bảng danh mục nhỏ |
| `bigint` (`int8`) | **8 byte** | 8B | Khoảng **±9,2 × 10¹⁸** | **Mặc định cho mọi ID** và khoá ngoại bảng nghiệp vụ |

Thử nghiệm trên PostgreSQL 17: chèn `2147483648` vào cột `int` ném ngay `ERROR: integer out of range`. Cả PostgreSQL lẫn MySQL strict mode đều không quay vòng mà từ chối ngay tại runtime — nghĩa là vào một buổi sáng bình thường sau vài năm vận hành, sequence chạm trần và **toàn bộ lệnh `INSERT` của hệ thống sập cùng lúc**.

Chi phí thêm 4 byte của `bigint` quá nhỏ so với rủi ro và công sức migration đổi `int` sang `bigint` về sau. Ngoài ra, luôn dùng cú pháp chuẩn SQL **`BIGINT GENERATED ALWAYS AS IDENTITY`** (PostgreSQL 10+) thay cho `bigserial` cũ để chặn code ứng dụng vô tình chèn tay `id` làm lệch sequence. Và nhớ: sequence luôn có **lỗ hổng** khi transaction `ROLLBACK` hoặc `INSERT ... ON CONFLICT DO NOTHING` (xem [Upsert và ghi theo lô](database-upsert-batch-writes)) — tuyệt đối không dùng `MAX(id)` để đếm số đơn hàng.

### 2.3 Tiền tệ: `NUMERIC` vs `DOUBLE PRECISION` vs `BIGINT`

Số thực dấu phẩy động (`real` 4 byte, `double precision` / `float8` 8 byte) lưu số dưới dạng nhị phân IEEE 754 (53 bit phần định trị). Trong hệ nhị phân, `0.1` là một phân số vô hạn tuần hoàn (giống `1/3 = 0.3333...` trong hệ thập phân) nên không thể biểu diễn chính xác.

Kết quả chạy thực tế trên PostgreSQL 17 (MySQL 8.4 cho kết quả tương tự với `0.1e0`):

```sql
SELECT sum(0.1::float8) AS sum_float,
       sum(0.1::numeric) AS sum_numeric
FROM generate_series(1, 10);
-- Kết quả: 0.9999999999999999 | 1.0

SELECT (0.1::float8 + 0.2::float8 = 0.3::float8) AS eq_float,
       (0.1::numeric + 0.2 = 0.3) AS eq_numeric;
-- Kết quả: false | true
```

Cộng hàng triệu dòng giao dịch bằng `double precision` sẽ tích luỹ sai số đối soát với ngân hàng, và câu lọc `WHERE amount = 100.1` có thể trả 0 dòng. Vì vậy, tiền tệ bắt buộc phải chọn **1 trong 2 phương án chính xác tuyệt đối**:

- **`numeric(p, s)` (tên chuẩn SQL là `DECIMAL`):** Lưu chính xác từng chữ số thập phân theo nhóm 4 chữ số (hệ cơ số 10.000), với `p` là tổng chữ số và `s` là chữ số sau dấu phẩy (ví dụ `numeric(14,0)` cho VND tới 99 nghìn tỉ, `numeric(14,2)` cho USD). Dung lượng động theo độ dài giá trị: đo bằng `pg_column_size` trên PostgreSQL 17 cho thấy `1.5::numeric` tốn **10 byte**, `1234567.89::numeric` tốn **12 byte** (khi lưu vào bảng có thể nén nhẹ header).
- **`bigint` theo đơn vị tiền nhỏ nhất (đồng, cent):** Cố định đúng **8 byte**, cộng trừ bằng lệnh CPU nguyên siêu nhanh và không sai số; tầng ứng dụng lo định dạng hiển thị (ví dụ `1250` cent = `$12.50`). Rất phổ biến ở các hệ thống ví điện tử và cổng thanh toán.

Tránh dùng kiểu `money` của PostgreSQL vì định dạng tiền tệ của nó phụ thuộc biến môi trường `lc_monetary` của server — đổi locale là đổi cả cách hiểu dữ liệu. Số thực (`double precision`) chỉ dành cho toạ độ GPS, trọng lượng đo cảm biến hay điểm xếp hạng nơi sai số `10⁻¹⁵` không ảnh hưởng gì.

:::pitfall `numeric(p, s)` âm thầm làm tròn phần thập phân thừa
Đã kiểm chứng trên PostgreSQL 17: chèn `1234.56` vào cột `numeric(12,0)` **không báo lỗi** mà tự động làm tròn thành **`1235`**! Database chỉ ném lỗi khi phần nguyên vượt quá `p - s` chữ số. Hãy chọn đúng `s` theo đơn vị tiền tệ và luôn làm tròn có chủ đích ở Java (`BigDecimal.setScale(scale, RoundingMode.HALF_UP)`) trước khi ghi xuống DB.
:::

### 2.4 Chuỗi (`VARCHAR`, `TEXT`, `CHAR`), `JSON` vs `JSONB` và `ENUM`

**Nhóm chuỗi — `VARCHAR(n)` vs `TEXT` vs `CHAR(n)`:**
Bên dưới PostgreSQL, cả `varchar(n)`, `varchar` và `text` đều dùng **cùng một cấu trúc lưu trữ `varlena`** (độ dài biến đổi) và có **hiệu năng hoàn toàn giống nhau**:
- Chuỗi có độ dài **≤ 126 byte**: chỉ tốn **1 byte header** + số byte dữ liệu thật (ví dụ chuỗi `'PAID'` tốn đúng 5 byte).
- Chuỗi dài hơn 126 byte: tốn **4 byte header** + dữ liệu; nếu cả dòng vượt ngưỡng ~2 KB, PostgreSQL tự động nén và tách chuỗi lớn sang bảng phụ **TOAST** để giữ Heap page gọn gàng.
- Điểm khác duy nhất: `varchar(n)` có thêm bước kiểm tra độ dài tối đa `n` **ký tự** (không phải byte — `varchar(20)` chứa đủ 20 chữ tiếng Việt có dấu dù mỗi chữ tốn 2–3 byte trong UTF-8). Thử chèn chuỗi 7 ký tự vào `varchar(5)` trên PostgreSQL 17 báo ngay `ERROR: value too long for type character varying(5)`.
- **`char(n)`** luôn đệm khoảng trắng cho đủ `n` ký tự (`'ab'::char(5)` có `length = 2` nhưng `octet_length = 5` trên đĩa) và bỏ qua khoảng trắng cuối khi so sánh. Chỉ dùng `char(n)` cho mã có độ dài cố định tuyệt đối như mã tiền tệ ISO 4217 (`CHAR(3)` = `'VND'`, `'USD'`).

*Khác biệt quan trọng trên MySQL 8.4:*
- Chế độ **strict mode** (`STRICT_TRANS_TABLES`, bật mặc định từ MySQL 8) sẽ báo `ERROR 1406 (22001): Data too long` khi chuỗi vượt quá `VARCHAR(n)`. Nếu hệ thống cũ nâng cấp từ 5.x làm tắt strict mode, MySQL sẽ **âm thầm cắt cụt chuỗi** kèm một warning không ai đọc.
- Bảng mã luôn phải là **`utf8mb4`** (4 byte/ký tự, hỗ trợ đầy đủ tiếng Việt và emoji); tuyệt đối tránh `utf8` (bí danh của `utf8mb3`, chỉ có 3 byte và báo lỗi ngay khi khách gõ emoji vào ghi chú đơn hàng).

**`JSON` vs `JSONB`:**
- **`json` (PostgreSQL):** Lưu nguyên văn chuỗi văn bản gốc, giữ cả khoảng trắng thừa, thứ tự key và key trùng (`'{"a":1,"a":2}'` giữ nguyên). Mỗi lần truy vấn phải parse lại toàn bộ chuỗi JSON từ đầu, và **không** hỗ trợ index GIN trực tiếp.
- **`jsonb` (PostgreSQL):** Phân tích sẵn thành cấu trúc **nhị phân** khi ghi — bỏ khoảng trắng, sắp xếp key theo thứ tự nội bộ, **giữ giá trị cuối** nếu trùng key (`'{"a":1,"a":2}'::jsonb` thành `{"a": 2}`). Ghi chậm hơn `json` một chút xíu lúc parse, nhưng đọc nhanh vượt trội và hỗ trợ trọn vẹn các toán tử `@>`, `?`, `->>` cùng **GIN index**.
- MySQL chỉ có một kiểu `JSON` lưu dạng nhị phân (tương đương `jsonb`), đánh index qua generated column.

Chỉ đặt vào `jsonb` những thuộc tính thực sự biến thiên theo từng loại (RAM/màu sắc/size của sản phẩm); các trường nghiệp vụ cốt lõi như `status`, `customer_id`, `total_vnd` luôn phải là cột chuẩn để có ràng buộc và thống kê cho Query Planner.

**`ENUM` vs `TEXT + CHECK` vs Bảng tra cứu (và `BOOLEAN`):**
- **`ENUM` (`CREATE TYPE ... AS ENUM`):** Chiếm đúng **4 byte** trên đĩa, so sánh theo thứ tự khai báo (`'SHIPPED' > 'PAID'` là `true`), thêm giá trị mới dễ (`ALTER TYPE ... ADD VALUE`) nhưng **không hỗ trợ xoá giá trị** (`DROP VALUE` báo lỗi `not implemented` trên PostgreSQL 17).
- **`TEXT` + `CHECK (status IN (...))`:** Linh hoạt nhất khi danh sách trạng thái hay thay đổi; chỉ cần thay constraint qua `NOT VALID` / `VALIDATE`.
- **`BOOLEAN`:** Chiếm đúng **1 byte** trong PostgreSQL. Riêng MySQL, `BOOLEAN` chỉ là bí danh của `TINYINT(1)` (nên chấp nhận cả số `2`, `3` nếu không thêm `CHECK`).

## 3. Thời gian (`TIMESTAMPTZ`) và khoá định danh (`UUIDv4` vs `UUIDv7`)

Mục này đào sâu hai nhóm kiểu dữ liệu dễ gây sự cố nghiêm trọng nhất khi hệ thống phình to hoặc chạy đa service: cột thời gian và khoá chính UUID.

### 3.1 `TIMESTAMPTZ` vs `TIMESTAMP` và bẫy năm 2038 trên MySQL

Một hiểu lầm cực kỳ phổ biến khi phỏng vấn là *"dùng `timestamp` cho nhẹ hơn vì `timestamptz` phải lưu thêm chuỗi múi giờ"*. **Sai hoàn toàn!** Đo bằng `pg_column_size(now())` trên PostgreSQL 17 xác nhận **cả `timestamp` lẫn `timestamptz` đều tốn đúng 8 byte** (cùng là số nguyên 64-bit đếm micro giây kể từ mốc `2000-01-01 00:00:00`).

Sự khác biệt nằm ở **ý nghĩa của con số 8 byte đó**:
- **`timestamp`** (*without time zone*): Lưu đúng con số trên lịch bạn đưa vào, mù hoàn toàn về múi giờ.
- **`timestamptz`** (*with time zone*): Lưu **thời điểm tuyệt đối** quy về **UTC** (không lưu tên múi giờ của người ghi!). Khi nhận đầu vào, PostgreSQL đổi từ múi giờ trong chuỗi (hoặc múi giờ phiên `TimeZone`) về UTC để lưu; khi đọc ra, nó đổi ngược từ UTC sang múi giờ của phiên đang hỏi.

Sơ đồ dưới đây theo dấu một đơn hàng đặt lúc 10:00 sáng giờ Việt Nam đi qua hai service đặt múi giờ phiên khác nhau:

```flow
title: Cùng thời điểm đặt hàng qua 2 service khác múi giờ phiên (PG)
actors: Checkout (+07), PostgreSQL, Report (UTC)
Checkout (+07) -> PostgreSQL: INSERT ts='2026-12-05 10:00', tz='2026-12-05 10:00' | Phiên đang là Asia/Ho_Chi_Minh (+07).
PostgreSQL -> PostgreSQL: Lưu ts = 10:00 (trần) & tz = 03:00 UTC | Cả 2 đều chiếm đúng 8 byte trên đĩa.
Report (UTC) -> PostgreSQL: SELECT ts, tz FROM orders | Service báo cáo chạy trong container dùng múi giờ UTC.
PostgreSQL --> Report (UTC): ts = 2026-12-05 10:00:00 | Con số giữ nguyên -> Report hiểu nhầm thành 10:00 UTC (lệch 7 tiếng!).
PostgreSQL --> Report (UTC): tz = 2026-12-05 03:00:00+00 | Chính xác tuyệt đối cùng một khoảnh khắc thực tế.
note: Mọi cột "lúc sự việc xảy ra" (created_at, paid_at) trên PostgreSQL luôn dùng timestamptz
```

**Khác biệt sống còn trên MySQL 8.4:**
- **`TIMESTAMP` (4 byte):** Có tự chuyển đổi theo múi giờ phiên giống `timestamptz`, **nhưng** chỉ lưu số giây 32-bit nên chạm trần vào đúng **`2038-01-19 03:14:07 UTC`**. Thử chèn `'2038-01-20 00:00:00'` vào cột `TIMESTAMP` trên MySQL 8.4 lập tức ném `ERROR 1292: Incorrect datetime value`!
- **`DATETIME` (5–8 byte):** Lưu được từ năm `1000` tới `9999` nhưng không tự quy đổi múi giờ. Do đó trên MySQL, quy ước thực chiến cho mọi thời điểm (đặc biệt ngày trong tương lai như hết hạn bảo hành, hợp đồng) là dùng **`DATETIME` kèm quy ước cứng toàn hệ thống lưu và đọc theo UTC**.

Còn những thông tin theo lịch địa phương không gắn khoảnh khắc toàn cầu (như ngày sinh, giờ mở cửa hàng "09:00 hằng ngày") thì dùng `DATE` (4 byte) hoặc `TIME` (8 byte), và bên Java ánh xạ sang `LocalDate` / `LocalTime`.

### 3.2 `BIGINT` vs `UUIDv4` vs `UUIDv7`: cấu trúc bit và ảnh hưởng lên B-Tree

Khi hệ thống cần sinh ID ngay ở tầng ứng dụng (để làm idempotency key hoặc gộp dữ liệu từ nhiều nguồn), dev thường chọn UUID. Nhưng chọn sai **kiểu cột** và sai **phiên bản UUID** sẽ phá nát hiệu năng B-Tree index:

- **Kích thước lưu trữ:** Kiểu nhị phân `uuid` của PostgreSQL (hoặc `BINARY(16)` trên MySQL) chỉ tốn đúng **16 byte**. Lưu chuỗi 36 ký tự `'550e8400-e29b-41d4-...'` vào `varchar(36)`/`text` tốn tới **37–40 byte** (`pg_column_size` đo trên PG 17 là **40 byte**, gấp **2,5 lần**!). Đặc biệt trên MySQL InnoDB (Clustered Index), mọi secondary index đều chép lại Primary Key ở tầng lá nên dùng `VARCHAR(36)` làm PK sẽ làm phình mọi index phụ trong bảng.
- **Cấu trúc 128-bit giữa `UUIDv4` và `UUIDv7`:**

```text
UUIDv4 (122 bit ngẫu nhiên hoàn toàn -> CHÈN LOẠN KHẮP B-TREE):
+------------------------------------+----+--------------------+
|         random (48 bit đầu)        | v4 |  random (74 bit)   |
+------------------------------------+----+--------------------+
  -> Mỗi INSERT đâm ngẫu nhiên vào 1 leaf page bất kỳ -> rớt cache,
     kích hoạt Page Split liên tục, B-Tree chỉ đầy ~50-65%!

UUIDv7 (48 bit Unix timestamp ms ở đầu -> CHÈN NỐI ĐUÔI TUẦN TỰ):
+------------------------------------+----+--------------------+
|  Unix timestamp ms (48 bit tăng)   | v7 |  random (74 bit)   |
+------------------------------------+----+--------------------+
  -> Các ID sinh sau luôn lớn hơn ID trước -> chèn nối đuôi vào
     leaf page ngoài cùng giống BIGINT, giữ cache nóng và ít split!
```

Từ **PostgreSQL 18**, hàm `uuidv7()` đã được tích hợp sẵn; với PostgreSQL 16/17 hoặc khi cần sinh ID ở Java, bạn dùng thư viện nhẹ như `uuid-creator` (`UuidCreator.getTimeOrderedEpoch()`).

Một mẫu thiết kế cực sạch mà nhiều hệ thống Java/Spring áp dụng: dùng **`id BIGINT GENERATED ALWAYS AS IDENTITY`** làm Primary Key nội bộ (chỉ 8 byte, JOIN nhanh, khoá ngoại gọn nhẹ) và thêm cột **`public_id UUID NOT NULL UNIQUE`** (sinh bằng UUIDv7) để trả ra REST API nhằm không lộ tổng số đơn hàng ra bên ngoài.

## 4. Triển khai thực tế và kiểm thử trong Spring Boot

Mục này gom toàn bộ nguyên tắc về byte, alignment, tiền tệ, thời gian và UUID vào bảng `orders` chuẩn của ShopNow, ánh xạ sang Java 21 / Spring Boot 3.x, hướng dẫn migrate cột sai trên bảng lớn và khoá quy ước bằng test tự động trên CI.

### 4.1 Thiết kế bảng `orders` chuẩn kiểu và tối ưu Alignment

Chú ý thứ tự cột trong bảng dưới đây đã được sắp xếp theo chuẩn **8B → 4B → 1B → độ dài biến đổi** để triệt tiêu padding thừa trên Heap page:

```sql
-- V10__create_orders_optimized.sql (PostgreSQL 16+)
CREATE TYPE order_status AS ENUM ('PLACED', 'PAID', 'SHIPPED', 'DELIVERED', 'CANCELLED');

CREATE TABLE orders (
    -- Nhóm 8 byte (căn lề 8B)
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id   BIGINT NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    paid_at       TIMESTAMPTZ,
    -- Nhóm 16 byte (uuid căn lề 1B trên PG, đặt ngay sau nhóm 8B rất gọn)
    public_id     UUID NOT NULL UNIQUE,
    -- Nhóm 4 byte (enum = 4B)
    status        order_status NOT NULL DEFAULT 'PLACED',
    -- Nhóm 1 byte
    is_gift       BOOLEAN NOT NULL DEFAULT false,
    -- Nhóm độ dài biến đổi (numeric, char, text, jsonb) đặt ở cuối
    total_vnd     NUMERIC(14,0) NOT NULL CHECK (total_vnd >= 0),
    currency      CHAR(3) NOT NULL DEFAULT 'VND',
    note          TEXT,
    attributes    JSONB NOT NULL DEFAULT '{}'
);
```

Với PostgreSQL, `created_at` dùng `DEFAULT now()` để mốc thời gian lấy đồng nhất theo đồng hồ server database, tránh lệch vài giây giữa các pod Kubernetes khác nhau.

### 4.2 Ánh xạ chính xác trong Spring Boot 3 / Hibernate 6 và JDBC

Ánh xạ lệch kiểu ở tầng Entity là nguyên nhân âm thầm phá hỏng mọi nỗ lực ở tầng DDL. Dùng đúng cặp kiểu Java 21 tương ứng như sau:

```java
@Entity
@Table(name = "orders")
public class OrderEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "public_id", nullable = false, unique = true)
    private UUID publicId;                      // UUID (16B), không dùng String

    @Column(name = "total_vnd", nullable = false, precision = 14, scale = 0)
    private BigDecimal totalVnd;                // BigDecimal, tuyệt đối không double

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;                  // timestamptz <-> Instant

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb", nullable = false)
    private Map<String, Object> attributes = Map.of();
}
```

Khi dùng JDBC thuần (`JdbcClient` / `PreparedStatement`), truyền tiền bằng `BigDecimal`, truyền `timestamptz` bằng `OffsetDateTime` (`instant.atOffset(ZoneOffset.UTC)`) và đọc ra bằng `rs.getObject("created_at", OffsetDateTime.class).toInstant()`. Trong `application.yml`, luôn bật `spring.jpa.properties.hibernate.jdbc.time_zone: UTC` để Hibernate không lệ thuộc vào múi giờ mặc định của JVM trên từng máy dev.

### 4.3 Sửa hai ca khó trên production: `int → bigint`, `timestamp → timestamptz` và MySQL strict

**1. Kiểm tra nguy cơ tràn ID và đổi `int` sang `bigint` không downtime:**
Đo ngay tỷ lệ đã dùng của các sequence `int` cũ:

```sql
SELECT last_value,
       round(100.0 * last_value / 2147483647, 1) AS percent_used
FROM order_events_id_seq;
```

Đừng chạy `ALTER TABLE order_events ALTER COLUMN id TYPE bigint` trực tiếp trên bảng hàng trăm triệu dòng vì lệnh này viết lại toàn bảng dưới khoá `ACCESS EXCLUSIVE`. Hãy đi theo quy trình **expand/contract** (chi tiết ở [Migration không downtime](database-zero-downtime-migration)): thêm cột `id_new BIGINT` → gắn trigger sao chép giá trị mới → backfill theo từng lô nhỏ → dựng unique index `CONCURRENTLY` + ràng buộc `NOT NULL` qua `NOT VALID`/`VALIDATE` → đổi tên cột, chuyển PK và `ALTER SEQUENCE ... AS bigint` trong một transaction ngắn.

**2. Chuyển cột `timestamp` cũ sang `timestamptz`:**
Nếu chắc chắn toàn bộ dữ liệu cũ đã ghi theo giờ Việt Nam, dùng mệnh đề `USING ... AT TIME ZONE` để diễn giải lại đúng múi giờ (lưu ý lệnh này cũng viết lại bảng; với bảng lớn hãy dùng cột mới + backfill):

```sql
ALTER TABLE orders_legacy
    ALTER COLUMN created_at TYPE TIMESTAMPTZ
    USING created_at AT TIME ZONE 'Asia/Ho_Chi_Minh';
```

**3. Khoá strict mode và `utf8mb4` trên MySQL 8.4:**

```sql
-- Kiểm tra và bật strict mode bền vững qua restart
SELECT @@GLOBAL.sql_mode;
SET PERSIST sql_mode = 'ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,NO_ZERO_IN_DATE,NO_ZERO_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION';

-- Đổi ngày hết hạn sau 2038 sang DATETIME (quy ước UTC) và chuẩn hoá utf8mb4
ALTER TABLE warranties MODIFY warranty_until DATETIME NOT NULL;
ALTER TABLE products CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
```

### 4.4 Viết Testcontainers chặn chọn sai kiểu cột ngay trên CI

Thay vì phụ thuộc vào trí nhớ người review PR, hãy viết một bài integration test chạy sau khi Flyway migrate xong trên PostgreSQL thật để quét `information_schema.columns` và làm đỏ build CI ngay nếu ai đó lỡ khai báo `int` cho ID, `double` cho tiền, hoặc `timestamp` thiếu múi giờ:

```java
@SpringBootTest
@Testcontainers
class SchemaDataTypesPolicyIT {
    @Container @ServiceConnection
    static PostgreSQLContainer<?> pg =
        new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired JdbcClient jdbc;

    @Test
    void enforceIdMoneyAndTimestampTypes() {
        var badIds = jdbc.sql("""
            SELECT table_name || '.' || column_name
            FROM information_schema.columns
            WHERE table_schema = 'public'
              AND (column_name = 'id' OR column_name LIKE '%\\_id')
              AND data_type NOT IN ('bigint', 'uuid')
            """).query(String.class).list();

        var badTs = jdbc.sql("""
            SELECT table_name || '.' || column_name
            FROM information_schema.columns
            WHERE table_schema = 'public'
              AND data_type = 'timestamp without time zone'
            """).query(String.class).list();

        var floatMoney = jdbc.sql("""
            SELECT table_name || '.' || column_name
            FROM information_schema.columns
            WHERE table_schema = 'public'
              AND data_type IN ('real', 'double precision')
              AND column_name SIMILAR TO '%(amount|total|price)%'
            """).query(String.class).list();

        assertThat(badIds).as("ID phải là bigint/uuid").isEmpty();
        assertThat(badTs).as("Phải dùng timestamptz").isEmpty();
        assertThat(floatMoney).as("Tiền không dùng float").isEmpty();
    }
}
```

## 5. Bẫy thường gặp và sự cố

Điểm chung đáng sợ của nhóm lỗi kiểu dữ liệu là chúng gần như **không văng lỗi lúc viết code**, mà đợi hệ thống chạy vài tháng đến vài năm mới để lại hậu quả nặng.

### 5.1 Lưu tiền bằng `float` / `double precision`

- **Triệu chứng:** Tổng doanh thu trên báo cáo lệch vài đồng so với sao kê cổng thanh toán; câu `WHERE amount = 100.1` không khớp bản ghi dù mắt thường thấy đúng số `100.1`.
- **Nguyên nhân:** Hệ nhị phân dấu phẩy động không biểu diễn chính xác `0.1` và các bội số thập phân.
- **Cách phát hiện:** Quét `information_schema.columns` tìm các cột tiền mang kiểu `real` / `double precision`, và kiểm tra các entity Java dùng `double`/`Float` cho trường tiền.
- **Cách sửa:** Chuyển sang `numeric(p, s)` hoặc `bigint` đơn vị nhỏ nhất; phía Java dùng `BigDecimal` hoặc `long`.

### 5.2 Dùng `integer` (32-bit) cho ID của bảng giao dịch/sự kiện

- **Triệu chứng:** Toàn bộ API ghi vào bảng bỗng đồng loạt ném `ERROR: integer out of range` sau vài năm chạy ổn định.
- **Nguyên nhân:** Sequence chạm trần `2.147.483.647` (càng nhanh chạm nếu bảng có nhiều transaction rollback hoặc `ON CONFLICT` đốt sequence).
- **Cách phát hiện:** Giám sát định kỳ `last_value / 2147483647` của mọi sequence 32-bit và alert khi vượt ngưỡng 60%.
- **Cách sửa:** Luôn khai báo `BIGINT GENERATED ALWAYS AS IDENTITY` ngay từ đầu; với bảng cũ đang chạy thì dùng chiến lược expand/contract ở Mục 4.3.

### 5.3 Dùng `timestamp` không múi giờ cho sự kiện

- **Triệu chứng:** Thời gian đơn hàng nhảy lệch đúng 7 tiếng giữa màn hình web và service báo cáo, hoặc sai lệch sau khi đổi container sang múi giờ UTC.
- **Nguyên nhân:** Cột `timestamp` không mang ngữ cảnh thời điểm tuyệt đối, nên mỗi phiên kết nối với `TimeZone` khác nhau sẽ diễn giải cùng con số theo một giờ khác nhau.
- **Cách phát hiện:** Đối chiếu cột `created_at` với log ứng dụng có kèm offset múi giờ của cùng request, và kiểm tra `data_type = 'timestamp without time zone'`.
- **Cách sửa:** Đổi sang `timestamptz` (MySQL: `DATETIME` quy ước UTC) và dùng `Instant`/`OffsetDateTime` phía Java.

### 5.4 Lưu `UUIDv4` dạng `VARCHAR(36)` làm Primary Key

- **Triệu chứng:** Dung lượng bảng và index phình to bất thường; tốc độ `INSERT` giảm mạnh và I/O ổ đĩa tăng vọt khi bảng vượt vài chục triệu dòng.
- **Nguyên nhân:** Lưu chuỗi tốn 37–40 byte thay vì 16 byte nhị phân (và làm phình toàn bộ index phụ trên MySQL InnoDB); đồng thời tính ngẫu nhiên của `UUIDv4` gây Page Split và rớt buffer cache liên tục trên B-Tree.
- **Cách phát hiện:** Kiểm tra `pg_column_size(id)` và kích thước index bằng `pg_indexes_size('table_name')`; kiểm tra phiên bản UUID (chữ số đầu nhóm 3 là `4` thay vì `7`).
- **Cách sửa:** Dùng kiểu nhị phân `uuid` (MySQL `BINARY(16)`) và chuyển sang **`UUIDv7`** có tiền tố thời gian, hoặc tách PK nội bộ `bigint` + `public_id uuid`.

### 5.5 MySQL tắt strict mode cắt cụt dữ liệu im lặng

- **Triệu chứng:** Mã SKU bị mất ký tự cuối, ngày không hợp lệ biến thành `0000-00-00` mà log ứng dụng hoàn toàn yên ắng.
- **Nguyên nhân:** Cấu hình `sql_mode` cũ bị thiếu `STRICT_TRANS_TABLES` và `STRICT_ALL_TABLES`.
- **Cách phát hiện:** Chạy `SELECT @@GLOBAL.sql_mode, @@SESSION.sql_mode;` và chạy `SHOW WARNINGS` sau các lệnh ghi nghi ngờ.
- **Cách sửa:** Bật strict mode trên staging trước để bắt và sửa mọi câu ghi vượt kích thước, sau đó áp dụng lên production bằng `SET PERSIST`.

## 6. Trade-off, so sánh và khi nào không dùng

Bảng tổng hợp chọn nhanh kiểu dữ liệu cho cả PostgreSQL 16+ lẫn MySQL 8.4 (viết tập trung một lần để tra cứu khi viết migration):

| Loại dữ liệu | PostgreSQL (khuyên dùng) | MySQL 8.4 (khuyên dùng) | Kiểu cần tránh |
|---|---|---|---|
| **Khoá chính nội bộ** | `BIGINT GENERATED ALWAYS AS IDENTITY` (8B) | `BIGINT AUTO_INCREMENT` (8B) | `INT` / `SERIAL` cho bảng lớn |
| **ID sinh ở app / lộ ra API** | `UUID` dùng **UUIDv7** (16B) | `BINARY(16)` dùng UUIDv7 | `VARCHAR(36)` (40B), `UUIDv4` làm PK |
| **Tiền tệ** | `NUMERIC(p,s)` hoặc `BIGINT` đồng/xu | `DECIMAL(p,s)` hoặc `BIGINT` | `REAL`, `DOUBLE PRECISION`, `MONEY` |
| **Thời điểm sự kiện** | `TIMESTAMPTZ` (8B) | `DATETIME` (quy ước UTC) | `TIMESTAMP` (PG), `TIMESTAMP` (MySQL sau 2038) |
| **Ngày theo lịch** | `DATE` (4B) | `DATE` | Chuỗi `'2026-12-19'` |
| **Chuỗi có độ dài nghiệp vụ** | `VARCHAR(n)` | `VARCHAR(n)` `utf8mb4` | `CHAR(n)` (trừ mã cố định), MySQL `utf8` |
| **Văn bản tự do** | `TEXT` | `TEXT` `utf8mb4` | `VARCHAR(255)` chọn bừa không lý do |
| **Thuộc tính linh hoạt** | `JSONB` + GIN index | `JSON` + generated column | `JSON` thuần (PG), chuỗi `TEXT` |
| **Cờ đúng/sai** | `BOOLEAN` (1B) | `BOOLEAN` + `CHECK` | `CHAR(1)` `'Y'/'N'`, `INT` 0/1 |
| **Trạng thái cố định** | `TEXT + CHECK` (hay đổi) / `ENUM` (ít đổi) | `ENUM` hoặc bảng tra cứu | `TEXT` trần không ràng buộc |

**Khi nào KHÔNG cần tối ưu byte quá mức (tránh tối ưu sớm):**
- **Bảng cấu hình nhỏ vài trăm dòng hoặc prototype ngắn hạn:** Đừng tốn thời gian đong đếm từng byte alignment hay tranh cãi `smallint` vs `int`. Tuy nhiên, **ba thứ vẫn phải đúng ngay từ ngày đầu**: tiền (`numeric`/`bigint`), ID (`bigint`/`uuid`), và thời điểm (`timestamptz`).
- **Đừng ép dùng `ENUM` cho danh sách trạng thái hay thay đổi:** Nếu sản phẩm mới đang đổi luồng trạng thái mỗi sprint, dùng `TEXT + CHECK` hoặc bảng tra cứu sẽ rẻ hơn nhiều so với phải xoay xở vì PostgreSQL không cho `DROP VALUE` khỏi `ENUM`.

Cây quyết định nhanh khi thêm một cột mới vào bảng:

```text
Thêm cột mới vào migration?
  |-- Tiền tệ?         -> NUMERIC(p,s) hoặc BIGINT (không float!)
  |-- ID / FK?         -> BIGINT identity (lộ API: thêm UUIDv7)
  |-- Thời điểm?       -> TIMESTAMPTZ (MySQL: DATETIME lưu UTC)
  |-- Ngày trên lịch?  -> DATE (Java: LocalDate)
  |-- Chuỗi?           -> Có chuẩn dài -> VARCHAR(n); còn lại TEXT
  |-- Tập trạng thái?  -> Hay đổi -> TEXT+CHECK; cố định -> ENUM
  +-- Biến thiên?      -> JSONB (cột cốt lõi vẫn tách cột chuẩn)
  [Xếp cột 8B -> 4B -> 2B -> 1B -> varlena để tránh padding thừa]
```

## 7. Checklist khi Review PR Migration và Entity

Dùng 6 câu kiểm tra này khi review PR có file SQL migration hoặc JPA Entity mới:

- **Ba cột sống còn đã đúng kiểu chưa?** Tiền dùng `numeric`/`bigint` (`BigDecimal`/`long`), ID dùng `bigint`/`uuid` (`Long`/`UUID`), thời điểm dùng `timestamptz` (`Instant`/`OffsetDateTime`).
- **Có cột `UUID` nào đang lưu bằng `VARCHAR(36)` hoặc sinh bằng `UUIDv4` làm PK bảng lớn không?** Yêu cầu chuyển sang kiểu nhị phân `uuid` và dùng `UUIDv7` (hoặc tách PK `bigint` + `public_id uuid`).
- **Cột `numeric(p, s)` có đúng `s` theo đơn vị tiền và Java đã làm tròn tường minh chưa?** Tránh để PostgreSQL làm tròn im lặng phần thập phân thừa.
- **Nếu tạo bảng lớn (hàng chục triệu dòng), thứ tự cột đã gom nhóm kích thước hợp lý chưa?** Tránh đặt xen kẽ `boolean` với `bigint`/`timestamptz` gây lãng phí byte padding.
- **Có đang dùng `json` thay vì `jsonb` trên PostgreSQL, hoặc nhồi cột hay lọc (`status`, `price`) vào trong `jsonb` không?**
- **Trên MySQL, đã kiểm tra `utf8mb4`, `STRICT_TRANS_TABLES`, và tránh `TIMESTAMP` cho ngày tương lai sau 2038 chưa?**

## 8. Góc phỏng vấn

:::interview "Lưu số tiền trong database bằng kiểu gì? Vì sao không dùng `float` hay `double`?"
Trả lời đi từ bản chất biểu diễn số xuống thiết kế thực tế:

1. **Vì sao không dùng `float`/`double precision`:** Số thực dấu phẩy động lưu theo chuẩn nhị phân IEEE 754 nên không thể biểu diễn chính xác `0.1`. Trên PostgreSQL, `sum(0.1::float8)` 10 lần ra `0.9999999999999999` và `0.1::float8 + 0.2::float8 = 0.3::float8` trả về `false`. Cộng hàng triệu giao dịch sẽ tích luỹ sai số đối soát ngân hàng và làm hỏng các phép so sánh bằng.
2. **Hai phương án chuẩn:** Dùng **`numeric(p, s)`** (`DECIMAL` trên MySQL) với `s` đúng đơn vị tiền tệ (`numeric(14,0)` cho VND, `numeric(14,2)` cho USD), hoặc **`bigint`** lưu theo đơn vị nhỏ nhất (đồng, cent — cố định 8 byte, tính toán nguyên siêu nhanh).
3. **Đồng bộ phía Java và ràng buộc:** Ánh xạ sang `BigDecimal` hoặc `long`, kèm `CHECK (amount >= 0)` và cột mã tiền tệ `currency CHAR(3)` (ISO 4217) nếu hỗ trợ đa ngoại tệ. Tránh kiểu `money` của PostgreSQL vì phụ thuộc `lc_monetary`.

**Follow-up hay gặp:**
- *"Khi nào nên chọn `bigint` đơn vị nhỏ nhất thay vì `numeric`?"* → Khi hệ thống là sổ cái thanh toán hoặc ví điện tử cần cộng trừ tốc độ cao, dung lượng cố định 8 byte, và chỉ xử lý các đơn vị tiền chuẩn đã quy ước hệ số (như VND hệ số 1, USD hệ số 100). Khi bài toán cần tính tỷ giá, thuế suất, lãi suất có nhiều chữ số thập phân biến đổi, `numeric` an toàn và dễ đọc hơn.
- *"Làm tròn tiền nên để ứng dụng hay database làm?"* → Bắt buộc làm tròn tường minh ở **ứng dụng** bằng `BigDecimal.setScale(scale, RoundingMode.HALF_UP)` (hoặc quy tắc kế toán quy định) trước khi lưu. Không ỷ lại vào database vì `numeric(12,0)` trên PostgreSQL sẽ làm tròn im lặng `1234.56` thành `1235` mà không hề báo lỗi.

**Bị trừ điểm:** Nói "dùng `double` vì tính nhanh hơn và tốn ít bộ nhớ hơn", hoặc quên mất việc phải dùng `BigDecimal` ở tầng Java Entity.
:::

:::interview "`timestamp` và `timestamptz` khác nhau thế nào? Lưu thời điểm đặt hàng bằng kiểu nào?"
Cả `timestamp` và `timestamptz` trên PostgreSQL đều chiếm đúng **8 byte** trên đĩa — khác biệt nằm ở ngữ nghĩa lưu trữ:
- **`timestamp` (không múi giờ):** Lưu trần con số ngày giờ nhận vào mà không biết múi giờ. Nếu service đặt hàng chạy phiên `Asia/Ho_Chi_Minh` ghi `'10:00'`, rồi service báo cáo chạy phiên `UTC` đọc ra vẫn thấy `'10:00'` và hiểu là `10:00 UTC` — lệch ngay 7 tiếng.
- **`timestamptz` (thời điểm tuyệt đối):** Quy đổi đầu vào sang **UTC** để lưu bên trong, và tự chuyển hiển thị theo múi giờ của phiên đọc (`10:00+07` ở phiên Việt Nam và `03:00+00` ở phiên UTC là cùng một khoảnh khắc).

Do đó, mọi cột biểu diễn "lúc sự kiện xảy ra" (đặt hàng, thanh toán, đăng nhập) trên PostgreSQL phải dùng **`timestamptz`** và ánh xạ sang `Instant` hoặc `OffsetDateTime` trong Java (tránh `LocalDateTime`). Trên MySQL, dùng `DATETIME` kèm quy ước lưu giờ UTC.

**Follow-up hay gặp:**
- *"Làm sao chuyển một cột `timestamp` đã có dữ liệu trên production sang `timestamptz`?"* → Trước hết phải xác định chính xác dữ liệu cũ đang mang múi giờ nào. Nếu đồng nhất (ví dụ toàn bộ là giờ Việt Nam), dùng `ALTER COLUMN created_at TYPE timestamptz USING created_at AT TIME ZONE 'Asia/Ho_Chi_Minh'`. Với bảng lớn cần không downtime, áp dụng expand/contract: thêm cột `timestamptz` mới, ghi kép qua trigger/code, backfill theo lô bằng `AT TIME ZONE`, rồi đổi tên cột.
- *"Vì sao `TIMESTAMP` của MySQL lại bị chặn ở năm 2038?"* → Vì MySQL lưu `TIMESTAMP` dưới dạng số giây 32-bit có dấu tính từ Epoch `1970-01-01 00:00:00 UTC`, chạm trần tối đa vào `2038-01-19 03:14:07 UTC` và báo `ERROR 1292` nếu vượt quá. Các mốc ngày tương lai trên MySQL phải dùng `DATETIME` (phạm vi năm 1000–9999).

**Bị trừ điểm:** Khẳng định "`timestamptz` tốn nhiều bộ nhớ hơn `timestamp` vì phải lưu thêm chuỗi múi giờ", hoặc ánh xạ `timestamptz` sang `LocalDateTime` trong Spring Boot.
:::

## Key takeaways

- Kiểu dữ liệu là ràng buộc rẻ nhất nhưng đắt nhất khi phải đổi trên bảng lớn; tiền, ID và thời điểm bắt buộc phải chọn đúng ngay từ migration đầu tiên.
- PostgreSQL căn lề cột trên Heap page theo 8B/4B/2B/1B: sắp cột từ lớn xuống nhỏ (Column Tetris) giúp tránh lãng phí hàng gigabyte padding trên bảng lớn.
- Tiền luôn dùng `numeric(p, s)` hoặc `bigint` đơn vị nhỏ nhất (Java `BigDecimal`/`long`); `float`/`double` gây sai số nhị phân và `numeric` làm tròn im lặng.
- ID mặc định dùng `bigint identity`; nếu dùng UUID, luôn lưu kiểu nhị phân 16 byte (tránh `VARCHAR(36)` 40 byte) và ưu tiên `UUIDv7` để tránh Page Split.
- Thời điểm sự kiện trên PG luôn dùng `timestamptz` (8B, ngang `timestamp`) kèm `Instant`; trên MySQL dùng `DATETIME` (UTC), bật strict mode và `utf8mb4`.
- Dùng `jsonb` (nhị phân, hỗ trợ GIN) cho thuộc tính biến thiên theo loại, nhưng mọi cột nghiệp vụ cốt lõi vẫn phải giữ kiểu tường minh và ràng buộc chuẩn.
