---
id: art-database-index-basics
slug: database-index-basics
title: "Index B-Tree: cách hoạt động, composite index và khi nào index không được dùng"
summary: "Index B-Tree là gì và tìm dữ liệu ra sao, vì sao nó giúp truy vấn nhanh hàng trăm lần, composite index và quy tắc leftmost prefix, và những lý do khiến database bỏ qua index bạn đã tạo."
topic: database
subtopic: "Index"
level: basic
readTimeMin: 24
tags: [index, b-tree, composite-index, leftmost-prefix, seq-scan, selectivity]
updatedAt: 2026-11-27
relatedQuestions: [q-database-01, q-database-12]
relatedArticles: [database-query-execution-basics, database-index-advanced, spring-data-jpa-queries, database-schema-design]
---

Index là công cụ tối ưu hiệu năng database được dùng nhiều nhất: một index đúng biến truy vấn 2 giây thành 2 mili giây. Nhưng index cũng là nơi nhiều người "tạo rồi mà không chạy": tạo index trên `email` rồi vẫn thấy database đọc cả bảng, tạo index hai cột rồi truy vấn theo cột thứ hai vẫn chậm. Hiểu index B-Tree hoạt động thế nào sẽ trả lời được những trường hợp đó mà không cần học thuộc.

## 1. Tổng quan: index là gì và tại sao cần

Mục này trả lời: index giải quyết vấn đề gì, nó hoạt động theo nguyên lý nào, và cái giá của nó.

### 1.1 Vấn đề cần giải quyết

Bảng `orders` của **ShopNow** có 20 triệu dòng. Ba truy vấn chậm được báo cáo:

- Màn hình "đơn hàng của tôi" (`WHERE customer_id = ?`) mất 2,5 giây.
- Đội vận hành tìm đơn theo email khách: đã có index trên `customers.email`, nhưng truy vấn `WHERE lower(email) = ?` vẫn chậm.
- Đội tạo index `(status, created_at)` cho trang quản trị, nhưng truy vấn "đơn tạo hôm nay" (`WHERE created_at >= ?`) không nhanh hơn chút nào.

### 1.2 Index là gì

**Index** là một cấu trúc dữ liệu riêng, được database duy trì song song với bảng, giúp tìm các dòng theo giá trị của một hoặc vài cột mà **không phải đọc cả bảng**. Loại phổ biến nhất (mặc định trong PostgreSQL và MySQL) là **B-Tree**: một cây cân bằng mà các giá trị được **sắp xếp**, mỗi giá trị kèm vị trí của dòng tương ứng trong bảng.

Hình dung mục lục ở cuối một cuốn sách dày: các từ khoá được sắp theo bảng chữ cái, mỗi từ khoá ghi số trang. Muốn tìm "transaction", bạn lật tới vần T, dò tới từ đó rồi mở đúng trang, không cần đọc cả cuốn. Phép so sánh đúng cả ở giới hạn: mục lục chỉ giúp khi bạn tìm theo **đúng thứ được sắp xếp** (tìm theo chữ cái đầu được, tìm "các từ kết thúc bằng -tion" thì không), và mỗi lần thêm trang mới, mục lục cũng phải cập nhật.

```text
                    [ 500 | 1000 ]                     root
              /           |            \
     [100|250|400]   [600|800]    [1200|1500]          branch
        /   |   \      ...            ...
  [1..99] [100..249] ...                               leaf: giá trị đã sắp xếp
     |                                                   + vị trí dòng (page, slot)
     +--> heap: page 1.204, dòng 7
```

### 1.3 Dùng để làm gì

- **Tìm theo giá trị**: `WHERE customer_id = 42`.
- **Tìm theo khoảng**: `WHERE created_at >= '2026-11-01'`.
- **Sắp xếp sẵn**: `ORDER BY created_at DESC LIMIT 20` đọc thẳng theo thứ tự của index, không phải sắp xếp.
- **Đảm bảo duy nhất**: `UNIQUE` và khoá chính được cài bằng index.
- **Tăng tốc JOIN và kiểm tra khoá ngoại**: index trên cột khoá ngoại.

### 1.4 Vì sao dùng index (và khi nào không)

