---
id: art-database-data-types
slug: database-data-types
title: "Chọn kiểu dữ liệu trong database: số, tiền, chuỗi, thời gian, id và JSON"
summary: "Chọn kiểu cột đúng ngay từ đầu: numeric và số thực cho tiền, int và bigint, varchar và text, timestamp và timestamptz, bigint hay UUID làm khoá, json và jsonb; khác biệt PostgreSQL và MySQL, kèm số đo thật."
topic: database
subtopic: "Data modeling"
level: basic
readTimeMin: 29
tags: [database, data-types, numeric, timestamptz, uuid, postgresql, mysql]
updatedAt: 2026-12-06
relatedQuestions: [q-database-35, q-database-36]
relatedArticles: [database-relational-basics, database-schema-design, database-null-semantics, database-upsert-batch-writes, database-jdbc-basics]
---

Kiểu dữ liệu của một cột thường được chọn trong vài giây khi viết migration đầu tiên, rồi sống cùng hệ thống nhiều năm. Chọn sai thì hậu quả đến chậm và đắt: tổng tiền lệch một đồng vì dùng số thực, id tràn ở 2,1 tỉ đơn hàng, giờ đặt hàng lệch 7 tiếng sau khi chuyển server sang múi giờ khác, MySQL từ chối mọi ngày sau năm 2038. Đổi kiểu cột trên bảng lớn lại là một trong những migration khó nhất. Bài này đi qua các nhóm kiểu dữ liệu hay dùng nhất với các bài toán của ShopNow, mọi hành vi đã chạy thử trên PostgreSQL 17 và MySQL 8.4.

## 1. Tổng quan: chọn kiểu dữ liệu là gì và vì sao quan trọng

Mục này trả lời: kiểu dữ liệu quyết định những gì, những sự cố nào đến từ kiểu sai, và nguyên tắc chọn chung.

### 1.1 Vấn đề cần giải quyết

Trong ba năm vận hành, **ShopNow** gặp các sự cố đều bắt nguồn từ kiểu cột:

- **Tổng doanh thu lệch vài đồng** so với báo cáo của cổng thanh toán. Cột `amount` kiểu `double precision`; cộng hàng triệu giá trị sinh sai số làm tròn.
- **Id đơn hàng sắp tràn.** Bảng `order_events` dùng `serial` (số nguyên 32 bit); sau ba năm, id đã qua 1,9 tỉ, gần trần 2.147.483.647.
- **Giờ đặt hàng lệch 7 tiếng.** Cột `created_at` kiểu `timestamp` (không múi giờ). Khi một service mới đặt múi giờ phiên làm việc là UTC thay vì `Asia/Ho_Chi_Minh`, mọi đơn của service đó lưu giờ UTC như giờ địa phương.
- **MySQL từ chối ngày hết hạn bảo hành.** Cột `warranty_until` kiểu `TIMESTAMP` không nhận ngày sau tháng 1 năm 2038.
- **Mã sản phẩm bị cắt.** Một bảng cũ trên MySQL chạy chế độ không strict: mã 12 ký tự lưu vào `varchar(10)` bị cắt im lặng.
- **Khoá chính UUID làm bảng phình to và chèn chậm.** Một bảng sự kiện dùng UUID ngẫu nhiên lưu dạng `varchar(36)`.

### 1.2 Kiểu dữ liệu là gì

**Kiểu dữ liệu** của một cột quyết định bốn thứ:

1. **Tập giá trị hợp lệ**: `int` từ −2.147.483.648 tới 2.147.483.647; `varchar(20)` tối đa 20 ký tự.
2. **Cách so sánh và tính toán**: `numeric` cộng chính xác, `double precision` cộng gần đúng; `timestamptz` so sánh theo thời điểm tuyệt đối.
3. **Kích thước lưu trữ**: mỗi dòng, mỗi index, mỗi lần đọc từ đĩa.
4. **Cách database từ chối dữ liệu sai**: báo lỗi, hay âm thầm cắt, làm tròn.

Kiểu dữ liệu là **ràng buộc đầu tiên** của schema: một cột `date` không bao giờ chứa "31/02"; một cột `bigint` không bao giờ chứa chữ. Database kiểm tra điều đó cho mọi đường ghi, kể cả script sửa dữ liệu chạy tay.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới các ô trong một tủ đồ nghề được cắt khuôn theo dụng cụ: ô cờ lê chỉ vừa cờ lê, ô tua vít chỉ vừa tua vít. Khuôn quá nhỏ thì dụng cụ lớn hơn sau này không vừa (id tràn); khuôn hình dạng sai thì dụng cụ nằm lệch (tiền bằng số thực); khuôn không ghi rõ đơn vị thì người dùng hiểu nhầm (giờ không có múi giờ). Đổi khuôn khi tủ đã đầy đồ là việc lớn.

Phép so sánh đúng ở chỗ: kiểu cột định hình và giới hạn dữ liệu từ đầu, đổi về sau tốn kém. Nó thiếu một điểm: database có thể tự "uốn" dữ liệu cho vừa khuôn (cắt chuỗi, làm tròn) nếu cấu hình cho phép, và đó là loại lỗi nguy hiểm nhất vì không ai thấy.

**Vị trí trong hệ thống.**

```text
 Ứng dụng (Java)                 Driver JDBC             Database
 BigDecimal  total       ──▶   setBigDecimal   ──▶    numeric(14,0)        tiền: chính xác
 Instant     createdAt   ──▶   setObject       ──▶    timestamptz          thời điểm tuyệt đối
 long        id          ◀──   getLong         ◀──    bigint (identity)    không tràn
 String      sku         ──▶   setString       ──▶    varchar(20) / text   giới hạn rõ ràng
 String json             ──▶   setObject(PGobject)──▶ jsonb               truy vấn được, có index
 Ánh xạ kiểu ở hai đầu phải khớp: double ↔ numeric hay LocalDateTime ↔ timestamptz là nguồn lỗi
```

