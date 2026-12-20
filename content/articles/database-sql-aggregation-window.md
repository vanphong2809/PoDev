---
id: art-database-sql-aggregation-window
slug: database-sql-aggregation-window
title: "GROUP BY, HAVING, window function và CTE: viết truy vấn báo cáo đúng"
summary: "Làm chủ thứ tự thực thi SQL, phân biệt trực quan GROUP BY (gộp giảm dòng) với Window Function (giữ nguyên dòng, ROW_NUMBER/RANK/DENSE_RANK, frame ROWS vs RANGE), CTE thường/MATERIALIZED/RECURSIVE và lỗi fan-out JOIN."
topic: database
subtopic: "SQL"
level: basic
readTimeMin: 35
tags: [database, sql, group-by, window-function, cte, postgresql, mysql]
updatedAt: 2026-12-19
relatedQuestions: [q-database-39, q-database-40]
relatedArticles: [database-relational-basics, database-null-semantics, database-query-execution-basics]
---

Hầu hết các báo cáo trên hệ thống backend đều xoay quanh ba công cụ SQL: `GROUP BY` để gộp dòng, **Window Function** để tính toán theo nhóm mà không làm mất chi tiết dòng, và **CTE** để chia nhỏ truy vấn phức tạp. Biết gõ cú pháp thì rất dễ, nhưng viết đúng giữa production mới là thử thách: nối thêm một bảng `order_items` là tổng doanh thu bị nhân đôi, câu lấy "đơn lớn nhất mỗi khách" bằng `GROUP BY` trả sai mã đơn, hay bảng xếp hạng tự nhảy thứ tự sau mỗi lần reload. Mọi lỗi đó sẽ trở nên hiển nhiên ngay khi bạn nắm chắc **thứ tự thực thi logic của câu SQL** và **dữ liệu biến đổi qua từng phép gộp, cửa sổ ra sao**.

*(Đã quen GROUP BY và HAVING? Bạn có thể lướt nhanh Mục 1–2 rồi nhảy thẳng sang Mục 3–5 để xem Window Frame, CTE `MATERIALIZED`/`RECURSIVE` và triển khai báo cáo an toàn trên Spring Boot.)*

## 1. Tổng quan: bài toán báo cáo và thứ tự thực thi logic của SQL

Mục này điểm qua những lỗi báo cáo hay gặp nhất trên hệ thống thực tế, đồng thời dựng khung **thứ tự thực thi logic của SQL** — tấm bản đồ giải thích vì sao một số cú pháp bạn viết trông hợp lý nhưng database lại báo lỗi.

### 1.1 Những lỗi báo cáo kinh điển trên ShopNow

Đội backend và dữ liệu của **ShopNow** gặp đúng sáu vấn đề lặp đi lặp lại mỗi khi làm màn hình thống kê:

- **Tổng doanh thu bị nhân đôi sau JOIN:** Nối `orders` với `order_items` để vừa tính tổng tiền vừa đếm số lượng sản phẩm, kết quả tiền của mọi đơn có nhiều mặt hàng bị cộng lặp nhiều lần.
- **"Đơn lớn nhất mỗi khách" trả sai `id`:** Truy vấn `SELECT customer, id, max(total) ... GROUP BY customer` chạy lọt trên một máy MySQL cũ (tắt `ONLY_FULL_GROUP_BY`) nhưng trả về `id` của một đơn ngẫu nhiên chứ không phải đơn có `total` lớn nhất.
- **Bảng xếp hạng sản phẩm đổi chỗ giữa hai lần chạy:** Hai sản phẩm bằng doanh thu, lúc sản phẩm A đứng hạng 1, lúc lại thành B.
- **Một báo cáo trạng thái phải gọi 3 câu SQL:** Cần đếm tổng đơn, đơn đã thanh toán (`PAID`) và đơn huỷ (`CANCELLED`) theo khách nhưng lại chạy 3 truy vấn riêng rồi ghép ở Java.
- **Cộng dồn luỹ kế bằng vòng lặp Java:** Kéo cả trăm nghìn dòng đơn hàng về JVM chỉ để tính tổng doanh thu luỹ kế theo ngày.
- **Duyệt cây danh mục kiểu N+1 query:** Mỗi tầng danh mục cha–con gọi xuống database một lượt truy vấn mới.

### 1.2 Thứ tự thực thi logic của một câu `SELECT`

Dù khi gõ bạn viết `SELECT` ở dòng đầu tiên, động cơ SQL **không** xử lý từ trên xuống dưới theo thứ tự văn bản. Về mặt logic (để hiểu cột nào đã tồn tại ở bước nào), database đi qua đúng 8 trạm sau (xem thêm tầng thực thi vật lý tại [Một câu SQL được thực thi thế nào](database-query-execution-basics)):

```text
Thứ tự thực thi logic của câu truy vấn SELECT:

  1. FROM / JOIN    --> Nối các bảng, dựng tập dữ liệu đầu vào
  2. WHERE          --> Lọc TỪNG DÒNG thô trước khi gộp
  3. GROUP BY       --> Gộp dòng cùng khoá thành từng nhóm
  4. HAVING         --> Lọc NHÓM sau khi đã gộp (dùng được SUM/COUNT)
  5. SELECT/Window  --> Tính biểu thức, alias và Window Function
  6. DISTINCT       --> Khử dòng trùng lặp trên kết quả đã chiếu
  7. ORDER BY       --> Sắp xếp kết quả cuối cùng
  8. LIMIT / OFFSET --> Cắt số dòng trả về
```

Chỉ cần nhớ đúng thứ tự 8 bước này, bạn giải thích được ngay bốn quy tắc tưởng như "trái khoáy" của SQL mà không cần học thuộc lòng:
1. **Không thể viết `WHERE SUM(total) > 10000`:** Lúc `WHERE` chạy (bước 2), bảng chưa hề được `GROUP BY` (bước 3).
2. **Không thể lọc Window Function ngay trong `WHERE` cùng cấp** (như `WHERE row_number() OVER (...) = 1`): Window Function chỉ được tính ở bước 5 (sau `WHERE`, `GROUP BY` và `HAVING`). Muốn lọc kết quả của nó, bạn phải bọc vào subquery hoặc CTE rồi lọc ở câu `SELECT` bên ngoài.
3. **Alias khai báo ở `SELECT` không dùng được ở `WHERE` và (theo chuẩn SQL) cả ở `HAVING`:** Khi chạy `SELECT customer, sum(total) AS s ... HAVING s > 10000`, PostgreSQL báo `column "s" does not exist` vì `HAVING` (bước 4) chạy trước `SELECT` (bước 5). MySQL mở rộng cho phép dùng alias ở `HAVING`, nhưng bạn nên viết lại biểu thức `HAVING sum(total) > 10000` để chuẩn trên mọi hệ quản trị CSDL. Riêng `ORDER BY` (bước 7) chạy sau `SELECT` nên dùng alias thoải mái.
4. **Dữ liệu phình to ở bước 1 (`FROM / JOIN`) sẽ làm sai mọi bước sau:** Nếu phép `JOIN` nhân bản dòng trước khi tới bước 3 (`GROUP BY`), toàn bộ `SUM` và `COUNT` phía sau đều bị sai lệch theo.

