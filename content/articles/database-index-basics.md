---
id: art-database-index-basics
slug: database-index-basics
title: "Index B-Tree: cách hoạt động, composite index và khi nào index không được dùng"
summary: "Giải phẫu B-Tree (B+Tree) từ gốc: dữ liệu bảng và index được lưu trên đĩa (page 8 KB, TID) ra sao, cây tìm kiếm và cập nhật khi INSERT/UPDATE thế nào, bản chất composite index (leftmost prefix) và lý do DB bỏ qua index."
topic: database
subtopic: "Index"
level: basic
readTimeMin: 39
tags: [index, b-tree, composite-index, leftmost-prefix, seq-scan, selectivity]
updatedAt: 2026-12-17
relatedQuestions: [q-database-01, q-database-12]
relatedArticles: [database-query-execution-basics, database-index-advanced, spring-data-jpa-queries, database-schema-design]
---

Đánh một dòng `CREATE INDEX` đúng chỗ có thể kéo câu truy vấn từ 2,5 giây xuống còn 2 mili giây. Nhưng thực tế đi làm, rất nhiều lập trình viên rơi vào cảnh "đánh index theo thói quen": đã tạo index trên cột `email` mà database vẫn quét sạch cả bảng, hoặc tạo index gộp hai cột `(status, created_at)` rồi lọc theo `created_at` vẫn treo cứng. Muốn nhìn câu SQL là đoán ngay được database chạy nhanh hay chậm mà không phải học vẹt, bạn cần nhìn thấy tận mắt **dữ liệu nằm trên ổ đĩa như thế nào**, **cây B-Tree thực chất lưu cái gì bên trong**, và **database lần theo từng nhánh cây để tìm dòng dữ liệu ra sao**.

*(Đã nắm vững cấu trúc page và cây B+Tree? Bạn có thể lướt nhanh Mục 1–2 rồi nhảy sang Mục 3–6 để xem composite index, các trường hợp mất index, triển khai Flyway/Spring Boot và Checklist Review PR.)*

## 1. Tổng quan: dữ liệu lưu trên đĩa thế nào và vì sao cần Index

Mục này giải thích điều cốt lõi nhất trước khi nhắc tới B-Tree: khi bạn tạo một bảng chưa có index, database cất các dòng dữ liệu trên ổ đĩa ra sao, và vì sao tìm một dòng trong đó lại chậm đến vậy.

### 1.1 Bối cảnh thực tế và cách bảng lưu dữ liệu chưa có index

Bảng `orders` của hệ thống thương mại điện tử **ShopNow** có **20 triệu dòng**. Đội backend nhận được ba ticket báo chậm từ production:

1. API "Đơn hàng của tôi" (`WHERE customer_id = 42`) mất **2,5 giây** mỗi lần mở app.
2. Trang CSKH tìm khách theo email: cột `customers.email` đã có index, nhưng câu `WHERE lower(email) = 'an@x.vn'` vẫn quay gần 1,8 giây.
3. Trang vận hành đã đánh index `(status, created_at)`, nhưng câu lấy đơn hôm nay (`WHERE created_at >= '2026-12-17'`) không nhanh lên chút nào.

Để hiểu chuyện gì đang xảy ra, hãy nhìn xuống tầng lưu trữ vật lý của PostgreSQL (nên đọc kèm [Một câu SQL được thực thi thế nào](database-query-execution-basics)). Database **không** đọc/ghi từng dòng lẻ tẻ trên ổ đĩa, mà chia file dữ liệu của bảng (gọi là **heap**) thành các khối cố định gọi là **page** (mặc định **8 KB** trong PostgreSQL, **16 KB** trong MySQL InnoDB).

Khi đơn hàng mới được `INSERT` liên tục theo thời gian, PostgreSQL cứ nhét dòng mới vào page nào đang còn chỗ trống — hoàn toàn **không sắp xếp** theo `customer_id`:

```text
File dữ liệu bảng orders trên đĩa (Heap = dãy các Page 8 KB):
+------------------------+  +------------------------+
| Page 0                 |  | Page 1                 | ... Page 400k
| Slot 1: id=1, cust=91  |  | Slot 1: id=51, cust=18 |
| Slot 2: id=2, cust=42  |  | Slot 2: id=52, cust=70 |
| Slot 3: id=3, cust=204 |  | Slot 3: id=53, cust=42 |
+------------------------+  +------------------------+
          ^                                  ^
   TID: (page=0, slot=2)              TID: (page=1, slot=3)
```

Mỗi dòng nằm trong bảng có một địa chỉ vật lý chính xác gọi là **TID** (*Tuple ID*), viết dưới dạng `(số_page, vị_trí_slot)`. Ví dụ dòng `id=2` của khách `42` nằm ở TID `(0, 2)`, còn đơn tiếp theo của chính vị khách đó lại nằm tuốt ở TID `(1, 3)` hay `(385120, 7)`.

Khi bạn chạy `SELECT * FROM orders WHERE customer_id = 42` mà **không có index**, database không thể biết khách `42` đang nằm ở những page nào. Cách duy nhất của nó là chạy **Seq Scan** (*Sequential Scan* — quét tuần tự): lôi toàn bộ **400.000 page** (khoảng 3,2 GB dữ liệu) từ đĩa lên kiểm tra từng dòng một, chỉ để nhặt ra đúng 30 đơn hàng của khách `42`.

### 1.2 Index là gì và đứng ở đâu so với bảng gốc

**Index** là một cấu trúc dữ liệu **tách riêng khỏi bảng**, được database lưu thành các page 8 KB riêng trên đĩa và tự động cập nhật mỗi khi bảng có thay đổi. Thay vì giữ cả dòng dữ liệu nặng nề, một index trên cột `customer_id` chỉ rút trích đúng hai thông tin: **(giá trị của cột `customer_id`, địa chỉ TID trỏ về dòng gốc trong heap)**, rồi giữ toàn bộ danh sách đó **luôn được sắp xếp tăng dần**.

```text
   [ INDEX trên customer_id ]            [ BẢNG orders (Heap) ]
 (Chỉ lưu: khoá đã xếp + TID)          (Lưu mọi cột, không xếp)
 +---------------------------+         +----------------------+
 | cust = 18 --> TID (1, 1)  | ------> | Page 1, Slot 1: full |
 | cust = 42 --> TID (0, 2)  | ---+    +----------------------+
 | cust = 42 --> TID (1, 3)  | -+ +--> | Page 0, Slot 2: full |
 | cust = 91 --> TID (0, 1)  |  |      +----------------------+
 +---------------------------+  +----> | Page 1, Slot 3: full |
                                       +----------------------+
```

Nhờ danh sách trong index đã được sắp xếp, mọi đơn hàng của `cust = 42` giờ nằm sát cạnh nhau. Database nhảy thẳng tới chỗ `cust = 42` trong index, lấy ra danh sách TID `(0, 2)`, `(1, 3)`..., rồi mở đúng những page đó trong bảng `orders` để lấy dữ liệu — không cần đụng tới 399.970 page còn lại.

Trong PostgreSQL, khi bạn khai báo `PRIMARY KEY` hoặc ràng buộc `UNIQUE`, database **tự động** tạo sẵn một index B-Tree ở hậu trường để kiểm tra trùng lặp thật nhanh. Ngược lại, khai báo khoá ngoại (`FOREIGN KEY`) ở PostgreSQL **không** tự sinh index — một bẫy rất nhiều dev Java/JPA hay dính.

