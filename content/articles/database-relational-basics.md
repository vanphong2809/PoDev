---
id: art-database-relational-basics
slug: database-relational-basics
title: "Mô hình quan hệ và SQL cốt lõi: khoá, ràng buộc, JOIN và chuẩn hoá"
summary: "Database quan hệ tổ chức dữ liệu thế nào, khoá chính, khoá ngoại và ràng buộc bảo vệ dữ liệu ra sao, JOIN và GROUP BY hoạt động thế nào, và khi nào chuẩn hoá hay phi chuẩn hoá."
topic: database
subtopic: "SQL"
level: basic
readTimeMin: 29
tags: [sql, relational, primary-key, foreign-key, constraint, join, normalization]
updatedAt: 2026-11-13
relatedQuestions: [q-database-07, q-database-08, q-database-09]
relatedArticles: [database-query-execution-basics, database-sql-vs-nosql, database-data-types, database-null-semantics, database-schema-design, database-sql-aggregation-window]
---

Gần như mọi hệ thống backend đều lưu dữ liệu quan trọng nhất (đơn hàng, thanh toán, tài khoản) trong một database quan hệ. Phần lớn lỗi dữ liệu khó sửa nhất không đến từ câu SQL phức tạp, mà từ việc thiết kế bảng thiếu ràng buộc: đơn hàng trỏ tới sản phẩm không tồn tại, hai tài khoản cùng email, giá âm. Bài này là nền cho cả lộ trình Database: bảng, khoá, ràng buộc, JOIN và chuẩn hoá.

## 1. Tổng quan: mô hình quan hệ là gì và tại sao cần

Mục này trả lời: database quan hệ tổ chức dữ liệu ra sao, vì sao nó vẫn là lựa chọn mặc định, và ràng buộc giúp gì cho ứng dụng.

### 1.1 Vấn đề cần giải quyết

Phiên bản đầu của **ShopNow** lưu đơn hàng bằng một bảng duy nhất `orders` chứa luôn tên khách, email, địa chỉ và danh sách sản phẩm dạng chuỗi `"SKU-1:2,SKU-7:1"`. Sau ba tháng:

- Khách đổi địa chỉ email, nhưng 40 đơn cũ vẫn mang email cũ; email xác nhận gửi nhầm địa chỉ.
- Muốn biết "sản phẩm nào bán chạy nhất tuần" phải đọc toàn bộ bảng rồi tách chuỗi trong code.
- Một bug trong code tạo ra đơn hàng có `quantity = -3` và đơn trỏ tới sản phẩm đã bị xoá. Không ai phát hiện cho tới khi đối soát cuối tháng lệch tiền.

Vấn đề không nằm ở SQL, mà ở chỗ dữ liệu được lưu **trùng lặp** và **không có quy tắc nào** bảo vệ nó.

### 1.2 Mô hình quan hệ là gì

**Database quan hệ** (relational database) lưu dữ liệu trong các **bảng** (table). Mỗi bảng mô tả một loại thực thể (khách hàng, sản phẩm, đơn hàng), mỗi **dòng** (row) là một thực thể, mỗi **cột** (column) là một thuộc tính có kiểu dữ liệu xác định. Các bảng liên kết với nhau bằng **khoá**: một cột trong bảng này chứa giá trị khoá của bảng kia. Ngôn ngữ để đọc ghi là **SQL**.

Hình dung sổ sách của một cửa hàng được làm cẩn thận: một sổ danh bạ khách hàng (mỗi khách một dòng, có mã khách), một sổ danh mục sản phẩm (có mã sản phẩm), và sổ đơn hàng chỉ ghi **mã khách** và **mã sản phẩm** chứ không chép lại tên và địa chỉ. Khách đổi địa chỉ thì chỉ sửa một chỗ trong danh bạ. Phép so sánh dừng ở chỗ: database còn tự **kiểm tra** mọi lần ghi theo quy tắc bạn đặt (mã sản phẩm phải tồn tại, số lượng phải dương), việc sổ giấy không làm được.

```text
 customers            orders                  order_lines              products
 +----+-------+       +----+-------------+    +----------+------------+ +----+--------+
 | id | email |<------| id | customer_id |<---| order_id | product_id |-->| id | name   |
 +----+-------+       +----+-------------+    | quantity | price_vnd  |  | price_vnd   |
                                              +----------+------------+ +----+--------+
```

### 1.3 Dùng để làm gì

- **Dữ liệu nghiệp vụ cần chính xác**: đơn hàng, thanh toán, tồn kho, tài khoản.
- **Truy vấn linh hoạt**: ghép bảng, lọc, nhóm, thống kê mà không cần biết trước câu hỏi.
- **Bảo vệ dữ liệu bằng ràng buộc**: không có đơn trỏ tới sản phẩm không tồn tại, không có hai tài khoản cùng email.
- **Transaction**: nhiều thay đổi cùng thành công hoặc cùng thất bại (bài Transaction và ACID).

### 1.4 Vì sao chọn database quan hệ (và khi nào không)

