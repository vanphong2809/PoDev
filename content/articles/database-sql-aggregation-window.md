---
id: art-database-sql-aggregation-window
slug: database-sql-aggregation-window
title: "GROUP BY, HAVING, window function và CTE: viết truy vấn báo cáo đúng"
summary: "Tổng hợp với GROUP BY, HAVING, FILTER, ROLLUP; window function ROW_NUMBER, RANK, LAG, tổng luỹ kế; top-N mỗi nhóm; CTE và CTE đệ quy; lỗi nhân đôi tổng sau JOIN. Ví dụ ShopNow chạy trên PostgreSQL 17 và MySQL 8.4."
topic: database
subtopic: "SQL"
level: basic
readTimeMin: 31
tags: [database, sql, group-by, window-function, cte, postgresql, mysql]
updatedAt: 2026-12-06
relatedQuestions: [q-database-39, q-database-40]
relatedArticles: [database-relational-basics, database-null-semantics, database-query-execution-basics]
---

Phần lớn truy vấn báo cáo chỉ dùng vài công cụ: `GROUP BY` để gộp nhiều dòng thành một, window function để tính trên một "cửa sổ" dòng mà không gộp, và CTE để chia truy vấn dài thành các bước có tên. Biết cú pháp thì dễ; viết đúng mới khó: tổng doanh thu nhân đôi sau một phép JOIN, "đơn lớn nhất của mỗi khách" trả nhầm dòng, bảng xếp hạng nhảy số khi có giá trị bằng nhau. Bài này đi qua từng công cụ với báo cáo của ShopNow, mọi kết quả đã chạy trên PostgreSQL 17 và đối chiếu với MySQL 8.4.

## 1. Tổng quan: truy vấn tổng hợp và window function

Mục này trả lời: các truy vấn báo cáo cần những công cụ nào, chúng khác nhau ở đâu, và những lỗi nào hay gặp.

### 1.1 Vấn đề cần giải quyết

Đội vận hành của **ShopNow** cần một loạt báo cáo hằng ngày, và các phiên bản đầu tiên đều có lỗi:

- **Doanh thu theo khách nhân đôi.** Truy vấn nối `orders` với `order_items` để vừa tính tổng tiền vừa đếm số sản phẩm; tổng tiền của khách mua nhiều mặt hàng trong một đơn bị cộng lặp lại.
- **"Đơn lớn nhất của mỗi khách" sai.** Truy vấn `SELECT customer, id, max(total) ... GROUP BY customer` chạy được trên một máy MySQL cấu hình cũ nhưng trả `id` của một đơn bất kỳ, không phải đơn lớn nhất.
- **Bảng xếp hạng sản phẩm nhảy số.** Hai sản phẩm cùng doanh số; tuỳ lần chạy, một trong hai đứng hạng 1, cái kia hạng 2.
- **Báo cáo trạng thái phải chạy ba truy vấn.** Để có số đơn tổng, số đơn đã thanh toán và số đơn huỷ của mỗi khách, ai đó viết ba truy vấn rồi ghép ở Excel.
- **Tổng luỹ kế tính bằng vòng lặp Java.** Báo cáo "doanh thu tích luỹ trong tháng" tải mọi đơn về ứng dụng rồi cộng dồn.
- **Cây danh mục truy vấn từng tầng.** Trang danh mục gọi database một lần cho mỗi tầng con.

### 1.2 Ba công cụ chính

**`GROUP BY` + hàm tổng hợp** gộp các dòng có cùng khoá thành **một dòng** mỗi nhóm: "mỗi khách một dòng với tổng tiền". Chi tiết từng dòng bị mất sau khi gộp.

**Window function** (`... OVER (PARTITION BY ... ORDER BY ...)`) tính một giá trị cho **mỗi dòng** dựa trên một nhóm dòng liên quan (cửa sổ), **không gộp**: "mỗi đơn kèm thứ hạng của nó trong các đơn của cùng khách", "mỗi ngày kèm tổng luỹ kế tới ngày đó".

**CTE** (`WITH name AS (...)`) đặt tên cho một truy vấn con để dùng lại ở bước sau; **CTE đệ quy** (`WITH RECURSIVE`) duyệt cấu trúc cây hoặc đồ thị.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới bảng điểm của một trường. `GROUP BY lớp` giống bản tổng kết gửi Sở: mỗi lớp một dòng với điểm trung bình, không còn tên học sinh. Window function giống bảng điểm dán ở cửa lớp: vẫn đủ từng học sinh, nhưng mỗi người có thêm cột "hạng trong lớp" và "chênh lệch so với trung bình lớp". CTE giống các tờ nháp có tiêu đề: tờ 1 lọc học sinh khối 12, tờ 2 tính trung bình từ tờ 1.

Phép so sánh đúng ở chỗ: gộp thì mất chi tiết, cửa sổ thì giữ. Nó thiếu một điểm: trong database, cả hai đều được tính sau `WHERE` và JOIN, nên dữ liệu đầu vào sai (dòng bị nhân bản bởi JOIN) thì cả hai đều sai theo.

**Vị trí trong thứ tự xử lý logic của một câu SELECT.**

```text
 FROM / JOIN   →  WHERE  →  GROUP BY  →  HAVING  →  window function  →  SELECT  →  DISTINCT  →  ORDER BY  →  LIMIT
 (nối bảng)       (lọc       (gộp)        (lọc        (tính trên dòng      (đặt       (bỏ trùng)    (sắp xếp)
                  dòng)                   nhóm)        đã gộp/lọc)          alias)
 Hệ quả: WHERE không dùng được hàm tổng hợp hay window function; window function không lọc được trong WHERE
         cùng cấp (phải bọc vào truy vấn con); alias của SELECT chưa tồn tại khi HAVING chạy (theo chuẩn)
```

