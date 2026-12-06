---
id: art-system-design-bloom-filter
slug: system-design-bloom-filter
title: "Bloom filter chuyên sâu: công thức kích thước, hàm băm, biến thể và dùng trong hệ thống thật"
summary: "Bloom filter trả lời 'chắc chắn không có' hoặc 'có thể có' với rất ít bộ nhớ: tính số bit và hàm băm, băm kép, vì sao không xoá được, cuckoo filter, Redis bitmap, bẫy khi đầy hoặc dựng lại."
topic: system-design
subtopic: "Core"
level: intermediate
readTimeMin: 37
tags: [bloom-filter, probabilistic, false-positive, cuckoo-filter, redis-bitmap, guava]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-65, q-system-design-66]
relatedArticles: [system-design-probabilistic-structures, system-design-caching-strategies, redis-bitmaps-hyperloglog]
---

Kiểm tra "tên đăng nhập này đã có ai dùng chưa" trên 50 triệu tài khoản, "người dùng đã xem bài này chưa" cho từng lượt cuộn, "khoá này có trong file dữ liệu trên đĩa không" trước khi đọc đĩa: những câu hỏi này cần trả lời rất nhanh, rất nhiều lần, và thường câu trả lời là "không". Bloom filter trả lời được câu "chắc chắn không" với vài bit cho mỗi phần tử, đổi lại thỉnh thoảng nói "có thể có" khi thực ra không. Bài [Cấu trúc dữ liệu xác suất](system-design-probabilistic-structures) đã giới thiệu Bloom filter cùng HyperLogLog và Count-Min Sketch; bài này đi sâu riêng vào Bloom filter: công thức, cài đặt, các biến thể, và những sai lầm khi đưa nó vào hệ thống thật.

## 1. Tổng quan: Bloom filter là gì và tại sao cần

Mục này trả lời: bài toán "có trong tập không" tốn kém ở đâu, Bloom filter đánh đổi gì để rẻ, và khi nào đánh đổi đó không chấp nhận được.

### 1.1 Vấn đề cần giải quyết

Ba bài toán ở **ShopNow** có cùng hình dạng:

- **Chặn tra cứu sản phẩm không tồn tại.** Một bot gọi `GET /products/{id}` với id ngẫu nhiên trong khoảng hợp lệ (bài [Chiến lược cache](system-design-caching-strategies)). Cache âm không giúp vì mỗi id chỉ được hỏi một lần; mọi request xuống database. Cần biết "id này có tồn tại không" **trước** khi đụng tới cache và database.
- **Kiểm tra mã giảm giá đã phát hành.** ShopNow phát hành 30 triệu mã giảm giá ngẫu nhiên dạng `SN-XXXXXXXX`. Mỗi lần khách gõ mã ở trang thanh toán, API kiểm tra trong database. Phần lớn mã khách gõ sai chính tả hoặc bịa; tra database cho những mã đó là lãng phí, và kẻ gian dùng chính API này để dò mã.
- **Không gợi ý lại sản phẩm khách đã mua.** Dịch vụ gợi ý cần loại các sản phẩm mỗi khách đã mua. Lưu một `Set<Long>` đầy đủ cho 20 triệu khách, trung bình 40 sản phẩm mỗi khách, trong bộ nhớ của dịch vụ gợi ý là 800 triệu phần tử: hàng chục GB.

Ba bài toán đều hỏi "phần tử này có thuộc tập không", với tập rất lớn, câu trả lời thường là "không", và chấp nhận được một tỉ lệ nhỏ trả lời sai theo **một chiều**.

### 1.2 Bloom filter là gì

**Bloom filter** (Burton Bloom, 1970) là một cấu trúc dữ liệu xác suất biểu diễn một tập hợp bằng **một mảng m bit** và **k hàm băm**:

- **Thêm** phần tử: tính k vị trí bằng k hàm băm, bật các bit đó lên 1.
- **Kiểm tra** phần tử: tính k vị trí; nếu **có bất kỳ** bit nào bằng 0 thì phần tử **chắc chắn không** có trong tập; nếu **tất cả** bằng 1 thì phần tử **có thể** có.

Hai tính chất quyết định cách dùng:

1. **Không có âm tính giả** (false negative): phần tử đã thêm thì luôn được trả lời "có thể có".
2. **Có dương tính giả** (false positive) với tỉ lệ tính trước được: phần tử chưa từng thêm đôi khi được trả lời "có thể có" vì k bit của nó tình cờ đã bị các phần tử khác bật.

Bloom filter **không lưu phần tử**, chỉ lưu bit. 1 triệu phần tử với tỉ lệ dương tính giả 1% cần khoảng 9,6 triệu bit, tức 1,14 MB, bất kể mỗi phần tử là một id 8 byte hay một chuỗi 200 ký tự (đã chạy thử, mục 3.2).

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một tấm bảng có 1.000 bóng đèn ở cửa câu lạc bộ. Mỗi thành viên khi đăng ký được gán 7 bóng đèn theo tên (bằng một công thức cố định) và các bóng đó được bật sáng. Khi có người đến, bảo vệ tính 7 bóng của tên người đó: nếu có bóng nào tắt, chắc chắn người này chưa đăng ký. Nếu cả 7 bóng đều sáng, có thể là thành viên, hoặc có thể 7 bóng đó tình cờ đều do các thành viên khác bật. Lúc đó bảo vệ mới mở sổ đăng ký để kiểm tra.

Phép so sánh đúng ở cả hai chiều: "có bóng tắt" là chắc chắn, "tất cả sáng" chỉ là có thể. Nó cũng cho thấy giới hạn: khi quá nhiều thành viên đăng ký, gần như mọi bóng đều sáng, và bảng mất tác dụng. Và không thể "huỷ đăng ký" một người bằng cách tắt bóng của họ, vì bóng đó có thể đang được người khác dùng chung.

**Vị trí trong hệ thống.**

```text
 Request "id 9.817.334 có không?"
     │
     ▼
 [Bloom filter, trong bộ nhớ hoặc Redis]
     ├── "chắc chắn không" (~99% với id bịa) ──▶ trả 404 ngay, không đụng cache/DB
     └── "có thể có" ───────────────────────────▶ cache ──miss──▶ database (nguồn sự thật)
                                                   (1% là dương tính giả: DB trả "không có")
```