| Loại database | Mạnh ở | Yếu ở | Ví dụ |
|---|---|---|---|
| **Quan hệ** | Ràng buộc, JOIN, transaction, truy vấn linh hoạt | Mở rộng ghi theo chiều ngang khó hơn | PostgreSQL, MySQL |
| Document | Lưu cả một "tài liệu" lồng nhau, schema linh hoạt | JOIN và ràng buộc giữa document yếu | MongoDB |
| Key-value | Đọc ghi theo khoá cực nhanh | Gần như không truy vấn được theo thuộc tính khác | Redis, DynamoDB |
| Wide-column | Ghi khối lượng rất lớn, phân tán | Truy vấn phải thiết kế trước theo khoá | Cassandra |

**Khi nào không nên dùng database quan hệ làm kho chính:**

- Dữ liệu chủ yếu là cache tạm, phiên đăng nhập, bộ đếm tốc độ cao: key-value hợp hơn.
- Log sự kiện, metric khối lượng rất lớn chỉ ghi thêm và đọc theo thời gian: hệ thống chuyên dụng (time-series, kho log) rẻ hơn.

Bài SQL vs NoSQL ở nấc sau đi sâu cách chọn.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** không cần; đây là bài đầu tiên của lộ trình Database.

- **Mục 2**: thuật ngữ (khoá chính, khoá ngoại, ràng buộc, JOIN...).
- **Mục 3**: database kiểm tra ràng buộc thế nào; JOIN và GROUP BY xử lý dữ liệu ra sao; chuẩn hoá.
- **Mục 4**: thiết kế lại schema đơn hàng của ShopNow và viết các truy vấn thường gặp.
- **Mục 5–6**: các bẫy hay gặp; khi nào phi chuẩn hoá.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn thiết kế được một schema có ràng buộc đúng, viết được JOIN/GROUP BY và giải thích được vì sao ràng buộc nên nằm ở database.

## 2. Khái niệm nền và thuật ngữ

Các thuật ngữ dưới đây dùng xuyên suốt lộ trình Database.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Primary key (khoá chính)** | Cột (hoặc nhóm cột) định danh duy nhất mỗi dòng, không `NULL` | `orders.id` |
| **Foreign key (khoá ngoại)** | Cột tham chiếu khoá chính của bảng khác; database đảm bảo giá trị tồn tại | `order_lines.product_id` → `products.id` |
| **Constraint (ràng buộc)** | Quy tắc database kiểm tra mỗi lần ghi | `CHECK (quantity > 0)` |
| **`UNIQUE`** | Không cho hai dòng trùng giá trị | `customers.email` |
| **`NOT NULL`** | Cột bắt buộc có giá trị | `orders.customer_id` |
| **JOIN** | Ghép dòng của hai bảng theo điều kiện | Đơn hàng kèm tên khách |
| **Aggregate** | Hàm tổng hợp nhiều dòng thành một giá trị | `SUM`, `COUNT`, `AVG` |
| **Chuẩn hoá (normalization)** | Tổ chức bảng để mỗi thông tin chỉ lưu một nơi | Email chỉ nằm ở `customers` |
| **Phi chuẩn hoá (denormalization)** | Cố ý lưu trùng để đọc nhanh hơn | Lưu `total_vnd` trong `orders` |

**Mô hình tư duy:** schema là **hợp đồng** của dữ liệu. Code ứng dụng có thể có bug, có nhiều phiên bản cùng chạy, có script sửa tay; database là nơi duy nhất **mọi** lần ghi đều phải đi qua. Quy tắc đặt ở đó thì không ai vượt qua được.

## 3. Cơ chế hoạt động

Mục này mô tả database làm gì khi bạn ghi một dòng có ràng buộc, khi bạn ghép bảng, khi gặp `NULL`, và chuẩn hoá giúp tránh điều gì. Ví dụ dùng PostgreSQL; chỗ nào MySQL (InnoDB) khác sẽ ghi rõ.

### 3.1 Database kiểm tra ràng buộc khi ghi

Khi ứng dụng thêm một dòng vào `order_lines`, PostgreSQL thực hiện theo thứ tự (rút gọn):

1. **Dựng dòng mới** từ các giá trị trong câu lệnh, điền `DEFAULT` cho cột không được nhắc tới, ép kiểu (chuỗi `'2'` thành số `2`; ép không được thì báo lỗi `22P02`).
2. **Kiểm tra `NOT NULL` và `CHECK`** trên chính dòng đó. Đây là kiểm tra cục bộ, không cần đọc bảng khác nên rất rẻ. Vi phạm: lỗi `23502` (`not_null_violation`) hoặc `23514` (`check_violation`).
3. **Ghi dòng vào bảng rồi chèn khoá vào từng index.** Với index unique (khoá chính, `UNIQUE`), lúc chèn khoá database kiểm tra xem đã có khoá trùng chưa. Vi phạm: lỗi `23505` (`unique_violation`).
4. **Kiểm tra khoá ngoại.** PostgreSQL cài khoá ngoại bằng trigger hệ thống: với mỗi dòng mới, nó chạy một truy vấn tương đương `SELECT 1 FROM products WHERE id = $1 FOR KEY SHARE`, tức là tra index khoá chính của bảng được tham chiếu **và khoá nhẹ dòng đó** để không ai xoá sản phẩm trong lúc đơn hàng đang được ghi. Mặc định việc kiểm tra chạy ở cuối câu lệnh; khai báo `DEFERRABLE INITIALLY DEFERRED` thì dời tới lúc `COMMIT`. Vi phạm: lỗi `23503` (`foreign_key_violation`).
5. **Vi phạm bất kỳ bước nào:** câu lệnh bị huỷ toàn bộ (kể cả các dòng khác trong cùng câu `INSERT` nhiều dòng). Trong PostgreSQL, transaction đang chạy chuyển sang trạng thái lỗi: mọi câu tiếp theo đều bị từ chối với lỗi `25P02` cho tới khi `ROLLBACK` (hoặc quay về một `SAVEPOINT`).

