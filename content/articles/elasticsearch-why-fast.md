---
id: art-elasticsearch-why-fast
slug: elasticsearch-why-fast
title: "Vì sao Elasticsearch nhanh: FST, postings nén, skip list, WAND, BKD, doc values"
summary: "Bên trong Lucene: từ điển term bằng FST, postings nén, skip list và giao danh sách, block-max WAND cho top-k, BKD tree cho số, doc values dạng cột, bitset cache, page cache; khi nào nó không còn nhanh."
topic: elasticsearch
subtopic: "Nâng cao"
level: advanced
readTimeMin: 33
tags: [elasticsearch, lucene, fst, postings, skip-list, block-max-wand, bkd-tree, doc-values]
updatedAt: 2026-11-14
relatedQuestions: [q-elasticsearch-24, q-elasticsearch-25]
relatedArticles: [elasticsearch-fundamentals, elasticsearch-inverted-index-mapping, elasticsearch-bm25, elasticsearch-query-dsl, elasticsearch-aggregations, elasticsearch-write-path-nrt, elasticsearch-search-execution]
---

"Elasticsearch nhanh vì dùng inverted index" là câu trả lời đúng nhưng mới được một phần năm. Inverted index cho biết **nên đọc những gì**; nó không giải thích vì sao tra một term trong từ điển hàng trăm triệu term chỉ tốn vài micro giây, vì sao giao hai danh sách mỗi cái vài triệu document không cần đọc hết chúng, vì sao lấy top 10 trong 5 triệu kết quả không cần chấm điểm cả 5 triệu, hay vì sao lọc khoảng giá và đếm theo thương hiệu cũng nhanh như tìm từ. Mỗi câu hỏi đó có một cấu trúc dữ liệu riêng trong Lucene. Bài này đi qua từng cấu trúc, cái nó tối ưu, và những trường hợp mà không cấu trúc nào cứu được, để bạn biết vì sao một truy vấn nhanh và vì sao một truy vấn khác chậm.

## 1. Tổng quan: tốc độ của Elasticsearch đến từ đâu

Mục này trả lời: chi phí của một truy vấn gồm những phần nào, và Lucene làm gì để mỗi phần nhỏ đi.

### 1.1 Vấn đề cần giải quyết

**ShopNow** có 2 triệu sản phẩm và 60 triệu dòng đơn hàng. Một truy vấn trang tìm kiếm điển hình:

- tìm "tai nghe" trong tên (khoảng 40.000 sản phẩm khớp),
- lọc thương hiệu Sony (khoảng 30.000 sản phẩm Sony),
- lọc giá từ 1 tới 5 triệu (khoảng 600.000 sản phẩm),
- lấy 24 kết quả liên quan nhất,
- đếm theo 3 facet.

Trên PostgreSQL với `ILIKE` và `GROUP BY`, truy vấn này mất vài giây. Trên Elasticsearch, khoảng 20 ms. Đội kiến trúc muốn hiểu khoảng cách đó đến từ đâu, để biết khi nào nó còn đúng (thêm dữ liệu, thêm điều kiện) và khi nào không.

### 1.2 Chi phí của một truy vấn gồm những gì

1. **Tìm** term truy vấn trong từ điển của trường.
2. **Đọc** danh sách document chứa term (postings).
3. **Kết hợp** nhiều danh sách: giao, hợp, loại trừ.
4. **Lọc** theo khoảng số, ngày.
5. **Chấm điểm** và **giữ top-k**.
6. **Tổng hợp** (aggregation) trên tập kết quả.
7. **Đọc** nội dung của k kết quả để trả về.

Lucene có một cấu trúc riêng cho gần như mỗi bước: FST cho bước 1, postings nén cho bước 2, skip list cho bước 3, BKD tree cho bước 4, block-max WAND cho bước 5, doc values cho bước 6, stored fields nén cho bước 7. Bên dưới tất cả là page cache của hệ điều hành và việc segment bất biến.

Hình dung tra cứu trong một thư viện được tổ chức cực kỳ tốt: sổ mục lục có mục lục của chính nó (FST) nên mở đúng trang ngay; danh sách số hiệu sách được ghi gọn bằng khoảng cách giữa các số (nén); mỗi trang danh sách có ghi chú "số lớn nhất trên trang này" để nhảy trang (skip list); mỗi kệ có thẻ "cuốn hay nhất kệ này đạt mấy điểm" để bỏ qua cả kệ khi tìm 10 cuốn hay nhất (WAND); kho có bảng xếp theo năm xuất bản riêng để đếm và sắp (doc values).

### 1.3 Dùng để làm gì

Hiểu các cấu trúc này để:

- Dự đoán chi phí của truy vấn trước khi chạy.
- Chọn mapping và kiểu truy vấn đi đúng "đường nhanh".
- Giải thích kết quả profile API.
- Trả lời câu phỏng vấn "vì sao Elasticsearch nhanh" ở mức Senior.

### 1.4 Khi nào Elasticsearch không còn nhanh

Khi truy vấn buộc phải duyệt cả từ điển (wildcard đầu chuỗi), tính điểm cho mọi document (đếm chính xác tổng, `script_score`), gom quá nhiều dữ liệu về một nơi (phân trang sâu, `terms` với hàng triệu giá trị), đọc nhiều `_source` (trả về 10.000 document), hoặc chạy trên hàng nghìn shard nhỏ. Mục 3.10 tổng hợp.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Query DSL](elasticsearch-query-dsl), [Đường ghi và near real-time](elasticsearch-write-path-nrt).