| Cách tìm dữ liệu | Số page phải đọc (bảng 20 triệu dòng, minh hoạ) | Hợp khi |
|---|---|---|
| Đọc cả bảng (Seq Scan) | Hàng trăm nghìn page | Lấy phần lớn bảng, bảng nhỏ |
| **Index Scan (B-Tree)** | Khoảng 3–4 page index + vài page dữ liệu | Lấy một phần nhỏ của bảng |

**Cái giá của index:**

- Mỗi `INSERT`, `UPDATE` cột được index, `DELETE` đều phải cập nhật thêm index: ghi chậm hơn.
- Index chiếm dung lượng disk và RAM (buffer pool).

**Khi nào không nên tạo index:**

- Bảng nhỏ (vài nghìn dòng): đọc cả bảng đã rất nhanh.
- Cột có ít giá trị khác nhau và truy vấn lấy phần lớn bảng (`status` chỉ có 4 giá trị mà 90% là `PAID`).
- Bảng ghi rất nhiều, gần như không đọc theo cột đó.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Một câu SQL được thực thi thế nào](database-query-execution-basics) (page, planner, Seq Scan và Index Scan).

- **Mục 2**: thuật ngữ (B-Tree, leaf, selectivity, composite index...).
- **Mục 3**: B-Tree tìm một giá trị ra sao; vì sao composite index theo quy tắc leftmost prefix; vì sao planner có lúc bỏ qua index.
- **Mục 4**: tạo index cho ba truy vấn chậm của ShopNow và kiểm tra bằng `EXPLAIN`.
- **Mục 5–6**: các bẫy; chọn index nào.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được vì sao index giúp truy vấn nhanh, thiết kế được composite index đúng thứ tự cột, và chỉ ra được lý do một index không được dùng.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài này và bài Index nâng cao.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **B-Tree** | Cây cân bằng, giá trị được sắp xếp, mọi lá cùng độ sâu | Index mặc định của PostgreSQL |
| **Root / branch / leaf** | Nút gốc / nút trung gian / nút lá chứa giá trị và vị trí dòng | Cây 3–4 tầng cho hàng chục triệu dòng |
| **TID** | Vị trí vật lý của dòng trong heap (page, slot) | `(1204, 7)` |
| **Composite index** | Index trên nhiều cột, sắp theo cột 1 rồi cột 2... | `(customer_id, created_at)` |
| **Leftmost prefix** | Composite index chỉ dùng được khi điều kiện bao gồm các cột từ trái sang | Có `customer_id` thì dùng được `(customer_id, created_at)` |
| **Selectivity** | Tỉ lệ dòng thoả điều kiện; càng nhỏ càng "chọn lọc" | `customer_id = 42`: 0,0001% |
| **Seq Scan** | Đọc toàn bộ bảng | Khi lấy phần lớn bảng |
| **Index Scan** | Duyệt index rồi đọc dòng từ heap | Khi lấy phần nhỏ |
| **Bitmap Index Scan** | Gom vị trí dòng từ index rồi đọc heap theo thứ tự page | Khi lấy số dòng vừa phải |

**Mô hình tư duy:** index là **dữ liệu đã được sắp xếp sẵn**. Nó chỉ giúp những câu hỏi mà "sắp xếp" giúp được: tìm bằng, tìm khoảng, lấy theo thứ tự, và tất cả phải bắt đầu từ **cột đầu tiên** của thứ tự sắp xếp.

## 3. Cơ chế hoạt động

Mục này đi theo một lần tìm kiếm trong B-Tree, rồi giải thích composite index và quyết định dùng hay không dùng index của planner.

### 3.1 Tìm một giá trị trong B-Tree

Tìm đơn của khách 42 với index trên `orders(customer_id)`. Mỗi nút của cây là một page 8 KB chứa hàng trăm khoá, nên một cây chỉ 3–4 tầng đã chứa được hàng chục triệu giá trị.