Sơ đồ dưới đây chạy lại sự cố ở mục 1.1: code có bug gửi mã sản phẩm đã bị xoá. Bấm "Phát" hoặc đi từng bước để xem database chặn lại ở đâu.

```flow
title: Khoá ngoại chặn dòng đơn hàng trỏ tới sản phẩm không tồn tại
actors: OrderService, PostgreSQL
OrderService -> PostgreSQL: INSERT order_lines (product_id = 999) | Một bug khiến ứng dụng gửi mã sản phẩm đã bị xoá khỏi danh mục.
PostgreSQL -> PostgreSQL: CHECK quantity > 0 | Ràng buộc CHECK đạt: số lượng là 2.
PostgreSQL -> PostgreSQL: tra products.id = 999 | Khoá ngoại buộc database tìm giá trị trong index khoá chính của bảng products.
PostgreSQL -x OrderService: ERROR 23503 foreign_key_violation | Không tìm thấy nên câu lệnh bị từ chối; dữ liệu hỏng không bao giờ được ghi.
note: Ứng dụng nhận exception và trả lỗi cho người dùng, thay vì để lại đơn hàng sai cho đối soát cuối tháng phát hiện
```

Mã lỗi chuẩn SQLSTATE (năm ký tự, nhóm `23` là vi phạm toàn vẹn) là thứ ứng dụng nên dựa vào để phân biệt lỗi, không phải nội dung thông báo vốn có thể đổi theo ngôn ngữ cài đặt.

**Hai giao dịch cùng chèn một khoá unique.** An và Bình cùng đăng ký email `a@shopnow.vn` gần như đồng thời. Transaction của An chèn khoá trước nhưng chưa commit. Khi Bình chèn, PostgreSQL thấy một khoá trùng **chưa commit**: nó không thể kết luận ngay, nên Bình **phải chờ** An kết thúc. An commit thì Bình nhận `23505`; An rollback thì Bình chèn thành công. Nhờ vậy ràng buộc unique đúng tuyệt đối dưới tải đồng thời, điều mà kiểm tra "SELECT trước rồi INSERT" trong code không làm được.

**Khoá ngoại kiểm tra cả chiều ngược lại.** Xoá hoặc đổi khoá của một sản phẩm đang được đơn hàng tham chiếu sẽ chạy trigger trên bảng con, tìm các dòng `order_lines` có `product_id` đó, rồi xử lý theo khai báo:

| `ON DELETE` | Hành vi |
|---|---|
| `NO ACTION` (mặc định) | Từ chối nếu còn dòng con; kiểm tra ở cuối câu lệnh, có thể dời tới `COMMIT` nếu ràng buộc deferrable |
| `RESTRICT` | Từ chối ngay, không dời được |
| `CASCADE` | Xoá luôn các dòng con |
| `SET NULL` / `SET DEFAULT` | Đặt cột khoá ngoại của dòng con về `NULL` hoặc giá trị mặc định |

Hệ quả quan trọng: để tìm dòng con, database cần **index trên cột khoá ngoại của bảng con** (`order_lines.product_id`). PostgreSQL **không tự tạo** index này; thiếu nó, mỗi lần xoá một sản phẩm là một lần quét toàn bộ `order_lines`. MySQL InnoDB thì bắt buộc có index trên cột khoá ngoại và tự tạo nếu chưa có.

Khác biệt cần nhớ với MySQL: ràng buộc `CHECK` chỉ thật sự được kiểm tra từ **MySQL 8.0.16**; các phiên bản trước đọc cú pháp nhưng bỏ qua. Với chế độ SQL không strict, MySQL còn có thể tự cắt chuỗi quá dài hoặc đổi giá trị sai kiểu thành giá trị mặc định kèm cảnh báo, thay vì báo lỗi.

### 3.2 JOIN ghép dữ liệu thế nào

`JOIN` tạo ra các dòng kết quả bằng cách ghép mỗi dòng bảng trái với các dòng bảng phải thoả điều kiện. Về mặt **logic**, có thể hình dung database lấy mọi cặp dòng (tích Descartes) rồi giữ cặp thoả điều kiện `ON`; trên thực tế nó dùng các thuật toán nhanh hơn nhiều (nested loop qua index, hash join, merge join; xem bài Thực thi truy vấn). Kết quả phải giống hệt cách hình dung logic.

- **`INNER JOIN`**: chỉ giữ cặp dòng khớp ở cả hai bảng. Đơn hàng không có dòng sản phẩm nào sẽ biến mất khỏi kết quả.
- **`LEFT JOIN`**: giữ **mọi** dòng bảng trái; không có dòng khớp bên phải thì các cột bên phải là `NULL`. Dùng khi muốn "kể cả những dòng chưa có".
- `RIGHT JOIN` ngược lại; `FULL JOIN` giữ cả hai phía.

```text
 customers                 orders
 id=1 An     --------->    id=10 customer_id=1
 id=2 Bình                 (Bình chưa có đơn)

 INNER JOIN: (An, 10)
 LEFT JOIN : (An, 10), (Bình, NULL)
```