## 2. Giải phẫu B-Tree: cấu trúc lưu trữ, tìm kiếm và ghi dữ liệu

Mục này đi thẳng vào chủ thể chính của bài: **cây B-Tree là cái gì**, bên trong nó tổ chức các tầng dữ liệu ra sao, vì sao tìm giữa 20 triệu dòng chỉ tốn 3–4 lần đọc page, và khi bạn `INSERT` một dòng mới thì index biến đổi thế nào.

### 2.1 B-Tree (thực chất là B+Tree) là gì và lưu trữ dữ liệu ra sao

Khi gõ `CREATE INDEX ON orders (customer_id)`, cả PostgreSQL lẫn MySQL đều tạo index kiểu **B-Tree** theo mặc định. Về mặt khoa học máy tính, cấu trúc được các hệ quản trị CSDL cài đặt thực chất là **B+Tree** (biến thể tối ưu cho ổ đĩa của B-Tree, trong đó chữ **B** đại diện cho *Balanced* — cây tự cân bằng, mọi nhánh từ gốc xuống lá luôn dài bằng nhau).

Vì sao không lưu chỉ mục thành một mảng phẳng đã sắp xếp, hay dùng cây nhị phân (*Binary Search Tree*) như học trên trường?
- Nếu lưu thành **mảng phẳng**: mỗi lần `INSERT` khách hàng mới vào giữa, bạn phải dịch chuyển hàng triệu phần tử phía sau trên ổ đĩa — quá chậm.
- Nếu dùng **cây nhị phân** (mỗi nút chỉ rẽ tối đa 2 nhánh): với 20 triệu dòng, cây cao tới `log₂(20.000.000) ≈ 25` tầng, tức là phải nhảy đọc ổ đĩa 25 lần cho một câu truy vấn.

**B+Tree** giải quyết gọn cả hai vấn đề bằng cách **gói mỗi nút (node) của cây vừa khít vào một page 8 KB** trên đĩa, cho phép một nút chứa **hàng trăm khoá** và rẽ ra hàng trăm nhánh cùng lúc. Cây gồm đúng 3 loại page với nhiệm vụ tách biệt rõ ràng:

```text
               [ Root Page:  100 | 500 ]                 (Tầng 1)
               /            |           \
              v             v            v
  [Branch: 30|70]   [Branch: 250|400]  [Branch: 700|900] (Tầng 2)
   /      |     \
  v       v      v
+-------+ +---------+ +---------+
|Leaf 10| |Leaf 11  | |Leaf 12  |                        (Tầng 3)
|18(1,1)|<->|30(8,4)|<->|70(4,2)|<-> ... (nối 2 chiều)
|25(5,2)| |42(0,2)  | |91(0,1)  |
+-------+ |42(1,3)  | +---------+
          |55(9,1)  |
          +---------+
             |   |
             v   v
     Heap Page 0, Page 1 (đọc dòng thật của đơn hàng)
```

Nhìn vào mô hình trên, bạn sẽ nắm được 3 đặc tính sống còn của B+Tree:

1. **Root Page (nút gốc) và Branch Page (nút nhánh trung gian) chỉ giữ "biển chỉ đường":** Chúng không chứa TID của dòng dữ liệu, mà chỉ chứa các cặp `(khoá phân cách, con trỏ tới page con)`. Ví dụ ở Root `[100 | 500]`: mọi khoá `< 100` đi sang nhánh trái, từ `100..499` đi nhánh giữa, `>= 500` đi nhánh phải.
2. **Leaf Page (nút lá) mới là nơi chứa toàn bộ dữ liệu index:** Mọi khoá đều xuất hiện ở tầng lá theo thứ tự sắp xếp tăng dần, đi kèm địa chỉ vật lý **TID** trỏ sang bảng heap (ví dụ `42:(0,2)` và `42:(1,3)`).
3. **Các Leaf Page nối với nhau thành danh sách liên kết hai chiều (`<->`):** Mỗi page lá giữ con trỏ sang page lá liền trái và liền phải. Nhờ sợi dây nối ngang này, khi cần quét một khoảng rộng hoặc đọc ngược (`ORDER BY ... DESC`), database chỉ cần đi từ gốc xuống đúng một lá đầu tiên rồi cứ thế trượt ngang sang các lá kế tiếp mà không phải leo ngược lên cây.

**Con số thực tế giúp bạn hình dung tốc độ:** Một mục index cho cột `BIGINT` (8 byte khoá + 6 byte TID + vài byte header) chỉ tốn khoảng **16–24 byte**. Một page 8 KB chứa thoải mái **~300–400 mục** (gọi là hệ số rẽ nhánh **fan-out**).
- Cây cao **3 tầng** quản lý được `300³ = 27.000.000` dòng.
- Cây cao **4 tầng** quản lý tới `300⁴ = 8,1 tỷ` dòng!

Hơn nữa, Root page và các Branch page ở tầng 1–2 rất nhỏ và truy vấn nào cũng đi qua nên gần như **nằm sẵn 100% trên RAM** (buffer pool). Dù bảng của bạn phình từ 1 triệu lên 100 triệu dòng, tìm một khoá qua B-Tree cũng chỉ đọc khoảng **3–4 page** (độ phức tạp **O(log N)**), trong đó thường chỉ tốn 1 lần đọc đĩa ở tầng lá.

### 2.2 Từng bước tìm kiếm dữ liệu trên B-Tree (`=`, khoảng `BETWEEN`, `ORDER BY`)

Hãy theo dõi từng bước động cơ thực thi (Executor) chạy câu `SELECT id, total FROM orders WHERE customer_id = 42` qua sơ đồ luồng dưới đây:

```flow
title: Luồng tìm kiếm customer_id = 42 qua B-Tree và Heap
actors: Executor, Root/Branch (RAM), Leaf Page 11, Heap Table
Executor -> Root/Branch (RAM): Tìm khoá 42 | Đọc Root [100|500]: 42 < 100 -> rẽ nhánh trái xuống Branch [30|70].
Root/Branch (RAM) -> Root/Branch (RAM): So sánh 30 <= 42 < 70 | Chọn nhánh giữa trỏ thẳng tới Leaf Page 11.
Root/Branch (RAM) --> Executor: Trỏ tới Leaf Page 11 | Tốn 2 bước so sánh siêu nhanh trên RAM.
Executor -> Leaf Page 11: Tìm nhị phân khoá 42 trong page lá | Các mục bằng 42 nằm liền kề nhau.
Leaf Page 11 --> Executor: Trả về TID (0,2) và (1,3) | Dừng ngay khi gặp khoá 55 > 42.
Executor -> Heap Table: Nhảy tới Page 0 Slot 2 & Page 1 Slot 3 | Kiểm tra MVCC visibility và đọc cột id, total.
Heap Table --> Executor: Trả về 2 dòng đơn hàng | Tổng cộng chỉ đọc 3 page index + 2 page dữ liệu!
```

Từ cơ chế trên, bạn suy ra ngay vì sao B-Tree phục vụ cực tốt cho **5 kiểu thao tác** mà không cần thuộc lòng:

