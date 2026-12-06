---
id: art-redis-json-query-engine
slug: redis-json-query-engine
title: "JSON và Query Engine trong Redis 8: lưu tài liệu, tạo chỉ mục và tìm kiếm"
summary: "Redis 8 có sẵn JSON và Query Engine: sửa tài liệu theo đường dẫn, chỉ mục trên JSON, tìm theo văn bản, tag, khoảng số, tổng hợp; giới hạn với tiếng Việt có dấu và lỗi lập chỉ mục."
topic: redis
subtopic: "Nền tảng"
level: basic
readTimeMin: 28
tags: [redis, json, query-engine, redisearch, secondary-index, full-text]
updatedAt: 2026-12-05
relatedQuestions: [q-redis-49, q-redis-50]
relatedArticles: [redis-hashes, redis-data-structures]
---

Hash của Redis lưu object phẳng; muốn lưu một đơn hàng có danh sách dòng, mỗi dòng có thuộc tính, bạn phải serialize thành chuỗi JSON và mất khả năng sửa từng phần. Và dù lưu kiểu gì, Redis truyền thống chỉ tra theo **key**: không có cách hỏi "mọi sản phẩm còn hàng, giá dưới 1 triệu, có thẻ sale". Từ **Redis 8**, hai khả năng vốn là module riêng (RedisJSON và RediSearch) có sẵn trong bản phân phối: kiểu **JSON** lưu tài liệu lồng nhau và sửa theo đường dẫn, và **Query Engine** tạo chỉ mục phụ trên JSON hoặc Hash để tìm theo văn bản, tag, khoảng số, rồi sắp xếp và tổng hợp. Bài này đi qua cả hai với dữ liệu sản phẩm của ShopNow, kèm những giới hạn thấy được khi chạy thử trên Redis 8.2, nhất là với tiếng Việt có dấu.

## 1. Tổng quan: JSON và Query Engine là gì và khi nào dùng

Mục này trả lời: hai tính năng này giải quyết vấn đề gì của Redis truyền thống, chúng có sẵn từ đâu, và khi nào vẫn cần database hay search engine riêng.

### 1.1 Vấn đề cần giải quyết

Service danh mục của **ShopNow** giữ bản sao sản phẩm trong Redis để trang chủ và trang danh mục đọc nhanh. Những gì đội gặp:

- **Sửa tồn kho phải ghi lại cả sản phẩm.** Sản phẩm lưu thành chuỗi JSON trong String; giảm tồn kho một đơn vị nghĩa là đọc cả JSON, sửa, ghi lại, và hai request đồng thời ghi đè nhau.
- **Lọc sản phẩm phải tải hết về ứng dụng.** "Sản phẩm thẻ sale, giá dưới 1 triệu, còn hàng" được làm bằng cách đọc mọi key `product:*` về Java rồi lọc; với 200.000 sản phẩm, mỗi lần lọc mất vài giây và chặn Redis vì phải duyệt key.
- **Chỉ mục tự làm bằng Set và Sorted set lệch với dữ liệu.** Đội tạo `tag:sale` (Set) và `price` (Sorted set) làm chỉ mục, nhưng một đường cập nhật quên sửa chỉ mục; sản phẩm hết sale vẫn hiện trong danh sách sale.
- **Khách gõ "dien thoai" không ra kết quả** dù có hàng chục điện thoại.
- **Một sản phẩm không bao giờ xuất hiện trong kết quả** dù có trong Redis: giá của nó được lưu dạng chuỗi `"5490000"`.
- **Trang danh mục chỉ hiện 10 sản phẩm** dù có hàng trăm sản phẩm khớp.

### 1.2 JSON và Query Engine là gì

**JSON** là một kiểu dữ liệu của Redis lưu tài liệu JSON đầy đủ (object, mảng, lồng nhau, số, chuỗi, boolean, null) dưới dạng cây nhị phân, không phải chuỗi. Đọc và sửa theo **đường dẫn JSONPath** (`$.price`, `$.tags[*]`, `$.lines[0].qty`), nguyên tử, không phải đọc cả tài liệu:

| Lệnh | Làm gì |
|---|---|
| `JSON.SET key path value` | Ghi tài liệu hoặc một phần |
| `JSON.GET key [path ...]` | Đọc tài liệu hoặc các đường dẫn |
| `JSON.MGET key ... path` | Đọc một đường dẫn trên nhiều key |
| `JSON.NUMINCRBY key path n` | Cộng vào số tại đường dẫn |
| `JSON.ARRAPPEND`, `JSON.ARRPOP`, `JSON.ARRLEN` | Thao tác mảng |
| `JSON.MERGE key path value` | Gộp (thêm, sửa, xoá trường bằng `null`) |
| `JSON.DEL`, `JSON.TYPE`, `JSON.STRLEN` | Xoá, xem kiểu, độ dài |

**Query Engine** (trước đây là module RediSearch) cho phép tạo **chỉ mục phụ** trên các key Hash hoặc JSON có cùng tiền tố. Sau khi tạo, Redis **tự cập nhật** chỉ mục mỗi khi key thay đổi, và cho phép truy vấn:

| Kiểu trường | Truy vấn | Ví dụ |
|---|---|---|
| `TEXT` | Tìm toàn văn theo từ, tiền tố | `@name:(điện thoại)` |
| `TAG` | Khớp chính xác giá trị (danh mục, thẻ) | `@tags:{sale}` |
| `NUMERIC` | Khoảng số | `@price:[0 1000000]` |
| `GEO`, `GEOSHAPE` | Khoảng cách, vùng | `@loc:[106.7 10.77 5 km]` |
| `VECTOR` | Tìm theo độ tương đồng vector | Gợi ý sản phẩm tương tự |

