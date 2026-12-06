---
id: art-redis-bitmaps-hyperloglog
slug: redis-bitmaps-hyperloglog
title: "Bitmap, HyperLogLog và Bloom filter trong Redis: đếm, đánh dấu với ít bộ nhớ"
summary: "Ba công cụ tiết kiệm bộ nhớ của Redis: bitmap đánh dấu theo id và phép AND giữa các ngày, BITFIELD, HyperLogLog đếm phần tử duy nhất với sai số nhỏ, Bloom và Cuckoo filter của Redis 8, kèm số đo bộ nhớ và sai số thật."
topic: redis
subtopic: "Nền tảng"
level: basic
readTimeMin: 29
tags: [redis, bitmap, hyperloglog, bloom-filter, cuckoo-filter, probabilistic]
updatedAt: 2026-12-05
relatedQuestions: [q-redis-47, q-redis-48]
relatedArticles: [redis-data-structures, system-design-bloom-filter]
---

Có những câu hỏi mà cách làm "bình thường" tốn bộ nhớ không tương xứng: "hôm nay có bao nhiêu khách truy cập khác nhau" với một Set chứa 5 triệu id tốn hàng trăm MB; "khách này đã mua sản phẩm này chưa" với một Set mỗi khách tốn nhiều hơn cả dữ liệu gốc; "mã giảm giá này có tồn tại không" với cache toàn bộ mã. Redis có ba công cụ trả lời những câu hỏi đó với một phần nhỏ bộ nhớ: **bitmap** (một bit cho mỗi id), **HyperLogLog** (đếm phần tử duy nhất trong 12 KB, sai số dưới 1%), và từ Redis 8, **Bloom filter** và **Cuckoo filter** có sẵn trong bản phân phối. Bài này đi qua cả ba với số đo bộ nhớ và sai số thật trên Redis 8.2.

## 1. Tổng quan: ba công cụ là gì và vì sao cần

Mục này trả lời: mỗi công cụ trả lời loại câu hỏi nào, đánh đổi gì để tiết kiệm bộ nhớ, và khi nào phải dùng cấu trúc chính xác.

### 1.1 Vấn đề cần giải quyết

**ShopNow** có những thống kê và kiểm tra tốn bộ nhớ hoặc chậm:

- **Đếm khách truy cập duy nhất mỗi ngày bằng Set.** 5 triệu khách mỗi ngày, mỗi Set ngày tốn hàng trăm MB; giữ 30 ngày để tính "khách duy nhất trong tháng" là vài GB chỉ cho một con số.
- **Tỉ lệ khách quay lại** (truy cập cả hôm qua và hôm nay) được tính bằng cách tải hai Set về rồi giao.
- **Bitmap bất ngờ chiếm hơn 1 MB** cho một ngày chỉ có vài khách, vì id khách bắt đầu từ 10.000.000.
- **Bộ đếm nhỏ trong bitmap bị quay vòng về 0** khi vượt 255.
- **Kiểm tra mã giảm giá không tồn tại** đi thẳng xuống database; bot dò mã làm database quá tải.
- **Bloom filter tự viết bằng bitmap** không xoá được mã đã thu hồi và đầy dần, tỉ lệ dương tính giả tăng.

### 1.2 Bitmap, HyperLogLog và Bloom filter là gì

**Bitmap** không phải kiểu riêng: đó là các lệnh thao tác **từng bit** trên một String. Bit thứ `n` đại diện cho id `n`: `SETBIT active:2026-12-05 901 1` đánh dấu khách 901 hoạt động hôm đó. 10 triệu khách chỉ cần 10 triệu bit, khoảng 1,2 MB, và phép `AND`, `OR` giữa các ngày chạy trên Redis.

**HyperLogLog (HLL)** là cấu trúc **xác suất** để đếm số phần tử **khác nhau** (cardinality). Bạn thêm phần tử bằng `PFADD`, hỏi số lượng bằng `PFCOUNT`; Redis không lưu phần tử, chỉ lưu tối đa khoảng 12 KB trạng thái, với sai số chuẩn 0,81%. Không thể hỏi "phần tử X có trong đó không" và không thể liệt kê phần tử.

**Bloom filter** là cấu trúc xác suất trả lời "**chắc chắn không có**" hoặc "**có thể có**" cho câu hỏi thành viên, với tỉ lệ dương tính giả chọn trước (ví dụ 1%). Cuckoo filter tương tự nhưng **xoá được** phần tử. Từ Redis 8, cả hai (cùng Top-K, Count-Min Sketch, t-digest) có sẵn trong bản phân phối Redis Open Source qua các lệnh `BF.*`, `CF.*`; trước đó cần module RedisBloom.

| | Bitmap | HyperLogLog | Bloom filter | Set |
|---|---|---|---|---|
| Câu hỏi | Id n có được đánh dấu? Bao nhiêu id? Giao/hợp giữa các ngày | Bao nhiêu phần tử khác nhau? | X có thể có trong tập? | Mọi câu hỏi, chính xác |
| Chính xác | Có | Không (sai số ~0,81%) | Không (dương tính giả) | Có |
| Bộ nhớ | 1 bit × id lớn nhất | ≤ 12 KB | ~9,6 bit mỗi phần tử ở 1% | Hàng chục byte mỗi phần tử |
| Điều kiện | Id là số nguyên dày đặc | Không | Biết trước khoảng số phần tử | Không |
| Liệt kê phần tử | Có (theo bit) | Không | Không | Có |