Bloom filter luôn đứng **trước** nguồn sự thật như một bộ lọc rẻ; nó không bao giờ là câu trả lời cuối cùng cho "có".

### 1.3 Dùng để làm gì

- **Chặn tra cứu khoá không tồn tại** (cache penetration): id sản phẩm, mã giảm giá, tên miền.
- **Bỏ qua đọc đĩa vô ích:** các database dựa trên LSM-tree như Cassandra, RocksDB, HBase giữ một Bloom filter cho mỗi file dữ liệu (SSTable) để biết khoá **chắc chắn không** nằm trong file đó mà không phải đọc đĩa.
- **Loại trừ đã xem / đã gửi:** không gợi ý sản phẩm đã mua, không gửi lại thông báo đã gửi (chấp nhận thỉnh thoảng bỏ sót một gợi ý hợp lệ).
- **Kiểm tra nhanh ở client:** trình duyệt Chrome từng dùng Bloom filter cho danh sách URL nguy hiểm của Safe Browsing để chỉ hỏi server khi filter nói "có thể có".
- **Chỉ cache vật thể được yêu cầu từ lần thứ hai:** CDN (Akamai đã mô tả cách này) dùng Bloom filter để bỏ qua các vật thể chỉ được yêu cầu đúng một lần ("one-hit wonder"), tránh làm đầy cache.

### 1.4 Vì sao chọn Bloom filter (và khi nào không)

| Cách | Bộ nhớ (1 triệu id) | Đúng tuyệt đối | Xoá được | Hợp khi |
|---|---|---|---|---|
| `HashSet<Long>` trong bộ nhớ | Vài chục MB (object, con trỏ) | Có | Có | Tập vừa phải |
| Bitmap theo id (id là số nhỏ, dày) | Bằng giá trị id lớn nhất / 8 | Có | Có | Id liên tục, không quá thưa |
| Truy vấn database / cache | Không ở client | Có | Có | Lưu lượng thấp |
| **Bloom filter** (1% dương tính giả) | ~1,14 MB | Không: có dương tính giả | **Không** | Tập lớn, câu trả lời thường là "không" |
| Cuckoo filter | Tương đương | Không | Có | Cần xoá |

**Khi nào không nên dùng Bloom filter:**

- **Không chấp nhận được dương tính giả** và cũng không có nguồn sự thật để kiểm tra lại: ví dụ quyết định "mã này đã dùng chưa" chỉ bằng filter sẽ từ chối nhầm một mã hợp lệ (nếu "có" nghĩa là "đã dùng") hoặc cho qua nhầm (nếu ngược lại).
- **Tập nhỏ hoặc thay đổi nhiều với nhiều lần xoá:** `HashSet`, bitmap, hoặc database đơn giản hơn và chính xác; Bloom filter chuẩn không xoá được.
- **Cần biết phần tử là gì hoặc đếm**: Bloom filter chỉ trả lời có/không, không liệt kê được phần tử.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Cấu trúc dữ liệu xác suất](system-design-probabilistic-structures) (giới thiệu Bloom filter), [Chiến lược cache](system-design-caching-strategies) (cache penetration).

- **Mục 2**: thuật ngữ và mô hình tư duy "đáp án một chiều".
- **Mục 3**: thêm và kiểm tra từng bước, công thức số bit và số hàm băm, kỹ thuật băm kép, điều gì xảy ra khi filter đầy, vì sao không xoá được và các biến thể (counting, scalable, cuckoo), Bloom filter phân tán.
- **Mục 4**: Bloom filter chặn id sản phẩm không tồn tại, kiểm tra mã giảm giá, Bloom filter trên Redis bitmap dùng chung, dựng lại filter không gián đoạn, theo dõi độ đầy.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn tính được kích thước filter từ số phần tử và tỉ lệ sai chấp nhận được, chọn đúng biến thể, và đặt filter vào hệ thống mà không biến dương tính giả thành lỗi nghiệp vụ.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy về câu trả lời một chiều.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **m** | Số bit của filter | 9.585.059 bit |
| **n** | Số phần tử dự kiến sẽ thêm | 1.000.000 |
| **k** | Số hàm băm (số bit bật cho mỗi phần tử) | 7 |
| **p** (FPP) | Xác suất dương tính giả mong muốn | 0,01 (1%) |
| **False positive** | Filter nói "có thể có" cho phần tử chưa từng thêm | Mã bịa bị nói là "có thể có" |
| **False negative** | Filter nói "không" cho phần tử đã thêm (Bloom filter chuẩn không bao giờ) | — |
| **Fill ratio** | Tỉ lệ bit đã bật | 50% là điểm tối ưu khi k tối ưu |
| **Double hashing** | Sinh k vị trí từ hai giá trị băm: `h1 + i·h2` | Kirsch–Mitzenmacher |
| **Counting Bloom filter** | Mỗi vị trí là bộ đếm thay vì bit, cho phép xoá | Bộ đếm 4 bit |
| **Cuckoo filter** | Cấu trúc lưu "dấu vân tay" ngắn, hỗ trợ xoá | Thay thế Bloom khi cần xoá |

**Mô hình tư duy: câu trả lời một chiều.**

```text
 Filter nói          Sự thật           Ý nghĩa                          Hành động
 ──────────────────────────────────────────────────────────────────────────────────
 "chắc chắn không"   không có          luôn đúng                        bỏ qua, trả lời ngay
 "có thể có"         có                đúng                             đi tiếp tới nguồn sự thật
 "có thể có"         không có          dương tính giả (tỉ lệ ≈ p)       đi tiếp, nguồn sự thật trả "không"
 "chắc chắn không"   có                KHÔNG BAO GIỜ XẢY RA (nếu dùng đúng)

 → Thiết kế sao cho nhánh "có thể có" luôn đi tới nguồn sự thật.
   Khi đó dương tính giả chỉ tốn thêm một lần tra cứu, không bao giờ gây sai nghiệp vụ.
```