Ba hệ quả hay bị bỏ qua:

1. **JOIN nhân dòng.** Quan hệ một-nhiều cho ra một dòng kết quả cho mỗi dòng phía "nhiều". An có 3 đơn thì An xuất hiện 3 lần. Ghép đồng thời hai quan hệ một-nhiều (đơn với `order_lines` và đơn với `payments`) cho ra số dòng bằng **tích** hai bên: đơn có 3 dòng hàng và 2 lần thanh toán thành 6 dòng, nên `SUM(amount)` của thanh toán bị nhân 3. Cách sửa là tổng hợp từng phía trong subquery trước rồi mới ghép.
2. **Điều kiện ở `ON` khác điều kiện ở `WHERE` với `LEFT JOIN`.** `ON` quyết định dòng bên phải nào được ghép; `WHERE` lọc **sau** khi ghép. Đặt `WHERE o.status = 'PAID'` sau `LEFT JOIN orders` sẽ loại các dòng có `o.status` là `NULL`, tức loại luôn khách chưa có đơn: `LEFT JOIN` âm thầm thành `INNER JOIN`. Muốn "mọi khách, kèm đơn đã thanh toán nếu có" thì điều kiện phải nằm trong `ON`.
3. **Khoá ngoại không bắt buộc cho JOIN.** Có thể ghép theo bất kỳ cột nào cùng kiểu. Khoá ngoại chỉ đảm bảo giá trị ghép luôn tồn tại; nó cũng giúp planner ước lượng tốt hơn trong một số trường hợp.

### 3.3 Thứ tự xử lý một câu truy vấn có GROUP BY

Một câu `SELECT` được **viết** theo thứ tự `SELECT ... FROM ... WHERE ... GROUP BY ... HAVING ... ORDER BY`, nhưng được **xử lý** theo thứ tự logic khác:

1. `FROM` và `JOIN`: tạo tập dòng nguồn.
2. `WHERE`: lọc **từng dòng** (chưa có nhóm, không dùng được `SUM`).
3. `GROUP BY`: gom dòng thành nhóm.
4. Hàm tổng hợp (`SUM`, `COUNT`) tính cho mỗi nhóm.
5. `HAVING`: lọc **nhóm** dựa trên kết quả tổng hợp.
6. `SELECT`: tính các cột trả về, đặt bí danh (`AS revenue_vnd`).
7. `DISTINCT`, rồi `ORDER BY`, `LIMIT`/`OFFSET`.

Đây là lý do `WHERE SUM(...) > 1000` báo lỗi: lúc chạy `WHERE` chưa có nhóm nào. Điều kiện trên tổng phải đặt ở `HAVING`. Cũng vì bí danh được đặt ở bước 6 nên `ORDER BY revenue_vnd` dùng được bí danh, còn `WHERE revenue_vnd > 0` thì không. Thứ tự này là thứ tự **ý nghĩa**; planner được phép làm khác (ví dụ đẩy điều kiện của `HAVING` không chứa hàm tổng hợp xuống thành `WHERE`) miễn kết quả không đổi.

Sau `GROUP BY`, mỗi nhóm chỉ còn **một dòng**, nên cột trong `SELECT` phải là cột đã nhóm hoặc nằm trong hàm tổng hợp. Ngoại lệ hợp lệ: nếu nhóm theo khoá chính của một bảng thì được chọn mọi cột khác của bảng đó, vì chúng phụ thuộc hàm vào khoá (PostgreSQL hỗ trợ từ 9.1). MySQL từ 5.7.5 bật mặc định `ONLY_FULL_GROUP_BY` với cùng quy tắc; tắt nó đi thì MySQL trả về một giá trị **bất kỳ** trong nhóm cho cột không hợp lệ, một nguồn bug khó thấy.

Hàm tổng hợp xử lý `NULL` theo quy tắc riêng: `COUNT(*)` đếm mọi dòng, `COUNT(cột)` bỏ qua dòng có cột đó `NULL`; `SUM`, `AVG`, `MIN`, `MAX` bỏ qua `NULL`; `SUM` trên tập rỗng trả về `NULL` chứ không phải 0 (dùng `COALESCE(SUM(...), 0)` khi cần số 0).

### 3.4 Chuẩn hoá

**Chuẩn hoá** là tổ chức bảng sao cho mỗi thông tin chỉ nằm ở một nơi, tránh ba loại lỗi khi cập nhật (sửa một nơi quên nơi khác, không thêm được dữ liệu khi thiếu dữ liệu khác, xoá mất thông tin không mong muốn). Ba dạng chuẩn hay dùng:

| Dạng chuẩn | Yêu cầu | Vi phạm trong ShopNow cũ |
|---|---|---|
| **1NF** | Mỗi ô chứa một giá trị đơn, không danh sách | Cột `"SKU-1:2,SKU-7:1"` |
| **2NF** | 1NF + mọi cột phụ thuộc vào **toàn bộ** khoá chính (khi khoá gồm nhiều cột) | `order_lines(order_id, product_id, product_name)`: tên chỉ phụ thuộc `product_id` |
| **3NF** | 2NF + không cột nào phụ thuộc vào một cột không phải khoá | `orders(customer_id, customer_email)`: email phụ thuộc `customer_id` |