- **Mục 2**: thuật ngữ.
- **Mục 3**: FST; postings nén; skip list và giao danh sách; block-max WAND; BKD tree; doc values; bitset cache; page cache và segment bất biến; song song; những gì không nhanh.
- **Mục 4**: so sánh với PostgreSQL có số liệu, đọc profile, đo dung lượng từng cấu trúc, thấy tác dụng của WAND, định cỡ page cache, đưa truy vấn về đường nhanh.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành.
- **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Phục vụ bước |
|---|---|---|
| **FST** (finite state transducer) | Automaton nén ánh xạ tiền tố term → vị trí trong từ điển | Tìm term |
| **Term dictionary** | Danh sách term đã sắp xếp, chia khối | Tìm term |
| **Postings** | Danh sách id document (và tần suất, vị trí) của term | Đọc danh sách |
| **Delta encoding** | Lưu khoảng cách giữa các id thay vì id | Nén postings |
| **Frame of reference / bit packing** | Nén một khối số bằng số bit cố định vừa đủ | Nén postings |
| **Skip data** | Điểm nhảy trong postings (mỗi khối 128 document) | Giao danh sách |
| **Impacts** | Cặp (tần suất, norm) lớn nhất mỗi khối | Chặn trên điểm |
| **Block-max WAND** | Bỏ qua khối không thể vào top-k | Top-k |
| **BKD tree** | Cây chia không gian nhiều chiều trên đĩa | Lọc khoảng số, ngày, địa lý |
| **Doc values** | Lưu theo cột, document → giá trị | Sort, aggregation |
| **Page cache** | Bộ nhớ đệm file của hệ điều hành | Mọi bước |
| **mmap** | Ánh xạ file vào bộ nhớ ảo | Đọc segment không qua heap |

**Mô hình tư duy:** tốc độ của Lucene đến từ nguyên tắc **"chỉ chạm vào những gì có thể là đáp án"**: mỗi cấu trúc giúp loại bỏ sớm phần chắc chắn không phải đáp án (term không khớp, document không giao, khối không thể vào top, vùng không nằm trong khoảng giá), và phần còn lại được lưu đủ gọn để nằm trong RAM. Một truy vấn chậm hầu như luôn là truy vấn mà Lucene không loại bỏ sớm được.

## 3. Cơ chế hoạt động

Mục này đi theo truy vấn ví dụ ở mục 1.1 qua từng cấu trúc, rồi tổng hợp những trường hợp không có đường tắt.

### 3.1 Từ điển term và FST

Mỗi trường của mỗi segment có một **term dictionary**: mọi term khác nhau, đã sắp xếp, chia thành các khối (khoảng 25–48 term mỗi khối), trong khối nén theo tiền tố chung (`nghe`, `nghệ`, `nghỉ` chỉ lưu phần khác nhau). Để biết term `nghe` nằm ở khối nào mà không đọc cả từ điển, Lucene có **term index** dạng **FST**:

1. FST là một automaton: các cạnh mang ký tự, đi theo ký tự của tiền tố term; điểm đến cho ra **giá trị** (vị trí khối trên đĩa).
2. FST chia sẻ cả **tiền tố** lẫn **hậu tố** chung (khác với trie chỉ chia tiền tố), nên rất nhỏ: term index của hàng chục triệu term thường chỉ vài MB.
3. Tra `nghe`: đi 4 cạnh trong FST (chi phí tỉ lệ độ dài term, không tỉ lệ số term), nhận vị trí khối, đọc một khối, tìm tuần tự trong khối.
4. FST cũng cho phép **duyệt giao với một automaton khác**: truy vấn `prefix`, `fuzzy` (automaton Levenshtein), `wildcard` có tiền tố cố định duyệt FST cùng automaton, bỏ qua cả nhánh không thể khớp.

Từ Lucene 9 (Elasticsearch 8), term index được đọc qua mmap thay vì nạp vào heap, nên số term lớn không còn chiếm heap như trước.

Hệ quả thực tế: tra term gần như không phụ thuộc kích thước từ điển. Nhưng `wildcard: "*1000*"` không có tiền tố, FST không cắt được nhánh nào: phải duyệt mọi term.

### 3.2 Postings nén

Postings của term `tai`: id document tăng dần `[3, 7, 12, 13, 20, 104, ...]`. Lucene lưu:

1. **Delta encoding**: thay id bằng khoảng cách: `[3, 4, 5, 1, 7, 84, ...]`. Khoảng cách nhỏ hơn nhiều so với id.
2. **Khối 128 phần tử**, mỗi khối nén bằng **bit packing** (frame of reference): tìm số bit cần cho giá trị lớn nhất của khối (ví dụ 7 bit cho số ≤ 127), rồi xếp 128 số liền nhau với 7 bit mỗi số. Lucene dùng biến thể có xử lý ngoại lệ (PFOR) để vài giá trị lớn bất thường không làm cả khối tốn bit.
3. Phần cuối không đủ 128 phần tử dùng mã độ dài thay đổi (variable byte).
4. Tần suất (`freq`) nén tương tự trong luồng riêng; vị trí (`positions`) và offset nằm ở file khác, chỉ đọc khi truy vấn cần (cụm từ, highlight).

Giải nén một khối là vòng lặp đơn giản trên mảng số nguyên, thân thiện với CPU (có thể dùng lệnh vector). Postings của một term phổ biến với 1 triệu document thường chỉ vài trăm KB tới vài MB.

