---
id: art-database-null-semantics
slug: database-null-semantics
title: "NULL trong SQL: logic ba giá trị, NOT IN, COUNT, UNIQUE và các bẫy"
summary: "NULL không phải giá trị mà là 'không biết': so sánh trả UNKNOWN, WHERE <> loại mất dòng NULL, NOT IN gặp NULL trả rỗng, SUM rỗng ra NULL, UNIQUE cho nhiều NULL; khác biệt PostgreSQL và MySQL, có số liệu chạy thật."
topic: database
subtopic: "SQL"
level: basic
readTimeMin: 27
tags: [database, sql, sql-null, three-valued-logic, postgresql, mysql]
updatedAt: 2026-12-06
relatedQuestions: [q-database-37, q-database-38]
relatedArticles: [database-relational-basics, database-sql-aggregation-window, database-data-types]
---

NULL là nguồn của một nhóm lỗi SQL rất riêng: truy vấn chạy không báo lỗi, trả kết quả trông hợp lý, nhưng thiếu dòng hoặc sai con số. Báo cáo "khách chưa phải hạng vàng" bỏ sót mọi khách chưa có hạng; truy vấn "sản phẩm chưa từng bán" trả rỗng chỉ vì một dòng có cột NULL; trung bình đơn hàng cao hơn thực tế vì NULL bị bỏ qua. Bài này giải thích logic ba giá trị phía sau, đi qua từng chỗ NULL hành xử khác trực giác, với ví dụ của ShopNow đã chạy trên PostgreSQL 17 và MySQL 8.4.

## 1. Tổng quan: NULL là gì và vì sao gây lỗi

Mục này trả lời: NULL mang ý nghĩa gì, những lỗi nào đến từ nó, và cách nhìn đúng trước khi đi vào chi tiết.

### 1.1 Vấn đề cần giải quyết

Đội dữ liệu của **ShopNow** gặp các báo cáo sai, đều không có lỗi nào trong log:

- **Chiến dịch "nâng hạng" bỏ sót khách.** Truy vấn `WHERE tier <> 'gold'` để tìm khách chưa phải hạng vàng chỉ trả khách hạng bạc; khách mới chưa được xếp hạng (`tier` là NULL) không có trong danh sách.
- **"Sản phẩm chưa từng bán" trả rỗng.** Truy vấn `WHERE id NOT IN (SELECT product_id FROM order_items)` không trả dòng nào, dù kho có hàng trăm sản phẩm chưa bán. Nguyên nhân: một dòng `order_items` có `product_id` NULL (sản phẩm tặng kèm nhập tay).
- **Doanh thu ngày lễ hiện trống thay vì 0.** Báo cáo `SUM(total)` cho ngày không có đơn trả NULL, và dashboard hiển thị ô trống, bị hiểu là lỗi hệ thống.
- **Giá trị đơn trung bình bị thổi phồng.** `AVG(discount)` chỉ tính trên các đơn có giảm giá, bỏ qua đơn không giảm (NULL), nên "giảm giá trung bình mỗi đơn" cao gấp rưỡi thực tế.
- **Tên hiển thị trống.** `first_name || ' ' || middle_name || ' ' || last_name` ra NULL cho mọi khách không có tên đệm.
- **Hai khách cùng một email.** Cột `email` có ràng buộc `UNIQUE`, nhưng hai bản ghi với email NULL vẫn được chèn và về sau một luồng "điền email bổ sung" ghi trùng.

### 1.2 NULL là gì

**NULL** là dấu hiệu "**giá trị không biết hoặc không có**", không phải một giá trị. NULL không bằng 0, không bằng chuỗi rỗng, và quan trọng nhất là **không bằng chính nó**: hai giá trị không biết thì không thể nói là bằng nhau.

Vì vậy SQL dùng **logic ba giá trị**: mỗi điều kiện có thể là `TRUE`, `FALSE` hoặc `UNKNOWN`. Mọi phép so sánh có NULL (`=`, `<>`, `<`, `>`) cho `UNKNOWN`. Và quy tắc quyết định: **`WHERE` chỉ giữ dòng có điều kiện `TRUE`**; `FALSE` và `UNKNOWN` đều bị loại.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một phiếu khảo sát có ô "tuổi" bị bỏ trống. Hỏi "người này trên 30 tuổi không?" thì câu trả lời đúng là "không biết", không phải "không". Hỏi "hai người bỏ trống ô tuổi có cùng tuổi không?" cũng là "không biết". Nếu bạn lọc "những người không trên 30 tuổi", người bỏ trống không thuộc nhóm đó, mà cũng không thuộc nhóm "trên 30": họ rơi khỏi cả hai danh sách.

Phép so sánh đúng ở chỗ: NULL là "không biết", và mọi câu hỏi về nó đều ra "không biết". Nó thiếu một điểm: SQL không nhất quán tuyệt đối; một số chỗ như `GROUP BY`, `DISTINCT`, `ORDER BY` lại coi các NULL là "giống nhau" để gom hoặc sắp xếp chúng.

**Vị trí trong truy vấn.**