**Một hình ảnh để dễ nhớ.** Bitmap giống một tấm bảng điểm danh có sẵn một ô cho mỗi số báo danh: tích vào ô là xong, đếm số ô tích là biết bao nhiêu người, chồng hai tấm bảng lên nhau là biết ai có mặt cả hai buổi. Nhưng nếu số báo danh bắt đầu từ 10 triệu, tấm bảng vẫn phải có 10 triệu ô trống phía trước. HyperLogLog giống một người đếm khách ở cửa không ghi tên ai, chỉ ghi vài con số thống kê, cuối ngày ước lượng "khoảng 5 triệu người" sai lệch vài phần nghìn. Bloom filter giống một người gác cổng có trí nhớ mờ: nói "chưa thấy người này bao giờ" thì chắc chắn đúng, nói "hình như đã thấy" thì có thể nhầm.

Phép so sánh đúng ở chỗ: mỗi công cụ bỏ đi một thứ (tên người, sự chắc chắn) để đổi lấy bộ nhớ. Nó thiếu một điểm: người gác cổng Bloom không thể "quên" một người (không xoá được), trừ biến thể Cuckoo.

**Vị trí trong hệ thống.**

```text
 Sự kiện truy cập ──▶ analytics-service
                        ├─ SETBIT active:<ngày> <id khách> 1        (bitmap: id dày đặc)
                        ├─ PFADD uv:<ngày> <id khách>                (HLL: đếm duy nhất)
 Kiểm tra mã giảm giá ─▶ promo-service
                        ├─ BF.EXISTS bf:coupons <mã>  → 0: chắc chắn không có → trả lỗi ngay
                        │                             → 1: có thể có → tra database
 Báo cáo ──▶ BITCOUNT, BITOP AND (quay lại), PFCOUNT, PFMERGE (tuần/tháng)
```

### 1.3 Dùng để làm gì

- **Bitmap:** khách hoạt động theo ngày, tỉ lệ quay lại, cờ tính năng theo id, "đã đọc" thông báo, giữ chỗ ghế theo số ghế.
- **HyperLogLog:** khách truy cập duy nhất theo trang, theo ngày, theo chiến dịch; số thiết bị duy nhất; gộp theo tuần, tháng.
- **Bloom/Cuckoo filter:** chặn truy vấn cho thứ không tồn tại (cache penetration), "đã gửi/đã xem chưa" với tập rất lớn chấp nhận nhầm nhỏ, lọc trùng sơ bộ.

### 1.4 Khi nào không dùng

| Không dùng | Khi |
|---|---|
| Bitmap | Id thưa hoặc rất lớn (UUID, id 64 bit ngẫu nhiên): bộ nhớ theo id lớn nhất, không theo số id |
| HyperLogLog | Cần con số chính xác (tính tiền, đối soát), cần biết ai, cần xoá phần tử |
| Bloom filter | Không chấp nhận dương tính giả mà không kiểm tra lại; cần xoá (dùng Cuckoo); không ước lượng được số phần tử |
| Cả ba | Tập nhỏ (vài nghìn phần tử): Set đơn giản và chính xác, bộ nhớ không đáng kể |

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Cấu trúc dữ liệu Redis](redis-data-structures), [String và bộ đếm](redis-strings-counters). Lý thuyết Bloom filter (công thức kích thước, băm kép) nằm ở bài [Bloom filter](system-design-bloom-filter) của chủ đề System Design.

- **Mục 2**: thuật ngữ và mô hình tư duy "đổi độ chính xác lấy bộ nhớ".
- **Mục 3**: bitmap và bộ nhớ theo id lớn nhất, phép toán bit, `BITFIELD` và tràn số, HyperLogLog và sai số, Bloom filter và mở rộng, Cuckoo filter.
- **Mục 4**: khách hoạt động và tỉ lệ quay lại, đếm khách duy nhất theo ngày và tháng, chặn mã giảm giá không tồn tại, thu hồi mã bằng Cuckoo, chọn công cụ bằng số đo.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Offset** | Vị trí bit trong bitmap, thường là id | `SETBIT k 901 1` |
| **BITOP** | Phép AND, OR, XOR, NOT giữa các bitmap | `BITOP AND retained d1 d2` |
| **BITFIELD** | Đọc/ghi số nguyên nhiều bit tại vị trí bất kỳ | `INCRBY u8 0 1` |
| **Cardinality** | Số phần tử khác nhau | Số khách duy nhất |
| **Sai số chuẩn** | Độ lệch điển hình của ước lượng HLL | 0,81% |
| **Dương tính giả** | Bloom nói "có thể có" cho phần tử chưa từng thêm | Tỉ lệ đặt trước 1% |
| **Âm tính giả** | Nói "không có" cho phần tử đã thêm | Bloom: không bao giờ |
| **Capacity** | Số phần tử dự kiến khi tạo Bloom | `BF.RESERVE k 0.01 100000` |
| **Scaling / NONSCALING** | Bloom tự thêm tầng khi đầy / báo lỗi khi đầy | |

**Mô hình tư duy: mỗi công cụ bỏ đi một thứ để đổi lấy bộ nhớ.**