Hệ quả thực tế: postings nhỏ nghĩa là **đọc ít byte** và **nằm vừa page cache**: phần lớn truy vấn không chạm đĩa.

### 3.3 Skip list và giao danh sách

Giao `tai` (40.000 document) với `sony` (30.000 document) bằng cách đọc cả hai từ đầu tới cuối thì vẫn là 70.000 bước. Lucene làm tốt hơn với **skip data**:

1. Cùng với mỗi khối 128 document, Lucene lưu id cuối của khối và vị trí khối trên đĩa, nhiều cấp (cấp cao bỏ qua nhiều khối hơn).
2. Iterator có hai thao tác: `nextDoc()` (document kế tiếp) và `advance(target)` (document đầu tiên có id ≥ target).
3. `advance` dùng skip data để nhảy thẳng tới khối có thể chứa `target`, chỉ giải nén khối đó.
4. Giao kiểu "nhảy cóc" (leapfrog): lấy document kế tiếp của danh sách ngắn nhất (`sony`), `advance` danh sách kia tới id đó; nếu khớp thì ghi nhận; nếu danh sách kia vượt qua, `advance` danh sách ngắn tới id mới; lặp lại.

Với hai danh sách thưa và ít giao nhau, số khối được giải nén nhỏ hơn rất nhiều so với tổng độ dài. Chi phí giao gần với **độ dài danh sách ngắn nhất** chứ không phải tổng.

Hệ quả thực tế: thêm một điều kiện chặt (`brand = sony`) làm truy vấn **nhanh hơn**, không chậm hơn, vì nó trở thành danh sách dẫn đường ngắn.

### 3.4 Block-max WAND: top-k mà không chấm điểm hết

Truy vấn `match: "tai nghe"` (OR mặc định) có thể khớp 300.000 document; người dùng chỉ cần 24. Chấm BM25 cho cả 300.000 là lãng phí. Từ Elasticsearch 7 (Lucene 8), Lucene dùng **block-max WAND** (và các biến thể MaxScore ở các bản sau):

1. Lúc ghi, mỗi khối postings lưu thêm **impacts**: các cặp (tần suất, norm) "tốt nhất" trong khối, đủ để tính **điểm tối đa** mà một document trong khối có thể đạt cho term đó.
2. Lúc tìm, Lucene giữ một hàng đợi top-k; điểm của phần tử thứ k là **ngưỡng**.
3. Với mỗi vùng document, cộng các điểm tối đa của các khối term đang xét; nếu tổng **nhỏ hơn ngưỡng**, không document nào trong vùng đó vào được top-k: **bỏ qua cả vùng**, không giải nén, không chấm điểm.
4. Ngưỡng tăng dần khi tìm được document tốt, nên càng về sau càng bỏ qua được nhiều.

Điều kiện để WAND hoạt động: không cần đếm chính xác tổng số kết quả. Đó là lý do `track_total_hits` mặc định là 10.000: sau khi đếm đủ 10.000, Lucene được phép bắt đầu bỏ qua. Đặt `track_total_hits: true` tắt tối ưu này.

```flow
title: Top 10 với block-max WAND: bỏ qua các khối không thể vào top
actors: Truy vấn tai OR nghe, Postings tai, Postings nghe, Hàng đợi top 10
Truy vấn tai OR nghe -> Hàng đợi top 10: hàng đợi chưa đầy: ngưỡng = 0
Truy vấn tai OR nghe -> Postings tai: chấm điểm các document đầu tiên, hàng đợi đầy, ngưỡng = 6,8 | Điểm của kết quả thứ 10 hiện tại.
Truy vấn tai OR nghe -> Postings tai: khối 37: điểm tối đa của tai trong khối = 2,1
Truy vấn tai OR nghe -> Postings nghe: khối tương ứng: điểm tối đa của nghe = 2,3
Truy vấn tai OR nghe -> Truy vấn tai OR nghe: 2,1 + 2,3 = 4,4 < 6,8: không document nào ở đây vào top 10 | Bỏ qua cả khối: không giải nén, không chấm điểm.
Truy vấn tai OR nghe -> Postings tai: khối 38: điểm tối đa 4,0; nghe: 3,5; tổng 7,5 > 6,8
Postings tai --> Hàng đợi top 10: giải nén và chấm điểm khối 38: một document đạt 7,2, vào top, ngưỡng tăng lên 6,9
note Hàng đợi top 10: 300.000 document khớp nhưng chỉ vài nghìn được chấm điểm; đếm tổng chính xác sẽ phá tối ưu này
```

Hệ quả thực tế: truy vấn rộng ("tai nghe") nhanh gần bằng truy vấn hẹp nhờ WAND. Các thứ làm mất WAND: `track_total_hits: true`, `function_score` tuỳ ý (điểm không còn chặn trên được), sắp theo trường khác điểm (khi đó dùng tối ưu khác). `rank_feature` được thiết kế để giữ được WAND (bài [BM25](elasticsearch-bm25)).

### 3.5 BKD tree cho số, ngày và địa lý

Lọc `price` từ 1 tới 5 triệu bằng inverted index kiểu cũ (mỗi giá là một term) phải gộp hàng nghìn postings. Từ Lucene 6, số, ngày, IP, toạ độ được lưu bằng **points** trong **BKD tree** (block KD-tree):

