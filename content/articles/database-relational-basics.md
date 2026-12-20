---
id: art-database-relational-basics
slug: database-relational-basics
title: "Mô hình quan hệ và SQL cốt lõi: khoá, ràng buộc, JOIN và chuẩn hoá"
summary: "Giải phẫu mô hình quan hệ từ gốc: cách bảng, dòng, PK/FK liên kết dữ liệu; cơ chế DB kiểm tra ràng buộc dưới tải đồng thời; minh hoạ từng phép JOIN, GROUP BY, NULL ba giá trị và chuẩn hoá 1NF–3NF bằng dữ liệu thật."
topic: database
subtopic: "SQL"
level: basic
readTimeMin: 38
tags: [sql, relational, primary-key, foreign-key, constraint, join, normalization]
updatedAt: 2026-12-19
relatedQuestions: [q-database-07, q-database-08, q-database-09]
relatedArticles: [database-query-execution-basics, database-sql-vs-nosql, database-data-types, database-null-semantics, database-schema-design, database-sql-aggregation-window]
---

Phần lớn sự cố dữ liệu khó gỡ nhất trên production không đến từ câu SQL dài vài trăm dòng, mà từ một schema lỏng lẻo cho phép đơn hàng trỏ tới sản phẩm đã xoá, hai tài khoản cùng một email, hay câu `LEFT JOIN` âm thầm làm mất khách hàng chưa có đơn. Hiểu rõ cách database quan hệ tổ chức dữ liệu, thực thi ràng buộc, ghép bảng và xử lý `NULL` là nền tảng để viết SQL không dính bug ngầm và thiết kế schema sống khoẻ nhiều năm.

*(Đã quen khái niệm bảng và khoá? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng vào Mục 2–5 để xem cơ chế kiểm tra ràng buộc đồng thời, bảng minh hoạ JOIN/fanout, logic ba giá trị của `NULL`, chuẩn hoá 1NF–3NF và cách bắt lỗi SQLSTATE trong Spring Boot.)*

## 1. Tổng quan: mô hình quan hệ tổ chức dữ liệu ra sao

Mục này làm rõ bài toán thực tế khi lưu dữ liệu tự do và giải phẫu cấu trúc cốt lõi của mô hình quan hệ gồm bảng, dòng, cột, khoá chính và khoá ngoại.

### 1.1 Vấn đề thực tế khi thiết kế bảng thiếu kỷ luật

Phiên bản đầu của sàn thương mại điện tử **ShopNow** dựng gấp bằng một bảng duy nhất `orders_raw` nhồi chung thông tin đơn hàng, tên khách, email và danh sách sản phẩm dạng chuỗi `"SKU-1:2,SKU-7:1"`. Sau ba tháng chạy thật, ba sự cố nổ ra liên tiếp:

- **Dữ liệu lệch nhau khi cập nhật:** Khách đổi email, đội dev cập nhật ở màn hình tài khoản nhưng 40 đơn cũ vẫn giữ email cũ khiến hoá đơn gửi nhầm.
- **Không thể thống kê bằng SQL:** Câu hỏi đơn giản "sản phẩm nào bán chạy nhất tuần" buộc service Java phải kéo hàng trăm nghìn dòng lên RAM rồi tự tách chuỗi bằng `split(",")`.
- **Dữ liệu bẩn lọt thẳng xuống đĩa:** Một bug ở bản deploy mới ghi xuống `quantity = -3` và một đơn hàng trỏ tới sản phẩm đã xoá. Không có lỗi nào văng ra cho tới khi đối soát cuối tháng lệch tiền.

Cốt lõi của ba lỗi trên là dữ liệu bị **lưu trùng lặp khắp nơi** và **không có hợp đồng ràng buộc** ở tầng lưu trữ.

### 1.2 Bản chất bảng, dòng (tuple), cột, khoá chính và khoá ngoại

**Database quan hệ** (*Relational Database*) tổ chức dữ liệu thành các **bảng** (*table* hoặc *relation*). Mỗi bảng đại diện cho một loại thực thể độc lập (khách hàng, sản phẩm, đơn hàng); mỗi **dòng** (*row* hoặc **tuple**) là một bản ghi cụ thể; mỗi **cột** (*column* hoặc *attribute*) là một thuộc tính có kiểu dữ liệu rõ ràng.

Thay vì chép tên khách hàng hay tên sản phẩm vào từng đơn hàng, các bảng nối với nhau qua hai loại **khoá** (*key*):

- **Khoá chính (`PRIMARY KEY` — PK):** Một cột (hoặc nhóm cột) định danh duy nhất mỗi dòng trong bảng. Nó tự động kết hợp hai ràng buộc `UNIQUE` và `NOT NULL`, đồng thời PostgreSQL và MySQL đều tự tạo sẵn một B-Tree index cho PK. Mỗi bảng chỉ có đúng **một** PK (không bắt buộc phải là số tự tăng; có thể là UUID hay khoá ghép nhiều cột).
- **Khoá ngoại (`FOREIGN KEY` — FK):** Cột ở bảng con chứa giá trị tham chiếu tới PK (hoặc cột `UNIQUE`) của bảng cha. Database cưỡng chế mọi giá trị khác `NULL` ở cột FK phải **đang tồn tại** ở bảng cha.

Hãy nhìn trực tiếp cách 4 bảng cốt lõi của ShopNow lưu dữ liệu thật và liên kết với nhau:

```text
[customers] (PK: id)            [orders] (PK: id, FK: customer_id)
+----+---------------+          +----+-------------+--------+
| id | email         | <---+    | id | customer_id | status |
+----+---------------+     |    +----+-------------+--------+
|  1 | an@x.vn       |     +----| 10 |           1 | PAID   |
|  2 | binh@x.vn     |          | 11 |           1 | NEW    |
+----+---------------+          +----+-------------+--------+
                                   ^
[order_lines] (PK ghép: order_id, product_id)
+----------+------------+-----+-----------+    [products] (PK: id)
| order_id | product_id | qty | price_vnd |    +----+----------+
+----------+------------+-----+-----------+    | id | name     |
|       10 |        101 |   2 |    150000 |--->|101 | Áo thun  |
|       10 |        102 |   1 |    300000 |--->|102 | Quần jean|
+----------+------------+-----+-----------+    +----+----------+
```

Nhìn vào mô hình trên, bạn thấy ngay sức mạnh của tư duy **schema là hợp đồng dữ liệu**:
- Email của khách `id = 1` chỉ nằm ở đúng một dòng trong `customers`; sửa một chỗ là toàn hệ thống thấy giá trị mới.
- Mọi đường ghi (API Spring Boot, cron job, script sửa tay của DBA, hay một bản deploy cũ đang chạy song song) đều phải đi qua database. Đặt quy tắc ở đây thì không một dòng code lỗi nào có thể đi vòng qua được.

## 2. Cơ chế hoạt động của ràng buộc dưới tải thực tế

Mục này giải phẫu điều gì xảy ra bên trong PostgreSQL (và điểm khác biệt ở MySQL 8) từ lúc ứng dụng gửi câu `INSERT`/`DELETE` cho tới khi ràng buộc chặn dữ liệu sai — đặc biệt khi hai request chạy đồng thời.

### 2.1 Năm bước PostgreSQL kiểm tra ràng buộc khi ghi dữ liệu