```text
 Set:          giữ mọi phần tử      → trả lời mọi câu hỏi, chính xác   → tốn nhất
 Bitmap:       bỏ phần tử, giữ vị trí → chính xác, nhưng tốn theo id LỚN NHẤT
 Bloom:        bỏ phần tử, giữ dấu vết băm → "không" chắc chắn, "có" có thể sai
 HyperLogLog:  bỏ cả câu hỏi thành viên → chỉ còn "khoảng bao nhiêu" trong ≤ 12 KB
 Câu hỏi khi chọn: cần chính xác không? cần biết ai không? id có dày đặc không? ước lượng được số phần tử không?
```

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: bitmap và bộ nhớ, phép toán bit, `BITFIELD`, HyperLogLog, Bloom filter, và Cuckoo filter.

### 3.1 Bitmap và bộ nhớ theo id lớn nhất

Bitmap là một String; `SETBIT key offset 1` tự mở rộng String tới đủ `offset/8 + 1` byte, phần chưa đặt là bit 0.

Đã thử trên Redis 8.2:

```text
SETBIT active:2026-12-05 901 1     → 0    (giá trị cũ của bit)
SETBIT active:2026-12-05 903 1     → 0
BITCOUNT active:2026-12-05         → 2
STRLEN active:2026-12-05           → 113  (đủ chứa bit 903)
SETBIT active:big 10000000 1
STRLEN active:big                  → 1250001     (≈ 1,2 MB)
MEMORY USAGE active:big            → 1310752
```

Chỉ một bit được đặt nhưng key tốn 1,3 MB, vì bitmap cấp bộ nhớ tới vị trí lớn nhất. Đó là sự cố "bitmap 1 MB cho vài khách" của ShopNow: id khách bắt đầu từ 10.000.000. Cách xử lý:

- Dùng **offset tương đối**: `id − 10.000.000` nếu id dày đặc từ một mốc.
- Dùng bảng ánh xạ id sang số thứ tự dày đặc nếu id thưa.
- Khi số phần tử ít so với khoảng id, dùng Set hoặc HyperLogLog thay vì bitmap.

Lần `SETBIT` đầu tiên tới offset lớn cũng cấp và xoá về 0 cả vùng nhớ đó, có thể làm Redis chậm một chút với offset rất lớn (bitmap tối đa 2³² bit, 512 MB).

Ngưỡng hoà vốn so với Set: bitmap tốn `id_max / 8` byte bất kể bao nhiêu id; Set tốn khoảng vài chục byte mỗi phần tử. Với 10 triệu id có thể và 5 triệu khách hoạt động, bitmap 1,25 MB thắng xa; với 10 triệu id có thể nhưng 1.000 khách hoạt động, Set nhỏ hơn.

**Hệ quả thực tế:** bitmap hợp với id số nguyên dày đặc và tỉ lệ đánh dấu không quá thấp; tính `id_max / 8` trước khi dùng.

### 3.2 Phép toán bit giữa các ngày

`BITOP AND|OR|XOR|NOT dest src1 src2 ...` tính trên toàn bộ bitmap và ghi kết quả vào `dest`; `BITCOUNT` đếm bit 1.

Đã thử với `active:2026-12-04 = {901, 902}` và `active:2026-12-05 = {901, 903}`:

```text
BITOP AND retained active:2026-12-04 active:2026-12-05   → 113   (độ dài kết quả)
BITCOUNT retained                                         → 1
GETBIT retained 901                                       → 1
```

Khách 901 là khách quay lại. Đây là cách sửa sự cố "tải hai Set về rồi giao": tính ngay trên Redis, kết quả chính xác. Tương tự, `OR` của 7 ngày cho khách hoạt động trong tuần, `BITCOUNT` cho số lượng.

`BITOP` là O(N) theo kích thước bitmap: với bitmap 1,25 MB vẫn nhanh (mili giây), nhưng `OR` 30 bitmap mỗi request là không nên; tính trong job và lưu kết quả có TTL. `BITPOS key 1` tìm bit 1 đầu tiên; `BITCOUNT key start end BIT` đếm trong một khoảng.

**Hệ quả thực tế:** chỉ số theo ngày, tuần, tỉ lệ quay lại tính bằng `BITOP` + `BITCOUNT` trong job định kỳ.

### 3.3 BITFIELD và tràn số

`BITFIELD` coi bitmap như mảng số nguyên nhiều bit (ví dụ `u8` là số không dấu 8 bit), đọc, ghi, cộng tại vị trí bất kỳ. Dùng cho nhiều bộ đếm nhỏ cực gọn (một byte mỗi bộ đếm).

Hành vi khi tràn quyết định bởi `OVERFLOW`, đã thử với `u8` (0–255):

| Lệnh | Kết quả | Giải thích |
|---|---|---|
| `INCRBY u8 0 200`, rồi `INCRBY u8 0 100` | `200`, rồi **`44`** | Mặc định `WRAP`: 300 quay vòng thành 300 − 256 = 44 |
| `OVERFLOW SAT INCRBY u8 8 300` | `255` | Bão hoà ở giá trị lớn nhất |
| `OVERFLOW FAIL INCRBY u8 8 10` (đang 255) | `(nil)` | Không làm gì, báo thất bại |