### 1.3 Dùng để làm gì

- **Báo cáo tổng hợp**: doanh thu theo ngày, theo khách, theo danh mục; nhiều chỉ số trong một lần quét.
- **Xếp hạng và top-N**: sản phẩm bán chạy, đơn lớn nhất mỗi khách.
- **So sánh với dòng lân cận**: khoảng cách giữa hai lần mua, tăng trưởng so với hôm qua.
- **Luỹ kế và trung bình trượt**: doanh thu tích luỹ, trung bình 7 ngày.
- **Dữ liệu phân cấp**: cây danh mục, sơ đồ tổ chức, chuỗi giới thiệu.

Đẩy các phép tính này xuống database thay vì tải dữ liệu về ứng dụng giúp giảm dữ liệu truyền qua mạng và tận dụng index, sắp xếp đã tối ưu.

### 1.4 Khi nào không nên dùng

- **Báo cáo phân tích nặng trên database giao dịch**: truy vấn tổng hợp quét hàng trăm triệu dòng nên chạy trên replica hoặc kho dữ liệu riêng, không trên primary phục vụ đặt hàng.
- **Logic nghiệp vụ phức tạp, nhiều nhánh**: SQL dài 200 dòng khó test, khó review; tách phần tính toán nghiệp vụ ra ứng dụng khi nó không còn là "tổng hợp dữ liệu".
- **Đồ thị lớn, sâu**: CTE đệ quy hợp với cây vài tầng; đồ thị hàng triệu cạnh cần công cụ chuyên dụng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Mô hình quan hệ và SQL cốt lõi](database-relational-basics), [NULL trong SQL](database-null-semantics).

- **Mục 2**: thuật ngữ và mô hình "gộp hay giữ dòng".
- **Mục 3**: quy tắc GROUP BY, HAVING và FILTER, ROLLUP, window function và frame, các hàm xếp hạng, LAG/LEAD, CTE và CTE đệ quy, lỗi nhân đôi sau JOIN.
- **Mục 4**: viết lại sáu báo cáo của ShopNow, index cho truy vấn tổng hợp, chạy báo cáo an toàn.
- **Mục 5–6**: các bẫy và lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ và mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Hàm tổng hợp** | Tính một giá trị từ nhiều dòng | `count`, `sum`, `avg`, `min`, `max` |
| **HAVING** | Lọc **nhóm** sau khi gộp | `HAVING sum(total) > 10000` |
| **FILTER (WHERE ...)** | Chỉ đưa một phần dòng vào hàm tổng hợp | `count(*) FILTER (WHERE status='PAID')` |
| **ROLLUP** | Thêm dòng tổng phụ và tổng chung | `GROUP BY ROLLUP(customer, status)` |
| **Window function** | Hàm tính trên cửa sổ dòng, không gộp | `row_number() OVER (...)` |
| **PARTITION BY** | Chia dòng thành các cửa sổ độc lập | Theo khách |
| **Frame** | Phạm vi dòng trong cửa sổ được tính | `ROWS BETWEEN 2 PRECEDING AND CURRENT ROW` |
| **CTE** | Truy vấn con có tên trong `WITH` | `WITH paid AS (...)` |
| **CTE đệ quy** | CTE tự tham chiếu để duyệt cây | `WITH RECURSIVE tree AS (...)` |
| **Fan-out** | JOIN 1-nhiều làm dòng bên "1" bị nhân bản | Đơn nối với các dòng sản phẩm |

**Mô hình tư duy: mỗi câu hỏi báo cáo cần trả lời "kết quả có bao nhiêu dòng?"**

```text
 "Mỗi khách một dòng"                    → GROUP BY customer
 "Mỗi đơn một dòng, kèm số liệu nhóm"     → window function PARTITION BY customer
 "Mỗi khách một dòng là đơn lớn nhất"     → window function xếp hạng, rồi lọc rn = 1 ở truy vấn ngoài
 "Một dòng tổng chung thêm vào"           → ROLLUP / GROUPING SETS
 Trước khi gộp: kiểm tra JOIN có nhân bản dòng không (độ hạt của dữ liệu đầu vào)
```

## 3. Cơ chế hoạt động

Mục này đi qua từng công cụ trên bảng mẫu `orders` của ShopNow (7 đơn của An, Bình, Chi với các trạng thái `PAID`, `CANCELLED`, `PLACED`). Mọi kết quả dưới đây là output thật của PostgreSQL 17.

### 3.1 Quy tắc của GROUP BY

Sau `GROUP BY customer`, mỗi nhóm là một dòng, nên mọi cột trong `SELECT` phải là **khoá nhóm** hoặc **nằm trong hàm tổng hợp**. Một cột khác (ví dụ `status`) có nhiều giá trị trong nhóm, và database không biết chọn giá trị nào. Đã chạy:

```text
PostgreSQL: select customer, status, sum(total) from orders group by customer;
  → ERROR: column "orders.status" must appear in the GROUP BY clause or be used in an aggregate function
MySQL 8.4 (sql_mode có ONLY_FULL_GROUP_BY, mặc định):
  → ERROR 1055 (42000): ... isn't in GROUP BY
```

MySQL cũ (trước 5.7) hoặc cấu hình bỏ `ONLY_FULL_GROUP_BY` sẽ **chạy được** và trả giá trị của một dòng bất kỳ trong nhóm: đó là sự cố "đơn lớn nhất của mỗi khách" ở mục 1.1. `SELECT customer, id, max(total) ... GROUP BY customer` trả `max(total)` đúng, nhưng `id` lấy từ một dòng không liên quan tới `max`.