Kết quả có thể sắp xếp (`SORTBY`), phân trang (`LIMIT`), và tổng hợp (`FT.AGGREGATE` với `GROUPBY`, `REDUCE`).

Trên Redis 8.2 dùng trong bài, `MODULE LIST` liệt kê sẵn `search`, `ReJSON`, `bf`, `timeseries`, `vectorset`: không cần cài thêm gì.

**Một hình ảnh để dễ nhớ.** Redis truyền thống giống một kho có hàng nghìn hộp, mỗi hộp dán một nhãn số (key): biết số hộp thì lấy ngay, không biết thì phải mở từng hộp. JSON giống những hộp có ngăn chia sẵn, bạn mở đúng một ngăn để sửa mà không phải đổ cả hộp ra. Query Engine giống một **cuốn sổ mục lục** do thủ kho tự cập nhật mỗi khi hộp thay đổi: "hộp nào chứa đồ màu đỏ", "hộp nào nặng từ 1 tới 2 kg" tra sổ là ra danh sách số hộp. Nhưng thủ kho chỉ ghi đúng chữ viết trên nhãn: tìm "dien thoai" không ra hộp ghi "điện thoại".

Phép so sánh đúng ở chỗ: mục lục tự cập nhật, tra mục lục thay vì mở từng hộp. Nó thiếu một điểm: cuốn sổ cũng nằm trong kho (trong RAM của Redis) và chiếm chỗ của kho.

**Vị trí trong hệ thống.**

```text
 catalog-service (nguồn sự thật: PostgreSQL)
   │ sự kiện thay đổi sản phẩm
   ▼
 Redis 8
 ┌────────────────────────────────────────────────────────────────────────────┐
 │ product:1001 → JSON {name, price, category, tags[], stock, rating}           │
 │ product:1002 → JSON ...                                                      │
 │        │ mỗi JSON.SET / JSON.NUMINCRBY: Query Engine cập nhật chỉ mục          │
 │        ▼                                                                     │
 │ idx:product (PREFIX product:)  name TEXT | price NUMERIC SORTABLE |          │
 │                                category TAG | tags TAG | stock NUMERIC      │
 └────────────────────────────────────────────────────────────────────────────┘
   ▲ FT.SEARCH idx:product '@tags:{sale} @price:[0 1000000] @stock:[1 +inf]'
 storefront-service (trang danh mục, bộ lọc)
```

### 1.3 Dùng để làm gì

- **Bản sao đọc nhanh có cấu trúc lồng nhau**: sản phẩm, đơn hàng, hồ sơ, sửa từng phần.
- **Bộ lọc và tìm kiếm đơn giản trên dữ liệu đã ở trong Redis**: danh mục, thẻ, khoảng giá, còn hàng.
- **Truy vấn theo trường thay cho chỉ mục tự làm** bằng Set và Sorted set.
- **Tổng hợp nhanh**: đếm sản phẩm theo danh mục, giá trung bình.
- **Tìm kiếm vector** cho gợi ý (ngoài phạm vi bài này).

### 1.4 Redis Query Engine, database hay search engine

| Tiêu chí | Redis JSON + Query Engine | PostgreSQL | Elasticsearch / OpenSearch |
|---|---|---|---|
| Độ trễ | Rất thấp (trong RAM) | Thấp tới vừa | Vừa |
| Dữ liệu và chỉ mục | Toàn bộ trong RAM | Đĩa + cache | Đĩa + cache |
| Nguồn sự thật | Không nên | Có | Không nên |
| Tìm toàn văn tiếng Việt | Cơ bản: không bỏ dấu, không tách từ tiếng Việt | Hạn chế | Tốt (analyzer, bỏ dấu, đồng nghĩa) |
| Truy vấn phức tạp, join | Không | Có | Hạn chế |
| Quy mô dữ liệu | Theo RAM | Lớn | Rất lớn |

**Khi nào không dùng:** dữ liệu lớn hơn RAM có thể cấp; tìm kiếm là tính năng cốt lõi cần xếp hạng tốt, bỏ dấu, gợi ý, sửa lỗi chính tả (dùng search engine, bài [Elasticsearch](elasticsearch-fundamentals)); cần giao dịch và ràng buộc dữ liệu (database). Redis Query Engine hợp nhất khi dữ liệu **đã** nằm trong Redis vì lý do tốc độ và bạn cần thêm vài bộ lọc.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Hash](redis-hashes), [Cấu trúc dữ liệu Redis](redis-data-structures).