```text
 Dòng dữ liệu         Điều kiện WHERE tier <> 'gold'      Kết quả
 tier = 'gold'   ──▶   FALSE                         ──▶   loại
 tier = 'silver' ──▶   TRUE                          ──▶   giữ
 tier = NULL     ──▶   UNKNOWN                       ──▶   loại   ← dòng "biến mất" không báo lỗi
 Muốn giữ NULL: WHERE tier IS DISTINCT FROM 'gold'   hoặc   tier <> 'gold' OR tier IS NULL
```

### 1.3 Dùng NULL để làm gì

NULL có chỗ đứng hợp lý:

- **Giá trị chưa biết**: ngày giao hàng dự kiến chưa xác định.
- **Không áp dụng**: `paid_at` của đơn chưa thanh toán; `cancelled_reason` của đơn không huỷ.
- **Khoá ngoại tuỳ chọn**: đơn không có mã giới thiệu.

Mỗi chỗ dùng NULL là một chỗ mọi truy vấn về sau phải nhớ xử lý. Vì vậy câu hỏi khi thiết kế không phải "có cho NULL không" mà là "NULL ở đây nghĩa là gì, và có giá trị mặc định nào tốt hơn không".

### 1.4 Nguyên tắc chung

| Nguyên tắc | Ví dụ |
|---|---|
| Mặc định `NOT NULL`, chỉ cho NULL khi có ý nghĩa rõ | `status NOT NULL`, `paid_at` cho phép NULL |
| Kiểm tra NULL bằng `IS NULL`, không bằng `= NULL` | `WHERE phone IS NULL` |
| So sánh "khác" muốn tính NULL thì dùng `IS DISTINCT FROM` | `tier IS DISTINCT FROM 'gold'` |
| `NOT EXISTS` thay cho `NOT IN (subquery)` | Mục 3.3 |
| Bọc tổng bằng `COALESCE` khi hiển thị | `COALESCE(SUM(total), 0)` |

**Khi nào không cần lo nhiều:** cột `NOT NULL` không bao giờ gây các bẫy trong bài. Chỉ cột cho phép NULL, và các phép `LEFT JOIN` (sinh NULL cho phía không khớp), mới cần chú ý.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Mô hình quan hệ và SQL cốt lõi](database-relational-basics).

- **Mục 2**: thuật ngữ và bảng chân trị ba giá trị.
- **Mục 3**: so sánh, `WHERE`, `NOT IN` và `NOT EXISTS`, hàm tổng hợp, biểu thức và nối chuỗi, sắp xếp, `UNIQUE` và `GROUP BY`, `LEFT JOIN`.
- **Mục 4**: sửa sáu báo cáo của ShopNow, ánh xạ NULL sang Java, thiết kế cột để ít NULL, kiểm thử.
- **Mục 5–6**: các bẫy và lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom thuật ngữ và đưa ra bảng chân trị cần nhớ.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **NULL** | Dấu hiệu không biết / không có | `tier` của khách mới |
| **UNKNOWN** | Giá trị logic thứ ba, kết quả của so sánh với NULL | `NULL = 1` |
| **IS NULL / IS NOT NULL** | Kiểm tra NULL, luôn trả TRUE hoặc FALSE | `phone IS NULL` |
| **IS DISTINCT FROM** | So sánh "khác" coi NULL như một giá trị | `NULL IS DISTINCT FROM NULL` là FALSE |
| **`<=>`** | Toán tử so sánh "bằng" an toàn với NULL của MySQL | `NULL <=> NULL` là 1 |
| **COALESCE(a, b, ...)** | Trả giá trị khác NULL đầu tiên | `COALESCE(SUM(x), 0)` |
| **NULLIF(a, b)** | Trả NULL nếu a = b, ngược lại trả a | `x / NULLIF(y, 0)` |
| **NULLS FIRST / LAST** | Vị trí của NULL khi sắp xếp | `ORDER BY x NULLS LAST` |

**Bảng chân trị logic ba giá trị.**

```text
 AND       TRUE     FALSE    UNKNOWN          OR        TRUE   FALSE    UNKNOWN
 TRUE      TRUE     FALSE    UNKNOWN          TRUE      TRUE   TRUE     TRUE
 FALSE     FALSE    FALSE    FALSE            FALSE     TRUE   FALSE    UNKNOWN
 UNKNOWN   UNKNOWN  FALSE    UNKNOWN          UNKNOWN   TRUE   UNKNOWN  UNKNOWN

 NOT TRUE = FALSE     NOT FALSE = TRUE     NOT UNKNOWN = UNKNOWN   ← phủ định không "cứu" được dòng NULL
 WHERE và JOIN ON giữ dòng TRUE.   CHECK constraint chấp nhận TRUE và UNKNOWN (chỉ từ chối FALSE).
```

**Mô hình tư duy:** mỗi khi một cột có thể NULL xuất hiện trong điều kiện, hãy hỏi "dòng NULL sẽ đi về đâu?". Nếu câu trả lời là "bị loại" và bạn không cố ý, truy vấn sai.

## 3. Cơ chế hoạt động

Mục này đi qua từng chỗ NULL hành xử đặc biệt. Bảng mẫu dùng xuyên suốt:

```sql
CREATE TABLE customers (id int PRIMARY KEY, name text, tier text, phone text);
INSERT INTO customers VALUES
  (1, 'An',   NULL,     '0901'),
  (2, 'Bình', 'gold',   NULL),
  (3, 'Chi',  'silver', '0903'),
  (4, 'Dũng', NULL,     NULL);
```

### 3.1 So sánh với NULL

Đã chạy trên PostgreSQL 17:

```text
select null = null, null <> null, 1 = null;                → null | null | null
select null is null, null is distinct from null;           → true | false
select 1 is distinct from null, 1 is not distinct from 1;  → true | true
```

`NULL = NULL` không phải `TRUE` mà là `NULL` (UNKNOWN). Vì thế `WHERE phone = NULL` **không bao giờ** trả dòng nào, kể cả dòng có `phone` NULL; cách đúng là `WHERE phone IS NULL`. Một số công cụ và ORM cũ sinh `= NULL` khi tham số là null: đó là lý do truy vấn "tìm khách chưa có số điện thoại" qua API trả rỗng.

`IS DISTINCT FROM` và `IS NOT DISTINCT FROM` là phiên bản "an toàn với NULL" của `<>` và `=`: coi hai NULL là bằng nhau, NULL khác mọi giá trị. MySQL không có cú pháp này (MySQL 8.4 chỉ có `<=>` cho "bằng", "khác" viết là `NOT (a <=> b)`).

**Hệ quả thực tế:** không bao giờ viết `= NULL`; dùng `IS NULL`, và `IS [NOT] DISTINCT FROM` khi so sánh hai cột có thể NULL.

### 3.2 WHERE loại dòng UNKNOWN

Đã chạy trên bảng mẫu:

```text
select name from customers where tier <> 'gold';                  → Chi
select name from customers where tier is distinct from 'gold';    → An, Chi, Dũng
select name from customers where not (tier = 'gold');             → Chi
```

Với `tier <> 'gold'`, An và Dũng có điều kiện UNKNOWN nên bị loại: đó là sự cố "chiến dịch nâng hạng bỏ sót khách". Thêm `NOT` cũng không giúp: `NOT UNKNOWN` vẫn là UNKNOWN.

Câu hỏi nghiệp vụ quyết định cách viết. "Khách không phải hạng vàng" thường **bao gồm** khách chưa có hạng: viết `tier IS DISTINCT FROM 'gold'` hoặc `tier <> 'gold' OR tier IS NULL`, hoặc `COALESCE(tier, 'none') <> 'gold'`. Cách cuối gói cột vào hàm, làm index trên `tier` không dùng được; hai cách đầu dễ đọc hơn.

Điều tương tự xảy ra với `JOIN ... ON`: `ON a.x = b.x` không ghép hai dòng có `x` cùng là NULL.

**Hệ quả thực tế:** mọi điều kiện phủ định (`<>`, `NOT`, `NOT LIKE`) trên cột cho phép NULL là một câu hỏi: dòng NULL có thuộc kết quả không?

### 3.3 NOT IN gặp NULL trả rỗng

Đây là bẫy nổi tiếng nhất. Bảng `order_items` có một dòng `product_id` NULL:

```sql
CREATE TABLE products (id int PRIMARY KEY, name text);
INSERT INTO products VALUES (10,'Áo'), (11,'Quần'), (12,'Mũ');
CREATE TABLE order_items (order_id int, product_id int);
INSERT INTO order_items VALUES (1, 10), (2, NULL);
```

Đã chạy:

```text
select count(*) from products where id not in (select product_id from order_items);
  → 0
select count(*) from products p where not exists
  (select 1 from order_items oi where oi.product_id = p.id);
  → 2
```

Vì sao `NOT IN` trả 0? `11 NOT IN (10, NULL)` tương đương `11 <> 10 AND 11 <> NULL` = `TRUE AND UNKNOWN` = `UNKNOWN`. Với mọi id không có trong danh sách, kết quả luôn UNKNOWN; với id có trong danh sách thì FALSE. Không dòng nào TRUE. Một dòng NULL duy nhất trong subquery làm toàn bộ truy vấn trả rỗng: đó là sự cố "sản phẩm chưa từng bán".

`NOT EXISTS` không bị ảnh hưởng: nó hỏi "có dòng nào khớp không", và dòng NULL không khớp với sản phẩm nào, nên không chặn gì. `IN` (không có `NOT`) cũng an toàn vì `x IN (..., NULL)` vẫn TRUE khi x có trong danh sách.

Cách sửa, theo thứ tự ưu tiên:

1. **`NOT EXISTS`**: đúng với NULL, planner thường biến thành anti join hiệu quả.
2. `LEFT JOIN ... WHERE oi.product_id IS NULL`: tương đương anti join.
3. Giữ `NOT IN` nhưng thêm `WHERE product_id IS NOT NULL` trong subquery: đúng, nhưng dễ quên ở lần sửa sau.

Trong PostgreSQL, `NOT IN (subquery)` còn có thể chậm vì planner khó biến nó thành anti join (chính vì ngữ nghĩa NULL).

**Hệ quả thực tế:** quy ước team "không dùng `NOT IN` với subquery"; dùng `NOT EXISTS`.