- **Tìm chính xác (`WHERE customer_id = 42`):** Leo từ Root → Branch → Leaf lấy TID rồi đọc Heap.
- **Tìm theo khoảng (`WHERE created_at >= '2026-12-01' AND created_at < '2026-12-18'`):** Leo cây tìm điểm bắt đầu `2026-12-01` ở một Leaf Page, rồi đi dọc theo con trỏ liên kết ngang qua các Leaf tiếp theo cho tới khi chạm `2026-12-18`.
- **Tìm tiền tố chuỗi (`WHERE code LIKE 'ORD2026%'`):** Bản chất cũng là tìm khoảng từ `'ORD2026'` tới `'ORD2027'` trên chuỗi đã sắp xếp theo bảng chữ cái (lưu ý trên PostgreSQL với collation khác `'C'`, cần tạo index kèm `varchar_pattern_ops` / `text_pattern_ops`).
- **Sắp xếp không tốn Sort (`ORDER BY created_at DESC LIMIT 20`):** Dù index mặc định tạo chiều tăng dần (`ASC`), nhờ liên kết hai chiều ở tầng lá, database đi thẳng xuống lá ngoài cùng bên phải rồi đọc lùi 20 mục đầu tiên — bỏ qua hoàn toàn bước gom dữ liệu ra RAM/đĩa để sort.
- **JOIN và kiểm tra `UNIQUE`:** Tra cứu dòng khớp bên bảng được join theo khoá ngoại hoặc phát hiện khoá trùng trong vài micro giây.

**Điểm đắt nhất của Index Scan nằm ở bước cuối (nhảy vào Heap):** Trong PostgreSQL, bản thân mục index không lưu thông tin transaction nào đang còn sống (cơ chế MVCC), nên lấy được 30 TID ở lá xong, database vẫn phải nhảy vào tối đa 30 page rời rạc của bảng heap để kiểm tra dòng đó còn hiệu lực không và lấy các cột còn lại. Nếu index chứa sẵn toàn bộ cột trong câu `SELECT`, bạn có thể tối ưu thành **Covering Index** (`INCLUDE`) để đạt **Index-Only Scan** — chi tiết ở bài [Index nâng cao](database-index-advanced).

### 2.3 Khác biệt sống còn ở tầng lá: PostgreSQL (Non-clustered) vs MySQL InnoDB (Clustered)

Đây là điểm rất hay bị hỏi xoáy khi phỏng vấn Senior Java Backend làm việc với cả PostgreSQL lẫn MySQL:

```text
PostgreSQL (mọi index đều là Non-clustered):
  Leaf của PK Index  : [ id=2 | TID (0,2) ] ---+
                                               +-> Heap P0: [cả dòng]
  Leaf của Index phụ : [ cust=42 | TID (0,2) ]-+

MySQL InnoDB (bảng CHÍNH LÀ cây B+Tree của Primary Key):
  Leaf Clustered PK  : [ id=2 | cust=42 | status='PAID' | total=500 ]
                              ^
  Leaf của Index phụ : [ cust=42 | pk_id=2 ] (lưu PK, không lưu TID)
```

- **PostgreSQL:** Bảng dữ liệu nằm riêng ở **Heap** (không sắp xếp). Mọi B-Tree index (kể cả Primary Key) đều bình đẳng nhau: nút lá đều lưu `TID` trỏ thẳng vào Heap (chỉ đi cây 1 lần).
- **MySQL InnoDB:** Không có Heap riêng. Bản thân bảng dữ liệu **chính là cây B+Tree của Primary Key** (**Clustered Index**), nút lá của nó chứa nguyên toàn bộ các cột của dòng. Còn mọi **index phụ** (*Secondary Index*) ở nút lá chỉ lưu **giá trị của Primary Key** (không lưu địa chỉ page vật lý để khi dòng di chuyển không phải sửa lại các index phụ). Hệ quả: tìm qua index phụ trong MySQL phải **đi cây 2 lần** (đi cây index phụ lấy `id`, rồi đem `id` đi tiếp cây Clustered PK để lấy dòng); và nếu bạn dùng Primary Key to như `VARCHAR(36)` chứa UUID, mọi index phụ trong bảng đó đều bị phình to theo!

### 2.4 Chuyện gì xảy ra khi đánh index và ghi dữ liệu (`INSERT` / `UPDATE` / `DELETE`)

Index giúp đọc nhanh gấp hàng trăm lần, nhưng không có bữa trưa miễn phí. Mỗi lần bạn ghi dữ liệu, database phải bảo trì sự sắp xếp và cân bằng của toàn bộ các cây B-Tree gắn trên bảng đó:

```flow
title: Luồng INSERT đơn hàng mới và tách trang (Page Split) trên B-Tree
actors: App (INSERT), Heap Table, B-Tree Leaf, B-Tree Parent
App (INSERT) -> Heap Table: Ghi dòng mới (id=99, cust=42) | Cấp slot mới ở Heap, sinh ra TID (805, 4).
Heap Table -> B-Tree Leaf: Chèn cặp (42, TID 805,4) vào đúng vị trí sắp xếp | Tìm xuống Leaf Page 11 đang chứa dải [30..69].
B-Tree Leaf -> B-Tree Leaf: Page 11 đã đầy cứng 8 KB! | Kích hoạt Page Split: cấp thêm Leaf Page 99 mới.
B-Tree Leaf -> B-Tree Leaf: Chia đôi 50% khoá cao sang Page 99, nối lại liên kết <-> | Cả hai page giờ chỉ đầy ~50%.
B-Tree Leaf -> B-Tree Parent: Đẩy khoá phân cách mới lên Branch cha | Ghi WAL log cho toàn bộ các page vừa sửa.
```

Bốn chi phí ghi trực tiếp mà một backend developer phải nắm khi thiết kế bảng:

1. **`INSERT` và hiện tượng Page Split (vì sao UUIDv4 làm nát B-Tree):** Nếu khoá tăng dần (`BIGSERIAL`, `UUIDv7` theo thời gian), mục mới luôn chèn nối đuôi vào Leaf Page ngoài cùng bên phải — cực nhanh, các page đầy gọn ~90% và nằm gọn trên RAM. Ngược lại, nếu dùng **`UUIDv4` ngẫu nhiên** làm Primary Key hoặc cột index trên bảng lớn, mỗi lệnh `INSERT` bắn ngẫu nhiên vào một page lá bất kỳ trên đĩa (gây cache miss liên tục), làm các page đầy đột ngột và kích hoạt **Page Split** (chia đôi page) khắp nơi — khiến cây index phình to gấp rưỡi (độ lấp đầy chỉ còn ~50–65%) và tốc độ ghi tụt thê thảm.
2. **`UPDATE` trong PostgreSQL và HOT Update:** Vì kiến trúc MVCC, `UPDATE` một dòng trong PostgreSQL thực chất là tạo một bản ghi mới với TID mới trên Heap. Nếu vậy, PostgreSQL phải chèn thêm mục TID mới vào **tất cả** các index của bảng (kể cả index trên cột không sửa)! May mắn có ngoại lệ gọi là **HOT Update** (*Heap-Only Tuple*): nếu không có cột nào đang được đánh index bị sửa *và* page heap hiện tại còn chỗ trống, bản ghi mới được móc nối ngay trong cùng page nên không phải chạm vào bất kỳ B-Tree nào. Càng đánh nhiều index tràn lan trên các cột hay cập nhật (`updated_at`, `status`), bạn càng tự tay giết chết cơ hội HOT Update.
3. **`DELETE` không xoá ngay khỏi B-Tree:** Mục index chỉ được đánh dấu chết và đợi tiến trình `VACUUM` dọn sau; xoá/sửa quá nhiều mà autovacuum không kịp có thể gây phình index (*index bloat*).
4. **Tốn gấp bội WAL và RAM:** Mọi thay đổi trên page index đều phải ghi vào **WAL** (*Write-Ahead Log*), làm tăng I/O đĩa, dung lượng backup và băng thông kéo sang Read Replica.

