---
id: art-database-schema-design
slug: database-schema-design
title: "Thiết kế schema cơ bản: khoá, quan hệ, chuẩn hoá và ràng buộc"
summary: "Từ yêu cầu tới bảng: thực thể và quan hệ 1-1, 1-nhiều, nhiều-nhiều; khoá chính, khoá ngoại và index đi kèm; chuẩn hoá tới 3NF và khi nào phi chuẩn hoá; CHECK, UNIQUE, xoá mềm; số đo thật trên PostgreSQL 17."
topic: database
subtopic: "Data modeling"
level: basic
readTimeMin: 30
tags: [database, schema-design, normalization, foreign-key, constraints, postgresql]
updatedAt: 2026-12-06
relatedQuestions: [q-database-41, q-database-42]
relatedArticles: [database-relational-basics, database-data-types, database-index-basics, database-zero-downtime-migration]
---

Schema là hợp đồng dài hạn nhất của một hệ thống: code ứng dụng được viết lại vài năm một lần, nhưng bảng `orders` tạo ngày đầu thường còn đó sau mười năm. Một schema tốt làm cho dữ liệu sai **không thể** được ghi vào, truy vấn phổ biến đơn giản, và thay đổi về sau ít đau. Một schema tồi buộc mọi đoạn code phải nhớ những quy tắc mà database lẽ ra tự giữ được. Bài này đi từ yêu cầu của ShopNow tới các bảng cụ thể: xác định thực thể và quan hệ, chọn khoá, chuẩn hoá, đặt ràng buộc, và các quyết định hay gặp như xoá mềm hay lưu giá tại thời điểm mua. Các số đo đã chạy trên PostgreSQL 17.

## 1. Tổng quan: thiết kế schema là gì và vì sao quan trọng

Mục này trả lời: thiết kế schema gồm những quyết định nào, sai ở đâu thì gây sự cố gì, và quy trình chung.

### 1.1 Vấn đề cần giải quyết

Phiên bản đầu của **ShopNow** được dựng nhanh với vài bảng "rộng", và sau hai năm gặp các vấn đề:

- **Đổi địa chỉ khách làm sai lịch sử đơn.** Bảng `orders` chỉ lưu `customer_id`; địa chỉ giao hàng đọc từ bảng `customers`. Khi khách chuyển nhà, mọi đơn cũ "được giao" tới địa chỉ mới trên hoá đơn in lại.
- **Giá sản phẩm thay đổi làm sai doanh thu quá khứ.** Doanh thu tính bằng `order_items.qty × products.price` hiện tại.
- **Tên danh mục lệch nhau.** Tên danh mục được chép vào từng dòng sản phẩm; đổi tên "Điện thoại" thành "Điện thoại & Máy tính bảng" ở một nơi, nơi khác vẫn tên cũ.
- **Dòng đơn hàng mồ côi.** Không có khoá ngoại; một script dọn dữ liệu xoá đơn nhưng để lại `order_items` trỏ tới đơn không tồn tại.
- **Xoá khách hàng mất 7 giây và khoá bảng.** Khi thêm khoá ngoại, không ai tạo index trên cột khoá ngoại ở bảng con.
- **Không đăng ký lại được email đã xoá.** Xoá mềm bằng cột `deleted_at`, nhưng `email UNIQUE` vẫn chặn email của tài khoản đã xoá.
- **Danh sách tag lưu dạng chuỗi.** Cột `tags = 'sale,new,hot'`; tìm sản phẩm theo tag phải dùng `LIKE '%sale%'`, và tag "wholesale" cũng khớp.

### 1.2 Thiết kế schema là gì

**Thiết kế schema** là chuyển yêu cầu nghiệp vụ thành **bảng, cột, khoá và ràng buộc**, sao cho:

1. Mỗi sự thật được lưu **ở đúng một chỗ** (tránh lệch dữ liệu).
2. Dữ liệu sai bị **database từ chối** (khoá, ràng buộc, kiểu).
3. Các truy vấn quan trọng **đơn giản và nhanh** (quan hệ rõ, index phù hợp).
4. Lịch sử được giữ **đúng như lúc xảy ra** khi nghiệp vụ cần.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới hệ thống sổ sách của một cửa hàng giấy. Có một sổ khách hàng (mỗi khách một trang), một sổ sản phẩm, và các hoá đơn. Trên hoá đơn, bạn ghi số trang của khách trong sổ khách (khoá ngoại) thay vì chép lại toàn bộ thông tin; nhưng địa chỉ giao và giá bán thì ghi thẳng lên hoá đơn, vì hoá đơn phải phản ánh đúng lúc bán, kể cả khi sổ khách hay bảng giá thay đổi sau đó.

Phép so sánh đúng ở chỗ: tham chiếu thay vì chép, trừ khi cần "ảnh chụp" tại một thời điểm. Nó thiếu một điểm: sổ giấy không tự kiểm tra; database thì có thể từ chối hoá đơn ghi số trang khách không tồn tại, nếu bạn khai báo khoá ngoại.

**Vị trí trong vòng đời phát triển.**

```text
 Yêu cầu nghiệp vụ  →  Thực thể & quan hệ  →  Bảng, cột, khoá  →  Ràng buộc & index  →  Migration  →  Vận hành
 "khách đặt nhiều      Customer 1─n Order     orders(id, customer_id  FK + index,          Flyway /       đổi schema
  đơn, mỗi đơn         Order 1─n OrderItem    REFERENCES customers)   CHECK, UNIQUE         Liquibase      không downtime
  nhiều sản phẩm"      Product n─n Tag
 Sai ở bước đầu (thiếu thực thể, quan hệ sai) đắt nhất để sửa về sau
```