- **Mục 2**: thuật ngữ và mô hình tư duy "chỉ mục đi theo tiền tố key".
- **Mục 3**: lưu và sửa JSON theo đường dẫn, tạo chỉ mục, các kiểu trường và cú pháp truy vấn, tiếng Việt và tokenizer, lỗi lập chỉ mục, sắp xếp, phân trang và tổng hợp.
- **Mục 4**: sản phẩm bằng JSON, chỉ mục danh mục, bộ lọc trang danh mục, xử lý tìm không dấu, đếm theo danh mục, dùng từ Java.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **JSONPath** | Cú pháp chỉ đường dẫn trong tài liệu | `$.tags[*]`, `$.lines[0].qty` |
| **`$`** | Gốc tài liệu; kết quả trả dạng mảng | `JSON.GET k '$.price'` → `[7990000]` |
| **Index** (chỉ mục) | Cấu trúc tìm kiếm trên các key cùng tiền tố | `idx:product` |
| **PREFIX** | Tiền tố key thuộc chỉ mục | `PREFIX 1 product:` |
| **SCHEMA** | Trường nào được lập chỉ mục, kiểu gì, tên gọi (`AS`) | `'$.price' AS price NUMERIC` |
| **TEXT** | Trường văn bản, tách từ, tìm theo từ | Tên sản phẩm |
| **TAG** | Trường giá trị rời rạc, khớp chính xác | Danh mục, thẻ |
| **NUMERIC** | Trường số, truy vấn khoảng | Giá, tồn kho |
| **SORTABLE** | Trường có thể dùng trong `SORTBY` nhanh | `price NUMERIC SORTABLE` |
| **Indexing failure** | Tài liệu không lập chỉ mục được vì sai kiểu | Giá là chuỗi |

**Mô hình tư duy: chỉ mục đi theo tiền tố key và tự cập nhật; nó chỉ nhìn thấy đúng những gì bạn khai báo.**

```text
 FT.CREATE idx:product ON JSON PREFIX 1 product: SCHEMA ...
   → mọi key bắt đầu bằng "product:" (đã có và sẽ có) được lập chỉ mục
   → JSON.SET / JSON.NUMINCRBY / DEL trên các key đó: chỉ mục cập nhật đồng bộ
   → key khác tiền tố: không liên quan
   → trường không khai báo trong SCHEMA: không tìm được theo nó
   → trường khai báo NUMERIC mà dữ liệu là chuỗi: CẢ tài liệu bị bỏ khỏi chỉ mục
 Chỉ mục nằm trong RAM: tốn thêm bộ nhớ ngoài dữ liệu
```

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: JSON theo đường dẫn, tạo chỉ mục, cú pháp truy vấn, tiếng Việt và tokenizer, lỗi lập chỉ mục, và sắp xếp, phân trang, tổng hợp.

### 3.1 Lưu và sửa JSON theo đường dẫn

Đã chạy thử trên Redis 8.2:

```text
JSON.SET product:1001 $ '{"name":"Điện thoại ShopNow X1","price":7990000,"category":"phone",
                          "tags":["sale","new"],"stock":12,"rating":4.5}'          → OK
JSON.GET product:1001 '$.price' '$.tags'
  → {"$.price":[7990000],"$.tags":[["sale","new"]]}
JSON.NUMINCRBY product:1001 '$.stock' -1                                           → [11]
JSON.ARRAPPEND product:1003 '$.tags' '"hot"'                                       → 2
JSON.MERGE product:1003 $ '{"stock":7,"rating":null}'                              → OK
JSON.GET product:1003  → {..., "stock":7}            (rating bị xoá vì gán null)
```

Các điểm cần biết:

- **Đường dẫn bắt đầu bằng `$`** trả kết quả dạng mảng (vì một JSONPath có thể khớp nhiều chỗ). Cú pháp cũ không có `$` (`.price`) trả giá trị đơn, vẫn được hỗ trợ.
- **Sửa theo đường dẫn là nguyên tử**: hai request `JSON.NUMINCRBY` tồn kho không ghi đè nhau. Đây là cách sửa sự cố "giảm tồn kho phải ghi lại cả sản phẩm".
- **`JSON.MERGE` với `null` xoá trường** (theo chuẩn JSON Merge Patch): tiện cho cập nhật một phần từ API, nhưng gửi `null` ngoài ý muốn là mất dữ liệu.
- **Kiểu được giữ**: `JSON.TYPE product:1004 '$.price'` trả `string` nếu giá được lưu là `"5490000"`; quan trọng ở mục 3.5.
- **Bộ nhớ**: `MEMORY USAGE product:1001` là 584 byte cho tài liệu sáu trường; JSON được lưu dạng cây nên tốn hơn một chuỗi JSON cùng nội dung, đổi lại sửa được từng phần.

**Hệ quả thực tế:** dùng JSON khi object lồng nhau và cần sửa từng phần; cập nhật số bằng `JSON.NUMINCRBY`, không đọc–sửa–ghi.

### 3.2 Tạo chỉ mục

```text
FT.CREATE idx:product ON JSON PREFIX 1 product:
  SCHEMA '$.name'     AS name     TEXT
         '$.price'    AS price    NUMERIC SORTABLE
         '$.category' AS category TAG
         '$.tags[*]'  AS tags     TAG
         '$.stock'    AS stock    NUMERIC
```

- `ON JSON` (hoặc `ON HASH`): loại key.
- `PREFIX 1 product:`: các key thuộc chỉ mục; có thể nhiều tiền tố.
- Mỗi trường: đường dẫn (với Hash là tên trường), `AS` tên dùng trong truy vấn, kiểu.
- `'$.tags[*]' ... TAG`: mảng được lập chỉ mục từng phần tử.

Khi tạo, Redis quét các key **đã có** khớp tiền tố và lập chỉ mục trong nền (với nhiều key, việc này mất thời gian; `FT.INFO` cho biết tiến độ). Sau đó mọi thay đổi trên key khớp tiền tố được cập nhật vào chỉ mục **đồng bộ** trong lệnh ghi, nên truy vấn ngay sau `JSON.SET` đã thấy dữ liệu mới. Đã thử: thêm `product:1005` có thẻ `sale`, `FT.SEARCH idx:product '@tags:{sale}'` ngay sau đó trả 3 kết quả gồm `product:1005`.