Mặc định `WRAP` là nguồn của sự cố "bộ đếm quay vòng về 0". Bộ đếm số lần không được vượt trần nên dùng `SAT`; muốn biết khi chạm trần thì dùng `FAIL` và xử lý `nil`.

**Hệ quả thực tế:** dùng `BITFIELD` chỉ khi cần nén rất nhiều bộ đếm nhỏ; luôn ghi rõ `OVERFLOW`.

### 3.4 HyperLogLog: đếm phần tử duy nhất với sai số nhỏ

HyperLogLog băm mỗi phần tử, dùng một phần giá trị băm để chọn một trong 16.384 "thanh ghi", phần còn lại để đếm số bit 0 đầu tiên, và giữ giá trị lớn nhất mỗi thanh ghi. Số lượng ước lượng từ trung bình điều hoà của các thanh ghi. Không phần tử nào được lưu.

Redis dùng hai biểu diễn: **sparse** cho HLL nhỏ (vài chục byte) và **dense** (khoảng 12 KB cố định) khi lớn. Đã thử trên Redis 8.2:

| Thử nghiệm | Kết quả |
|---|---|
| `PFADD uv2 u1 u2 u3`, `MEMORY USAGE uv2` | 72 byte (sparse) |
| Thêm 1.000.000 id khác nhau vào `uv`, `PFCOUNT uv` | **1.005.024** (lệch +0,5%) |
| `MEMORY USAGE uv` | 14.360 byte (dense) |
| Thêm 1.000.000 id vào `uvb` (trùng 500.000 với `uv`), `PFCOUNT uv uvb` | **1.499.417** (thật: 1.500.000, lệch −0,04%) |
| `PFMERGE uvall uv uvb`, `PFCOUNT uvall` | 1.499.417 |

So với Set 1 triệu id (hàng chục MB), HLL tốn khoảng 14 KB. Sai số chuẩn của HLL Redis là 0,81%; mỗi lần đo có thể lệch nhiều hơn hoặc ít hơn, nhưng hiếm khi quá vài lần sai số chuẩn.

Các tính chất quan trọng:

- **Gộp không mất độ chính xác**: `PFCOUNT k1 k2` hoặc `PFMERGE` cho số phần tử duy nhất của hợp, đúng như HLL dựng từ toàn bộ dữ liệu. Đây là cách tính "khách duy nhất trong tháng" từ 30 HLL ngày mà không đếm trùng.
- **Không có giao**: không thể tính "khách có mặt cả hai ngày" chính xác bằng HLL (công thức bao hàm loại trừ cho sai số rất lớn khi giao nhỏ). Giao dùng bitmap.
- **Không xoá, không liệt kê**: chỉ thêm và đếm.
- HLL là String bên trong (`GETRANGE uv2 0 3` trả `HYLL`); `GET`/`SET` sao chép được giữa các Redis.

**Hệ quả thực tế:** HLL cho "bao nhiêu khác nhau" khi sai số dưới 1% chấp nhận được; gộp theo tuần, tháng bằng `PFMERGE`; không dùng cho tính tiền hay đối soát.

### 3.5 Bloom filter trong Redis 8

Bloom filter giữ một mảng bit; thêm phần tử là bật k bit tại k vị trí băm, kiểm tra là xem cả k bit có bật không. Kích thước và số hàm băm được Redis tính từ hai tham số khi tạo: **tỉ lệ dương tính giả** và **capacity**.

Đã thử trên Redis 8.2:

```text
BF.RESERVE bf:coupons 0.01 100000
BF.MADD bf:coupons C0 C1 ... C99999         (100.000 mã)
BF.INFO bf:coupons
  Capacity 100000, Size 137944, Number of filters 1, Number of items inserted 99919
BF.MEXISTS bf:coupons X0 ... X99999         (100.000 mã chưa từng thêm)
  → 477 trả "có thể có": dương tính giả 0,48%
BF.EXISTS bf:coupons C42                    → 1
```

Hai con số đáng chú ý:

- **138 KB cho 100.000 mã** với 1%: khoảng 11 bit mỗi phần tử (lý thuyết khoảng 9,6 bit; phần thêm là cấu trúc của Redis).
- **"Number of items inserted" là 99.919 chứ không phải 100.000**: 81 mã khi thêm bị filter coi là "đã có" (chính là dương tính giả lúc thêm), nên không được đếm. Bloom không phân biệt được.

**Khi vượt capacity**, có hai chế độ:

- **Mặc định (scaling)**: filter tự thêm một tầng mới với capacity gấp `EXPANSION` lần (mặc định 2). Đã thử: filter capacity 1.000 nhận 5.000 phần tử thành 3 tầng, tổng capacity 7.000, 11.688 byte. Mỗi lần kiểm tra phải xem mọi tầng, nên chậm dần và tỉ lệ dương tính giả tổng hơi tăng.
- **`NONSCALING`**: khi đầy, `BF.ADD` báo `ERR non scaling filter is full`. Đã thử với capacity 1.000: thêm 1.000 mã đầu ổn, lô sau gặp lỗi này.

Bloom **không xoá được** phần tử: Redis không có `BF.DEL` (đã thử: `ERR unknown command 'BF.DEL'`). Tắt bit của một phần tử có thể tắt luôn bit của phần tử khác, sinh âm tính giả. Đó là lý do bloom tự viết của ShopNow "đầy dần": mã thu hồi vẫn nằm trong filter.