### 1.3 Dùng để làm gì

Chọn kiểu đúng giúp:

- **Tính đúng** (tiền, số lượng).
- **Không tràn** khi dữ liệu tăng nhiều năm.
- **Hiểu đúng thời gian** qua nhiều service, nhiều múi giờ.
- **Tiết kiệm đĩa và bộ nhớ đệm**: mỗi byte nhân với hàng trăm triệu dòng và mỗi index.
- **Để database bắt lỗi dữ liệu** thay vì ứng dụng phát hiện muộn.

### 1.4 Nguyên tắc chọn chung

| Nguyên tắc | Ví dụ |
|---|---|
| Chọn kiểu theo **ý nghĩa**, không theo "giá trị trông như" | Số điện thoại là chuỗi, không phải số; mã bưu chính là chuỗi |
| Chính xác khi cần chính xác | Tiền: `numeric` hoặc số nguyên đơn vị nhỏ nhất |
| Dư cho tăng trưởng nhiều năm | Id: `bigint`, không `int` |
| Thời điểm có múi giờ | `timestamptz` (PostgreSQL) |
| Cấu hình database để **báo lỗi** khi dữ liệu không vừa | MySQL `STRICT_TRANS_TABLES` |
| Nhỏ vừa đủ, nhưng không tiết kiệm sai chỗ | `smallint` cho số lượng trong giỏ thì được; `int` cho id thì không |

**Khi nào không cần quá cân nhắc:** bảng nhỏ, dữ liệu tạm, prototype. Nhưng ba quyết định nên đúng ngay cả khi đó: tiền, id, thời gian.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Mô hình quan hệ và SQL cốt lõi](database-relational-basics).

- **Mục 2**: thuật ngữ và mô hình tư duy "kiểu là ràng buộc rẻ nhất".
- **Mục 3**: số nguyên và tràn, tiền với `numeric` và số thực, chuỗi và giới hạn độ dài, thời gian và múi giờ, khoá chính `bigint` hay UUID, JSON, enum và boolean.
- **Mục 4**: bảng đơn hàng của ShopNow, ánh xạ sang Java, đổi `int` thành `bigint` trên bảng lớn, sửa cột thời gian, cấu hình MySQL strict, kiểm tra kiểu bằng test.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **numeric(p, s)** / **decimal** | Số thập phân chính xác, p chữ số, s chữ số sau dấu phẩy | `numeric(14,2)` |
| **double precision** / **float8** | Số thực dấu phẩy động 64 bit, gần đúng | Toạ độ, phép đo |
| **serial / bigserial** | Cột số nguyên tự tăng (PostgreSQL, cách cũ) | `bigserial` |
| **identity** | Cột tự tăng theo chuẩn SQL (PostgreSQL 10+) | `bigint generated always as identity` |
| **varchar(n)** | Chuỗi tối đa n ký tự | `varchar(20)` |
| **text** | Chuỗi không giới hạn độ dài (PostgreSQL) | Mô tả sản phẩm |
| **timestamp** | Ngày giờ **không** múi giờ | `2026-12-05 10:00` |
| **timestamptz** | Thời điểm tuyệt đối, hiển thị theo múi giờ phiên | `2026-12-05 10:00+07` |
| **jsonb** | JSON lưu dạng nhị phân đã phân tích (PostgreSQL) | Thuộc tính sản phẩm |
| **strict mode** | MySQL báo lỗi thay vì cắt/làm tròn dữ liệu không hợp lệ | `STRICT_TRANS_TABLES` |

**Mô hình tư duy: kiểu dữ liệu là ràng buộc rẻ nhất và khó đổi nhất.**

```text
 Rẻ nhất:   database kiểm tra mọi dòng, mọi đường ghi, không cần code
 Khó đổi:   ALTER COLUMN TYPE trên bảng lớn thường viết lại cả bảng và giữ khoá mạnh
 Hệ quả:    ba quyết định phải đúng từ ngày đầu
              tiền   → numeric (hoặc bigint đơn vị nhỏ nhất), không float
              id     → bigint, không int
              thời gian → timestamptz, lưu thời điểm tuyệt đối
            các kiểu khác: chọn theo ý nghĩa, để database từ chối dữ liệu sai
```

## 3. Cơ chế hoạt động

Mục này đi qua bảy nhóm kiểu: số nguyên, tiền và số thực, chuỗi, thời gian, khoá chính, JSON, enum và boolean.

### 3.1 Số nguyên và tràn số

| Kiểu | Byte | Khoảng giá trị |
|---|---|---|
| `smallint` | 2 | −32.768 tới 32.767 |
| `integer` (`int`) | 4 | khoảng ±2,1 tỉ |
| `bigint` | 8 | khoảng ±9,2 × 10¹⁸ |

Đã thử trên PostgreSQL 17: chèn `2147483648` vào cột `int` báo `ERROR: integer out of range`. PostgreSQL và MySQL strict mode đều **báo lỗi** khi tràn, không quay vòng; nhưng lỗi xảy ra **tại runtime**, khi sequence của bảng chạm trần, tức là vào một ngày bất kỳ sau nhiều năm, mọi lệnh chèn vào bảng đó thất bại cùng lúc. Đó là sự cố "id sắp tràn" của ShopNow.