### 3.4 Hàm tổng hợp và NULL

Các hàm tổng hợp (`COUNT(col)`, `SUM`, `AVG`, `MIN`, `MAX`) **bỏ qua NULL**; `COUNT(*)` đếm dòng. Đã chạy trên bảng mẫu:

```text
select count(*), count(phone), count(tier) from customers;     → 4 | 2 | 2
```

Bảng `payments(amount)` có giá trị 100, 300, NULL:

```text
select avg(amount), sum(amount)::numeric / count(*) from payments;   → 200 | 133.33
select sum(amount) from payments where false;                        → NULL
select coalesce(sum(amount), 0) from payments where false;           → 0
```

Ba hệ quả:

- **`AVG` chia cho số dòng khác NULL**, không phải tổng số dòng. Nếu NULL nghĩa là "không giảm giá" (tức 0), `AVG(discount)` cao hơn thực tế: sự cố "giảm giá trung bình thổi phồng". Cách đúng: `AVG(COALESCE(discount, 0))`, hoặc tốt hơn là thiết kế cột `discount NOT NULL DEFAULT 0`.
- **`SUM` trên tập rỗng là NULL**, không phải 0: sự cố "doanh thu ngày lễ trống". `COUNT` trên tập rỗng là 0.
- **`COUNT(col)` khác `COUNT(*)`**: `COUNT(phone)` là số khách có điện thoại. Dùng `COUNT(*)` khi muốn đếm dòng; `COUNT(DISTINCT col)` bỏ qua NULL.

**Hệ quả thực tế:** hỏi "NULL ở cột này nghĩa là 0 hay nghĩa là không biết?" trước khi dùng `AVG`; luôn `COALESCE` cho `SUM` hiển thị.

### 3.5 Biểu thức, nối chuỗi và hàm

Hầu hết phép toán và hàm **lan truyền NULL**: một toán hạng NULL thì kết quả NULL. Đã chạy:

```text
PostgreSQL: select 'Nguyễn ' || null, concat('Nguyễn ', null, 'An');   → null | Nguyễn An
            select 10 + null, null * 0;                               → null | null
MySQL:      select concat('a', null), concat_ws(' ', 'a', null, 'b');  → NULL | a b
```

Trong PostgreSQL, toán tử `||` lan truyền NULL nhưng hàm `concat()` và `concat_ws()` bỏ qua NULL. Trong MySQL, ngược lại, `CONCAT()` lan truyền NULL (chỉ `CONCAT_WS` bỏ qua). Code chuyển từ database này sang database kia rất dễ dính: sự cố "tên hiển thị trống".

`COALESCE` và `NULLIF` là hai công cụ chính:

- `COALESCE(middle_name, '')` thay NULL bằng chuỗi rỗng.
- `total / NULLIF(qty, 0)` tránh lỗi chia cho 0 bằng cách biến mẫu 0 thành NULL (kết quả NULL thay vì lỗi).

Trong `CASE WHEN col = 'x' THEN ...`, dòng NULL rơi vào nhánh `ELSE` (vì điều kiện UNKNOWN): nếu không có `ELSE`, kết quả là NULL.

**Hệ quả thực tế:** đọc rõ hàm nào lan truyền, hàm nào bỏ qua NULL trên database đang dùng; ghép chuỗi hiển thị dùng `concat_ws`.

### 3.6 Sắp xếp, UNIQUE, GROUP BY và DISTINCT

Ở các chỗ này SQL coi NULL "giống nhau" hoặc đặt nó ở một đầu, và mỗi database đặt một kiểu.

**Sắp xếp.** Đã chạy `ORDER BY tier ASC`:

- PostgreSQL: NULL **cuối** (`gold, silver, NULL, NULL`); `DESC` thì NULL đầu. Coi NULL lớn hơn mọi giá trị.
- MySQL: NULL **đầu** khi `ASC`. Coi NULL nhỏ hơn mọi giá trị.

PostgreSQL hỗ trợ `NULLS FIRST` / `NULLS LAST` tường minh; MySQL không có cú pháp này, phải viết `ORDER BY tier IS NULL, tier`. Phân trang theo cột có NULL mà không chỉ rõ thứ tự sẽ ra kết quả khác nhau giữa hai database, và phân trang keyset (`WHERE col > ?`) bỏ sót các dòng NULL.

**UNIQUE.** Theo chuẩn SQL, hai NULL không bằng nhau, nên ràng buộc `UNIQUE` cho phép **nhiều dòng NULL**. Đã chạy cả PostgreSQL và MySQL: chèn hai dòng `email` NULL vào cột `UNIQUE` đều thành công. PostgreSQL 15+ có `UNIQUE NULLS NOT DISTINCT`: đã thử, dòng NULL thứ hai báo `duplicate key value violates unique constraint`. Đó là sự cố "hai khách cùng email" ở mục 1.1: điều cần sửa thực ra là thiết kế (email có bắt buộc không), xem mục 4.5.

**GROUP BY và DISTINCT** gom mọi NULL vào **một nhóm**. `SELECT tier, count(*) FROM customers GROUP BY tier` trả ba nhóm: `gold 1`, `silver 1`, `NULL 2`. Báo cáo cần đặt tên cho nhóm này: `COALESCE(tier, '(chưa xếp hạng)')`.