### 1.3 Dùng để làm gì

Một schema được thiết kế cẩn thận:

- **Giữ toàn vẹn dữ liệu** mà không phụ thuộc vào từng đoạn code (khoá ngoại, `NOT NULL`, `CHECK`, `UNIQUE`).
- **Tránh dị thường khi cập nhật**: đổi một sự thật ở một chỗ.
- **Giữ lịch sử đúng**: giá, địa chỉ, tên tại thời điểm giao dịch.
- **Làm truy vấn dễ viết**: quan hệ rõ ràng, tên nhất quán.
- **Làm thay đổi về sau rẻ hơn**: bảng nhỏ, mỗi bảng một trách nhiệm.

### 1.4 Quy trình chung

| Bước | Câu hỏi | Kết quả |
|---|---|---|
| 1. Thực thể | Hệ thống quản lý những "thứ" gì? | Customer, Product, Order, OrderItem, Category, Tag |
| 2. Quan hệ | Mỗi cặp thực thể liên hệ thế nào (1-1, 1-n, n-n)? | Order 1-n OrderItem; Product n-n Tag |
| 3. Thuộc tính | Mỗi thực thể có thông tin gì, kiểu gì, bắt buộc không? | Cột, kiểu, `NOT NULL` |
| 4. Khoá | Cái gì định danh một dòng? Có khoá tự nhiên duy nhất nào không? | PK, `UNIQUE` |
| 5. Chuẩn hoá | Có sự thật nào bị lặp lại? | Tách bảng |
| 6. Ràng buộc | Quy tắc nào database phải giữ? | FK, `CHECK`, `UNIQUE` |
| 7. Truy vấn | Truy vấn nào chạy nhiều nhất? | Index, cân nhắc phi chuẩn hoá |

**Khi nào không cần làm quá kỹ:** prototype, công cụ nội bộ ngắn hạn, dữ liệu log chỉ ghi thêm. Nhưng khoá chính, khoá ngoại và kiểu dữ liệu đúng vẫn rẻ và nên có.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Mô hình quan hệ và SQL cốt lõi](database-relational-basics), [Chọn kiểu dữ liệu](database-data-types).

- **Mục 2**: thuật ngữ và mô hình "mỗi sự thật một chỗ".
- **Mục 3**: các loại quan hệ, khoá chính và khoá tự nhiên, khoá ngoại và index, chuẩn hoá tới 3NF, phi chuẩn hoá và dữ liệu "ảnh chụp", ràng buộc, xoá mềm.
- **Mục 4**: schema đơn hàng của ShopNow, quy ước đặt tên, thêm ràng buộc vào bảng đang chạy, kiểm tra schema định kỳ.
- **Mục 5–6**: các bẫy và lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Thực thể** | Một "thứ" hệ thống quản lý, thường thành một bảng | Customer, Order |
| **Khoá chính (PK)** | Cột định danh duy nhất mỗi dòng, không NULL | `orders.id` |
| **Khoá tự nhiên** | Thuộc tính nghiệp vụ vốn duy nhất | Email, mã SKU |
| **Khoá thay thế (surrogate)** | Khoá vô nghĩa nghiệp vụ, do hệ thống sinh | `bigint identity` |
| **Khoá ngoại (FK)** | Cột tham chiếu PK của bảng khác, database kiểm tra tồn tại | `order_items.order_id` |
| **Bảng nối** | Bảng thể hiện quan hệ nhiều-nhiều | `product_tags(product_id, tag_id)` |
| **Chuẩn hoá** | Tách bảng để mỗi sự thật lưu một chỗ | 1NF, 2NF, 3NF |
| **Phi chuẩn hoá** | Cố ý lặp dữ liệu để đọc nhanh hoặc giữ lịch sử | `orders.items_count` |
| **Dị thường cập nhật** | Sửa một sự thật phải sửa nhiều chỗ, dễ lệch | Tên danh mục chép ở mọi sản phẩm |
| **Xoá mềm** | Đánh dấu đã xoá thay vì xoá dòng | `deleted_at timestamptz` |

**Mô hình tư duy: mỗi sự thật một chỗ, trừ khi sự thật đó là "giá trị tại một thời điểm".**

```text
 Sự thật hiện tại (tên danh mục, email khách)         → lưu một chỗ, nơi khác tham chiếu bằng khoá ngoại
 Sự thật tại thời điểm giao dịch (giá lúc mua,        → chép vào bản ghi giao dịch: đây KHÔNG phải trùng lặp,
   địa chỉ giao của đơn này)                            vì nó là một sự thật khác ("giá của dòng đơn này")
 Số liệu dẫn xuất để đọc nhanh (tổng tiền đơn,        → phi chuẩn hoá có chủ đích, kèm cơ chế giữ đồng bộ
   số đơn của khách)
```

## 3. Cơ chế hoạt động

Mục này đi qua các quyết định cốt lõi: quan hệ, khoá, khoá ngoại, chuẩn hoá, phi chuẩn hoá, ràng buộc và xoá mềm.

### 3.1 Ba loại quan hệ

**Một-nhiều (1-n)**, phổ biến nhất: một khách có nhiều đơn, một đơn thuộc một khách. Khoá ngoại đặt ở **phía "nhiều"**:

```sql
CREATE TABLE orders (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id bigint NOT NULL REFERENCES customers(id)
);
```

**Nhiều-nhiều (n-n)**: một sản phẩm có nhiều tag, một tag gắn nhiều sản phẩm. Không đặt được khoá ngoại ở bảng nào trong hai bảng, nên cần **bảng nối**:

```sql
CREATE TABLE product_tags (
    product_id bigint NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    tag_id     bigint NOT NULL REFERENCES tags(id),
    PRIMARY KEY (product_id, tag_id)          -- chặn gắn trùng một tag
);
CREATE INDEX ON product_tags (tag_id);        -- tìm sản phẩm theo tag
```

Đây là cách sửa sự cố "tag lưu dạng chuỗi": thay vì `LIKE '%sale%'` (quét toàn bảng, khớp nhầm "wholesale"), truy vấn `JOIN product_tags ... WHERE tag_id = ?` dùng index và chính xác. Lưu danh sách dạng chuỗi phân tách bằng dấu phẩy vi phạm 1NF (mục 3.4). PostgreSQL có kiểu mảng (`text[]`) với index GIN, hợp cho danh sách nhãn đơn giản không cần thuộc tính riêng; khi tag có tên hiển thị, mô tả, hoặc cần đếm sản phẩm theo tag, bảng nối vẫn rõ hơn.

Bảng nối thường có thêm thuộc tính của chính quan hệ: `order_items` là bảng nối giữa `orders` và `products`, mang `qty` và `unit_price`.

**Một-một (1-1)**: một khách có tối đa một hồ sơ thuế. Đặt khoá ngoại kèm `UNIQUE` (hoặc dùng chính PK làm FK):

```sql
CREATE TABLE customer_tax_profiles (
    customer_id bigint PRIMARY KEY REFERENCES customers(id),
    tax_code    varchar(20) NOT NULL
);
```

Tách 1-1 hợp lý khi phần dữ liệu đó ít dùng, lớn, nhạy cảm (phân quyền riêng), hoặc chỉ một phần nhỏ dòng có.

**Hệ quả thực tế:** quan hệ n-n luôn là một bảng nối; khoá ngoại đặt ở phía "nhiều".

### 3.2 Khoá chính: khoá thay thế hay khoá tự nhiên

| | Khoá thay thế (`bigint identity`) | Khoá tự nhiên (email, SKU) |
|---|---|---|
| Ổn định | Không bao giờ đổi | Có thể đổi (khách đổi email, SKU đổi định dạng) |
| Kích thước | 8 byte | Thường lớn hơn (chuỗi) |
| Ý nghĩa | Không | Có, dễ đọc |
| Khoá ngoại trỏ tới | Gọn | Mỗi bảng con chép chuỗi; đổi giá trị phải cập nhật lan truyền |

Khuyến nghị phổ biến: **khoá chính là khoá thay thế**, và khoá tự nhiên vẫn được bảo vệ bằng ràng buộc `UNIQUE`:

```sql
CREATE TABLE products (
    id   bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sku  varchar(20) NOT NULL UNIQUE,      -- khoá tự nhiên, vẫn duy nhất
    name text NOT NULL
);
```

Thiếu `UNIQUE` trên khoá tự nhiên là lỗi phổ biến: hai sản phẩm cùng SKU được tạo do người dùng bấm "Lưu" hai lần. Khoá thay thế không chống được trùng lặp nghiệp vụ; chỉ ràng buộc trên khoá tự nhiên mới chống được.

Bảng nối thường dùng **khoá ghép** từ hai khoá ngoại (`PRIMARY KEY (product_id, tag_id)`). Chọn kiểu khoá (bigint, UUID) ở bài [Chọn kiểu dữ liệu](database-data-types).

**Hệ quả thực tế:** PK là khoá thay thế, khoá tự nhiên có `UNIQUE`; bảng nối dùng khoá ghép.

### 3.3 Khoá ngoại và index đi kèm

Khoá ngoại đảm bảo `order_items.order_id` luôn trỏ tới một đơn tồn tại. Database kiểm tra ở **cả hai phía**:

- **Ghi bảng con**: chèn `order_items` với `order_id` không tồn tại bị từ chối.
- **Xoá/sửa bảng cha**: xoá một đơn còn dòng con bị từ chối (mặc định `NO ACTION`), hoặc xử lý theo `ON DELETE`. Đã thử: xoá khách còn đơn báo `violates foreign key constraint ... is still referenced from table "orders"`.

Các lựa chọn `ON DELETE`:

| Tuỳ chọn | Khi xoá cha | Dùng khi |
|---|---|---|
| `NO ACTION` / `RESTRICT` (mặc định) | Từ chối nếu còn con | Dữ liệu quan trọng: khách còn đơn |
| `CASCADE` | Xoá luôn các con | Con là một phần của cha: dòng đơn của đơn, tag của sản phẩm |
| `SET NULL` | Đặt FK của con thành NULL | Quan hệ tuỳ chọn: người phụ trách bị xoá |

`CASCADE` tiện nhưng nguy hiểm khi lan nhiều tầng: xoá một khách có thể xoá đơn, dòng đơn, thanh toán. Chỉ dùng khi con thật sự không có ý nghĩa nếu thiếu cha.

**Index trên cột khoá ngoại.** PostgreSQL **tự tạo index cho PK và UNIQUE, nhưng không tự tạo index cho cột khoá ngoại** ở bảng con (MySQL InnoDB thì tự tạo). Khi xoá một dòng cha, database phải tìm các dòng con trỏ tới nó; không có index thì mỗi lần xoá là một lần quét toàn bảng con. Đã đo trên PostgreSQL 17, bảng `ord` 1 triệu dòng trỏ tới `cust`, xoá 200 khách không có đơn:

```text
không có index trên ord(customer_id):  DELETE 200 dòng cust  →  7.248 ms
có index trên ord(customer_id):        DELETE 200 dòng cust  →      2 ms
```