Với id, `bigint` tốn thêm 4 byte mỗi dòng (và mỗi dòng index, mỗi khoá ngoại trỏ tới nó), nhưng không bao giờ tràn trong thực tế. `int` cho id chỉ hợp lý với bảng tra cứu nhỏ (danh mục, tỉnh thành).

Sequence còn có "lỗ hổng": giá trị đã cấp không được trả lại khi transaction rollback hoặc khi `INSERT ... ON CONFLICT` không chèn (bài [Upsert và ghi theo lô](database-upsert-batch-writes)). Vì vậy id **không** phải số đếm liên tục; không dùng `max(id)` làm số đơn hàng.

**Hệ quả thực tế:** id là `bigint`; giám sát sequence của các bảng `int` cũ (`last_value` so với trần) trước khi quá muộn.

### 3.2 Tiền: numeric hay số thực

Số thực (`real`, `double precision`) lưu giá trị nhị phân gần đúng: `0.1` không biểu diễn chính xác được. Đã thử trên PostgreSQL 17:

```text
select sum(0.1::float8), sum(0.1::numeric) from generate_series(1,10);
  → 0.9999999999999999 | 1.0
select 0.1::float8 + 0.2::float8 = 0.3::float8, 0.1::numeric + 0.2 = 0.3;
  → false | true
```

MySQL cho kết quả tương tự: `0.1e0 + 0.2e0 = 0.3e0` trả `0`, trong khi `0.1 + 0.2 = 0.3` (literal thập phân là `DECIMAL`) trả `1`.

Cộng hàng triệu giá trị tiền bằng số thực tích luỹ sai số: đó là sự cố "doanh thu lệch vài đồng". Hai cách đúng:

- **`numeric(p, s)`**: chính xác tuyệt đối trong phạm vi p, s. Với tiền đồng (không có phần lẻ), `numeric(14,0)`; với tiền có xu, `numeric(14,2)`. Đã thử: chèn `1234.56` vào `numeric(12,0)` lưu thành **`1235`**: PostgreSQL **làm tròn** phần thập phân thừa mà không báo lỗi (chỉ báo lỗi khi phần nguyên vượt p − s chữ số). Chọn `s` đúng với đơn vị tiền.
- **`bigint` theo đơn vị nhỏ nhất** (đồng, xu): nhanh, gọn (8 byte), cộng trừ chính xác; ứng dụng chịu trách nhiệm quy đổi khi hiển thị. Đây là cách nhiều hệ thống thanh toán dùng.

`numeric` tính chậm hơn số nguyên và tốn chỗ thay đổi theo số chữ số (đã đo `pg_column_size`: `1.5::numeric` 10 byte, `1234567.89::numeric` 12 byte, so với 8 byte của `bigint`), nhưng với cột tiền thì khác biệt này không đáng kể so với lợi ích chính xác.

Kiểu `money` của PostgreSQL phụ thuộc cấu hình `lc_monetary` khi hiển thị và không được khuyên dùng.

**Hệ quả thực tế:** tiền luôn là `numeric` hoặc `bigint` đơn vị nhỏ nhất; số thực chỉ cho phép đo, toạ độ, điểm số mà sai số nhỏ chấp nhận được.

### 3.3 Chuỗi: varchar, text, char

Trong PostgreSQL, `varchar(n)`, `varchar` và `text` có **cùng cách lưu và cùng hiệu năng**; khác nhau chỉ ở việc `varchar(n)` kiểm tra độ dài. Đã thử: chèn chuỗi 7 ký tự vào `varchar(5)` báo `ERROR: value too long for type character varying(5)`.

`n` là số **ký tự**, không phải byte: `varchar(20)` chứa được 20 ký tự tiếng Việt có dấu (mỗi ký tự 2–3 byte trong UTF-8).

`char(n)` đệm khoảng trắng tới n ký tự: đã thử `'ab'::char(5)` có `length` 2 nhưng `octet_length` 5, và `'ab'::char(5) = 'ab  '::char(5)` là `true` vì khoảng trắng cuối bị bỏ khi so sánh. Hầu như không có lý do dùng `char(n)` cho dữ liệu mới.

MySQL khác ở hai điểm:

- Ở **strict mode** (mặc định của MySQL 8.4: `STRICT_TRANS_TABLES`), chuỗi quá dài báo lỗi. Đã thử: `ERROR 1406 (22001): Data too long for column 'code'`. Ở chế độ không strict (cấu hình cũ, nâng cấp từ 5.x), chuỗi bị **cắt** kèm một cảnh báo mà ứng dụng hầu như không bao giờ đọc. Đó là sự cố "mã sản phẩm bị cắt".
- `VARCHAR(n)` tính độ dài tối đa của index theo byte, và bảng mã `utf8mb4` (4 byte mỗi ký tự) ảnh hưởng tới giới hạn đó; dùng `utf8mb4` cho tiếng Việt và emoji, không dùng `utf8` (thực chất là `utf8mb3`, không chứa emoji).

**Hệ quả thực tế:** dùng `varchar(n)` khi giới hạn có ý nghĩa nghiệp vụ (mã sản phẩm, mã tỉnh), `text` cho văn bản tự do; MySQL luôn bật strict mode và dùng `utf8mb4`.

### 3.4 Thời gian và múi giờ

Đây là nhóm kiểu gây nhầm lẫn nhất.

**PostgreSQL:**