So với chỉ mục tự làm bằng Set/Sorted set, chỉ mục này không thể lệch với dữ liệu vì Redis tự cập nhật: đó là cách sửa sự cố "chỉ mục tự làm lệch".

`FT.DROPINDEX idx:product` xoá chỉ mục nhưng **giữ** dữ liệu (đã thử: `EXISTS product:1001` vẫn trả 1); thêm `DD` thì xoá cả tài liệu. Đổi schema cần tạo chỉ mục mới (hoặc `FT.ALTER` để thêm trường), rồi chuyển truy vấn sang dùng alias (`FT.ALIASADD`) để đổi mà không sửa code.

**Hệ quả thực tế:** đặt tiền tố key theo thực thể để chỉ mục bao đúng tập cần tìm; dùng alias cho chỉ mục để đổi schema không gián đoạn.

### 3.3 Cú pháp truy vấn

`FT.SEARCH index query [RETURN ...] [SORTBY field ASC|DESC] [LIMIT offset num] [NOCONTENT]`

| Truy vấn | Ý nghĩa |
|---|---|
| `@name:(điện thoại)` | `name` chứa cả hai từ |
| `@name:(điện \| ốp)` | Chứa một trong hai từ |
| `@name:tho*` | Từ bắt đầu bằng `tho` |
| `@tags:{sale}` | Thẻ là `sale` |
| `@category:{phone \| audio}` | Danh mục là phone hoặc audio |
| `@price:[0 1000000]` | Giá từ 0 tới 1.000.000 (gồm hai biên) |
| `@price:[(1000000 +inf]` | Giá lớn hơn 1.000.000 |
| `-@tags:{hết-hàng}` | Phủ định |
| Nhiều điều kiện cách nhau bằng khoảng trắng | AND |

Đã thử trên dữ liệu ba sản phẩm (`1001` điện thoại 7,99 triệu, thẻ sale/new; `1002` ốp lưng 150 nghìn, thẻ sale; `1003` tai nghe 990 nghìn, thẻ new):

| Truy vấn | Kết quả |
|---|---|
| `@name:(điện thoại)` | `1001`, `1002` |
| `@tags:{sale} @price:[0 1000000]` sắp theo giá | `1002` |
| `@tags:{SALE}` | `1001`, `1002` (TAG mặc định không phân biệt hoa thường) |
| `@category:{phone\|audio}` sắp giá giảm | `1001`, `1003` |
| `@name:Điện*` | `1001`, `1002` (TEXT không phân biệt hoa thường) |

TEXT tách theo dấu câu và khoảng trắng, chuyển chữ thường, và với ngôn ngữ mặc định (tiếng Anh) có stemming tiếng Anh. TAG mặc định tách theo dấu phẩy và không phân biệt hoa thường (`CASESENSITIVE` để đổi).

**Hệ quả thực tế:** TAG cho giá trị rời rạc cần khớp chính xác, TEXT cho văn bản tự do, NUMERIC cho khoảng; viết truy vấn kết hợp thay vì lọc ở ứng dụng.

### 3.4 Tiếng Việt và tokenizer

Đã thử: `@name:(dien thoai)` (không dấu) trả **0** kết quả, dù có hai sản phẩm chứa "điện thoại". Query Engine không bỏ dấu (không có bước "ASCII folding" cho tiếng Việt), và "điện" với "dien" là hai từ khác nhau.

Một hệ quả nữa: `@name:thoa*` trả 0 kết quả vì "thoa" không phải tiền tố của "thoại" ("a" và "ạ" là hai ký tự khác nhau), trong khi `@name:tho*` trả 2.

Tokenizer tách theo khoảng trắng, nên "điện thoại" là hai từ "điện" và "thoại" (tiếng Việt viết theo âm tiết, nên tách theo khoảng trắng thực ra hợp lý cho tìm theo từ đơn); nhưng không hiểu cụm từ, không có từ đồng nghĩa, không xếp hạng theo ngữ cảnh như một search engine có analyzer tiếng Việt.

Cách xử lý tìm không dấu trong Redis (mục 4.4): lưu thêm một trường đã bỏ dấu (`name_ascii: "dien thoai shopnow x1"`) và lập chỉ mục cả hai trường; ứng dụng bỏ dấu câu truy vấn rồi tìm trên trường không dấu. Đó là cách sửa sự cố "gõ dien thoai không ra".

**Hệ quả thực tế:** với tìm kiếm văn bản tiếng Việt nghiêm túc, cần trường bỏ dấu hoặc search engine riêng; Redis Query Engine hợp với bộ lọc theo TAG và NUMERIC hơn là tìm kiếm văn bản.

### 3.5 Lỗi lập chỉ mục: cả tài liệu bị bỏ

Khi một trường khai báo `NUMERIC` nhưng giá trị trong tài liệu là chuỗi, Redis **không lập chỉ mục tài liệu đó**. Đã thử: `product:1004` có `"price":"5490000"` (chuỗi); sau khi tạo chỉ mục, `FT.INFO` cho `num_docs 3` (trên 4 sản phẩm) và `hash_indexing_failures 1`. Sản phẩm 1004 không xuất hiện trong **bất kỳ** truy vấn nào, kể cả truy vấn không liên quan tới giá (ví dụ đếm theo danh mục chỉ thấy `phone` và `accessory`, không thấy `tablet`). Không có lỗi nào khi ghi tài liệu.

