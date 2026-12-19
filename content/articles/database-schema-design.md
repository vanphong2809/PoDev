---
id: art-database-schema-design
slug: database-schema-design
title: "Thiết kế schema cơ bản: khoá, quan hệ, chuẩn hoá và ràng buộc"
summary: "Chuyển yêu cầu nghiệp vụ thành bảng chuẩn thực chiến: thiết kế quan hệ 1-1/1-N/N-N qua bảng nối, surrogate vs natural key, chuẩn hoá 3NF vs snapshot và phi chuẩn hoá, ràng buộc CHECK/UNIQUE/FK, xoá mềm và index cho FK."
topic: database
subtopic: "Data modeling"
level: basic
readTimeMin: 33
tags: [database, schema-design, normalization, foreign-key, constraints, postgresql]
updatedAt: 2026-12-19
relatedQuestions: [q-database-41, q-database-42]
relatedArticles: [database-relational-basics, database-data-types, database-index-basics, database-zero-downtime-migration]
---

Code Java có thể được refactor hoặc viết lại mỗi hai ba năm, nhưng bảng `orders` bạn tạo hôm nay thường sống cùng công ty suốt một thập kỷ. Một schema tốt làm cho dữ liệu sai **không thể** chui vào ổ đĩa, truy vấn hàng ngày gọn nhẹ và lịch sử hoá đơn luôn đúng bất chấp giá sản phẩm thay đổi về sau. Ngược lại, một schema thiết kế vội sẽ buộc hàng chục service Java phải tự nhớ những quy tắc lẽ ra database hoàn toàn có thể tự bảo vệ.

*(Đã rành quan hệ 1-N và 3NF? Bạn có thể lướt nhanh Mục 1–2 rồi tập trung vào Mục 2.3 về cú sốc thiếu index FK trên PostgreSQL, Mục 3.2 về phân biệt ảnh chụp với phi chuẩn hoá, Mục 4.2 về bẫy xoá mềm với `UNIQUE`, và Mục 5 để lấy bộ test CI kiểm tra schema tự động.)*

## 1. Tổng quan: thiết kế schema là gì và cái giá khi làm vội

Mục này đặt ra 7 sự cố điển hình từ một thiết kế bảng rộng thiếu suy xét và chốt mô hình tư duy nền tảng trước khi vẽ bảng và đặt ràng buộc.

### 1.1 Bảy sự cố thật khi dựng bảng vội tại ShopNow

Phiên bản đầu của **ShopNow** dựng nhanh với vài bảng "rộng" cho kịp deadline ra mắt. Sau hai năm chạy production, đội backend lần lượt phải đi dọn 7 hệ quả nặng nề:

- **Đổi địa chỉ khách làm biến dạng hoá đơn cũ:** Bảng `orders` không lưu địa chỉ giao mà đọc qua `customer_id → customers.address`. Khi khách chuyển nhà, in lại hoá đơn năm ngoái lại ra địa chỉ mới.
- **Tăng giá sản phẩm làm nhảy doanh thu năm trước:** Báo cáo tính doanh thu bằng `order_items.qty × products.price` hiện tại, khiến mỗi đợt điều chỉnh giá là sổ sách quá khứ lệch sạch.
- **Tên danh mục hiển thị hai nơi khác nhau:** Cột `category_name` bị chép thẳng vào từng dòng `products`; đổi tên ở một nhóm sản phẩm nhưng sót nhóm khác.
- **Dòng đơn hàng mồ côi:** Không khai báo `FOREIGN KEY`; một script dọn dữ liệu xoá nhầm vài đơn test nhưng bỏ lại hàng loạt `order_items` trỏ vào khoảng không.
- **Xoá khách hàng treo 7 giây và giữ khoá lâu:** Đã bổ sung khoá ngoại nhưng quên tạo index trên cột FK ở bảng con `orders`.
- **Khách xoá tài khoản không đăng ký lại được:** Dùng xoá mềm (`deleted_at`) nhưng ràng buộc `UNIQUE(email)` vẫn tính cả các dòng đã xoá.
- **Tìm sản phẩm theo tag vừa chậm vừa khớp nhầm:** Cột `tags = 'sale,new,hot'` buộc truy vấn dùng `LIKE '%sale%'` — quét sạch cả bảng và lôi luôn các sản phẩm mang tag `'wholesale'`.

### 1.2 Quy trình thiết kế và mô hình tư duy "mỗi sự thật một chỗ"

**Thiết kế schema** là bước dịch bài toán nghiệp vụ sang tập hợp **bảng, cột, khoá và ràng buộc** đi theo chuỗi:

```text
Yêu cầu nghiệp vụ -> Thực thể & Quan hệ -> Bảng, Cột, Khoá
                                                |
Vận hành & Migrate <- Index & Kiểm chứng <- Ràng buộc (FK/CHECK/UQ)
```

Sai ở bước đặt thực thể và chọn quan hệ là loại sai đắt giá nhất vì mọi API, report và migration về sau đều xây chồng lên nó. Trước khi gõ bất kỳ dòng `CREATE TABLE` nào, hãy giữ đúng **mô hình tư duy 3 loại sự thật**:

```text
1. Sự thật HIỆN TẠI (email khách, tên danh mục)
   --> Lưu ĐÚNG 1 CHỖ (3NF), các bảng khác tham chiếu bằng FK.

2. Sự thật LỊCH SỬ tại thời điểm giao dịch (giá lúc mua, địa chỉ giao)
   --> Chép thành ẢNH CHỤP (snapshot) vào đơn; KHÔNG cập nhật lại.

3. Số liệu DẪN XUẤT để đọc nhanh (orders.total_vnd, orders_count)
   --> Phi chuẩn hoá có chủ đích, BẮT BUỘC đi kèm đồng bộ + đối soát.
```

## 2. Thiết kế quan hệ (1-1, 1-N, N-N) và chọn Khoá

Mục này giải phẫu cách ánh xạ ba kiểu quan hệ cơ bản thành bảng vật lý có dữ liệu mẫu, lý do chọn surrogate key đi kèm `UNIQUE` trên natural key, và cái giá khổng lồ khi quên index cho khoá ngoại trên PostgreSQL.

### 2.1 Mô hình 1-1, 1-N và bảng nối N-N bằng dữ liệu thật

Hãy quan sát chính xác cách 3 loại quan hệ được bố trí cột khoá chính (PK) và khoá ngoại (FK):