```flow
title: Index Scan tìm đơn của khách 42 qua B-Tree
actors: Executor, Root + Branch, Leaf, Heap
Executor -> Root + Branch: tìm customer_id = 42 | Đọc page gốc của index; nó chứa các khoá phân chia khoảng giá trị.
Root + Branch -> Root + Branch: 42 < 500, đi xuống nhánh [1..499] | Chỉ cần đi một nhánh, bỏ qua phần còn lại của cây; page trung gian chọn tiếp nhánh con chứa 42.
Root + Branch --> Executor: leaf [1..99] | Sau 2–3 page, executor biết leaf nào chứa giá trị 42.
Executor -> Leaf: đọc các mục có khoá 42 | Leaf chứa khoá đã sắp xếp kèm vị trí dòng (TID).
Leaf --> Executor: 30 vị trí dòng | Các mục bằng 42 nằm cạnh nhau vì đã sắp xếp, đọc một lần là đủ.
Executor -> Heap: đọc 30 dòng theo TID | Mỗi TID chỉ thẳng tới page và vị trí của dòng trong bảng.
Heap --> Executor: 30 đơn hàng | Tổng cộng khoảng 3 page index và vài chục page dữ liệu, thay vì cả bảng.
```

Số page index phải đọc tăng theo **logarit** của số dòng: bảng tăng từ 20 triệu lên 200 triệu dòng thì cây chỉ cao thêm khoảng một tầng. Đó là lý do Index Scan gần như không chậm đi khi bảng lớn lên, còn Seq Scan thì chậm tuyến tính.

Vì leaf đã sắp xếp và các leaf nối với nhau thành chuỗi, tìm theo **khoảng** (`created_at BETWEEN ...`) chỉ cần tìm điểm đầu rồi đọc tuần tự sang phải; `ORDER BY` theo cột được index không cần sắp xếp lại.

**Bên trong một page của cây** (rút gọn theo B-Tree của PostgreSQL):

- **Page gốc và page trung gian** chứa các cặp `(khoá phân chia, con trỏ tới page con)`. Khoá phân chia cho biết khoảng giá trị mà mỗi page con phụ trách.
- **Page lá (leaf)** chứa các cặp `(khoá, TID)`. TID là địa chỉ vật lý của dòng trong bảng, dạng `(số page, vị trí trong page)`, ví dụ `(1532, 7)`.
- Mỗi leaf giữ con trỏ tới leaf **bên phải** (và bên trái), tạo thành một chuỗi đã sắp xếp chạy suốt index.

**Vì sao cây thấp.** Một mục index với khoá `bigint` chiếm khoảng 16–20 byte (khoá 8 byte, TID 6 byte, phần đầu mục và căn lề). Page 8 KB vì vậy chứa vài trăm mục; gọi số con của mỗi nút là **fan-out**, khoảng 300–400. Cây 3 tầng chứa được khoảng 300³ ≈ 27 triệu khoá, 4 tầng khoảng 8 tỉ. Page gốc và các page trung gian được dùng ở mọi lần tìm nên hầu như luôn nằm trong bộ nhớ (buffer pool); thực tế mỗi lần tìm chỉ tốn I/O đĩa cho page lá và page dữ liệu.

**Đọc dòng từ bảng (heap) là phần đắt.** Index của PostgreSQL không lưu thông tin dòng nào còn "nhìn thấy được" với transaction hiện tại (bài MVCC), nên sau khi lấy TID, executor vẫn phải đọc page dữ liệu để lấy cột và kiểm tra tính hiển thị. 30 dòng của khách 42 có thể nằm ở 30 page khác nhau, nghĩa là 30 lần đọc ngẫu nhiên. Ngoại lệ là **index-only scan**: khi index chứa đủ mọi cột truy vấn cần và page dữ liệu được đánh dấu "mọi dòng đều hiển thị" trong visibility map, database bỏ qua bước đọc bảng (bài Index nâng cao).

MySQL InnoDB tổ chức khác: bảng **chính là** B-Tree của khoá chính (clustered index), leaf chứa cả dòng. Index phụ lưu khoá chính thay vì TID, nên tìm qua index phụ là hai lần đi cây: một lần trong index phụ để lấy khoá chính, một lần trong clustered index để lấy dòng. Vì vậy khoá chính InnoDB nên ngắn và tăng dần.

### 3.2 Composite index và quy tắc leftmost prefix

Index `(status, created_at)` được sắp theo `status` trước, **trong cùng một `status`** mới sắp theo `created_at`:

```text
 (CANCELLED, 2026-11-01) (CANCELLED, 2026-11-12)
 (NEW,       2026-11-02) (NEW,       2026-11-13)
 (PAID,      2026-10-30) (PAID,      2026-11-13) ...
```

Hệ quả:

- `WHERE status = 'PAID' AND created_at >= '2026-11-13'`: tìm tới đoạn `PAID`, trong đoạn đó `created_at` đã sắp xếp, đọc liền một mạch. Dùng index tốt.
- `WHERE status = 'PAID'`: dùng được phần đầu của index.
- `WHERE created_at >= '2026-11-13'`: các dòng thoả điều kiện **rải rác** ở mọi đoạn `status`; không có điểm bắt đầu nào để tìm. Đây là truy vấn chậm thứ ba ở mục 1.1.

Đó là **quy tắc leftmost prefix**: composite index dùng hiệu quả khi điều kiện chứa cột đầu tiên, rồi cột thứ hai, theo thứ tự từ trái sang. Thứ tự cột trong index quan trọng; thứ tự điều kiện trong `WHERE` thì không (planner tự sắp lại).

Quy tắc chọn thứ tự cột thường dùng: cột so sánh **bằng** (`=`) đặt trước, cột so sánh **khoảng** (`>=`, `BETWEEN`) hoặc dùng cho `ORDER BY` đặt sau.

Lý do của quy tắc này: sau cột so sánh khoảng, các cột phía sau **không còn được sắp xếp liền mạch**. Với index `(created_at, status)` và điều kiện `created_at >= '2026-11-13' AND status = 'PAID'`, database tìm tới điểm đầu của ngày 13 rồi phải đọc mọi mục từ đó trở đi, kiểm tra `status` từng mục; `status` chỉ còn là bộ lọc, không giúp thu hẹp đoạn đọc. Đổi thành `(status, created_at)` thì đoạn đọc chỉ gồm đúng các mục thoả cả hai điều kiện.

Hai chi tiết thêm:

- Index có thể đọc theo **cả hai chiều**, nên `ORDER BY created_at DESC` dùng được index `created_at ASC`. Chiều chỉ quan trọng khi sắp xếp **trộn chiều** nhiều cột (`ORDER BY a ASC, b DESC` cần index `(a ASC, b DESC)`).
- PostgreSQL có thể dùng composite index khi thiếu cột đầu (quét toàn bộ index, lọc theo cột sau) nếu index nhỏ hơn bảng nhiều, nhưng đó là quét cả index chứ không phải tìm. Từ PostgreSQL 18, **skip scan** cho phép nhảy qua từng giá trị riêng biệt của cột đầu khi cột đầu có ít giá trị; MySQL 8.0.13 cũng có skip scan. Không nên thiết kế dựa vào cơ chế này.

### 3.3 Khi nào planner không dùng index

Có index không có nghĩa là index được dùng. Planner bỏ qua index khi:

1. **Biểu thức trên cột**: `WHERE lower(email) = ...` hoặc `WHERE created_at::date = ...`. Index lưu giá trị gốc của cột, không lưu kết quả của hàm, nên không tìm được. (Đây là truy vấn chậm thứ hai.) Cách sửa: viết lại điều kiện, hoặc tạo **expression index** trên đúng biểu thức (bài Index nâng cao).
2. **`LIKE` bắt đầu bằng ký tự đại diện**: `LIKE '%@gmail.com'` không có tiền tố để tìm trong dữ liệu đã sắp xếp. `LIKE 'an%'` thì dùng được (với collation phù hợp hoặc toán tử `text_pattern_ops`).
3. **Lệch kiểu dữ liệu**: trên PostgreSQL, so cột `bigint` với tham số `numeric` hoặc `double precision` khiến database đổi kiểu **giá trị của cột** (`Filter: ((id)::numeric = ...)`), nên không tra được index. Từ Java, đó là `setBigDecimal` hoặc `setDouble` cho một cột `bigint`. Không phải cặp lệch kiểu nào cũng vậy: `int` với `bigint` vẫn dùng index, và hằng viết trong nháy (`id = '42'`) được hiểu theo kiểu của cột. Còn tham số kiểu chuỗi (`setString`) cho cột số, hay so cột `text` với một số, thì PostgreSQL **báo lỗi** `operator does not exist` chứ không chạy chậm. MySQL dễ dãi hơn: so cột chuỗi với một số vẫn chạy, nhưng phải đổi giá trị cột sang số nên không tra được index.
4. **Selectivity thấp**: điều kiện trả về phần lớn bảng (`status = 'PAID'` khi 90% đơn đã thanh toán). Nhảy cóc qua index rồi đọc gần như mọi page còn đắt hơn đọc tuần tự cả bảng.
5. **Không thoả leftmost prefix** của composite index.
6. **Bảng quá nhỏ** hoặc **statistics sai** khiến planner ước lượng nhầm.