Đó là sự cố "một sản phẩm không bao giờ xuất hiện" của ShopNow. Cách phòng:

- Kiểm tra kiểu khi ghi (schema ở service ghi, ví dụ class Java với trường `long price`).
- Theo dõi `hash_indexing_failures` trong `FT.INFO` (cảnh báo khi khác 0).
- Dùng `JSON.TYPE` để kiểm tra tài liệu nghi ngờ.

**Hệ quả thực tế:** một trường sai kiểu làm cả tài liệu biến mất khỏi kết quả tìm kiếm, im lặng; giám sát số lỗi lập chỉ mục.

### 3.6 Sắp xếp, phân trang và tổng hợp

- **Mặc định `LIMIT 0 10`**: `FT.SEARCH` chỉ trả 10 kết quả đầu, kèm tổng số khớp ở phần tử đầu tiên. Đã thử với 15 tài liệu: truy vấn `*` trả tổng 15 nhưng chỉ 10 key. Đó là sự cố "trang danh mục chỉ hiện 10 sản phẩm". Phân trang bằng `LIMIT offset num`.
- **`SORTBY field`** chỉ hiệu quả với trường `SORTABLE`; không có `SORTBY`, kết quả xếp theo điểm liên quan (TEXT) hoặc thứ tự nội bộ.
- **`RETURN n f1 ...`** chỉ trả các trường cần thay vì cả tài liệu; `NOCONTENT` chỉ trả key.
- **`FT.AGGREGATE`** cho tổng hợp. Đã thử đếm sản phẩm còn hàng theo danh mục:

```text
FT.AGGREGATE idx:product '@stock:[1 +inf]' GROUPBY 1 @category REDUCE COUNT 0 AS n SORTBY 2 @n DESC
  → category accessory n 1, category phone n 1
```

(Tai nghe có `stock` 0 nên không tính; máy tính bảng không có trong chỉ mục do lỗi kiểu ở mục 3.5.)

Phân trang sâu (`LIMIT 100000 20`) tốn tài nguyên như mọi hệ thống tìm kiếm; giới hạn số trang hoặc dùng `FT.AGGREGATE ... WITHCURSOR` để duyệt tập lớn.

Sơ đồ dưới đây theo một lần cập nhật tồn kho và truy vấn bộ lọc ngay sau đó.

```flow
title: Giảm tồn kho bằng JSON.NUMINCRBY, chỉ mục cập nhật, bộ lọc thấy ngay
actors: order-service, Redis (JSON + Query Engine), storefront-service
order-service -> Redis (JSON + Query Engine): JSON.NUMINCRBY product:1003 $.stock -1 | Sửa đúng một trường, nguyên tử.
Redis (JSON + Query Engine) -> Redis (JSON + Query Engine): cập nhật idx:product cho product:1003 | Đồng bộ trong lệnh ghi.
Redis (JSON + Query Engine) --> order-service: [0] | Tồn kho về 0.
storefront-service -> Redis (JSON + Query Engine): FT.SEARCH idx:product '@category:{audio} @stock:[1 +inf]' LIMIT 0 20
Redis (JSON + Query Engine) --> storefront-service: 0 kết quả | Tai nghe hết hàng biến khỏi bộ lọc ngay.
note: Nếu stock bị ghi thành chuỗi "0", cả tài liệu rời chỉ mục và không ai được báo lỗi
```

**Hệ quả thực tế:** luôn ghi `LIMIT` tường minh; khai báo `SORTABLE` cho trường sắp xếp; dùng `RETURN` để giảm dữ liệu trả về.

## 4. Sử dụng trong thực tế

Mục này sửa sáu vấn đề của ShopNow ở mục 1.1. Lệnh đã chạy trên Redis 8.2 (Query Engine và JSON có sẵn).

### 4.1 Sản phẩm lưu bằng JSON, cập nhật từng phần

Bối cảnh: sửa sự cố "sửa tồn kho phải ghi lại cả sản phẩm".

```text
JSON.SET product:1001 $ '{"name":"Điện thoại ShopNow X1","name_ascii":"dien thoai shopnow x1",
  "price":7990000,"category":"phone","tags":["sale","new"],"stock":12,"rating":4.5}'
JSON.NUMINCRBY product:1001 '$.stock' -1        # đơn mới: giảm tồn kho, nguyên tử
JSON.SET product:1001 '$.price' 7490000         # đổi giá: chỉ ghi một trường
JSON.ARRAPPEND product:1001 '$.tags' '"hot"'
```

Dữ liệu này là bản sao: nguồn sự thật của sản phẩm và tồn kho là database của catalog-service và inventory-service; consumer của sự kiện thay đổi cập nhật Redis bằng các lệnh theo đường dẫn. Với tồn kho, Redis chỉ dùng để hiển thị "còn hàng"; việc giữ hàng khi đặt đơn đi qua cổng tồn kho riêng (bài [Flash sale](system-design-flash-sale)).

### 4.2 Chỉ mục cho trang danh mục

Bối cảnh: sửa sự cố "lọc phải tải hết về ứng dụng" và "chỉ mục tự làm lệch".