Khi ứng dụng gửi một câu `INSERT INTO order_lines (order_id, product_id, qty, price_vnd) VALUES (10, 999, 2, 150000)`, PostgreSQL chạy tuần tự 5 bước trước khi chấp nhận dòng dữ liệu:

1. **Dựng dòng và ép kiểu:** Điền giá trị `DEFAULT` cho các cột bỏ trống, chuyển kiểu đầu vào (ép thất bại sẽ ném mã chuẩn SQLSTATE `22P02`).
2. **Kiểm tra `NOT NULL` và `CHECK` cục bộ:** Thực hiện ngay trên dữ liệu của dòng đang dựng, không cần đọc đĩa hay tra bảng khác nên cực kỳ rẻ. Vi phạm ném `23502` (`not_null_violation`) hoặc `23514` (`check_violation`).
3. **Ghi dòng vào bảng (Heap) và chèn khoá vào các Index:** Với mọi index `UNIQUE` hoặc `PRIMARY KEY`, lúc chèn khoá vào B-Tree, database kiểm tra trùng lặp ngay tại tầng index. Nếu trùng, ném `23505` (`unique_violation`).
4. **Kiểm tra khoá ngoại (`FOREIGN KEY`):** PostgreSQL cài đặt FK bằng trigger nội bộ: nó chạy truy vấn tra PK của bảng cha (`SELECT 1 FROM products WHERE id = 999 FOR KEY SHARE`) để vừa kiểm tra tồn tại, vừa **khoá nhẹ** dòng sản phẩm đó nhằm ngăn một transaction khác xoá mất sản phẩm trong lúc đơn hàng chưa commit. Không thấy dòng cha sẽ ném `23503` (`foreign_key_violation`).
5. **Huỷ lệnh khi có bất kỳ vi phạm nào:** Toàn bộ câu lệnh bị huỷ. Lưu ý đặc thù của PostgreSQL: một khi câu lệnh báo lỗi bên trong transaction, **cả transaction chuyển sang trạng thái lỗi** — mọi câu SQL tiếp theo đều bị từ chối với mã `25P02` cho đến khi bạn `ROLLBACK` hoặc quay về `SAVEPOINT`.

Sơ đồ luồng dưới đây tái hiện chính sự cố ở Mục 1.1 khi một bug ở `OrderService` gửi mã sản phẩm `999` đã bị xoá:

```flow
title: Cơ chế PostgreSQL chặn dòng đơn hàng trỏ tới sản phẩm không tồn tại
actors: OrderService, PostgreSQL, Bảng products
OrderService -> PostgreSQL: INSERT order_lines (product_id=999, qty=2) | Code gửi mã sản phẩm đã bị xoá khỏi hệ thống.
PostgreSQL -> PostgreSQL: Kiểm tra NOT NULL & CHECK (qty > 0) | Đạt kiểm tra cục bộ vì qty = 2 > 0.
PostgreSQL -> Bảng products: Tra PK id = 999 (FOR KEY SHARE) | Trigger FK tìm khoá cha trong B-Tree PK của products.
Bảng products --> PostgreSQL: Không tìm thấy dòng id = 999 | Khoá ngoại xác nhận sản phẩm không tồn tại.
PostgreSQL -x OrderService: ERROR 23503 (foreign_key_violation) | Toàn bộ INSERT bị huỷ; dữ liệu mồ côi không thể lọt xuống đĩa.
note: Ứng dụng dựa vào mã SQLSTATE 23xxx để xử lý lỗi chính xác, không parse chuỗi message tiếng Anh
```

Mặc định kiểm tra FK chạy ở cuối mỗi câu lệnh; nếu cần chèn hai bảng tham chiếu vòng nhau trong cùng transaction, bạn có thể khai báo `DEFERRABLE INITIALLY DEFERRED` để dời kiểm tra tới thời điểm `COMMIT`.

### 2.2 Race condition với `UNIQUE` và chiều ngược của khoá ngoại

Rất nhiều lập trình viên Java thắc mắc: *"Trong Service tôi đã gọi `if (repo.existsByEmail(email)) throw ...` rồi, sao vẫn cần `UNIQUE` ở database?"*

Lý do nằm ở khoảng hở thời gian (**race condition**): khi An và Bình bấm đăng ký cùng email `a@x.vn` lệch nhau 2 mili giây, cả hai thread đều chạy `SELECT` thấy chưa có ai dùng email đó, rồi cả hai cùng gọi `INSERT`. Không có `UNIQUE`, bảng `customers` lập tức sinh ra 2 dòng trùng email.

Khi có `UNIQUE`, PostgreSQL đóng kín khoảng hở này ở tầng B-Tree index:

```flow
title: Hai request đồng thời đăng ký cùng một email khi có ràng buộc UNIQUE
actors: Request A, PostgreSQL, Request B
Request A -> PostgreSQL: BEGIN; INSERT email='a@x.vn' | Chèn thành công khoá vào Unique Index (chưa commit).
Request B -> PostgreSQL: BEGIN; INSERT email='a@x.vn' | Chạm đúng khoá 'a@x.vn' đang ở trạng thái chưa commit.
PostgreSQL -> PostgreSQL: Tạm dừng Request B chờ Transaction A | DB chưa thể kết luận trùng hay không cho tới khi A xong.
Request A -> PostgreSQL: COMMIT | Xác nhận email 'a@x.vn' thuộc về A.
PostgreSQL -x Request B: ERROR 23505 (unique_violation) | Nếu A rollback, B sẽ được phép chèn thành công.
```

Ngoài chiều ghi bảng con, khoá ngoại còn bảo vệ **chiều ngược lại** khi bạn xoá hoặc sửa PK của bảng cha (ví dụ xoá một sản phẩm trong `products`). Database sẽ tự quét bảng con `order_lines` xem còn dòng nào trỏ tới `product_id` đó không, rồi xử lý theo khai báo `ON DELETE`:

| Khai báo `ON DELETE` | Hành vi khi xoá dòng cha | Khi nào nên chọn |
|---|---|---|
| `NO ACTION` *(mặc định)* | Từ chối xoá nếu còn dòng con (có thể dời kiểm tra tới `COMMIT` nếu `DEFERRABLE`) | Dữ liệu nghiệp vụ độc lập (`products`, `customers`) |
| `RESTRICT` | Từ chối ngay lập tức, không cho phép dời tới `COMMIT` | Muốn chặn cứng không ngoại lệ |
| `CASCADE` | Xoá tự động toàn bộ các dòng con liên quan | Dòng con vô nghĩa nếu thiếu cha (`order_lines` theo `orders`) |
| `SET NULL` / `SET DEFAULT` | Gán cột FK ở bảng con về `NULL` hoặc giá trị mặc định | Quan hệ tuỳ chọn (ví dụ `assigned_staff_id`) |

:::pitfall PostgreSQL không tự tạo index cho cột khoá ngoại
Khác với MySQL InnoDB tự động đánh index cho mọi cột `FOREIGN KEY`, PostgreSQL **chỉ** tự tạo index cho `PRIMARY KEY` và `UNIQUE`. Nếu thiếu index trên `order_lines(product_id)`, mỗi lần xoá một sản phẩm ở bảng cha, PostgreSQL phải quét toàn bộ bảng `order_lines` để chắc chắn không còn dòng con nào tham chiếu tới nó.
:::