- **`timestamp`** (không múi giờ): lưu đúng con số ngày giờ được đưa vào, không biết đó là giờ ở đâu.
- **`timestamptz`**: lưu **thời điểm tuyệt đối** (nội bộ là UTC); khi nhận vào, chuyển từ múi giờ của chuỗi (hoặc của phiên) sang UTC; khi trả ra, hiển thị theo múi giờ phiên (`TimeZone`). Cả hai đều 8 byte (đã đo `pg_column_size(now())` = 8).

Đã thử: với phiên `Asia/Ho_Chi_Minh`, chèn `'2026-12-05 10:00'` vào cả hai cột; đổi phiên sang `UTC` rồi đọc lại:

```text
phiên Asia/Ho_Chi_Minh:  at_ts = 2026-12-05 10:00:00   at_tz = 2026-12-05 10:00:00+07
phiên UTC:               at_ts = 2026-12-05 10:00:00   at_tz = 2026-12-05 03:00:00+00
```

`at_tz` vẫn là cùng một thời điểm, chỉ hiển thị khác; `at_ts` thì không đổi con số, nên ai đọc nó với giả định múi giờ khác sẽ hiểu sai 7 tiếng. Đó là sự cố "giờ đặt hàng lệch 7 tiếng": một service ghi `timestamp` bằng giờ UTC, service khác hiểu là giờ Việt Nam.

**MySQL:**

- **`DATETIME`**: như `timestamp` của PostgreSQL (không múi giờ), khoảng năm 1000 tới 9999.
- **`TIMESTAMP`**: chuyển theo múi giờ phiên như `timestamptz`, nhưng chỉ tới **2038-01-19 03:14:07 UTC** (số giây 32 bit). Đã thử chèn `'2038-01-20 00:00:00'`: `ERROR 1292: Incorrect datetime value`, trong khi `DATETIME` nhận bình thường. Đó là sự cố "ngày hết hạn bảo hành".

Nguyên tắc chung cho mọi database:

1. **Thời điểm một sự việc xảy ra** (đặt hàng, thanh toán, đăng nhập): lưu thời điểm tuyệt đối (`timestamptz`; với MySQL, `DATETIME` chứa giờ **UTC** theo quy ước, hoặc `TIMESTAMP` nếu chắc chắn không vượt 2038).
2. **Ngày giờ theo lịch địa phương không gắn thời điểm** (giờ mở cửa cửa hàng "9:00 hằng ngày", ngày sinh): `date`, `time`, hoặc `timestamp` không múi giờ kèm cột múi giờ riêng nếu cần.
3. Ứng dụng Java: `Instant` hoặc `OffsetDateTime` cho thời điểm; `LocalDate`/`LocalDateTime` cho lịch địa phương.

**Hệ quả thực tế:** mọi cột "lúc xảy ra" trong PostgreSQL là `timestamptz`; trong MySQL, quy ước UTC rõ ràng và tránh `TIMESTAMP` cho ngày tương lai xa.

### 3.5 Khoá chính: bigint hay UUID

| | `bigint` identity | UUID ngẫu nhiên (v4) | UUID theo thời gian (v7) |
|---|---|---|---|
| Kích thước | 8 byte | 16 byte (`uuid`), 36+ byte nếu lưu chuỗi | 16 byte |
| Sinh ở đâu | Database (sequence) | Ứng dụng hoặc database | Ứng dụng hoặc database |
| Thứ tự chèn vào B-Tree | Tăng dần: luôn chèn cuối | **Ngẫu nhiên**: chèn khắp index | Gần tăng dần |
| Đoán được | Có (id tuần tự) | Không | Một phần (lộ thời gian) |
| Gộp dữ liệu nhiều nguồn | Dễ trùng | Không trùng | Không trùng |

Đã đo `pg_column_size`: `gen_random_uuid()` kiểu `uuid` là 16 byte, cùng giá trị dạng `text` là **40 byte**. Lưu UUID dạng chuỗi (`varchar(36)`) như bảng sự kiện của ShopNow tốn gấp 2,5 lần mỗi dòng và mỗi mục index, so sánh chậm hơn, và với UUID ngẫu nhiên, mỗi lần chèn rơi vào một trang ngẫu nhiên của index, làm tách trang và giảm hiệu quả bộ nhớ đệm. Đó là sự cố "khoá chính UUID làm bảng phình và chậm".

Lựa chọn thực tế:

- **Mặc định `bigint generated always as identity`** cho bảng nội bộ.
- **UUID** khi id phải sinh ở ứng dụng trước khi chèn (để idempotency, để gửi ra ngoài), khi gộp dữ liệu nhiều nguồn, hoặc khi không muốn lộ số lượng: dùng kiểu `uuid` (MySQL: `BINARY(16)`), ưu tiên **UUIDv7** (có trong PostgreSQL 18 qua `uuidv7()`; trước đó sinh ở ứng dụng) để chèn gần tuần tự.
- Có thể kết hợp: khoá chính `bigint` nội bộ, cột `public_id uuid unique` để lộ ra API.

Chi tiết về sinh id phân tán nằm ở bài [Sinh id duy nhất](system-design-id-generation).

**Hệ quả thực tế:** UUID luôn lưu bằng kiểu nhị phân 16 byte, không bằng chuỗi; ưu tiên v7 khi dùng làm khoá chính.

### 3.6 JSON và jsonb

PostgreSQL có hai kiểu JSON:

- **`json`**: lưu nguyên văn chuỗi, kiểm tra cú pháp, giữ khoảng trắng, thứ tự khoá và khoá trùng.
- **`jsonb`**: lưu dạng nhị phân đã phân tích; bỏ khoảng trắng, sắp lại khoá, **giữ giá trị cuối** của khoá trùng; hỗ trợ toán tử truy vấn (`@>`, `?`, `->>`) và index GIN.