Planner quyết định dựa trên **chi phí ước lượng**, không dựa trên quy tắc cứng "có index thì dùng". Mô hình chi phí của PostgreSQL (rút gọn):

- Đọc một page **tuần tự** có giá `seq_page_cost = 1.0`; đọc một page **ngẫu nhiên** có giá `random_page_cost = 4.0` (mặc định, giả định ổ quay). Trên SSD, nhiều hệ thống đặt `random_page_cost` khoảng 1.1–1.5, làm planner chọn index nhiều hơn.
- Số dòng thoả điều kiện được ước lượng từ **statistics** của cột (`pg_stats`: danh sách giá trị phổ biến kèm tần suất, histogram phân bố), do `ANALYZE` (hoặc autovacuum) thu thập.
- **Correlation** giữa thứ tự index và thứ tự vật lý của dòng trong bảng: `created_at` tăng dần theo thời gian chèn nên các dòng liền nhau trong index thường nằm cùng page (đọc rẻ); `customer_id` thì rải rác.

Ví dụ: bảng `orders` 20 triệu dòng chiếm 400.000 page. Điều kiện trả về 30 dòng: Index Scan tốn vài page index cộng tối đa 30 page ngẫu nhiên, rẻ hơn hàng nghìn lần đọc cả bảng. Điều kiện trả về 30% bảng (6 triệu dòng): đọc ngẫu nhiên gần như mọi page, nhiều lần mỗi page, đắt hơn đọc tuần tự 400.000 page một lần. Điểm hoà vốn phụ thuộc dữ liệu và cấu hình, thường nằm ở khoảng vài phần trăm số dòng; không có con số cố định.

### 3.4 Ba cách đọc: Seq Scan, Index Scan, Bitmap Scan

Giữa hai thái cực "đọc cả bảng" và "nhảy theo từng TID", PostgreSQL có lựa chọn thứ ba cho số dòng ở mức trung bình:

1. **Seq Scan**: đọc lần lượt mọi page của bảng, kiểm tra điều kiện từng dòng. Chi phí tỉ lệ với kích thước bảng, không phụ thuộc số dòng trả về.
2. **Index Scan**: đi cây tới leaf, với mỗi mục khớp thì đọc ngay dòng ở heap. Kết quả ra theo thứ tự index, nên phục vụ được `ORDER BY ... LIMIT`.
3. **Bitmap Index Scan + Bitmap Heap Scan**: bước đầu đọc **toàn bộ** các mục index khớp và đánh dấu page chứa chúng vào một bitmap trong bộ nhớ; bước sau đọc các page đó **theo thứ tự số page**, mỗi page đúng một lần. Đọc theo thứ tự page gần với đọc tuần tự hơn nhiều so với nhảy ngẫu nhiên, và hai bitmap từ hai index có thể kết hợp bằng `AND`/`OR` (`BitmapAnd`, `BitmapOr`). Đổi lại, thứ tự của index bị mất.

Khi bitmap vượt `work_mem`, nó chuyển sang dạng **lossy**: chỉ nhớ page, không nhớ dòng, nên bước sau phải kiểm tra lại điều kiện với mọi dòng trong page (thấy dòng `Recheck Cond` và `Heap Blocks: lossy=...` trong `EXPLAIN ANALYZE`).

Hệ quả thực tế: thấy Bitmap Heap Scan trong plan không phải là lỗi; đó thường là lựa chọn đúng cho truy vấn trả về hàng nghìn tới hàng chục nghìn dòng.

### 3.5 Index làm việc ghi tốn thêm những gì

Index giúp đọc nhưng **mọi thao tác ghi phải cập nhật mọi index** của bảng:

1. **`INSERT`**: thêm một mục vào từng index. Nếu page lá đích đã đầy, database **tách page** (page split): chia các mục sang hai page, thêm một khoá phân chia vào page cha; page cha đầy thì tách tiếp lên trên. Khoá tăng dần (id tự tăng, thời gian) luôn chèn vào leaf ngoài cùng bên phải nên ít tách và các page gần đầy; khoá ngẫu nhiên (UUID v4) chèn rải khắp cây, tách nhiều, page chỉ đầy khoảng một nửa đến ba phần tư, index to hơn và cache kém hơn.
2. **`UPDATE`** trong PostgreSQL tạo một phiên bản dòng mới ở vị trí mới, nên thường phải thêm mục mới vào **mọi** index, kể cả index trên cột không đổi. Ngoại lệ là **HOT update** (heap-only tuple): khi không cột nào được index thay đổi và page còn chỗ, phiên bản mới nằm cùng page và index không cần cập nhật.
3. **`DELETE`** không xoá mục index ngay; mục cũ được dọn sau bởi VACUUM.
4. Mỗi thay đổi index cũng được ghi vào **WAL**, làm tăng lượng log, dung lượng sao lưu và băng thông replication.

Hệ quả: mỗi index thừa là chi phí trả ở **mọi** lần ghi và tốn bộ nhớ cache, kể cả khi không truy vấn nào dùng nó. Bảng ghi nhiều nên chỉ có các index phục vụ truy vấn thật sự quan trọng.

## 4. Sử dụng trong thực tế

Phần này xử lý ba truy vấn chậm của ShopNow, mỗi lần đều kiểm tra lại bằng `EXPLAIN`.

### 4.1 Index cho khoá ngoại `customer_id`

PostgreSQL **không** tự tạo index cho cột khoá ngoại (chỉ tạo cho khoá chính và `UNIQUE`). Tạo index rồi kiểm tra:

```sql
CREATE INDEX orders_customer_id_idx ON orders (customer_id);

EXPLAIN ANALYZE
SELECT id, status, created_at FROM orders WHERE customer_id = 42;
```

```text
Before:  Seq Scan on orders  (actual time=0.02..2481.3 rows=30)  Filter: (customer_id = 42)
After:   Index Scan using orders_customer_id_idx on orders (actual time=0.03..0.09 rows=30)
```

Từ khoảng 2,5 giây xuống dưới 1 mili giây (số liệu minh hoạ). Trên bảng production lớn, tạo index nên dùng `CREATE INDEX CONCURRENTLY` để không chặn ghi (bài Migration không downtime).

### 4.2 Composite index đúng thứ tự cho "đơn của tôi"

Màn hình "đơn hàng của tôi" lọc theo khách và sắp theo thời gian mới nhất:

```sql
CREATE INDEX orders_customer_created_idx ON orders (customer_id, created_at DESC);

SELECT id, status, created_at
FROM orders
WHERE customer_id = 42
ORDER BY created_at DESC
LIMIT 20;
```

Cột so sánh bằng (`customer_id`) đứng trước, cột sắp xếp (`created_at`) đứng sau: database tìm tới đoạn của khách 42 rồi đọc 20 mục đầu tiên đã đúng thứ tự, không phải sắp xếp. Index này cũng thay thế được index đơn `(customer_id)` ở mục 4.1 (leftmost prefix), nên có thể xoá index cũ để giảm chi phí ghi.

### 4.3 Sửa truy vấn có hàm trên cột

Phiên bản không dùng được index:

```sql
SELECT * FROM orders WHERE created_at::date = '2026-11-13';      -- hàm trên cột
SELECT * FROM customers WHERE lower(email) = 'an@example.com';
```

Phiên bản dùng được index: chuyển điều kiện thành khoảng trên cột gốc, hoặc chuẩn hoá dữ liệu lúc ghi.

```sql
SELECT * FROM orders
WHERE created_at >= '2026-11-13' AND created_at < '2026-11-14';  -- khoảng trên cột gốc

-- Lưu email đã chuẩn hoá chữ thường lúc ghi, hoặc dùng expression index:
CREATE INDEX customers_email_lower_idx ON customers (lower(email));
```

### 4.4 Kiểm tra index có được dùng và tốn bao nhiêu

Sau khi thêm index, cần biết nó có được dùng không và chiếm bao nhiêu. PostgreSQL đếm số lần mỗi index được quét trong `pg_stat_user_indexes` (cộng dồn từ lần reset thống kê gần nhất):