**Khác biệt đáng nhớ trên MySQL 8:** Ràng buộc `CHECK` chỉ thực sự có hiệu lực từ **MySQL 8.0.16** trở lên (các bản cũ đọc cú pháp rồi âm thầm bỏ qua). Ngoài ra, nếu tắt chế độ strict (`STRICT_TRANS_TABLES`), MySQL có thể tự cắt chuỗi quá dài hoặc đổi dữ liệu sai thành số `0` kèm warning thay vì báo lỗi.

## 3. Cơ chế JOIN, GROUP BY và logic ba giá trị của `NULL`

Mục này giải thích rõ bản chất dữ liệu biến đổi thế nào qua từng phép `JOIN`, thứ tự xử lý thật sự của một câu `SELECT` có `GROUP BY`, và vì sao `NULL` thường gây ra những câu truy vấn "không lỗi nhưng trả sai kết quả".

### 3.1 Minh hoạ `INNER`, `LEFT`, `CROSS` và `ANTI JOIN` bằng bảng thật

Về mặt **logic**, mọi phép `JOIN` bắt đầu từ tích Descartes (ghép mọi dòng bảng trái với mọi dòng bảng phải) rồi giữ lại các cặp thoả điều kiện `ON`. Dưới tầng vật lý, database không ghép mù quáng như vậy mà chọn thuật toán tối ưu (Nested Loop qua index, Hash Join hoặc Merge Join — xem thêm [Một câu SQL được thực thi thế nào](database-query-execution-basics)), nhưng tập kết quả bắt buộc khớp 100% với định nghĩa logic.

Giả sử ta có hai bảng mẫu nhỏ gồm 3 khách hàng và 3 đơn hàng (lưu ý: Bình chưa có đơn nào, còn đơn `12` bị mồ côi `cust_id = 9` để thấy rõ phép ghép):

```text
[customers]                 [orders]
+----+------+               +----+---------+--------+
| id | name |               | id | cust_id | status |
+----+------+               +----+---------+--------+
|  1 | An   |               | 10 |       1 | PAID   |
|  2 | Bình |               | 11 |       1 | NEW    |
|  3 | Chi  |               | 12 |       9 | PAID   |
+----+------+               +----+---------+--------+

1) INNER JOIN (c.id = o.cust_id) — chỉ giữ cặp khớp cả 2 phía:
+------+------+--------+
| name | o.id | status |
+------+------+--------+
| An   |   10 | PAID   |   <-- An có 2 đơn -> nhân thành 2 dòng!
| An   |   11 | NEW    |   (Bình, Chi và đơn 12 bị loại sạch)
+------+------+--------+

2) LEFT JOIN (c.id = o.cust_id) — giữ MỌI dòng bảng trái:
+------+------+--------+
| name | o.id | status |
+------+------+--------+
| An   |   10 | PAID   |
| An   |   11 | NEW    |
| Bình | NULL | NULL   |   <-- Không khớp -> phía phải điền NULL
| Chi  | NULL | NULL   |
+------+------+--------+

3) ANTI JOIN (LEFT JOIN ... WHERE o.id IS NULL) — bên trái chưa có:
+------+
| name |   --> Chỉ còn: Bình, Chi (khách chưa từng đặt đơn)
+------+

4) CROSS JOIN (không có ON) — mọi cặp có thể (3 x 3 = 9 dòng):
(An,10), (An,11), (An,12), (Bình,10), ..., (Chi,12)
```

Nhìn thẳng vào bảng kết quả trên, bạn tránh được ngay **ba cái bẫy kinh điển** khi viết `JOIN`:

1. **Đặt điều kiện bảng phải ở `WHERE` biến `LEFT JOIN` thành `INNER JOIN`:** Mệnh đề `ON` lọc *trong lúc ghép*, còn `WHERE` lọc *sau khi đã ghép xong*. Nếu bạn viết `LEFT JOIN orders o ON o.cust_id = c.id WHERE o.status = 'PAID'`, hai dòng `(Bình, NULL, NULL)` và `(Chi, NULL, NULL)` có `o.status` là `NULL` sẽ bị `WHERE` đá văng — làm mất sạch khách chưa có đơn! Muốn lấy "mọi khách kèm đơn đã thanh toán nếu có", bắt buộc phải đặt `AND o.status = 'PAID'` vào trong **`ON`**.
2. **JOIN hai quan hệ 1-N cùng lúc gây nhân dòng (Fanout):** Một đơn hàng có **3** dòng sản phẩm (`order_lines`) và **2** lần thanh toán (`payments`). Nếu bạn `JOIN` cả hai bảng đó thẳng vào `orders`, database tạo ra tích **3 × 2 = 6 dòng** — mỗi khoản thanh toán bị lặp đúng **3 lần**! Gọi `SUM(payments.amount)` lúc này sẽ ra số tiền **gấp 3 lần** thực tế (và dùng `SUM(DISTINCT ...)` cũng sai nếu hai lần thanh toán cùng số tiền). Cách đúng duy nhất là tổng hợp từng bảng con trong subquery hoặc CTE trước rồi mới `JOIN`.
3. **Khoá ngoại không bắt buộc để `JOIN`:** SQL cho phép `JOIN` bất kỳ hai cột nào cùng kiểu dữ liệu; khoá ngoại chỉ đảm bảo không xuất hiện dòng mồ côi như đơn `12` ở ví dụ trên.

### 3.2 Thứ tự thực thi logic của `SELECT`, `GROUP BY`, `HAVING` và `UNION ALL`

Câu `SELECT` được ta *gõ* theo thứ tự từ trên xuống, nhưng database *hiểu và tính toán* theo một thứ tự logic hoàn toàn khác:

```text
Thứ tự GÕ SQL              Thứ tự XỬ LÝ LOGIC của Database
--------------             ------------------------------------
1. SELECT ...              (1) FROM / JOIN   : dựng tập dòng nguồn
2. FROM / JOIN             (2) WHERE         : lọc từng dòng lẻ
3. WHERE                   (3) GROUP BY      : gom dòng thành nhóm
4. GROUP BY                (4) Aggregate     : tính SUM, COUNT, AVG
5. HAVING                  (5) HAVING        : lọc từng NHÓM
6. ORDER BY                (6) SELECT        : tính cột & đặt alias
7. LIMIT / OFFSET          (7) DISTINCT -> ORDER BY -> LIMIT
```