**Hệ quả thực tế:** ước lượng capacity dư cho tăng trưởng; theo dõi `BF.INFO`; dựng lại filter định kỳ từ nguồn sự thật nếu dữ liệu bị xoá; cần xoá thì dùng Cuckoo.

### 3.6 Cuckoo filter: xoá được phần tử

Cuckoo filter lưu "dấu vân tay" ngắn của phần tử trong các ô của bảng, cho phép **xoá**. Đã thử:

```text
CF.RESERVE cf:x 1000
CF.ADD cf:x a          → 1
CF.DEL cf:x a          → 1
CF.EXISTS cf:x a       → 0
```

Đánh đổi so với Bloom:

| | Bloom | Cuckoo |
|---|---|---|
| Xoá | Không | Có (chỉ xoá phần tử chắc chắn đã thêm, nếu không có thể xoá nhầm phần tử khác) |
| Thêm trùng | Không ảnh hưởng | Mỗi lần thêm chiếm một chỗ; thêm trùng nhiều lần làm đầy ô |
| Hiệu năng kiểm tra | k lần đọc bit | Hai vị trí |
| Khi gần đầy | Dương tính giả tăng dần | Thêm có thể thất bại |

Sơ đồ dưới đây theo một yêu cầu áp mã giảm giá đi qua Bloom filter trước database.

```flow
title: Kiểm tra mã giảm giá qua Bloom filter trước database
actors: Khách, promo-service, Bloom filter trên Redis, Database
Khách -> promo-service: áp mã ZZTOP99
promo-service -> Bloom filter trên Redis: BF.EXISTS bf:coupons ZZTOP99
Bloom filter trên Redis --> promo-service: 0 | Chắc chắn không có: trả "mã không hợp lệ", không chạm database.
Khách -> promo-service: áp mã SALE1205
promo-service -> Bloom filter trên Redis: BF.EXISTS bf:coupons SALE1205
Bloom filter trên Redis --> promo-service: 1 | Có thể có (khoảng 0,5% là dương tính giả).
promo-service -> Database: tra mã SALE1205, điều kiện áp dụng
Database --> promo-service: mã hợp lệ, còn lượt
note: Bot dò 100.000 mã ngẫu nhiên: chỉ khoảng 500 lần chạm database thay vì 100.000
```

**Hệ quả thực tế:** Cuckoo khi cần xoá và mỗi phần tử chỉ thêm một lần; Bloom khi chỉ thêm và cần chịu thêm trùng.

## 4. Sử dụng trong thực tế

Mục này sửa sáu vấn đề của ShopNow ở mục 1.1. Lệnh đã chạy trên Redis 8.2; code Java dùng Spring Data Redis.

### 4.1 Khách hoạt động và tỉ lệ quay lại bằng bitmap

Bối cảnh: sửa sự cố "tải hai Set về rồi giao" và "bitmap 1 MB cho vài khách".

```java
@Service
class ActivityTracker {
    private static final long ID_BASE = 10_000_000L;   // id khách bắt đầu từ mốc này: dùng offset tương đối
    private final StringRedisTemplate redis;

    void markActive(long customerId, LocalDate day) {
        String key = "active:" + day;
        redis.opsForValue().setBit(key, customerId - ID_BASE, true);       // SETBIT
        redis.expire(key, Duration.ofDays(40));
    }

    long activeCount(LocalDate day) {
        return redis.execute((RedisCallback<Long>) c ->
                c.stringCommands().bitCount(("active:" + day).getBytes(StandardCharsets.UTF_8)));
    }

    long returning(LocalDate yesterday, LocalDate today) {                  // BITOP AND + BITCOUNT
        byte[] dest = ("retained:" + today).getBytes(StandardCharsets.UTF_8);
        return redis.execute((RedisCallback<Long>) c -> {
            c.stringCommands().bitOp(RedisStringCommands.BitOperation.AND, dest,
                    ("active:" + yesterday).getBytes(StandardCharsets.UTF_8),
                    ("active:" + today).getBytes(StandardCharsets.UTF_8));
            c.keyCommands().expire(dest, Duration.ofDays(2).toSeconds());
            return c.stringCommands().bitCount(dest);
        });
    }
}
```

Với 5 triệu khách, mỗi bitmap ngày khoảng 0,6–1,25 MB tuỳ khoảng id, 40 ngày khoảng 50 MB: rẻ hơn nhiều so với 40 Set chứa 5 triệu id mỗi Set. Tỉ lệ quay lại = `returning / activeCount(yesterday)`.

Khoảng id cần được kiểm soát: nếu id khách có thể nhảy lên hàng tỉ (do đổi hệ sinh id), offset tương đối không còn giúp được; khi đó dùng bảng ánh xạ sang số thứ tự dày đặc hoặc chuyển sang HLL cho phần đếm.

### 4.2 Khách truy cập duy nhất theo ngày và tháng bằng HyperLogLog

Bối cảnh: sửa sự cố "Set ngày hàng trăm MB, giữ 30 ngày là vài GB".