Điều kiện "nếu dùng đúng" ở dòng cuối rất quan trọng: filter bị dựng thiếu phần tử, hoặc phần tử mới được thêm vào nguồn sự thật nhưng chưa vào filter, sẽ sinh âm tính giả. Mục 3.4 và 4.4 nói kỹ.

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: thêm và kiểm tra từng bước, công thức kích thước, cách sinh k hàm băm, điều gì xảy ra khi filter đầy, vì sao không xoá được và các biến thể, và Bloom filter khi hệ thống có nhiều instance.

### 3.1 Thêm và kiểm tra từng bước

Sơ đồ dưới đây theo hai mã giảm giá ShopNow: một mã đã phát hành và một mã bịa, qua một filter có m = 20 bit, k = 3 (rất nhỏ để dễ theo dõi).

```flow
title: Thêm và kiểm tra mã giảm giá trong Bloom filter (m = 20, k = 3)
actors: VoucherService, Bloom filter (20 bit), Database
VoucherService -> Bloom filter (20 bit): add("SN-7Q2K9WXA") | h1, h2, h3 cho ra vị trí 3, 11, 17.
Bloom filter (20 bit) -> Bloom filter (20 bit): bật bit 3, 11, 17
VoucherService -> Bloom filter (20 bit): add("SN-M4T8P1ZD") -> bật bit 5, 11, 14 | Bit 11 dùng chung với mã trước.
note: Khách gõ mã bịa "SN-AAAAAAAA"
VoucherService -> Bloom filter (20 bit): mightContain("SN-AAAAAAAA") -> vị trí 3, 8, 14
Bloom filter (20 bit) --> VoucherService: bit 8 = 0: CHẮC CHẮN KHÔNG | Trả "mã không hợp lệ", không tra database.
note: Khách gõ mã bịa "SN-ZZZZZZZZ"
VoucherService -> Bloom filter (20 bit): mightContain("SN-ZZZZZZZZ") -> vị trí 5, 11, 17
Bloom filter (20 bit) --> VoucherService: cả 3 bit = 1: CÓ THỂ CÓ | Dương tính giả: bit do hai mã khác bật.
VoucherService -> Database: SELECT ... WHERE code = 'SN-ZZZZZZZZ'
Database --> VoucherService: không có | Kết quả đúng; chỉ tốn thêm một lần tra cứu.
```

Các bước của `add(x)`:

1. Tính các giá trị băm của `x` (thường là hai giá trị 64 bit, mục 3.3).
2. Từ đó sinh k chỉ số trong khoảng `[0, m)`.
3. Bật k bit đó. Bit đã bật thì vẫn là 1; thao tác này **idempotent**: thêm một phần tử hai lần không thay đổi gì.

Các bước của `mightContain(x)`:

1. Tính đúng k chỉ số như khi thêm.
2. Đọc lần lượt; gặp bit 0 đầu tiên thì dừng và trả "chắc chắn không".
3. Đọc hết k bit đều là 1 thì trả "có thể có".

Cả hai thao tác là O(k), không phụ thuộc số phần tử đã thêm. Với k = 7 và filter nằm trong bộ nhớ, mỗi lần kiểm tra chỉ là vài lần băm và 7 lần đọc bit, cỡ dưới một micro giây.

**Hệ quả thực tế:** Bloom filter cho phép đặt một lớp kiểm tra gần như miễn phí trước mọi lần tra cứu đắt; kết quả "chắc chắn không" là thứ duy nhất được phép dùng để **bỏ qua** nguồn sự thật.

### 3.2 Công thức kích thước

Với n phần tử, m bit, k hàm băm (giả sử băm phân bố đều), xác suất dương tính giả xấp xỉ:

```text
 p ≈ (1 − e^(−k·n/m))^k
```

Từ n và p mong muốn, chọn m và k tối ưu:

```text
 m = −n · ln(p) / (ln 2)²        số bit
 k = (m / n) · ln 2               số hàm băm (làm tròn)
 bit cho mỗi phần tử: m/n ≈ −1,44 · log₂(p)
```

Bảng tra nhanh (bit cho mỗi phần tử không phụ thuộc kích thước phần tử):

| p | Bit mỗi phần tử | k | 10 triệu phần tử |
|---|---|---|---|
| 10% | 4,8 | 3 | 6,0 MB |
| 1% | 9,6 | 7 | 12,0 MB |
| 0,1% | 14,4 | 10 | 18,0 MB |
| 0,01% | 19,2 | 13 | 24,0 MB |

Mỗi lần giảm p đi 10 lần chỉ tốn thêm khoảng 4,8 bit mỗi phần tử: tỉ lệ sai giảm theo cấp số nhân, bộ nhớ chỉ tăng tuyến tính.

Đã chạy thử với một cài đặt Bloom filter bằng Java (băm kép trên `BitSet`): n = 1.000.000, p = 1% cho ra m = 9.585.059 bit (1,14 MB) và k = 7; thêm 1 triệu phần tử rồi kiểm tra lại cả 1 triệu: **0** âm tính giả; kiểm tra 1 triệu phần tử chưa từng thêm: tỉ lệ dương tính giả đo được **1,005%**, khớp với thiết kế. Bloom filter của Guava 33.4 với cùng tham số đo được 1,000%. Cũng tính được 10 triệu phần tử ở 1% cần 12,0 MB và k ≈ 6,64, ở 0,1% cần 18,0 MB, như bảng trên.

Với k tối ưu, khi filter chứa đúng n phần tử, khoảng **một nửa số bit** được bật. Đây là trạng thái "cân bằng" giữa ít bit bật (dễ nói "không") và nhiều hàm băm (khó trùng toàn bộ).

**Hệ quả thực tế:** chọn n theo số phần tử **tối đa** dự kiến trong suốt vòng đời filter (cộng dự phòng tăng trưởng), không theo số hiện tại; chọn p theo chi phí của một lần tra cứu thừa.

### 3.3 Sinh k hàm băm bằng băm kép

Tính k hàm băm độc lập cho mỗi phần tử là tốn kém. Kirsch và Mitzenmacher (2006) chỉ ra rằng chỉ cần **hai** giá trị băm `h1`, `h2` và sinh vị trí thứ i bằng:

```text
 g_i(x) = (h1(x) + i · h2(x)) mod m,    i = 0, 1, ..., k−1
```