## 2. `GROUP BY`, `HAVING`, `FILTER` và lỗi nhân đôi sau JOIN

Mục này giải phẫu cách `GROUP BY` biến đổi hình dạng bảng dữ liệu, phân biệt rõ vai trò của `WHERE`, `HAVING`, `FILTER`, `ROLLUP`, và bóc tách cơ chế gây lỗi **fan-out** (nhân đôi doanh thu) khi nối bảng 1–nhiều.

### 2.1 `GROUP BY` thực sự làm gì với bảng dữ liệu?

Xét bảng mẫu `orders` của ShopNow gồm 5 đơn đã thanh toán (`PAID`) của ba khách hàng An, Bình, Chi. Khi bạn chạy `GROUP BY customer`, database gom tất cả dòng có cùng `customer` lại và **nén mỗi nhóm thành duy nhất một dòng**:

```text
Đầu vào: 5 dòng đơn PAID                Sau GROUP BY customer: 3 dòng
+----+----------+-------+               +----------+-------+--------+
| id | customer | total |               | customer | count |  sum   |
+----+----------+-------+               +----------+-------+--------+
|  1 | An       |  4990 | --+           | An       |     2 |  12980 |
|  2 | An       |  7990 | --+---------> | Bình     |     2 |  15980 |
|  4 | Bình     |  7990 | --+   GỘP     | Chi      |     1 |   3990 |
|  5 | Bình     |  7990 | --+---------> +----------+-------+--------+
|  7 | Chi      |  3990 | ------------> (Chi tiết từng id đơn ĐÃ MẤT)
+----+----------+-------+
```

Vì nhiều dòng bị nén thành một, **mọi cột xuất hiện trong `SELECT` bắt buộc phải nằm trong `GROUP BY` hoặc nằm bên trong hàm tổng hợp** (`SUM`, `COUNT`, `MAX`, `MIN`, `AVG`). Nếu bạn viết `SELECT customer, id, max(total) FROM orders GROUP BY customer`, database không thể biết phải chọn `id = 1` hay `id = 2` cho nhóm của An:
- **PostgreSQL 16/17:** Từ chối ngay lập tức với lỗi `column "orders.id" must appear in the GROUP BY clause or be used in an aggregate function`.
- **MySQL 8.4:** Mặc định bật `ONLY_FULL_GROUP_BY` nên cũng báo `ERROR 1055`. Chỉ những hệ thống MySQL cấu hình cũ cố tình tắt `ONLY_FULL_GROUP_BY` mới cho chạy qua và trả về một `id` tuỳ ý — nguồn gốc của bug "đơn lớn nhất sai mã đơn".
- **Ngoại lệ hợp lệ theo chuẩn SQL:** Nếu bạn `GROUP BY` theo **Primary Key** của bảng (ví dụ `GROUP BY c.id`), mọi cột khác của chính bảng `customers` (như `c.name`) phụ thuộc hàm vào khoá chính nên cả PostgreSQL lẫn MySQL 8 đều cho phép chọn trực tiếp mà không cần liệt kê lại trong `GROUP BY`.

### 2.2 `WHERE`, `HAVING`, `FILTER` và `ROLLUP`

Khi cần tổng hợp nhiều điều kiện trong một báo cáo, hiểu đúng chỗ đặt từng mệnh đề giúp truy vấn vừa gọn vừa chỉ quét bảng đúng một lần:

- **`WHERE`** lọc dòng thô trước khi gộp. Bất kỳ điều kiện nào lọc trên cột gốc (như `status = 'PAID'`, `created_at >= ...`) phải đặt ở `WHERE` để tận dụng index và giảm dữ liệu đưa vào bước gộp — tuyệt đối đừng đặt `HAVING customer = 'An'`.
- **`HAVING`** chỉ dùng để lọc trên kết quả hàm tổng hợp sau khi đã gom nhóm, ví dụ `HAVING sum(total) > 10000`.
- **`FILTER (WHERE ...)`** (chuẩn SQL, hỗ trợ trên PostgreSQL) gắn điều kiện lọc riêng vào từng hàm tổng hợp, giúp tính cùng lúc nhiều chỉ số khác điều kiện chỉ trong **một lần quét bảng** (thay cho 3 truy vấn ghép ở Excel). Trên **MySQL 8.4** (chưa hỗ trợ `FILTER`), bạn viết tương đương bằng `CASE WHEN` không có `ELSE` (dựa vào việc hàm tổng hợp bỏ qua `NULL`, xem bài [NULL trong SQL](database-null-semantics)):

```sql
-- PostgreSQL: 1 lần quét, tính nhiều chỉ số bằng FILTER
SELECT customer,
       count(*)                                   AS total_orders,
       count(*)       FILTER (WHERE status='PAID') AS paid_orders,
       sum(total_vnd) FILTER (WHERE status='PAID') AS paid_revenue
FROM orders
GROUP BY customer;

-- MySQL 8.4 (và chạy được trên mọi DB): dùng CASE WHEN
SELECT customer,
       COUNT(*)                                              AS total_orders,
       COUNT(CASE WHEN status = 'PAID' THEN 1 END)           AS paid_orders,
       SUM(CASE WHEN status = 'PAID' THEN total_vnd END)     AS paid_revenue
FROM orders
GROUP BY customer;
```

- **`GROUP BY ROLLUP(customer, status)`** (MySQL viết `GROUP BY customer, status WITH ROLLUP`): tự động sinh thêm các dòng **tổng phụ** (*subtotal*) theo từng `customer` và một dòng **tổng chung** (*grand total*) ngay trong một truy vấn thay vì phải `UNION ALL` nhiều lần. Ở dòng tổng phụ, cột bị gộp mang giá trị `NULL`; hãy dùng hàm `GROUPING(status)` (trả `1` nếu là dòng tổng phụ, `0` nếu là dữ liệu gốc) để gắn nhãn `'Tổng cộng'` mà không nhầm với `NULL` thật trong bảng.

### 2.3 Lỗi nhân đôi tổng sau JOIN (Fan-out)

**Fan-out** xảy ra khi bạn `JOIN` một bảng ở phía "1" (`orders`, mỗi dòng là 1 đơn hàng có `total`) với bảng ở phía "nhiều" (`order_items`, mỗi đơn có nhiều dòng sản phẩm) rồi gọi `SUM(o.total)`. Hãy xem dữ liệu biến đổi thế nào ngay tại bước 1 (`FROM / JOIN`):