Chênh nhau hơn 3.600 lần, và trong suốt 7 giây đó transaction giữ khoá trên các dòng đã xoá. Đó là sự cố "xoá khách hàng mất 7 giây". Index này còn phục vụ truy vấn phổ biến nhất của quan hệ 1-n: "các đơn của khách X".

**Hệ quả thực tế:** mọi cột khoá ngoại trong PostgreSQL đều cần index (trừ khi bảng con rất nhỏ); kiểm tra định kỳ (mục 4.5).

### 3.4 Chuẩn hoá tới 3NF

Chuẩn hoá là quy trình tách bảng để loại bỏ dữ liệu lặp và dị thường. Ba dạng chuẩn đầu đủ cho hầu hết hệ thống giao dịch:

**1NF: mỗi ô một giá trị nguyên tử, không nhóm lặp.**

```text
 Vi phạm:  products(id, name, tags = 'sale,new,hot')      phone1, phone2, phone3
 Sửa:      product_tags(product_id, tag_id)                customer_phones(customer_id, phone)
```

**2NF: mọi cột không khoá phụ thuộc vào toàn bộ khoá chính** (chỉ liên quan khi khoá ghép).

```text
 Vi phạm:  order_items(order_id, product_id, qty, product_name)
           product_name chỉ phụ thuộc product_id, không phụ thuộc cả (order_id, product_id)
 Sửa:      product_name về bảng products
```

**3NF: cột không khoá không phụ thuộc vào cột không khoá khác** (không phụ thuộc bắc cầu).

```text
 Vi phạm:  products(id, name, category_id, category_name)
           category_name phụ thuộc category_id, không phụ thuộc trực tiếp id sản phẩm
 Sửa:      categories(id, name); products chỉ giữ category_id
```

Đó là sự cố "tên danh mục lệch nhau": `category_name` được chép vào mọi sản phẩm, đổi tên ở một nơi để lại các bản cũ. Sau khi chuẩn hoá, đổi tên là một câu `UPDATE categories` một dòng.

Một câu dễ nhớ cho 3NF: mỗi cột không khoá mô tả "khoá, toàn bộ khoá, và không gì khác ngoài khoá".

**Hệ quả thực tế:** thiết kế tới 3NF làm mặc định; mỗi lần thấy cùng một sự thật xuất hiện ở hai bảng, hỏi "đây là trùng lặp hay là ảnh chụp tại thời điểm?" (mục 3.5).

### 3.5 Phi chuẩn hoá có chủ đích và dữ liệu "ảnh chụp"

Không phải mọi dữ liệu lặp đều là vi phạm chuẩn hoá.

**Dữ liệu ảnh chụp tại thời điểm giao dịch** là một sự thật **khác**:

- `order_items.unit_price` là "giá của dòng đơn này lúc mua", khác với `products.price` là "giá đang bán". Sự cố "giá thay đổi làm sai doanh thu quá khứ" đến từ việc coi hai thứ này là một.
- `orders.shipping_address` là "địa chỉ giao của đơn này", khác với địa chỉ hiện tại của khách. Sự cố "đổi địa chỉ làm sai lịch sử đơn" đến từ việc chỉ tham chiếu.

Những cột này **phải** được chép vào bản ghi giao dịch, và không bao giờ cập nhật theo bảng gốc.

**Phi chuẩn hoá để đọc nhanh** là cố ý lặp số liệu dẫn xuất:

- `orders.total_vnd` (tổng của các dòng đơn), `customers.orders_count`, `products.rating_avg`.

Mỗi cột như vậy là một **cam kết giữ đồng bộ**: cập nhật trong cùng transaction với dữ liệu gốc, trigger, hoặc job tính lại định kỳ, kèm kiểm tra đối soát. Chỉ phi chuẩn hoá khi đã đo được truy vấn gốc chậm và quan trọng; ưu tiên index, materialized view hoặc cache trước.

**Hệ quả thực tế:** giá, địa chỉ, tên tại thời điểm giao dịch luôn chép vào bản ghi giao dịch; số liệu dẫn xuất chỉ phi chuẩn hoá khi có lý do đo được và có cơ chế đồng bộ.

### 3.6 Ràng buộc: NOT NULL, CHECK, UNIQUE

Ràng buộc biến quy tắc nghiệp vụ thành thứ database tự kiểm tra cho mọi đường ghi:

```sql
CREATE TABLE order_items (
    order_id    bigint NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    line_no     smallint NOT NULL,
    product_id  bigint NOT NULL REFERENCES products(id),
    qty         int NOT NULL CHECK (qty > 0),
    unit_price  numeric(14,0) NOT NULL CHECK (unit_price >= 0),
    PRIMARY KEY (order_id, line_no)
);

ALTER TABLE orders ADD CONSTRAINT orders_status_chk
    CHECK (status IN ('PLACED', 'PAID', 'SHIPPED', 'DELIVERED', 'CANCELLED'));
ALTER TABLE orders ADD CONSTRAINT orders_paid_at_chk
    CHECK (status NOT IN ('PAID', 'SHIPPED', 'DELIVERED') OR paid_at IS NOT NULL);
```

Đã thử: chèn `status = 'paid'` (chữ thường) bị từ chối với `violates check constraint "orders_status_chk"`, vì so sánh chuỗi phân biệt hoa thường. Ràng buộc thứ hai thể hiện quy tắc liên cột: đơn đã thanh toán phải có thời điểm thanh toán.