1. Lúc ghi segment, các điểm (giá trị) được chia đệ quy theo trung vị thành cây nhị phân; mỗi lá chứa một khối khoảng 512 điểm kèm id document, lưu liền nhau trên đĩa. Nút trong lưu khoảng giá trị (min, max) của cây con.
2. Truy vấn `range [a, b]` duyệt cây từ gốc:
   - Nút có khoảng **nằm ngoài** `[a, b]`: bỏ qua cả cây con.
   - Nút có khoảng **nằm trọn trong** `[a, b]`: lấy toàn bộ id của cây con mà không cần so từng giá trị.
   - Nút **giao một phần**: đi xuống, tới lá thì so từng giá trị.
3. Kết quả là tập id (thường thành bitset) dùng để giao với các điều kiện khác.

Với nhiều chiều (toạ độ địa lý lat, lon), cây chia luân phiên theo chiều, cùng nguyên tắc. Elasticsearch còn có tối ưu: khi điều kiện `range` khớp **gần hết** index, hoặc khi giao với một danh sách rất ngắn, nó có thể dùng doc values để kiểm tra từng document của danh sách ngắn thay vì duyệt BKD (`IndexOrDocValuesQuery`), chọn đường rẻ hơn theo ước lượng chi phí.

Hệ quả thực tế: lọc khoảng trên số, ngày rất nhanh và không phụ thuộc số giá trị khác nhau. Đây là lý do `price` nên là số, không phải `keyword`; và mã định danh chỉ tra chính xác thì ngược lại, nên là `keyword`.

### 3.6 Doc values: dữ liệu dạng cột

Inverted index trả lời "term → document"; sort và aggregation cần "document → giá trị". **Doc values** lưu mỗi trường thành một cột trên đĩa:

1. **Số**: nén theo khối bằng các kỹ thuật như trừ giá trị nhỏ nhất, chia ước chung lớn nhất (giá theo nghìn đồng), bảng tra khi ít giá trị khác nhau, bit packing.
2. **`keyword`**: cột lưu **ordinal** (số thứ tự trong từ điển đã sắp của segment), kèm từ điển riêng; aggregation đếm theo ordinal.
3. Truy cập theo id document gần như là tra mảng; duyệt tuần tự theo id (khi aggregation đi qua tập kết quả tăng dần) là đọc tuần tự, thân thiện với page cache và CPU.
4. Nằm trên đĩa, đọc qua mmap: không chiếm heap (khác với `fielddata` cũ dựng trong heap).

Hệ quả thực tế: aggregation trên hàng triệu document chạy trong vài chục mili giây vì nó chỉ quét **một vài cột** của **các document khớp**, không đọc document. Đây là cùng ý tưởng của các database phân tích dạng cột.

### 3.7 Bitset cache và các tầng cache

1. **Node query cache**: kết quả của filter lặp lại được lưu dạng bitset theo segment (bài [Query DSL](elasticsearch-query-dsl)). Lần sau, filter là một phép giao bit.
2. **Shard request cache**: kết quả cả request (mặc định với `size: 0`) theo shard, vô hiệu khi refresh.
3. **Page cache** của hệ điều hành: dữ liệu file của segment.

Segment bất biến làm cache **đơn giản và an toàn**: bitset của segment đúng mãi tới khi segment bị merge mất; không có chuyện dữ liệu đổi dưới chân cache.

### 3.8 Page cache, mmap và segment bất biến

Lucene mở file segment bằng `MMapDirectory`: file được ánh xạ vào không gian địa chỉ; đọc là truy cập bộ nhớ, hệ điều hành tự nạp trang từ đĩa vào page cache khi cần và giữ trang nóng.

Hệ quả:

- Dữ liệu nóng (term index, postings hay dùng, doc values của trường facet) nằm trong RAM **ngoài heap JVM**: không ảnh hưởng GC.
- Đó là lý do khuyến nghị heap **không quá 50% RAM** và dưới khoảng 31 GB (giữ compressed oops): phần RAM còn lại là page cache, quan trọng không kém heap.
- Segment bất biến: nhiều luồng đọc cùng lúc không cần khoá; nén mạnh được vì không bao giờ phải sửa tại chỗ.

### 3.9 Song song

1. **Giữa các shard**: truy vấn chạy đồng thời trên mọi shard (mỗi shard một luồng trong thread pool `search`), trên nhiều node.
2. **Trong một shard**: một shard gồm nhiều segment; theo truyền thống chúng được duyệt tuần tự trong một luồng. Các bản Elasticsearch 8.x gần đây hỗ trợ tìm song song giữa các segment của một shard cho một số loại truy vấn và aggregation, giúp truy vấn nặng trên shard lớn tận dụng nhiều nhân hơn.
3. **Kết quả ghép ở coordinating node**: chỉ top-k và kết quả aggregation trung gian, không phải toàn bộ dữ liệu.

### 3.10 Những gì không có đường tắt

```flow
title: Truy vấn "tai nghe" + brand + range giá: mỗi điều kiện dùng cấu trúc riêng
actors: Truy vấn, FST và postings, BKD tree price, Bitset cache
Truy vấn -> FST và postings: tra tai, nghe qua FST: vài micro giây mỗi term | Không phụ thuộc kích thước từ điển.
Truy vấn -> Bitset cache: filter brand = sony: đã có bitset của segment | Lần đầu tạo từ postings của term sony.
Truy vấn -> BKD tree price: range 1–5 triệu: bỏ qua cây con ngoài khoảng, lấy nguyên cây con nằm trọn trong khoảng
BKD tree price --> Truy vấn: tập id 600.000 document | Rộng: có thể kiểm tra bằng doc values trên tập ngắn hơn.
Truy vấn -> Truy vấn: dẫn đường bằng danh sách ngắn nhất (sony), advance các danh sách khác bằng skip list
Truy vấn -> FST và postings: chấm BM25 chỉ cho document qua mọi filter, block-max WAND bỏ khối không vào top 24
Truy vấn -> Truy vấn: aggregation facet duyệt doc values của tập kết quả
note Truy vấn: không bước nào đọc document không liên quan; mọi cấu trúc nằm trong page cache: ~20 ms
```