```java
void recordVisit(String visitorId, LocalDate day) {
    redis.opsForHyperLogLog().add("uv:" + day, visitorId);          // PFADD
}

long uniqueToday(LocalDate day) {
    return redis.opsForHyperLogLog().size("uv:" + day);             // PFCOUNT
}

long uniqueThisMonth(YearMonth month) {
    String[] days = IntStream.rangeClosed(1, month.lengthOfMonth())
            .mapToObj(d -> "uv:" + month.atDay(d)).toArray(String[]::new);
    return redis.opsForHyperLogLog().size(days);                    // PFCOUNT nhiều key: hợp, không đếm trùng
}
```

Số đo áp dụng: mỗi HLL ngày khoảng 14 KB; 30 ngày khoảng 420 KB, so với vài GB cho 30 Set. Con số tháng có sai số dưới 1%, đủ cho dashboard và báo cáo xu hướng. Khi tài chính cần số chính xác (thanh toán theo khách duy nhất cho đối tác), tính từ log hoặc kho dữ liệu, không từ HLL.

`visitorId` cho khách chưa đăng nhập là id thiết bị hoặc cookie; HLL không lưu nó nên không phải lo lộ dữ liệu cá nhân từ Redis.

### 4.3 Chặn mã giảm giá không tồn tại bằng Bloom filter

Bối cảnh: sửa sự cố "bot dò mã làm database quá tải".

Tạo filter với capacity dư và nạp mã hiện có:

```text
BF.RESERVE bf:coupons 0.01 2000000          # 2 triệu mã dự kiến, dư cho tăng trưởng
BF.MADD bf:coupons SALE1205 FREESHIP99 ...  # nạp theo lô 1.000 mã từ database
```

Kiểm tra trong service:

```java
boolean mightExist(String code) {
    Long r = redis.execute((RedisCallback<Long>) c ->
            (Long) c.execute("BF.EXISTS", bytes("bf:coupons"), bytes(code)));
    return r != null && r == 1L;
}

CouponResult apply(String code, long customerId) {
    if (!mightExist(code)) return CouponResult.invalid();          // chắc chắn không có: không chạm database
    return couponRepository.findByCode(code)                        // có thể có: tra database
            .map(c -> c.applyTo(customerId))
            .orElse(CouponResult.invalid());                        // dương tính giả
}
```

Mã mới tạo phải được `BF.ADD` **trước** khi phát cho khách, nếu không khách dùng mã mới sẽ bị từ chối (âm tính giả do vận hành, không do thuật toán). Spring Data Redis chưa có API cho lệnh `BF.*`; gọi lệnh thô như trên, hoặc dùng client có hỗ trợ (Jedis có API cho Bloom, Lettuce cho phép định nghĩa lệnh tuỳ biến).

Với bot dò 100.000 mã ngẫu nhiên, theo số đo ở mục 3.5 chỉ khoảng 500 yêu cầu tới database. Kèm theo đó vẫn cần giới hạn tần suất theo IP và tài khoản.

### 4.4 Thu hồi mã bằng Cuckoo filter

Bối cảnh: sửa sự cố "Bloom tự viết không xoá được mã đã thu hồi".

```text
CF.RESERVE cf:coupons 2000000
CF.ADDNX cf:coupons SALE1205        # thêm nếu chưa có (tránh thêm trùng chiếm chỗ)
CF.DEL cf:coupons SALE1205          # thu hồi mã
CF.EXISTS cf:coupons SALE1205       # → 0
```

Hai quy tắc khi dùng Cuckoo:

- **Chỉ xoá mã chắc chắn đã thêm** (lấy từ database), vì xoá một mã chưa từng thêm có thể xoá nhầm dấu vân tay của mã khác.
- **Dùng `CF.ADDNX`** để mỗi mã chỉ chiếm một chỗ.

Nếu không muốn rủi ro của xoá, cách khác là giữ Bloom chỉ thêm và **dựng lại định kỳ** (mỗi đêm) từ danh sách mã còn hiệu lực: tạo filter mới bên cạnh, nạp xong thì đổi tên (`RENAME bf:coupons:new bf:coupons`). Mã thu hồi giữa hai lần dựng vẫn qua được Bloom nhưng bị database từ chối, vẫn đúng.

### 4.5 Chọn công cụ bằng số đo

Bối cảnh: đội cần một quy tắc chọn nhanh cho bài toán mới. Bảng tổng hợp từ các số đo trong bài (Redis 8.2):

| Bài toán (5 triệu phần tử) | Công cụ | Bộ nhớ ước lượng | Chính xác |
|---|---|---|---|
| Ai hoạt động hôm nay, id dày đặc 0..10 triệu | Bitmap | 1,25 MB | Có |
| Bao nhiêu khách duy nhất hôm nay | HyperLogLog | khoảng 14 KB | Sai số ~0,8% |
| Mã có tồn tại không, 1% dương tính giả | Bloom | khoảng 7 MB (11 bit × 5 triệu) | "Không" chắc chắn |
| Cần mọi thứ chính xác | Set | hàng trăm MB | Có |

Quy trình: ước lượng số phần tử và khoảng id, đo trên môi trường thử bằng `MEMORY USAGE` (như các thử nghiệm trong bài), rồi chọn.


### 4.6 Kiểm chứng bằng test

Bối cảnh: các cấu trúc xác suất cần test khác test thường: khẳng định theo **khoảng sai số**, không theo giá trị đúng tuyệt đối. Test tích hợp với `redis:8.2`:

```java
@Test
void retentionIsExactWithBitmaps() {
    activity.markActive(10_000_901L, day(4)); activity.markActive(10_000_902L, day(4));
    activity.markActive(10_000_901L, day(5)); activity.markActive(10_000_903L, day(5));
    assertThat(activity.returning(day(4), day(5))).isEqualTo(1);
    assertThat(redis.execute((RedisCallback<Long>) c ->
            c.stringCommands().strLen(b("active:" + day(5))))).isLessThan(200);   // offset tương đối: nhỏ
}

@Test
void hyperLogLogIsWithinOnePercent() {
    for (int i = 0; i < 200_000; i++) uv.recordVisit("v" + i, day(5));
    long estimate = uv.uniqueToday(day(5));
    assertThat(estimate).isBetween(198_000L, 202_000L);          // ±1%
}

@Test
void bloomHasNoFalseNegativesAndFewFalsePositives() {
    redis.execute((RedisCallback<Object>) c -> c.execute("BF.RESERVE", b("bf:t"), b("0.01"), b("10000")));
    for (int i = 0; i < 10_000; i++) bfAdd("bf:t", "C" + i);
    assertThat(IntStream.range(0, 10_000).allMatch(i -> bfExists("bf:t", "C" + i))).isTrue();   // không âm tính giả
    long fp = IntStream.range(0, 10_000).filter(i -> bfExists("bf:t", "X" + i)).count();
    assertThat(fp).isLessThan(200);                                  // < 2%: biên rộng để test không chập chờn
}
```

Biên của khẳng định được chọn rộng hơn sai số lý thuyết (±1% cho HLL với sai số chuẩn 0,81%, dưới 2% cho Bloom đặt 1%) để test không đỏ ngẫu nhiên, nhưng vẫn đủ chặt để bắt lỗi thật như tạo filter sai tham số hay đếm nhầm key. Test đầu kiểm tra luôn kích thước bitmap: nếu ai đó bỏ offset tương đối, `STRLEN` nhảy lên hơn 1 MB và test đỏ.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đến từ việc quên cái giá mà mỗi công cụ đã đánh đổi.

### 5.1 Bitmap với id lớn hoặc thưa

- **Triệu chứng:** key bitmap tốn hàng MB dù chỉ vài bit được đặt; `SETBIT` đầu tiên chậm.
- **Nguyên nhân:** bitmap cấp bộ nhớ tới offset lớn nhất (mục 3.1; đo được 1,3 MB cho một bit ở vị trí 10 triệu).
- **Cách phát hiện:** `STRLEN` so với `BITCOUNT`.
- **Cách sửa:** offset tương đối hoặc ánh xạ sang số dày đặc; id thưa thì dùng Set hoặc HLL.

### 5.2 BITFIELD tràn số quay vòng

- **Triệu chứng:** bộ đếm đột ngột nhỏ lại.
- **Nguyên nhân:** `OVERFLOW WRAP` mặc định (mục 3.3; 200 + 100 thành 44 với `u8`).
- **Cách phát hiện:** giá trị giảm khi chỉ có thao tác cộng.
- **Cách sửa:** `OVERFLOW SAT` hoặc `FAIL`; chọn độ rộng bit đủ lớn.

### 5.3 Dùng HyperLogLog cho số cần chính xác

- **Triệu chứng:** số khách duy nhất trên báo cáo tài chính lệch so với hệ thống đối soát vài phần nghìn.
- **Nguyên nhân:** HLL là ước lượng, sai số chuẩn 0,81% (mục 3.4).
- **Cách phát hiện:** so với số đếm chính xác từ log.
- **Cách sửa:** HLL cho dashboard; số tính tiền đếm chính xác từ nguồn khác.

### 5.4 Tính giao bằng HyperLogLog

- **Triệu chứng:** số "khách quay lại" vô lý (âm, hoặc lớn hơn số khách mỗi ngày).
- **Nguyên nhân:** HLL chỉ hỗ trợ hợp; giao tính bằng |A| + |B| − |A∪B| khuếch đại sai số (mục 3.4).
- **Cách phát hiện:** kết quả ngoài miền hợp lệ.
- **Cách sửa:** giao bằng bitmap (`BITOP AND`) hoặc Set.

### 5.5 Bloom filter vượt capacity hoặc không xoá được

- **Triệu chứng:** tỉ lệ yêu cầu lọt xuống database tăng dần; mã đã thu hồi vẫn qua filter; hoặc `ERR non scaling filter is full`.
- **Nguyên nhân:** số phần tử vượt capacity; Bloom không xoá được (mục 3.5).
- **Cách phát hiện:** `BF.INFO` (số tầng, số phần tử so với capacity); đo tỉ lệ "có thể có" mà database trả không có.
- **Cách sửa:** capacity dư, dựng lại định kỳ, hoặc Cuckoo cho dữ liệu có xoá.

:::pitfall Thêm phần tử mới vào Bloom sau khi phát hành
Nếu mã giảm giá mới được lưu vào database và phát cho khách trước khi được `BF.ADD`, mọi lần áp mã bị filter trả "chắc chắn không có" và bị từ chối: một âm tính giả do vận hành. Thêm vào filter là một bước bắt buộc trong luồng tạo mã, trước khi mã được phát hành.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn.