mà tỉ lệ dương tính giả gần như không đổi so với k hàm độc lập. Guava và hầu hết thư viện dùng cách này: băm phần tử một lần bằng một hàm 128 bit (Guava dùng Murmur3 128-bit), chia thành hai nửa 64 bit làm `h1`, `h2`.

Ba yêu cầu với hàm băm:

1. **Phân bố đều** trên khoảng `[0, m)`: hàm băm kém (ví dụ `String.hashCode()` của Java, chỉ 32 bit, có nhiều va chạm có cấu trúc) làm dương tính giả cao hơn công thức.
2. **Ổn định**: cùng phần tử luôn ra cùng vị trí, ở mọi tiến trình, mọi phiên bản code. Filter được dựng ở một service và kiểm tra ở service khác phải dùng **đúng** cùng hàm băm, cùng cách mã hoá phần tử thành byte (UTF-8 hay UTF-16, có tiền tố hay không), cùng m và k.
3. **Không cần bảo mật** trong hầu hết trường hợp, nhưng nếu kẻ tấn công biết hàm băm và có thể chọn phần tử để chèn vào filter, họ có thể cố tình làm đầy filter (mục 5.4).

`h2` phải khác 0 (và nên lẻ khi m là luỹ thừa của 2) để các vị trí không trùng nhau; cài đặt thường ép `h2 | 1` hoặc thay 0 bằng một hằng số.

**Hệ quả thực tế:** dùng thư viện có sẵn (Guava `BloomFilter`, RedisBloom) thay vì tự viết hàm băm; nếu phải tự cài (ví dụ để dùng chung giữa Java và một ngôn ngữ khác), ghi rõ hàm băm, cách mã hoá byte và công thức sinh vị trí trong một tài liệu hợp đồng.

### 3.4 Khi filter đầy, và âm tính giả từ đâu ra

Công thức ở mục 3.2 chỉ đúng khi số phần tử **không vượt** n đã thiết kế. Thêm nhiều hơn, tỉ lệ bit bật tăng, và dương tính giả tăng rất nhanh. Đã chạy thử: filter thiết kế cho 1 triệu phần tử ở 1%, sau khi thêm 3 triệu phần tử, tỉ lệ dương tính giả đo được là **43,6%**. Filter gần như mất tác dụng: gần một nửa id bịa vẫn đi xuống database.

Filter không tự báo "tôi đầy rồi". Cần theo dõi:

- **Số phần tử đã thêm** (đếm ở phía thêm), so với n.
- **Tỉ lệ bit bật** (fill ratio): vượt xa 50% là dấu hiệu đã quá tải.
- **Tỉ lệ dương tính giả thực tế**: số lần filter nói "có thể có" mà nguồn sự thật trả "không", chia cho số lần kiểm tra phần tử không có.

Bloom filter chuẩn không bao giờ có âm tính giả **về mặt thuật toán**, nhưng hệ thống dùng nó có thể có, vì các lý do vận hành:

1. **Phần tử mới chưa được thêm vào filter**: sản phẩm vừa tạo ở database, filter ở service khác chưa nhận sự kiện. Request hợp lệ bị trả 404.
2. **Filter được dựng lại thiếu**: job dựng lại đọc database bằng truy vấn có điều kiện sai, hoặc chạy giữa chừng thì lỗi.
3. **Hàm băm hoặc tham số khác nhau** giữa nơi dựng và nơi kiểm tra (mục 3.3).
4. **Filter bị mất** (khởi động lại, Redis mất khoá) và được thay bằng filter rỗng.

**Hệ quả thực tế:** đặt n có dự phòng và theo dõi độ đầy; thêm phần tử vào filter **trước hoặc cùng lúc** với khi nó trở nên hợp lệ; nếu không chắc filter đầy đủ (vừa khởi động, đang dựng lại), cho mọi request đi qua tới nguồn sự thật thay vì tin filter.

### 3.5 Vì sao không xoá được, và các biến thể

Muốn xoá phần tử x, không thể tắt k bit của x: bit đó có thể đang được phần tử y dùng chung (như bit 11 trong sơ đồ ở mục 3.1). Tắt nó làm y bị trả "chắc chắn không": âm tính giả. Các biến thể giải quyết những giới hạn của Bloom filter chuẩn:

**Counting Bloom filter.** Mỗi vị trí là một **bộ đếm** (thường 4 bit) thay vì 1 bit. Thêm thì tăng k bộ đếm, xoá thì giảm. Phần tử "có thể có" khi cả k bộ đếm lớn hơn 0. Tốn bộ nhớ gấp khoảng 4 lần; bộ đếm có thể tràn nếu quá nhiều phần tử trùng một vị trí; và xoá một phần tử **chưa từng được thêm** (do dương tính giả) làm hỏng filter.

**Scalable Bloom filter.** Khi filter hiện tại gần đầy, tạo thêm một filter mới (lớn hơn, với p chặt hơn) và thêm phần tử mới vào đó; kiểm tra là hỏi lần lượt mọi filter. Giải quyết việc không biết trước n, đổi lại kiểm tra chậm dần theo số filter. RedisBloom dùng cách này khi bật mở rộng (`EXPANSION`).

**Cuckoo filter** (Fan và cộng sự, 2014). Thay vì bit, mỗi ô lưu một **dấu vân tay** ngắn (vài bit) của phần tử; mỗi phần tử có hai ô ứng viên, và khi cả hai đầy, nó "đá" một dấu vân tay cũ sang ô ứng viên khác (giống chim cu gáy đẻ nhờ tổ). Hỗ trợ **xoá** (xoá dấu vân tay), và với tỉ lệ dương tính giả thấp (dưới khoảng 3%) thường tiết kiệm bộ nhớ hơn Bloom filter. Đổi lại, thêm có thể thất bại khi filter quá đầy, và xoá phần tử chưa từng thêm cũng làm hỏng dữ liệu.

**Hệ quả thực tế:** cần xoá thì dùng cuckoo filter (hoặc dựng lại Bloom filter định kỳ từ nguồn sự thật); không biết trước số phần tử thì dùng scalable Bloom filter hoặc đặt n rất dư.

### 3.6 Bloom filter khi có nhiều instance