```text
(A) QUAN HỆ 1-1: 1 khách có tối đa 1 hồ sơ thuế (PK kiêm FK)
[customers]                     [customer_tax_profiles]
+----+----------+               +-------------+------------+
| id | email    | <-------------| customer_id | tax_code   |
+----+----------+  (1 -- 0..1)  +-------------+------------+
| 42 | an@x.vn  |               |          42 | 0109887766 |
+----+----------+               +-------------+------------+

(B) QUAN HỆ 1-N: 1 khách có nhiều đơn (FK luôn đặt ở phía NHIỀU)
[customers]                     [orders]
+----+----------+               +------+-------------+--------+
| id | email    | <----+        | id   | customer_id | status |
+----+----------+      | (1--N) +------+-------------+--------+
| 42 | an@x.vn  |      +--------| 1001 |          42 | PAID   |
+----+----------+      +--------| 1002 |          42 | PLACED |
                                +------+-------------+--------+

(C) QUAN HỆ N-N: Sản phẩm <-> Tag (BẮT BUỘC dùng bảng nối)
[products]        [product_tags] (PK ghép)      [tags]
+----+-------+    +------------+--------+       +----+------+
| id | name  |    | product_id | tag_id |       | id | name |
+----+-------+    +------------+--------+       +----+------+
| 10 | Áo S  |<---|         10 |      1 |------>|  1 | sale |
| 11 | Quần  |<---|         10 |      2 |------>|  2 | new  |
+----+-------+    |         11 |      1 |       +----+------+
                  +------------+--------+
```

Cách áp dụng từng loại trong thực tế:

- **Quan hệ một-nhiều (1-N):** Phổ biến nhất. Nguyên tắc bất biến là **đặt cột FK ở bảng phía "nhiều"** (`orders.customer_id REFERENCES customers(id)`).
- **Quan hệ nhiều-nhiều (N-N):** Không thể đặt FK ở bất kỳ bảng đơn lẻ nào; bắt buộc tách ra một **bảng nối** (*junction table*) như `product_tags(product_id, tag_id)` với khoá chính ghép `PRIMARY KEY (product_id, tag_id)` để vừa định danh vừa chặn gắn trùng một tag lên cùng sản phẩm, kèm thêm một index phụ trên `(tag_id)` để tra ngược "tất cả sản phẩm có tag `sale`". Khi mối quan hệ bản thân nó có thêm thuộc tính riêng (số lượng, giá lúc mua), bảng nối trở thành thực thể giao dịch thực thụ — chính là `order_items` nối `orders` và `products`! *(Lưu ý: PostgreSQL có hỗ trợ cột mảng `text[]` kèm GIN index nếu tag chỉ là nhãn phẳng đơn giản không có thuộc tính riêng; nhưng khi cần quản lý tên hiển thị, slug hay đếm sản phẩm theo tag thì bảng nối vẫn chuẩn và dễ bảo trì hơn).*
- **Quan hệ một-một (1-1):** Dùng chính PK của bảng phụ làm FK trỏ về bảng chính (`customer_id BIGINT PRIMARY KEY REFERENCES customers(id)`), hoặc đặt FK kèm `UNIQUE`. Đừng tách 1-1 tràn lan; chỉ tách khi phần cột đó **quá lớn/ít đọc** (tránh làm nặng bảng chính), **nhạy cảm cần phân quyền riêng** (hồ sơ thuế, CCCD), hoặc **rất thưa** (chỉ 5% khách hàng doanh nghiệp mới có).

### 2.2 Surrogate Key vs Natural Key: vì sao vẫn phải giữ `UNIQUE`

Khi chọn khoá chính cho một bảng như `products` hay `customers`, bạn luôn đứng trước hai lựa chọn: **khoá tự nhiên** (*natural key* — thuộc tính có nghĩa nghiệp vụ như `email`, `sku`, số CCCD) hoặc **khoá thay thế** (*surrogate key* — mã vô nghĩa do hệ thống sinh như `BIGINT GENERATED ALWAYS AS IDENTITY` hay `UUIDv7`).

| Tiêu chí | Surrogate Key (`bigint identity`) | Natural Key (`email`, `sku`) |
|---|---|---|
| Tính bất biến | Không bao giờ thay đổi suốt đời dòng | Có thể đổi (khách đổi email, đổi quy chuẩn mã SKU) |
| Kích thước ở bảng con & Index | Cố định **8 byte**, cực gọn | Thường là chuỗi 20–50 byte, phình mọi bảng con và index |
| Chi phí khi giá trị nghiệp vụ đổi | `UPDATE` đúng 1 dòng ở bảng gốc | Phải `ON UPDATE CASCADE` lan sang hàng triệu dòng bảng con |
| Chống trùng lặp nghiệp vụ | **Không** (tự tăng luôn sinh số mới) | Có (vì bản thân là PK) |

**Công thức chuẩn cho hầu hết bảng nghiệp vụ:** Dùng **Surrogate Key (`bigint identity`) làm `PRIMARY KEY`**, đồng thời **bắt buộc đặt ràng buộc `UNIQUE` lên Natural Key (`sku`, `email`)**. Riêng các bảng nối thuần như `product_tags` thì dùng luôn **khoá chính ghép** `(product_id, tag_id)`.

:::pitfall Surrogate Key không hề chống được trùng lặp nghiệp vụ
Có `id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY` không ngăn được người dùng bấm "Lưu" hai lần tạo ra hai dòng sản phẩm giống hệt nhau về `sku`, hoặc hai tài khoản trùng `email`. Luôn khai báo `UNIQUE` cho khoá tự nhiên; kiểm tra "đã tồn tại chưa" trong Java không chịu nổi hai request đến cùng lúc.
:::

### 2.3 Khoá ngoại, hành vi `ON DELETE` và cú sốc thiếu Index trên PostgreSQL

Khoá ngoại kiểm tra toàn vẹn ở **cả hai chiều**:
1. **Chiều ghi bảng con:** Khi `INSERT`/`UPDATE` vào `orders`, database tra index PK của `customers` (luôn có sẵn) để đảm bảo `customer_id` tồn tại.
2. **Chiều xoá/sửa bảng cha:** Khi `DELETE FROM customers WHERE id = 42`, PostgreSQL chạy trigger nội bộ quay sang hỏi bảng con `orders`: *"Còn đơn nào trỏ tới khách 42 không?"* Nếu còn, nó xử lý theo tuỳ chọn `ON DELETE`:

| Tuỳ chọn `ON DELETE` | Hành vi khi xoá dòng cha | Khi nào dùng |
|---|---|---|
| `NO ACTION` / `RESTRICT` *(mặc định)* | Từ chối lệnh xoá nếu vẫn còn dòng con | Dữ liệu độc lập, quan trọng (`customers`, `products`) |
| `CASCADE` | Tự động xoá sạch mọi dòng con liên quan | Con chỉ là một phần của cha (`order_items` theo `orders`, `product_tags` theo `products`) |
| `SET NULL` | Gán cột FK ở bảng con thành `NULL` | Tham chiếu tuỳ chọn (`assigned_staff_id` khi nhân viên nghỉ việc) |

Hết sức cẩn thận với `ON DELETE CASCADE`: nếu nối chuỗi `CASCADE` qua nhiều tầng (`customers → orders → order_items → payments`), một lệnh xoá nhầm một khách hàng có thể quét sạch cả lịch sử tài chính.

Và đây là **cú sốc hiệu năng kinh điển trên PostgreSQL**: khác với MySQL InnoDB tự tạo index cho mọi cột FK, PostgreSQL **không tự tạo index cho cột khoá ngoại ở bảng con**. Sơ đồ luồng dưới đây và số đo thực tế trên PostgreSQL 17 (bảng con `ord` 1 triệu dòng, xoá 200 khách hàng không có đơn nào) cho thấy hậu quả ngay lập tức:

```flow
title: Luồng DELETE khách hàng kích hoạt kiểm tra FK trên bảng orders (1 triệu dòng)
actors: App, PostgreSQL, Bảng customers, Bảng orders
App -> PostgreSQL: DELETE FROM customers WHERE id = 42
PostgreSQL -> Bảng customers: Tra PK và đánh dấu xoá khách id = 42
PostgreSQL -> Bảng orders: Kiểm tra còn đơn nào có customer_id = 42 không? | Trigger FK chạy cho TỪNG dòng cha bị xoá.
Bảng orders --> PostgreSQL: Không có index -> Seq Scan cả 1 triệu dòng! | Mất ~36 ms/khách; xoá 200 khách mất 7.248 ms và giữ lock.
Bảng orders --> PostgreSQL: Có index (customer_id) -> Index Scan tức thì | Xoá 200 khách chỉ tốn đúng 2 ms (nhanh hơn 3.600 lần!).
PostgreSQL --> App: Báo lỗi 23503 nếu còn đơn (NO ACTION), hoặc hoàn tất xoá
```

Đánh index trên cột khoá ngoại ở PostgreSQL mang lại lợi ích kép: vừa triệt tiêu thảm hoạ quét toàn bảng khi xoá dòng cha, vừa tăng tốc ngay truy vấn phổ biến nhất của quan hệ 1-N (*"lấy danh sách đơn hàng của khách 42"*).

## 3. Chuẩn hoá 3NF, dữ liệu ảnh chụp và phi chuẩn hoá có chủ đích

Mục này giúp bạn phân biệt rạch ròi ba khái niệm rất dễ trộn lẫn trong đầu dev: khi nào cần tách bảng tới 3NF, khi nào bắt buộc phải sao chép dữ liệu để bảo vệ lịch sử, và khi nào mới được phép phi chuẩn hoá vì tốc độ đọc.

### 3.1 Chuẩn hoá 1NF, 2NF, 3NF qua đúng các lỗi của ShopNow

**Chuẩn hoá** (*Normalization*) triệt tiêu dữ liệu lặp để mỗi khi sửa một sự thật, bạn chỉ phải chạy `UPDATE` đúng một dòng duy nhất:

```text
1NF — Mỗi ô một giá trị nguyên tử, không lưu danh sách / cột lặp:
  SAI : products(id, name, tags = 'sale,new,hot') | phone1, phone2
  ĐÚNG: product_tags(product_id, tag_id)          | customer_phones

2NF — Mọi cột không khoá phụ thuộc TOÀN BỘ khoá chính ghép:
  SAI : order_items(order_id, product_id, qty, current_product_name)
        -> current_product_name chỉ phụ thuộc product_id (1 phần PK)
  ĐÚNG: Chuyển tên sản phẩm hiện tại về bảng products

3NF — Không phụ thuộc bắc cầu (cột không khoá -> cột không khoá):
  SAI : products(id, name, category_id, category_name)
        -> category_name phụ thuộc category_id, không phụ thuộc id SP
  ĐÚNG: Tách categories(id, name); products chỉ giữ FK category_id
```

Sau khi tách lên 3NF, sự cố "tên danh mục lệch nhau" biến mất hoàn toàn: đổi `"Điện thoại"` thành `"Điện thoại & Máy tính bảng"` chỉ còn là một câu `UPDATE categories SET name = ... WHERE id = 5` đúng một dòng.

### 3.2 Phân biệt trùng lặp với dữ liệu "ảnh chụp" (Snapshot) và phi chuẩn hoá

Đây là ranh giới phân tách dev Junior với Senior khi thiết kế schema:

1. **Dữ liệu ảnh chụp (Snapshot) KHÔNG phải vi phạm chuẩn hoá:**
   - `order_items.unit_price` và `order_items.product_name` mang nghĩa *"giá và tên món hàng tại thời điểm khách bấm đặt"*, hoàn toàn khác với `products.price_vnd` (*"giá đang bán hôm nay"*).
   - `orders.shipping_address` là *"nơi shipper giao đơn 1001"*, khác với địa chỉ mới khách vừa đổi tháng này.
   - Bắt buộc **chép giá trị tại thời điểm tạo đơn** và **không bao giờ** cập nhật ngược khi bảng `products` hay `customers` thay đổi. Hãy ghi chú trực tiếp bằng `COMMENT ON COLUMN` trong migration để đồng nghiệp sau này không "tối ưu nhầm" thành tham chiếu!
2. **Phi chuẩn hoá có chủ đích (Denormalization) để tăng tốc đọc:**
   - Là việc cố ý lưu sẵn các **số liệu dẫn xuất** như `orders.total_vnd` (tổng của `order_items`), `customers.orders_count` hay `products.rating_avg` để tránh phải `JOIN` và tính `SUM` lại mỗi lần mở màn hình danh sách đơn hàng.
   - **Cái giá đi kèm:** Mọi cột phi chuẩn hoá là một **cam kết giữ đồng bộ**. Bạn chỉ được phi chuẩn hoá sau khi đã thử tối ưu index mà truy vấn vẫn đo thấy chậm, và bắt buộc phải chốt rõ cơ chế cập nhật (trong **cùng một transaction**, qua trigger, hoặc job nền) kèm một truy vấn đối soát định kỳ phát hiện lệch.

## 4. Ràng buộc tầng Database và bài toán Xoá mềm

