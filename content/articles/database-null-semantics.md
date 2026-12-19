---
id: art-database-null-semantics
slug: database-null-semantics
title: "NULL trong SQL: logic ba giá trị, NOT IN, COUNT, UNIQUE và các bẫy"
summary: "Giải phẫu NULL từ gốc: NULL không phải 0 hay chuỗi rỗng, cách lưu NULL bitmap trong tuple header, bảng chân trị 3 giá trị giải thích bẫy WHERE != NULL, NOT IN, COUNT/AVG, UNIQUE NULLS NOT DISTINCT và IS DISTINCT FROM."
topic: database
subtopic: "SQL"
level: basic
readTimeMin: 29
tags: [database, sql, sql-null, three-valued-logic, postgresql, mysql]
updatedAt: 2026-12-19
relatedQuestions: [q-database-37, q-database-38]
relatedArticles: [database-relational-basics, database-sql-aggregation-window, database-data-types]
---

`NULL` là nguồn sinh ra loại bug SQL khó chịu nhất trên production: truy vấn chạy êm ru không một dòng exception, trả kết quả nhìn rất hợp lý, nhưng âm thầm làm biến mất hàng nghìn bản ghi hoặc làm sai lệch con số báo cáo. Chiến dịch gửi voucher cho "khách chưa phải hạng vàng" bỏ sót toàn bộ khách mới; câu truy vấn tìm "sản phẩm chưa từng bán" bằng `NOT IN` trả về 0 dòng chỉ vì một dòng dữ liệu bị `NULL`; chỉ số giảm giá trung bình bỗng dưng tăng vọt gấp rưỡi thực tế. Muốn không bao giờ bị `NULL` úp sọt khi viết SQL hay review PR, bạn cần nắm rõ **NULL thực chất được lưu thế nào trong bản ghi**, **bảng chân trị ba giá trị vận hành ra sao**, và **cách các mệnh đề từ `WHERE`, `JOIN`, `COUNT` đến `UNIQUE` đối xử với nó**.

*(Đã quen logic ba giá trị? Bạn có thể lướt nhanh Mục 1–2 rồi nhảy sang Mục 3–6 để xem cách xử lý NULL trên Spring Boot/JDBC, Integration Test và Checklist Review PR.)*

## 1. Tổng quan: bài toán thực tế và bản chất vật lý của NULL

Mục này làm rõ những lỗi âm thầm mà `NULL` gây ra trên hệ thống thật, đồng thời giải phẫu `NULL` là cái gì và database lưu trữ nó bên dưới trang dữ liệu (page) ra sao.

### 1.1 Những báo cáo sai không một dòng log lỗi trên ShopNow

Đội backend và dữ liệu của **ShopNow** liên tục nhận ticket phản ánh sai số liệu từ team vận hành, và điểm chung là ứng dụng không hề ném bất kỳ `SQLException` nào:

- **Chiến dịch nâng hạng bỏ sót khách mới:** Câu SQL `WHERE tier <> 'gold'` chỉ lọc ra khách hạng `'silver'`; toàn bộ khách mới chưa xếp hạng (`tier` đang là `NULL`) biến mất khỏi danh sách nhận email.
- **"Sản phẩm chưa từng bán" trả về 0 dòng:** Câu `WHERE id NOT IN (SELECT product_id FROM order_items)` trả rỗng dù kho còn hàng trăm mã hàng tồn. Nguyên nhân nằm ở duy nhất một dòng quà tặng nhập tay trong `order_items` có `product_id` là `NULL`.
- **Dashboard doanh thu ngày lễ hiện ô trống:** Ngày không có đơn hàng, `SUM(total_vnd)` trả `NULL` thay vì `0`, khiến frontend tưởng API lỗi.
- **Giảm giá trung bình bị thổi phồng:** `AVG(discount_vnd)` tự động bỏ qua các đơn không áp mã (`discount_vnd IS NULL`), dẫn đến mức giảm trung bình mỗi đơn cao gấp rưỡi thực tế.
- **Tên khách hàng mất sạch trên giao diện:** Biểu thức `first_name || ' ' || middle_name || ' ' || last_name` trên PostgreSQL biến thành `NULL` với mọi khách không có tên đệm.

### 1.2 NULL thực chất là gì và được lưu ra sao trong Tuple Header

**`NULL`** trong SQL **không phải một giá trị** — nó không bằng số `0`, không bằng chuỗi rỗng `''`, không bằng `false`, và quan trọng nhất là **không bằng chính nó**. `NULL` là một dấu hiệu mang nghĩa **"không biết"** (*unknown*) hoặc **"không áp dụng"** (*not applicable*, ví dụ `paid_at` của đơn chưa thanh toán).

Ở tầng lưu trữ vật lý trên đĩa, sự khác biệt giữa `NULL` và giá trị thật (như `''` hay `0`) thể hiện ngay trong cấu trúc mỗi dòng dữ liệu (gọi là **tuple**) nằm trên Heap Page 8 KB của PostgreSQL (xem thêm nền tảng ở [Mô hình quan hệ và SQL cốt lõi](database-relational-basics)). Mỗi dòng đều có một phần đầu **Tuple Header** cố định 23 byte. Khi một dòng có ít nhất một cột mang giá trị `NULL`, PostgreSQL bật cờ `HEAP_HASNULL` trong header và gắn ngay phía sau một mảng bit gọi là **NULL Bitmap** (mỗi cột của bảng ứng với đúng 1 bit: `1` là có dữ liệu, `0` là `NULL`):