Cách nhớ: mỗi cột phải phụ thuộc vào "khoá, toàn bộ khoá, và không gì khác ngoài khoá".

Quy trình tách bảng từ bảng `orders_raw` cũ của ShopNow (mỗi dòng một đơn, kèm email khách và chuỗi sản phẩm) diễn ra như sau:

1. **Lên 1NF:** tách chuỗi `"SKU-1:2,SKU-7:1"` thành nhiều dòng `(order_id, sku, quantity)`. Khoá của bảng mới là `(order_id, sku)`.
2. **Lên 2NF:** trong bảng dòng hàng, `product_name` chỉ phụ thuộc `sku` (một phần khoá), nên chuyển sang bảng `products(sku, name)`.
3. **Lên 3NF:** trong `orders`, `customer_email` phụ thuộc `customer_id` chứ không phụ thuộc mã đơn, nên chuyển sang `customers(id, email)`.
4. **Nối lại bằng khoá ngoại** để database đảm bảo các mảnh tách ra vẫn khớp nhau.

Có những dạng chuẩn cao hơn (BCNF, 4NF) xử lý các trường hợp hiếm hơn; với hệ thống nghiệp vụ thông thường, 3NF là đích thực tế. Chuẩn hoá cũng **không** bắt buộc tách mọi cột trùng lặp bề ngoài: giá lúc mua trong dòng hàng là một sự thật khác giá hiện tại của sản phẩm, nên lưu riêng là đúng chuẩn (mục 4.1).

### 3.5 NULL và logic ba giá trị

`NULL` nghĩa là "không biết" hoặc "không có", không phải chuỗi rỗng hay số 0. Mọi phép so sánh với `NULL` cho kết quả thứ ba là **UNKNOWN**, không phải `TRUE` hay `FALSE`:

1. `NULL = NULL` cho UNKNOWN; muốn kiểm tra phải dùng `IS NULL` hoặc `IS NOT DISTINCT FROM`.
2. `WHERE` chỉ giữ dòng có điều kiện là `TRUE`; dòng cho UNKNOWN bị loại như `FALSE`. Vì vậy `WHERE phone <> '0900'` **không** trả về khách chưa có số điện thoại.
3. `NOT IN` với danh sách chứa `NULL` không trả về dòng nào: `id NOT IN (1, NULL)` tương đương `id <> 1 AND id <> NULL`, vế sau luôn UNKNOWN. Dùng `NOT EXISTS` an toàn hơn.
4. `CHECK` thì ngược lại: chỉ từ chối khi điều kiện là `FALSE`, nên `CHECK (quantity > 0)` vẫn cho phép `quantity` là `NULL`. Muốn cấm phải thêm `NOT NULL`.
5. `UNIQUE` coi các `NULL` là khác nhau: nhiều khách cùng `phone IS NULL` không vi phạm. PostgreSQL 15 thêm `UNIQUE NULLS NOT DISTINCT` cho trường hợp muốn tối đa một `NULL`.

Hệ quả thực tế: cột nào nghiệp vụ luôn có giá trị thì khai báo `NOT NULL` ngay từ đầu; điều này vừa chặn dữ liệu thiếu, vừa tránh cả nhóm bug truy vấn ở trên.

## 4. Sử dụng trong thực tế

Phần này thiết kế lại schema đơn hàng của ShopNow, viết các truy vấn thường gặp, xử lý lỗi ràng buộc từ phía Java, và thêm ràng buộc vào một bảng đã có dữ liệu.

### 4.1 Schema có ràng buộc

Đoạn SQL dưới đây tạo bốn bảng chuẩn hoá tới 3NF. Để ý mỗi ràng buộc tương ứng một lỗi ở mục 1.1.

```sql
CREATE TABLE customers (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email      text NOT NULL UNIQUE,                       -- không có hai tài khoản cùng email
    full_name  text NOT NULL
);

CREATE TABLE products (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sku        text NOT NULL UNIQUE,
    name       text NOT NULL,
    price_vnd  bigint NOT NULL CHECK (price_vnd >= 0)      -- giá không âm
);

CREATE TABLE orders (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id bigint NOT NULL REFERENCES customers(id),  -- khoá ngoại
    status      text NOT NULL DEFAULT 'NEW'
                CHECK (status IN ('NEW', 'PAID', 'SHIPPED', 'CANCELLED')),
    created_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE order_lines (
    order_id    bigint NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    product_id  bigint NOT NULL REFERENCES products(id),
    quantity    int    NOT NULL CHECK (quantity > 0),       -- không còn quantity = -3
    price_vnd   bigint NOT NULL CHECK (price_vnd >= 0),     -- giá tại thời điểm mua
    PRIMARY KEY (order_id, product_id)
);

-- PostgreSQL không tự tạo index cho cột khoá ngoại phía bảng con
CREATE INDEX idx_orders_customer_id       ON orders (customer_id);
CREATE INDEX idx_order_lines_product_id   ON order_lines (product_id);
```

Các quyết định trong đoạn trên:

- **`order_lines.price_vnd` là lưu có chủ đích** giá tại thời điểm mua, không phải trùng lặp: giá sản phẩm thay đổi sau này không được làm đổi giá trị đơn cũ.
- **`ON DELETE CASCADE`** chỉ đặt ở `order_lines → orders`: dòng hàng không có ý nghĩa khi đơn biến mất. Ở `order_lines → products` để mặc định (`NO ACTION`): xoá sản phẩm đã có người mua bị chặn; ngừng bán thì dùng cột trạng thái thay vì xoá.
- **`GENERATED ALWAYS AS IDENTITY`** là cách chuẩn SQL để sinh khoá tự tăng (PostgreSQL 10+), thay cho `bigserial`. `ALWAYS` chặn ứng dụng tự chèn giá trị id, tránh lệch với sequence.
- **Tiền lưu bằng `bigint` theo đồng**, không dùng `float`/`double` vì sai số nhị phân. Với tiền có phần lẻ (USD) dùng `numeric(12,2)`.
- **`timestamptz`** lưu thời điểm tuyệt đối (quy về UTC), hiển thị theo múi giờ của phiên; tránh `timestamp` không múi giờ cho thời điểm xảy ra sự kiện.
- **Trạng thái dùng `CHECK ... IN (...)`**: thêm trạng thái mới chỉ cần đổi ràng buộc. `ENUM` của PostgreSQL cũng được, nhưng khó xoá hoặc đổi tên giá trị.
- **Index cho cột khoá ngoại** (`customer_id`, `product_id`) phục vụ cả JOIN lẫn việc kiểm tra khi xoá ở bảng cha (mục 3.1). Khoá chính `(order_id, product_id)` đã có index với `order_id` đứng đầu nên không cần index riêng cho `order_id`.

**Kiểm chứng ràng buộc hoạt động** bằng các câu lệnh cố tình sai; mỗi câu phải báo đúng mã lỗi:

```sql
INSERT INTO order_lines VALUES (1, 999, 2, 100000);   -- 23503: sản phẩm 999 không tồn tại
INSERT INTO order_lines VALUES (1, 1, -3, 100000);    -- 23514: vi phạm CHECK quantity > 0
INSERT INTO customers (email, full_name)
VALUES ('an@shopnow.vn', 'An'), ('an@shopnow.vn', 'An 2');  -- 23505: trùng email
DELETE FROM products WHERE id = 1;                    -- 23503: còn dòng hàng tham chiếu
```

Đưa các câu này vào test tích hợp (Testcontainers với PostgreSQL thật) để ràng buộc không bị ai đó vô tình xoá trong một migration sau.

### 4.2 JOIN và LEFT JOIN

Đơn hàng kèm tên khách và từng dòng sản phẩm (chỉ những đơn có dòng):

```sql
SELECT o.id, c.full_name, p.name, l.quantity, l.price_vnd
FROM orders o
JOIN customers   c ON c.id = o.customer_id
JOIN order_lines l ON l.order_id = o.id
JOIN products    p ON p.id = l.product_id
WHERE o.created_at >= now() - interval '7 days';
```

Khách hàng chưa từng đặt đơn (dùng `LEFT JOIN` rồi lọc phía phải `NULL`):

```sql
SELECT c.id, c.email
FROM customers c
LEFT JOIN orders o ON o.customer_id = c.id
WHERE o.id IS NULL;
```

Với `INNER JOIN`, câu này sẽ không bao giờ trả về dòng nào, vì khách chưa có đơn đã bị loại ngay từ bước ghép. Cách viết tương đương, thường dễ đọc hơn và an toàn với `NULL`, là `NOT EXISTS`:

```sql
SELECT c.id, c.email
FROM customers c
WHERE NOT EXISTS (SELECT 1 FROM orders o WHERE o.customer_id = c.id);
```

**Mọi khách kèm số đơn đã thanh toán trong tháng, kể cả khách có 0 đơn.** Điều kiện trên bảng phải nằm trong `ON` (mục 3.2); đặt ở `WHERE` sẽ làm mất các khách có 0 đơn:

```sql
SELECT c.id, c.email, COUNT(o.id) AS paid_orders     -- COUNT(o.id) bỏ qua NULL nên khách không có đơn được 0
FROM customers c
LEFT JOIN orders o
       ON o.customer_id = c.id
      AND o.status = 'PAID'
      AND o.created_at >= date_trunc('month', now())
GROUP BY c.id, c.email;
```

Dùng `COUNT(*)` ở đây sẽ sai: khách không có đơn vẫn có một dòng (với cột bên phải `NULL`) nên được đếm là 1.

**Tổng tiền hàng và tổng đã thanh toán của mỗi đơn** khi có hai quan hệ một-nhiều: tổng hợp từng phía trước để tránh nhân dòng.

```sql
SELECT o.id, l.goods_vnd, COALESCE(p.paid_vnd, 0) AS paid_vnd
FROM orders o
JOIN (SELECT order_id, SUM(quantity * price_vnd) AS goods_vnd
      FROM order_lines GROUP BY order_id) l ON l.order_id = o.id
LEFT JOIN (SELECT order_id, SUM(amount_vnd) AS paid_vnd
           FROM payments GROUP BY order_id) p ON p.order_id = o.id;
```

### 4.3 GROUP BY và HAVING

Sản phẩm bán chạy nhất tuần, chỉ lấy sản phẩm có doanh thu trên 10 triệu đồng:

```sql
SELECT p.sku, p.name,
       SUM(l.quantity)               AS units,
       SUM(l.quantity * l.price_vnd) AS revenue_vnd
FROM order_lines l
JOIN orders   o ON o.id = l.order_id
JOIN products p ON p.id = l.product_id
WHERE o.status = 'PAID'                                    -- lọc dòng trước khi nhóm
  AND o.created_at >= date_trunc('week', now())
GROUP BY p.sku, p.name
HAVING SUM(l.quantity * l.price_vnd) > 10000000            -- lọc nhóm sau khi tổng hợp
ORDER BY revenue_vnd DESC
LIMIT 10;
```

Câu hỏi "sản phẩm nào bán chạy nhất" từng phải tách chuỗi trong code giờ là một câu SQL. Hai điểm trong câu: điều kiện `status`, `created_at` đặt ở `WHERE` để loại dòng **trước** khi nhóm (ít dữ liệu phải tổng hợp hơn); `ORDER BY revenue_vnd` dùng được bí danh vì được xử lý sau `SELECT`. `date_trunc('week', ...)` lấy đầu tuần theo chuẩn ISO (thứ Hai) và theo múi giờ của phiên, nên phiên làm báo cáo cần `SET TIME ZONE 'Asia/Ho_Chi_Minh'` để "tuần này" là tuần theo giờ Việt Nam.

### 4.4 Xử lý lỗi ràng buộc trong ứng dụng Java

Ràng buộc ở database là lớp bảo vệ cuối; ứng dụng vẫn cần biến lỗi của nó thành phản hồi có nghĩa cho người dùng. Spring dịch mã SQLSTATE thành exception riêng: `23505` thành `DuplicateKeyException`, các lỗi toàn vẹn khác thành `DataIntegrityViolationException` (lớp cha của `DuplicateKeyException`).

```java
@Service
public class CustomerService {

    private final CustomerRepository customers;

    public CustomerService(CustomerRepository customers) {
        this.customers = customers;
    }

    @Transactional
    public Customer register(String email, String fullName) {
        try {
            // saveAndFlush đẩy INSERT xuống database ngay, để lỗi xuất hiện trong khối try này
            return customers.saveAndFlush(new Customer(email, fullName));
        } catch (DataIntegrityViolationException e) {
            throw new EmailAlreadyUsedException(email, e);   // controller ánh xạ thành HTTP 409
        }
    }
}
```

Các điểm cần đúng:

1. **Với JPA, lỗi xuất hiện lúc flush**, thường là lúc commit sau khi method đã trả về, nằm ngoài mọi khối `try` trong method. `saveAndFlush` (hoặc `entityManager.flush()`) buộc lỗi xuất hiện đúng chỗ bắt.
2. **Không kiểm tra trước bằng `existsByEmail` rồi mới lưu** như cách duy nhất: hai request đồng thời đều thấy "chưa có" (mục 3.1). Có thể kiểm tra trước để trả thông báo thân thiện, nhưng vẫn phải bắt lỗi unique.
3. **Sau lỗi, transaction đã hỏng** (mục 3.1 bước 5). Không thử câu lệnh khác trong cùng transaction; để transaction rollback rồi xử lý ở tầng trên.
4. **Phân biệt ràng buộc nào bị vi phạm** khi một bảng có nhiều `UNIQUE`: đặt tên ràng buộc rõ ràng (`CONSTRAINT uq_customers_email UNIQUE (email)`) và đọc tên đó từ exception gốc (với driver PostgreSQL: `PSQLException.getServerErrorMessage().getConstraint()`).

### 4.5 Thêm ràng buộc vào bảng đang có dữ liệu

Bảng `orders` cũ của ShopNow đã có dữ liệu bẩn. Thêm ràng buộc trực tiếp sẽ thất bại (nếu có dòng vi phạm) hoặc khoá bảng lâu trong lúc quét. Quy trình an toàn:

1. **Tìm dòng vi phạm trước** để biết cần dọn bao nhiêu:

```sql
SELECT count(*) FROM order_lines WHERE quantity <= 0;
SELECT count(*) FROM order_lines l
WHERE NOT EXISTS (SELECT 1 FROM products p WHERE p.id = l.product_id);
```

2. **Dọn dữ liệu** theo quyết định nghiệp vụ (sửa, chuyển sang bảng lưu trữ, hoặc xoá) và ghi lại đã làm gì.
3. **Thêm ràng buộc ở dạng `NOT VALID`**: database bắt đầu kiểm tra mọi dòng ghi mới ngay lập tức nhưng chưa quét dữ liệu cũ, nên câu lệnh chạy rất nhanh.
4. **`VALIDATE CONSTRAINT`** quét dữ liệu cũ với mức khoá nhẹ hơn, không chặn đọc ghi thông thường.

```sql
ALTER TABLE order_lines
  ADD CONSTRAINT chk_order_lines_quantity CHECK (quantity > 0) NOT VALID;
ALTER TABLE order_lines VALIDATE CONSTRAINT chk_order_lines_quantity;
```

Cách làm này với bảng hàng trăm triệu dòng, kèm `lock_timeout` và các bước cho khoá ngoại, được trình bày đầy đủ trong bài Migration không downtime.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều không báo lỗi ngay, chỉ làm dữ liệu sai dần.

### 5.1 Chỉ kiểm tra trong code, không có ràng buộc ở database