**Hệ quả thực tế:** luôn chỉ rõ `NULLS FIRST/LAST` khi sắp xếp cột có NULL; biết rằng `UNIQUE` không chặn NULL trùng.

### 3.7 LEFT JOIN sinh ra NULL

Ngay cả khi mọi cột đều `NOT NULL`, `LEFT JOIN` sinh NULL cho phía phải khi không có dòng khớp. Hai lỗi phổ biến:

- **Điều kiện phía phải đặt trong WHERE** biến LEFT JOIN thành INNER JOIN:

```sql
-- Sai: khách không có đơn bị loại, vì o.status là NULL → UNKNOWN
SELECT c.name, o.id FROM customers c LEFT JOIN orders o ON o.customer_id = c.id
WHERE o.status = 'PAID';
-- Đúng: điều kiện của bảng phải nằm trong ON
SELECT c.name, o.id FROM customers c LEFT JOIN orders o
  ON o.customer_id = c.id AND o.status = 'PAID';
```

- **`COUNT(*)` sau LEFT JOIN** đếm 1 cho khách không có đơn (dòng có phía phải toàn NULL). Đếm số đơn phải dùng `COUNT(o.id)`.

Sơ đồ dưới đây theo truy vấn "sản phẩm chưa từng bán" đi qua `NOT IN` và `NOT EXISTS` trên cùng dữ liệu.

```flow
title: NOT IN và NOT EXISTS khi subquery chứa một dòng NULL
actors: Báo cáo, PostgreSQL, Bảng order_items
Báo cáo -> PostgreSQL: products WHERE id NOT IN (SELECT product_id FROM order_items) | Muốn tìm sản phẩm chưa bán.
PostgreSQL -> Bảng order_items: đọc product_id
Bảng order_items --> PostgreSQL: danh sách (10, NULL)
PostgreSQL -> PostgreSQL: 11 NOT IN (10, NULL) = TRUE AND UNKNOWN = UNKNOWN; mọi id đều UNKNOWN hoặc FALSE
PostgreSQL --> Báo cáo: 0 dòng | Không lỗi, chỉ thiếu dữ liệu.
Báo cáo -> PostgreSQL: products p WHERE NOT EXISTS (order_items khớp p.id)
PostgreSQL -> PostgreSQL: anti join; dòng NULL không khớp sản phẩm nào nên không chặn
PostgreSQL --> Báo cáo: 2 dòng (Quần, Mũ)
note: Một dòng NULL làm NOT IN trả rỗng; NOT EXISTS đúng với mọi dữ liệu
```

**Hệ quả thực tế:** sau `LEFT JOIN`, điều kiện lọc bảng phải đặt trong `ON`, đếm bằng cột khoá của bảng phải.

## 4. Sử dụng trong thực tế

Mục này sửa sáu báo cáo ở mục 1.1, rồi đi vào ánh xạ Java, thiết kế cột và kiểm thử. Lệnh đã chạy trên PostgreSQL 17 và MySQL 8.4.

### 4.1 Sửa chiến dịch nâng hạng

Bối cảnh: tìm khách "chưa phải hạng vàng", bao gồm khách chưa được xếp hạng.

```sql
-- PostgreSQL
SELECT id, name FROM customers WHERE tier IS DISTINCT FROM 'gold';

-- MySQL (không có IS DISTINCT FROM)
SELECT id, name FROM customers WHERE NOT (tier <=> 'gold');
-- hoặc viết rõ, chạy trên mọi database
SELECT id, name FROM customers WHERE tier <> 'gold' OR tier IS NULL;
```

Trong PostgreSQL, `IS DISTINCT FROM` không dùng được index B-Tree thông thường như `=`; với bảng lớn, dạng `tier <> 'gold' OR tier IS NULL` cho planner nhiều lựa chọn hơn (index có thể phục vụ `IS NULL`). Tốt hơn nữa là sửa gốc: khách mới được gán `tier = 'standard'` mặc định, cột `NOT NULL`. Khi đó câu hỏi "chưa xếp hạng" không còn tồn tại và mọi truy vấn trở lại đơn giản.

Đặt quy tắc review: mỗi điều kiện `<>` / `NOT` trên cột cho phép NULL phải có comment hoặc xử lý NULL tường minh.

### 4.2 Sửa sản phẩm chưa từng bán

Bối cảnh: truy vấn `NOT IN` trả rỗng.

```sql
SELECT p.id, p.name
FROM products p
WHERE NOT EXISTS (
    SELECT 1 FROM order_items oi WHERE oi.product_id = p.id
);
```

Kiểm tra kế hoạch: `EXPLAIN` cho thấy `Hash Anti Join` (PostgreSQL) thay vì một subplan chạy cho từng dòng. Cùng lúc, sửa dữ liệu nguồn: dòng `order_items` không có `product_id` là dữ liệu bẩn. Thêm ràng buộc:

```sql
-- Kiểm tra dữ liệu hiện có
SELECT count(*) FROM order_items WHERE product_id IS NULL;
-- Sửa / xoá các dòng đó, rồi
ALTER TABLE order_items ALTER COLUMN product_id SET NOT NULL;
```