```text
Bố cục vật lý của 2 dòng bảng customers(id, name, tier, phone):

Dòng 1: (1, 'An', NULL, '0901')  --> tier là NULL (không lưu payload)
+-------------------+--------------+-------------------------+
| Tuple Header 23 B | NULL Bitmap  | Payload dữ liệu         |
| (HEAP_HASNULL=1)  | [1, 1, 0, 1] | id=1 | 'An' | '0901'    |
+-------------------+--------------+-------------------------+
                             ^ bit=0: bỏ qua cột tier, tốn 0 byte!

Dòng 2: (2, 'An', '', '0901')    --> tier là chuỗi rỗng '' (CÓ lưu)
+-------------------+--------------+-------------------------+
| Tuple Header 23 B | (Không cần   | Payload dữ liệu         |
| (HEAP_HASNULL=0)  |  bitmap)     | id=2 | 'An' | '' |'0901'|
+-------------------+--------------+-------------------------+
                                             ^ tốn 1 byte varlena
```

Nhìn vào sơ đồ trên, bạn sẽ thấy ngay hai sự thật vật lý:
1. Chuỗi rỗng `''` hay số `0` là những **giá trị cụ thể** nằm trong phần payload dữ liệu (cột `TEXT` rỗng vẫn tốn 1 byte header độ dài `varlena`, cột `INT` bằng `0` tốn 4 byte). Ngược lại, một cột `NULL` chỉ được đánh dấu bằng một bit `0` trong **NULL Bitmap** và hoàn toàn không chiếm byte nào trong payload.
2. Mọi cột `NOT NULL` không bao giờ sinh ra các bẫy trong bài viết này. Chỉ khi cột cho phép `NULL` — hoặc khi bạn dùng `LEFT JOIN` (tự sinh `NULL` cho bảng bên phải nếu không khớp) — bài toán logic ba giá trị mới xuất hiện.

## 2. Logic ba giá trị và hành vi cốt lõi của NULL trong SQL

Mục này giải thích nền tảng toán học đằng sau mọi hành vi "khác trực giác" của `NULL`: **logic ba giá trị** (*Three-Valued Logic — 3VL*), rồi lần lượt đi qua `WHERE`, `NOT IN`, hàm tổng hợp, nối chuỗi, `UNIQUE`, `GROUP BY`, `ORDER BY` và `LEFT JOIN`.

### 2.1 Bảng chân trị ba giá trị (TRUE / FALSE / UNKNOWN)

Trong Java, biểu thức điều kiện chỉ có hai trạng thái `true` hoặc `false`. Nhưng trong SQL, khi bạn hỏi *"khách này có `tier = 'gold'` không?"* trong khi `tier` là `NULL` ("không biết"), database không thể trả lời "đúng" mà cũng không thể khẳng định "sai" — câu trả lời duy nhất hợp lý là **`UNKNOWN`** (trong kết quả SELECT, PostgreSQL và MySQL hiển thị nó là `NULL`).

Mọi phép so sánh thông thường (`=`, `<>`, `<`, `>`, `<=`, `>=`) có dính `NULL` đều trả về `UNKNOWN`. Dưới đây là bảng chân trị đầy đủ cho `AND`, `OR` và `NOT`:

```text
AND     | TRUE    FALSE   UNKNOWN      OR      | TRUE  FALSE   UNKNOWN
--------+------------------------      --------+----------------------
TRUE    | TRUE    FALSE   UNKNOWN      TRUE    | TRUE  TRUE    TRUE
FALSE   | FALSE   FALSE   FALSE        FALSE   | TRUE  FALSE   UNKNOWN
UNKNOWN | UNKNOWN FALSE   UNKNOWN      UNKNOWN | TRUE  UNKNOWN UNKNOWN

NOT TRUE = FALSE  |  NOT FALSE = TRUE  |  NOT UNKNOWN = UNKNOWN
```

Ba quy tắc vàng rút thẳng từ bảng trên mà bạn phải nằm lòng:
1. **`NOT UNKNOWN` vẫn là `UNKNOWN`:** Phủ định một câu hỏi "không biết" vẫn ra "không biết", nên thêm `NOT (...)` không bao giờ cứu được dòng `NULL`.
2. **`WHERE` và `JOIN ... ON` chỉ giữ dòng có kết quả `TRUE`:** Cả `FALSE` lẫn `UNKNOWN` đều bị loại bỏ lặng lẽ.
3. **`CHECK` constraint ngược lại — chấp nhận cả `TRUE` và `UNKNOWN`:** Ràng buộc `CHECK` chỉ từ chối khi điều kiện trả về `FALSE`.

### 2.2 Phép so sánh, WHERE và toán tử `IS DISTINCT FROM`

Hãy chạy thử trên bảng mẫu `customers` của ShopNow gồm 4 dòng (kết quả kiểm chứng trên PostgreSQL 17):

```sql
CREATE TABLE customers (id int PRIMARY KEY, name text, tier text, phone text);
INSERT INTO customers VALUES
  (1, 'An',   NULL,     '0901'),
  (2, 'Bình', 'gold',   NULL),
  (3, 'Chi',  'silver', '0903'),
  (4, 'Dũng', NULL,     NULL);
```

Khi chạy câu lọc khách chưa phải hạng vàng `WHERE tier <> 'gold'`, từng dòng đi qua bộ lọc như sau:

```text
Dòng trong bảng      | tier <> 'gold' | Kết quả WHERE
---------------------+----------------+-------------------------
1 | An   | NULL      | UNKNOWN        | LOẠI (mất khách mới!)
2 | Bình | 'gold'    | FALSE          | LOẠI
3 | Chi  | 'silver'  | TRUE           | GIỮ
4 | Dũng | NULL      | UNKNOWN        | LOẠI (mất khách mới!)
```