Chỉ cần nhớ 7 bước này, mọi thắc mắc về `GROUP BY` và `HAVING` tự động thông suốt:
- **Vì sao `WHERE SUM(qty) > 10` bị lỗi?** Tại bước (2) `WHERE`, database chưa hề chạy bước (3) `GROUP BY` nên chưa tồn tại nhóm hay tổng nào. Điều kiện trên kết quả tổng hợp bắt buộc đặt ở bước (5) **`HAVING`**; ngược lại, điều kiện lọc dòng bình thường (`o.status = 'PAID'`) luôn phải đặt ở **`WHERE`** để loại bớt dữ liệu trước khi gom nhóm.
- **Vì sao `WHERE revenue > 100` (dùng bí danh `AS revenue`) bị lỗi nhưng `ORDER BY revenue` lại chạy?** Bí danh (*alias*) chỉ được sinh ra ở bước (6) `SELECT`, tức là *sau* `WHERE` và *trước* `ORDER BY`.
- **Quy tắc cột trong `SELECT` sau `GROUP BY`:** Sau khi gom nhóm theo `city`, mỗi thành phố chỉ còn đúng 1 dòng. Nếu bạn đòi `SELECT city, name, COUNT(*) FROM customers GROUP BY city`, PostgreSQL (và MySQL 5.7.5+ với `ONLY_FULL_GROUP_BY` mặc định) sẽ báo lỗi ngay vì không biết lấy `name` của khách nào. Ngoại lệ duy nhất: nếu `GROUP BY` theo **khoá chính** của bảng thì được quyền chọn các cột khác của chính bảng đó vì chúng phụ thuộc hàm 1-1 vào PK.
- **`COUNT(*)` vs `COUNT(cột)` và `SUM` trên tập rỗng:** `COUNT(*)` đếm mọi dòng (kể cả dòng chứa `NULL`), còn `COUNT(o.id)` bỏ qua các giá trị `NULL`. Vì vậy trong bài toán đếm số đơn của từng khách với `LEFT JOIN`, khách chưa có đơn vẫn hiện ra 1 dòng có `o.id = NULL`: dùng `COUNT(*)` sẽ báo sai là **1 đơn**, còn `COUNT(o.id)` mới trả đúng **0**. Tương tự, `SUM`, `AVG`, `MIN`, `MAX` đều bỏ qua `NULL`, và `SUM` trên tập rỗng trả về **`NULL`** chứ không phải `0` — luôn bọc `COALESCE(SUM(total), 0)` khi trả số về Java để tránh `NullPointerException`.
- **Ghép dọc hai tập kết quả (`UNION` vs `UNION ALL`):** Khác với `JOIN` ghép ngang theo cột, `UNION` nối thêm dòng từ hai câu `SELECT` cùng cấu trúc cột. Mặc định `UNION` phải chạy thêm bước sắp xếp/băm để **loại dòng trùng** (tốn RAM và CPU). Nếu bạn biết chắc hai tập không trùng hoặc muốn giữ nguyên mọi dòng, luôn dùng **`UNION ALL`** để bỏ qua bước deduplicate.

### 3.3 Logic ba giá trị của `NULL`

Trong SQL, `NULL` không phải chuỗi rỗng `""`, cũng không phải số `0` — nó mang nghĩa **"không biết / chưa có giá trị"**. Vì vậy mọi phép so sánh (`=`, `<>`, `>`, `<`) với `NULL` đều không trả về `TRUE` hay `FALSE`, mà trả về giá trị thứ ba là **`UNKNOWN`** (xem sâu hơn ở [NULL trong SQL](database-null-semantics)).

Năm hệ quả thực tế ảnh hưởng trực tiếp tới từng câu SQL bạn viết mỗi ngày:

1. **`WHERE phone = NULL` luôn trả 0 dòng:** `NULL = NULL` ra `UNKNOWN`, mà `WHERE` chỉ giữ dòng cho kết quả `TRUE`. Luôn kiểm tra bằng `IS NULL` hoặc `IS NOT NULL`.
2. **`WHERE phone <> '0900'` âm thầm bỏ qua các dòng `phone IS NULL`:** Vì `NULL <> '0900'` cũng ra `UNKNOWN`. Nếu muốn lấy cả khách chưa có số điện thoại, dùng `WHERE phone IS DISTINCT FROM '0900'` (hoặc thêm `OR phone IS NULL`).
3. **Bẫy chết người `NOT IN` khi subquery có `NULL`:** Câu `WHERE id NOT IN (1, 2, NULL)` được diễn giải thành `id <> 1 AND id <> 2 AND id <> NULL`. Vế cuối luôn `UNKNOWN`, kéo cả biểu thức `AND` không bao giờ thành `TRUE` → câu truy vấn trả về **tập rỗng**! Hãy thay bằng **`NOT EXISTS`** (vốn chỉ kiểm tra sự tồn tại của dòng khớp nên miễn nhiễm với `NULL`).
4. **`CHECK` lại đối xử ngược với `WHERE`:** Ràng buộc `CHECK` chỉ chặn khi điều kiện là **`FALSE`** (tức là *chấp nhận* `UNKNOWN`). Khai báo `quantity INT CHECK (quantity > 0)` mà quên `NOT NULL` vẫn cho phép chèn `quantity = NULL`!
5. **`UNIQUE` coi các `NULL` là khác nhau:** Mặc định trong PostgreSQL và MySQL, cột `phone UNIQUE` cho phép chèn bao nhiêu dòng `phone IS NULL` tuỳ thích. Từ **PostgreSQL 15+**, nếu nghiệp vụ chỉ cho phép tối đa một dòng `NULL`, hãy khai báo `UNIQUE NULLS NOT DISTINCT (phone)`.

## 4. Chuẩn hoá dữ liệu (1NF, 2NF, 3NF) bằng bảng dữ liệu thật

Mục này không đọc thuộc lòng định nghĩa sách giáo khoa mà trực tiếp mổ xẻ bảng `orders_raw` xấu xí ở Mục 1.1, tách dần từng bước lên 1NF → 2NF → 3NF để thấy rõ mỗi dạng chuẩn triệt tiêu loại lỗi nào.

**Chuẩn hoá** (*Normalization*) là cách tách bảng sao cho **mỗi sự thật chỉ được lưu tại đúng một nơi**, nhằm xoá bỏ 3 loại dị thường:
- **Update anomaly:** Đổi email khách ở một chỗ nhưng quên 40 dòng đơn hàng cũ.
- **Insert anomaly:** Không thể lưu thông tin sản phẩm mới nếu chưa có ai đặt mua nó (vì sản phẩm bị nhồi chung vào bảng đơn hàng).
- **Delete anomaly:** Xoá đơn hàng duy nhất của khách thì mất luôn hồ sơ email của vị khách đó.

Hãy quan sát quá trình tách bảng thực tế:

```text
TRƯỚC CHUẨN HOÁ (orders_raw — vi phạm nặng 1NF, 2NF, 3NF):
+------+---------+--------+------------------+
| o_id | cust_id | email  | items            |
+------+---------+--------+------------------+
|   10 |       1 | an@x   | 101:Áo:2, 102:Quần:1 |
+------+---------+--------+------------------+

==> BƯỚC 1: Lên 1NF (mỗi ô 1 giá trị nguyên tử, bỏ chuỗi danh sách)
Tách mỗi món hàng thành 1 dòng riêng, PK ghép = (o_id, prod_id):
+------+---------+--------+---------+--------+-----+
| o_id | prod_id | p_name | cust_id | email  | qty |
+------+---------+--------+---------+--------+-----+
|   10 |     101 | Áo     |       1 | an@x   |   2 |
|   10 |     102 | Quần   |       1 | an@x   |   1 |
+------+---------+--------+---------+--------+-----+
  ^ Lỗi mới lộ ra: p_name chỉ phụ thuộc prod_id (1 phần khoá ghép)!

==> BƯỚC 2: Lên 2NF (mọi cột phụ thuộc TOÀN BỘ khoá chính ghép)
Tách p_name sang bảng products(id, name); giữ bảng order_lines:
  products   : (101, 'Áo'), (102, 'Quần')
  order_lines: (o_id=10, prod_id=101, qty=2)
  orders     : (o_id=10, cust_id=1, email='an@x')
  ^ Lỗi: email phụ thuộc cust_id (cột không khoá), không phải o_id!

==> BƯỚC 3: Lên 3NF (loại phụ thuộc bắc cầu giữa các cột không khoá)
Tách email sang bảng customers(id, email):
  customers  : (1, 'an@x')
  orders     : (o_id=10, cust_id=1)  --> nối bằng FK!
```