Đã thử: `'{"a":1,"a":2}'` dạng `json` giữ nguyên `{"a":1,"a":2}`, dạng `jsonb` thành `{"a": 2}`; `'{"b":1, "a":2}'::jsonb` thành `{"a": 2, "b": 1}`.

Gần như luôn chọn `jsonb`. Dùng JSON cho phần **thật sự linh hoạt** (thuộc tính khác nhau theo loại sản phẩm: màu, kích cỡ, dung lượng), không cho các trường mà mọi dòng đều có và hay lọc theo (giá, trạng thái, khách hàng): những trường đó là cột thường, có kiểu, có ràng buộc, có thống kê cho planner. Index GIN cho `jsonb` ở bài [Index nâng cao](database-index-advanced).

MySQL có kiểu `JSON` (lưu nhị phân, tương tự `jsonb`), truy vấn bằng `->>` và index qua cột sinh (generated column).

**Hệ quả thực tế:** `jsonb` cho thuộc tính linh hoạt; trường nghiệp vụ cốt lõi là cột có kiểu.

### 3.7 Enum, boolean và kiểm tra giá trị

Ba cách giới hạn một cột trạng thái vào tập giá trị:

| Cách | Thêm giá trị | Bớt giá trị | Thứ tự | Ghi chú |
|---|---|---|---|---|
| `enum` (PostgreSQL `CREATE TYPE ... AS ENUM`) | `ALTER TYPE ... ADD VALUE` | **Không** | Theo khai báo | 4 byte |
| `text` + `CHECK (status in (...))` | Đổi constraint | Đổi constraint (kiểm tra dữ liệu cũ) | Theo chữ cái | Linh hoạt |
| Bảng tra cứu + khoá ngoại | Thêm dòng | Xoá dòng (nếu không còn tham chiếu) | Tuỳ ý | Có thêm thuộc tính (tên hiển thị) |

Đã thử trên PostgreSQL 17: `ALTER TYPE order_status ADD VALUE 'CANCELLED'` chạy được; `ALTER TYPE order_status DROP VALUE 'PAID'` báo `ERROR: dropping an enum value is not implemented`; enum so sánh theo thứ tự khai báo (`'SHIPPED' > 'PAID'` là `true`). Với `CHECK`, chèn `'paid'` (chữ thường) bị từ chối: `violates check constraint`.

`boolean` (1 byte) cho cờ có/không; tránh dùng `char(1)` 'Y'/'N' hay số 0/1 trong PostgreSQL. MySQL `BOOLEAN` thực chất là `TINYINT(1)`, nhận cả giá trị 2, 3: dùng `CHECK` nếu cần chặt.

Sơ đồ dưới đây theo một đơn hàng có thời điểm tạo đi qua hai service đặt múi giờ phiên khác nhau, so sánh `timestamp` với `timestamptz`.

```flow
title: Cùng một thời điểm đặt hàng qua hai service khác múi giờ phiên
actors: checkout-service (phiên Asia/Ho_Chi_Minh), PostgreSQL, report-service (phiên UTC)
checkout-service (phiên Asia/Ho_Chi_Minh) -> PostgreSQL: INSERT created_ts, created_tz = '2026-12-05 10:00' | Khách đặt lúc 10:00 giờ Việt Nam.
PostgreSQL -> PostgreSQL: created_tz lưu 03:00 UTC; created_ts lưu đúng con số 10:00, không biết múi giờ
report-service (phiên UTC) -> PostgreSQL: SELECT created_ts, created_tz
PostgreSQL --> report-service (phiên UTC): created_ts = 10:00 (hiểu là 10:00 UTC: sai 7 tiếng) | Con số không đổi nhưng ý nghĩa đã khác.
PostgreSQL --> report-service (phiên UTC): created_tz = 03:00+00 (đúng thời điểm, hiển thị theo UTC)
note: Báo cáo theo giờ dùng created_ts sẽ dồn đơn buổi sáng sang buổi chiều; created_tz luôn cho cùng một thời điểm
```

**Hệ quả thực tế:** trạng thái ít thay đổi và có thứ tự thì `enum`; hay thêm bớt thì `text` + `CHECK` hoặc bảng tra cứu.

## 4. Sử dụng trong thực tế

Mục này sửa sáu vấn đề của ShopNow ở mục 1.1. Lệnh đã chạy trên PostgreSQL 17 và MySQL 8.4; code Java dùng JDBC và JPA.

### 4.1 Bảng đơn hàng của ShopNow với kiểu đúng

Bối cảnh: thiết kế lại bảng `orders` cho dịch vụ đơn hàng mới.

```sql
CREATE TYPE order_status AS ENUM ('PLACED', 'PAID', 'SHIPPED', 'DELIVERED', 'CANCELLED');

CREATE TABLE orders (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,   -- không tràn
    public_id     uuid NOT NULL UNIQUE,                              -- lộ ra API, sinh ở ứng dụng (UUIDv7)
    customer_id   bigint NOT NULL,
    status        order_status NOT NULL DEFAULT 'PLACED',
    total_vnd     numeric(14,0) NOT NULL CHECK (total_vnd >= 0),     -- tiền đồng, chính xác
    currency      char(3) NOT NULL DEFAULT 'VND',                    -- mã ISO 4217, đúng 3 ký tự
    note          text,
    attributes    jsonb NOT NULL DEFAULT '{}',                       -- phần linh hoạt
    created_at    timestamptz NOT NULL DEFAULT now(),                -- thời điểm tuyệt đối
    paid_at       timestamptz
);
```

Các quyết định:

- `id bigint identity`: `GENERATED ALWAYS` chặn việc chèn id tay nhầm (muốn chèn tay phải dùng `OVERRIDING SYSTEM VALUE`).
- `total_vnd numeric(14,0)`: tiền đồng không có phần lẻ, 14 chữ số đủ cho 99 nghìn tỉ.
- `currency char(3)`: một trong số ít chỗ `char(n)` hợp lý vì mã luôn đúng 3 ký tự.
- `created_at timestamptz DEFAULT now()`: thời điểm do database cấp, không phụ thuộc đồng hồ của từng service.
- `attributes jsonb`: chỉ cho dữ liệu linh hoạt; trạng thái, khách, tổng tiền là cột có kiểu.

### 4.2 Ánh xạ kiểu sang Java

Bối cảnh: ánh xạ sai giữa Java và database tái tạo lại đúng các lỗi ở trên.

| Cột | Kiểu Java đúng | Tránh |
|---|---|---|
| `bigint` | `long` / `Long` | `int` |
| `numeric` | `BigDecimal` (hoặc `long` nếu đơn vị nhỏ nhất) | `double` |
| `timestamptz` | `Instant` / `OffsetDateTime` | `LocalDateTime`, `java.util.Date` |
| `date` | `LocalDate` | `Date` |
| `uuid` | `UUID` | `String` |
| `jsonb` | `String`/object qua `PGobject` hoặc Hibernate `@JdbcTypeCode(SqlTypes.JSON)` | |

Với JPA/Hibernate 6:

```java
@Entity
@Table(name = "orders")
class OrderEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "public_id", nullable = false, unique = true)
    private UUID publicId;

    @Column(name = "total_vnd", nullable = false, precision = 14, scale = 0)
    private BigDecimal totalVnd;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;                                  // timestamptz ↔ Instant: không lệch múi giờ

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private Map<String, Object> attributes;
}
```

Với JDBC thuần: `ps.setBigDecimal(...)` cho tiền, `ps.setObject(i, instant.atOffset(ZoneOffset.UTC))` hoặc `ps.setObject(i, OffsetDateTime)` cho `timestamptz`, `rs.getObject("created_at", OffsetDateTime.class)` khi đọc. Đặt `hibernate.jdbc.time_zone=UTC` để Hibernate không phụ thuộc múi giờ mặc định của JVM khi làm việc với `LocalDateTime` ở những chỗ còn dùng.

### 4.3 Đổi int thành bigint trên bảng lớn

Bối cảnh: sửa sự cố "id sắp tràn" của bảng `order_events` (int, 1,9 tỉ dòng đã cấp id).

Bước 1, đo mức nguy hiểm:

```sql
SELECT last_value, round(100.0 * last_value / 2147483647, 1) AS percent_used
FROM order_events_id_seq;
```

Bước 2, chọn cách đổi. `ALTER TABLE order_events ALTER COLUMN id TYPE bigint` viết lại toàn bộ bảng và mọi index, giữ khoá `ACCESS EXCLUSIVE` suốt thời gian đó: với bảng hàng trăm GB là hàng giờ downtime. Cách không downtime theo mẫu expand/contract (bài [Migration không downtime](database-zero-downtime-migration)):

1. Thêm cột `id_new bigint` (không mặc định, nhanh).
2. Trigger ghi `id_new = id` cho mọi dòng mới hoặc sửa.
3. Backfill theo lô `UPDATE ... SET id_new = id WHERE id BETWEEN a AND b`.
4. Tạo unique index `CONCURRENTLY` trên `id_new`, thêm ràng buộc `NOT NULL` qua `CHECK ... NOT VALID` rồi `VALIDATE`.
5. Trong một transaction ngắn: đổi tên cột, chuyển khoá chính sang index mới, đổi sequence sang `bigint` (`ALTER SEQUENCE ... AS bigint`).
6. Đổi mọi khoá ngoại trỏ tới bảng này (cùng quy trình).

Đây là lý do quy tắc "id luôn là `bigint`" có giá trị: chi phí 4 byte mỗi dòng từ đầu rẻ hơn rất nhiều so với một dự án migration như trên.

### 4.4 Sửa cột thời gian không múi giờ

Bối cảnh: sửa sự cố "giờ lệch 7 tiếng" trên cột `created_at timestamp`.

Trước tiên xác định dữ liệu cũ đang chứa giờ gì. Nếu biết chắc mọi dòng cũ là giờ Việt Nam:

```sql
ALTER TABLE orders_legacy
    ALTER COLUMN created_at TYPE timestamptz
    USING created_at AT TIME ZONE 'Asia/Ho_Chi_Minh';      -- diễn giải con số cũ là giờ Việt Nam
```

`AT TIME ZONE` biến `timestamp` thành `timestamptz` theo múi giờ chỉ định. Nếu dữ liệu cũ lẫn lộn (một số service ghi UTC), phải tách theo nguồn ghi (cột `source`, khoảng thời gian deploy) và sửa riêng từng phần: không có lệnh nào đoán được. Lệnh này cũng viết lại bảng; với bảng lớn dùng cách thêm cột mới và backfill như mục 4.3.

Kèm theo, đặt múi giờ phiên nhất quán cho mọi service (`TimeZone` của database hoặc tham số kết nối) và ghi rõ quy ước: mọi cột thời điểm là `timestamptz`.

### 4.5 MySQL: strict mode và kiểu thời gian

Bối cảnh: sửa sự cố "mã sản phẩm bị cắt" và "ngày sau 2038".

Kiểm tra và đặt `sql_mode` (MySQL 8.4 mặc định đã strict; hệ thống nâng cấp từ bản cũ hay bị ghi đè):