- **Kiểm tra thiếu giá trị:** Vì `NULL = NULL` trả về `UNKNOWN`, câu `WHERE phone = NULL` hoặc `WHERE phone != NULL` **không bao giờ trả về dòng nào**. Bạn bắt buộc phải dùng **`IS NULL`** hoặc **`IS NOT NULL`** (luôn trả `TRUE` hoặc `FALSE`).
- **So sánh "khác" an toàn với `NULL`:** Chuẩn SQL và PostgreSQL cung cấp toán tử **`IS DISTINCT FROM`** (và **`IS NOT DISTINCT FROM`**). Toán tử này coi `NULL` như một giá trị bình thường: `NULL IS DISTINCT FROM NULL` là `FALSE`, còn `NULL IS DISTINCT FROM 'gold'` là `TRUE`. Chạy `WHERE tier IS DISTINCT FROM 'gold'` sẽ trả đủ cả **An, Chi, Dũng**.
- **Khác biệt trên MySQL 8.4:** MySQL không hỗ trợ cú pháp `IS DISTINCT FROM`, thay vào đó cung cấp toán tử so sánh bằng an toàn với NULL là **`<=>`** (*NULL-safe equal*). Phép "khác" viết thành `WHERE NOT (tier <=> 'gold')`, hoặc viết dạng chuẩn chạy được trên mọi hệ quản trị CSDL: `WHERE tier <> 'gold' OR tier IS NULL`.

Lưu ý về hiệu năng trên PostgreSQL: `IS DISTINCT FROM` hiện không tận dụng được B-Tree index thông thường tốt như điều kiện `tier <> 'gold' OR tier IS NULL` (planner có thể dùng index cho nhánh `IS NULL`), và tuyệt đối tránh viết `COALESCE(tier, 'none') <> 'gold'` vì bọc hàm lên cột sẽ vô hiệu hoá index (xem [Index B-Tree](database-index-basics)).

### 2.3 Cú lừa `NOT IN (SELECT ...)` và sức mạnh của `NOT EXISTS`

Đây là câu hỏi phỏng vấn SQL kinh điển nhất về `NULL`. Giả sử ShopNow có 3 sản phẩm và 2 dòng trong `order_items`, trong đó 1 dòng có `product_id` là `NULL`:

```sql
CREATE TABLE products (id int PRIMARY KEY, name text);
INSERT INTO products VALUES (10, 'Áo'), (11, 'Quần'), (12, 'Mũ');

CREATE TABLE order_items (order_id int, product_id int);
INSERT INTO order_items VALUES (1, 10), (2, NULL);
```

Nếu bạn viết `SELECT count(*) FROM products WHERE id NOT IN (SELECT product_id FROM order_items)`, PostgreSQL trả về **`0`** thay vì `2`! Hãy nhìn luồng xử lý bên trong database để thấy vì sao chỉ **một** dòng `NULL` lại phá hỏng cả câu truy vấn, và vì sao `NOT EXISTS` miễn nhiễm hoàn toàn:

```flow
title: So sánh NOT IN và NOT EXISTS khi subquery chứa một dòng NULL
actors: Báo cáo, PostgreSQL, Bảng order_items
Báo cáo -> PostgreSQL: products WHERE id NOT IN (SELECT product_id FROM order_items)
PostgreSQL -> Bảng order_items: Đọc toàn bộ product_id
Bảng order_items --> PostgreSQL: Trả tập (10, NULL)
PostgreSQL -> PostgreSQL: Với id=11: 11<>10 AND 11<>NULL = TRUE AND UNKNOWN = UNKNOWN | Với id=10 là FALSE; không sản phẩm nào đạt TRUE!
PostgreSQL --> Báo cáo: 0 dòng | Không báo lỗi, dữ liệu âm thầm rỗng.
Báo cáo -> PostgreSQL: products p WHERE NOT EXISTS (order_items oi WHERE oi.product_id = p.id)
PostgreSQL -> PostgreSQL: Chạy Hash Anti Join: dòng NULL không khớp id nào nên không chặn
PostgreSQL --> Báo cáo: 2 dòng (11 Quần, 12 Mũ) | Đúng nghiệp vụ và tối ưu kế hoạch thực thi.
note: Một dòng NULL duy nhất làm NOT IN trả rỗng; NOT EXISTS an toàn tuyệt đối
```

Hai câu hỏi follow-up rất hay gặp từ cơ chế trên:
- **Vì sao `IN` (không có `NOT`) không bị ảnh hưởng bởi `NULL`?** Vì `10 IN (10, NULL)` khai triển thành phép `OR`: `10 = 10 OR 10 = NULL` = `TRUE OR UNKNOWN` = **`TRUE`** (theo bảng chân trị ở Mục 2.1). Chỉ phép `NOT IN` khai triển bằng `AND` mới dính bẫy `TRUE AND UNKNOWN = UNKNOWN`.
- **`LEFT JOIN ... WHERE oi.product_id IS NULL` có tương đương `NOT EXISTS` không?** Có, cả hai đều là phép **Anti Join** và đều miễn nhiễm với `NULL` trong `order_items.product_id`. Tuy nhiên `NOT EXISTS` diễn đạt ý định nghiệp vụ rõ ràng hơn và tự dừng ngay khi gặp dòng khớp đầu tiên (không bị nhân bản dòng nếu bảng phải có nhiều bản ghi trùng). Ngoài ra, trên PostgreSQL, `NOT IN (subquery)` thường chạy chậm hơn vì planner khó chuyển sang `Hash Anti Join` chính do ngữ nghĩa xử lý `NULL` phức tạp của nó.

### 2.4 Hàm tổng hợp (`COUNT`, `SUM`, `AVG`), nối chuỗi và `LEFT JOIN`

Mọi **hàm tổng hợp** (*aggregate function*) gồm `COUNT(col)`, `SUM`, `AVG`, `MIN`, `MAX` đều **bỏ qua `NULL`** trước khi tính toán; duy chỉ có `COUNT(*)` là đếm tổng số dòng bất kể cột nào mang `NULL`.

Xét bảng `customers` (4 dòng, 2 khách có `phone`) và bảng `payments(amount)` gồm 3 dòng `(100), (300), (NULL)` chạy trên PostgreSQL 17:

```text
Câu truy vấn                           | KQ     | Lý do
---------------------------------------+--------+----------------
COUNT(*) trên customers                | 4      | Đếm mọi dòng
COUNT(phone) trên customers            | 2      | Bỏ 2 dòng NULL
AVG(amount) trên (100, 300, NULL)      | 200    | (100+300) / 2
SUM(amount)::numeric / COUNT(*)        | 133.33 | (100+300) / 3
SUM(amount) trên tập rỗng (WHERE 1=0)  | NULL   | Tập rỗng -> NULL
COALESCE(SUM(amount), 0) tập rỗng      | 0      | Thay NULL -> 0
COUNT(*) trên tập rỗng (WHERE 1=0)     | 0      | Đếm rỗng -> 0
```

Từ bảng đối chiếu này, bốn điểm bạn cần nắm chắc khi làm báo cáo (đọc sâu thêm ở bài [GROUP BY, HAVING, window function và CTE](database-sql-aggregation-window)):
1. **`AVG(col)` chia cho số dòng khác `NULL`:** Nếu `NULL` trong cột `discount` thực chất mang nghĩa "giảm 0 đồng", dùng `AVG(discount)` sẽ làm sai lệch mẫu số. Hãy viết `AVG(COALESCE(discount, 0))` — hoặc tốt nhất thiết kế cột `discount NOT NULL DEFAULT 0`. Hàm `COUNT(DISTINCT col)` cũng bỏ qua `NULL`.
2. **`SUM` trên tập rỗng ra `NULL`, không phải `0`:** Luôn bọc `COALESCE(SUM(total_vnd), 0)` cho báo cáo và dashboard. Hàm **`COALESCE(a, b, ...)`** trả về đối số đầu tiên khác `NULL`.
3. **Biểu thức toán học và nối chuỗi lan truyền `NULL`:** `10 + NULL` và `NULL * 0` đều ra `NULL`. Khi tránh chia cho 0, dùng **`NULLIF(a, b)`** (trả về `NULL` nếu `a = b`, ngược lại trả `a`), ví dụ `total / NULLIF(qty, 0)` sẽ trả `NULL` thay vì ném lỗi `division by zero`. Với nối chuỗi, chú ý khác biệt lớn giữa hai hệ quản trị CSDL:
   - **PostgreSQL:** Toán tử `||` lan truyền `NULL` (`'Nguyễn ' || NULL` → `NULL`), còn hàm `concat()` và `concat_ws()` **bỏ qua `NULL`**.
   - **MySQL 8.4:** Hàm `CONCAT()` **lan truyền `NULL`** (`CONCAT('a', NULL)` → `NULL`), chỉ có **`CONCAT_WS()`** bỏ qua `NULL`. Dùng `concat_ws(' ', ...)` giúp code chạy nhất quán trên cả hai database (nhưng lưu ý nó không bỏ qua chuỗi rỗng `''`).
4. **`LEFT JOIN` tự sinh `NULL` dù mọi cột đều `NOT NULL`:** Khi khách chưa có đơn hàng, `LEFT JOIN orders o` vẫn giữ dòng khách và điền `NULL` vào toàn bộ các cột của `o`. Nếu bạn đặt `WHERE o.status = 'PAID'`, điều kiện với khách không có đơn thành `NULL = 'PAID'` (`UNKNOWN`) và bị loại sạch — biến `LEFT JOIN` thành `INNER JOIN`! Điều kiện lọc bảng bên phải phải nằm trong mệnh đề **`ON`**, và muốn đếm số đơn của từng khách phải dùng **`COUNT(o.id)`** thay vì `COUNT(*)` (vì `COUNT(*)` sẽ đếm `1` cho khách không có đơn).

### 2.5 `GROUP BY`, `DISTINCT`, `UNIQUE` và `ORDER BY` (PostgreSQL vs MySQL)

Dù trong biểu thức so sánh `NULL = NULL` là `UNKNOWN`, SQL lại hành xử khác ở bốn mệnh đề sau:

- **`GROUP BY` và `DISTINCT` gom toàn bộ `NULL` vào chung một nhóm:** Chạy `SELECT tier, count(*) FROM customers GROUP BY tier` trả ra 3 nhóm: `'gold' (1)`, `'silver' (1)`, và `NULL (2)`. Khi xuất báo cáo, nhớ gắn nhãn bằng `COALESCE(tier, '(chưa xếp hạng)')`.
- **`UNIQUE` mặc định cho phép nhiều dòng `NULL`:** Vì theo chuẩn SQL hai `NULL` không bằng nhau, cả PostgreSQL và MySQL đều cho phép chèn nhiều dòng có `email = NULL` vào cột `UNIQUE`. Tuy nhiên từ **PostgreSQL 15+**, bạn có thêm tuỳ chọn **`UNIQUE NULLS NOT DISTINCT`** để chỉ cho phép **tối đa một dòng `NULL`** — rất hữu ích khi bảng cấu hình đa khách hàng (`tenant_id`) chỉ được có đúng một bản ghi cấu hình mặc định mang `tenant_id IS NULL`.
- **`ORDER BY` xếp `NULL` ngược hẳn nhau giữa PostgreSQL và MySQL:**
  - **PostgreSQL:** Coi `NULL` lớn hơn mọi giá trị → `ORDER BY tier ASC` đẩy `NULL` xuống **cuối** (`gold, silver, NULL, NULL`), còn `DESC` đẩy `NULL` lên **đầu**. Hỗ trợ cú pháp chuẩn `NULLS FIRST` / `NULLS LAST`.
  - **MySQL 8.4:** Coi `NULL` nhỏ hơn mọi giá trị → `ORDER BY tier ASC` đẩy `NULL` lên **đầu**. Không hỗ trợ `NULLS LAST`, phải viết `ORDER BY tier IS NULL, tier ASC`.

## 3. Triển khai thực tế và kiểm thử trong Spring Boot

Mục này sửa dứt điểm các truy vấn báo cáo của ShopNow bằng SQL chuẩn PostgreSQL 16+, hướng dẫn ánh xạ `NULL` an toàn qua JDBC / Spring Data JPA, và viết Integration Test với Testcontainers để chặn bug tái diễn trên CI.