Những trường hợp các cấu trúc trên không giúp được:

| Trường hợp | Vì sao chậm |
|---|---|
| `wildcard`/`regexp` không có tiền tố | Duyệt toàn bộ từ điển term |
| `track_total_hits: true` trên tập lớn | Phải đếm hết, mất WAND |
| `script_score`, `script` query | Chạy script cho mỗi document khớp |
| Phân trang sâu (`from` lớn) | Mỗi shard giữ `from + size` ứng viên |
| `terms` aggregation trên trường triệu giá trị | Global ordinals lớn, nhiều bucket |
| Trả về nhiều `_source` | Giải nén stored fields cho từng document |
| Hàng nghìn shard nhỏ | Chi phí cố định mỗi shard nhân lên |
| Dữ liệu không vừa page cache | Mọi bước thành đọc đĩa ngẫu nhiên |
| Runtime field | Tính lúc truy vấn từ `_source` |

## 4. Sử dụng trong thực tế

### 4.1 So sánh với PostgreSQL bằng số đo

Cùng dữ liệu 2 triệu sản phẩm, cùng máy 8 nhân, 32 GB RAM (PostgreSQL 16 và Elasticsearch 8, mỗi bên có cả máy):

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT sku, name FROM products
 WHERE name ILIKE '%tai nghe%' AND brand = 'Sony' AND price BETWEEN 1000000 AND 5000000
 ORDER BY sold_30d DESC LIMIT 24;
```

```text
Limit  (actual time=1712.4..1712.5 rows=24)
  -> Sort (top-N heapsort)
     -> Seq Scan on products  (rows=2000000 ... Filter: name ~~* '%tai nghe%' AND ...)
        Rows Removed by Filter: 1998612
        Buffers: shared hit=48211 read=96011
```

`ILIKE` có `%` ở đầu nên không dùng được B-tree: quét 2 triệu dòng, đọc 144.000 trang. Thêm chỉ mục `pg_trgm` GIN thì giảm còn khoảng 80–200 ms (trigram cũng là một dạng inverted index), nhưng vẫn không có xếp hạng BM25, không hiểu không dấu, không facet trong cùng truy vấn.

Phía Elasticsearch, cùng yêu cầu kèm 3 facet: `took` 18–25 ms. Bảng tóm tắt:

| Bước | PostgreSQL `ILIKE` | PostgreSQL `pg_trgm` | Elasticsearch |
|---|---|---|---|
| Tìm văn bản | Quét bảng | Inverted index trigram | Inverted index term + FST |
| Lọc thương hiệu | Lọc từng dòng | Bitmap scan nếu có chỉ mục | Bitset cache |
| Lọc giá | Lọc từng dòng | B-tree | BKD tree |
| Top-k theo liên quan | Không có | Không có | BM25 + WAND |
| Facet | Thêm truy vấn `GROUP BY` | Thêm truy vấn | Doc values, cùng request |

Kết luận đúng mực: khoảng cách lớn nhất đến từ **không quét bảng** và **làm mọi thứ trong một lượt** trên cấu trúc chuyên dụng; với một trong các bước riêng lẻ, database có chỉ mục phù hợp cũng nhanh.

### 4.2 Đọc profile để thấy thời gian ở đâu

```http
GET /products/_search
{ "profile": true, "size": 24,
  "query": { "bool": {
    "must":   [ { "match": { "name": "tai nghe" } } ],
    "filter": [ { "term": { "brand": "sony" } },
                { "range": { "price": { "gte": 1000000, "lte": 5000000 } } } ] } } }
```

Output rút gọn (một shard):

```text
BooleanQuery                       time 6.1ms
  +name:tai +name:nghe (scoring)    time 2.4ms   next_doc 812, advance 1903, score 1460
  #brand:sony (ConstantScore)       time 0.3ms   cached
  #price:[1000000 TO 5000000]       time 1.9ms   build_scorer 1.2ms