Ngoại lệ hợp lệ: nếu nhóm theo khoá chính của một bảng, các cột khác của bảng đó phụ thuộc hàm vào khoá, nên PostgreSQL và MySQL đều cho phép `GROUP BY c.id` rồi chọn `c.name`.

**Hệ quả thực tế:** không bao giờ tắt `ONLY_FULL_GROUP_BY`; "dòng có giá trị lớn nhất trong nhóm" không giải bằng GROUP BY mà bằng window function (mục 3.5).

### 3.2 WHERE, HAVING và FILTER

- **WHERE** lọc **dòng** trước khi gộp.
- **HAVING** lọc **nhóm** sau khi gộp, nên dùng được hàm tổng hợp.
- **FILTER (WHERE ...)** (PostgreSQL, chuẩn SQL) chỉ đưa một phần dòng vào một hàm tổng hợp, cho phép nhiều chỉ số khác điều kiện trong **một** lần quét.

Đã chạy:

```text
select customer, count(*) n,
       count(*) filter (where status='PAID') paid,
       sum(total) filter (where status='PAID') paid_total
from orders group by customer order by customer;

 customer | n | paid | paid_total
 An       | 3 |    2 |      12980
 Bình     | 2 |    2 |      15980
 Chi      | 2 |    1 |       3990

select customer, sum(total) s from orders where status='PAID'
group by customer having sum(total) > 10000;
 → An 12980, Bình 15980
```

Đó là cách giải sự cố "ba truy vấn ghép ở Excel". MySQL không có `FILTER`; viết tương đương bằng `SUM(CASE WHEN status='PAID' THEN total END)` và `COUNT(CASE WHEN status='PAID' THEN 1 END)` (dựa vào việc hàm tổng hợp bỏ qua NULL: `CASE` không có `ELSE` trả NULL). Cách `CASE` chạy trên mọi database.

Alias trong HAVING: theo chuẩn, alias của `SELECT` chưa tồn tại khi `HAVING` chạy. Đã thử `... HAVING s > 1000`: PostgreSQL báo `column "s" does not exist`, MySQL chấp nhận (mở rộng riêng). Viết lại biểu thức đầy đủ để chạy trên cả hai.

Điều kiện nào đặt được ở `WHERE` thì đừng đặt ở `HAVING`: `HAVING customer = 'An'` vẫn đúng nhưng buộc database gộp mọi khách trước rồi mới bỏ đi.

**Hệ quả thực tế:** một lần quét, nhiều chỉ số với `FILTER` hoặc `CASE`; lọc dòng ở `WHERE`, lọc nhóm ở `HAVING`.

### 3.3 ROLLUP và tổng phụ

`GROUP BY ROLLUP(a, b)` tạo các nhóm `(a, b)`, `(a)` và `()`: tổng chi tiết, tổng phụ theo `a`, và tổng chung. Đã chạy:

```text
select customer, status, sum(total) from orders
group by rollup(customer, status) order by customer nulls last, status nulls last;

 customer |  status   |  sum
 An       | CANCELLED |  2990
 An       | PAID      | 12980
 An       |           | 15970    ← tổng phụ của An
 Bình     | PAID      | 15980
 Bình     |           | 15980
 Chi      | PAID      |  3990
 Chi      | PLACED    |  1990
 Chi      |           |  5980
          |           | 37930    ← tổng chung
```

Cột rỗng (NULL) ở dòng tổng phụ có thể nhầm với NULL thật trong dữ liệu; hàm `GROUPING(status)` trả 1 khi dòng là tổng phụ theo cột đó, dùng để gắn nhãn `'Tất cả'`. MySQL viết `GROUP BY customer, status WITH ROLLUP`. `GROUPING SETS` và `CUBE` (PostgreSQL) cho các tổ hợp tuỳ ý.

**Hệ quả thực tế:** tổng phụ và tổng chung tính trong cùng một truy vấn, không cần `UNION ALL` nhiều lần.

### 3.4 Window function: PARTITION BY, ORDER BY và frame

Cú pháp: `hàm(...) OVER (PARTITION BY ... ORDER BY ... frame)`.

- **PARTITION BY** chia dòng thành các cửa sổ độc lập (giống nhóm, nhưng không gộp).
- **ORDER BY** sắp thứ tự trong cửa sổ, cần cho xếp hạng, LAG, tổng luỹ kế.
- **Frame** chọn dòng nào trong cửa sổ được tính cho dòng hiện tại.

Hàm tổng hợp dùng với `OVER` không gộp dòng. Đã chạy:

```text
select customer, total,
       avg(total) over (partition by customer) avg_c,
       total - avg(total) over (partition by customer) diff
from orders where status='PAID';

 An   | 4990 | 6490 | -1500
 An   | 7990 | 6490 |  1500
 Bình | 7990 | 7990 |     0
 ...
```

Frame mặc định là điểm hay gây nhầm. Khi **có** `ORDER BY` trong `OVER`, frame mặc định là `RANGE BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW`: từ đầu cửa sổ tới dòng hiện tại, **kể cả các dòng cùng giá trị sắp xếp**. Vì thế `sum(total) OVER (ORDER BY created)` là tổng luỹ kế. Khi **không có** `ORDER BY`, frame là cả cửa sổ. Đã chạy:

```text
select id, created, total,
       sum(total) over (order by created) running,
       sum(total) over (order by created rows between 2 preceding and current row) last3
from orders where status='PAID' order by created;

 id |  created   | total | running | last3
  1 | 2026-11-01 |  4990 |    4990 |  4990
  4 | 2026-11-02 |  7990 |   12980 | 12980
  2 | 2026-11-03 |  7990 |   20970 | 20970
  5 | 2026-11-06 |  7990 |   28960 | 23970
  7 | 2026-11-07 |  3990 |   32950 | 19970
```