- **Triệu chứng:** dữ liệu sai xuất hiện dù code "đã kiểm tra": email trùng, đơn trỏ tới sản phẩm đã xoá.
- **Nguyên nhân:** hai request đồng thời cùng qua bước kiểm tra trong code; script sửa dữ liệu tay; phiên bản ứng dụng cũ vẫn chạy.
- **Cách phát hiện:** truy vấn đối soát (`SELECT email, count(*) FROM customers GROUP BY email HAVING count(*) > 1`).
- **Cách sửa:** đặt `UNIQUE`, `FOREIGN KEY`, `CHECK`, `NOT NULL` ở database; code vẫn kiểm tra để báo lỗi thân thiện, database là lớp bảo vệ cuối cùng.

### 5.2 `LEFT JOIN` bị biến thành `INNER JOIN`

- **Triệu chứng:** báo cáo "mọi khách hàng kèm số đơn" thiếu những khách chưa có đơn.
- **Nguyên nhân:** điều kiện trên bảng bên phải đặt trong `WHERE` (`WHERE o.status = 'PAID'`) loại mất các dòng `NULL`.
- **Cách sửa:** đặt điều kiện vào `ON`: `LEFT JOIN orders o ON o.customer_id = c.id AND o.status = 'PAID'`.

### 5.3 So sánh với `NULL` bằng `=`

- **Triệu chứng:** `WHERE discount = NULL` không trả về dòng nào.
- **Nguyên nhân:** mọi phép so sánh với `NULL` cho kết quả "không xác định", không phải `true`.
- **Cách sửa:** `IS NULL`, `IS NOT NULL`, `IS DISTINCT FROM`.

:::pitfall Lưu danh sách trong một cột
Lưu `"SKU-1:2,SKU-7:1"` hay mảng ID trong một cột text để "đỡ phải tạo bảng" khiến không đặt được khoá ngoại, không có index, không thống kê được bằng SQL. Quan hệ nhiều–nhiều luôn cần một bảng nối như `order_lines`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Chuẩn hoá giảm trùng lặp nhưng tăng số JOIN khi đọc. **Phi chuẩn hoá có chủ đích** chấp nhận lưu trùng để đọc nhanh, đổi lại phải tự giữ nhất quán.

| Tình huống | Gợi ý |
|---|---|
| Dữ liệu nghiệp vụ được ghi thường xuyên | Chuẩn hoá tới 3NF |
| Giá trị lịch sử phải giữ nguyên (giá lúc mua, địa chỉ giao lúc đặt) | Lưu bản sao có chủ đích, đó không phải trùng lặp |
| Màn hình đọc rất nhiều cần tổng (`orders.total_vnd`) | Phi chuẩn hoá, cập nhật trong cùng transaction với dòng đơn |
| Báo cáo phân tích trên dữ liệu lớn | Bảng tổng hợp riêng hoặc kho dữ liệu phân tích |

**Ràng buộc ở database hay ở code:**

| | Database | Code |
|---|---|---|
| Không thể bị vượt qua | Có | Không (bug, script tay, phiên bản cũ) |
| Đúng khi có request đồng thời | Có | Thường không (kiểm tra rồi ghi có khoảng hở) |
| Thông báo lỗi thân thiện | Không | Có |
| Kết luận | Lớp bảo vệ cuối cùng | Lớp kiểm tra đầu tiên |

## 7. Góc phỏng vấn

Câu hỏi SQL cơ bản thường đi kèm một tình huống nhỏ để xem bạn hiểu hệ quả.

:::interview "Vì sao nên đặt ràng buộc ở database thay vì chỉ kiểm tra trong code?"
Nêu: database là nơi mọi lần ghi đều đi qua, gồm bug, script sửa tay, nhiều phiên bản ứng dụng; kiểm tra trong code có khoảng hở khi hai request đồng thời (cả hai cùng thấy email chưa tồn tại rồi cùng chèn). `UNIQUE`, `FOREIGN KEY`, `CHECK`, `NOT NULL` chặn ngay ở nguồn. Code vẫn kiểm tra để báo lỗi thân thiện. Điểm cộng: nói ràng buộc unique cần index và khoá ngoại nên có index ở cột tham chiếu.
:::

:::interview "INNER JOIN khác LEFT JOIN thế nào? WHERE khác HAVING ra sao?"
`INNER JOIN` chỉ giữ cặp dòng khớp; `LEFT JOIN` giữ mọi dòng bảng trái, phía phải thiếu thì `NULL`. `WHERE` lọc dòng trước `GROUP BY`, `HAVING` lọc nhóm sau khi tổng hợp. Điểm cộng: chỉ ra bẫy điều kiện trên bảng phải đặt trong `WHERE` làm `LEFT JOIN` thành `INNER JOIN`.
:::

## Key takeaways

- Database quan hệ lưu dữ liệu trong bảng liên kết bằng khoá; mỗi thông tin nên chỉ nằm ở một nơi.
- Ràng buộc (`PRIMARY KEY`, `FOREIGN KEY`, `UNIQUE`, `CHECK`, `NOT NULL`) là lớp bảo vệ cuối cùng mọi lần ghi phải qua.
- `INNER JOIN` giữ cặp khớp, `LEFT JOIN` giữ mọi dòng bảng trái; điều kiện bảng phải đặt trong `ON`.
- `WHERE` lọc dòng trước khi nhóm, `HAVING` lọc nhóm sau khi tổng hợp.
- Chuẩn hoá tới 3NF cho dữ liệu nghiệp vụ; phi chuẩn hoá có chủ đích khi cần đọc nhanh hoặc giữ giá trị lịch sử.