## 3. Composite Index và ba chế độ quét của Query Planner

Hiểu rõ B-Tree sắp xếp dữ liệu ở tầng lá rồi, giờ ta sang hai câu hỏi thực chiến tiếp theo: đánh một index trên nhiều cột (**Composite Index**) thì bên trong lá lưu thế nào, và dựa vào đâu mà bộ tối ưu truy vấn (**Query Planner**) chọn cách đọc dữ liệu?

### 3.1 Composite Index lưu trữ thế nào và bản chất quy tắc Leftmost Prefix

Khi bạn tạo index trên hai cột `CREATE INDEX idx_orders_status_created ON orders (status, created_at)`, database **không** tạo hai cây riêng biệt. Nó tạo **duy nhất một cây B+Tree**, trong đó khoá ở tầng lá là cặp `(status, created_at)` được sắp xếp y hệt như danh bạ điện thoại sắp theo `(Họ, Tên)`: **sắp theo cột thứ nhất (`status`) trước; chỉ những dòng nào có cùng `status` mới được sắp tiếp theo `created_at`**.

Hãy nhìn trực tiếp dữ liệu nằm trong các Leaf Page của index `(status, created_at)`:

```text
Chuỗi Leaf Page của Composite Index (status, created_at):
+---------------------------------+ +--------------------------------+
| Leaf Page 1                     | | Leaf Page 2                    |
| ('CANCELLED','2026-12-01')->TID | | ('NEW', '2026-12-17') -> TID   |
| ('CANCELLED','2026-12-17')->TID |<->| ('PAID','2026-11-20') -> TID |
| ('NEW',      '2026-12-02')->TID | | ('PAID','2026-12-17') -> TID   |
+---------------------------------+ +--------------------------------+
```

Nhìn thẳng vào hai page lá trên, bạn sẽ tự giải thích được **quy tắc tiền tố trái nhất (Leftmost Prefix)** mà không cần học vẹt:

- `WHERE status = 'PAID'`: **Dùng tốt.** Cây dẫn thẳng tới đầu đoạn `'PAID'` ở Leaf Page 2 rồi đọc liền mạch hết đoạn `'PAID'`.
- `WHERE status = 'PAID' AND created_at >= '2026-12-17'`: **Dùng cực tốt.** Nhảy thẳng tới đoạn `'PAID'`, bên trong đoạn đó `created_at` đã xếp tăng dần nên nhảy trúng ngay mốc `2026-12-17` và đọc tới cuối đoạn `'PAID'`. (Lưu ý: trong câu `WHERE`, bạn viết `created_at` trước hay `status` trước đều như nhau vì Planner tự sắp xếp lại biểu thức `AND`; thứ quyết định là **thứ tự cột lúc `CREATE INDEX`**).
- `WHERE created_at >= '2026-12-17'` (thiếu cột đầu `status`): **Không tìm kiếm trên cây được!** Bạn thấy đấy, ngày `'2026-12-17'` nằm rải rác ở cuối đoạn `'CANCELLED'` (Leaf 1), cuối đoạn `'NEW'` (Leaf 2) và cuối đoạn `'PAID'` (Leaf 2). Không có một nhánh cố định nào trên Root/Branch dẫn tới ngày `2026-12-17` cả! Đó chính là nguyên nhân khiến ticket thứ 3 của ShopNow ở Mục 1.1 vẫn chạy chậm. *(Chú thích phiên bản: MySQL 8.0.13+ và PostgreSQL 18+ có bổ sung cơ chế **Index Skip Scan** để tự nhảy cóc qua từng giá trị distinct của cột đầu khi cột đầu có rất ít giá trị, nhưng chi phí vẫn cao hơn nhiều so với đặt đúng cột lên đầu).*

**Công thức vàng chọn thứ tự cột cho Composite Index:**

> Đặt các cột lọc **so sánh bằng (`=`)** lên trước, rồi mới tới cột **lọc theo khoảng (`>`, `<`, `BETWEEN`)** hoặc cột **`ORDER BY`** ở phía sau.

Vì sao cột khoảng phải đứng sau? Giả sử bạn đánh ngược lại thành `(created_at, status)` cho câu `WHERE created_at >= '2026-12-01' AND status = 'PAID'`. Sau khi nhảy tới mốc `2026-12-01`, mọi ngày khác nhau từ mùng 1 tới ngày 17 đều có `status` trộn lẫn lộn (`CANCELLED`, `NEW`, `PAID` lặp lại ở từng ngày). Cột `status` đứng sau phép so sánh khoảng `>=` không còn nằm liền một khối nữa, buộc database phải đọc quét toàn bộ các mục index từ `2026-12-01` trở đi rồi lọc thủ công từng mục!

Còn nếu có hai cột đều so sánh bằng (ví dụ `WHERE shop_id = ? AND status = ?`), đặt cột có **độ chọn lọc cao hơn** (`shop_id` — hàng chục nghìn giá trị) lên trước `status` (chỉ 4 giá trị) thường tiện lợi hơn vì index `(shop_id, status)` kiêm luôn vai trò phục vụ các câu truy vấn chỉ lọc riêng theo `shop_id`.

### 3.2 Ba chiến lược đọc của PostgreSQL: Seq Scan, Index Scan và Bitmap Heap Scan

Khi đọc `EXPLAIN ANALYZE`, nhiều lập trình viên thấy không phải `Index Scan` là hoảng, tưởng index bị lỗi. Thực tế PostgreSQL có **3 cách đọc** tuỳ theo số lượng dòng ước tính trả về (**selectivity** — tỉ lệ dòng khớp điều kiện càng nhỏ thì độ chọn lọc càng cao):

```text
Số dòng khớp:  Rất ít (vài chục)    Vừa (vài nghìn)     Lớn (>10-20%)
               +---------------+  +------------------+  +------------+
Chiến lược  :  |  Index Scan   |  | Bitmap Heap Scan |  |  Seq Scan  |
               +---------------+  +------------------+  +------------+
Cách đọc đĩa:  Nhảy đọc Heap      Gom TID -> sắp theo   Đọc tuần tự cả
               theo từng TID      số Page -> đọc 1 lần  bảng từ đầu
```

1. **Index Scan (lấy rất ít dòng, hoặc cần sẵn thứ tự cho `ORDER BY ... LIMIT`):** Tìm thấy TID nào ở lá là nhảy sang đọc Heap page đó ngay. Trả kết quả đúng thứ tự index, nhưng nếu khớp 20.000 dòng nằm rải rác thì phải nhảy đĩa ngẫu nhiên (*random I/O*) 20.000 lần, thậm chí đọc đi đọc lại cùng một Heap page nhiều lần.
2. **Bitmap Index Scan + Bitmap Heap Scan (lấy vài nghìn đến vài chục nghìn dòng):** Khắc phục nhược điểm nhảy ngẫu nhiên của Index Scan qua 2 pha:
   - *Pha 1 (`Bitmap Index Scan`):* Quét B-Tree lấy toàn bộ TID khớp, dựng một bản đồ bit (**bitmap**) trên RAM đánh dấu những Heap page nào cần đọc (và có thể gộp kết quả từ 2 index riêng biệt bằng phép `BitmapAnd` / `BitmapOr`!).
   - *Pha 2 (`Bitmap Heap Scan`):* Đọc các Heap page đã đánh dấu **theo đúng thứ tự số page tăng dần** (biến random I/O thành gần như đọc tuần tự, mỗi page chỉ đọc đúng 1 lần). Đánh đổi là thứ tự sắp xếp của index bị mất, và nếu bitmap to vượt quá `work_mem` nó sẽ chuyển sang chế độ `lossy` (chỉ nhớ số page chứ không nhớ từng dòng, phải lọc lại bằng `Recheck Cond`).