```text
Bảng orders (1)        Bảng order_items (N)
+----+------+-------+  +----------+-----+
| id | cust | total |  | order_id | qty |
+----+------+-------+  +----------+-----+
|  1 | An   |  4990 |  |        1 |   1 |
|  2 | An   |  7990 |  |        1 |   2 |
+----+------+-------+  |        2 |   1 |
                       +----------+-----+
         |
         v   JOIN (order_id = id) -> Fan-out nhân bản đơn 1!
+----+------+-------+-----+
| id | cust | total | qty |
+----+------+-------+-----+
|  1 | An   |  4990 |   1 |
|  1 | An   |  4990 |   2 |  <-- Đơn 1 bị lặp 2 lần!
|  2 | An   |  7990 |   1 |
+----+------+-------+-----+
Tổng thật của An: 12980   |   SUM(o.total) sau JOIN = 17970 (SAI!)
```

Đơn số `1` của An có 2 mặt hàng nên sau `JOIN`, dòng đơn `1` bị nhân bản thành 2 dòng — khiến `SUM(o.total)` cộng lặp `4990` hai lần thành **`17970`** thay vì **`12980`** (tương tự, đơn 5 của Bình có 2 mặt hàng làm tổng Bình nhảy từ `15980` lên `23970`).

Một lỗi chữa cháy cực nguy hiểm mà nhiều dev hay nghĩ tới là viết `SUM(DISTINCT o.total)` — cách này **sai nặng**, vì nếu Bình có hai đơn hàng **khác nhau** cùng giá trị `7990`, `DISTINCT` sẽ xoá mất một đơn!

Cách sửa đúng chuẩn: **gộp bảng "nhiều" (`order_items`) về cùng độ hạt `order_id` trước rồi mới nối** (biến quan hệ 1–nhiều thành 1–1), hoặc dùng truy vấn con tương quan `(SELECT sum(qty) FROM order_items WHERE order_id = o.id)`. Mẹo kiểm tra nhanh mọi báo cáo có `JOIN`: đối chiếu `COUNT(*)` với `COUNT(DISTINCT o.id)` ngay sau `JOIN` — nếu hai số lệch nhau, dữ liệu đã bị nhân bản.

## 3. Window Function: giữ nguyên số dòng và tính trên cửa sổ

Nếu `GROUP BY` bắt buộc phải gộp bảng lại khiến bạn mất thông tin từng đơn hàng, thì **Window Function** là mảnh ghép hoàn hảo còn lại. Mục này mô hình hoá cách Window Function vận hành, phân biệt ba hàm xếp hạng, giải phẫu **Window Frame** (`ROWS` vs `RANGE`) và `LAG`/`LEAD`.

### 3.1 Mô hình Window Function so với `GROUP BY`

**Window Function** (`hàm(...) OVER (PARTITION BY ... ORDER BY ... frame)`) tính một giá trị cho **từng dòng riêng lẻ** dựa trên một tập các dòng liên quan (gọi là **cửa sổ** — *window*), mà **không hề gộp dòng lại**.

Đặt trực tiếp kết quả chạy trên cùng 5 dòng đơn hàng `PAID` để thấy sự khác biệt:

```text
1. GROUP BY customer (nén 5 dòng -> 3 dòng, mất chi tiết từng đơn):
+------+-------+
| cust |  avg  |
+------+-------+
| An   |  6490 |
| Bình |  7990 |
| Chi  |  3990 |
+------+-------+

2. Window OVER (PARTITION BY customer) -> GIỮ NGUYÊN 5 dòng:
+----+------+-------+-------+--------+
| id | cust | total | avg_c |  diff  |
+----+------+-------+-------+--------+
|  1 | An   |  4990 |  6490 |  -1500 |  <-- Cửa sổ An
|  2 | An   |  7990 |  6490 |  +1500 |
|  4 | Bình |  7990 |  7990 |      0 |  <-- Cửa sổ Bình
|  5 | Bình |  7990 |  7990 |      0 |
|  7 | Chi  |  3990 |  3990 |      0 |  <-- Cửa sổ Chi
+----+------+-------+-------+--------+
```

Mệnh đề `OVER (...)` gồm 3 thành phần tuỳ chọn:
1. **`PARTITION BY`:** Chia bảng thành các cửa sổ độc lập theo khoá (giống chia nhóm của `GROUP BY`, nhưng không nén dòng). Nếu bỏ trống `PARTITION BY`, toàn bộ tập kết quả là một cửa sổ duy nhất.
2. **`ORDER BY`:** Sắp xếp thứ tự các dòng **bên trong mỗi cửa sổ** — bắt buộc cho hàm xếp hạng (`ROW_NUMBER`), `LAG`/`LEAD` và tổng luỹ kế.
3. **Window Frame** (`ROWS BETWEEN ...` hoặc `RANGE BETWEEN ...`): Xác định chính xác từ dòng nào tới dòng nào trong cửa sổ được đưa vào phép tính cho dòng hiện tại.

### 3.2 Xếp hạng (`ROW_NUMBER`, `RANK`, `DENSE_RANK`) và bài toán Top-N mỗi nhóm

Ba hàm xếp hạng xử lý các dòng **đồng giá trị** khác hẳn nhau. Chạy thử trên 4 đơn có `total` là `7990, 7990, 4990, 3990`:

```text
 id | total | row_number | rank | dense_rank
----+-------+------------+------+------------
  2 |  7990 |          1 |    1 |          1   <-- đồng giá trị 7990
  4 |  7990 |          2 |    1 |          1   <-- đồng giá trị 7990
  1 |  4990 |          3 |    3 |          2   <-- rank nhảy, dense 2
  7 |  3990 |          4 |    4 |          3
```

- **`ROW_NUMBER()`:** Luôn đánh số duy nhất `1, 2, 3, 4`. Nếu thiếu cột phụ duy nhất trong `ORDER BY` (như `id`), thứ tự giữa hai dòng đồng giá trị `7990` là **không xác định** (có thể đổi chỗ giữa các lần chạy!).
- **`RANK()`:** Đồng hạng cùng số, hạng kế tiếp **nhảy bậc** (`1, 1, 3, 4`) — giống huy chương thi đấu.
- **`DENSE_RANK()`:** Đồng hạng cùng số, hạng kế tiếp **liền mạch** (`1, 1, 2, 3`) — hữu ích khi cần "các sản phẩm thuộc 3 mức doanh thu cao nhất".

Để giải bài toán kinh điển **"Lấy đơn lớn nhất của mỗi khách kèm đầy đủ thông tin đơn"**, ta tính `ROW_NUMBER()` bên trong truy vấn con (có khoá phụ `id` để kết quả ổn định) rồi lọc `WHERE rn = 1` ở truy vấn ngoài:

```flow
title: Luồng xử lý Top-1 mỗi khách bằng ROW_NUMBER và truy vấn con
actors: Báo cáo, PostgreSQL, Bảng orders
Báo cáo -> PostgreSQL: SELECT ... FROM (SELECT ..., ROW_NUMBER() OVER (PARTITION BY customer ORDER BY total DESC, id) rn ...) WHERE rn = 1
PostgreSQL -> Bảng orders: Quét bảng và áp WHERE status = 'PAID'
Bảng orders --> PostgreSQL: Trả 5 đơn đã thanh toán
PostgreSQL -> PostgreSQL: Sort theo (customer, total DESC, id) | Bỏ được bước Sort nếu đã có index khớp thứ tự này.
PostgreSQL -> PostgreSQL: WindowAgg đánh số 1, 2... trong từng cửa sổ | Bình có 2 đơn 7990, đơn id=4 nhỏ hơn nhận rn=1.
PostgreSQL -> PostgreSQL: Truy vấn ngoài lọc giữ đúng các dòng rn = 1
PostgreSQL --> Báo cáo: An đơn 2 (7990), Bình đơn 4 (7990), Chi đơn 7 (3990) | Đủ mọi cột, ổn định giữa mọi lần chạy.
note: Window Function tính sau WHERE nên bắt buộc bọc subquery/CTE để lọc rn = 1
```

Ngoài cách chuẩn bằng `ROW_NUMBER()` chạy được trên cả PostgreSQL và MySQL 8+, bạn nên biết thêm hai lựa chọn tối ưu trên PostgreSQL:
- **`DISTINCT ON (customer_id)`:** Cú pháp rất gọn cho bài toán **Top-1** mỗi nhóm (`SELECT DISTINCT ON (customer_id) ... ORDER BY customer_id, total_vnd DESC, id`).
- **`CROSS JOIN LATERAL (... ORDER BY total_vnd DESC LIMIT 3)`:** Cực nhanh khi cần lấy Top-N cho một danh sách ít khách hàng (ví dụ 20 khách đang hiển thị trên trang) và có sẵn composite index `(customer_id, total_vnd DESC)` — database nhảy thẳng index lấy đúng 3 dòng cho mỗi khách rồi dừng, không cần đánh số toàn bảng. Ngoài ra PostgreSQL 13+ hỗ trợ `FETCH FIRST 20 ROWS WITH TIES` để không cắt ngang giữa một nhóm đồng hạng.

### 3.3 Window Frame (`ROWS` vs `RANGE`) và `LAG` / `LEAD`

Một chi tiết cực dễ dính bug của Window Function nằm ở **Frame mặc định**:
- Khi `OVER (...)` **không có `ORDER BY`**, frame mặc định là **toàn bộ cửa sổ**.
- Khi `OVER (...)` **có `ORDER BY`**, frame mặc định là **`RANGE BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW`** — nghĩa là từ đầu cửa sổ tới dòng hiện tại, **bao gồm cả mọi dòng phía sau có cùng giá trị `ORDER BY`**!

Xem trực tiếp tổng luỹ kế (`running`) và tổng trượt 3 đơn gần nhất (`last3`) trên dữ liệu thật của ShopNow:

```sql
SELECT id, created_at::date AS day, total_vnd,
       SUM(total_vnd) OVER (ORDER BY created_at, id) AS running_total,
       SUM(total_vnd) OVER (
           ORDER BY created_at, id
           ROWS BETWEEN 2 PRECEDING AND CURRENT ROW
       ) AS last_3_orders
FROM orders
WHERE status = 'PAID'
ORDER BY created_at, id;
```

Hai cạm bẫy gắn liền với Frame mặc định:
1. Nếu bạn viết `SUM(total) OVER (ORDER BY day)` mà ngày `2026-11-02` có hai đơn hàng, `RANGE` mặc định sẽ gộp cả hai đơn đó lại nên cả hai dòng đều hiển thị tổng luỹ kế sau khi đã cộng cả hai! Muốn cộng dồn tuần tự từng dòng, thêm khoá phụ `id` vào `ORDER BY` hoặc ghi tường minh `ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW`.
2. Hàm `LAST_VALUE(col) OVER (ORDER BY ...)` với frame mặc định sẽ chỉ nhìn tới `CURRENT ROW` — tức là **trả về chính dòng hiện tại** thay vì dòng cuối cửa sổ! Bạn bắt buộc phải mở rộng frame thành `ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING`.

Cuối cùng, **`LAG(col, n, default)`** và **`LEAD(col, n, default)`** cho phép đọc giá trị của dòng thứ `n` đứng trước hoặc đứng sau trong cùng cửa sổ mà không cần self-join — rất lý tưởng để tính khoảng cách ngày giữa hai lần mua của từng khách (`created_at - LAG(created_at) OVER (PARTITION BY customer_id ORDER BY created_at)`), hay tăng trưởng doanh thu so với hôm qua.

Về hiệu năng, `EXPLAIN` của Window Function thường có dạng `WindowAgg → Sort → Scan`. Đánh composite index khớp `(partition_col, order_col DESC)` giúp PostgreSQL bỏ hẳn bước `Sort` tốn RAM.

## 4. CTE: tổ chức truy vấn, `MATERIALIZED` và CTE đệ quy

Khi báo cáo cần nhiều bước nối tiếp (lọc → gộp theo đơn → tính luỹ kế), lồng 3–4 tầng subquery sẽ khiến câu SQL không ai đọc nổi. Mục này làm rõ **CTE** (*Common Table Expression*) hoạt động ra sao phía sau Query Planner và cách `WITH RECURSIVE` duyệt dữ liệu dạng cây.

### 4.1 CTE thường vs `MATERIALIZED` (thay đổi lớn từ PostgreSQL 12+)

**CTE** khai báo bằng từ khoá `WITH ten_buoc AS (...)` giúp đặt tên cho từng bước truy vấn trung gian như biến tạm:

```sql
WITH paid AS (
    SELECT customer_id, total_vnd FROM orders WHERE status = 'PAID'
),
per_customer AS (
    SELECT customer_id, sum(total_vnd) AS revenue
    FROM paid
    GROUP BY customer_id
)
SELECT * FROM per_customer WHERE revenue > 10000;
```