```sql
SELECT @@GLOBAL.sql_mode, @@SESSION.sql_mode;
-- mặc định 8.4: ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,NO_ZERO_IN_DATE,NO_ZERO_DATE,
--               ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION
SET PERSIST sql_mode = 'ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,NO_ZERO_IN_DATE,NO_ZERO_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION';
```

Đổi cột ngày tương lai từ `TIMESTAMP` sang `DATETIME`:

```sql
ALTER TABLE warranties MODIFY warranty_until DATETIME NOT NULL;   -- giá trị UTC theo quy ước
```

Và dùng `utf8mb4` cho mọi bảng chứa văn bản người dùng:

```sql
ALTER TABLE products CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
```

Bật strict mode trên hệ thống đang chạy có thể làm lộ ra các lệnh ghi lâu nay âm thầm cắt dữ liệu: bật ở staging trước, đọc lỗi, sửa code, rồi mới bật production.

### 4.6 Kiểm tra kiểu bằng test và review

Bối cảnh: để các quyết định trên không bị đảo ngược trong migration sau.

Một test chạy trên schema thật (Testcontainers với đúng phiên bản database) kiểm tra quy ước bằng `information_schema`:

```sql
-- Cột id hoặc *_id không phải bigint
SELECT table_name, column_name, data_type
FROM information_schema.columns
WHERE table_schema = 'public'
  AND (column_name = 'id' OR column_name LIKE '%\_id')
  AND data_type NOT IN ('bigint', 'uuid');

-- Cột thời điểm không có múi giờ
SELECT table_name, column_name
FROM information_schema.columns
WHERE table_schema = 'public'
  AND data_type = 'timestamp without time zone';

-- Cột tiền bằng số thực
SELECT table_name, column_name
FROM information_schema.columns
WHERE table_schema = 'public'
  AND data_type IN ('real', 'double precision')
  AND (column_name LIKE '%amount%' OR column_name LIKE '%total%' OR column_name LIKE '%price%');
```

Test khẳng định ba truy vấn trả rỗng (trừ danh sách ngoại lệ có lý do). Khi ai đó thêm migration với `created_at timestamp` hay `amount double precision`, CI báo lỗi ngay trong pull request, trước khi dữ liệu sai đầu tiên được ghi.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều có chung đặc điểm: không báo lỗi ngay, chỉ lộ ra sau nhiều tháng.

### 5.1 Tiền bằng số thực

- **Triệu chứng:** tổng tiền lệch vài đồng so với đối tác; so sánh `amount = 100.1` không khớp dòng nào.
- **Nguyên nhân:** số thực nhị phân không biểu diễn chính xác số thập phân (mục 3.2).
- **Cách phát hiện:** truy vấn `information_schema` tìm cột tiền kiểu `real`/`double precision`.
- **Cách sửa:** `numeric` hoặc `bigint` đơn vị nhỏ nhất; Java `BigDecimal`.

### 5.2 Id int tràn

- **Triệu chứng:** đột ngột mọi lệnh chèn vào một bảng thất bại với `integer out of range`.
- **Nguyên nhân:** sequence chạm trần 2,1 tỉ của `int` (mục 3.1).
- **Cách phát hiện:** giám sát `last_value` của sequence so với trần kiểu cột.
- **Cách sửa:** `bigint` từ đầu; bảng cũ đổi theo expand/contract (mục 4.3).

### 5.3 timestamp không múi giờ

- **Triệu chứng:** giờ lệch đúng một số tiếng giữa các service hoặc sau khi đổi cấu hình server; báo cáo theo giờ sai.
- **Nguyên nhân:** con số ngày giờ không mang thông tin múi giờ, mỗi bên hiểu một kiểu (mục 3.4).
- **Cách phát hiện:** so `created_at` với log có múi giờ của cùng sự kiện.
- **Cách sửa:** `timestamptz`; chuyển dữ liệu cũ bằng `AT TIME ZONE` khi biết nguồn gốc.

### 5.4 MySQL không strict cắt dữ liệu

- **Triệu chứng:** dữ liệu bị cắt, ngày `0000-00-00`, số bị làm tròn, không có lỗi trong log ứng dụng.
- **Nguyên nhân:** `sql_mode` không có `STRICT_TRANS_TABLES` (mục 3.3).
- **Cách phát hiện:** `SELECT @@sql_mode`; `SHOW WARNINGS` sau lệnh ghi.
- **Cách sửa:** bật strict mode, sửa code theo lỗi lộ ra.

### 5.5 UUID lưu dạng chuỗi

- **Triệu chứng:** bảng và index lớn gấp nhiều lần dự kiến; chèn chậm dần khi bảng lớn.
- **Nguyên nhân:** 36 ký tự thay vì 16 byte; UUID ngẫu nhiên chèn rải khắp B-Tree (mục 3.5).
- **Cách phát hiện:** `pg_column_size`, kích thước index; kiểu cột `varchar(36)`/`char(36)`.
- **Cách sửa:** kiểu `uuid` (MySQL `BINARY(16)`), ưu tiên UUIDv7.

:::pitfall numeric làm tròn im lặng phần thập phân
`numeric(12,0)` nhận `1234.56` và lưu thành `1235` mà không báo lỗi; chỉ phần nguyên vượt giới hạn mới bị từ chối. Chọn số chữ số sau dấu phẩy đúng với đơn vị tiền, và làm tròn có chủ đích ở ứng dụng (`BigDecimal.setScale` với `RoundingMode` rõ ràng) trước khi ghi.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn.

**Bảng chọn nhanh:**