### 3.1 Viết đúng truy vấn báo cáo và thêm `NOT NULL` không downtime

Báo cáo doanh thu từng ngày trong tháng của ShopNow kết hợp trọn 3 điểm xử lý `NULL` (`COALESCE(SUM)`, `COUNT(o.id)`, điều kiện bảng phải đặt trong `ON`), kèm hai chỉ số giảm giá trung bình đặt tên tường minh để không gây hiểu nhầm:

```sql
-- 1. Doanh thu & số đơn theo ngày, kể cả ngày không có đơn
SELECT d::date                       AS day,
       COALESCE(SUM(o.total_vnd), 0) AS revenue,
       COUNT(o.id)                   AS paid_orders -- không dùng COUNT(*)
FROM generate_series('2026-11-01'::date, '2026-11-30', interval '1 day') AS d
LEFT JOIN orders o
       ON o.created_at >= d AND o.created_at < d + interval '1 day'
      AND o.status = 'PAID'                         -- đặt trong ON, không ở WHERE
GROUP BY d
ORDER BY d;

-- 2. Phân tách rõ 2 câu hỏi trung bình giảm giá
SELECT AVG(COALESCE(discount_vnd, 0)) AS avg_discount_all_orders,
       AVG(discount_vnd)              AS avg_discount_when_applied
FROM orders WHERE status = 'PAID';

-- 3. Tìm sản phẩm chưa từng bán: luôn dùng NOT EXISTS
SELECT p.id, p.name
FROM products p
WHERE NOT EXISTS (
    SELECT 1 FROM order_items oi WHERE oi.product_id = p.id
);
```

Để trị tận gốc dữ liệu bẩn `order_items.product_id IS NULL` trên bảng production lớn mà không chặn toàn bộ ghi khi chạy `ALTER TABLE ... SET NOT NULL` (vốn giữ khoá mạnh `ACCESS EXCLUSIVE` trong lúc quét cả bảng), PostgreSQL 12+ cho phép chia làm 3 bước không downtime (chi tiết ở [Migration không downtime](database-zero-downtime-migration)):

```sql
-- Bước 1: Thêm constraint NOT VALID (không quét dữ liệu cũ, khoá rất ngắn)
ALTER TABLE order_items
    ADD CONSTRAINT chk_oi_product_not_null CHECK (product_id IS NOT NULL) NOT VALID;
-- Bước 2: Quét xác thực dữ liệu cũ với khoá nhẹ (vẫn đọc/ghi bình thường)
ALTER TABLE order_items VALIDATE CONSTRAINT chk_oi_product_not_null;
-- Bước 3: PG 12+ thấy constraint đã valid nên bỏ qua bước quét khi SET NOT NULL
ALTER TABLE order_items ALTER COLUMN product_id SET NOT NULL;
ALTER TABLE order_items DROP CONSTRAINT chk_oi_product_not_null;
```

### 3.2 Ánh xạ NULL an toàn sang Java 21, JDBC và Spring Data JPA

Không ít lỗi `NULL` lại phát sinh ngay lúc dữ liệu đi từ PostgreSQL lên tầng Java:

```java
// JDBC thuần: tránh rs.getInt() vì cột NULL sẽ âm thầm biến thành 0!
int badPoints = rs.getInt("loyalty_points");
if (rs.wasNull()) {
    // Phải kiểm tra wasNull() ngay sau khi đọc nếu dùng kiểu nguyên thuỷ
}

// Cách sạch và an toàn trong Java 21 / JDBC 4.2+: dùng getObject kèm class
Integer points = rs.getObject("loyalty_points", Integer.class); // trả null thật

// Truyền tham số NULL vào PreparedStatement phải kèm kiểu SQL
ps.setNull(3, java.sql.Types.VARCHAR);
```

Với **Spring Data JPA**, hãy ghi nhớ hai bẫy lớn:
1. Khai báo field Entity bằng kiểu nguyên thuỷ (`int`, `long`, `boolean`) cho cột có thể `NULL` sẽ làm Hibernate ném `PropertyAccessException` khi nạp dòng `NULL` — luôn dùng kiểu wrapper (`Integer`, `Long`, `Boolean`) cho cột nullable.
2. Method dẫn xuất `findByPhone(String phone)` sinh ra `WHERE phone = ?`. Nếu bạn truyền `phone = null`, nó chạy `WHERE phone = NULL` và trả về danh sách rỗng! Hãy dùng `findByPhoneIsNull()` riêng, hoặc viết `@Query` xử lý tường minh.

### 3.3 Integration Test với Testcontainers chống bug NULL tái diễn

Mọi truy vấn báo cáo quan trọng nên có ít nhất một bài test trên **Testcontainers** chạy đúng phiên bản PostgreSQL production (đừng dùng H2 vì hành vi `NULLS FIRST/LAST`, `CONCAT`, và `IS DISTINCT FROM` khác nhau), với dữ liệu cố tình gài `NULL` và tập rỗng:

```java
@SpringBootTest
@Testcontainers
class NullSemanticsReportIT {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired JdbcClient jdbc;

    @Test
    void notExistsFindsUnsoldProductsEvenWhenOrderItemsHasNullProductId() {
        jdbc.sql("INSERT INTO products(id, name) VALUES (10,'Áo'),(11,'Quần'),(12,'Mũ')").update();
        jdbc.sql("INSERT INTO order_items(order_id, product_id) VALUES (1,10),(2,NULL)").update();

        Integer viaNotIn = jdbc.sql("""
            SELECT count(*) FROM products
            WHERE id NOT IN (SELECT product_id FROM order_items)
            """).query(Integer.class).single();

        Integer viaNotExists = jdbc.sql("""
            SELECT count(*) FROM products p
            WHERE NOT EXISTS (SELECT 1 FROM order_items oi WHERE oi.product_id = p.id)
            """).query(Integer.class).single();

        assertThat(viaNotIn).isZero();       // minh chứng bẫy NOT IN
        assertThat(viaNotExists).isEqualTo(2); // trả đúng Quần & Mũ
    }
}
```