ShopNow chạy 20 instance product service. Có ba cách đặt filter:

| Cách | Ưu | Nhược |
|---|---|---|
| **Mỗi instance một bản trong bộ nhớ** (Guava), dựng lúc khởi động | Kiểm tra nhanh nhất (dưới micro giây), không phụ thuộc mạng | Mỗi instance tốn bộ nhớ riêng; phần tử mới phải được phát tới mọi instance; khởi động chậm vì dựng filter |
| **Một filter dùng chung trên Redis** (bitmap tự cài hoặc RedisBloom) | Một bản, cập nhật một lần, các instance thấy ngay | Mỗi lần kiểm tra là một lần đi về Redis; Redis thành phụ thuộc |
| **Dựng ở job, phát dạng file** (serialize, lưu object storage), instance tải về | Dựng một lần, instance khởi động nhanh | Có độ trễ giữa lúc dữ liệu đổi và lúc filter mới tới instance |

Bloom filter có một tính chất thuận tiện cho phân tán: **hợp** (union) của hai filter cùng m, k, hàm băm là phép OR từng bit. Nhiều instance có thể dựng filter cho phần dữ liệu của mình rồi gộp bằng OR.

**Hệ quả thực tế:** filter tập lớn, ít thay đổi, cần kiểm tra cực nhanh: bản trong bộ nhớ dựng từ file; filter cần cập nhật ngay khi có phần tử mới và dùng chung: Redis.

## 4. Sử dụng trong thực tế

Mục này giải ba bài toán của ShopNow ở mục 1.1. Code dùng Java 21, Guava 33.x (`com.google.common.hash.BloomFilter`), Spring Data Redis; tỉ lệ dương tính giả và script Redis đã chạy thử (Redis 7.4).

### 4.1 Chặn id sản phẩm không tồn tại

Bối cảnh: bài toán thứ nhất. Mỗi instance product service giữ một Bloom filter của mọi id sản phẩm đang bán (khoảng 2 triệu, dự kiến tăng lên 5 triệu trong hai năm).

```java
import com.google.common.hash.BloomFilter;
import com.google.common.hash.Funnels;
import java.util.concurrent.atomic.AtomicReference;

@Component
class ProductIdFilter {
    private static final long EXPECTED = 8_000_000;          // dư so với 5 triệu dự kiến
    private static final double FPP = 0.001;                 // 0,1%: ~ 14,4 MB
    private final AtomicReference<BloomFilter<Long>> current = new AtomicReference<>();
    private volatile boolean ready = false;

    @EventListener(ApplicationReadyEvent.class)
    void buildOnStartup() { rebuild(); }

    void rebuild() {
        BloomFilter<Long> fresh = BloomFilter.create(Funnels.longFunnel(), EXPECTED, FPP);
        repository.streamAllIds(id -> fresh.put(id));         // đọc theo luồng, không nạp hết vào list
        current.set(fresh);                                   // thay nguyên filter, nguyên tử
        ready = true;
    }

    void onProductCreated(long id) { current.get().put(id); }  // thêm ngay khi có sản phẩm mới

    /** true = chắc chắn không tồn tại, có thể trả 404 ngay. */
    boolean definitelyAbsent(long id) {
        if (!ready) return false;                             // chưa dựng xong: không được kết luận gì
        return !current.get().mightContain(id);
    }
}
```

```java
ProductView get(long id) {
    if (idFilter.definitelyAbsent(id)) throw new ProductNotFoundException(id);   // 404, không đụng cache/DB
    return twoTierCache.get(id);                                                  // "có thể có": đi tiếp
}
```

Các quyết định:

- **n = 8 triệu** cho tập hiện 2 triệu: filter không bao giờ quá tải trong vòng đời dự kiến; p = 0,1% vì mỗi dương tính giả là một lần tra cache/database (rẻ), còn bộ nhớ 14,4 MB mỗi instance chấp nhận được.
- **`ready`**: trong lúc dựng (vài giây lúc khởi động), filter không được dùng để trả 404, vì nó chưa có đủ phần tử (âm tính giả, mục 3.4).
- **Thêm trước khi sản phẩm được hiển thị**: `onProductCreated` được gọi khi nhận sự kiện "sản phẩm mới" (qua Kafka hoặc pub/sub cho mọi instance). Có độ trễ nhỏ giữa lúc sản phẩm được tạo và lúc mọi instance biết; trong khoảng đó, nếu ai đó mở đúng sản phẩm đó ở một instance chưa nhận sự kiện, họ nhận 404. Giảm rủi ro bằng cách chỉ hiển thị link sản phẩm mới sau vài giây, hoặc khi filter nói "không", kiểm tra thêm cache "sản phẩm tạo gần đây" (vài nghìn id trong 5 phút gần nhất) trước khi trả 404.
- **Dựng lại định kỳ** (ví dụ mỗi đêm) bằng `rebuild()`: sản phẩm đã xoá không xoá được khỏi Bloom filter; dựng lại từ database loại chúng ra. Sản phẩm đã xoá còn trong filter chỉ sinh thêm dương tính giả, không gây sai.

Bloom filter của Guava an toàn đa luồng cho `put` và `mightContain` đồng thời (từ Guava 23 dùng mảng long nguyên tử).

**Cách kiểm chứng:** load test gửi 10.000 id ngẫu nhiên không tồn tại mỗi giây; khẳng định số truy vấn tới database xấp xỉ 0,1% số request đó, và metric "404 trả từ filter" xấp xỉ 99,9%.

### 4.2 Kiểm tra mã giảm giá và chống dò mã

Bối cảnh: bài toán thứ hai. 30 triệu mã đã phát hành; mã bịa phải bị từ chối mà không chạm database.

Ở đây chỉ dùng filter cho câu hỏi **"mã này có được phát hành không"**. Câu hỏi "mã còn dùng được không" (chưa dùng, chưa hết hạn) luôn hỏi database, vì cần chính xác và thay đổi liên tục.