3. **Seq Scan (bảng quá nhỏ vài trăm dòng, hoặc điều kiện lấy phần lớn bảng):** Đọc một mạch từ page 0 đến cuối bảng, tận dụng tối đa cơ chế đọc trước (*read-ahead*) của hệ điều hành và SSD.

Query Planner chọn chiến lược hoàn toàn bằng **bài toán chi phí (cost-based)**: mặc định PostgreSQL tính 1 page đọc tuần tự `seq_page_cost = 1.0`, còn 1 page nhảy ngẫu nhiên `random_page_cost = 4.0` (trên ổ SSD hiện đại, DBA thường hạ `random_page_cost` xuống `1.1–1.5` để phản ánh đúng tốc độ đọc ngẫu nhiên nhanh của SSD).

## 4. Vì sao đã tạo Index nhưng Database vẫn bỏ qua?

Mục này tổng hợp trọn bộ **6 thủ phạm kinh điển** khiến index bạn tạo nằm im không được dùng trên production, giải thích từ đúng bản chất cây B+Tree đã học ở Mục 2–3:

| Thủ phạm | Ví dụ gây mất index | Vì sao B-Tree bó tay? | Cách sửa thực chiến |
|---|---|---|---|
| **1. Bọc hàm / tính toán trên cột** | `WHERE lower(email) = 'an@x.vn'` hoặc `WHERE created_at::date = '2026-12-17'` | Cây sắp xếp theo giá trị gốc `'An@x.vn'`, không biết `lower(...)` nằm ở nhánh nào | Chuẩn hoá chữ thường lúc ghi, tạo **expression index** `ON customers (lower(email))`, hoặc đổi sang khoảng `>=` và `<` trên cột gốc |
| **2. `LIKE` có `%` ở đầu** | `WHERE email LIKE '%@gmail.com'` | Không có tiền tố chữ cái đầu để rẽ nhánh từ Root xuống Leaf | Dùng tiền tố `LIKE 'an%'`, lưu thêm cột đảo ngược chuỗi, hoặc dùng GIN index `pg_trgm` cho tìm chuỗi con |
| **3. Ép kiểu ngầm lên cột (Type mismatch)** | MySQL: `phone VARCHAR(20)` nhưng chạy `WHERE phone = 8490123` (truyền số). PG: cột `BIGINT` truyền `BigDecimal` | DB buộc phải ép kiểu **từng giá trị cột** (tương đương bọc hàm `CAST(col AS ...)` lên cột) | Truyền đúng kiểu dữ liệu từ Java/JDBC; lưu ý trên PG so cột `TEXT` với số sẽ báo lỗi ngay, nhưng truyền `setBigDecimal` vào cột `BIGINT` sẽ âm thầm mất index! |
| **4. Đứt Leftmost Prefix** | Có index `(status, created_at)` nhưng chạy `WHERE created_at >= ?` | Khoá `created_at` bị chia cắt rải rác dưới từng nhóm `status` | Tạo thêm index bắt đầu bằng `created_at` hoặc đảo thứ tự cột nếu phù hợp tập truy vấn |
| **5. Độ chọn lọc thấp (Low selectivity)** | `WHERE status = 'PAID'` khi **90%** đơn trong bảng đều là `PAID` | Đọc B-Tree rồi nhảy ngẫu nhiên vào gần hết 400.000 page đắt gấp nhiều lần đọc tuần tự `Seq Scan` | Bình thường (Planner chọn `Seq Scan` là **đúng**!). Nếu chỉ hay tìm 0,2% đơn `'PENDING'`, dùng **Partial Index** `WHERE status = 'PENDING'` |
| **6. Bảng quá nhỏ hoặc Statistics cũ** | Test trên máy dev chỉ có 300 dòng; hoặc vừa import 5 triệu dòng chưa `ANALYZE` | 300 dòng nằm gọn trong 4–5 page nên đọc thẳng bảng rẻ hơn đi qua cây; hoặc `pg_stats` tưởng bảng vẫn rỗng | Luôn test `EXPLAIN` trên tập dữ liệu sát kích thước thật; chạy `ANALYZE orders;` sau khi bulk load dữ liệu lớn |

## 5. Triển khai thực tế và kiểm thử trong Spring Boot

Mục này giải quyết dứt điểm 3 truy vấn chậm của ShopNow ở Mục 1.1, kiểm chứng bằng `EXPLAIN ANALYZE`, đưa vào Flyway không downtime và viết integration test với Testcontainers.

### 5.1 Tối ưu 3 truy vấn chậm và đọc `EXPLAIN ANALYZE`

**Bài toán 1 — Màn hình "Đơn hàng của tôi" lọc theo khách và lấy 20 đơn mới nhất:**
Thay vì chỉ đánh index đơn trên khoá ngoại `(customer_id)` rồi bắt DB phải tự sort toàn bộ đơn của khách, ta đánh luôn một **Composite Index** phục vụ trọn cả lọc lẫn sắp xếp:

```sql
-- Cột "=" (customer_id) đứng trước, cột ORDER BY (created_at) đứng sau
CREATE INDEX CONCURRENTLY idx_orders_customer_created
    ON orders (customer_id, created_at DESC);

EXPLAIN (ANALYZE, BUFFERS)
SELECT id, status, total, created_at
FROM orders
WHERE customer_id = 42
ORDER BY created_at DESC
LIMIT 20;
```

So sánh kết quả thực thi trước và sau khi có index (số liệu minh hoạ trên bảng 20 triệu dòng):

```text
TRƯỚC (quét 400.000 page + Sort, mất ~2.480 ms):
Limit  (actual time=2481.10..2481.12 rows=20 loops=1)
  -> Sort  (actual time=2481.09..2481.10 rows=20 loops=1)
       -> Seq Scan on orders  (actual time=0.03..2480.50 rows=30)
            Filter: (customer_id = 42)
            Rows Removed by Filter: 19999970
            Buffers: shared hit=12040 read=387960

SAU (chạm đúng 23 page, bỏ hẳn bước Sort, còn ~0,09 ms):
Limit  (actual time=0.03..0.09 rows=20 loops=1)
  -> Index Scan using idx_orders_customer_created on orders
       (actual time=0.03..0.08 rows=20 loops=1)
       Index Cond: (customer_id = 42)
       Buffers: shared hit=23
```

Để ý dòng `Index Cond: (customer_id = 42)` và việc nút `Sort` biến mất hoàn toàn: database leo B-Tree xuống đúng khách `42`, đọc 20 dòng đầu tiên đã xếp sẵn từ mới tới cũ rồi dừng ngay lập tức (`Buffers: shared hit=23` page thay vì 400.000 page). Hơn nữa, nhờ quy tắc leftmost prefix, `idx_orders_customer_created` kiêm luôn nhiệm vụ của index đơn `(customer_id)` nên bạn không cần giữ index đơn nữa.

**Bài toán 2 & 3 — Gỡ hàm trên cột và xử lý tìm kiếm đơn theo ngày:**