```text
FT.CREATE idx:product:v1 ON JSON PREFIX 1 product:
  SCHEMA '$.name'       AS name       TEXT
         '$.name_ascii' AS name_ascii TEXT
         '$.price'      AS price      NUMERIC SORTABLE
         '$.rating'     AS rating     NUMERIC SORTABLE
         '$.category'   AS category   TAG
         '$.tags[*]'    AS tags       TAG
         '$.stock'      AS stock      NUMERIC
FT.ALIASADD idx:product idx:product:v1          # code luôn truy vấn alias idx:product
```

Khi cần đổi schema: tạo `idx:product:v2`, chờ lập chỉ mục xong (`FT.INFO` cho `percent_indexed` bằng 1), `FT.ALIASUPDATE idx:product idx:product:v2`, rồi `FT.DROPINDEX idx:product:v1` (không `DD`). Code không phải sửa.

Các Set `tag:*` và Sorted set `price` tự làm trước đây được bỏ; không còn đường cập nhật nào có thể quên sửa chỉ mục.

### 4.3 Bộ lọc trang danh mục có phân trang

Bối cảnh: sửa sự cố "chỉ hiện 10 sản phẩm".

```text
FT.SEARCH idx:product '@tags:{sale} @price:[0 1000000] @stock:[1 +inf]'
  SORTBY price ASC LIMIT 0 24 RETURN 3 name price rating
```

Phần tử đầu của kết quả là tổng số sản phẩm khớp, dùng để tính số trang; trang k dùng `LIMIT (k−1)×24 24`. Giới hạn số trang tối đa (ví dụ 50) để tránh phân trang sâu.

Từ Java (Jedis có API cho Query Engine; với Lettuce hoặc Spring Data Redis, gọi lệnh thô hoặc dùng thư viện Redis OM):

```java
// Jedis 6 (UnifiedJedis / JedisPooled)
SearchResult r = jedis.ftSearch("idx:product",
        "@tags:{sale} @price:[0 1000000] @stock:[1 +inf]",
        FTSearchParams.searchParams()
                .sortBy("price", SortingOrder.ASC)
                .limit(0, 24)
                .returnFields("name", "price", "rating"));
long total = r.getTotalResults();
List<Document> page = r.getDocuments();
```

### 4.4 Tìm không dấu

Bối cảnh: sửa sự cố "gõ dien thoai không ra".

Ứng dụng tạo trường `name_ascii` khi ghi (bỏ dấu, chữ thường, `đ` thành `d`) và bỏ dấu câu truy vấn khi tìm:

```java
static String fold(String s) {
    String n = Normalizer.normalize(s, Normalizer.Form.NFD)
            .replaceAll("\\p{M}", "");                       // bỏ dấu thanh và dấu mũ
    return n.replace('đ', 'd').replace('Đ', 'D').toLowerCase(Locale.ROOT);
}

String query = "@name_ascii:(" + escape(fold(userInput)) + ")";   // "dien thoai" khớp "dien thoai shopnow x1"
```

Kết hợp hai trường khi người dùng gõ có dấu: `@name:(điện thoại) | @name_ascii:(dien thoai)` để ưu tiên khớp đúng dấu. Phải **escape** ký tự đặc biệt của cú pháp truy vấn (`-`, `@`, `{`, `|`, `*`, ...) trong chuỗi người dùng nhập, nếu không truy vấn lỗi cú pháp hoặc có nghĩa khác.

Đây là giải pháp đủ dùng cho bộ lọc có ô tìm kiếm đơn giản. Khi tìm kiếm là tính năng chính (gợi ý, sửa lỗi gõ, đồng nghĩa, xếp hạng theo độ phổ biến), dùng search engine.

### 4.5 Đếm theo danh mục và giám sát chỉ mục

Bối cảnh: hiển thị số lượng bên cạnh mỗi bộ lọc, và sửa sự cố "sản phẩm không bao giờ xuất hiện".

```text
FT.AGGREGATE idx:product '@tags:{sale} @stock:[1 +inf]'
  GROUPBY 1 @category REDUCE COUNT 0 AS n SORTBY 2 @n DESC
```

Giám sát:

```bash
redis-cli FT.INFO idx:product | grep -A1 -E 'num_docs|hash_indexing_failures|percent_indexed'
```

Cảnh báo khi `hash_indexing_failures` khác 0 hoặc khi `num_docs` lệch nhiều so với số sản phẩm đang bán ở database. Trong service ghi, kiểm tra kiểu trước khi `JSON.SET` (class Java với `long price`, serialize bằng Jackson) để giá không bao giờ thành chuỗi.

### 4.6 Ước lượng bộ nhớ

Bối cảnh: dữ liệu và chỉ mục đều trong RAM.

Đo trên dữ liệu mẫu: `MEMORY USAGE product:1001` cho tài liệu; `FT.INFO` có các mục `inverted_sz_mb`, `offset_vectors_sz_mb`, `doc_table_size_mb`, `key_table_size_mb` cho chỉ mục. Ước lượng: (bộ nhớ tài liệu + bộ nhớ chỉ mục mỗi tài liệu) × số sản phẩm × hệ số dư. Với 200.000 sản phẩm khoảng 600 byte mỗi tài liệu, phần dữ liệu khoảng 120 MB, chưa kể chỉ mục; chỉ mục TEXT trên mô tả dài có thể lớn hơn cả dữ liệu. Chỉ lập chỉ mục những trường thật sự cần lọc; mô tả dài không cần tìm thì không khai báo.