Nếu hai dòng có cùng `created`, frame `RANGE` mặc định cho chúng **cùng** tổng luỹ kế (gộp cả hai); `ROWS` thì tính từng dòng. Muốn luỹ kế từng dòng ổn định, thêm khoá phụ vào `ORDER BY` (`ORDER BY created, id`) hoặc dùng `ROWS` tường minh.

`EXPLAIN` cho thấy window function cần dữ liệu đã sắp theo `PARTITION BY` + `ORDER BY`: kế hoạch là `WindowAgg → Sort → Seq Scan`. Một index khớp thứ tự đó giúp bỏ bước Sort.

**Hệ quả thực tế:** tổng luỹ kế, trung bình trượt, so sánh với trung bình nhóm đều là một window function, không cần vòng lặp ở ứng dụng.

### 3.5 Xếp hạng: ROW_NUMBER, RANK, DENSE_RANK và top-N mỗi nhóm

Ba hàm xếp hạng khác nhau ở cách xử lý giá trị bằng nhau. Đã chạy trên bốn đơn có `total` 7990, 7990, 4990, 3990:

```text
 id | total | row_number | rank | dense_rank
  2 |  7990 |          1 |    1 |          1
  4 |  7990 |          2 |    1 |          1
  1 |  4990 |          3 |    3 |          2
  7 |  3990 |          4 |    4 |          3
```

- **`row_number`**: luôn 1, 2, 3, 4; với giá trị bằng nhau, thứ tự giữa chúng **không xác định** nếu `ORDER BY` không phân biệt được. Đó là sự cố "bảng xếp hạng nhảy số".
- **`rank`**: bằng nhau cùng hạng, hạng tiếp theo **nhảy** (1, 1, 3): kiểu xếp hạng thi đấu.
- **`dense_rank`**: bằng nhau cùng hạng, hạng tiếp theo **liền** (1, 1, 2).

**Top-N mỗi nhóm** là bài toán kinh điển: "đơn lớn nhất của mỗi khách". Window function không đặt được trong `WHERE` cùng cấp, nên bọc vào truy vấn con:

```text
select * from (
  select customer, id, total,
         row_number() over (partition by customer order by total desc, id) rn
  from orders where status='PAID') t
where rn = 1;

 An   | 2 | 7990 | 1
 Bình | 4 | 7990 | 1
 Chi  | 7 | 3990 | 1
```

Bình có hai đơn 7990; `id` trong `ORDER BY` làm khoá phụ để kết quả ổn định (đơn có id nhỏ hơn). Muốn lấy **mọi** đơn đồng hạng nhất, dùng `rank() ... WHERE rk = 1`. PostgreSQL còn có `DISTINCT ON (customer) ... ORDER BY customer, total DESC` cho top-1 ngắn gọn; `LATERAL` join với `LIMIT n` hiệu quả khi có index `(customer, total DESC)` và số nhóm nhỏ.

**Hệ quả thực tế:** chọn hàm xếp hạng theo câu hỏi nghiệp vụ về đồng hạng; luôn có khoá phụ duy nhất trong `ORDER BY` để kết quả xác định.

### 3.6 LAG, LEAD và so sánh với dòng lân cận

`LAG(col, n)` lấy giá trị của dòng thứ n **trước** trong cửa sổ, `LEAD` lấy dòng **sau**. Đã chạy khoảng cách ngày giữa hai đơn liên tiếp:

```text
select id, created, created - lag(created) over (order by created) gap
from orders where status='PAID';

 1 | 2026-11-01 |
 4 | 2026-11-02 | 1
 2 | 2026-11-03 | 1
 5 | 2026-11-06 | 3
 7 | 2026-11-07 | 1
```

Dòng đầu không có dòng trước nên `gap` là NULL; `LAG(created, 1, created)` cho giá trị mặc định. Ứng dụng phổ biến: khoảng cách giữa hai lần mua của từng khách (`PARTITION BY customer`), tăng trưởng doanh thu so với hôm qua (`revenue - LAG(revenue)`), phát hiện phiên làm việc (khoảng cách hai sự kiện vượt 30 phút thì bắt đầu phiên mới).

`FIRST_VALUE`, `LAST_VALUE`, `NTH_VALUE` lấy giá trị tại vị trí trong frame; lưu ý `LAST_VALUE` với frame mặc định chỉ tới dòng hiện tại, nên thường cần `ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING`.

**Hệ quả thực tế:** mọi câu hỏi "so với lần trước" là `LAG` với `PARTITION BY` đúng thực thể.

### 3.7 CTE, CTE đệ quy và lỗi nhân đôi sau JOIN

**CTE** chia truy vấn thành bước có tên:

```sql
WITH paid AS (
    SELECT customer, total FROM orders WHERE status = 'PAID'
), per_customer AS (
    SELECT customer, sum(total) AS s FROM paid GROUP BY customer
)
SELECT * FROM per_customer WHERE s > 10000;
```

Từ PostgreSQL 12, CTE không đệ quy, không có tác dụng phụ và chỉ được tham chiếu một lần sẽ được **gộp vào** truy vấn chính (planner tối ưu như truy vấn con); `MATERIALIZED` buộc tính riêng một lần. Trước PostgreSQL 12, mọi CTE đều là "hàng rào tối ưu", một nguồn chậm hay gặp khi nâng cấp hoặc đọc tài liệu cũ.