```java
VoucherCheckResult check(String rawCode, long customerId) {
    String code = rawCode.trim().toUpperCase(Locale.ROOT);
    if (!code.matches("SN-[A-Z0-9]{8}")) return VoucherCheckResult.invalid();        // định dạng sai: dừng
    if (!issuedFilter.mightContain(code)) {
        failedAttempts.record(customerId);                                          // đếm lần thử mã bịa
        return VoucherCheckResult.invalid();                                        // chắc chắn chưa phát hành
    }
    return vouchers.checkUsable(code, customerId);                                  // có thể có: hỏi database
}
```

Với p = 0,1% và 30 triệu mã: khoảng 54 MB (30 triệu × 14,4 bit). 99,9% mã bịa bị chặn ở bộ nhớ; 0,1% còn lại tới database và nhận "không tồn tại". Bộ đếm lần thử thất bại cho phép khoá tạm khách đang dò mã.

Một lưu ý bảo mật: filter **không** làm việc dò mã khó hơn về mặt xác suất (mã vẫn là 36⁸ khả năng), nó chỉ làm việc dò **rẻ hơn cho server**. Chống dò mã vẫn cần rate limit theo người dùng và IP, và độ dài mã đủ lớn.

### 4.3 Bloom filter dùng chung trên Redis bitmap

Bối cảnh: bài toán thứ ba. Dịch vụ gợi ý chạy 30 instance; lưu "sản phẩm khách đã mua" cho 20 triệu khách bằng một filter cho mỗi khách sẽ cần 20 triệu filter nhỏ. Thay vào đó dùng **một** filter lớn chứa các cặp `khách:sản phẩm`, đặt trên Redis để mọi instance dùng chung và cập nhật ngay khi có đơn mới.

Với 800 triệu cặp ở p = 1%: khoảng 958 MB bit. Redis giới hạn một chuỗi (và bitmap) ở 512 MB (2³² bit), nên chia thành nhiều bitmap theo hash của khách, mỗi bitmap vài chục MB.

Script Lua thêm/kiểm tra k bit trong một lần đi về, nguyên tử:

```text
-- bf.lua: KEYS[1] = bitmap; ARGV[1] = 'add' | 'check'; ARGV[2..] = vị trí bit
local mode = ARGV[1]
for i = 2, #ARGV do
  if mode == 'add' then
    redis.call('SETBIT', KEYS[1], ARGV[i], 1)
  elseif redis.call('GETBIT', KEYS[1], ARGV[i]) == 0 then
    return 0                                    -- một bit 0: chắc chắn không
  end
end
return 1
```

Phía Java tính vị trí bằng băm kép (cùng hàm băm ở mọi instance), chọn shard theo khách:

```java
import com.google.common.hash.Hashing;
import java.nio.charset.StandardCharsets;

final class RedisBloom {
    private static final int SHARDS = 64;
    private static final long M_PER_SHARD = 125_000_000L;        // ~ 15 MB mỗi bitmap
    private static final int K = 7;                               // p ≈ 1%

    String shardKey(long customerId) { return "bf:bought:" + Math.floorMod(Long.hashCode(customerId), SHARDS); }

    String[] positions(long customerId, long productId) {
        byte[] h = Hashing.murmur3_128().hashString(customerId + ":" + productId, StandardCharsets.UTF_8).asBytes();
        long h1 = java.nio.ByteBuffer.wrap(h, 0, 8).getLong();
        long h2 = java.nio.ByteBuffer.wrap(h, 8, 8).getLong() | 1;   // khác 0
        String[] out = new String[K];
        for (int i = 0; i < K; i++) out[i] = String.valueOf(Math.floorMod(h1 + i * h2, M_PER_SHARD));
        return out;
    }
}
```

Đã chạy thử script trên Redis 7.4: thêm 4 vị trí rồi kiểm tra cùng 4 vị trí trả 1; kiểm tra với một vị trí khác (bit 0) trả 0. Một bitmap có bit cao nhất ở vị trí khoảng 9,58 triệu chiếm 1,2 MB chuỗi, nhưng `MEMORY USAGE` báo khoảng 2,6 MB do Redis cấp phát dư khi chuỗi lớn dần; tạo trước bitmap với đúng kích thước (`SETBIT` bit cuối cùng một lần) để tránh cấp phát lại nhiều lần và biết trước bộ nhớ.

Lệnh `BF.ADD`, `BF.EXISTS`, `BF.RESERVE` có sẵn trong module RedisBloom (Redis Stack, và được tích hợp từ Redis 8); bản Redis 7.4 chuẩn dùng trong thử nghiệm không có các lệnh này. Nếu môi trường có RedisBloom, dùng nó thay cho script tự viết: nó lo băm, mở rộng, và có lệnh thêm/kiểm tra nhiều phần tử một lần.

### 4.4 Dựng lại filter không gián đoạn

Bối cảnh: filter cần dựng lại định kỳ để loại phần tử đã xoá và đổi kích thước khi tập lớn lên. Dựng lại không được tạo ra khoảng thời gian filter thiếu phần tử.

Các bước an toàn (với filter trong bộ nhớ, như mục 4.1):

1. Tạo filter **mới** bên cạnh filter đang dùng.
2. Ghi lại mốc thời gian T bắt đầu đọc dữ liệu nguồn.
3. Đọc toàn bộ phần tử từ nguồn sự thật vào filter mới.
4. Trong lúc đọc, phần tử mới (sự kiện "sản phẩm mới") được thêm vào **cả hai** filter.
5. Đọc xong: thêm lại mọi phần tử được tạo sau T (truy vấn `created_at >= T`), để không lọt phần tử tạo giữa chừng.
6. Thay filter đang dùng bằng filter mới trong một thao tác nguyên tử (`AtomicReference.set`).

Sơ đồ dưới đây theo một lần dựng lại, trong đó có một sản phẩm mới được tạo đúng lúc đang đọc dữ liệu nguồn.