Cách nhớ ngắn gọn cho 3NF của các kỹ sư lâu năm: mọi cột không phải khoá đều phải mô tả *"khoá, toàn bộ khoá, và không gì khác ngoài khoá"*. Với phần lớn hệ thống giao dịch OLTP, dừng ở **3NF** là điểm cân bằng tốt nhất.

Một điểm cực hay bị hiểu nhầm khi đi phỏng vấn: **lưu cột `price_vnd` trong `order_lines` dù `products` đã có `price_vnd` có vi phạm chuẩn hoá không?** Câu trả lời là **KHÔNG**. `products.price_vnd` là *giá đang bán hiện tại*, còn `order_lines.price_vnd` là *giá tại thời điểm giao dịch*. Đó là hai sự thật độc lập nhau — khi shop tăng giá áo vào tháng sau, tổng tiền các đơn đã mua tháng trước tuyệt đối không được nhảy theo.

## 5. Triển khai thực tế và kiểm thử trong Spring Boot

Mục này đưa toàn bộ lý thuyết ở Mục 1–4 thành migration PostgreSQL 16+, các câu truy vấn chuẩn thực chiến, code Spring Boot 3.x xử lý lỗi ràng buộc và bài integration test bằng Testcontainers.

### 5.1 Schema 3NF hoàn chỉnh kèm ràng buộc chặt

Đoạn DDL dưới đây khắc phục toàn bộ lỗi ở Mục 1.1 của ShopNow. Chú ý từng lựa chọn kỹ thuật ở phần comment:

```sql
-- V1__init_shopnow_core.sql (PostgreSQL 16+)
CREATE TABLE customers (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email      TEXT NOT NULL CONSTRAINT uq_customers_email UNIQUE,
    full_name  TEXT NOT NULL
);

CREATE TABLE products (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sku        TEXT NOT NULL CONSTRAINT uq_products_sku UNIQUE,
    name       TEXT NOT NULL,
    price_vnd  BIGINT NOT NULL CHECK (price_vnd >= 0)
);

CREATE TABLE orders (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id BIGINT NOT NULL REFERENCES customers(id),
    status      TEXT NOT NULL DEFAULT 'NEW'
                CHECK (status IN ('NEW', 'PAID', 'SHIPPED', 'CANCELLED')),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE order_lines (
    order_id    BIGINT NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    product_id  BIGINT NOT NULL REFERENCES products(id),
    quantity    INT    NOT NULL CHECK (quantity > 0),
    price_vnd   BIGINT NOT NULL CHECK (price_vnd >= 0), -- giá lúc mua
    PRIMARY KEY (order_id, product_id)
);

-- PostgreSQL không tự tạo index cho cột FK ở bảng con
CREATE INDEX idx_orders_customer_id     ON orders (customer_id);
CREATE INDEX idx_order_lines_product_id ON order_lines (product_id);
```

Ba chi tiết thực chiến cần để ý trong schema trên:
- **`GENERATED ALWAYS AS IDENTITY`** là chuẩn SQL thay thế `bigserial` cũ (từ PostgreSQL 10+), chặn code ứng dụng tự chèn `id` bừa bãi làm lệch sequence.
- **Đặt tên constraint tường minh (`uq_customers_email`)** để khi bắt lỗi ở Java có thể biết chính xác cột nào vi phạm (rất cần khi bảng có nhiều ràng buộc `UNIQUE`).
- **Tạo sẵn index cho cột FK** (`idx_orders_customer_id`, `idx_order_lines_product_id`). Riêng `order_lines.order_id` đã đứng đầu trong PK ghép `(order_id, product_id)` nên PostgreSQL tận dụng được luôn index PK đó.

### 5.2 Ba mẫu truy vấn kinh điển (Anti-JOIN, Fanout-safe, GROUP BY/HAVING)

Ba câu SQL dưới đây giải quyết gọn các yêu cầu báo cáo dễ dính bug nhất của ShopNow:

```sql
-- 1) Mọi khách kèm số đơn PAID trong tháng (kể cả khách có 0 đơn)
-- Điều kiện bảng phải đặt trong ON; dùng COUNT(o.id), KHÔNG dùng COUNT(*)
SELECT c.id, c.email, COUNT(o.id) AS paid_orders
FROM customers c
LEFT JOIN orders o
       ON o.customer_id = c.id
      AND o.status = 'PAID'
      AND o.created_at >= date_trunc('month', now())
GROUP BY c.id, c.email;

-- 2) Tìm khách chưa từng đặt đơn (dùng NOT EXISTS an toàn tuyệt đối với NULL)
SELECT c.id, c.email
FROM customers c
WHERE NOT EXISTS (SELECT 1 FROM orders o WHERE o.customer_id = c.id);

-- 3) Tổng tiền hàng và tổng đã trả (gộp từng phía trước để chống JOIN nhân dòng)
SELECT o.id,
       COALESCE(l.goods_vnd, 0) AS goods_vnd,
       COALESCE(p.paid_vnd, 0)  AS paid_vnd
FROM orders o
LEFT JOIN (
    SELECT order_id, SUM(quantity * price_vnd) AS goods_vnd
    FROM order_lines GROUP BY order_id
) l ON l.order_id = o.id
LEFT JOIN (
    SELECT order_id, SUM(amount_vnd) AS paid_vnd
    FROM payments GROUP BY order_id
) p ON p.order_id = o.id;
```

Với câu hỏi "top 10 sản phẩm có doanh thu tuần trên 10 triệu", lọc dòng trước bằng `WHERE` rồi mới lọc nhóm bằng `HAVING`:

```sql
SELECT p.sku, p.name,
       SUM(l.quantity)               AS units,
       SUM(l.quantity * l.price_vnd) AS revenue_vnd
FROM order_lines l
JOIN orders   o ON o.id = l.order_id
JOIN products p ON p.id = l.product_id
WHERE o.status = 'PAID'
  AND o.created_at >= date_trunc('week', now())
GROUP BY p.sku, p.name
HAVING SUM(l.quantity * l.price_vnd) > 10000000
ORDER BY revenue_vnd DESC
LIMIT 10;
```

### 5.3 Bắt lỗi ràng buộc trong Spring Boot 3 và kiểm chứng bằng Testcontainers

Trong Spring Boot, `DataIntegrityViolationException` (và lớp con `DuplicateKeyException`) là nơi chuyển mã SQLSTATE của database thành HTTP 409 hoặc 400 sạch sẽ cho client. Lưu ý bẫy JPA rất hay dính: nếu chỉ gọi `save()`, Hibernate có thể trì hoãn câu `INSERT` tới tận lúc commit *sau khi đã thoát khỏi hàm `register()`*, khiến khối `try/catch` không bắt được gì! Gọi **`saveAndFlush()`** sẽ đẩy lệnh xuống database ngay trong khối `try`:

```java
@Service
public class CustomerService {

    private final CustomerRepository customerRepo;

    public CustomerService(CustomerRepository customerRepo) {
        this.customerRepo = customerRepo;
    }

    @Transactional
    public Customer register(String email, String fullName) {
        try {
            // saveAndFlush ép JPA gửi INSERT ngay để bắt lỗi trong khối try
            return customerRepo.saveAndFlush(new Customer(email, fullName));
        } catch (DataIntegrityViolationException ex) {
            if (isConstraintViolation(ex, "uq_customers_email")) {
                throw new EmailAlreadyUsedException(email, ex); // -> HTTP 409
            }
            throw ex;
        }
    }

    private boolean isConstraintViolation(Throwable ex, String constraintName) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof org.postgresql.util.PSQLException psql
                    && psql.getServerErrorMessage() != null
                    && constraintName.equals(psql.getServerErrorMessage().getConstraint())) {
                return true;
            }
        }
        return false;
    }
}
```