Trên bảng lớn, `SET NOT NULL` quét cả bảng dưới khoá mạnh; cách không downtime là thêm `CHECK (product_id IS NOT NULL) NOT VALID`, `VALIDATE CONSTRAINT` (khoá nhẹ), rồi `SET NOT NULL` (PostgreSQL 12+ dùng constraint đã validate để bỏ qua bước quét). Chi tiết ở bài [Migration không downtime](database-zero-downtime-migration).

### 4.3 Sửa báo cáo doanh thu và giá trị trung bình

Bối cảnh: ngày không có đơn hiện trống; giảm giá trung bình bị thổi phồng.

```sql
-- Doanh thu từng ngày trong tháng, kể cả ngày không có đơn
SELECT d::date AS day,
       COALESCE(SUM(o.total_vnd), 0) AS revenue,
       COUNT(o.id)                   AS orders          -- không phải COUNT(*)
FROM generate_series('2026-11-01'::date, '2026-11-30', interval '1 day') d
LEFT JOIN orders o
       ON o.created_at >= d AND o.created_at < d + interval '1 day'
      AND o.status = 'PAID'                              -- điều kiện của bảng phải nằm trong ON
GROUP BY d
ORDER BY d;
```

Ba điểm NULL trong một truy vấn: `COALESCE(SUM(...), 0)`, `COUNT(o.id)` thay vì `COUNT(*)` (ngày không có đơn đếm 0 chứ không phải 1), và `o.status = 'PAID'` trong `ON` thay vì `WHERE` (nếu không, ngày không có đơn bị loại hẳn).

Giảm giá trung bình:

```sql
SELECT AVG(COALESCE(discount_vnd, 0)) AS avg_discount_per_order,    -- trên mọi đơn
       AVG(discount_vnd)              AS avg_discount_when_applied   -- chỉ đơn có giảm
FROM orders WHERE status = 'PAID';
```

Hai con số đều có nghĩa, nhưng là hai câu hỏi khác nhau; đặt tên cột rõ để người đọc báo cáo không nhầm.

### 4.4 Sửa tên hiển thị

Bối cảnh: ghép tên ra NULL khi thiếu tên đệm.

```sql
-- PostgreSQL và MySQL đều có concat_ws, bỏ qua NULL
SELECT concat_ws(' ', last_name, middle_name, first_name) AS full_name FROM customers;
```

`concat_ws` bỏ qua NULL nhưng **không** bỏ qua chuỗi rỗng: nếu dữ liệu có `middle_name = ''`, kết quả có hai dấu cách. Chuẩn hoá ở đầu ghi: chuỗi rỗng thành NULL (`NULLIF(trim(middle_name), '')`) hoặc ngược lại, chọn một quy ước và áp dụng nhất quán. Trộn cả NULL và chuỗi rỗng cho cùng một ý nghĩa "không có" là nguồn lỗi kéo dài (Oracle còn coi chuỗi rỗng là NULL, làm mọi thứ phức tạp thêm khi di chuyển dữ liệu).

### 4.5 Sửa email trùng với UNIQUE và NULL

Bối cảnh: cột `email UNIQUE` cho phép nhiều NULL, và luồng điền email bổ sung về sau ghi trùng.

Ràng buộc `UNIQUE` vẫn chặn trùng ở **giá trị khác NULL**: hai khách không thể cùng điền `an@shopnow.vn`. Sự cố thật đến từ luồng điền bổ sung chạy `UPDATE` không kiểm tra lỗi trùng ở ứng dụng và nuốt exception. Cách sửa gồm hai phần:

1. Xử lý lỗi `23505 unique_violation` ở ứng dụng thay vì bỏ qua.
2. Quyết định ngữ nghĩa: nếu mỗi khách bắt buộc có email, cột `NOT NULL` là đủ. Nếu email tuỳ chọn và nhiều NULL là hợp lệ, giữ `UNIQUE` thường. Chỉ dùng `UNIQUE NULLS NOT DISTINCT` (PostgreSQL 15+) khi thật sự muốn "tối đa một dòng NULL", ví dụ một cấu hình mặc định duy nhất có `tenant_id` NULL.

So sánh email thường cần không phân biệt hoa thường: `CREATE UNIQUE INDEX ON customers (lower(email))`. Index này cũng cho phép nhiều NULL.

### 4.6 NULL ở phía Java

Bối cảnh: NULL đi qua JDBC và JPA cũng gây lỗi.

```java
// JDBC: getInt trả 0 khi cột NULL; phải hỏi wasNull()
int points = rs.getInt("loyalty_points");
if (rs.wasNull()) { /* không biết, không phải 0 */ }

// Tốt hơn: đọc kiểu đối tượng, NULL thành null
Integer pointsOrNull = rs.getObject("loyalty_points", Integer.class);

// Truyền tham số NULL: dùng setNull với kiểu SQL, hoặc setObject(i, null, Types.INTEGER)
ps.setNull(3, java.sql.Types.VARCHAR);
```