Một chi tiết nội bộ Senior PostgreSQL hay bị hỏi: **trước PostgreSQL 12**, mọi CTE đều là một **hàng rào tối ưu** (*optimization fence*) — database luôn thực thi và ghi tạm kết quả CTE rồi mới chạy truy vấn ngoài, khiến điều kiện `WHERE` ở ngoài không đẩy được vào trong để dùng index. **Từ PostgreSQL 12 trở đi**, nếu CTE không đệ quy, không có tác dụng phụ (như `INSERT`/`UPDATE ... RETURNING`) và chỉ được tham chiếu **một lần**, planner sẽ tự động **inline** (gộp thẳng vào truy vấn chính như subquery). Bạn có thể kiểm soát chủ động bằng hai từ khoá:
- **`WITH x AS MATERIALIZED (...)`:** Ép tính CTE đúng một lần và giữ kết quả tạm (hữu ích khi CTE chứa phép tính rất nặng hoặc hàm `VOLATILE` được gọi lặp lại nhiều lần ở câu chính).
- **`WITH x AS NOT MATERIALIZED (...)`:** Ép gộp CTE vào câu chính ngay cả khi được tham chiếu nhiều lần, để điều kiện `WHERE` từng nhánh đẩy xuống tận dụng index.

### 4.2 CTE đệ quy (`WITH RECURSIVE`) duyệt dữ liệu phân cấp

Khi bảng lưu cấu trúc cây qua cột `parent_id` (như danh mục sản phẩm `categories` của ShopNow), **`WITH RECURSIVE`** cho phép quét trọn cây con chỉ trong một câu SQL duy nhất thay vì gọi N+1 query theo từng tầng:

```text
Cây bảng categories(id, parent_id, name):
  (1, NULL, 'Thời trang')             <-- Phần Neo (Anchor, depth=1)
    ├── (2, 1, 'Nam')                 <-- Vòng đệ quy 1 (depth=2)
    │     └── (3, 2, 'Áo sơ mi')      <-- Vòng đệ quy 2 (depth=3)
    └── (4, 1, 'Nữ')                  <-- Vòng đệ quy 1 (depth=2)
          └── (5, 4, 'Váy')           <-- Vòng đệ quy 2 (depth=3)
```

Một CTE đệ quy luôn gồm đúng 2 phần nối với nhau bằng `UNION ALL`: **phần neo** (*anchor* — chọn nút gốc) và **phần đệ quy** (JOIN bảng gốc với chính tên CTE để mở rộng từng tầng cho tới khi không sinh thêm dòng nào):

```sql
WITH RECURSIVE tree AS (
    -- Phần neo: nút gốc
    SELECT id, parent_id, name, 1 AS depth, name::text AS path
    FROM categories
    WHERE parent_id IS NULL
    UNION ALL
    -- Phần đệ quy: tìm con của các nút vừa tìm được
    SELECT c.id, c.parent_id, c.name, t.depth + 1, t.path || ' > ' || c.name
    FROM categories c
    JOIN tree t ON c.parent_id = t.id
    WHERE t.depth < 10 -- chặn vòng lặp vô hạn nếu dữ liệu bẩn
)
SELECT id, depth, path FROM tree ORDER BY path;
```

Luôn đánh index trên `categories(parent_id)` để mỗi bước đệ quy tra con nhanh. Nếu dữ liệu bị vòng (A là cha B, B là cha A), truy vấn sẽ chạy vô hạn: hãy giới hạn độ sâu `WHERE t.depth < 10`, hoặc dùng mệnh đề chuẩn **`CYCLE id SET is_cycle USING path_ids`** có từ **PostgreSQL 14+**. Trên **MySQL 8.4**, hệ thống có biến `cte_max_recursion_depth` (mặc định `1000`) tự cắt khi quá sâu. Với cây đọc cực nhiều và ít sửa, cân nhắc lưu thêm cột đường dẫn dạng `1/2/3` hoặc dùng kiểu `ltree` của PostgreSQL.

## 5. Triển khai thực tế và kiểm thử trong Spring Boot

Mục này đưa toàn bộ giải pháp báo cáo sạch vào thực tế cho ShopNow (chạy chuẩn trên PostgreSQL 16+), cách bảo vệ primary khỏi báo cáo nặng, và viết Integration Test với Testcontainers.

### 5.1 Bộ truy vấn báo cáo chuẩn cho ShopNow

**1. Doanh thu và tổng số sản phẩm theo khách (chống fan-out bằng CTE gộp bảng `order_items` trước):**

```sql
WITH item_qty AS (
    SELECT order_id, sum(qty) AS qty
    FROM order_items
    GROUP BY order_id                     -- nén về độ hạt 1 dòng / đơn
)
SELECT o.customer_id,
       count(*)                AS paid_orders,
       sum(o.total_vnd)        AS revenue,
       coalesce(sum(q.qty), 0) AS total_items
FROM orders o
LEFT JOIN item_qty q ON q.order_id = o.id -- JOIN 1-1, tuyệt đối không nhân bản
WHERE o.status = 'PAID'
  AND o.created_at >= TIMESTAMPTZ '2026-11-01 00:00:00+07'
  AND o.created_at <  TIMESTAMPTZ '2026-12-01 00:00:00+07'
GROUP BY o.customer_id
HAVING sum(o.total_vnd) > 10000;
```

**2. Doanh thu luỹ kế và trung bình trượt 7 ngày lịch liên tục:**

Một lỗi rất tinh vi khi dùng `ROWS BETWEEN 6 PRECEDING AND CURRENT ROW` trên bảng `daily` là `ROWS` đếm **7 dòng**, không đếm **7 ngày** — nếu có 2 ngày không bán được đơn nào, cửa sổ 7 dòng sẽ trải dài thành 9 ngày! Giải pháp triệt để là sinh đủ chuỗi ngày bằng `generate_series` rồi `LEFT JOIN` (hoặc dùng `RANGE BETWEEN interval '6 days' PRECEDING AND CURRENT ROW` có từ PostgreSQL 11+):

```sql
WITH days AS (
    SELECT generate_series(date '2026-11-01', date '2026-11-30', interval '1 day')::date AS day
),
daily AS (
    SELECT d.day, COALESCE(sum(o.total_vnd), 0) AS revenue
    FROM days d
    LEFT JOIN orders o
           ON (o.created_at AT TIME ZONE 'Asia/Ho_Chi_Minh')::date = d.day
          AND o.status = 'PAID'
    GROUP BY d.day
)
SELECT day,
       revenue,
       sum(revenue) OVER (ORDER BY day ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW) AS mtd_revenue,
       round(avg(revenue) OVER (ORDER BY day ROWS BETWEEN 6 PRECEDING AND CURRENT ROW))  AS avg_7d,
       revenue - lag(revenue) OVER (ORDER BY day)                                         AS vs_yesterday
FROM daily
ORDER BY day;
```

Lưu ý hai chi tiết nhỏ nhưng hay gây sai số: (a) luôn chỉ rõ múi giờ `AT TIME ZONE 'Asia/Ho_Chi_Minh'` thay vì ép `created_at::date` phụ thuộc timezone phiên kết nối; (b) khi tính phần trăm như tỉ lệ huỷ đơn trên PostgreSQL, nhân với `100.0 *` thay vì `100 *` vì `int / int` là chia lấy nguyên (`1 / 3 = 0`).