```flow
title: Dựng lại Bloom filter khi vẫn có sản phẩm mới được tạo
actors: Job dựng lại, Database sản phẩm, Filter cũ, Filter mới
Job dựng lại -> Filter mới: tạo filter rỗng, kích thước theo n dự kiến | Filter cũ vẫn phục vụ mọi request.
Job dựng lại -> Database sản phẩm: ghi mốc T, đọc toàn bộ id theo lô
Database sản phẩm --> Job dựng lại: các lô id | Mỗi lô được put vào filter mới.
Database sản phẩm -> Filter cũ: sự kiện "sản phẩm 90001 mới" | Tạo giữa chừng, có thể không nằm trong lô đã đọc.
Database sản phẩm -> Filter mới: cùng sự kiện, ghi vào cả hai | Bước 4: ghi kép trong lúc dựng.
Job dựng lại -> Database sản phẩm: đọc lại id có created_at >= T | Bắt nốt phần tử tạo sau mốc T.
Job dựng lại -> Filter mới: put các id đó (trùng không sao) | Bloom filter chịu được put lặp.
Job dựng lại -> Filter cũ: AtomicReference.set(filter mới) | Từ đây mọi request đọc filter mới.
note: Không lúc nào có filter thiếu phần tử: điều kiện để giữ bảo đảm "không âm tính giả"
```

Thiếu bước ghi kép hoặc bước đọc lại sau mốc T, sản phẩm 90001 sẽ không có trong filter mới, và mọi request xem sản phẩm đó bị chặn như "không tồn tại" cho tới lần dựng lại sau: một âm tính giả do vận hành, không phải do thuật toán.

Với filter trên Redis: dựng vào khoá mới (`bf:bought:v2:*`), làm tương tự bước 4–5, rồi đổi "phiên bản hiện tại" (một khoá cấu hình mà mọi instance đọc), và xoá khoá cũ sau một thời gian. Không dùng `RENAME` giữa lúc các instance có thể đang ghi vào khoá cũ.

### 4.5 Theo dõi filter

Bối cảnh: filter quá tải hoặc lệch dữ liệu không báo lỗi; nó chỉ âm thầm kém đi (dương tính giả tăng) hoặc âm thầm sai (âm tính giả).

| Metric | Tính thế nào | Cảnh báo |
|---|---|---|
| Số phần tử / n thiết kế | Đếm khi thêm; Guava có `approximateElementCount()` | > 80%: lên kế hoạch dựng lại lớn hơn |
| Tỉ lệ dương tính giả thực tế | Số lần "có thể có" mà nguồn trả "không" / số lần kiểm tra phần tử không có | Vượt xa p thiết kế |
| `expectedFpp()` (Guava) | Ước tính từ số bit đã bật | Vượt xa p thiết kế |
| Báo cáo âm tính giả | Số lần filter nói "không" cho phần tử có thật (phát hiện bằng lấy mẫu: kiểm tra lại một phần nhỏ request bị chặn bằng database) | > 0 |
| Tuổi của filter | Thời điểm dựng gần nhất | Quá chu kỳ dựng lại |

Lấy mẫu kiểm tra âm tính giả rất quan trọng: chọn ngẫu nhiên 0,1% các request bị filter chặn, vẫn hỏi database trong nền; nếu database nói "có", filter đang thiếu phần tử, một lỗi nghiệp vụ thật (khách hợp lệ bị 404).

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây biến một cấu trúc "không bao giờ sai theo một chiều" thành nguồn lỗi nghiệp vụ.

### 5.1 Dùng "có thể có" như "có"

- **Triệu chứng:** một tỉ lệ nhỏ người dùng bị từ chối sai ("tên đăng nhập đã có người dùng" cho tên chưa ai dùng), hoặc thao tác bị bỏ qua sai.
- **Nguyên nhân:** quyết định nghiệp vụ dựa trên "có thể có" mà không kiểm tra lại với nguồn sự thật.
- **Cách phát hiện:** khiếu nại không tái hiện được; thử với tập phần tử chưa từng thêm và đếm số lần bị coi là "có".
- **Cách sửa:** chỉ "chắc chắn không" mới được dùng để bỏ qua nguồn sự thật; "có thể có" luôn đi tiếp. Nếu nghiệp vụ chấp nhận sai một chiều (bỏ sót một gợi ý), ghi rõ trong thiết kế.

### 5.2 Filter thiếu phần tử

- **Triệu chứng:** sản phẩm, mã, tài khoản hợp lệ bị báo "không tồn tại", thường ngay sau khi tạo hoặc ngay sau khi service khởi động.
- **Nguyên nhân:** phần tử mới chưa tới filter; filter đang dựng dở được dùng; job dựng lại bỏ sót; hàm băm khác nhau giữa nơi dựng và nơi kiểm tra (mục 3.4).
- **Cách phát hiện:** lấy mẫu kiểm tra lại các request bị chặn (mục 4.5); so số phần tử trong filter với số bản ghi nguồn.
- **Cách sửa:** cờ `ready`; thêm phần tử trước khi nó hợp lệ; dựng lại theo các bước ở mục 4.4; một hợp đồng chung về hàm băm và tham số.

### 5.3 Filter quá tải

- **Triệu chứng:** lượng truy vấn tới database tăng dần theo thời gian dù tỉ lệ request bịa không đổi; filter "không còn tác dụng".
- **Nguyên nhân:** số phần tử vượt n thiết kế; dương tính giả tăng rất nhanh (43,6% khi gấp 3 lần trong thử nghiệm ở mục 3.4).
- **Cách phát hiện:** `approximateElementCount()` so với n; `expectedFpp()`; tỉ lệ dương tính giả thực tế.
- **Cách sửa:** đặt n có dự phòng; dựng lại với n lớn hơn khi đạt 80%; hoặc dùng scalable Bloom filter.

### 5.4 Kẻ tấn công làm đầy filter

- **Triệu chứng:** sau một đợt đăng ký tài khoản hàng loạt hoặc tạo dữ liệu rác, filter mất tác dụng và database bị tấn công trở lại.
- **Nguyên nhân:** người dùng có thể đưa phần tử tuỳ ý vào filter (ví dụ filter "tên đã dùng" mà ai cũng đăng ký được), và có thể chọn phần tử để bật nhiều bit nhất nếu biết hàm băm.
- **Cách phát hiện:** số phần tử thêm vào tăng bất thường; fill ratio tăng nhanh.
- **Cách sửa:** rate limit đường thêm phần tử; không cho phần tử do người dùng tự do tạo đi thẳng vào filter quan trọng; dùng hàm băm có khoá bí mật (keyed hash như SipHash) khi kẻ tấn công có thể chọn phần tử.