**CTE đệ quy** gồm phần neo và phần đệ quy nối bằng `UNION ALL`. Đã chạy trên bảng `categories(id, parent_id, name)`:

```text
with recursive tree as (
  select id, name, 1 depth, name::text path from categories where parent_id is null
  union all
  select c.id, c.name, t.depth + 1, t.path || ' > ' || c.name
  from categories c join tree t on c.parent_id = t.id)
select id, depth, path from tree order by path;

 1 | 1 | Thời trang
 2 | 2 | Thời trang > Nam
 3 | 3 | Thời trang > Nam > Áo sơ mi
 4 | 2 | Thời trang > Nữ
 5 | 3 | Thời trang > Nữ > Váy
```

Một truy vấn thay cho việc gọi database mỗi tầng. Dữ liệu có vòng (A là cha B, B là cha A) làm đệ quy chạy mãi; PostgreSQL 14+ có mệnh đề `CYCLE`, hoặc tự giới hạn `WHERE depth < 20`. MySQL 8.4 hỗ trợ `WITH RECURSIVE`, giới hạn độ sâu bằng `cte_max_recursion_depth` (mặc định 1000).

**Lỗi nhân đôi sau JOIN (fan-out).** Nối `orders` (1) với `order_items` (nhiều) rồi `sum(o.total)`: mỗi đơn xuất hiện một lần cho mỗi dòng sản phẩm, nên tổng tiền bị nhân lên. Đã chạy:

```text
-- sai: đơn 1 có 2 dòng sản phẩm, đơn 5 có 2 dòng → total cộng 2 lần
select o.customer, sum(o.total), sum(i.qty) from orders o join items i on i.order_id = o.id
where o.status='PAID' group by o.customer;
 → An 17970 | 4,  Bình 23970 | 5,  Chi 3990 | 1

-- đúng: gộp items theo order_id trước, rồi mới nối (quan hệ 1-1)
select o.customer, sum(o.total), sum(q.qty) from orders o
join (select order_id, sum(qty) qty from items group by order_id) q on q.order_id = o.id
where o.status='PAID' group by o.customer;
 → An 12980 | 4,  Bình 15980 | 5,  Chi 3990 | 1
```

Đó là sự cố "doanh thu nhân đôi". `sum(DISTINCT o.total)` **không** phải cách sửa: hai đơn khác nhau cùng 7990 sẽ bị tính một lần.

Sơ đồ dưới đây theo truy vấn "đơn lớn nhất của mỗi khách" qua các bước xử lý logic.

```flow
title: Top-1 mỗi khách bằng ROW_NUMBER và truy vấn con
actors: Báo cáo, PostgreSQL, Bảng orders
Báo cáo -> PostgreSQL: SELECT ... ROW_NUMBER() OVER (PARTITION BY customer ORDER BY total DESC, id) rn ... WHERE rn = 1 ở truy vấn ngoài
PostgreSQL -> Bảng orders: quét đơn, áp WHERE status = 'PAID'
Bảng orders --> PostgreSQL: 5 đơn đã thanh toán
PostgreSQL -> PostgreSQL: sắp theo customer, total DESC, id | Bước Sort trong kế hoạch, bỏ được nếu có index khớp thứ tự.
PostgreSQL -> PostgreSQL: WindowAgg đánh số 1, 2, ... trong từng khách; Bình có hai đơn 7990, id nhỏ hơn được số 1
PostgreSQL -> PostgreSQL: truy vấn ngoài giữ dòng rn = 1
PostgreSQL --> Báo cáo: An đơn 2, Bình đơn 4, Chi đơn 7 | Mỗi khách đúng một dòng, kết quả ổn định giữa các lần chạy.
note: GROUP BY customer với max(total) không trả được id đúng; window function giữ nguyên dòng nên lấy được mọi cột
```

**Hệ quả thực tế:** trước khi gộp, kiểm tra độ hạt của dữ liệu sau JOIN; gộp bảng "nhiều" trước rồi mới nối.

## 4. Sử dụng trong thực tế

Mục này viết lại sáu báo cáo của ShopNow ở mục 1.1, rồi nói về index và cách chạy báo cáo an toàn.

### 4.1 Doanh thu và số sản phẩm theo khách

Bối cảnh: sửa báo cáo nhân đôi doanh thu.

```sql
WITH item_qty AS (
    SELECT order_id, sum(qty) AS qty
    FROM order_items
    GROUP BY order_id                       -- mỗi đơn còn một dòng
)
SELECT o.customer_id,
       count(*)                     AS paid_orders,
       sum(o.total_vnd)             AS revenue,
       coalesce(sum(q.qty), 0)      AS items
FROM orders o
LEFT JOIN item_qty q ON q.order_id = o.id   -- quan hệ 1-1, không nhân bản
WHERE o.status = 'PAID'
  AND o.created_at >= date '2026-11-01' AND o.created_at < date '2026-12-01'
GROUP BY o.customer_id;
```

Cách kiểm tra nhanh mỗi khi viết báo cáo có JOIN: đếm số dòng sau JOIN so với số dòng bảng chính (`count(*)` và `count(DISTINCT o.id)`); nếu khác nhau, dữ liệu đã bị nhân bản và mọi `sum` trên cột của bảng chính đều sai. Một lựa chọn khác là truy vấn con tương quan `(SELECT sum(qty) FROM order_items WHERE order_id = o.id)` trong `SELECT`, dễ đọc khi chỉ cần một chỉ số.

### 4.2 Đơn lớn nhất của mỗi khách

Bối cảnh: thay truy vấn GROUP BY trả `id` sai.