Sau khi dính lỗi ràng buộc, transaction PostgreSQL hiện tại đã chuyển sang trạng thái hỏng (`25P02`) — tuyệt đối không cố chạy thêm câu SQL nào khác trong cùng transaction đó; hãy để nó rollback sạch sẽ rồi xử lý ngoại lệ ở tầng controller.

Đừng chỉ tin vào mắt đọc migration — hãy khoá các ràng buộc quan trọng bằng một bài integration test chạy trên PostgreSQL thật với Testcontainers để không ai vô tình xoá mất constraint ở các PR sau:

```java
@SpringBootTest
@Testcontainers
class SchemaConstraintsIT {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired JdbcClient jdbc;

    @Test
    void databaseRejectsNegativeQuantityAndOrphanProduct() {
        assertThatThrownBy(() -> jdbc.sql(
                "INSERT INTO order_lines(order_id, product_id, quantity, price_vnd) " +
                "VALUES (10, 101, -3, 150000)").update())
            .hasRootCauseMessage("ERROR: new row for relation \"order_lines\" " +
                "violates check constraint \"order_lines_quantity_check\"");

        assertThatThrownBy(() -> jdbc.sql(
                "INSERT INTO order_lines(order_id, product_id, quantity, price_vnd) " +
                "VALUES (10, 999999, 2, 150000)").update())
            .isInstanceOf(DataIntegrityViolationException.class);
    }
}
```

Nếu cần bổ sung ràng buộc vào một bảng cũ đang chạy production và chứa hàng chục triệu dòng, tránh gõ `ALTER TABLE ... ADD CONSTRAINT ...` trực tiếp vì nó sẽ khoá ghi cả bảng suốt lúc quét dữ liệu cũ. Quy trình an toàn trên PostgreSQL là kiểm tra & dọn dòng bẩn trước, rồi chạy 2 bước `NOT VALID` → `VALIDATE CONSTRAINT`:

```sql
-- Bước 1: Thêm constraint NOT VALID (chặn ngay dữ liệu mới, chạy trong vài ms)
ALTER TABLE order_lines
    ADD CONSTRAINT chk_order_lines_quantity CHECK (quantity > 0) NOT VALID;

-- Bước 2: Quét xác nhận dữ liệu cũ với khoá nhẹ hơn, không chặn đọc/ghi thường
ALTER TABLE order_lines VALIDATE CONSTRAINT chk_order_lines_quantity;
```

## 6. Bẫy thường gặp và sự cố

Các lỗi dưới đây hiếm khi làm sập ứng dụng ngay lúc chạy thử, mà âm thầm tạo ra báo cáo lệch tiền hoặc dữ liệu mồ côi trên production.

### 6.1 Chỉ kiểm tra điều kiện trong Java, bỏ trống ràng buộc ở Database

- **Triệu chứng:** Xuất hiện 2 tài khoản cùng email, hoặc có dòng `order_lines` trỏ tới sản phẩm không tồn tại dù service Java đã kiểm tra rất kỹ trước khi lưu.
- **Nguyên nhân:** Hai request đồng thời cùng vượt qua bước `SELECT exists` trước khi một trong hai kịp `INSERT`; hoặc một batch job/script sửa dữ liệu chạy thẳng xuống database không qua tầng Service.
- **Cách phát hiện:** Chạy câu đối soát định kỳ (`SELECT email, COUNT(*) FROM customers GROUP BY email HAVING COUNT(*) > 1`) hoặc quét dòng mồ côi bằng `NOT EXISTS`.
- **Cách sửa:** Khai báo đủ `UNIQUE`, `FOREIGN KEY`, `CHECK`, `NOT NULL` ở database; giữ kiểm tra trong Java chỉ để trả thông báo thân thiện sớm, đồng thời bắt `DataIntegrityViolationException`.

### 6.2 `LEFT JOIN` âm thầm biến thành `INNER JOIN` và đếm nhầm bằng `COUNT(*)`

- **Triệu chứng:** Báo cáo "mọi khách hàng và số đơn đã thanh toán" bị thiếu sạch những khách chưa mua đơn nào; hoặc sau khi sửa lại thì mọi khách chưa mua đều hiện số đơn là `1`.
- **Nguyên nhân:** Đặt `WHERE o.status = 'PAID'` sau `LEFT JOIN` làm rớt hết các dòng bên phải là `NULL`; sau khi chuyển điều kiện lên `ON` lại dùng `COUNT(*)` (đếm dòng `NULL` thành `1`) thay vì `COUNT(o.id)`.
- **Cách phát hiện:** Kiểm tra tổng số dòng trả về so với tổng số khách hàng trong `customers`, và luôn có test case với một khách có **0 đơn hàng**.
- **Cách sửa:** Đưa điều kiện lọc bảng phải vào mệnh đề `ON`, và đếm cột khoá chính không `NULL` của bảng phải bằng `COUNT(o.id)`.

### 6.3 Bẫy `NULL` với `=`, `<>` và `NOT IN`

- **Triệu chứng:** Câu truy vấn `SELECT * FROM customers WHERE id NOT IN (SELECT customer_id FROM orders)` trả về **0 dòng** dù biết chắc có hàng nghìn khách chưa từng đặt đơn.
- **Nguyên nhân:** Bảng `orders` chứa dù chỉ **một** dòng có `customer_id IS NULL`. Biểu thức `id NOT IN (..., NULL)` tương đương `... AND id <> NULL`, luôn đánh giá thành `UNKNOWN` nên không dòng nào lọt qua `WHERE`.
- **Cách phát hiện:** Kiểm tra định nghĩa cột xem có cho phép `NULL` không (`SELECT count(*) FROM orders WHERE customer_id IS NULL`).
- **Cách sửa:** Viết lại bằng `WHERE NOT EXISTS (SELECT 1 FROM orders o WHERE o.customer_id = c.id)` hoặc khai báo `NOT NULL` cho cột `customer_id` ngay từ đầu.

### 6.4 JOIN đồng thời nhiều bảng 1-N làm `SUM()` nhân bội

- **Triệu chứng:** Doanh thu hoặc tổng tiền thanh toán của đơn hàng cao gấp đôi, gấp ba thực tế khi gộp chung truy vấn `order_lines` và `payments`.
- **Nguyên nhân:** Nối 1 đơn với 3 dòng hàng và 2 lần thanh toán tạo ra tích **3 × 2 = 6 dòng**; mỗi bản ghi thanh toán bị nhân bản 3 lần trước khi vào hàm `SUM`.
- **Cách phát hiện:** Bỏ `GROUP BY` và xem số dòng thô trả về cho một đơn hàng có nhiều dòng sản phẩm và nhiều lần thanh toán.
- **Cách sửa:** Gom nhóm tính tổng riêng cho từng bảng con trong subquery hoặc CTE trước khi `JOIN` lại với `orders`.