**Chọn theo câu hỏi:**

| Câu hỏi | Công cụ |
|---|---|
| Id n đã được đánh dấu chưa? (id dày đặc) | Bitmap `GETBIT` |
| Bao nhiêu id được đánh dấu? | Bitmap `BITCOUNT` |
| Ai có mặt cả hai ngày? | Bitmap `BITOP AND` |
| Bao nhiêu phần tử khác nhau? (chấp nhận ~1%) | HyperLogLog |
| Gộp số duy nhất nhiều ngày | HyperLogLog `PFMERGE` |
| X có thể có trong tập rất lớn? | Bloom (chỉ thêm) / Cuckoo (có xoá) |
| Cần chính xác và liệt kê | Set |

**Bộ nhớ (đo trên Redis 8.2):**

| Cấu trúc | Số đo |
|---|---|
| Bitmap, bit ở vị trí 10 triệu | 1.310.752 byte |
| HLL 1 triệu phần tử | 14.360 byte |
| HLL 3 phần tử | 72 byte |
| Bloom 100.000 phần tử, 1% | 137.944 byte (dương tính giả đo được 0,48%) |

**Cây quyết định nhanh:**

```text
Tập rất lớn, cần tiết kiệm bộ nhớ?
├─ Không (≤ vài chục nghìn)                → Set: đơn giản, chính xác
├─ Id số nguyên dày đặc                    → Bitmap (offset tương đối); giao/hợp bằng BITOP
├─ Chỉ cần "bao nhiêu khác nhau", ±1% ổn    → HyperLogLog; gộp bằng PFMERGE; không tính giao
└─ Hỏi thành viên, chấp nhận dương tính giả → Bloom (chỉ thêm, capacity dư, dựng lại định kỳ)
                                              Cuckoo nếu cần xoá (chỉ xoá phần tử đã thêm)
   Mọi kết quả "có thể có" phải được kiểm tra lại với nguồn sự thật
```

## 7. Góc phỏng vấn

Câu hỏi về các cấu trúc này thường đến từ "đếm khách duy nhất cho 100 triệu người" hoặc "chống cache penetration". Người phỏng vấn muốn thấy bạn biết đánh đổi và con số.

:::interview "Đếm số khách truy cập duy nhất mỗi ngày và mỗi tháng cho hàng chục triệu khách bằng Redis?"
**Cấu trúc câu trả lời:**

1. Set chính xác nhưng tốn vài chục byte mỗi phần tử: hàng GB cho một tháng.
2. HyperLogLog: `PFADD uv:<ngày> <id>`, `PFCOUNT`; khoảng 12 KB mỗi key (đo được 14 KB cho 1 triệu phần tử), sai số chuẩn 0,81%.
3. Tháng: `PFCOUNT` nhiều key hoặc `PFMERGE` 30 HLL ngày, cho hợp không đếm trùng.
4. Cần "khách quay lại" (giao) thì HLL không làm được chính xác: dùng bitmap với id dày đặc, `BITOP AND` rồi `BITCOUNT`.
5. Số dùng để tính tiền thì đếm chính xác từ log hoặc kho dữ liệu.

**Điểm cộng:** bitmap tốn bộ nhớ theo id lớn nhất; HLL sparse/dense; con số đo thật.

**Câu trả lời bị trừ điểm:** "dùng Set rồi SCARD".
:::

:::interview "Bloom filter trong Redis dùng để làm gì? Vì sao không xoá được phần tử?"
**Trả lời:** Bloom filter trả lời "chắc chắn không có" hoặc "có thể có" với bộ nhớ khoảng 10 bit mỗi phần tử ở 1% dương tính giả; dùng để chặn truy vấn cho thứ không tồn tại (mã giảm giá, id sản phẩm) trước database. Từ Redis 8, `BF.RESERVE`, `BF.ADD`, `BF.EXISTS` có sẵn. Không xoá được vì mỗi phần tử bật k bit dùng chung với phần tử khác; tắt bit có thể làm phần tử khác bị báo "không có" (âm tính giả). Cần xoá thì dùng Cuckoo filter (`CF.DEL`, chỉ xoá phần tử đã thêm) hoặc dựng lại Bloom định kỳ từ nguồn sự thật. Đặt capacity dư; vượt capacity thì filter thêm tầng và chậm dần, hoặc báo đầy nếu `NONSCALING`.

**Câu trả lời bị trừ điểm:** "Bloom filter cho biết chắc chắn phần tử có trong tập".
:::

## Key takeaways

- Bitmap đánh dấu theo id với một bit mỗi id, chính xác, nhưng tốn bộ nhớ theo id lớn nhất; giao và hợp bằng BITOP.
- `BITFIELD` mặc định quay vòng khi tràn; ghi rõ `OVERFLOW SAT` hoặc `FAIL`.
- HyperLogLog đếm phần tử khác nhau trong khoảng 12 KB, sai số chuẩn 0,81%; gộp bằng PFMERGE, không tính giao.
- Redis 8 có sẵn Bloom và Cuckoo filter: Bloom trả "không" chắc chắn, không xoá được; Cuckoo xoá được phần tử đã thêm.
- Chọn bằng số đo: Set khi tập nhỏ hoặc cần chính xác, ba công cụ này khi tập rất lớn và chấp nhận đánh đổi.