## 4. Bẫy thường gặp và sự cố

Mỗi bẫy dưới đây đều tạo ra kết quả sai mà không có dòng stack trace nào trong log ứng dụng.

### 4.1 Dùng `= NULL` hoặc phủ định `<> 'x'` làm biến mất dòng NULL

- **Triệu chứng:** Truy vấn tìm bản ghi thiếu dữ liệu trả rỗng; truy vấn lọc "khác trạng thái X" làm rơi mất toàn bộ bản ghi đang mang giá trị `NULL`.
- **Nguyên nhân:** Mọi phép so sánh `=`, `<>`, `NOT LIKE` với `NULL` đều trả `UNKNOWN`, và `WHERE` loại bỏ cả `UNKNOWN` (kể cả khi bọc thêm `NOT (...)`).
- **Cách phát hiện:** Quét code tìm `= NULL`, `<> NULL`, hoặc method Spring Data truyền đối số `null` vào điều kiện `=`; chạy thử query trên bộ dữ liệu có dòng `NULL`.
- **Cách sửa:** Dùng `IS NULL` / `IS NOT NULL`; với điều kiện phủ định muốn giữ cả `NULL`, dùng `col IS DISTINCT FROM 'x'` hoặc `col <> 'x' OR col IS NULL` (trên MySQL dùng `NOT (col <=> 'x')`).

### 4.2 `NOT IN (SELECT ...)` trả về 0 dòng vì một bản ghi NULL

- **Triệu chứng:** Tính năng "tìm đối tượng chưa từng xuất hiện ở bảng B" chạy bình thường nhiều tháng, đột ngột trả rỗng toàn bộ sau khi phát sinh một dòng dữ liệu bẩn có khoá ngoại `NULL`.
- **Nguyên nhân:** `x NOT IN (a, NULL)` tương đương `x <> a AND x <> NULL`, luôn đánh giá ra `UNKNOWN` hoặc `FALSE` cho mọi dòng.
- **Cách phát hiện:** Rà soát mọi câu `NOT IN (SELECT ...)`, kiểm tra xem cột trong subquery có cho phép `NULL` không; đối chiếu kết quả với `NOT EXISTS`.
- **Cách sửa:** Chuyển sang `NOT EXISTS` (hoặc `LEFT JOIN ... WHERE right.col IS NULL`) làm quy ước bắt buộc của team, đồng thời siết `NOT NULL` cho cột khoá nếu nghiệp vụ cho phép.

### 4.3 `AVG` bị thổi phồng, `SUM` trả NULL và `LEFT JOIN` bị biến thành `INNER JOIN`

- **Triệu chứng:** Giá trị trung bình cao bất thường; dashboard hiện trống ở ngày không có giao dịch; hoặc dòng bảng trái không khớp bị biến mất sau khi thêm điều kiện lọc bảng phải.
- **Nguyên nhân:** `AVG`/`SUM` bỏ qua `NULL`; `SUM` tập rỗng ra `NULL`; điều kiện bảng phải đặt trong `WHERE` so sánh với `NULL` sinh ra từ `LEFT JOIN` cho ra `UNKNOWN`; `COUNT(*)` sau `LEFT JOIN` đếm 1 cho dòng không khớp.
- **Cách phát hiện:** So sánh `AVG(col)` với `SUM(col)::numeric / COUNT(*)`; đếm tổng số dòng trước và sau khi thêm điều kiện `WHERE`; đọc `EXPLAIN` xem planner có đổi `Left Join` thành `Inner Join` không.
- **Cách sửa:** Đưa điều kiện lọc bảng phải lên mệnh đề `ON`, đếm bằng `COUNT(bảng_phải.id)`, bọc `COALESCE(SUM(...), 0)` khi hiển thị và `AVG(COALESCE(col, 0))` khi `NULL` mang nghĩa `0`.

### 4.4 Thứ tự `ORDER BY` lệch giữa PostgreSQL và MySQL, hỏng phân trang

- **Triệu chứng:** Phân trang bằng keyset (`WHERE updated_at > :cursor`) bỏ sót toàn bộ dòng `NULL`, hoặc giao diện sắp xếp hiển thị khác nhau giữa môi trường test và production.
- **Nguyên nhân:** PostgreSQL đặt `NULL` cuối khi `ASC`, còn MySQL đặt `NULL` đầu; phép so sánh `>` trong keyset pagination loại toàn bộ dòng `NULL`.
- **Cách phát hiện:** Kiểm thử sắp xếp và phân trang với tập dữ liệu có giá trị `NULL` trên đúng engine database production.
- **Cách sửa:** Ghi rõ `NULLS LAST` / `NULLS FIRST` trên PostgreSQL (hoặc `ORDER BY col IS NULL, col` trên MySQL), và luôn thiết kế cột làm con trỏ phân trang keyset là `NOT NULL`.

:::pitfall Ràng buộc CHECK chấp nhận UNKNOWN — không chặn được NULL
Một câu lệnh `ALTER TABLE orders ADD CONSTRAINT chk_discount CHECK (discount_vnd >= 0)` sẽ **cho phép chèn `discount_vnd = NULL`** bình thường! Bởi vì `NULL >= 0` cho ra `UNKNOWN`, mà `CHECK` chỉ từ chối khi điều kiện là `FALSE`. Nếu muốn cột bắt buộc phải có số không âm, bạn phải khai báo **cả `NOT NULL` lẫn `CHECK (discount_vnd >= 0)`**.
:::

## 5. Trade-off, so sánh và khi nào không dùng