```sql
-- Chạy được trên PostgreSQL và MySQL 8
SELECT customer_id, id, total_vnd, created_at
FROM (
    SELECT o.*,
           row_number() OVER (PARTITION BY customer_id
                              ORDER BY total_vnd DESC, id) AS rn
    FROM orders o
    WHERE status = 'PAID'
) t
WHERE rn = 1;

-- PostgreSQL: cách ngắn gọn
SELECT DISTINCT ON (customer_id) customer_id, id, total_vnd, created_at
FROM orders
WHERE status = 'PAID'
ORDER BY customer_id, total_vnd DESC, id;
```

Với bảng lớn và chỉ cần vài khách (trang chi tiết khách hàng), index `(customer_id, total_vnd DESC)` kèm điều kiện `customer_id = ?` và `LIMIT 1` nhanh hơn hẳn việc đánh số cả bảng. Top-3 mỗi khách cho một danh sách khách cụ thể dùng `LATERAL`:

```sql
SELECT c.id, t.*
FROM customers c
CROSS JOIN LATERAL (
    SELECT id, total_vnd FROM orders
    WHERE customer_id = c.id AND status = 'PAID'
    ORDER BY total_vnd DESC LIMIT 3
) t
WHERE c.id = ANY(?);
```

### 4.3 Bảng xếp hạng sản phẩm ổn định

Bối cảnh: hai sản phẩm cùng doanh số đổi chỗ giữa các lần chạy.

Quyết định nghiệp vụ trước: đồng hạng hiển thị thế nào? Trang "Top bán chạy" của ShopNow chọn kiểu thi đấu (1, 1, 3) và sắp đồng hạng theo tên:

```sql
SELECT product_id, revenue,
       rank() OVER (ORDER BY revenue DESC) AS rank_no
FROM product_daily_revenue
WHERE day = date '2026-12-05'
ORDER BY revenue DESC, product_id
LIMIT 20;
```

`ORDER BY` cuối truy vấn có `product_id` làm khoá phụ, nên thứ tự hiển thị luôn giống nhau; `rank()` cho số hạng đúng ý nghĩa. Lưu ý `LIMIT 20` có thể cắt giữa một nhóm đồng hạng; muốn giữ trọn nhóm, PostgreSQL 13+ có `FETCH FIRST 20 ROWS WITH TIES`.

### 4.4 Báo cáo trạng thái trong một truy vấn

Bối cảnh: thay ba truy vấn ghép ở Excel.

```sql
-- PostgreSQL
SELECT customer_id,
       count(*)                                         AS all_orders,
       count(*)   FILTER (WHERE status = 'PAID')         AS paid,
       count(*)   FILTER (WHERE status = 'CANCELLED')    AS cancelled,
       sum(total_vnd) FILTER (WHERE status = 'PAID')     AS paid_revenue,
       round(100.0 * count(*) FILTER (WHERE status = 'CANCELLED') / count(*), 1) AS cancel_rate
FROM orders
WHERE created_at >= date '2026-11-01' AND created_at < date '2026-12-01'
GROUP BY customer_id
HAVING count(*) >= 3;

-- MySQL: FILTER viết bằng CASE
SELECT customer_id,
       COUNT(*) AS all_orders,
       COUNT(CASE WHEN status = 'PAID' THEN 1 END) AS paid,
       SUM(CASE WHEN status = 'PAID' THEN total_vnd END) AS paid_revenue
FROM orders
GROUP BY customer_id
HAVING COUNT(*) >= 3;
```

`100.0 * ...` để phép chia không bị chia nguyên (trong PostgreSQL, `int / int` là chia nguyên: `1 / 3 = 0`).

### 4.5 Doanh thu luỹ kế và trung bình 7 ngày

Bối cảnh: thay vòng lặp cộng dồn trong Java.

```sql
WITH daily AS (
    SELECT created_at::date AS day, sum(total_vnd) AS revenue
    FROM orders
    WHERE status = 'PAID' AND created_at >= date '2026-11-01' AND created_at < date '2026-12-01'
    GROUP BY 1
)
SELECT day, revenue,
       sum(revenue) OVER (ORDER BY day)                                   AS month_to_date,
       round(avg(revenue) OVER (ORDER BY day ROWS BETWEEN 6 PRECEDING AND CURRENT ROW)) AS avg_7d,
       revenue - lag(revenue) OVER (ORDER BY day)                         AS vs_yesterday
FROM daily
ORDER BY day;
```

Cửa sổ `ROWS BETWEEN 6 PRECEDING` đếm **dòng**, không đếm ngày: nếu một ngày không có đơn (không có dòng), "7 dòng" trải ra hơn 7 ngày. Hai cách sửa: sinh đủ ngày bằng `generate_series` rồi `LEFT JOIN` (ngày trống có doanh thu 0, như bài [NULL trong SQL](database-null-semantics)), hoặc dùng `RANGE BETWEEN interval '6 days' PRECEDING AND CURRENT ROW` (PostgreSQL 11+) để cửa sổ theo giá trị ngày. Lưu ý `created_at::date` cắt ngày theo múi giờ phiên làm việc: đặt múi giờ báo cáo rõ ràng (`AT TIME ZONE 'Asia/Ho_Chi_Minh'`).

### 4.6 Cây danh mục trong một truy vấn

Bối cảnh: thay việc gọi database mỗi tầng.

```sql
WITH RECURSIVE sub AS (
    SELECT id, parent_id, name, 1 AS depth
    FROM categories WHERE id = :rootId
    UNION ALL
    SELECT c.id, c.parent_id, c.name, s.depth + 1
    FROM categories c JOIN sub s ON c.parent_id = s.id
    WHERE s.depth < 10                                  -- chặn vòng lặp do dữ liệu bẩn
)
SELECT s.id, s.name, s.depth, count(p.id) AS products
FROM sub s
LEFT JOIN products p ON p.category_id = s.id
GROUP BY s.id, s.name, s.depth
ORDER BY s.depth, s.name;
```