```sql
SELECT relname        AS table_name,
       indexrelname   AS index_name,
       idx_scan,                                             -- số lần index được quét
       pg_size_pretty(pg_relation_size(indexrelid)) AS size
FROM pg_stat_user_indexes
WHERE relname = 'orders'
ORDER BY idx_scan;
```

```text
 table_name | index_name                  | idx_scan | size
------------+-----------------------------+----------+--------
 orders     | orders_customer_id_idx      |        0 | 430 MB
 orders     | orders_customer_created_idx |  1882113 | 610 MB
 orders     | orders_pkey                 |  9917204 | 430 MB
```

Đọc kết quả:

- `orders_customer_id_idx` có `idx_scan = 0` sau khi có `orders_customer_created_idx` (mục 4.2 đã giải thích vì sao index mới thay được nó). Đây là ứng viên để xoá, giải phóng 430 MB và một lần cập nhật index ở mỗi lần ghi.
- Trước khi xoá, kiểm tra cả **các replica**: thống kê này là riêng của từng máy, truy vấn báo cáo chạy trên replica không được đếm ở primary.
- Index phục vụ ràng buộc (`_pkey`, `UNIQUE`) không xoá dù `idx_scan` thấp: chúng đảm bảo tính đúng chứ không chỉ để đọc nhanh.
- Xoá bằng `DROP INDEX CONCURRENTLY` để không chặn truy vấn đang chạy.

So sánh tổng dung lượng index với bảng bằng `pg_table_size('orders')` và `pg_indexes_size('orders')`; index lớn hơn cả bảng là dấu hiệu có nhiều index chồng chéo.

### 4.5 Đưa index vào migration của ứng dụng Spring Boot

Trong dự án Spring Boot, index nên được tạo bằng **công cụ migration** (Flyway hoặc Liquibase) để mọi môi trường có cùng index, thay vì chạy tay trên production hoặc dựa vào `@Table(indexes = ...)` của JPA (chú thích này chỉ có tác dụng khi Hibernate tự sinh schema, không nên bật ở production).

```sql
-- src/main/resources/db/migration/V12__orders_customer_created_idx.sql
CREATE INDEX CONCURRENTLY IF NOT EXISTS orders_customer_created_idx
    ON orders (customer_id, created_at DESC);
```

Các điểm quyết định:

1. **`CONCURRENTLY`** để không chặn ghi trên bảng lớn. Lệnh này không chạy được trong transaction; với PostgreSQL, Flyway nhận ra lệnh này và chạy migration ngoài transaction. Vì thế để nó **một mình trong một file**; trộn với lệnh khác trong cùng file thì cần bật `spring.flyway.mixed=true` và mất tính nguyên tử của file đó.
2. **`IF NOT EXISTS`** giúp chạy lại an toàn nếu migration trước bị dừng giữa chừng. Nhưng `CREATE INDEX CONCURRENTLY` thất bại có thể để lại index ở trạng thái **INVALID** cùng tên; khi đó `IF NOT EXISTS` sẽ bỏ qua và để nguyên index hỏng. Kiểm tra bằng `SELECT indexrelid::regclass FROM pg_index WHERE NOT indisvalid;` sau mỗi lần triển khai.
3. **Kiểm chứng** trong test tích hợp: chạy truy vấn mục 4.2 với `EXPLAIN` trên PostgreSQL thật (Testcontainers) đã nạp vài trăm nghìn dòng và khẳng định plan có `Index Scan using orders_customer_created_idx`. Dữ liệu ít thì planner chọn Seq Scan, nên test cần đủ dữ liệu hoặc tạm đặt `SET enable_seqscan = off` chỉ trong phiên kiểm tra.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây thường gặp ở cả người đã làm nhiều năm.

### 5.1 Quên index cho khoá ngoại

- **Triệu chứng:** JOIN và truy vấn theo cột khoá ngoại chậm; xoá một dòng ở bảng cha rất chậm.
- **Nguyên nhân:** PostgreSQL không tự tạo index cho khoá ngoại; xoá dòng cha phải quét bảng con để kiểm tra ràng buộc.
- **Cách phát hiện:** `EXPLAIN` thấy Seq Scan trên bảng con khi JOIN hoặc khi xoá.
- **Cách sửa:** tạo index trên cột khoá ngoại thường xuyên được JOIN hoặc lọc.

### 5.2 Composite index sai thứ tự cột