Mục này giải thích cách mã hoá các luật nghiệp vụ liên cột bằng `CHECK` và xử lý cái bẫy kinh điển giữa xoá mềm (`deleted_at`) với ràng buộc `UNIQUE`.

### 4.1 `NOT NULL`, `CHECK` liên cột và giới hạn cần biết

Ràng buộc `CHECK` không chỉ kiểm tra một cột đơn lẻ (`qty > 0`, `status IN (...)`), mà còn diễn đạt cực gọn các **quy tắc liên cột** trên cùng một dòng. Ví dụ: *"nếu đơn hàng đã sang trạng thái `PAID`, `SHIPPED` hoặc `DELIVERED` thì cột `paid_at` tuyệt đối không được để trống"*:

```sql
ALTER TABLE orders ADD CONSTRAINT orders_status_chk
    CHECK (status IN ('PLACED', 'PAID', 'SHIPPED', 'DELIVERED', 'CANCELLED'));

ALTER TABLE orders ADD CONSTRAINT orders_paid_at_chk
    CHECK (status NOT IN ('PAID', 'SHIPPED', 'DELIVERED') OR paid_at IS NOT NULL);
```

Thử chèn `status = 'paid'` (chữ thường) hoặc `status = 'PAID'` kèm `paid_at = NULL` trên PostgreSQL 17 sẽ bị từ chối ngay với thông báo chỉ đích danh tên constraint (`violates check constraint "orders_paid_at_chk"`).

Hai giới hạn kỹ thuật của `CHECK` bạn cần nhớ:
- `CHECK` chỉ nhìn thấy **các cột trên chính dòng hiện tại** (không chạy subquery sang bảng khác — luật liên bảng phải dùng `FOREIGN KEY`, trigger, hoặc ràng buộc `EXCLUDE` của PostgreSQL cho bài toán chống chồng lấn khung giờ đặt phòng/khuyến mãi).
- `CHECK` **chấp nhận `NULL`** (vì biểu thức trả về `UNKNOWN`, không phải `FALSE`), nên mọi cột bắt buộc luôn phải khai báo song song `NOT NULL`.

### 4.2 Xoá mềm (`deleted_at`) và bẫy chặn `UNIQUE`

Nhiều đội thêm cột `deleted_at TIMESTAMPTZ` (xoá mềm — *soft delete*) vào mọi bảng để dễ khôi phục hoặc giữ dấu vết kiểm toán. Trước khi làm theo thói quen đó, hãy cân nhắc 3 hệ luỵ đi kèm:
1. **Mọi câu `SELECT` phải nhớ thêm `WHERE deleted_at IS NULL`**; chỉ cần một query báo cáo quên lọc là dữ liệu đã xoá hiện lại lên màn hình.
2. **Bảng và index phình to dần** vì mang theo hàng triệu dòng chết.
3. **Kẹt ràng buộc `UNIQUE`:** Khách `an@shopnow.vn` xoá tài khoản (đặt `deleted_at = now()`), tuần sau muốn đăng ký lại đúng email đó liền bị lỗi `23505` vì `UNIQUE (email)` tính cả các dòng đã xoá mềm!

Trên PostgreSQL, giải pháp sạch nhất là thay `UNIQUE` toàn bảng bằng **Partial Unique Index** (index duy nhất một phần chỉ áp dụng cho dòng đang hoạt động, kèm `lower(email)` để chống trùng hoa/thường):

```sql
-- Chỉ bắt buộc duy nhất với tài khoản chưa bị xoá mềm
CREATE UNIQUE INDEX customers_email_active_uq
    ON customers (lower(email))
    WHERE deleted_at IS NULL;
```

Kiểm chứng thực tế trên PostgreSQL 17: sau khi gán `deleted_at = now()` cho `an@shopnow.vn`, lệnh tạo tài khoản mới với cùng email chạy thành công; nhưng nếu cố tạo thêm tài khoản thứ hai cùng email khi tài khoản đầu vẫn đang `deleted_at IS NULL`, database chặn ngay với `duplicate key value violates unique constraint "customers_email_active_uq"`.

*Khác biệt trên MySQL 8.4:* MySQL không hỗ trợ partial index có mệnh đề `WHERE`. Cách chuẩn là tạo thêm một **generated column** lưu email khi còn sống và `NULL` khi đã xoá (do MySQL cho phép nhiều giá trị `NULL` trong cột `UNIQUE`):

```sql
-- MySQL 8.4: giả lập partial unique index bằng generated column
ALTER TABLE customers
    ADD COLUMN active_email VARCHAR(255)
        GENERATED ALWAYS AS (IF(deleted_at IS NULL, LOWER(email), NULL)) STORED,
    ADD UNIQUE KEY customers_email_active_uq (active_email);
```

## 5. Triển khai thực tế và kiểm thử tự động trong Spring Boot

Mục này tổng hợp trọn bộ schema đã sửa sạch 7 sự cố của ShopNow, quy trình đồng bộ cột phi chuẩn hoá `total_vnd`, cách thêm FK không downtime vào bảng cũ và bài test JUnit 5 + Testcontainers tự động chặn PR thiếu PK hoặc thiếu index FK.

### 5.1 Schema đơn hàng hoàn chỉnh của ShopNow (PostgreSQL 16+)

Khối 1 định nghĩa danh mục, sản phẩm (3NF) và khách hàng (partial unique index cho xoá mềm):

```sql
-- V1__shopnow_catalog_and_customers.sql
CREATE TABLE categories (
    id        BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    parent_id BIGINT REFERENCES categories(id),
    name      TEXT NOT NULL
);
CREATE INDEX idx_categories_parent_id ON categories (parent_id);

CREATE TABLE products (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sku         VARCHAR(20) NOT NULL CONSTRAINT uq_products_sku UNIQUE,
    name        TEXT NOT NULL,
    category_id BIGINT NOT NULL REFERENCES categories(id),
    price_vnd   NUMERIC(14,0) NOT NULL CHECK (price_vnd >= 0) -- giá hiện tại
);
CREATE INDEX idx_products_category_id ON products (category_id);

CREATE TABLE customers (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email      TEXT NOT NULL,
    full_name  TEXT NOT NULL,
    deleted_at TIMESTAMPTZ
);
CREATE UNIQUE INDEX customers_email_active_uq
    ON customers (lower(email)) WHERE deleted_at IS NULL;
```

Khối 2 định nghĩa bảng đơn hàng, dòng đơn hàng (có ảnh chụp lịch sử và `COMMENT` giải thích quyết định) và bảng nối N-N `product_tags`:

```sql
-- V2__shopnow_orders_and_tags.sql
CREATE TABLE orders (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id      BIGINT NOT NULL REFERENCES customers(id),
    status           TEXT NOT NULL DEFAULT 'PLACED',
    shipping_name    TEXT NOT NULL,                             -- ảnh chụp
    shipping_address TEXT NOT NULL,                             -- ảnh chụp
    total_vnd        NUMERIC(14,0) NOT NULL CHECK (total_vnd >= 0),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    paid_at          TIMESTAMPTZ,
    CONSTRAINT orders_status_chk
        CHECK (status IN ('PLACED','PAID','SHIPPED','DELIVERED','CANCELLED')),
    CONSTRAINT orders_paid_at_chk
        CHECK (status NOT IN ('PAID','SHIPPED','DELIVERED') OR paid_at IS NOT NULL)
);
CREATE INDEX idx_orders_customer_created ON orders (customer_id, created_at DESC);

CREATE TABLE order_items (
    order_id     BIGINT NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    line_no      SMALLINT NOT NULL,
    product_id   BIGINT NOT NULL REFERENCES products(id),
    product_name TEXT NOT NULL,                                 -- ảnh chụp
    qty          INT NOT NULL CHECK (qty > 0),
    unit_price   NUMERIC(14,0) NOT NULL CHECK (unit_price >= 0),-- ảnh chụp
    PRIMARY KEY (order_id, line_no)
);
CREATE INDEX idx_order_items_product_id ON order_items (product_id);

CREATE TABLE tags (
    id   BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name VARCHAR(40) NOT NULL UNIQUE
);
CREATE TABLE product_tags (
    product_id BIGINT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    tag_id     BIGINT NOT NULL REFERENCES tags(id),
    PRIMARY KEY (product_id, tag_id)
);
CREATE INDEX idx_product_tags_tag_id ON product_tags (tag_id);
COMMENT ON COLUMN order_items.unit_price IS 'Ảnh chụp giá lúc mua';
```

**Quy ước đặt tên giúp schema dễ đọc qua nhiều năm:** Tên bảng danh từ số nhiều `snake_case` (`orders`, `order_items`), tránh từ khoá SQL (`order`, `user`, `group`) và chữ hoa; PK là `id`; FK là `<bảng_số_ít>_id`; thời điểm dùng `<động_từ>_at` (`created_at`, `paid_at`); cờ dùng `is_`/`has_`; tiền gắn hậu tố đơn vị (`price_vnd`); constraint đặt tên `<bảng>_<cột>_<loại>`.

### 5.2 Giữ cột phi chuẩn hoá `orders.total_vnd` đồng bộ và đối soát

Khi chấp nhận phi chuẩn hoá `orders.total_vnd`, hãy tính và cập nhật nó trong **cùng transaction** tạo đơn (ở Spring Boot là một method `@Transactional`), đồng thời chạy một job đối soát hằng đêm để báo alert ngay nếu có bug làm lệch số:

```sql
-- Tạo đơn và tính tổng trong cùng 1 transaction (không tin tổng tiền client gửi lên)
BEGIN;
INSERT INTO orders (customer_id, shipping_name, shipping_address, total_vnd)
VALUES (42, 'Nguyễn An', '12 Lý Thường Kiệt, Hà Nội', 0) RETURNING id; -- vd: 1001

INSERT INTO order_items (order_id, line_no, product_id, product_name, qty, unit_price)
SELECT 1001, row_number() OVER (), p.id, p.name, c.qty, p.price_vnd
FROM cart_items c JOIN products p ON p.id = c.product_id
WHERE c.customer_id = 42;

UPDATE orders
SET total_vnd = (SELECT COALESCE(SUM(qty * unit_price), 0)
                 FROM order_items WHERE order_id = 1001)
WHERE id = 1001;
COMMIT;

-- Truy vấn đối soát hằng đêm (kết quả phải luôn rỗng)
SELECT o.id, o.total_vnd, SUM(i.qty * i.unit_price) AS computed
FROM orders o JOIN order_items i ON i.order_id = o.id
WHERE o.created_at >= now() - interval '1 day'
GROUP BY o.id, o.total_vnd
HAVING o.total_vnd <> SUM(i.qty * i.unit_price);
```

### 5.3 Bổ sung khoá ngoại vào bảng lớn không downtime

Nếu bảng `order_items` trên production đã chứa hàng chục triệu dòng mà trước đó quên đặt FK, tuyệt đối không chạy `ADD CONSTRAINT ... FOREIGN KEY` trực tiếp (vì PostgreSQL sẽ giữ khoá chặn toàn bộ lệnh ghi suốt quá trình quét bảng). Thực hiện đúng 4 bước an toàn sau (chi tiết hơn ở [Migration không downtime](database-zero-downtime-migration)):

```sql
-- 1. Kiểm tra và dọn các dòng mồ côi trước (chuyển sang bảng lưu trữ rồi xoá)
SELECT COUNT(*) FROM order_items i
WHERE NOT EXISTS (SELECT 1 FROM orders o WHERE o.id = i.order_id);

-- 2. Tạo index trên cột FK không chặn ghi (đặt riêng 1 file Flyway)
CREATE INDEX CONCURRENTLY idx_order_items_order_id ON order_items (order_id);

-- 3. Thêm FK với NOT VALID: chạy vài ms, bắt đầu kiểm tra ngay cho dòng mới
ALTER TABLE order_items ADD CONSTRAINT fk_order_items_order
    FOREIGN KEY (order_id) REFERENCES orders(id) NOT VALID;

-- 4. Quét xác nhận dữ liệu cũ với khoá nhẹ hơn (SHARE UPDATE EXCLUSIVE)
ALTER TABLE order_items VALIDATE CONSTRAINT fk_order_items_order;
```

### 5.4 Khoá chất lượng Schema bằng Testcontainers trên CI

Đưa hai câu kiểm tra hệ thống (`pg_constraint` + `pg_index` và `information_schema`) vào một bài JUnit 5 test chạy cùng Flyway trên PostgreSQL container. Bất kỳ PR nào thêm bảng thiếu `PRIMARY KEY` hoặc thêm `FOREIGN KEY` mà quên đánh index sẽ bị chặn đỏ ngay trên CI:

```java
@SpringBootTest
@Testcontainers
class SchemaHealthPolicyIT {
    @Container @ServiceConnection
    static PostgreSQLContainer<?> pg =
        new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired JdbcClient jdbc;

    @Test
    void everyTableHasPkAndEveryFkHasLeadingIndex() {
        var fksWithoutIndex = jdbc.sql("""
            SELECT c.conrelid::regclass || '.' || a.attname
            FROM pg_constraint c
            JOIN pg_attribute a
              ON a.attrelid = c.conrelid AND a.attnum = c.conkey[1]
            WHERE c.contype = 'f' AND array_length(c.conkey, 1) = 1
              AND NOT EXISTS (
                SELECT 1 FROM pg_index i
                WHERE i.indrelid = c.conrelid AND i.indkey[0] = c.conkey[1])
            """).query(String.class).list();

        var tablesWithoutPk = jdbc.sql("""
            SELECT t.table_name FROM information_schema.tables t
            WHERE t.table_type = 'BASE TABLE' AND t.table_schema = 'public'
              AND NOT EXISTS (
                SELECT 1 FROM information_schema.table_constraints tc
                WHERE tc.table_schema = t.table_schema
                  AND tc.table_name = t.table_name
                  AND tc.constraint_type = 'PRIMARY KEY')
            """).query(String.class).list();

        assertThat(fksWithoutIndex).as("FK thiếu index").isEmpty();
        assertThat(tablesWithoutPk).as("Bảng thiếu PK").isEmpty();
    }
}
```

## 6. Bẫy thường gặp và sự cố

Năm bẫy thiết kế schema phổ biến nhất trong các dự án Java/Spring thực tế:

### 6.1 Quên đánh index cho cột khoá ngoại trên PostgreSQL

- **Triệu chứng:** Lệnh `DELETE` ở bảng cha (`customers`, `products`) chậm bất thường hàng giây, giữ lock lâu làm nghẽn connection pool; truy vấn lấy danh sách con theo cha bị `Seq Scan`.
- **Nguyên nhân:** PostgreSQL không tự tạo index cho cột FK ở bảng con như MySQL InnoDB; trigger FK phải quét toàn bảng con cho từng dòng cha bị xoá.
- **Cách phát hiện:** Chạy bài test quét `pg_constraint`/`pg_index` ở Mục 5.4, hoặc soi `EXPLAIN ANALYZE DELETE` thấy thời gian nằm ở trigger kiểm tra FK.
- **Cách sửa:** Tạo index bằng `CREATE INDEX CONCURRENTLY` bắt đầu bằng cột FK (hoặc gộp làm cột đứng đầu của composite index như `(customer_id, created_at DESC)`).

### 6.2 Tham chiếu dữ liệu đang thay đổi thay vì lưu ảnh chụp lịch sử

- **Triệu chứng:** Sửa giá sản phẩm hoặc khách đổi địa chỉ khiến doanh thu quý trước thay đổi và hoá đơn cũ hiển thị sai địa chỉ.
- **Nguyên nhân:** Chỉ lưu `product_id` hoặc `customer_id` rồi `JOIN` đọc giá/địa chỉ hiện tại cho báo cáo và hoá đơn lịch sử.
- **Cách phát hiện:** Thử đổi giá một sản phẩm và đổi địa chỉ khách trên staging rồi mở lại hoá đơn cũ kiểm tra xem tổng tiền và địa chỉ có bị đổi theo không.
- **Cách sửa:** Chép `unit_price`, `product_name`, `shipping_address` vào bản ghi đơn hàng ngay lúc tạo và không cập nhật lại.

### 6.3 Bỏ khoá ngoại để "viết code cho nhanh"

- **Triệu chứng:** Xuất hiện hàng nghìn dòng `order_items` mồ côi, câu `INNER JOIN` bị rơi mất dòng, tổng đối soát giữa hai báo cáo lệch nhau.
- **Nguyên nhân:** Tin rằng tầng Service Java sẽ luôn giữ nhất quán tham chiếu, bỏ qua các script sửa tay, batch job và lỗi race condition.
- **Cách phát hiện:** Chạy truy vấn `NOT EXISTS` đối chiếu từng bảng con với bảng cha.
- **Cách sửa:** Dọn dữ liệu mồ côi và bổ sung FK không downtime bằng quy trình `NOT VALID` + `VALIDATE CONSTRAINT` ở Mục 5.3.

### 6.4 Lưu danh sách phân tách dấu phẩy trong một cột chuỗi

- **Triệu chứng:** Tìm sản phẩm theo tag dùng `LIKE '%sale%'` quét toàn bảng, chậm dần và khớp nhầm tag `'wholesale'`; không đếm hay ràng buộc tên tag hợp lệ được.
- **Nguyên nhân:** Vi phạm 1NF khi gộp quan hệ N-N vào một cột chuỗi.
- **Cách phát hiện:** Soi các cột mang tên số nhiều (`tags`, `role_ids`, `category_ids`) kiểu `TEXT`/`VARCHAR` chứa dấu phẩy.
- **Cách sửa:** Tách thành bảng nối `product_tags(product_id, tag_id)` với PK ghép và index phụ trên `(tag_id)` (hoặc `text[]` + GIN index nếu thuần là nhãn đơn giản không có bảng quản trị riêng).

### 6.5 Dùng xoá mềm nhưng vẫn giữ `UNIQUE` toàn bảng

- **Triệu chứng:** Người dùng sau khi xoá tài khoản không thể đăng ký lại bằng email cũ và nhận lỗi HTTP 409 (`23505`).
- **Nguyên nhân:** Ràng buộc `UNIQUE(email)` kiểm tra trên mọi dòng, kể cả dòng có `deleted_at IS NOT NULL`.
- **Cách phát hiện:** Viết test case: tạo tài khoản → xoá mềm → tạo lại cùng email.
- **Cách sửa:** Đổi sang partial unique index `CREATE UNIQUE INDEX ... ON customers (lower(email)) WHERE deleted_at IS NULL` trên PostgreSQL (hoặc generated column trên MySQL).

## 7. Trade-off, so sánh và khi nào không dùng

Thiết kế schema luôn là bài toán cân bằng giữa độ sạch dữ liệu, chi phí bảo trì và tốc độ truy vấn.

**So sánh 4 chiến lược xử lý xoá dữ liệu:**