collector: SimpleTopScoreDocCollector  time 0.9ms
```

Cách đọc:

- `advance` nhiều hơn `next_doc`: truy vấn đang được dẫn bởi danh sách ngắn và nhảy bằng skip list, đúng như mong đợi.
- `score` chỉ 1.460 lần trên hàng chục nghìn document khớp: WAND đang bỏ qua phần lớn.
- `brand:sony` có `cached`: bitset từ node query cache.
- `price` tốn ở `build_scorer`: duyệt BKD tree để dựng tập id; nếu filter này lặp lại nhiều với cùng khoảng, nó cũng sẽ được cache.

Khi một truy vấn chậm, profile cho biết nó đang mất thời gian ở bước nào trong mục 1.2, và vì vậy thiếu cấu trúc nào.

### 4.3 Đo dung lượng từng cấu trúc

```http
POST /products/_disk_usage?run_expensive_tasks=true&filter_path=*.all_fields,*.fields.name,*.fields.price,*.fields.brand
```

Kết quả ở ShopNow (tóm tắt):

| Trường | Inverted index | Points (BKD) | Doc values | Norms |
|---|---|---|---|---|
| `name` | 410 MB (gồm positions) | — | — | 2 MB |
| `price` | — | 18 MB | 9 MB | — |
| `brand` | 6 MB | — | 4 MB | — |
| `_source` (stored) | — | — | — | 2,1 GB |

Những gì đáng chú ý: `brand` 2 triệu document chỉ 10 MB (8.000 giá trị khác nhau, ordinal nhỏ, nén tốt); `price` cả BKD lẫn doc values chưa tới 30 MB; phần lớn dung lượng là `_source` và positions của `name`. Phần **nóng** cho truy vấn (term index, postings, BKD, doc values của các trường facet) chỉ vài trăm MB: vừa gọn trong page cache. `_source` chỉ cần cho 24 kết quả mỗi truy vấn.

### 4.4 Thấy tác dụng của WAND

Cùng truy vấn rộng `match: "tai nghe"` (OR, khoảng 300.000 kết quả), đo `took` trung bình 200 lần:

| Cấu hình | `took` p50 | Ghi chú |
|---|---|---|
| Mặc định (`track_total_hits: 10000`) | 9 ms | WAND hoạt động sau 10.000 kết quả đầu |
| `track_total_hits: false` | 7 ms | WAND hoạt động từ đầu |
| `track_total_hits: true` | 38 ms | Phải duyệt và đếm hết |
| `function_score` với `script_score` | 95 ms | Không chặn trên được điểm |
| `rank_feature` trong `should` | 10 ms | Giữ được WAND |

Bài học cho thiết kế API: giao diện hiển thị "hơn 10.000 kết quả" thay vì con số chính xác; tín hiệu độ phổ biến dùng `rank_feature`. Số liệu tuyệt đối phụ thuộc phần cứng; tỉ lệ giữa các dòng mới là điều quan trọng.

### 4.5 Định cỡ bộ nhớ: heap và page cache

Data node ShopNow: 64 GB RAM. Phân bổ:

- Heap JVM: 30 GB (Elasticsearch 8 tự đặt heap theo vai trò và RAM nếu không cấu hình; khi đặt tay, giữ `-Xms` = `-Xmx` và dưới ngưỡng compressed oops, khoảng 31 GB).
- Phần còn lại (~34 GB): page cache cho file segment.

Kiểm tra page cache có đủ không:

```bash
# Trên data node: tỉ lệ đọc đĩa khi tải tìm kiếm ổn định
iostat -x 5          # cột r/s và %util của ổ dữ liệu
GET /_nodes/stats/fs,os   # os.mem, fs.io_stats
```

Dấu hiệu thiếu page cache: đọc đĩa tăng tỉ lệ với tải tìm kiếm, p99 dao động mạnh, nhất là sau khi có merge lớn hoặc khởi động lại node (cache nguội). Cách xử lý: tăng RAM, giảm dữ liệu nóng (tắt positions không dùng, `index: false` cho trường không tìm), tách dữ liệu ít dùng sang node khác (kiến trúc hot-warm, bài [Shard và sizing](elasticsearch-shards-sizing)). Không tăng heap để "có thêm cache": heap lớn hơn lấy mất page cache và làm GC dừng lâu hơn.

### 4.6 Đưa truy vấn về đường nhanh

Danh sách kiểm tra ShopNow dùng khi review truy vấn mới:

1. Mã định danh tra chính xác là `keyword`, không phải số.
2. Điều kiện cứng nằm trong `filter`; filter thời gian làm tròn `now` để cache được.
3. Tín hiệu xếp hạng số dùng `rank_feature`, không `script_score`.
4. Không đếm tổng chính xác khi không cần.
5. Không `wildcard`/`regexp` đầu chuỗi; dùng trường `wildcard`, n-gram, edge n-gram.
6. Trả về ít trường (`_source` filtering) hoặc dùng `fields`/`docvalue_fields` cho vài trường số.
7. Facet trên `keyword` có số giá trị vừa phải; trường nhiều giá trị và refresh dày cân nhắc `eager_global_ordinals`.
8. Phân trang sâu dùng `search_after` (bài [Thực thi truy vấn](elasticsearch-search-execution)).
9. Shard đủ lớn (không phải hàng trăm shard vài MB).

Mỗi mục tương ứng một cấu trúc ở mục 3: vi phạm mục nào là mất đường tắt tương ứng.

### 4.7 Đo hiệu năng có hệ thống

Đo bằng tay vài truy vấn dễ sai vì cache nóng/nguội. ShopNow dùng hai mức:

- **Rally** (công cụ benchmark của Elastic) với "track" tự định nghĩa: bộ document mẫu và 50 truy vấn thật lấy từ log, chạy trước và sau mỗi thay đổi mapping hoặc phiên bản; báo cáo thông lượng và phân vị độ trễ.
- **Đo trên production**: slow log của search (`index.search.slowlog.threshold.query.warn: 500ms`) và metric p95, p99 theo loại truy vấn (gắn tên truy vấn trong header `X-Opaque-Id` để slow log và task API hiển thị được nguồn gốc).

Quy tắc: không kết luận từ lần chạy đầu (cache nguội) hay từ một truy vấn đơn lẻ; so sánh phân vị trên tập truy vấn đại diện.

### 4.8 Thí nghiệm nhỏ: giao danh sách có và không có nhảy cóc

Để cảm nhận vì sao skip list quan trọng, đội ShopNow viết một thí nghiệm Java trong buổi chia sẻ nội bộ (rút gọn, không phải mã của Lucene): hai danh sách id tăng dần, một dài (`tai`, 2 triệu phần tử) và một ngắn (`sony`, 5.000 phần tử, rải đều).

```java
import java.util.Arrays;