Giới hạn của `CHECK`: chỉ xem được **dòng hiện tại**, không truy vấn bảng khác (quy tắc liên bảng dùng khoá ngoại, trigger, hoặc ràng buộc `EXCLUDE` của PostgreSQL cho khoảng thời gian không chồng nhau). `CHECK` chấp nhận NULL (UNKNOWN), nên cột bắt buộc cần thêm `NOT NULL`, như bài [NULL trong SQL](database-null-semantics).

Đặt tên ràng buộc tường minh (`orders_status_chk`) để thông báo lỗi dễ hiểu và ứng dụng có thể ánh xạ lỗi sang thông điệp cho người dùng.

**Hệ quả thực tế:** mỗi quy tắc nghiệp vụ "không bao giờ được sai" nên có một ràng buộc; kiểm tra ở ứng dụng để báo lỗi đẹp, ràng buộc ở database để không bao giờ sai.

### 3.7 Xoá mềm và UNIQUE

Xoá mềm (`deleted_at timestamptz`) giữ lại dòng để khôi phục, đối soát, hoặc vì dữ liệu khác còn tham chiếu. Nó kéo theo ba vấn đề:

1. **Mọi truy vấn phải nhớ `WHERE deleted_at IS NULL`**; quên một chỗ là hiển thị dữ liệu đã xoá.
2. **`UNIQUE` vẫn tính dòng đã xoá**: không đăng ký lại được email của tài khoản đã xoá. Đó là sự cố ở mục 1.1.
3. **Bảng phình** với dòng không dùng, index chứa cả chúng.

Cách sửa vấn đề 2 là **unique index một phần** (partial index). Đã thử trên PostgreSQL 17:

```sql
CREATE UNIQUE INDEX customers_email_active_uq
    ON customers (email) WHERE deleted_at IS NULL;
```

Kết quả: tài khoản `an@shopnow.vn` đã xoá mềm, đăng ký mới cùng email thành công; nhưng tạo thêm một tài khoản **đang hoạt động** cùng email thì bị từ chối với `duplicate key value violates unique constraint "customers_email_active_uq"`. MySQL không có partial index; cách thường dùng là cột sinh `active_email = IF(deleted_at IS NULL, email, NULL)` với `UNIQUE` (MySQL cho nhiều NULL).

Sơ đồ dưới đây theo một lần xoá khách hàng qua kiểm tra khoá ngoại, so sánh có và không có index trên bảng con.

```flow
title: Xoá khách hàng và kiểm tra khoá ngoại ở bảng đơn hàng
actors: Ứng dụng, PostgreSQL, Bảng customers, Bảng orders
Ứng dụng -> PostgreSQL: DELETE FROM customers WHERE id = 42
PostgreSQL -> Bảng customers: tìm và đánh dấu xoá dòng 42 (theo index PK)
PostgreSQL -> Bảng orders: còn đơn nào có customer_id = 42 không? | Trigger nội bộ của khoá ngoại chạy cho mỗi dòng bị xoá.
Bảng orders --> PostgreSQL: không có index trên customer_id nên quét toàn bộ 1 triệu dòng | Khoảng 36 ms mỗi khách; 200 khách mất 7,2 giây.
Bảng orders --> PostgreSQL: có index trên customer_id nên tra index, trả lời ngay | 200 khách mất 2 ms.
PostgreSQL --> Ứng dụng: lỗi khoá ngoại nếu còn đơn (NO ACTION), hoặc xoá thành công
note: PostgreSQL không tự tạo index cho cột khoá ngoại ở bảng con; MySQL InnoDB thì có
```

**Hệ quả thực tế:** chỉ xoá mềm khi có lý do; nếu dùng, unique index một phần và view hoặc bộ lọc mặc định cho dòng còn hoạt động.

## 4. Sử dụng trong thực tế

Mục này dựng lại schema đơn hàng của ShopNow, sửa các sự cố ở mục 1.1, và đưa ra quy ước cùng cách kiểm tra.

### 4.1 Schema đơn hàng của ShopNow

Bối cảnh: thiết kế lại phần đặt hàng từ yêu cầu "khách đặt đơn gồm nhiều sản phẩm, giao tới một địa chỉ; sản phẩm thuộc một danh mục và có nhiều tag".

```sql
CREATE TABLE categories (
    id        bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    parent_id bigint REFERENCES categories(id),
    name      text NOT NULL
);
CREATE INDEX ON categories (parent_id);

CREATE TABLE products (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sku         varchar(20) NOT NULL UNIQUE,
    name        text NOT NULL,
    category_id bigint NOT NULL REFERENCES categories(id),
    price_vnd   numeric(14,0) NOT NULL CHECK (price_vnd >= 0)   -- giá đang bán
);
CREATE INDEX ON products (category_id);

CREATE TABLE customers (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email      text NOT NULL,
    full_name  text NOT NULL,
    deleted_at timestamptz
);
CREATE UNIQUE INDEX customers_email_active_uq ON customers (lower(email)) WHERE deleted_at IS NULL;

CREATE TABLE orders (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id      bigint NOT NULL REFERENCES customers(id),         -- NO ACTION: không xoá khách còn đơn
    status           text NOT NULL DEFAULT 'PLACED',
    shipping_name    text NOT NULL,                                    -- ảnh chụp tại lúc đặt
    shipping_address text NOT NULL,                                    -- ảnh chụp tại lúc đặt
    total_vnd        numeric(14,0) NOT NULL CHECK (total_vnd >= 0),    -- phi chuẩn hoá, tính trong cùng transaction
    created_at       timestamptz NOT NULL DEFAULT now(),
    paid_at          timestamptz,
    CONSTRAINT orders_status_chk CHECK (status IN ('PLACED','PAID','SHIPPED','DELIVERED','CANCELLED'))
);
CREATE INDEX ON orders (customer_id, created_at DESC);

CREATE TABLE order_items (
    order_id   bigint NOT NULL REFERENCES orders(id) ON DELETE CASCADE,   -- dòng đơn là một phần của đơn
    line_no    smallint NOT NULL,
    product_id bigint NOT NULL REFERENCES products(id),
    product_name text NOT NULL,                                          -- ảnh chụp tên lúc mua
    qty        int NOT NULL CHECK (qty > 0),
    unit_price numeric(14,0) NOT NULL CHECK (unit_price >= 0),          -- ảnh chụp giá lúc mua
    PRIMARY KEY (order_id, line_no)
);
CREATE INDEX ON order_items (product_id);
```