### 4.7 Kiểm chứng bằng test

Bối cảnh: các lỗi của Query Engine (trường sai kiểu, quên `LIMIT`, không bỏ dấu) đều im lặng, nên phải có test bắt chúng. Test tích hợp với `redis:8.2` (có sẵn JSON và Query Engine):

```java
@BeforeEach
void setUp() {
    catalog.createIndex();                                       // FT.CREATE idx:product:v1 + alias
    catalog.save(product(1001, "Điện thoại ShopNow X1", 7_990_000, "phone", List.of("sale", "new"), 12));
    catalog.save(product(1002, "Ốp lưng điện thoại X1", 150_000, "accessory", List.of("sale"), 300));
    catalog.save(product(1003, "Tai nghe không dây", 990_000, "audio", List.of("new"), 0));
}

@Test
void filterBySaleAndPriceInStock() {
    assertThat(catalog.search("sale", 0, 1_000_000, true, 0, 24).ids()).containsExactly("product:1002");
}

@Test
void searchWithoutDiacriticsFindsProducts() {
    assertThat(catalog.searchName("dien thoai").ids()).containsExactlyInAnyOrder("product:1001", "product:1002");
}

@Test
void everySavedProductIsIndexed() {
    long saved = 3;
    long indexed = catalog.indexInfo().numDocs();
    assertThat(indexed).isEqualTo(saved);
    assertThat(catalog.indexInfo().indexingFailures()).isZero();
}

@Test
void paginationReturnsMoreThanTen() {
    IntStream.range(2000, 2030).forEach(i -> catalog.save(product(i, "Cáp sạc " + i, 99_000, "accessory", List.of("sale"), 5)));
    var page = catalog.search("sale", 0, 1_000_000, true, 0, 24);
    assertThat(page.total()).isEqualTo(32);
    assertThat(page.ids()).hasSize(24);
}
```

Test thứ ba là hàng rào cho sự cố "sản phẩm không bao giờ xuất hiện": nếu một đường ghi lưu giá dạng chuỗi, `indexingFailures` khác 0 và test đỏ. Test thứ hai giữ cho trường `name_ascii` luôn được ghi; test cuối bắt việc quên `LIMIT` (mặc định chỉ 10). Các test này cần đúng phiên bản Redis có Query Engine; với Redis 7 trở xuống, image phải có module RediSearch và RedisJSON (ví dụ `redis/redis-stack`).

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đến từ việc coi Query Engine như một database hoặc một search engine đầy đủ.

### 5.1 Trường sai kiểu làm tài liệu biến mất

- **Triệu chứng:** một số bản ghi có trong Redis nhưng không bao giờ xuất hiện trong kết quả tìm kiếm.
- **Nguyên nhân:** trường khai báo `NUMERIC` nhưng dữ liệu là chuỗi; tài liệu không được lập chỉ mục (mục 3.5).
- **Cách phát hiện:** `FT.INFO` có `hash_indexing_failures` khác 0; `JSON.TYPE` trên tài liệu nghi ngờ.
- **Cách sửa:** sửa dữ liệu và kiểm tra kiểu khi ghi; cảnh báo trên số lỗi lập chỉ mục.

### 5.2 Quên LIMIT

- **Triệu chứng:** danh sách chỉ có 10 phần tử dù tổng số lớn hơn.
- **Nguyên nhân:** mặc định `LIMIT 0 10` (mục 3.6).
- **Cách phát hiện:** so tổng số (phần tử đầu) với số tài liệu trả về.
- **Cách sửa:** luôn ghi `LIMIT` tường minh, có phân trang.

### 5.3 Tìm không dấu không ra kết quả

- **Triệu chứng:** người dùng gõ không dấu không thấy sản phẩm.
- **Nguyên nhân:** tokenizer không bỏ dấu tiếng Việt (mục 3.4).
- **Cách phát hiện:** thử truy vấn không dấu trong test.
- **Cách sửa:** trường bỏ dấu song song; search engine nếu tìm kiếm là tính năng chính.

### 5.4 Truy vấn từ chuỗi người dùng không escape

- **Triệu chứng:** lỗi `Syntax error` khi người dùng gõ dấu gạch ngang, `@`, `|`; hoặc kết quả sai vì `-` thành phủ định.
- **Nguyên nhân:** ghép chuỗi người dùng thẳng vào truy vấn.
- **Cách phát hiện:** test với chuỗi có ký tự đặc biệt.
- **Cách sửa:** escape ký tự đặc biệt, hoặc dùng tham số truy vấn (`PARAMS` với `DIALECT 2`).

### 5.5 Dùng Redis làm nguồn sự thật vì "có truy vấn rồi"

- **Triệu chứng:** sau khi Redis khởi động lại hoặc failover, một phần dữ liệu sản phẩm mất; không có cách đối soát.
- **Nguyên nhân:** dữ liệu và chỉ mục trong RAM; persistence có độ trễ; replication bất đồng bộ.
- **Cách phát hiện:** so số tài liệu với database sau sự cố.
- **Cách sửa:** database là nguồn sự thật; Redis là bản sao dựng lại được từ sự kiện hoặc nạp lại.

:::pitfall JSON.MERGE với null xoá trường
Theo chuẩn JSON Merge Patch, gán `null` trong `JSON.MERGE` là **xoá** trường (đã thấy: `rating` biến mất). Một API cập nhật một phần chuyển nguyên body client gửi sang `JSON.MERGE` sẽ để client vô tình xoá dữ liệu bằng cách gửi `null`. Kiểm tra và loại `null` không chủ đích trước khi gộp.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn.