Cách giảm lỗi `NULL` bền vững nhất không phải cố nhớ mọi mẹo SQL, mà là **hạn chế tối đa số cột cho phép `NULL` ngay từ lúc thiết kế schema**.

Bảng tra cứu một lần duy nhất cho các thao tác SQL thường gặp với `NULL`:

| Tình huống | Cách viết an toàn | Cần tránh |
|---|---|---|
| Kiểm tra thiếu giá trị | `col IS NULL` / `IS NOT NULL` | `col = NULL`, `col <> NULL` |
| So sánh "khác X" giữ cả NULL | `col IS DISTINCT FROM 'X'` hoặc `col <> 'X' OR col IS NULL` | `col <> 'X'` |
| Loại trừ theo bảng khác | `NOT EXISTS (SELECT 1 ...)` | `NOT IN (SELECT ...)` |
| Tổng hiển thị / đếm sau LEFT JOIN | `COALESCE(SUM(x), 0)` và `COUNT(right.id)` | `SUM(x)` trần, `COUNT(*)` |
| Trung bình khi NULL nghĩa là 0 | `AVG(COALESCE(x, 0))` | `AVG(x)` |
| Ghép chuỗi bỏ qua NULL | `concat_ws(' ', a, b, c)` | `\|\|` (PostgreSQL), `CONCAT` (MySQL) |
| Chống chia cho 0 | `a / NULLIF(b, 0)` | `a / b` |
| Chỉ cho phép tối đa 1 NULL | `UNIQUE NULLS NOT DISTINCT` (PG 15+) | `UNIQUE` thường |

**Khi nào KHÔNG nên cho phép cột nhận `NULL`:**
- **Cột có giá trị mặc định mang nghĩa nghiệp vụ rõ ràng:** Ví dụ số tiền giảm giá (`discount_vnd NOT NULL DEFAULT 0`), cờ trạng thái (`is_active NOT NULL DEFAULT true`), hạng thành viên (`tier NOT NULL DEFAULT 'standard'`). Đừng trộn lẫn cả `NULL` lẫn chuỗi rỗng `''` cho cùng một nghĩa "trống" — hãy chuẩn hoá nhất quán ở tầng ghi (ví dụ `NULLIF(trim(col), '')`).
- **Cột tham gia phân trang keyset hoặc khoá tìm kiếm chính:** Để `NULL` ở đây làm hỏng điều kiện `>` / `<` và gây rối thứ tự sắp xếp.
- **Nhóm nhiều cột chỉ áp dụng cho một phần nhỏ dữ liệu:** Ví dụ một đơn hàng có 5 cột huỷ đơn (`cancelled_at`, `cancelled_by`, `cancel_reason`...) bị `NULL` ở 95% số dòng → cân nhắc tách sang bảng phụ `order_cancellations` thay vì rải `NULL` tràn lan trên bảng chính.

Cây quyết định nhanh khi thiết kế cột mới và viết truy vấn:

```text
Cột mới có thực sự cần cho phép NULL không?
  |-- Có giá trị mặc định tự nhiên (0, false)? -> NOT NULL DEFAULT
  |-- Nhóm nhiều cột chỉ cho <5% bản ghi?      -> Tách bảng phụ
  +-- "Chưa biết / chưa xảy ra" khác mọi giá trị (vd: paid_at)?
        -> Cho phép NULL, và tuân thủ khi truy vấn:
           * Lọc phủ định   -> IS DISTINCT FROM / OR col IS NULL
           * Loại trừ bảng  -> NOT EXISTS
           * Tổng hợp       -> COALESCE theo đúng ngữ nghĩa
           * Sắp xếp        -> NULLS FIRST / LAST tường minh
```

## 6. Checklist khi Review PR có SQL và Entity

Dùng 5 điểm kiểm tra nhanh này mỗi khi review PR thêm cột mới, viết `@Query` hoặc báo cáo:

- **Schema mới có mặc định `NOT NULL` chưa?** Mọi cột không khai báo `NOT NULL` cần có lý do rõ ràng "NULL ở đây mang ý nghĩa gì?" và không trùng lặp với `0` hay `''`.
- **Có lệnh `NOT IN (SELECT ...)` nào lọt vào PR không?** Yêu cầu chuyển sang `NOT EXISTS` (hoặc `LEFT JOIN ... IS NULL`) bất kể cột subquery hiện tại có `NOT NULL` hay chưa, để phòng tương lai đổi schema.
- **Điều kiện phủ định (`<>`, `!=`, `NOT LIKE`) trên cột nullable có xử lý dòng `NULL` chưa?** Xác nhận lại nghiệp vụ xem dòng `NULL` cần được giữ hay bỏ.
- **Truy vấn `LEFT JOIN` và báo cáo đã đúng chỗ chưa?** Kiểm tra điều kiện bảng phải có nằm nhầm trong `WHERE` không, đếm số lượng có dùng `COUNT(right.id)` không, và `SUM` đã bọc `COALESCE(..., 0)` chưa.
- **Java Entity / JDBC Mapper có an toàn với `NULL` không?** Cột nullable phải map sang kiểu wrapper (`Integer`, `Long`, `Boolean`) và đọc JDBC qua `getObject(col, Class)` thay vì `getInt()` trần.

## 7. Góc phỏng vấn

:::interview "Vì sao WHERE id NOT IN (SELECT ...) có thể trả về rỗng dù rõ ràng có nhiều dòng thoả mãn?"
Đi thẳng vào bản chất logic ba giá trị của SQL:

1. **Nguyên nhân cốt lõi:** SQL dùng **logic ba giá trị** (`TRUE`, `FALSE`, `UNKNOWN`). Mọi phép so sánh với `NULL` trả `UNKNOWN`, và mệnh đề `WHERE` chỉ giữ các dòng cho kết quả `TRUE`.
2. **Khai triển `NOT IN`:** Với danh sách trả về từ subquery là `(10, NULL)`, biểu thức `11 NOT IN (10, NULL)` tương đương `11 <> 10 AND 11 <> NULL` = `TRUE AND UNKNOWN` = `UNKNOWN`. Các dòng trùng `10` thì cho `FALSE`. Do đó chỉ cần subquery dính **một dòng `NULL` duy nhất**, không có bất kỳ dòng nào đạt `TRUE` và cả truy vấn trả về `0` dòng.
3. **Cách khắc phục:** Thay bằng **`NOT EXISTS`** (vừa an toàn với `NULL`, vừa giúp planner PostgreSQL dễ chuyển sang `Hash Anti Join` nhanh hơn) hoặc `LEFT JOIN ... WHERE right.col IS NULL`. Về dài hạn, siết cột thành `NOT NULL` nếu nghiệp vụ không cho phép thiếu khoá.

**Follow-up hay gặp:**
- *"Vì sao `IN` (không có `NOT`) lại không bị ảnh hưởng bởi `NULL` trong subquery?"* → Vì `10 IN (10, NULL)` khai triển bằng phép **`OR`** (`10 = 10 OR 10 = NULL` = `TRUE OR UNKNOWN` = `TRUE`), nên các dòng khớp giá trị khác `NULL` vẫn được trả về bình thường.
- *"`LEFT JOIN ... WHERE right.id IS NULL` có tương đương `NOT EXISTS` không?"* → Về mặt kết quả chống `NULL` là tương đương (đều là Anti Join), nhưng `NOT EXISTS` diễn đạt mục đích rõ hơn và không bị nhân bản dòng trung gian nếu bảng phải có nhiều bản ghi trùng khoá.

**Bị trừ điểm:** Đổ lỗi do "bug của PostgreSQL/MySQL", nói `NOT IN` trả rỗng vì chạy chậm/timeout, hoặc gợi ý bọc `COALESCE(col, -1)` lên cột gây mất index.
:::

:::interview "COUNT(*), COUNT(col), SUM và AVG xử lý NULL khác nhau thế nào?"
Phân tách rõ quy tắc chung và các tình huống thực chiến hay gây sai báo cáo:

- **`COUNT(*)`** đếm toàn bộ số dòng (kể cả dòng toàn `NULL`); trên tập rỗng trả `0`.
- **`COUNT(col)`**, **`COUNT(DISTINCT col)`**, **`SUM`**, **`AVG`**, **`MIN`**, **`MAX`** đều **bỏ qua `NULL`**.
- **Hệ quả ở `AVG` và `SUM`:** Trên tập `(100, 300, NULL)`, `AVG(amount)` chia cho `2` ra **`200`**, trong khi `SUM(amount) / COUNT(*)` chia cho `3` ra **`133,33`**. Nếu `NULL` thực chất mang nghĩa `0` (như không giảm giá), phải dùng `AVG(COALESCE(col, 0))`. Ngoài ra `SUM` trên tập rỗng trả về **`NULL`**, nên báo cáo luôn bọc `COALESCE(SUM(...), 0)`.
- **Hệ quả sau `LEFT JOIN`:** Khách không có đơn vẫn sinh ra 1 dòng có phía phải toàn `NULL`, nên `COUNT(*)` sẽ đếm ra `1`. Muốn đếm số đơn phải dùng `COUNT(o.id)`, và điều kiện lọc bảng phải phải đặt trong `ON` thay vì `WHERE`.

**Follow-up hay gặp:**
- *"Vì sao `COUNT(*)` sau `LEFT JOIN` lại trả về 1 cho khách không có đơn?"* → Vì `LEFT JOIN` luôn bảo toàn ít nhất 1 dòng của bảng trái dù bảng phải không khớp (điền `NULL` cho các cột bảng phải), và `COUNT(*)` đếm sự tồn tại của dòng đó thay vì kiểm tra giá trị cột.
- *"Khi nào nên giữ `NULL` thay vì dùng `NOT NULL DEFAULT 0`?"* → Khi "chưa có dữ liệu / không áp dụng" khác hoàn toàn với giá trị `0` về mặt nghiệp vụ (ví dụ điểm đánh giá sản phẩm chưa ai chấm phải là `NULL`, nếu điền `0` sẽ kéo tụt điểm trung bình một cách giả tạo).

**Bị trừ điểm:** Khẳng định `COUNT(*)` và `COUNT(col)` cho kết quả giống nhau, hoặc quên mất `SUM` trên tập rỗng trả về `NULL` thay vì `0`.
:::

## Key takeaways

- `NULL` không phải `0` hay `''` mà là "không biết"; trên đĩa PostgreSQL đánh dấu nó bằng NULL Bitmap trong tuple header và không lưu payload.
- SQL dùng logic 3 giá trị (`TRUE`, `FALSE`, `UNKNOWN`): mọi so sánh với `NULL` ra `UNKNOWN`; `WHERE` loại cả `FALSE`/`UNKNOWN`, còn `CHECK` chấp nhận `UNKNOWN`.
- Luôn dùng `IS NULL` / `IS DISTINCT FROM` thay cho `= NULL` hoặc `<> 'x'`, và dùng `NOT EXISTS` thay cho `NOT IN (SELECT ...)` để tránh trả rỗng khi gặp `NULL`.
- `COUNT(*)` đếm mọi dòng, còn `COUNT(col)`, `SUM`, `AVG` bỏ qua `NULL`; luôn bọc `COALESCE(SUM(...), 0)` và dùng `COUNT(right.id)` sau `LEFT JOIN`.
- `UNIQUE` mặc định cho nhiều `NULL` (dùng `UNIQUE NULLS NOT DISTINCT` ở PG 15+ nếu chỉ cho 1 `NULL`); `ORDER BY` xếp `NULL` ngược nhau giữa PostgreSQL và MySQL.
- Phòng bệnh hơn chữa bệnh: mặc định khai báo `NOT NULL DEFAULT` khi có giá trị mặc định rõ ràng, và map cột nullable sang kiểu wrapper trong Java.