| Dữ liệu | PostgreSQL | MySQL | Tránh |
|---|---|---|---|
| Id | `bigint identity` | `BIGINT AUTO_INCREMENT` | `int`, `serial` cho bảng lớn |
| Id lộ ra ngoài | `uuid` (v7) | `BINARY(16)` | Chuỗi 36 ký tự |
| Tiền | `numeric(p,s)` / `bigint` | `DECIMAL(p,s)` / `BIGINT` | `float`, `double`, `money` |
| Thời điểm | `timestamptz` | `DATETIME` (UTC) | `timestamp` không múi giờ; MySQL `TIMESTAMP` cho ngày sau 2038 |
| Ngày theo lịch | `date` | `DATE` | Chuỗi |
| Chuỗi có giới hạn | `varchar(n)` | `VARCHAR(n)` utf8mb4 | `char(n)` (trừ mã cố định) |
| Văn bản tự do | `text` | `TEXT` | |
| Thuộc tính linh hoạt | `jsonb` | `JSON` | `json` (PostgreSQL), chuỗi |
| Cờ | `boolean` | `BOOLEAN` + `CHECK` | 'Y'/'N' |
| Trạng thái | `enum` / `CHECK` / bảng tra cứu | `ENUM` / bảng tra cứu | Chuỗi tự do không kiểm tra |

**Cây quyết định nhanh:**

```text
Thêm một cột mới?
├─ Là tiền?               → numeric(p,s) đúng đơn vị, hoặc bigint đơn vị nhỏ nhất
├─ Là id / khoá ngoại?    → bigint (hoặc uuid 16 byte nếu sinh ở ứng dụng)
├─ Là "lúc xảy ra"?       → timestamptz (MySQL: DATETIME chứa UTC)
├─ Là ngày theo lịch?     → date
├─ Là chuỗi có quy tắc độ dài? → varchar(n); văn bản tự do → text
├─ Là tập giá trị cố định? → enum (ít đổi) / CHECK hoặc bảng tra cứu (hay đổi)
├─ Linh hoạt theo loại?   → jsonb, nhưng trường cốt lõi vẫn là cột có kiểu
└─ Kèm theo: NOT NULL khi bắt buộc, CHECK cho miền giá trị, MySQL strict mode
```

## 7. Góc phỏng vấn

Câu hỏi về kiểu dữ liệu thường xuất hiện như "lưu tiền bằng kiểu gì" hay "timestamp và timestamptz khác nhau thế nào". Người phỏng vấn muốn thấy bạn biết hậu quả, không chỉ tên kiểu.

:::interview "Lưu số tiền trong database bằng kiểu gì? Vì sao không dùng double?"
**Cấu trúc câu trả lời:**

1. Số thực nhị phân không biểu diễn chính xác 0,1: cộng mười lần 0,1 bằng `double` ra 0,9999999999999999, `0.1 + 0.2 = 0.3` là sai; cộng hàng triệu giao dịch tích luỹ sai số.
2. Dùng `numeric(p, s)` / `DECIMAL` với s đúng đơn vị tiền, hoặc `bigint` theo đơn vị nhỏ nhất (đồng, xu).
3. Java: `BigDecimal` hoặc `long`, không `double`; làm tròn có chủ đích với `RoundingMode`.
4. Lưu ý `numeric(12,0)` làm tròn im lặng phần thập phân thừa.

**Điểm cộng:** kèm cột tiền tệ (`char(3)`); `CHECK (total >= 0)`; kiểu `money` của PostgreSQL phụ thuộc locale.

**Câu trả lời bị trừ điểm:** "dùng float vì nhanh hơn".
:::

:::interview "timestamp và timestamptz khác nhau thế nào? Lưu thời điểm đặt hàng bằng kiểu nào?"
**Trả lời:** `timestamp` lưu con số ngày giờ không có múi giờ; ai đọc với giả định múi giờ khác sẽ hiểu sai. `timestamptz` lưu thời điểm tuyệt đối (nội bộ UTC), chuyển đổi khi nhận và hiển thị theo múi giờ phiên: cùng một dòng đọc ở phiên Việt Nam là `10:00+07`, ở phiên UTC là `03:00+00`, vẫn là một thời điểm. Thời điểm đặt hàng dùng `timestamptz`, Java dùng `Instant`/`OffsetDateTime`. Với MySQL, `TIMESTAMP` có chuyển múi giờ nhưng chỉ tới năm 2038; thường dùng `DATETIME` với quy ước lưu UTC.

**Câu trả lời bị trừ điểm:** "timestamptz tốn nhiều chỗ hơn nên dùng timestamp" (cả hai đều 8 byte).
:::

## Key takeaways

- Kiểu cột là ràng buộc rẻ nhất và khó đổi nhất: tiền, id, thời gian phải đúng từ đầu.
- Tiền dùng `numeric` đúng đơn vị hoặc `bigint` đơn vị nhỏ nhất; số thực cộng 0,1 mười lần ra 0,9999999999999999.
- Id dùng `bigint`; `int` tràn ở 2,1 tỉ và đổi kiểu trên bảng lớn là cả một dự án migration.
- Thời điểm dùng `timestamptz` (MySQL: DATETIME chứa UTC); `timestamp` không múi giờ gây lệch giờ, MySQL TIMESTAMP dừng ở 2038.
- UUID lưu 16 byte (40 byte nếu là chuỗi), ưu tiên v7; `jsonb` cho phần linh hoạt, trường cốt lõi là cột có kiểu.
- MySQL luôn bật strict mode và utf8mb4 để database báo lỗi thay vì cắt dữ liệu im lặng.