**Lưu object trong Redis:**

| | String (JSON) | Hash | JSON |
|---|---|---|---|
| Lồng nhau | Có | Không | Có |
| Sửa từng phần nguyên tử | Không | Có (theo trường) | Có (theo đường dẫn) |
| Lập chỉ mục bằng Query Engine | Không | Có | Có |
| Bộ nhớ | Nhỏ nhất | Nhỏ (listpack) | Lớn hơn |

**Kiểu trường chỉ mục:**

| Dữ liệu | Kiểu |
|---|---|
| Danh mục, thẻ, trạng thái, id | TAG |
| Giá, tồn kho, điểm, thời gian | NUMERIC (SORTABLE nếu sắp xếp) |
| Tên, mô tả cần tìm theo từ | TEXT (kèm trường bỏ dấu cho tiếng Việt) |
| Toạ độ | GEO |

**Cây quyết định nhanh:**

```text
Cần lọc/tìm trên dữ liệu ở Redis?
├─ Dữ liệu chưa ở Redis, lớn hơn RAM, hoặc cần giao dịch → database / search engine
├─ Tìm kiếm văn bản là tính năng chính (tiếng Việt, gợi ý, sửa lỗi) → search engine
└─ Dữ liệu đã ở Redis để đọc nhanh, cần thêm bộ lọc → Query Engine (Redis 8)
     ├─ object lồng nhau → JSON; phẳng → Hash
     ├─ TAG cho giá trị rời rạc, NUMERIC SORTABLE cho khoảng và sắp xếp, TEXT + trường bỏ dấu
     ├─ alias cho chỉ mục; LIMIT tường minh; RETURN trường cần
     └─ giám sát hash_indexing_failures; kiểm tra kiểu khi ghi
```

## 7. Góc phỏng vấn

Câu hỏi về Query Engine thường xuất hiện khi bàn "Redis có tìm kiếm theo giá trị được không" hoặc "chỉ mục phụ trong Redis". Người phỏng vấn muốn thấy bạn biết cả khả năng mới và giới hạn của nó.

:::interview "Redis chỉ tra theo key. Muốn lọc sản phẩm theo thẻ và khoảng giá thì làm thế nào?"
**Cấu trúc câu trả lời:**

1. Cách cũ: chỉ mục tự làm bằng Set (thẻ → id) và Sorted set (giá), giao trên Redis; dễ lệch khi một đường cập nhật quên sửa chỉ mục.
2. Từ Redis 8 (trước đó là module RediSearch, RedisJSON): lưu sản phẩm bằng JSON hoặc Hash, `FT.CREATE ... PREFIX product: SCHEMA` với TAG cho thẻ, NUMERIC cho giá; Redis tự cập nhật chỉ mục khi key đổi.
3. `FT.SEARCH '@tags:{sale} @price:[0 1000000]' SORTBY price LIMIT 0 24`; `FT.AGGREGATE` cho đếm theo nhóm.
4. Giới hạn: mọi thứ trong RAM; tìm văn bản tiếng Việt không bỏ dấu; trường sai kiểu làm cả tài liệu rời chỉ mục; Redis vẫn là bản sao, không phải nguồn sự thật.

**Điểm cộng:** alias cho chỉ mục khi đổi schema; `LIMIT` mặc định 10; `hash_indexing_failures`; escape truy vấn; khi nào chuyển sang search engine.

**Câu trả lời bị trừ điểm:** "dùng SCAN qua mọi key rồi lọc".
:::

:::interview "JSON trong Redis khác lưu chuỗi JSON bằng SET thế nào?"
**Trả lời:** `SET` lưu chuỗi: muốn sửa một trường phải đọc cả chuỗi, parse, sửa, ghi lại, và hai request đồng thời ghi đè nhau. Kiểu JSON lưu tài liệu dạng cây, đọc và sửa theo JSONPath nguyên tử (`JSON.NUMINCRBY product:1 $.stock -1`, `JSON.ARRAPPEND`, `JSON.MERGE`), và có thể lập chỉ mục bằng Query Engine. Đổi lại tốn bộ nhớ hơn chuỗi; `JSON.MERGE` với `null` xoá trường. Với object phẳng chỉ cần sửa theo trường, Hash gọn hơn.

**Câu trả lời bị trừ điểm:** "JSON nhanh hơn vì Redis hiểu JSON".
:::

## Key takeaways

- Redis 8 có sẵn kiểu JSON và Query Engine (trước là RedisJSON, RediSearch); không cần cài module.
- JSON sửa theo đường dẫn nguyên tử (`JSON.NUMINCRBY`, `JSON.MERGE`); `null` trong MERGE xoá trường.
- Chỉ mục theo tiền tố key, tự cập nhật khi ghi; TAG cho giá trị rời rạc, NUMERIC cho khoảng, TEXT cho văn bản.
- Tìm văn bản không bỏ dấu tiếng Việt; cần trường bỏ dấu song song hoặc search engine riêng.
- Trường sai kiểu làm cả tài liệu rời chỉ mục im lặng: theo dõi `hash_indexing_failures`, kiểm tra kiểu khi ghi.
- `FT.SEARCH` mặc định trả 10 kết quả; luôn ghi LIMIT, dùng alias để đổi schema, Redis vẫn chỉ là bản sao.