Với JPA, thuộc tính kiểu nguyên thuỷ (`int`, `long`, `boolean`) gặp cột NULL sẽ báo lỗi khi nạp entity; dùng kiểu bọc (`Integer`, `Long`, `Boolean`) cho cột cho phép NULL. Spring Data JPA với phương thức `findByPhone(String phone)` sinh `WHERE phone = ?`, và gọi với `null` thì không trả gì; dùng `findByPhoneIsNull()` cho trường hợp đó.

### 4.7 Thiết kế để ít NULL và kiểm thử

Bối cảnh: giảm số chỗ phải nhớ xử lý NULL.

- Cột có giá trị mặc định tự nhiên thì `NOT NULL DEFAULT`: `discount_vnd NOT NULL DEFAULT 0`, `tier NOT NULL DEFAULT 'standard'`, `is_active NOT NULL DEFAULT true`.
- Thuộc tính chỉ áp dụng cho một số dòng và có nhiều cột đi kèm (thông tin huỷ đơn: lý do, người huỷ, thời điểm) có thể tách bảng riêng `order_cancellations`, thay vì ba cột NULL ở mọi đơn.
- Giữ NULL khi "không biết" khác thật sự với mọi giá trị: `delivered_at` của đơn chưa giao.

Kiểm thử: mỗi truy vấn báo cáo có test với **bộ dữ liệu chứa NULL** ở mọi cột cho phép NULL, và với tập rỗng (ngày không có đơn). Testcontainers chạy đúng phiên bản database production, vì thứ tự NULL và hành vi `CONCAT` khác nhau giữa PostgreSQL và MySQL; test trên H2 không phát hiện được.

## 5. Bẫy thường gặp và sự cố

Mỗi bẫy dưới đây cho kết quả sai mà không có lỗi.

### 5.1 So sánh = NULL

- **Triệu chứng:** truy vấn tìm dòng thiếu dữ liệu luôn trả rỗng.
- **Nguyên nhân:** `col = NULL` là UNKNOWN với mọi dòng (mục 3.1).
- **Cách phát hiện:** tìm `= NULL`, `<> NULL` trong code; ORM sinh `= ?` với tham số null.
- **Cách sửa:** `IS NULL`, `IS DISTINCT FROM`; phương thức `...IsNull` trong Spring Data.

### 5.2 NOT IN với subquery có NULL

- **Triệu chứng:** truy vấn "những X không có Y" trả rỗng sau khi dữ liệu có một dòng NULL.
- **Nguyên nhân:** `x NOT IN (..., NULL)` không bao giờ TRUE (mục 3.3).
- **Cách phát hiện:** kiểm tra subquery có cột cho phép NULL; so kết quả với `NOT EXISTS`.
- **Cách sửa:** `NOT EXISTS`; cột `NOT NULL` khi có thể.

### 5.3 AVG và SUM với NULL

- **Triệu chứng:** trung bình cao hơn thực tế; tổng hiện trống.
- **Nguyên nhân:** hàm tổng hợp bỏ qua NULL; `SUM` trên tập rỗng là NULL (mục 3.4).
- **Cách phát hiện:** so `AVG(col)` với `SUM(col) / COUNT(*)`.
- **Cách sửa:** `COALESCE` theo đúng ngữ nghĩa; `NOT NULL DEFAULT 0`.

### 5.4 Điều kiện LEFT JOIN đặt trong WHERE

- **Triệu chứng:** dòng không khớp ở bảng trái biến mất; LEFT JOIN hành xử như INNER JOIN.
- **Nguyên nhân:** cột bảng phải là NULL, điều kiện WHERE thành UNKNOWN (mục 3.7).
- **Cách phát hiện:** đếm dòng trước và sau thêm điều kiện; `EXPLAIN` cho thấy planner đã chuyển thành inner join.
- **Cách sửa:** đưa điều kiện của bảng phải vào `ON`.

### 5.5 Thứ tự NULL khác giữa các database

- **Triệu chứng:** phân trang trả dòng trùng hoặc thiếu; kết quả sắp xếp khác giữa PostgreSQL và MySQL.
- **Nguyên nhân:** PostgreSQL đặt NULL cuối khi ASC, MySQL đặt đầu (mục 3.6).
- **Cách phát hiện:** test sắp xếp với dữ liệu NULL trên đúng database.
- **Cách sửa:** `NULLS LAST` tường minh (MySQL: `ORDER BY col IS NULL, col`); phân trang keyset theo cột `NOT NULL`.

:::pitfall CHECK chấp nhận UNKNOWN
Ràng buộc `CHECK (discount_vnd >= 0)` không chặn giá trị NULL, vì `NULL >= 0` là UNKNOWN và CHECK chỉ từ chối FALSE. Muốn bắt buộc có giá trị, thêm `NOT NULL` riêng; `CHECK` không thay được nó.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi làm việc với NULL.