Các quyết định gắn với từng sự cố: `shipping_address` và `unit_price` là ảnh chụp; `categories` tách riêng (3NF); khoá ngoại có index đi kèm; `ON DELETE CASCADE` chỉ cho `order_items`; unique index một phần cho email; `product_tags` là bảng nối như mục 3.1. `orders(customer_id, created_at DESC)` vừa phục vụ khoá ngoại vừa phục vụ trang "đơn hàng của tôi" sắp theo mới nhất.

### 4.2 Giữ total_vnd đồng bộ

Bối cảnh: `orders.total_vnd` là phi chuẩn hoá; phải luôn bằng tổng các dòng.

Cách đơn giản nhất: ứng dụng tạo đơn và các dòng trong **cùng một transaction**, tính tổng từ chính các dòng vừa chèn:

```sql
BEGIN;
INSERT INTO orders (customer_id, shipping_name, shipping_address, total_vnd)
VALUES (42, 'Nguyễn An', '12 Lý Thường Kiệt, Hà Nội', 0) RETURNING id;      -- giả sử id = 1001
INSERT INTO order_items (order_id, line_no, product_id, product_name, qty, unit_price)
SELECT 1001, row_number() OVER (), p.id, p.name, c.qty, p.price_vnd
FROM cart_items c JOIN products p ON p.id = c.product_id WHERE c.customer_id = 42;
UPDATE orders SET total_vnd = (SELECT sum(qty * unit_price) FROM order_items WHERE order_id = 1001)
WHERE id = 1001;
COMMIT;
```

Kèm một truy vấn đối soát chạy hằng đêm, báo động khi có lệch:

```sql
SELECT o.id, o.total_vnd, sum(i.qty * i.unit_price) AS computed
FROM orders o JOIN order_items i ON i.order_id = o.id
WHERE o.created_at >= now() - interval '1 day'
GROUP BY o.id, o.total_vnd
HAVING o.total_vnd <> sum(i.qty * i.unit_price);
```

### 4.3 Quy ước đặt tên

Bối cảnh: schema do nhiều người viết qua nhiều năm cần nhất quán.

| Đối tượng | Quy ước của ShopNow | Ví dụ |
|---|---|---|
| Bảng | Danh từ số nhiều, snake_case | `orders`, `order_items` |
| Khoá chính | `id` | `orders.id` |
| Khoá ngoại | `<bảng số ít>_id` | `customer_id` |
| Thời điểm | `<động từ>_at`, kiểu `timestamptz` | `created_at`, `paid_at` |
| Ngày | `<danh từ>_on` hoặc `_date` | `birth_date` |
| Cờ | `is_` / `has_` | `is_active` |
| Tiền | hậu tố đơn vị | `total_vnd` |
| Ràng buộc | `<bảng>_<cột>_<loại>` | `orders_status_chk`, `customers_email_active_uq` |

Tránh từ khoá SQL làm tên (`order`, `user`, `group`) vì phải bao trong dấu nháy ở mọi truy vấn; tránh chữ hoa trong PostgreSQL (tên không có nháy bị chuyển thành chữ thường).

### 4.4 Thêm ràng buộc vào bảng đang chạy

Bối cảnh: bảng `order_items` cũ chưa có khoá ngoại, có dòng mồ côi, bảng lớn đang phục vụ production.

```sql
-- 1. Tìm dòng mồ côi
SELECT count(*) FROM order_items i
WHERE NOT EXISTS (SELECT 1 FROM orders o WHERE o.id = i.order_id);

-- 2. Xử lý chúng (chuyển sang bảng lưu trữ rồi xoá), sau đó tạo index trên bảng con không khoá ghi
CREATE INDEX CONCURRENTLY order_items_order_id_idx ON order_items (order_id);

-- 3. Thêm khoá ngoại NOT VALID: chỉ kiểm tra dòng mới, gần như tức thì
ALTER TABLE order_items ADD CONSTRAINT order_items_order_fk
    FOREIGN KEY (order_id) REFERENCES orders(id) NOT VALID;

-- 4. Kiểm tra dữ liệu cũ với khoá nhẹ hơn, không chặn ghi
ALTER TABLE order_items VALIDATE CONSTRAINT order_items_order_fk;
```

Thêm khoá ngoại theo cách thường (`ADD CONSTRAINT ... FOREIGN KEY` không có `NOT VALID`) quét toàn bộ bảng con trong khi giữ khoá chặn ghi, nên với bảng lớn là downtime. Mẫu `NOT VALID` + `VALIDATE` áp dụng cả cho `CHECK`. Chi tiết về các bước này ở bài [Migration không downtime](database-zero-downtime-migration).

### 4.5 Kiểm tra schema định kỳ

Bối cảnh: phát hiện sớm khoá ngoại thiếu index và bảng thiếu khoá chính.