```sql
-- SAI: ép kiểu ::date lên cột làm chết index trên created_at
SELECT id, total FROM orders WHERE created_at::date = '2026-12-17';

-- ĐÚNG: đổi sang khoảng nửa mở [đầu ngày, đầu ngày hôm sau) trên cột gốc
SELECT id, total
FROM orders
WHERE created_at >= TIMESTAMPTZ '2026-12-17 00:00:00+07'
  AND created_at <  TIMESTAMPTZ '2026-12-18 00:00:00+07';

-- Cho tìm kiếm email không phân biệt hoa thường (nếu chưa chuẩn hoá lúc ghi):
CREATE INDEX CONCURRENTLY idx_customers_email_lower ON customers (lower(email));
```

Với truy vấn báo cáo của đội vận hành lọc thuần theo `created_at` (không có `status`), ta tạo thêm một index riêng trên `(created_at)` để không bị vướng cột `status` đứng đầu ở index `(status, created_at)`.

### 5.2 Đưa Index vào Flyway an toàn trên Production (Zero-downtime)

Trong dự án Spring Boot, tuyệt đối không dựa vào `@Table(indexes = ...)` với `ddl-auto: update` trên production, và càng không chạy `CREATE INDEX` thường trên bảng hàng chục triệu dòng vào giờ cao điểm — vì lệnh `CREATE INDEX` chuẩn trên PostgreSQL sẽ giữ khoá chặn toàn bộ `INSERT / UPDATE / DELETE` vào bảng suốt nhiều phút tạo cây!

Luôn dùng `CREATE INDEX CONCURRENTLY` đặt riêng trong một file migration của Flyway:

```sql
-- src/main/resources/db/migration/V24__add_orders_customer_created_idx.sql
-- Đặt một mình 1 file để Flyway tự chạy ngoài transaction block
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_orders_customer_created
    ON orders (customer_id, created_at DESC);
```

Hai lưu ý vận hành cực kỳ quan trọng với `CONCURRENTLY`:
- **Không chạy được bên trong transaction:** Flyway tự phát hiện từ khoá `CREATE INDEX CONCURRENTLY` để tắt transaction cho file đó, với điều kiện bạn **không gộp chung** các câu `ALTER TABLE` hay `INSERT` khác vào cùng file.
- **Kiểm tra index `INVALID` nếu deploy đứt gãy:** Nếu quá trình dựng index ngầm gặp lỗi (ví dụ deadlock hoặc hủy giữa chừng), PostgreSQL có thể để lại một cái vỏ index mang trạng thái `INVALID` (không được dùng khi đọc nhưng vẫn làm chậm khi ghi, và lần chạy lại có `IF NOT EXISTS` sẽ bỏ qua không tạo lại!). Sau khi rollout, luôn kiểm tra bằng câu lệnh:

```sql
SELECT indexrelid::regclass AS invalid_index
FROM pg_index
WHERE NOT indisvalid;
```

### 5.3 Viết Integration Test chống mất Index với Spring Boot & Testcontainers

Trong code Java/Spring Data JPA, những lỗi như truyền nhầm `BigDecimal` vào cột `BIGINT` hay bọc `LOWER(...)` trong `@Query` thường vượt qua mọi bài unit test nhưng lại gây `Seq Scan` trên production. Bạn có thể khoá chặt kế hoạch thực thi của các query sống còn ngay trên CI bằng JUnit 5 + Testcontainers:

```java
@SpringBootTest
@Testcontainers
class OrderIndexPlanIT {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired JdbcClient jdbc;

    @Test
    void findRecentOrdersByCustomerUsesCompositeIndexWithoutSort() {
        // Trên tập test ít dòng, tắt tạm seqscan trong session để ép kiểm tra khả năng dùng index
        List<String> planLines = jdbc.sql("SET LOCAL enable_seqscan = off; " +
                "EXPLAIN SELECT id, status, created_at FROM orders " +
                "WHERE customer_id = :cid ORDER BY created_at DESC LIMIT 20")
            .param("cid", 42L) // đúng kiểu Long -> BIGINT
            .query(String.class)
            .list();

        String plan = String.join("\n", planLines);
        assertThat(plan).contains("Index Scan using idx_orders_customer_created");
        assertThat(plan).doesNotContain("Sort");
    }
}
```

Mẹo `SET LOCAL enable_seqscan = off` (chỉ có hiệu lực trong phạm vi transaction của bài test) giúp bạn kiểm chứng ngay xem câu SQL và kiểu tham số từ Java có khớp với B-Tree index hay không mà không cần phải seed hàng trăm nghìn dòng giả vào container mỗi lần chạy CI.

## 6. Bẫy thường gặp và sự cố

### 6.1 Quên đánh Index cho cột khoá ngoại (`FOREIGN KEY`) trên PostgreSQL

- **Triệu chứng:** Không chỉ truy vấn `JOIN` chậm, mà thao tác `DELETE` hoặc `UPDATE` khoá chính ở bảng cha (`customers`) bỗng dưng treo hàng giây, làm nghẽn connection pool HikariCP.
- **Nguyên nhân:** Khác với MySQL InnoDB tự tạo index cho khoá ngoại, PostgreSQL **chỉ tự tạo index cho `PRIMARY KEY` và `UNIQUE`**. Mỗi khi xoá 1 khách hàng ở bảng `customers`, PostgreSQL phải chạy `Seq Scan` quét toàn bộ 20 triệu dòng bảng con `orders` để chắc chắn không còn đơn hàng nào tham chiếu tới khách đó!
- **Cách phát hiện:** Chạy `EXPLAIN ANALYZE DELETE FROM customers WHERE id = ...` sẽ thấy thời gian nằm ở trigger kiểm tra FK, hoặc truy vấn danh mục `pg_constraint` đối chiếu với `pg_index` để tìm các cột FK chưa có index đứng đầu.
- **Cách sửa:** Chủ động tạo index cho mọi cột khoá ngoại tham gia `JOIN`, lọc `WHERE`, hoặc khi bảng cha có thao tác xoá/cập nhật khoá.

### 6.2 Đánh thừa Index chồng chéo và "bẫy đánh Index mọi cột"

- **Triệu chứng:** Tốc độ `INSERT`/`UPDATE` vào bảng `orders` chậm dần theo tháng, WAL tăng vọt, tổng dung lượng index (`pg_indexes_size`) phình to hơn cả bản thân bảng dữ liệu (`pg_table_size`).
- **Nguyên nhân:** Mỗi developer khi làm tính năng mới lại tạo thêm 1 index riêng: có cả `(customer_id)`, `(customer_id, status)`, lẫn `(customer_id, created_at)`, cộng thêm hàng loạt index trên các cột không ai lọc bao giờ.
- **Cách phát hiện:** Truy vấn bảng thống kê `pg_stat_user_indexes` để tìm các index có `idx_scan = 0` suốt nhiều tuần:

```sql
SELECT indexrelname AS index_name,
       idx_scan,
       pg_size_pretty(pg_relation_size(indexrelid)) AS index_size
FROM pg_stat_user_indexes
WHERE relname = 'orders'
ORDER BY idx_scan ASC;
```

- **Cách sửa:** Gộp các index trùng tiền tố trái (giữ `(customer_id, created_at)` và xoá `(customer_id)` nếu không có ràng buộc `UNIQUE`). Trước khi chạy `DROP INDEX CONCURRENTLY`, **bắt buộc kiểm tra `pg_stat_user_indexes` trên cả các máy Read Replica** (vì job báo cáo/analytics có thể chỉ quét index đó trên Replica chứ không chạm vào Primary), và tuyệt đối không xoá index đang bảo vệ ràng buộc `_pkey` hoặc `UNIQUE`.