| Chiến lược | Ưu điểm | Nhược điểm / Cái giá | Khi nào chọn |
|---|---|---|---|
| **Xoá cứng + FK `NO ACTION`** | Bảng gọn, index sạch, `UNIQUE` đơn giản | Mất lịch sử nếu chưa lưu ở nơi khác | Dữ liệu nháp, giỏ hàng, thực thể chưa phát sinh giao dịch |
| **Xoá cứng + bảng lưu trữ (`*_archive`)** | Bảng chính luôn nhẹ, vẫn giữ trọn lịch sử kiểm toán | Thêm thao tác copy trước khi delete | Hệ thống lớn cần giữ lịch sử nhiều năm nhưng không làm chậm bảng nóng |
| **Xoá mềm (`deleted_at`)** | Khôi phục dễ chỉ bằng 1 câu `UPDATE` | Mọi query phải lọc `deleted_at IS NULL`; `UNIQUE` cần partial index; phình bảng | Thực thể người dùng/danh mục cần undo nhanh với lượng xoá ít |
| **Trạng thái vòng đời (`status = 'CLOSED'`)** | Diễn đạt đúng nghiệp vụ, không lẫn với xoá kỹ thuật | Chỉ áp dụng cho thực thể có state machine rõ | Đơn hàng (`CANCELLED`), sản phẩm (`DISCONTINUED`), tài khoản (`CLOSED`) |

**Chuẩn hoá 3NF vs Phi chuẩn hoá vs Mô hình EAV:**

| Phương án | Điểm mạnh | Điểm yếu / Rủi ro | Khuyến nghị |
|---|---|---|---|
| **Chuẩn hoá 3NF** | Không dị thường cập nhật, ghi đơn giản, ràng buộc chặt | Đọc phức tạp hơn chút vì cần `JOIN` | Mặc định cho 95% bảng nghiệp vụ OLTP |
| **Phi chuẩn hoá có chủ đích** | Đọc siêu nhanh trên màn hình nóng, không phải `SUM` lặp lại | Phải đồng bộ khi ghi và chạy job đối soát | Chỉ áp dụng khi đã đo `EXPLAIN` thấy chậm và đã thử index/view trước |
| **Bảng thần thánh EAV `(entity_id, key, value)`** | Thêm thuộc tính không cần `ALTER TABLE` | Mất hoàn toàn kiểu dữ liệu, mất `CHECK`/`FK`, query `JOIN` tự nối cực kỳ chậm và rối | **Tránh dùng!** Thay bằng cột `JSONB` (PostgreSQL) cho phần thuộc tính thật sự biến thiên |

**Khi nào KHÔNG cần thiết kế chuẩn hoá quá chặt:** Prototype dùng một lần hoặc bảng staging tạm thời nhận file CSV thô trước khi ETL làm sạch. Tuy nhiên, ngay cả lúc làm nhanh, hãy luôn giữ tối thiểu `PRIMARY KEY`, kiểu dữ liệu đúng và `NOT NULL` cho các cột định danh.

Cây quyết định nhanh khi thêm một thông tin mới vào schema:

```text
Thêm một thông tin mới vào schema?
  |-- Thực thể độc lập được nhiều bảng trỏ tới?
  |     +-- Bảng riêng + Surrogate PK + UNIQUE tự nhiên + FK có index
  |-- Danh sách nhiều giá trị (quan hệ N-N)?
  |     +-- Bảng nối (PK ghép + index cột 2); tránh chuỗi dấu phẩy!
  |-- Giá trị tại lúc giao dịch (giá, địa chỉ, tên SP)?
  |     +-- Chép làm ảnh chụp (snapshot) + COMMENT giải thích rõ
  |-- Số liệu dẫn xuất (tổng tiền, bộ đếm)?
  |     +-- Tính khi đọc; chỉ phi chuẩn hoá khi đo chậm + đồng bộ
  +-- Thuộc tính biến thiên theo ngành hàng?
        +-- Cột JSONB (tránh tạo bảng EAV key-value!)
```

## 8. Checklist khi Review PR Thiết kế Schema

Sáu điểm kiểm tra trực tiếp cho mọi PR thêm bảng hoặc sửa cấu trúc dữ liệu:

- **Mỗi bảng đã có `PRIMARY KEY` thay thế (`bigint`/`uuid`) và `UNIQUE` riêng cho khoá tự nhiên (`sku`, `email`) chưa?**
- **Mọi cột khoá ngoại trên PostgreSQL đã có index bắt đầu bằng cột đó chưa?** (Kiểm tra xem có thể gộp thành composite index phục vụ luôn truy vấn đọc hay không).
- **Hành vi `ON DELETE` đã hợp lý chưa?** Chặn mọi `ON DELETE CASCADE` đặt nhầm lên bảng cha chứa dữ liệu giao dịch độc lập (`customers`, `products`).
- **Dữ liệu lịch sử (giá, tên sản phẩm, địa chỉ giao) đã được chép làm ảnh chụp thay vì tham chiếu sống chưa?**
- **Nếu có cột `deleted_at` (xoá mềm), mọi ràng buộc `UNIQUE` liên quan đã đổi sang partial unique index `WHERE deleted_at IS NULL` chưa?**
- **Nếu có phi chuẩn hoá (`total_vnd`, `items_count`), PR đã có cơ chế cập nhật trong cùng transaction và kế hoạch đối soát chưa?**

## 9. Góc phỏng vấn

:::interview "Thiết kế bảng cho đơn hàng và sản phẩm của sàn thương mại điện tử. Bạn lưu giá sản phẩm và địa chỉ giao hàng ở đâu, vì sao?"
Đi lần lượt từ thực thể, quan hệ tới các quyết định bảo vệ lịch sử và toàn vẹn:

1. **Thực thể và quan hệ:** `categories` 1-N `products`; `customers` 1-N `orders` 1-N `order_items` N-1 `products` (`order_items` thực chất là bảng nối có thuộc tính `qty`, `unit_price`, PK ghép `(order_id, line_no)`); `products` N-N `tags` qua bảng nối `product_tags(product_id, tag_id)`.
2. **Lưu giá và địa chỉ ở hai nơi với hai ý nghĩa khác nhau:** `products.price_vnd` là giá đang bán hiện tại, còn `order_items.unit_price` và `order_items.product_name` là **ảnh chụp tại thời điểm mua** — tuyệt đối không đổi khi shop điều chỉnh giá sản phẩm. Tương tự, `orders.shipping_address` là ảnh chụp địa chỉ giao lúc đặt để khi khách chuyển nhà, hoá đơn cũ không bị biến dạng. Đây là hai sự thật khác nhau, không phải vi phạm chuẩn hoá.
3. **Khoá, ràng buộc và index:** Dùng PK thay thế `bigint identity`, vẫn giữ `UNIQUE` trên `products.sku` và partial unique index trên `customers.email` (nếu xoá mềm). Đặt `CHECK (qty > 0)`, `CHECK (unit_price >= 0)`, `CHECK` liên cột cho `paid_at`. Dùng `ON DELETE CASCADE` chỉ cho `order_items → orders`, còn `orders → customers` và `order_items → products` giữ mặc định `NO ACTION`. Tạo tường minh index cho mọi cột FK trên PostgreSQL (`orders(customer_id, created_at DESC)`, `order_items(product_id)`).