```sql
-- Khoá ngoại (một cột) không có index nào bắt đầu bằng cột đó
SELECT c.conrelid::regclass AS table_name, a.attname AS fk_column
FROM pg_constraint c
JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = c.conkey[1]
WHERE c.contype = 'f' AND array_length(c.conkey, 1) = 1
  AND NOT EXISTS (
      SELECT 1 FROM pg_index i
      WHERE i.indrelid = c.conrelid AND i.indkey[0] = c.conkey[1]
  );

-- Bảng không có khoá chính
SELECT t.table_schema, t.table_name
FROM information_schema.tables t
WHERE t.table_type = 'BASE TABLE' AND t.table_schema NOT IN ('pg_catalog', 'information_schema')
  AND NOT EXISTS (
      SELECT 1 FROM information_schema.table_constraints tc
      WHERE tc.table_schema = t.table_schema AND tc.table_name = t.table_name
        AND tc.constraint_type = 'PRIMARY KEY');
```

Chạy hai truy vấn này trong test tích hợp (Testcontainers) sau khi áp mọi migration; kết quả phải rỗng. Mỗi pull request thêm khoá ngoại mà quên index sẽ bị CI chặn.

### 4.6 Khi yêu cầu thay đổi

Bối cảnh: schema sẽ thay đổi; thiết kế để thay đổi rẻ.

- **Thêm cột cho phép NULL hoặc có mặc định** là thay đổi rẻ (PostgreSQL 11+ thêm cột với `DEFAULT` hằng số không viết lại bảng).
- **Đổi quan hệ 1-n thành n-n** (một sản phẩm thuộc nhiều danh mục): tạo bảng nối, ghi kép, backfill, chuyển đọc, rồi bỏ cột cũ, theo mẫu expand/contract.
- **Tránh "bảng thần thánh"** kiểu `entity_attributes(entity_id, key, value)` (EAV) cho dữ liệu có cấu trúc: mất kiểu, mất ràng buộc, truy vấn phức tạp. Thuộc tính thật sự linh hoạt dùng cột `jsonb`.
- **Ghi lại quyết định**: comment trên bảng và cột (`COMMENT ON COLUMN orders.shipping_address IS 'Ảnh chụp địa chỉ lúc đặt, không cập nhật theo khách'`) giúp người sau không "sửa" nhầm thành tham chiếu.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây thường chỉ lộ ra khi dữ liệu đã lớn hoặc đã sai.

### 5.1 Khoá ngoại không có index

- **Triệu chứng:** xoá hoặc cập nhật khoá ở bảng cha chậm hàng giây, giữ khoá lâu; truy vấn "con của X" chậm.
- **Nguyên nhân:** PostgreSQL không tự tạo index cho cột FK ở bảng con; mỗi lần kiểm tra quét toàn bảng (mục 3.3).
- **Cách phát hiện:** truy vấn kiểm tra ở mục 4.5; `EXPLAIN ANALYZE DELETE` cho thấy thời gian trong trigger khoá ngoại.
- **Cách sửa:** `CREATE INDEX CONCURRENTLY` trên cột FK.

### 5.2 Tham chiếu thay vì ảnh chụp

- **Triệu chứng:** hoá đơn cũ hiển thị giá hoặc địa chỉ mới; doanh thu quá khứ thay đổi.
- **Nguyên nhân:** dữ liệu tại thời điểm giao dịch được đọc từ bảng gốc đang thay đổi (mục 3.5).
- **Cách phát hiện:** sửa giá một sản phẩm ở staging rồi xem lại đơn cũ.
- **Cách sửa:** chép giá, tên, địa chỉ vào bản ghi giao dịch lúc tạo.

### 5.3 Không có khoá ngoại

- **Triệu chứng:** dòng mồ côi, JOIN mất dòng, báo cáo lệch.
- **Nguyên nhân:** toàn vẹn tham chiếu chỉ dựa vào code ứng dụng; script hoặc lỗi bỏ qua nó.
- **Cách phát hiện:** truy vấn `NOT EXISTS` tìm dòng mồ côi.
- **Cách sửa:** dọn dữ liệu, thêm FK với `NOT VALID` + `VALIDATE` (mục 4.4).

### 5.4 Danh sách trong một cột

- **Triệu chứng:** tìm theo phần tử dùng `LIKE '%x%'`, chậm và khớp nhầm; không đếm, không ràng buộc được.
- **Nguyên nhân:** vi phạm 1NF (mục 3.4).
- **Cách phát hiện:** cột chứa dấu phẩy, truy vấn `LIKE` hai đầu `%`.
- **Cách sửa:** bảng nối; hoặc mảng/`jsonb` với index GIN khi chỉ là nhãn đơn giản.

### 5.5 Xoá mềm chặn UNIQUE

- **Triệu chứng:** không tạo lại được bản ghi có cùng khoá tự nhiên với bản ghi đã xoá.
- **Nguyên nhân:** `UNIQUE` tính cả dòng có `deleted_at` (mục 3.7).
- **Cách phát hiện:** lỗi `23505` khi đăng ký lại.
- **Cách sửa:** unique index một phần `WHERE deleted_at IS NULL` (MySQL: cột sinh + UNIQUE).

:::pitfall Khoá thay thế không chống trùng lặp nghiệp vụ
Bảng có `id bigint identity` vẫn có thể chứa hai sản phẩm cùng SKU, hai khách cùng email. Khoá tự nhiên luôn cần ràng buộc `UNIQUE` riêng; kiểm tra "đã tồn tại chưa" ở ứng dụng không đủ khi hai request chạy đồng thời.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn thiết kế chính.

**Chuẩn hoá hay phi chuẩn hoá:**