- **Triệu chứng:** đã có index nhiều cột mà truy vấn vẫn Seq Scan.
- **Nguyên nhân:** điều kiện không chứa cột đầu tiên của index.
- **Cách sửa:** đặt cột so sánh bằng hay được lọc nhất lên đầu; tạo index phù hợp với truy vấn thật.

### 5.3 Tạo index cho mọi cột

- **Triệu chứng:** ghi chậm dần; dung lượng index lớn hơn cả bảng.
- **Nguyên nhân:** mỗi index làm mỗi lần ghi tốn thêm công; nhiều index không bao giờ được dùng.
- **Cách phát hiện:** `pg_stat_user_indexes` với `idx_scan = 0` sau thời gian dài.
- **Cách sửa:** chỉ tạo index cho truy vấn thật, xoá index không dùng (kiểm tra cả replica trước khi xoá).

:::pitfall Thử nghiệm trên bảng dev quá nhỏ
Trên bảng 500 dòng, planner gần như luôn chọn Seq Scan vì đọc cả bảng chỉ vài page. Kết luận "index không có tác dụng" từ dữ liệu dev là sai. Kiểm tra plan trên dữ liệu có kích thước và phân bố gần với production.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Cây quyết định tạo index:**

```text
Truy vấn có chạy thường xuyên và chậm không?
  không -> không cần index
  có    -> Điều kiện có lấy phần nhỏ của bảng (selectivity cao) không?
             không -> index không giúp; cân nhắc tổng hợp trước hoặc partition
             có    -> Có index nào khớp leftmost prefix chưa?
                        có    -> kiểm tra EXPLAIN xem có được dùng, có hàm trên cột không
                        không -> tạo index: cột "=" trước, cột khoảng/ORDER BY sau
```

| Lựa chọn | Ưu | Nhược |
|---|---|---|
| Nhiều index một cột | Linh hoạt | Không phục vụ tốt điều kiện kết hợp và `ORDER BY` |
| Một composite index đúng truy vấn | Nhanh nhất cho truy vấn đó, thay được index một cột ở đầu | Chỉ phục vụ truy vấn có leftmost prefix |
| Không index | Ghi nhanh nhất | Đọc chậm khi bảng lớn |

## 7. Góc phỏng vấn

Câu hỏi index gần như chắc chắn xuất hiện; người phỏng vấn muốn nghe cơ chế chứ không chỉ "index làm nhanh hơn".

:::interview "Index B-Tree hoạt động thế nào? Composite index và leftmost prefix là gì?"
B-Tree là cây cân bằng chứa giá trị đã sắp xếp; tìm một giá trị đi từ root qua branch tới leaf (vài page), leaf trỏ tới vị trí dòng trong heap; số tầng tăng theo logarit nên bảng lớn vẫn nhanh; leaf nối nhau nên tìm khoảng và `ORDER BY` hiệu quả. Composite index sắp theo cột 1 rồi cột 2; chỉ dùng hiệu quả khi điều kiện chứa các cột từ trái sang. Điểm cộng: cột so sánh bằng trước, cột khoảng sau; index có chi phí ghi.
:::

:::interview "Khi nào database không dùng index dù đã có?"
Liệt kê và giải thích: hàm hoặc phép ép kiểu trên cột, `LIKE '%x'`, lệch kiểu tham số, không thoả leftmost prefix, selectivity thấp (lấy phần lớn bảng thì Seq Scan rẻ hơn), bảng nhỏ, statistics sai. Cách kiểm tra: `EXPLAIN ANALYZE`. Bị trừ điểm: nói "database luôn dùng index nếu có".
:::

## Key takeaways

- Index B-Tree chứa giá trị đã sắp xếp; tìm kiếm đi từ root tới leaf qua vài page rồi tới đúng dòng trong bảng.
- Số page phải đọc tăng theo logarit số dòng, nên Index Scan vẫn nhanh khi bảng rất lớn.
- Composite index theo quy tắc leftmost prefix: cột so sánh bằng đặt trước, cột khoảng hoặc `ORDER BY` đặt sau.
- Hàm trên cột, `LIKE '%x'`, lệch kiểu và selectivity thấp khiến index không được dùng.
- PostgreSQL không tự tạo index cho khoá ngoại; mỗi index làm thao tác ghi chậm hơn.