:::pitfall Xoá phần tử bằng cách tắt bit
Tắt k bit của một phần tử đã xoá (sản phẩm ngừng bán) làm các phần tử khác dùng chung những bit đó bị báo "chắc chắn không": âm tính giả, tức khách hợp lệ bị 404. Bloom filter chuẩn chỉ thêm, không xoá; muốn loại phần tử thì dựng lại filter định kỳ, hoặc dùng counting Bloom filter hay cuckoo filter.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn cấu trúc và vị trí đặt filter.

**Chọn cấu trúc:**

| Cấu trúc | Xoá | Bộ nhớ (p = 1%) | Ghi chú |
|---|---|---|---|
| Bloom filter chuẩn | Không | ~9,6 bit/phần tử | Đơn giản, nhiều thư viện, hợp nhất bằng OR |
| Counting Bloom filter | Có | ~4 lần Bloom | Bộ đếm có thể tràn |
| Scalable Bloom filter | Không | Tăng dần | Không cần biết trước n; kiểm tra chậm dần |
| Cuckoo filter | Có | Thường ít hơn Bloom khi p thấp | Thêm có thể thất bại khi quá đầy |
| `HashSet` / bitmap theo id | Có | Lớn hơn nhiều (set) / theo id lớn nhất (bitmap) | Chính xác tuyệt đối |

**Đặt filter ở đâu:**

| Vị trí | Độ trễ kiểm tra | Cập nhật | Hợp khi |
|---|---|---|---|
| Trong bộ nhớ mỗi instance | Dưới micro giây | Phát sự kiện tới mọi instance, dựng lại định kỳ | Tập lớn, ít thay đổi, lưu lượng cực cao |
| Redis (bitmap hoặc RedisBloom) | Một lần đi về mạng | Một chỗ, thấy ngay | Cần cập nhật tức thì, nhiều service dùng chung |
| File dựng sẵn tải về | Dưới micro giây | Theo chu kỳ phát file | Tập gần như tĩnh, khởi động nhanh |

**Cây quyết định nhanh:**

```text
Câu hỏi "x có thuộc tập S không"?
├─ S nhỏ, hoặc cần chính xác tuyệt đối, hoặc xoá nhiều → HashSet / bitmap / database
└─ S lớn, đa số câu trả lời là "không", chấp nhận dương tính giả
    ├─ "có thể có" luôn kiểm tra lại được với nguồn sự thật? → Bloom filter
    │     ├─ Cần xoá                       → cuckoo filter (hoặc dựng lại định kỳ)
    │     ├─ Không biết trước kích thước  → scalable, hoặc n rất dư
    │     └─ n = tối đa dự kiến × dự phòng; p theo chi phí một lần tra thừa
    └─ Không kiểm tra lại được → chỉ dùng nếu sai một chiều được nghiệp vụ chấp nhận
Luôn: cờ "đã dựng xong"; thêm trước khi hợp lệ; theo dõi độ đầy và lấy mẫu kiểm tra âm tính giả
```

## 7. Góc phỏng vấn

Bloom filter thường xuất hiện khi bài system design có câu "kiểm tra nhanh trên tập rất lớn". Người phỏng vấn muốn thấy bạn tính được kích thước và dùng đúng chiều của câu trả lời.

:::interview "Bloom filter hoạt động thế nào? Với 100 triệu phần tử, tỉ lệ sai 1%, cần bao nhiêu bộ nhớ?"
**Ý chính:**

1. Mảng m bit và k hàm băm; thêm thì bật k bit; kiểm tra thì nếu có bit 0 là chắc chắn không, tất cả là 1 thì có thể có.
2. Không có âm tính giả; dương tính giả theo công thức `p ≈ (1 − e^(−kn/m))^k`.
3. Kích thước: `m = −n ln p / (ln 2)²` ≈ 9,6 bit mỗi phần tử ở 1%, nên 100 triệu phần tử cần khoảng 960 triệu bit ≈ 120 MB; `k = (m/n) ln 2` ≈ 7.
4. Không xoá được; quá n phần tử thì dương tính giả tăng rất nhanh.

**Điểm cộng:** băm kép `h1 + i·h2`; mỗi lần giảm p 10 lần chỉ thêm ~4,8 bit/phần tử; cuckoo filter khi cần xoá; ví dụ LSM-tree dùng Bloom filter để bỏ qua đọc SSTable.

**Câu trả lời bị trừ điểm:** "Bloom filter là cache lưu phần tử" hoặc không biết chiều nào là chắc chắn.
:::

:::interview "Dùng Bloom filter để chặn request tra cứu id không tồn tại. Có rủi ro gì?"
**Trả lời:** "có thể có" phải luôn đi tới cache/database, chỉ "chắc chắn không" mới trả 404 ngay. Rủi ro chính là âm tính giả do vận hành: phần tử mới chưa vào filter, filter đang dựng dở, dựng lại thiếu, hàm băm khác nhau giữa các service. Phòng bằng cờ sẵn sàng, thêm phần tử trước khi nó hợp lệ, dựng lại có bước bù phần tử tạo giữa chừng, lấy mẫu kiểm tra lại các request bị chặn. Rủi ro thứ hai là filter quá tải: theo dõi số phần tử so với thiết kế.

**Câu trả lời bị trừ điểm:** "Bloom filter không bao giờ sai nên an toàn tuyệt đối".
:::

## Key takeaways

- Bloom filter trả lời "chắc chắn không" hoặc "có thể có"; chỉ "chắc chắn không" được dùng để bỏ qua nguồn sự thật.
- Kích thước: khoảng 9,6 bit mỗi phần tử ở 1%, 14,4 bit ở 0,1%; `k = (m/n) ln 2`; không phụ thuộc kích thước phần tử.
- Vượt số phần tử thiết kế thì dương tính giả tăng rất nhanh: đặt n có dự phòng và theo dõi độ đầy.
- Không xoá được: dựng lại định kỳ, hoặc dùng counting/cuckoo filter; hợp hai filter cùng tham số bằng OR.
- Âm tính giả trong hệ thống thật đến từ vận hành: phần tử mới chưa vào, filter dựng dở, hàm băm khác nhau.