| | Chuẩn hoá (3NF) | Phi chuẩn hoá |
|---|---|---|
| Ghi | Đơn giản, một chỗ | Phải cập nhật nhiều chỗ |
| Đọc | Cần JOIN | Ít JOIN, nhanh hơn |
| Nhất quán | Tự nhiên | Cần cơ chế đồng bộ, đối soát |
| Dùng khi | Mặc định cho hệ thống giao dịch | Truy vấn nóng đã đo là chậm; báo cáo |

**Các cách xử lý xoá:**

| Cách | Ưu | Nhược |
|---|---|---|
| Xoá cứng + FK `NO ACTION` | Đơn giản, dữ liệu sạch | Mất lịch sử |
| Xoá cứng + bảng lưu trữ | Bảng chính gọn, vẫn có lịch sử | Thêm bước chuyển |
| Xoá mềm `deleted_at` | Khôi phục dễ | Mọi truy vấn phải lọc; UNIQUE cần index một phần |
| Trạng thái nghiệp vụ (`status = 'CLOSED'`) | Có ý nghĩa rõ | Chỉ hợp với thực thể có vòng đời |

**Cây quyết định nhanh:**

```text
Thêm một thông tin vào schema?
├─ Là một "thứ" có thuộc tính riêng, được tham chiếu từ nhiều nơi? → bảng riêng + khoá ngoại (có index)
├─ Là danh sách nhiều giá trị?                                    → bảng nối (hoặc mảng/jsonb nếu chỉ là nhãn)
├─ Là giá trị tại thời điểm giao dịch (giá, địa chỉ, tên)?        → chép vào bản ghi giao dịch
├─ Là số liệu dẫn xuất?  → tính khi đọc; chỉ lưu sẵn khi đo được chậm, kèm đồng bộ và đối soát
├─ Có khoá tự nhiên duy nhất?                                      → UNIQUE (một phần nếu xoá mềm)
└─ Có quy tắc "không bao giờ được sai"?                           → NOT NULL, CHECK, FK; tên ràng buộc rõ ràng
```

## 7. Góc phỏng vấn

Câu hỏi thiết kế schema thường bắt đầu bằng "thiết kế database cho một cửa hàng online", sau đó đào vào các quyết định cụ thể.

:::interview "Thiết kế bảng cho đơn hàng và sản phẩm. Bạn lưu giá ở đâu?"
**Cấu trúc câu trả lời:**

1. Thực thể và quan hệ: `customers` 1-n `orders` 1-n `order_items` n-1 `products`; `order_items` là bảng nối có thuộc tính `qty`, `unit_price`.
2. Giá ở **hai** chỗ với hai ý nghĩa: `products.price` là giá đang bán; `order_items.unit_price` là ảnh chụp giá lúc mua, không đổi khi giá sản phẩm đổi. Tương tự địa chỉ giao chép vào `orders`.
3. Khoá: PK thay thế `bigint`, `sku UNIQUE`; khoá ngoại có index (PostgreSQL không tự tạo).
4. Ràng buộc: `qty > 0`, `unit_price >= 0`, `status` trong tập giá trị, `ON DELETE CASCADE` chỉ cho `order_items`.
5. `orders.total` là phi chuẩn hoá có chủ đích, tính trong cùng transaction và đối soát định kỳ.

**Điểm cộng:** giải thích 3NF bằng ví dụ `category_name`; nhắc đo được 7 giây so với 2 ms khi thiếu index trên FK.

**Câu trả lời bị trừ điểm:** tính doanh thu từ `products.price` hiện tại.
:::

:::interview "Chuẩn hoá là gì? Khi nào bạn phi chuẩn hoá?"
**Trả lời:** Chuẩn hoá là tách bảng để mỗi sự thật lưu một chỗ, tránh dị thường cập nhật: 1NF mỗi ô một giá trị (không lưu danh sách trong chuỗi), 2NF cột phụ thuộc toàn bộ khoá ghép, 3NF không phụ thuộc bắc cầu (tên danh mục không nằm trong bảng sản phẩm). Phi chuẩn hoá khi một truy vấn quan trọng đã đo là chậm vì JOIN hoặc tính toán, và đã thử index trước: lưu sẵn tổng tiền đơn, số đơn của khách, kèm cơ chế đồng bộ (cùng transaction, trigger hoặc job) và đối soát. Phân biệt với dữ liệu ảnh chụp như giá lúc mua: đó không phải phi chuẩn hoá mà là một sự thật khác.

**Câu trả lời bị trừ điểm:** "chuẩn hoá càng cao càng tốt" hoặc "phi chuẩn hoá cho nhanh" mà không nói cách giữ đồng bộ.
:::

## Key takeaways

- Mỗi sự thật lưu một chỗ (3NF), trừ giá trị tại thời điểm giao dịch như giá lúc mua, địa chỉ giao: chép vào bản ghi giao dịch.
- Quan hệ n-n luôn là bảng nối; danh sách trong một cột chuỗi vi phạm 1NF và không truy vấn được tử tế.
- PK là khoá thay thế, khoá tự nhiên (email, SKU) vẫn cần UNIQUE để chống trùng lặp.
- PostgreSQL không tự index cột khoá ngoại: xoá 200 khách trên bảng con 1 triệu dòng mất 7,2 giây, có index còn 2 ms.
- Quy tắc nghiệp vụ "không bao giờ sai" là ràng buộc NOT NULL, CHECK, FK; thêm vào bảng lớn bằng NOT VALID rồi VALIDATE.
- Xoá mềm cần unique index một phần `WHERE deleted_at IS NULL`; phi chuẩn hoá cần cơ chế đồng bộ và đối soát.