Cần index trên `categories(parent_id)` để mỗi bước đệ quy tìm con nhanh. Cây đọc nhiều, sửa ít có thể lưu thêm cột đường dẫn (`path` dạng `1/2/3`, hoặc kiểu `ltree` của PostgreSQL) để truy vấn "mọi con cháu" bằng một điều kiện tiền tố.

### 4.7 Index và chạy báo cáo an toàn

Bối cảnh: báo cáo đúng nhưng chạy 40 giây trên primary.

- **Index khớp `WHERE` + `GROUP BY`/`PARTITION BY` + `ORDER BY`**: báo cáo theo tháng lọc `status, created_at` và gộp `customer_id` hưởng lợi từ index `(status, created_at)`; window function `PARTITION BY customer_id ORDER BY total_vnd DESC` hưởng lợi từ `(customer_id, total_vnd DESC)` để bỏ Sort. Đọc `EXPLAIN (ANALYZE, BUFFERS)` như bài [Truy vấn được thực thi thế nào](database-query-execution-basics).
- **`work_mem`**: Sort và HashAggregate vượt `work_mem` sẽ tràn ra đĩa (`Sort Method: external merge`); tăng `work_mem` cho phiên báo cáo (`SET LOCAL work_mem = '256MB'` trong transaction), không tăng toàn cục.
- **Chạy ở replica** và đặt `statement_timeout` cho người dùng báo cáo để một truy vấn sai không chiếm tài nguyên mãi.
- **Bảng tổng hợp sẵn**: báo cáo xem nhiều lần mỗi ngày nên đọc từ bảng `product_daily_revenue` được cập nhật định kỳ hoặc materialized view (`REFRESH MATERIALIZED VIEW CONCURRENTLY`), thay vì gộp lại từ đầu mỗi lần.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây cho kết quả sai hoặc chậm mà truy vấn vẫn chạy.

### 5.1 Tổng nhân đôi sau JOIN

- **Triệu chứng:** tổng tiền lớn hơn thực tế, chỉ ở một số khách (những người có đơn nhiều dòng).
- **Nguyên nhân:** JOIN 1-nhiều nhân bản dòng bên "1" trước khi gộp (mục 3.7).
- **Cách phát hiện:** so `count(*)` với `count(DISTINCT o.id)` sau JOIN; đối chiếu tổng với truy vấn không JOIN.
- **Cách sửa:** gộp bảng "nhiều" trước rồi nối, hoặc truy vấn con tương quan; không dùng `sum(DISTINCT)`.

### 5.2 Cột không thuộc GROUP BY

- **Triệu chứng:** giá trị cột trả về không khớp với dòng có `max`/`min`; kết quả thay đổi giữa các lần chạy.
- **Nguyên nhân:** MySQL cấu hình không có `ONLY_FULL_GROUP_BY` trả giá trị dòng bất kỳ (mục 3.1).
- **Cách phát hiện:** `SELECT @@sql_mode`; review truy vấn chọn cột ngoài khoá nhóm.
- **Cách sửa:** bật `ONLY_FULL_GROUP_BY`; top-N mỗi nhóm bằng window function.

### 5.3 Xếp hạng không xác định

- **Triệu chứng:** thứ tự các dòng đồng giá trị thay đổi giữa các lần chạy; phân trang trùng hoặc thiếu dòng.
- **Nguyên nhân:** `ORDER BY` không có khoá duy nhất; `row_number` chọn tuỳ ý giữa các dòng bằng nhau (mục 3.5).
- **Cách phát hiện:** chạy lặp lại trên dữ liệu có giá trị trùng.
- **Cách sửa:** thêm khoá phụ duy nhất; chọn `rank`/`dense_rank` khi đồng hạng có ý nghĩa.

### 5.4 Frame mặc định của window function

- **Triệu chứng:** `last_value` trả chính dòng hiện tại; tổng luỹ kế giống nhau ở các dòng cùng ngày.
- **Nguyên nhân:** có `ORDER BY` thì frame mặc định là `RANGE ... CURRENT ROW`, gộp các dòng đồng giá trị (mục 3.4).
- **Cách phát hiện:** kiểm tra kết quả tại các dòng có giá trị sắp xếp trùng.
- **Cách sửa:** viết frame tường minh (`ROWS BETWEEN ...`), thêm khoá phụ vào `ORDER BY`.

### 5.5 Trung bình trượt theo dòng thay vì theo ngày

- **Triệu chứng:** "trung bình 7 ngày" thực chất trải trên 9–10 ngày khi có ngày không có đơn.
- **Nguyên nhân:** `ROWS BETWEEN 6 PRECEDING` đếm dòng (mục 4.5).
- **Cách phát hiện:** kiểm tra chuỗi ngày có liên tục không.
- **Cách sửa:** sinh đủ ngày bằng `generate_series`, hoặc `RANGE BETWEEN interval '6 days' PRECEDING`.

:::pitfall Window function không lọc được trong WHERE
`WHERE row_number() OVER (...) = 1` báo lỗi vì window function được tính sau `WHERE`. Bọc vào truy vấn con hoặc CTE rồi lọc ở truy vấn ngoài; PostgreSQL có `DISTINCT ON` cho top-1, một số database khác có `QUALIFY`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này so sánh các cách giải cùng một bài toán.

**Top-N mỗi nhóm:**