final class Intersect {
    // Cách 1: đi song song hai danh sách từ đầu tới cuối
    static int linear(int[] a, int[] b) {
        int i = 0, j = 0, hits = 0;
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) { hits++; i++; j++; }
            else if (a[i] < b[j]) i++; else j++;
        }
        return hits;
    }

    // Cách 2: dẫn đường bằng danh sách ngắn, "advance" danh sách dài bằng tìm kiếm nhảy
    static int leapfrog(int[] shortList, int[] longList) {
        int pos = 0, hits = 0;
        for (int target : shortList) {
            int bound = 1;                                        // nhảy cấp số nhân rồi tìm nhị phân
            while (pos + bound < longList.length && longList[pos + bound] < target) bound <<= 1;
            int lo = pos + (bound >> 1), hi = Math.min(pos + bound, longList.length - 1);
            int idx = Arrays.binarySearch(longList, lo, hi + 1, target);
            if (idx >= 0) { hits++; pos = idx + 1; } else { pos = -idx - 1; }
            if (pos >= longList.length) break;
        }
        return hits;
    }
}
```

Kết quả trên laptop: cách 1 duyệt khoảng 2 triệu bước (~4 ms), cách 2 khoảng 5.000 × log(khoảng cách) bước (~0,15 ms). Cách 2 mô phỏng ý tưởng của `advance` dùng skip data: chi phí theo **danh sách ngắn**, không theo tổng độ dài.

Điểm quyết định khi đọc thí nghiệm:

- Lucene không tìm nhị phân trên mảng thô: postings nén theo khối, nên "nhảy" là dùng skip data để tới đúng khối rồi chỉ giải nén khối đó. Ý tưởng giống, chi tiết khác.
- Lợi thế biến mất khi hai danh sách dài ngang nhau và giao nhau dày (ví dụ `tai` và `nghe`, gần như luôn đi cùng nhau): khi đó mọi khối đều phải đọc. Đó là lúc block-max WAND (bỏ khối theo điểm) và bitset cache (với filter) gánh phần còn lại.
- Thêm điều kiện chặt (một thương hiệu ít sản phẩm) làm truy vấn nhanh hơn, như thí nghiệm cho thấy: danh sách dẫn đường ngắn hơn.

Kiểm chứng trên Elasticsearch thật: chạy profile cho `tai nghe` có và không có filter `brand`; số lần `advance` và tổng thời gian của nút `BooleanQuery` phản ánh đúng xu hướng của thí nghiệm.

## 5. Bẫy thường gặp và sự cố

### 5.1 Đếm tổng chính xác ở mọi truy vấn

- **Triệu chứng:** sau khi giao diện yêu cầu "hiển thị đúng số kết quả", p95 tìm kiếm tăng gấp 4 với truy vấn rộng.
- **Nguyên nhân gốc:** `track_total_hits: true` buộc duyệt và đếm mọi document khớp, tắt block-max WAND.
- **Khắc phục ngay:** quay về mặc định, hiển thị "hơn 10.000".
- **Phòng ngừa:** thống nhất với đội sản phẩm; chỉ trang quản trị (tập nhỏ) đếm chính xác.

### 5.2 Heap quá lớn, page cache quá nhỏ

- **Triệu chứng:** tăng heap từ 16 lên 48 GB trên máy 64 GB "để nhanh hơn"; tìm kiếm chậm hơn, GC dừng lâu hơn.
- **Nguyên nhân gốc:** page cache còn 16 GB, không chứa nổi dữ liệu nóng; heap vượt ngưỡng compressed oops.
- **Khắc phục ngay:** đưa heap về khoảng 30 GB.
- **Phòng ngừa:** heap ≤ 50% RAM và dưới ~31 GB; theo dõi đọc đĩa.

### 5.3 `script_score` cho mọi truy vấn

- **Triệu chứng:** thêm công thức xếp hạng bằng Painless, p99 từ 60 ms lên 400 ms.
- **Nguyên nhân gốc:** script chạy cho mọi document khớp; không chặn trên được điểm nên mất WAND.
- **Khắc phục ngay:** chuyển sang `rank_feature` hoặc hàm có sẵn.
- **Phòng ngừa:** review truy vấn bằng profile và Rally trước khi triển khai.

### 5.4 Mã định danh lưu dạng số

- **Triệu chứng:** tra đơn theo `order_id` (dạng số dài) chậm hơn mong đợi khi kết hợp nhiều `terms`.
- **Nguyên nhân gốc:** trường số đi qua BKD tree, tối ưu cho khoảng; tra chính xác nhiều giá trị chậm hơn tra term trong inverted index.
- **Khắc phục ngay:** thêm multi-field `keyword`.
- **Phòng ngừa:** kiểu trường theo cách truy vấn.

### 5.5 Benchmark trên cache nóng

- **Triệu chứng:** thử nghiệm cho p99 15 ms; production p99 300 ms sau mỗi lần deploy node.
- **Nguyên nhân gốc:** đo lặp một truy vấn trên dữ liệu nằm sẵn trong page cache và node query cache; production có tập truy vấn đa dạng và cache nguội sau khởi động lại.
- **Khắc phục ngay:** làm nóng có chủ đích sau khởi động (chạy bộ truy vấn phổ biến).
- **Phòng ngừa:** Rally với tập truy vấn thật, đo cả trạng thái nguội.

:::pitfall Giải thích "Elasticsearch nhanh vì để mọi thứ trong RAM"
Elasticsearch giữ rất ít dữ liệu tìm kiếm trong heap; phần lớn nằm trên đĩa dưới dạng nén và được hệ điều hành cache. Nó nhanh vì cấu trúc dữ liệu cho phép chạm ít byte (FST, postings nén, skip list, WAND, BKD, doc values), và nhờ ít byte nên chúng vừa page cache. Tăng heap không làm nó nhanh hơn, thường làm chậm đi.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cấu trúc | Tối ưu cho | Cái giá | Tương đương ở database |
|---|---|---|---|
| Inverted index + FST | Tra term, tiền tố, fuzzy | Ghi chậm hơn (phân tích), không cập nhật tại chỗ | GIN |
| Postings nén + skip list | Đọc và giao danh sách | Giải nén khi đọc | Bitmap index |
| Block-max WAND | Top-k theo điểm | Không đếm chính xác | Không có |
| BKD tree | Khoảng số, ngày, địa lý | Không tối ưu tra chính xác nhiều giá trị | B-tree, GiST |
| Doc values | Sort, aggregation | Thêm dung lượng | Lưu trữ dạng cột |
| Bitset cache | Filter lặp lại | Heap, chỉ với segment lớn | Kết quả cache |
| Segment bất biến | Đọc không khoá, cache an toàn, nén mạnh | Update đắt, cần merge | MVCC (khác cách) |

Không dùng Elasticsearch khi bài toán chủ yếu là tra theo khoá, cập nhật thường xuyên từng trường, join và transaction: các cấu trúc trên không giúp, còn chi phí ghi và đồng bộ thì vẫn phải trả.

## 7. Vận hành production

- **RAM**: heap ≤ 50% và dưới ~31 GB; phần còn lại cho page cache; theo dõi đọc đĩa của data node như chỉ số sớm của thiếu bộ nhớ.
- **Đĩa**: SSD cho data node phục vụ tìm kiếm; đọc ngẫu nhiên khi page cache không đủ sẽ quyết định p99.
- **Cache**: theo dõi `query_cache` (hit, miss, evictions) và `request_cache`; tỉ lệ hit thấp với filter lặp lại là dấu hiệu filter không ổn định (`now` không làm tròn).
- **Segment**: số segment mỗi shard ổn định; index chỉ đọc được force merge; tránh nhiều shard nhỏ.
- **Làm nóng sau khởi động lại**: chạy bộ truy vấn phổ biến trước khi đưa node vào nhận tải (hoặc chấp nhận vài phút p99 cao).
- **Review truy vấn**: profile và Rally là một bước trong quy trình thay đổi truy vấn, mapping, phiên bản.
- **Slow log và `X-Opaque-Id`**: gắn nguồn cho mỗi truy vấn để biết truy vấn chậm đến từ đâu.

## 8. Góc phỏng vấn

:::interview "Vì sao Elasticsearch tìm kiếm nhanh? Các cấu trúc dữ liệu bên trong Lucene."
Nguyên tắc là chỉ chạm vào thứ có thể là đáp án. Term index dạng FST chia sẻ tiền tố và hậu tố, tra term với chi phí tỉ lệ độ dài term, không tỉ lệ số term; postings lưu id dạng delta, nén theo khối 128 bằng bit packing, nhỏ và vừa page cache; skip data cho phép `advance` nhảy khối nên giao danh sách tốn cỡ danh sách ngắn nhất; block-max WAND dùng điểm tối đa mỗi khối để bỏ qua khối không thể vào top-k (cần không đếm tổng chính xác); BKD tree cho số, ngày, địa lý bỏ cả cây con ngoài khoảng; doc values dạng cột cho sort và aggregation; filter được cache thành bitset theo segment. Segment bất biến nên đọc không khoá và cache an toàn; dữ liệu đọc qua mmap từ page cache, ngoài heap. Cộng thêm song song theo shard trên nhiều node.
:::

:::interview "Doc values và inverted index khác nhau thế nào? Vì sao không sort hay aggregate trên trường text?"
Inverted index ánh xạ term → document, trả lời "document nào có giá trị này", dùng cho tìm và lọc. Doc values ánh xạ document → giá trị, lưu theo cột trên đĩa (số nén, `keyword` lưu ordinal), dùng cho sort, aggregation, script, đọc qua mmap không chiếm heap. Trường `text` được phân tích thành nhiều term và không có doc values; muốn sort/aggregate phải bật `fielddata`, dựng cấu trúc tương tự trong heap từ inverted index, rất tốn và kết quả theo term rời rạc chứ không theo giá trị gốc. Cách đúng là multi-field `keyword` cho trường cần sort hay facet.
:::

## Key takeaways

- Elasticsearch nhanh vì loại bỏ sớm: FST cho term, skip list cho giao danh sách, WAND cho top-k, BKD cho khoảng.
- Dữ liệu được nén mạnh (postings theo khối, doc values theo cột) nên đọc ít byte và vừa page cache.
- Segment bất biến cho phép đọc không khoá, cache bitset an toàn, nén mạnh; cái giá là update đắt và merge.
- Heap nhỏ vừa đủ, phần lớn RAM cho page cache; tăng heap không làm nhanh hơn.
- Truy vấn chậm là truy vấn mất đường tắt (đếm tổng chính xác, script, wildcard đầu chuỗi, phân trang sâu); profile API cho biết đường tắt nào đã mất.