:::pitfall Nhồi danh sách ID vào một cột chuỗi để "đỡ tạo bảng nối"
Lưu `"SKU-1:2,SKU-7:1"` hay `"101,102,105"` vào một cột `TEXT` giúp tiết kiệm 5 phút viết migration ban đầu nhưng trả giá suốt nhiều năm: bạn không thể đặt `FOREIGN KEY`, không đánh B-Tree index chuẩn được, và mọi truy vấn tìm kiếm bằng `LIKE '%101%'` vừa quét toàn bảng vừa khớp nhầm cả `"1010"`. Quan hệ nhiều-nhiều trong database quan hệ luôn cần một bảng nối.
:::

## 7. Trade-off, so sánh và khi nào không dùng

Mọi quyết định thiết kế bảng và ràng buộc đều có sự đánh đổi rõ ràng giữa **độ an toàn dữ liệu**, **tốc độ ghi** và **tốc độ đọc**.

**Đặt quy tắc ở Database vs ở tầng Code ứng dụng:**

| Tiêu chí | Ràng buộc tầng Database | Kiểm tra tầng Code (Java) |
|---|---|---|
| Chống vượt rào (bug, script tay, nhiều service) | Tuyệt đối — mọi lệnh ghi đều đi qua | Không — chỉ cần 1 đường ghi quên gọi là hỏng |
| An toàn dưới request đồng thời (race condition) | Đảm bảo ở tầng lock/index | Có khe hở giữa `SELECT` và `INSERT` |
| Trả thông báo lỗi chi tiết, đa ngôn ngữ | Thô, chỉ có mã SQLSTATE và tên constraint | Rất linh hoạt, thân thiện với người dùng |
| **Vai trò thực chiến** | **Lớp bảo vệ cuối cùng bắt buộc** | **Lớp kiểm tra đầu tiên để làm UX tốt** |

**Chuẩn hoá 3NF vs Phi chuẩn hoá có chủ đích:**

| Tiêu chí | Chuẩn hoá tới 3NF | Phi chuẩn hoá có chủ đích |
|---|---|---|
| Tốc độ & độ đơn giản khi ghi | Cao — sửa 1 sự thật ở đúng 1 dòng | Thấp hơn — phải cập nhật đồng bộ nhiều nơi |
| Tốc độ đọc | Cần `JOIN` nhiều bảng (thường rất nhanh nếu đủ index) | Đọc 1 bảng không cần `JOIN` |
| Rủi ro lệch dữ liệu | Gần như bằng 0 | Cao nếu thiếu transaction đồng bộ và job đối soát |
| Khi nào dùng | Mặc định cho toàn bộ dữ liệu giao dịch (OLTP) | Đã đo `EXPLAIN` thấy `JOIN`/tính tổng là nút thắt thật sự (ví dụ `orders.total_vnd`) |

**Khi nào KHÔNG nên ép bài toán vào mô hình quan hệ chuẩn hoá chặt:**
- **Cache tạm, phiên đăng nhập, bộ đếm rate-limit:** Thay đổi hàng chục nghìn lần/giây theo đúng 1 khoá và chấp nhận mất dữ liệu tạm thời — Key-Value như Redis phù hợp hơn nhiều (xem [SQL hay NoSQL](database-sql-vs-nosql)).
- **Log sự kiện hoặc chuỗi thời gian khối lượng hàng tỉ dòng chỉ ghi thêm:** Ít quan hệ liên bảng, thiên về lưu trữ nén và quét theo thời gian — hệ thống time-series hoặc kho phân tích cột tiết kiệm chi phí hơn hẳn.

Cây quyết định nhanh khi thiết kế cột và truy vấn mới:

```text
Bạn đang thiết kế dữ liệu hoặc viết truy vấn?
  |-- Có quy tắc "không bao giờ được sai"?
  |     +-- Đặt NOT NULL / CHECK / UNIQUE / FK ngay trong migration
  |-- Cột có lặp lại từ bảng khác?
  |     |-- Là lịch sử giao dịch (giá lúc mua)? -> Lưu riêng (ĐÚNG)
  |     +-- Là sự thật hiện tại (email, tên SP)?    -> Tách 3NF + FK
  +-- Cần lấy bản ghi kể cả khi phía phải rỗng?
        |-- Có  -> LEFT JOIN (lọc bảng phải trong ON) + COUNT(phải.id)
        +-- Không -> INNER JOIN; tìm "chưa có" ưu tiên NOT EXISTS
```

## 8. Checklist khi Review PR có Schema và SQL

Sáu điểm kiểm tra nhanh giúp team chặn gần hết bug SQL và dữ liệu bẩn ngay từ lúc review PR:

- **Mọi cột bắt buộc đã có `NOT NULL`, miền giá trị có `CHECK`, mã nghiệp vụ có `UNIQUE` chưa?** Không chấp nhận lý do *"tôi đã validate bằng `@Valid` ở Controller rồi"*.
- **Cột khoá ngoại mới trên PostgreSQL đã tạo kèm `CREATE INDEX` chưa?** Thiếu index FK khiến lệnh `DELETE` ở bảng cha quét toàn bộ bảng con.
- **Có câu `LEFT JOIN` nào đặt điều kiện của bảng phải trong `WHERE`, hoặc dùng `COUNT(*)` để đếm bảng phải không?** Nhắc chuyển điều kiện vào `ON` và đổi sang `COUNT(right.id)`.
- **Có câu truy vấn nào `JOIN` đồng thời hai bảng quan hệ 1-N rồi gọi `SUM`/`COUNT` không?** Nếu có, yêu cầu gom nhóm từng nhánh trong subquery/CTE trước.
- **Có dùng `NOT IN (SELECT ...)` trên cột cho phép `NULL` không?** Yêu cầu đổi sang `NOT EXISTS` để tránh trả tập rỗng ngoài ý muốn.
- **Thêm ràng buộc vào bảng cũ có dùng `NOT VALID` + `VALIDATE CONSTRAINT` chưa?** Chặn mọi lệnh `ALTER TABLE ADD CONSTRAINT` quét bảng trực tiếp giữ khoá ghi trên bảng lớn.

## 9. Góc phỏng vấn

:::interview "Vì sao nên đặt ràng buộc (`PRIMARY KEY`, `FOREIGN KEY`, `UNIQUE`, `CHECK`, `NOT NULL`) ở database thay vì chỉ kiểm tra trong code?"
Database là nút cổ chai duy nhất mà **mọi đường ghi** đều phải đi qua — bao gồm code có bug, nhiều phiên bản ứng dụng chạy song song khi rollout, batch job và script sửa dữ liệu tay.

Quan trọng hơn, kiểm tra ở ứng dụng có **khoảng hở đồng thời (race condition)**: hai request cùng chạy `SELECT` kiểm tra email chưa tồn tại rồi cùng `INSERT` sẽ tạo ra dữ liệu trùng. Ràng buộc `UNIQUE` và `FOREIGN KEY` ở database dùng cơ chế khoá và index ở tầng lưu trữ để chặn tuyệt đối ngay cả với các transaction chưa commit. Do đó, code ứng dụng làm lớp kiểm tra đầu tiên để báo lỗi thân thiện, còn database là lớp bảo vệ cuối cùng không thể bị vượt qua.