| Cách | Ưu | Nhược | Khi nào |
|---|---|---|---|
| `row_number()` + truy vấn con | Chạy trên mọi database hiện đại, lấy được mọi cột | Đánh số toàn bộ dòng | Mặc định, báo cáo cả bảng |
| `DISTINCT ON` (PostgreSQL) | Ngắn gọn cho top-1 | Chỉ PostgreSQL, chỉ top-1 | Top-1 trên PostgreSQL |
| `LATERAL ... LIMIT n` | Dùng index, dừng sớm | Cần danh sách nhóm, index phù hợp | Ít nhóm, mỗi nhóm nhiều dòng |
| GROUP BY + JOIN lại với `max` | Chạy cả trên database cũ | Trả nhiều dòng khi đồng giá trị | Database không có window function |

**GROUP BY hay window function:**

| Câu hỏi | Dùng |
|---|---|
| Mỗi nhóm một dòng | GROUP BY |
| Giữ từng dòng, kèm số liệu nhóm | Window function với PARTITION BY |
| So với dòng trước / sau | LAG / LEAD |
| Luỹ kế, trượt | SUM/AVG OVER với frame |
| Tổng phụ, tổng chung | ROLLUP / GROUPING SETS |

**Cây quyết định nhanh:**

```text
Viết truy vấn báo cáo?
├─ Có JOIN 1-nhiều?             → gộp bảng "nhiều" trước, kiểm tra count(*) so với count(DISTINCT id)
├─ Kết quả mỗi nhóm một dòng?   → GROUP BY; lọc dòng ở WHERE, lọc nhóm ở HAVING; nhiều chỉ số → FILTER/CASE
├─ Cần dòng cụ thể trong nhóm (lớn nhất, mới nhất)? → row_number() + truy vấn con (hoặc DISTINCT ON, LATERAL)
├─ Cần thứ hạng?                → đồng hạng nhảy số: rank; liền số: dense_rank; luôn duy nhất: row_number + khoá phụ
├─ So với lần trước, luỹ kế?    → LAG/LEAD, SUM OVER với frame tường minh
├─ Dữ liệu dạng cây?            → WITH RECURSIVE, chặn độ sâu, index parent_id
└─ Chạy thường xuyên trên bảng lớn? → replica, bảng tổng hợp sẵn hoặc materialized view
```

## 7. Góc phỏng vấn

Câu hỏi SQL ở phỏng vấn backend thường là một bài toán báo cáo cụ thể: "top 3 sản phẩm mỗi danh mục", "khách mua hai lần liên tiếp cách nhau dưới 7 ngày".

:::interview "Lấy đơn hàng lớn nhất của mỗi khách hàng, trả về đầy đủ thông tin đơn."
**Cấu trúc câu trả lời:**

1. Chỉ ra vì sao `GROUP BY customer` với `max(total)` không đủ: lấy được giá trị lớn nhất nhưng không lấy được id và các cột khác của đơn đó; chọn cột ngoài nhóm là lỗi (hoặc trả dòng bất kỳ trên MySQL cấu hình cũ).
2. Dùng `row_number() OVER (PARTITION BY customer ORDER BY total DESC, id)` trong truy vấn con, lọc `rn = 1` ở ngoài, vì window function không lọc được trong `WHERE` cùng cấp.
3. Đồng giá trị: thêm khoá phụ để kết quả ổn định, hoặc `rank()` nếu muốn lấy mọi đơn đồng hạng.
4. Hiệu năng: index `(customer_id, total DESC)`; với ít khách dùng `LATERAL ... LIMIT 1`; PostgreSQL có `DISTINCT ON`.

**Điểm cộng:** phân biệt rõ `row_number`, `rank`, `dense_rank` bằng ví dụ 1,1,3 và 1,1,2.

**Câu trả lời bị trừ điểm:** tải mọi đơn về ứng dụng rồi lọc.
:::

:::interview "WHERE và HAVING khác nhau thế nào? Vì sao tổng doanh thu có thể bị nhân đôi khi JOIN?"
**Trả lời:** WHERE lọc dòng trước khi gộp, không dùng được hàm tổng hợp; HAVING lọc nhóm sau khi gộp. Điều kiện nào đặt được ở WHERE thì đặt ở WHERE để giảm dữ liệu cần gộp. Tổng bị nhân đôi khi JOIN quan hệ 1-nhiều (đơn với dòng sản phẩm): mỗi đơn xuất hiện một lần cho mỗi dòng sản phẩm, nên `sum(o.total)` cộng lặp. Cách sửa là gộp bảng "nhiều" theo `order_id` trước rồi mới nối, hoặc dùng truy vấn con; `sum(DISTINCT total)` sai vì hai đơn khác nhau có thể cùng giá trị.

**Câu trả lời bị trừ điểm:** "dùng DISTINCT là hết trùng".
:::

## Key takeaways

- GROUP BY gộp mỗi nhóm thành một dòng; window function giữ từng dòng và thêm số liệu của cửa sổ.
- Mọi cột trong SELECT phải thuộc khoá nhóm hoặc hàm tổng hợp; đừng tắt ONLY_FULL_GROUP_BY trên MySQL.
- Top-N mỗi nhóm dùng `row_number()` trong truy vấn con kèm khoá phụ duy nhất; `rank` cho 1,1,3, `dense_rank` cho 1,1,2.
- FILTER (hoặc CASE) tính nhiều chỉ số trong một lần quét; ROLLUP thêm tổng phụ và tổng chung.
- JOIN 1-nhiều nhân bản dòng: gộp bảng "nhiều" trước rồi mới nối, không dùng sum(DISTINCT).
- Frame mặc định khi có ORDER BY là RANGE tới dòng hiện tại; viết frame tường minh cho trung bình trượt.