### 5.2 Chạy báo cáo an toàn trên Production

Một truy vấn `GROUP BY` hay Window Function viết rất chuẩn vẫn có thể kéo sập Primary OLTP nếu quét 50 triệu dòng:
- **Đánh index khớp `WHERE` + `PARTITION BY` + `ORDER BY`:** Ví dụ báo cáo Top-N theo khách hưởng lợi trực tiếp từ `(customer_id, total_vnd DESC)` để bỏ nút `Sort`.
- **Tránh tràn đĩa `Sort Method: external merge`:** Nếu `EXPLAIN (ANALYZE, BUFFERS)` báo `HashAggregate` hoặc `Sort` tràn đĩa, nâng tạm `SET LOCAL work_mem = '256MB'` bên trong riêng transaction báo cáo — không nâng toàn cục vì `work_mem` áp cho từng nút xử lý của mỗi kết nối.
- **Đẩy báo cáo sang Read Replica** kèm `statement_timeout` riêng cho role báo cáo, và dùng **Materialized View** (`REFRESH MATERIALIZED VIEW CONCURRENTLY`) hoặc bảng tổng hợp `product_daily_revenue` cho các màn hình quản trị mở hàng trăm lần mỗi ngày.

### 5.3 Kiểm chứng bằng Integration Test với Testcontainers

Viết test bằng JUnit 5 + Testcontainers PostgreSQL để khoá chặt hai lỗi nghiêm trọng nhất: không nhân đôi doanh thu khi một đơn có nhiều sản phẩm, và Top-1 ổn định khi đồng giá trị:

```java
@SpringBootTest
@Testcontainers
class OrderReportIT {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired JdbcClient jdbc;

    @Test
    void customerRevenueDoesNotDoubleCountOrdersWithMultipleItems() {
        jdbc.sql("INSERT INTO orders(id, customer_id, status, total_vnd) VALUES (1,100,'PAID',4990),(2,100,'PAID',7990)").update();
        jdbc.sql("INSERT INTO order_items(order_id, qty) VALUES (1,1),(1,2),(2,1)").update();

        record Row(long revenue, int items) {}
        Row res = jdbc.sql("""
            WITH item_qty AS (SELECT order_id, sum(qty) AS qty FROM order_items GROUP BY order_id)
            SELECT sum(o.total_vnd) AS revenue, sum(q.qty) AS items
            FROM orders o JOIN item_qty q ON q.order_id = o.id
            WHERE o.customer_id = 100 AND o.status = 'PAID'
            """).query(Row.class).single();

        assertThat(res.revenue()).isEqualTo(12_980L); // không bị nhảy thành 17.970
        assertThat(res.items()).isEqualTo(4);
    }
}
```

## 6. Bẫy thường gặp và sự cố

### 6.1 Nhân đôi tổng sau JOIN 1–nhiều (Fan-out) và chữa sai bằng `SUM(DISTINCT)`

- **Triệu chứng:** Tổng doanh thu cao hơn thực tế đúng ở những khách hàng có đơn chứa từ 2 sản phẩm trở lên; test với dữ liệu mỗi đơn 1 sản phẩm lại không phát hiện ra.
- **Nguyên nhân:** JOIN quan hệ 1–nhiều nhân bản dòng bảng `orders` theo số dòng của `order_items` trước khi `GROUP BY` cộng dồn.
- **Cách phát hiện:** Chạy kiểm tra `SELECT count(*), count(DISTINCT o.id) FROM ...` ngay sau mệnh đề `JOIN`, hoặc đối chiếu tổng tiền với câu `SELECT sum(total_vnd) FROM orders` không JOIN.
- **Cách sửa:** Gộp bảng "nhiều" theo `order_id` trong CTE/subquery trước khi JOIN thành quan hệ 1–1; tuyệt đối không chữa bằng `SUM(DISTINCT o.total_vnd)`.

### 6.2 Chọn cột ngoài `GROUP BY` trên MySQL tắt `ONLY_FULL_GROUP_BY`

- **Triệu chứng:** Câu truy vấn lấy đơn lớn nhất trả đúng `MAX(total_vnd)` nhưng `id` và `created_at` lại thuộc về một đơn hàng khác.
- **Nguyên nhân:** Cấu hình MySQL cũ tắt `ONLY_FULL_GROUP_BY`, nên database lấy bừa giá trị của một dòng bất kỳ trong nhóm.
- **Cách phát hiện:** Kiểm tra `SELECT @@sql_mode;` và rà soát mọi truy vấn có cột trong `SELECT` không nằm ở `GROUP BY` hay hàm tổng hợp.
- **Cách sửa:** Bật `ONLY_FULL_GROUP_BY` trên MySQL; giải bài toán Top-N mỗi nhóm bằng `ROW_NUMBER()` (hoặc `DISTINCT ON` trên PostgreSQL).

### 6.3 Xếp hạng không xác định khi thiếu khoá phụ trong `ORDER BY`

- **Triệu chứng:** Hai sản phẩm có cùng doanh thu tự đổi chỗ giữa hạng 1 và hạng 2 ở những lần truy vấn khác nhau; phân trang bị lặp hoặc thiếu dòng.
- **Nguyên nhân:** `ROW_NUMBER() OVER (ORDER BY revenue DESC)` không có tiêu chí phân định khi `revenue` bằng nhau, nên thứ tự phụ thuộc thứ tự đọc page vật lý.
- **Cách phát hiện:** Chạy test lặp lại trên tập dữ liệu cố tình có hai bản ghi đồng giá trị sắp xếp.
- **Cách sửa:** Luôn thêm khoá phụ duy nhất (`id`) vào cuối `ORDER BY` (`ORDER BY revenue DESC, id ASC`); chọn `RANK()` / `DENSE_RANK()` nếu nghiệp vụ cần giữ đồng hạng.

### 6.4 Nhầm Frame mặc định (`RANGE` vs `ROWS`) khiến `LAST_VALUE` và trung bình trượt sai

- **Triệu chứng:** `LAST_VALUE(total) OVER (ORDER BY day)` trả về đúng giá trị của dòng hiện tại; tổng luỹ kế giống hệt nhau trên các dòng cùng ngày; hoặc trung bình trượt 7 ngày thực chất gom tới 9–10 ngày lịch.
- **Nguyên nhân:** Có `ORDER BY` trong `OVER` thì frame mặc định là `RANGE BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW` (dừng ở dòng hiện tại và gộp đồng giá trị); còn `ROWS BETWEEN 6 PRECEDING` đếm theo số dòng thay vì khoảng ngày.
- **Cách phát hiện:** Kiểm tra kết quả tại các dòng có giá trị `ORDER BY` trùng nhau và kiểm tra chuỗi ngày có bị khuyết ngày không có đơn không.
- **Cách sửa:** Khai báo tường minh `ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING` cho `LAST_VALUE`, và dùng `generate_series` (hoặc `RANGE BETWEEN interval '6 days' PRECEDING`) cho trung bình trượt theo ngày.