### 6.3 Đánh giá sai Index vì chỉ chạy `EXPLAIN` trên DB dev vài trăm dòng

- **Triệu chứng:** Dev vừa tạo index xong, chạy `EXPLAIN` ở máy local thấy vẫn ra `Seq Scan` nên tưởng viết sai index, xoá đi làm lại hoặc thêm hint ép index bừa bãi.
- **Nguyên nhân:** Bảng local chỉ có 500 dòng nằm gọn trong 5 page 8 KB. Đọc thẳng 5 page tuần tự rẻ hơn việc đọc 2 page index rồi nhảy lại đọc 3 page bảng, nên Planner chọn `Seq Scan` là hoàn toàn chính xác.
- **Cách phát hiện:** Nhìn số `rows=` và `Buffers:` trong `EXPLAIN (ANALYZE, BUFFERS)` quá nhỏ so với thực tế.
- **Cách sửa:** Kiểm tra trên môi trường staging có lượng dữ liệu và phân bố (`pg_stats`) tương đương production, hoặc nạp vài trăm nghìn dòng bằng hàm `generate_series` của PostgreSQL rồi chạy `ANALYZE` trước khi đo.

:::pitfall Chạy `CREATE INDEX` thiếu `CONCURRENTLY` trong giờ cao điểm
Trên bảng vài chục triệu dòng, một lệnh `CREATE INDEX` thường có thể giữ khoá chặn ghi từ 30 giây đến hàng chục phút. Toàn bộ API đặt hàng/thanh toán của Spring Boot sẽ xếp hàng chờ lock cho tới khi HikariCP văng `SQLTransientConnectionException` hàng loạt. Luôn tạo thói quen gõ `CREATE INDEX CONCURRENTLY` cho mọi bảng đã chạy thật trên production.
:::

## 7. Trade-off, so sánh và khi nào không dùng

Mỗi index bạn thêm vào là một giao kèo đánh đổi rõ ràng: **lấy dung lượng đĩa/RAM và tốc độ ghi (`INSERT`/`UPDATE`/`DELETE`) để mua tốc độ đọc (`SELECT`)** cho một nhóm truy vấn cụ thể.

| Phương án thiết kế | Ưu điểm | Nhược điểm / Cái giá phải trả | Khi nào phù hợp |
|---|---|---|---|
| **Không tạo index (chỉ giữ PK)** | Ghi nhanh nhất, tối đa hoá HOT Update, tốn ít RAM/đĩa nhất | Mọi truy vấn lọc ngoài PK đều phải `Seq Scan` cả bảng | Bảng staging/log chỉ ghi tuần tự, hoặc bảng cấu hình rất nhỏ (< vài nghìn dòng) |
| **Nhiều index đơn lẻ (1 cột)** | Đơn giản, PostgreSQL vẫn ghép tạm được qua `BitmapAnd` | Không tối ưu cho cặp lọc + `ORDER BY ... LIMIT`, tốn công cập nhật nhiều cây khi ghi | Khi người dùng lọc ngẫu nhiên từng cột rời rạc, không có tổ hợp cố định |
| **Composite index đúng thứ tự** | Cực nhanh cho cả lọc + khoảng + `ORDER BY`, kiêm luôn index cho cột tiền tố trái | Vô tác dụng nếu truy vấn thiếu cột đứng đầu (leftmost prefix) | Các API cốt lõi có mẫu `WHERE` và `ORDER BY` rõ ràng, chạy tần suất cao |
| **Dùng UUIDv4 làm khoá được index** | Sinh ID phân tán dễ dàng ở tầng Java mà không cần hỏi DB | Chèn ngẫu nhiên gây Page Split liên tục, cây B-Tree phình to và rớt cache | Tránh dùng cho bảng lớn ghi nhiều; hãy đổi sang **`BIGSERIAL`/`IDENTITY`** hoặc **`UUIDv7`** (sắp xếp theo thời gian) |

**Khi nào KHÔNG nên tạo B-Tree index:**
- **Bảng rất nhỏ** (vài trăm tới vài nghìn dòng ít biến động): quét tuần tự trên RAM đã tốn dưới 1 ms.
- **Cột có độ chọn lọc quá thấp mà bạn luôn truy vấn giá trị chiếm đa số** (ví dụ cột `is_deleted = false` chiếm 99% bảng, hoặc `status = 'PAID'` chiếm 90% bảng). Nếu cần tìm 1% phần thiểu số (`status = 'PENDING'`), hãy dùng **Partial Index** thay vì đánh B-Tree lên toàn bảng.
- **Tìm kiếm văn bản tự do, mảng hoặc thuộc tính sâu trong JSONB:** B-Tree chỉ so sánh nguyên giá trị từ trái sang; bài toán này phải dùng **GIN Index** (xem bài [Index nâng cao](database-index-advanced)).

Cây quyết định nhanh trước khi gõ `CREATE INDEX`:

```text
Truy vấn có chạy thường xuyên trên bảng lớn không?
  |-- Không -> Không tạo index (giữ tốc độ ghi & RAM)
  +-- Có    -> Lọc có lấy phần nhỏ bảng (selectivity cao)?
                 |-- Không -> B-Tree vô ích; xét Partial/BRIN
                 +-- Có    -> Cột "=" trước + khoảng/ORDER BY sau
                              -> Đã có index khớp tiền tố trái?
                                   |-- Có  -> Dùng lại, soi EXPLAIN
                                   +-- Chưa -> CREATE CONCURRENTLY
```

## 8. Checklist khi Review PR có SQL và Migration

Dùng 6 gạch đầu dòng này mỗi khi review PR có thêm `@Query`, Entity mới hoặc file Flyway trong team:

- **Khoá ngoại mới đã có index chưa?** Trên PostgreSQL, mọi cột `*_id` dùng để `JOIN` hoặc trỏ tới bảng cha có xoá/sửa đều phải có index tường minh.
- **Thứ tự cột trong Composite Index đã chuẩn chưa?** Kiểm tra quy tắc: các cột `=` đứng trước → cột khoảng (`>`, `<`, `BETWEEN`) hoặc `ORDER BY` đứng sau.
- **Câu `@Query` / Criteria có vô tình làm hỏng index không?** Soi kỹ các chỗ bọc hàm lên cột (`LOWER(col)`, `DATE(col)`), `LIKE '%...'`, hoặc kiểu tham số Java lệch với kiểu cột DB (`String`/`BigDecimal` truyền vào cột `BIGINT`).
- **Index mới có bị trùng tiền tố với index cũ không?** Nếu PR thêm `(customer_id, created_at)` mà bảng đang có sẵn `(customer_id)`, hãy nhắc xoá index đơn thừa bằng `DROP INDEX CONCURRENTLY` (sau khi đối chiếu Replica).
- **File Flyway đánh index bảng có sẵn đã có `CONCURRENTLY` chưa?** Đảm bảo lệnh `CREATE INDEX CONCURRENTLY` nằm riêng một file migration, không chung đụng với DDL/DML khác.
- **PR đã kèm kết quả `EXPLAIN (ANALYZE, BUFFERS)` chưa?** Với query quan trọng trên bảng lớn, yêu cầu đính kèm output plan trên tập dữ liệu sát thực tế vào mô tả PR.

## 9. Góc phỏng vấn