**Follow-up hay gặp:**
- *"Hai request cùng đăng ký một email: bên dưới PostgreSQL xử lý `UNIQUE` thế nào và code Spring Boot nên viết ra sao?"* → Transaction thứ nhất chèn khoá vào Unique Index nhưng chưa commit; transaction thứ hai chạm phải khoá chưa commit đó sẽ phải **chờ**. Nếu A commit, B nhận ngay lỗi SQLSTATE `23505` (`unique_violation`); nếu A rollback, B chèn thành công. Ở Spring Boot/JPA, gọi `saveAndFlush()` trong `try/catch` để bắt `DataIntegrityViolationException` (đọc tên constraint từ `PSQLException`) rồi ánh xạ sang HTTP 409, tránh để lỗi nổ muộn lúc commit ngoài khối `try`.
- *"Có nên tạo index cho cột khoá ngoại không?"* → **Có**, đặc biệt trên PostgreSQL vì PostgreSQL không tự tạo index cho FK như MySQL InnoDB. Index này phục vụ cả câu `JOIN` lẫn trigger kiểm tra khi xoá dòng cha; thiếu nó, xoá một dòng ở bảng cha sẽ quét tuần tự toàn bộ bảng con.

**Bị trừ điểm:** Cho rằng kiểm tra bằng `existsByEmail()` trong Java là đủ, hoặc đề xuất bỏ hết `FOREIGN KEY` vì "làm chậm ghi" mà không có cơ chế thay thế giữ toàn vẹn.
:::

:::interview "`INNER JOIN` khác `LEFT JOIN` thế nào? `WHERE` khác `HAVING` ra sao?"
- **`INNER JOIN` vs `LEFT JOIN`:** `INNER JOIN` chỉ giữ lại các cặp dòng khớp điều kiện `ON` ở cả hai bảng. `LEFT JOIN` giữ **toàn bộ** dòng của bảng bên trái; những dòng không tìm thấy bản ghi khớp bên phải sẽ được điền `NULL` ở các cột bảng phải (thường dùng khi cần lấy cả khách hàng chưa có đơn hàng nào).
- **`WHERE` vs `HAVING`:** Thứ tự xử lý logic của `SELECT` là `FROM/JOIN → WHERE → GROUP BY → Aggregate → HAVING → SELECT → ORDER BY → LIMIT`. Vì vậy `WHERE` lọc **từng dòng lẻ** trước khi gom nhóm (không dùng được hàm tổng hợp hay alias của `SELECT`), còn `HAVING` lọc **trên từng nhóm** sau khi đã tính `SUM`/`COUNT`. Mọi điều kiện không dính tới hàm tổng hợp nên để ở `WHERE` để giảm lượng dữ liệu phải gom nhóm.

**Follow-up hay gặp:**
- *"Vì sao đếm số đơn từng khách bằng `customers LEFT JOIN orders` mà `COUNT(*)` và `COUNT(o.id)` lại ra kết quả khác nhau?"* → Khách chưa có đơn vẫn tồn tại 1 dòng trong kết quả `LEFT JOIN` với `o.id = NULL`. `COUNT(*)` đếm mọi dòng nên báo sai là `1`, còn `COUNT(o.id)` bỏ qua giá trị `NULL` nên trả đúng `0`.
- *"Đặt điều kiện `o.status = 'PAID'` ở `WHERE` hay `ON` khi dùng `LEFT JOIN`?"* → Bắt buộc đặt trong **`ON`**. Đặt ở `WHERE` sẽ lọc bỏ các dòng có `o.status IS NULL`, âm thầm biến `LEFT JOIN` thành `INNER JOIN`.

**Bị trừ điểm:** Nhầm `WHERE` lọc nhóm còn `HAVING` lọc dòng, hoặc không chỉ ra được bẫy đặt điều kiện bảng phải ở `WHERE` sau `LEFT JOIN`.
:::

:::interview "Chuẩn hoá (1NF, 2NF, 3NF) là gì? Khi nào nên phi chuẩn hoá?"
Chuẩn hoá là cách tổ chức bảng để mỗi sự thật chỉ lưu ở đúng một nơi, tránh ba dị thường khi cập nhật, thêm mới và xoá dữ liệu:
- **1NF:** Mỗi ô chứa đúng một giá trị nguyên tử, không lưu danh sách cách nhau dấu phẩy như `"SKU-1:2,SKU-7:1"`.
- **2NF:** Đạt 1NF và mọi cột không khoá phải phụ thuộc vào **toàn bộ** khoá chính ghép (ví dụ trong `order_lines(order_id, product_id)`, tên sản phẩm hiện tại chỉ phụ thuộc `product_id` nên phải tách về bảng `products`).
- **3NF:** Đạt 2NF và không có cột không khoá nào phụ thuộc bắc cầu vào cột không khoá khác (ví dụ `customer_email` trong `orders` phụ thuộc `customer_id`, phải tách sang `customers`).

Chỉ **phi chuẩn hoá có chủ đích** (như lưu sẵn `orders.total_vnd`) khi đã đo được truy vấn đọc là nút thắt thật sự và đi kèm cơ chế giữ đồng bộ rõ ràng.

**Follow-up hay gặp:**
- *"Lưu `price_vnd` trong bảng `order_lines` khi bảng `products` đã có `price_vnd` có vi phạm chuẩn hoá không?"* → Không. `products.price_vnd` là giá đang bán hiện tại, còn `order_lines.price_vnd` là giá lịch sử tại thời điểm mua — hai sự thật hoàn toàn khác nhau, tuyệt đối không được cập nhật đơn cũ khi đổi giá sản phẩm.
- *"Nếu phi chuẩn hoá cột `orders.total_vnd`, bạn giữ nhất quán bằng cách nào?"* → Cập nhật `total_vnd` trong **cùng một database transaction** với mọi thao tác thêm/sửa/xoá `order_lines` (hoặc dùng trigger), kết hợp job đối soát hằng đêm để cảnh báo nếu có bất kỳ sai lệch nào.

**Bị trừ điểm:** Đánh đồng mọi cột lưu trùng (kể cả giá lúc mua hay địa chỉ giao hàng) là vi phạm chuẩn hoá, hoặc đòi phi chuẩn hoá "cho nhanh" mà không nêu cơ chế giữ đồng bộ.
:::

## Key takeaways

- Mô hình quan hệ tách thực thể thành bảng nối bằng PK/FK; ràng buộc (`UNIQUE`, `FK`, `CHECK`, `NOT NULL`) ở DB là lớp bảo vệ cuối không thể vượt qua.
- PostgreSQL không tự tạo index cho cột khoá ngoại như MySQL InnoDB; luôn chủ động đánh index cho cột FK để tránh quét toàn bảng khi xoá cha.
- `LEFT JOIN` giữ mọi dòng bảng trái: điều kiện lọc bảng phải luôn đặt trong `ON`, đếm bằng `COUNT(phải.id)` và tránh JOIN 2 nhánh 1-N gây nhân dòng.
- Thứ tự logic `FROM/JOIN → WHERE → GROUP BY → HAVING → SELECT → ORDER BY` giải thích vì sao `WHERE` lọc dòng, `HAVING` lọc nhóm và `WHERE` không thấy alias.
- `NULL` dùng logic ba giá trị (`UNKNOWN`): kiểm tra bằng `IS NULL`, ưu tiên `NOT EXISTS` thay `NOT IN`, và nhớ `CHECK` cho phép `NULL` nếu thiếu `NOT NULL`.
- Chuẩn hoá tới 3NF làm mặc định; lưu giá lúc mua là dữ liệu lịch sử (không phải trùng lặp), còn phi chuẩn hoá dẫn xuất phải đi kèm cơ chế đồng bộ.