:::pitfall Viết Window Function trực tiếp trong mệnh đề WHERE
Câu `SELECT * FROM orders WHERE row_number() OVER (PARTITION BY customer_id ORDER BY total DESC) = 1` sẽ báo lỗi ngay (`window functions are not allowed in WHERE`) vì `WHERE` chạy trước bước tính Window Function. Luôn bọc Window Function vào CTE hoặc subquery rồi lọc `WHERE rn = 1` ở truy vấn bên ngoài (một số hệ thống data warehouse như BigQuery/Snowflake có thêm mệnh đề `QUALIFY`, nhưng PostgreSQL và MySQL không có).
:::

## 7. Trade-off, so sánh và khi nào không dùng

Mỗi bài toán báo cáo có nhiều cách viết khác nhau — chọn đúng kỹ thuật giúp truy vấn vừa dễ đọc vừa tối ưu hiệu năng.

**So sánh các phương án giải bài toán Top-N mỗi nhóm:**

| Phương án | Ưu điểm | Nhược điểm | Khi nào nên chọn |
|---|---|---|---|
| **`ROW_NUMBER()` + subquery/CTE** | Chuẩn SQL (PG + MySQL 8+), lấy đủ cột, mở rộng Top-N dễ | Phải quét và đánh số toàn bộ tập dữ liệu khớp `WHERE` | Mặc định cho báo cáo toàn bảng hoặc khi cần Top-N linh hoạt |
| **`DISTINCT ON` (PostgreSQL)** | Cú pháp cực ngắn gọn, dễ đọc | Chỉ riêng PostgreSQL, chỉ hỗ trợ **Top-1** | Lấy Top-1 mỗi nhóm trên hệ thống thuần PostgreSQL |
| **`CROSS JOIN LATERAL ... LIMIT n`** | Tận dụng index `(group_col, sort_col DESC)`, dừng sớm cực nhanh | Cần bảng/danh sách nhóm ở vế trái và index khớp | Lấy Top-N cho một danh sách nhỏ nhóm (vd: 20 khách) trên bảng lớn |
| **`GROUP BY` + JOIN lại theo `MAX`** | Chạy trên cả DB cổ không có Window Function | Nếu 2 dòng cùng đạt `MAX` sẽ trả về nhiều dòng trùng | Hầu như không còn lý do dùng trên PostgreSQL / MySQL 8+ |

**Khi nào KHÔNG nên dồn hết vào một truy vấn SQL tổng hợp:**
- **Báo cáo phân tích nặng chạy trực tiếp trên Primary OLTP:** Truy vấn `GROUP BY` hay Window Function quét hàng chục triệu dòng sẽ chiếm CPU, đẩy sạch buffer pool (RAM) của luồng đặt hàng. Hãy tách sang Read Replica, Materialized View hoặc kho dữ liệu riêng (OLAP).
- **Logic nghiệp vụ phức tạp 200 dòng SQL nhiều tầng rẽ nhánh:** SQL cực mạnh về gộp, lọc, xếp hạng dữ liệu; nhưng các quy tắc tính hoa hồng/khuyến mãi phức tạp nên xử lý ở tầng Java sau khi đã lấy dữ liệu gọn để dễ viết unit test và bảo trì.
- **Duyệt đồ thị lớn có hàng triệu cạnh và nhiều chu trình:** `WITH RECURSIVE` rất đẹp cho cây danh mục vài tầng, nhưng không thay được Graph Database chuyên dụng cho bài toán đồ thị mạng xã hội.

Cây quyết định nhanh khi thiết kế truy vấn báo cáo:

```text
Cần viết truy vấn tổng hợp / báo cáo?
  |-- Có JOIN 1-nhiều?    -> Gộp bảng "nhiều" trước (check count)
  |-- Mỗi nhóm ra 1 dòng? -> GROUP BY (dòng: WHERE, nhóm: HAVING)
  |                          Nhiều chỉ số 1 lần quét -> FILTER / CASE
  |                          Cần tổng phụ / tổng chung -> ROLLUP
  |-- Giữ dòng + số nhóm? -> Window Function: OVER (PARTITION BY ...)
  |-- Top-N mỗi nhóm?     -> ROW_NUMBER() + khoá phụ (LATERAL/DIST)
  |-- So trước / luỹ kế?  -> LAG / LEAD, SUM OVER + viết rõ Frame
  +-- Dữ liệu dạng cây?   -> WITH RECURSIVE + depth + index parent_id
```

## 8. Checklist khi Review PR có truy vấn báo cáo

- **Kiểm tra độ hạt sau `JOIN`:** Nếu câu SQL vừa `JOIN` bảng 1–nhiều vừa có `SUM`/`COUNT`, bảng "nhiều" đã được gộp trước thành quan hệ 1–1 chưa? Có ai dùng nhầm `SUM(DISTINCT ...)` không?
- **Kiểm tra điều kiện lọc đặt đúng chỗ:** Mọi điều kiện trên cột gốc (không chứa hàm tổng hợp) đã nằm ở `WHERE` thay vì `HAVING` chưa?
- **Kiểm tra tính xác định của xếp hạng:** Mọi `ROW_NUMBER()` và `ORDER BY ... LIMIT` đã kèm khoá phụ duy nhất (`id`) để chống đổi chỗ khi đồng giá trị chưa?
- **Kiểm tra Frame và ngày bị khuyết:** Truy vấn dùng `LAST_VALUE` hoặc trung bình trượt 7 ngày đã khai báo frame tường minh (`ROWS`/`RANGE`) và xử lý ngày không có đơn chưa?
- **Kiểm tra an toàn Production:** `WITH RECURSIVE` đã chặn vòng lặp (`depth < N` / `CYCLE`) và có index `parent_id` chưa? Báo cáo nặng đã chạy trên Replica kèm `statement_timeout` chưa?

## 9. Góc phỏng vấn

:::interview "Viết SQL lấy đơn hàng lớn nhất của mỗi khách hàng, trả về đầy đủ thông tin đơn (id, total, created_at)."
Trả lời rõ từ gốc vấn đề đến tối ưu hiệu năng:

1. **Vì sao `GROUP BY customer_id` với `MAX(total_vnd)` không đủ:** `GROUP BY` nén mỗi khách thành 1 dòng nên bạn chỉ lấy được giá trị `MAX`, không chọn thêm được `id` hay `created_at` của đúng đơn đó (PostgreSQL và MySQL bật `ONLY_FULL_GROUP_BY` sẽ báo lỗi; MySQL tắt chế độ này sẽ trả bừa `id` của đơn khác).
2. **Cách chuẩn bằng Window Function:** Dùng `ROW_NUMBER() OVER (PARTITION BY customer_id ORDER BY total_vnd DESC, id ASC) AS rn` bên trong CTE/subquery, rồi lọc `WHERE rn = 1` ở truy vấn ngoài (vì Window Function tính sau `WHERE` nên không lọc trực tiếp cùng cấp được). Thêm khoá phụ `id` để kết quả ổn định khi một khách có hai đơn cùng giá trị lớn nhất.
3. **Tối ưu hiệu năng:** Kế hoạch thực thi là `WindowAgg → Sort → Scan`; đánh composite index `(customer_id, total_vnd DESC)` giúp bỏ bước `Sort`. Trên PostgreSQL, có thể dùng `DISTINCT ON (customer_id)` cho Top-1 gọn hơn, hoặc `CROSS JOIN LATERAL (... ORDER BY total_vnd DESC LIMIT 1)` nếu chỉ lấy cho một danh sách ít khách hàng.

**Follow-up hay gặp:**
- *"Nếu yêu cầu đổi thành lấy Top 3 sản phẩm bán chạy nhất mỗi danh mục thì sửa thế nào?"* → Đổi `PARTITION BY category_id ORDER BY revenue DESC, product_id` và ở ngoài đổi điều kiện thành `WHERE rn <= 3` (hoặc dùng `DENSE_RANK() <= 3` nếu muốn lấy tất cả sản phẩm nằm trong 3 mức doanh thu đầu tiên).
- *"`RANK()` và `DENSE_RANK()` khác nhau ở đâu, dùng khi nào?"* → Với dãy `(7990, 7990, 4990, 3990)`, `RANK()` cho `1, 1, 3, 4` (nhảy số như bảng xếp hạng thi đấu thể thao), còn `DENSE_RANK()` cho `1, 1, 2, 3` (liền bậc, dùng khi cần lấy "3 mức giá cao nhất" bất kể có bao nhiêu sản phẩm đồng giá).

**Bị trừ điểm:** Viết `SELECT customer_id, id, MAX(total) ... GROUP BY customer_id`, đặt `ROW_NUMBER()` ngay trong `WHERE`, quên khoá phụ khi đồng giá trị, hoặc đề xuất tải toàn bộ bảng về Java để tự lọc.
:::

:::interview "WHERE và HAVING khác nhau thế nào? Vì sao tổng doanh thu có thể bị nhân đôi khi JOIN orders với order_items?"
Đi thẳng vào thứ tự thực thi logic và khái niệm độ hạt dữ liệu (fan-out):

- **`WHERE` vs `HAVING`:** Theo thứ tự thực thi logic (`FROM/JOIN → WHERE → GROUP BY → HAVING → SELECT/Window → ORDER BY → LIMIT`), `WHERE` lọc **từng dòng thô** trước khi gộp nên không dùng được hàm tổng hợp, còn `HAVING` lọc **từng nhóm** sau `GROUP BY` nên dùng được `SUM`, `COUNT`. Bất kỳ điều kiện nào lọc trên cột gốc đều phải đặt ở `WHERE` để tận dụng index và giảm dữ liệu trước khi gộp. Khi cần tính nhiều chỉ số khác điều kiện trong 1 lần quét, dùng `FILTER (WHERE ...)` (PostgreSQL) hoặc `CASE WHEN` (MySQL).
- **Vì sao tổng doanh thu nhân đôi khi JOIN:** `orders` (1) nối với `order_items` (nhiều) gây **fan-out** — một đơn có 2 dòng sản phẩm sẽ bị nhân bản thành 2 dòng trong kết quả JOIN, nên `SUM(o.total_vnd)` cộng lặp giá trị đơn đó 2 lần. Cách sửa đúng là gộp `order_items` theo `order_id` trước trong CTE/subquery rồi mới JOIN (biến thành 1–1). Tuyệt đối không dùng `SUM(DISTINCT o.total_vnd)` vì hai đơn khác nhau có thể có cùng số tiền.

**Follow-up hay gặp:**
- *"Khi nào dùng truy vấn con tương quan `(SELECT sum(qty) FROM order_items WHERE order_id = o.id)` thay vì gộp trước rồi JOIN?"* → Khi truy vấn chính chỉ trả về rất ít đơn (ví dụ 20 đơn của 1 khách hàng) và `order_items(order_id)` có index — subquery tương quan chỉ tra index 20 lần thay vì gộp cả bảng `order_items` lớn. Ngược lại, báo cáo toàn bảng nên gộp trước trong CTE rồi Hash Join.
- *"`ROLLUP` giúp gì cho báo cáo tài chính/vận hành?"* → `GROUP BY ROLLUP(customer, status)` sinh luôn cả chi tiết, tổng phụ theo từng khách và tổng chung trong một truy vấn duy nhất thay vì phải chạy nhiều câu `GROUP BY` rồi ghép `UNION ALL`, dùng kèm `GROUPING(col)` để phân biệt dòng tổng phụ với dữ liệu `NULL`.

**Bị trừ điểm:** Đề xuất thêm `DISTINCT` hoặc `SUM(DISTINCT)` để chữa lỗi nhân đôi sau JOIN, hoặc đẩy điều kiện lọc `status = 'PAID'` xuống `HAVING`.
:::

## Key takeaways

- Thứ tự thực thi logic là `FROM/JOIN → WHERE → GROUP BY → HAVING → SELECT/Window → DISTINCT → ORDER BY → LIMIT`; mọi lỗi cú pháp đều suy ra từ đây.
- `GROUP BY` nén mỗi nhóm thành 1 dòng (mất chi tiết dòng); Window Function (`OVER`) giữ nguyên toàn bộ dòng và tính thêm cột trên cửa sổ.
- Top-N mỗi nhóm dùng `ROW_NUMBER()` trong CTE/subquery kèm khoá phụ duy nhất; `RANK` cho `1, 1, 3`, `DENSE_RANK` cho `1, 1, 2`.
- JOIN 1–nhiều gây fan-out làm nhân đôi `SUM`: luôn gộp bảng "nhiều" trước thành 1–1 rồi mới nối, tuyệt đối không dùng `SUM(DISTINCT)`.
- Có `ORDER BY` trong `OVER`, frame mặc định là `RANGE ... CURRENT ROW`: hãy viết rõ `ROWS`/`RANGE` cho tổng luỹ kế, `LAST_VALUE` và trung bình trượt.
- Từ PostgreSQL 12+, CTE gọi 1 lần tự được inline (dùng `MATERIALIZED` nếu muốn tính cố định); `WITH RECURSIVE` phải chặn độ sâu và có index `parent_id`.