**Follow-up hay gặp:**
- *"Nếu lưu cột `orders.total_vnd` (phi chuẩn hoá), bạn giữ nó đồng bộ với `order_items` bằng cách nào?"* → Tính và cập nhật `total_vnd` từ chính các dòng `order_items` ngay trong **cùng một transaction** ở backend (tuyệt đối không tin số tổng do client gửi lên), đồng thời chạy một job đối soát hằng đêm đối chiếu `orders.total_vnd <> SUM(qty * unit_price)` để cảnh báo ngay nếu có lệch.
- *"Khi nào nên dùng `ON DELETE CASCADE` và khi nào tuyệt đối tránh?"* → Chỉ dùng khi bảng con hoàn toàn thuộc quyền sở hữu của cha và vô nghĩa nếu tách rời (như `order_items` theo `orders`, `product_tags` theo `products`). Tránh dùng trên quan hệ tới thực thể có lịch sử tài chính/kiểm toán (`customers → orders`, `products → order_items`) vì một lệnh xoá nhầm có thể lan truyền xoá sạch dữ liệu kế toán.

**Bị trừ điểm:** Tính doanh thu lịch sử bằng cách `JOIN` lấy `products.price` hiện tại, quên đặt `UNIQUE` cho khoá tự nhiên vì tưởng đã có `id` làm PK là đủ, hoặc lưu danh sách tag bằng chuỗi phân tách dấu phẩy.
:::

:::interview "Chuẩn hoá 1NF, 2NF, 3NF là gì? Vì sao cột khoá ngoại cần index trong PostgreSQL?"
- **Chuẩn hoá 1NF–3NF:** Tổ chức bảng để mỗi sự thật hiện tại chỉ nằm ở đúng một chỗ nhằm tránh dị thường khi cập nhật/thêm/xoá:
  - **1NF:** Mỗi ô chứa đúng một giá trị nguyên tử (tách cột `tags = 'sale,new,hot'` thành bảng nối `product_tags`).
  - **2NF:** Mọi cột không khoá phải phụ thuộc toàn bộ khoá chính ghép (tách tên hiện tại của sản phẩm khỏi `order_items(order_id, product_id)` về `products`).
  - **3NF:** Loại bỏ phụ thuộc bắc cầu giữa các cột không khoá (tách `category_name` khỏi `products` về bảng `categories` để đổi tên danh mục chỉ cần sửa 1 dòng).
- **Vì sao cột FK cần index trên PostgreSQL:** Database kiểm tra khoá ngoại ở cả hai chiều. Khi ghi bảng con, nó tra PK của bảng cha (đã có index sẵn). Nhưng khi **xoá hoặc đổi PK ở bảng cha**, PostgreSQL chạy trigger tìm các dòng con tham chiếu tới nó. Khác với MySQL InnoDB tự tạo index cho FK, **PostgreSQL không tự tạo index cho cột khoá ngoại**. Thiếu index này, mỗi dòng cha bị xoá sẽ kích hoạt `Seq Scan` toàn bảng con — đo thực tế trên PostgreSQL 17 với bảng con 1 triệu dòng, xoá 200 khách không có đơn mất **7.248 ms** khi thiếu index nhưng tụt xuống chỉ còn **2 ms** khi có index (chưa kể index này còn phục vụ trực tiếp truy vấn lấy các đơn hàng của khách X).

**Follow-up hay gặp:**
- *"Làm sao bổ sung khoá ngoại vào một bảng 100 triệu dòng đang chạy production mà không gây downtime?"* → Không dùng `ADD CONSTRAINT ... FOREIGN KEY` trực tiếp vì sẽ giữ khoá chặn ghi suốt lúc quét bảng. Đi theo 4 bước: (1) kiểm tra và dọn dòng mồ côi, (2) chạy `CREATE INDEX CONCURRENTLY` trên cột FK bảng con, (3) thêm FK với tuỳ chọn **`NOT VALID`** (chỉ mất vài ms và lập tức bảo vệ mọi dòng ghi mới), (4) chạy **`ALTER TABLE ... VALIDATE CONSTRAINT`** để quét dữ liệu cũ bằng khoá nhẹ không chặn đọc/ghi thường.
- *"Khi nào bạn chủ động phi chuẩn hoá một schema đã đạt 3NF?"* → Chỉ khi truy vấn đọc thực sự nóng, đã đo `EXPLAIN ANALYZE` thấy chi phí `JOIN`/tổng hợp là nút thắt sau khi đã tối ưu index, và phải thiết kế sẵn cơ chế giữ đồng bộ (trong cùng transaction hoặc bất đồng bộ có chấp nhận trễ) cùng truy vấn đối soát định kỳ.

**Bị trừ điểm:** Cho rằng PostgreSQL tự đánh index cho cột khoá ngoại giống MySQL InnoDB, hoặc nói "chuẩn hoá càng cao càng tốt" mà không phân biệt được dữ liệu ảnh chụp lịch sử với dữ liệu lặp.
:::

## Key takeaways

- Thiết kế mặc định tới 3NF để mỗi sự thật hiện tại nằm một chỗ; riêng giá lúc mua, tên sản phẩm lúc mua và địa chỉ giao phải chép làm ảnh chụp lịch sử.
- Quan hệ 1-N đặt FK ở phía nhiều; quan hệ N-N bắt buộc tách bảng nối với PK ghép và index cho cột thứ hai — không lưu chuỗi phân tách dấu phẩy.
- Chọn surrogate key (`bigint identity`) làm PK cho gọn và bất biến, nhưng vẫn bắt buộc đặt `UNIQUE` cho khoá tự nhiên (`sku`, `email`) để chống trùng nghiệp vụ.
- PostgreSQL không tự tạo index cho cột khoá ngoại: đo thực tế xoá 200 khách với bảng con 1 triệu dòng tốn 7.248 ms không index so với 2 ms khi có index.
- Thêm FK/CHECK lên bảng lớn bằng `NOT VALID` rồi `VALIDATE CONSTRAINT`; khi xoá mềm (`deleted_at`), dùng partial unique index `WHERE deleted_at IS NULL`.
- Tự động hoá kiểm tra schema trong CI (Testcontainers) để chặn ngay PR thêm bảng thiếu PK hoặc thêm khoá ngoại mà quên đánh index.