:::interview "Index B-Tree hoạt động thế nào bên dưới ổ đĩa? Composite index và quy tắc leftmost prefix là gì?"
Trả lời đi từ cấu trúc lưu trữ lên cơ chế tìm kiếm:

- **Cấu trúc B-Tree (thực chất là B+Tree):** Database chia bảng và index thành các **page** cố định (8 KB trên PostgreSQL). Cây B+Tree luôn tự cân bằng gồm 3 tầng: **Root** và **Branch** (thường nằm sẵn trên RAM) chỉ lưu các khoá phân cách để dẫn đường; **Leaf** lưu toàn bộ các khoá **đã sắp xếp** kèm địa chỉ dòng (**TID** trỏ vào bảng Heap trên PostgreSQL, hoặc lưu cả dòng với Clustered PK / lưu giá trị PK với index phụ trên MySQL InnoDB). Các Leaf nối với nhau thành danh sách liên kết hai chiều.
- **Vì sao cực nhanh:** Hệ số rẽ nhánh (fan-out) mỗi page đạt ~300–400, nên bảng hàng chục triệu dòng cây cũng chỉ cao **3–4 tầng** (`O(log N)`). Tìm điểm `=` chỉ đọc 3–4 page; tìm khoảng (`BETWEEN`) hoặc `ORDER BY` chỉ cần nhảy xuống lá đầu rồi trượt dọc theo con trỏ liên kết ngang mà không tốn bước Sort.
- **Composite index & Leftmost prefix:** Index `(a, b, c)` sắp dữ liệu theo `a` trước, cùng `a` mới sắp theo `b`, cùng `b` mới sắp theo `c`. Do đó cây chỉ định hướng tìm kiếm được khi điều kiện bắt đầu từ tiền tố bên trái (`a`, `(a, b)`, `(a, b, c)`), không nhảy thẳng được nếu chỉ lọc `b` hoặc `c`. Thứ tự chuẩn: **cột so sánh `=` đặt trước, cột khoảng / `ORDER BY` đặt sau**.

**Follow-up hay gặp:**
- *"Clustered index (MySQL InnoDB) và Non-clustered index (PostgreSQL) khác nhau thế nào ở bước đọc dữ liệu?"* → Ở PostgreSQL, bảng là Heap không sắp xếp nên mọi index đều trỏ thẳng TID vào Heap (1 lần đi cây). Ở MySQL InnoDB, bảng chính là cây B+Tree của Primary Key (Clustered); index phụ chỉ lưu giá trị PK ở lá nên truy vấn qua index phụ phải đi cây 2 lần (lấy PK ở index phụ rồi tra tiếp trên cây PK), vì vậy PK của InnoDB bắt buộc phải nhỏ gọn và tăng dần.
- *"Vì sao bảng lớn ghi nhiều không nên dùng `UUIDv4` làm khoá chính / cột đánh B-Tree?"* → `UUIDv4` hoàn toàn ngẫu nhiên nên mỗi lệnh `INSERT` chọc vào một page lá bất kỳ gây trượt RAM cache và kích hoạt **Page Split** liên tục, làm index phình to (chỉ đầy ~50–65%) và giảm mạnh throughput ghi. Nếu cần UUID, phải dùng **`UUIDv7`** có tiền tố thời gian tăng dần.

**Bị trừ điểm:** Chỉ nói chung chung "index giống mục lục sách giúp tìm nhanh hơn" mà không mô tả được page, cấu trúc Root/Branch/Leaf, liên kết ngang giữa các lá và chi phí cập nhật cây khi ghi.
:::

:::interview "Liệt kê những trường hợp bảng đã có index nhưng database vẫn không dùng (chọn Seq Scan)?"
Planner chọn kế hoạch theo **chi phí ước tính (cost-based)** chứ không có luật cứng "có index là phải dùng". Sáu lý do phổ biến nhất:

1. **Bọc hàm hoặc biểu thức ép kiểu lên cột:** `WHERE lower(email) = ?` hoặc `WHERE created_at::date = ?` (cây chỉ sắp xếp theo giá trị gốc). Sửa bằng chuẩn hoá dữ liệu lúc ghi, đổi sang khoảng `>=` / `<` trên cột gốc, hoặc dùng expression index.
2. **`LIKE` bắt đầu bằng ký tự đại diện `'%abc'`:** Mất tiền tố đầu chuỗi nên không thể rẽ nhánh từ Root; chỉ `LIKE 'abc%'` mới tận dụng được thứ tự sắp xếp B-Tree (cần lưu ý `text_pattern_ops` trên PostgreSQL).
3. **Lệch kiểu dữ liệu gây ép kiểu ngầm lên cột:** Ví dụ MySQL so cột `VARCHAR` với số nguyên, hoặc Java/JDBC truyền `BigDecimal` vào cột `BIGINT` của PostgreSQL làm DB phải cast giá trị cột.
4. **Vi phạm quy tắc Leftmost Prefix:** Có index `(status, created_at)` nhưng câu query chỉ lọc theo `created_at`.
5. **Selectivity thấp (lấy phần lớn bảng):** Ví dụ `status = 'PAID'` chiếm 90% bảng — đọc qua B-Tree rồi nhảy random I/O vào gần hết các page của bảng đắt hơn nhiều so với đọc tuần tự `Seq Scan` một mạch.
6. **Bảng quá nhỏ hoặc thống kê (`pg_stats`) lỗi thời:** Bảng vài trăm dòng nằm gọn trong vài page, hoặc vừa import dữ liệu lớn mà chưa chạy `ANALYZE`.

**Follow-up hay gặp:**
- *"Làm sao kiểm tra chắc chắn một index có đang được dùng trên production hay nên xoá đi?"* → Với một câu query cụ thể thì chạy `EXPLAIN (ANALYZE, BUFFERS)` trên tập dữ liệu sát thực tế. Với toàn hệ thống đang chạy, tra `pg_stat_user_indexes` xem cột `idx_scan` trên **cả Primary lẫn tất cả Read Replica** trong một chu kỳ nghiệp vụ đủ dài (và loại trừ các index bảo vệ `PRIMARY KEY` / `UNIQUE`) trước khi `DROP INDEX CONCURRENTLY`.

**Bị trừ điểm:** Khẳng định "thấy `Seq Scan` hoặc `Bitmap Heap Scan` luôn là bug phải sửa", hoặc không biết cách kiểm chứng bằng `EXPLAIN ANALYZE`.
:::

## Key takeaways

- Bảng chưa index lưu dòng không thứ tự trong các page 8 KB (Heap); B-Tree index lưu riêng cặp `(khoá đã sắp xếp, địa chỉ TID)` trong cây cân bằng.
- Mỗi page 8 KB chứa hàng trăm khoá nên B+Tree chỉ cao 3–4 tầng (`O(log N)`); các lá nối 2 chiều giúp quét khoảng và `ORDER BY` không cần Sort.
- Composite index sắp theo cột trái sang phải (leftmost prefix): luôn đặt cột lọc bằng (`=`) đứng trước, cột lọc khoảng hoặc `ORDER BY` đứng sau.
- Bọc hàm lên cột, `LIKE '%x'`, ép kiểu ngầm lên cột, đứt leftmost prefix và độ chọn lọc thấp là những lý do chính khiến Planner bỏ qua index.
- PostgreSQL không tự tạo index cho khoá ngoại; mỗi index tốn thêm chi phí ghi (Page Split, WAL) nên luôn tạo với `CONCURRENTLY` và xoá index thừa.