| Tình huống | Cách viết an toàn | Tránh |
|---|---|---|
| Kiểm tra thiếu giá trị | `col IS NULL` | `col = NULL` |
| "Khác X" kể cả NULL | `IS DISTINCT FROM` (MySQL `NOT (a <=> b)`) | `col <> X` |
| "Không có trong tập" | `NOT EXISTS` | `NOT IN (subquery)` |
| Tổng hiển thị | `COALESCE(SUM(x), 0)` | `SUM(x)` trần |
| Trung bình khi NULL nghĩa là 0 | `AVG(COALESCE(x, 0))` | `AVG(x)` |
| Ghép chuỗi | `concat_ws` | `||` (PostgreSQL), `CONCAT` (MySQL) |
| Chia an toàn | `a / NULLIF(b, 0)` | `a / b` |
| Sắp xếp | `NULLS FIRST/LAST` | Dựa vào mặc định |
| Tối đa một NULL | `UNIQUE NULLS NOT DISTINCT` (PG15+) | `UNIQUE` thường |

**Cho phép NULL hay không:**

| Lựa chọn | Ưu | Nhược |
|---|---|---|
| `NOT NULL DEFAULT` | Truy vấn đơn giản, không bẫy | Phải có giá trị mặc định có nghĩa |
| Cho phép NULL | Phân biệt "không biết" với giá trị thật | Mọi truy vấn phải nhớ xử lý |
| Tách bảng phụ | Không có cột NULL hàng loạt | Thêm JOIN |

**Cây quyết định nhanh:**

```text
Cột mới có cần cho phép NULL?
├─ Có giá trị mặc định tự nhiên (0, false, 'standard')? → NOT NULL DEFAULT
├─ Chỉ áp dụng cho ít dòng, nhiều cột đi kèm?             → bảng phụ
└─ "Không biết / chưa xảy ra" khác mọi giá trị?            → cho phép NULL, và:
     ├─ điều kiện phủ định       → IS DISTINCT FROM hoặc OR col IS NULL
     ├─ loại trừ theo bảng khác  → NOT EXISTS
     ├─ tổng hợp                 → COALESCE theo đúng ngữ nghĩa
     └─ sắp xếp, phân trang      → NULLS FIRST/LAST tường minh
```

## 7. Góc phỏng vấn

Câu hỏi về NULL rất hay xuất hiện ở vòng SQL: người phỏng vấn đưa một truy vấn và hỏi vì sao nó trả rỗng.

:::interview "Vì sao WHERE id NOT IN (SELECT ...) trả rỗng dù rõ ràng có dòng thoả mãn?"
**Cấu trúc câu trả lời:**

1. SQL dùng logic ba giá trị; so sánh với NULL cho UNKNOWN, và WHERE chỉ giữ dòng TRUE.
2. `x NOT IN (a, NULL)` bằng `x <> a AND x <> NULL` = `TRUE AND UNKNOWN` = UNKNOWN: chỉ cần subquery có một NULL là không dòng nào TRUE.
3. Sửa bằng `NOT EXISTS` (anti join, không bị NULL ảnh hưởng) hoặc lọc `IS NOT NULL` trong subquery; tốt nhất cột `NOT NULL`.
4. Kèm theo: `IN` không bị ảnh hưởng; `NOT EXISTS` thường còn nhanh hơn trong PostgreSQL.

**Điểm cộng:** nhắc `WHERE col <> 'x'` cũng loại dòng NULL; `IS DISTINCT FROM`.

**Câu trả lời bị trừ điểm:** "do lỗi database" hay "NOT IN chậm nên trả rỗng".
:::

:::interview "COUNT(*), COUNT(col) và AVG(col) xử lý NULL thế nào?"
**Trả lời:** `COUNT(*)` đếm mọi dòng; `COUNT(col)` đếm dòng có col khác NULL; `SUM`, `AVG`, `MIN`, `MAX` bỏ qua NULL. Vì thế `AVG(col)` chia cho số dòng khác NULL: với 100, 300, NULL ra 200 chứ không phải 133,33. Nếu NULL nghĩa là 0 thì dùng `AVG(COALESCE(col, 0))`. `SUM` trên tập rỗng trả NULL, nên báo cáo bọc `COALESCE(SUM(...), 0)`. Sau `LEFT JOIN`, đếm bằng `COUNT(cột_khoá_bảng_phải)` để dòng không khớp được 0.

**Câu trả lời bị trừ điểm:** "COUNT(col) và COUNT(*) như nhau".
:::

## Key takeaways

- NULL là "không biết": mọi so sánh với NULL cho UNKNOWN, và WHERE chỉ giữ dòng TRUE nên dòng NULL lặng lẽ biến mất.
- Dùng `IS NULL` và `IS DISTINCT FROM`; `col <> 'x'` loại cả dòng NULL, `col = NULL` không bao giờ khớp.
- `NOT IN (subquery)` gặp một NULL là trả rỗng; dùng `NOT EXISTS`.
- Hàm tổng hợp bỏ qua NULL: AVG chia cho số dòng khác NULL, SUM tập rỗng là NULL, `COUNT(col)` khác `COUNT(*)`.
- UNIQUE cho nhiều NULL, GROUP BY gom NULL thành một nhóm, thứ tự NULL khác giữa PostgreSQL và MySQL.
- Cách phòng tốt nhất là thiết kế: `NOT NULL DEFAULT` khi có giá trị mặc định có nghĩa, chỉ giữ NULL khi "không biết" thật sự.
