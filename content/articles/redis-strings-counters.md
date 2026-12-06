---
id: art-redis-strings-counters
slug: redis-strings-counters
title: "String và bộ đếm trong Redis: các tuỳ chọn của SET, INCR, TTL và encoding"
summary: "Kiểu String của Redis đi sâu: các tuỳ chọn NX, XX, GET, KEEPTTL của SET, bộ đếm nguyên tử INCR và giới hạn của nó, GETDEL và GETEX, encoding int, embstr, raw, và các bẫy làm mất TTL hay đếm sai."
topic: redis
subtopic: "Nền tảng"
level: basic
readTimeMin: 28
tags: [redis, string, incr, counter, ttl, set-options]
updatedAt: 2026-12-05
relatedQuestions: [q-redis-39, q-redis-40]
relatedArticles: [redis-data-structures, redis-atomicity-lua, redis-hashes]
---

`SET key value` và `GET key` là hai lệnh đầu tiên ai cũng học. Nhưng String của Redis có nhiều hơn thế: `SET` có tuỳ chọn để chỉ ghi khi chưa có, trả về giá trị cũ, giữ nguyên thời hạn; `INCR` là bộ đếm nguyên tử mà không cần khoá; `GETDEL` đọc và xoá trong một bước. Và có những hành vi không hiển nhiên gây ra sự cố thật: một lệnh `SET` bình thường **xoá mất TTL** của key, `INCR` trên giá trị không phải số nguyên báo lỗi, bộ đếm tồn kho có thể xuống âm. Bài này đi qua kiểu String với các bài toán của ShopNow, mọi hành vi đã chạy thử trên Redis 8.2.

## 1. Tổng quan: String trong Redis là gì và dùng vào việc gì

Mục này trả lời: kiểu String chứa được gì, những lệnh nào đáng biết ngoài `GET`/`SET`, và khi nào nên dùng kiểu khác.

### 1.1 Vấn đề cần giải quyết

Các service của **ShopNow** dùng String của Redis cho nhiều việc, và mỗi việc từng gây một sự cố:

- **Session hết hạn không đúng lúc.** Token đăng nhập lưu bằng `SET session:<id> <json> EX 1800`. Mỗi lần người dùng đổi ngôn ngữ, service cập nhật session bằng `SET session:<id> <json mới>`, và từ đó session **không bao giờ hết hạn**: Redis đầy dần những session đã bỏ.
- **Đếm lượt xem bị mất.** Service đọc lượt xem bằng `GET`, cộng 1 trong Java, rồi `SET` lại. Hai request đồng thời cùng đọc 100, cùng ghi 101: mất một lượt.
- **OTP dùng được hai lần.** Kiểm tra OTP bằng `GET` rồi `DEL` trong hai lệnh; hai request gửi cùng mã gần như cùng lúc đều thấy mã còn và đều đăng nhập được.
- **Tồn kho flash sale xuống âm.** `DECR stock:sku-1001` chạy cho mọi request; khi về 0, request tiếp theo vẫn giảm thành -1, -2, và đơn hàng vẫn được tạo.
- **Lỗi "value is not an integer".** Một service ghi `"12.0"` vào key đếm; service khác gọi `INCR` và lỗi.
- **Không biết String tốn bao nhiêu bộ nhớ.** Đội ước lượng 100.000 bộ đếm "khoảng vài trăm KB", thực tế gần 5 MB.

### 1.2 String trong Redis là gì

**String** là kiểu cơ bản nhất của Redis: một key ánh xạ tới một chuỗi byte. "String" không có nghĩa là văn bản: nó là **byte tuỳ ý** (binary safe), có thể là văn bản UTF-8, JSON, số, ảnh nhỏ, dữ liệu đã serialize. Kích thước tối đa mặc định là 512 MB (`proto-max-bulk-len` = 536.870.912 byte), nhưng thực tế value nên nhỏ (vài KB) vì Redis xử lý lệnh tuần tự trên một luồng.

Khi chuỗi là một số nguyên hợp lệ, Redis cho phép thao tác số học trên nó (`INCR`, `DECRBY`, `INCRBYFLOAT`) một cách **nguyên tử**: lệnh đọc, cộng và ghi trong một bước, không lệnh nào khác chen vào giữa.

Các nhóm lệnh chính:

| Nhóm | Lệnh | Dùng cho |
|---|---|---|
| Ghi và đọc | `SET` (với tuỳ chọn), `GET`, `MSET`, `MGET`, `GETSET` (cũ) | Cache, cấu hình, token |
| Đọc kèm thao tác | `GETDEL`, `GETEX` | Token một lần, gia hạn khi đọc |
| Số học | `INCR`, `INCRBY`, `DECR`, `DECRBY`, `INCRBYFLOAT` | Bộ đếm, tồn kho, giới hạn tần suất |
| Chuỗi | `APPEND`, `STRLEN`, `GETRANGE`, `SETRANGE` | Ít dùng trong ứng dụng |
| Bit | `SETBIT`, `GETBIT`, `BITCOUNT`, `BITFIELD` | Đánh dấu theo id (bài [Bitmap, HyperLogLog và Bloom](redis-bitmaps-hyperloglog)) |

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một dãy tủ khoá có số, mỗi ngăn chứa đúng một gói đồ (value). Bạn có thể bỏ đồ vào ngăn (`SET`), lấy ra xem (`GET`), lấy ra và trả ngăn (`GETDEL`). Một số ngăn có đồng hồ hẹn giờ tự mở và dọn đồ (TTL). Ngăn đặc biệt là ngăn có bộ đếm cơ học: bấm một nút là số tăng một (`INCR`), không cần lấy ra đếm rồi bỏ vào lại, nên hai người bấm cùng lúc vẫn ra đúng số. Nhưng nếu bạn thay gói đồ trong ngăn có hẹn giờ bằng cách bình thường, nhân viên **tháo luôn đồng hồ** trừ khi bạn dặn giữ lại (`KEEPTTL`).

Phép so sánh đúng ở chỗ: mỗi ngăn một gói, thao tác trên ngăn là nguyên tử, và thay gói làm mất hẹn giờ. Nó thiếu một điểm: ngăn của Redis không có "kiểu" cố định cho nội dung số hay chữ: cùng một ngăn chứa `"10"` thì `INCR` được, chứa `"10.0"` thì không.

**Vị trí trong hệ thống.**

```text
 Service (Lettuce/Jedis)                         Redis (một luồng xử lý lệnh)
 ┌───────────────────────────┐                  ┌───────────────────────────────────────────┐
 │ session-service            │ SET ... EX 1800  │ session:9f2c  → "{json}"   TTL 1800 s     │
 │ catalog-service (lượt xem) │ INCR views:p1001 │ views:p1001   → 4521       (encoding int) │
 │ auth-service (OTP)         │ GETDEL otp:901   │ otp:901       → "123456"   TTL 300 s      │
 │ flash-sale (tồn kho)       │ Lua: kiểm tra>0  │ stock:sku-1001→ 37                        │
 │                            │      rồi DECR    │ lock:order:5001 → token  (SET NX PX)      │
 └───────────────────────────┘                  └───────────────────────────────────────────┘
 Mỗi lệnh là nguyên tử; chuỗi nhiều lệnh từ ứng dụng thì KHÔNG nguyên tử
```

### 1.3 Dùng để làm gì

- **Cache** một object đã serialize (JSON) với TTL.
- **Token, session, OTP**: giá trị có hạn, đọc một lần hoặc gia hạn khi dùng.
- **Bộ đếm**: lượt xem, số lần đăng nhập sai, số request trong cửa sổ thời gian.
- **Cờ và khoá đơn giản**: `SET lock:x token NX PX 30000` (chi tiết ở bài [Distributed lock](redis-distributed-lock)).
- **Cấu hình đọc nhiều** và giá trị đơn lẻ.

### 1.4 String hay kiểu khác

| Bài toán | String | Kiểu tốt hơn |
|---|---|---|
| Object có nhiều trường, cập nhật từng trường | JSON trong String: đọc–sửa–ghi cả object, dễ ghi đè | Hash (bài [Hash](redis-hashes)) hoặc JSON (bài [JSON và Query Engine](redis-json-query-engine)) |
| Bộ đếm đơn lẻ | `INCR` | String là đúng |
| Nhiều bộ đếm nhỏ cùng nhóm | Mỗi bộ đếm một key: tốn bộ nhớ cho mỗi key | Hash với `HINCRBY` |
| Danh sách, tập hợp, xếp hạng | Không | List, Set, Sorted set |
| Đếm phần tử duy nhất | Không | HyperLogLog |

**Khi nào không dùng String:** khi bạn thấy mình `GET` một JSON, sửa một trường, rồi `SET` lại: đó là dấu hiệu cần Hash hoặc JSON. Khi value lớn hàng trăm KB trở lên: đó là big key (bài [Hot key và big key](redis-hot-key-big-key)).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Redis cơ bản](redis-fundamentals) (key, TTL, `redis-cli`), [Cấu trúc dữ liệu Redis](redis-data-structures).

- **Mục 2**: thuật ngữ và mô hình tư duy "mỗi lệnh nguyên tử, chuỗi lệnh thì không".
- **Mục 3**: các tuỳ chọn của `SET`, TTL bị xoá khi ghi đè, bộ đếm nguyên tử và giới hạn, đọc kèm thao tác, `MSET`/`MGET`, encoding và bộ nhớ.
- **Mục 4**: session giữ TTL, đếm lượt xem, OTP dùng một lần, tồn kho không âm, giới hạn tần suất theo cửa sổ cố định, đo bộ nhớ.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Binary safe** | Value là byte tuỳ ý, không bị cắt ở ký tự đặc biệt | Ảnh nhỏ, protobuf |
| **NX / XX** | Chỉ ghi khi key chưa tồn tại / đã tồn tại | `SET lock:1 t NX` |
| **GET** (tuỳ chọn của SET) | Ghi và trả giá trị cũ trong một lệnh | `SET cfg:a new GET` → `old` |
| **KEEPTTL** | Ghi giá trị mới, giữ nguyên TTL hiện có | `SET session:1 v KEEPTTL` |
| **EX / PX / EXAT / PXAT** | TTL theo giây / mili giây / thời điểm tuyệt đối | `SET otp 1 EX 300` |
| **Nguyên tử** (atomic) | Lệnh chạy trọn vẹn, không lệnh nào chen giữa | `INCR` |
| **Encoding** | Cách Redis lưu value bên trong | `int`, `embstr`, `raw` |
| **`OBJECT ENCODING`** | Xem encoding của một key | `OBJECT ENCODING views:p1` |
| **`MEMORY USAGE`** | Ước lượng byte một key chiếm | `MEMORY USAGE views:p1` |

**Mô hình tư duy: mỗi lệnh là nguyên tử, chuỗi lệnh từ ứng dụng thì không.**

```text
 Một lệnh:   INCR views:p1         đọc, cộng, ghi trong một bước → không mất lượt
 Hai lệnh:   GET views:p1  ─┐
             (Java +1)      ├─ lệnh của client khác có thể chen vào giữa → mất cập nhật
             SET views:p1  ─┘
 Cách biến "nhiều bước" thành một bước:
   1. Dùng lệnh có sẵn gộp bước:   INCR, SET NX, SET GET, GETDEL, GETEX
   2. Lua script / Function:        kiểm tra rồi ghi trong một lần chạy (bài Nguyên tử)
   3. MULTI/EXEC + WATCH:           giao dịch lạc quan
```

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: tuỳ chọn của `SET`, TTL khi ghi đè, bộ đếm nguyên tử, đọc kèm thao tác, lệnh nhiều key, và encoding cùng bộ nhớ.

### 3.1 Các tuỳ chọn của SET

`SET` có cú pháp đầy đủ:

```text
SET key value [NX | XX] [GET] [EX s | PX ms | EXAT ts | PXAT ms-ts | KEEPTTL]
```

Đã chạy thử trên Redis 8.2:

| Lệnh | Kết quả | Ý nghĩa |
|---|---|---|
| `SET lock:1 x NX EX 30` (lần đầu) | `OK` | Ghi vì chưa có |
| `SET lock:1 y NX EX 30` (lần hai) | `(nil)` | Không ghi vì đã có |
| `SET cfg:x v XX` (key chưa có) | `(nil)` | Không ghi vì chưa có |
| `SET cfg:a new GET` (đang là `old`) | `old` | Ghi `new`, trả giá trị cũ |

Các tuỳ chọn thay thế những lệnh cũ: `SETNX` (dùng `SET ... NX`), `SETEX`/`PSETEX` (dùng `SET ... EX/PX`), `GETSET` (dùng `SET ... GET`). Lệnh cũ vẫn chạy nhưng `SET` với tuỳ chọn làm được nhiều hơn trong một lệnh, ví dụ `NX` **cùng** `EX`: ghi khi chưa có và đặt thời hạn nguyên tử, điều mà `SETNX` rồi `EXPIRE` (hai lệnh) không làm được (tiến trình chết giữa hai lệnh để lại khoá không hết hạn).

**Hệ quả thực tế:** dùng `SET` với tuỳ chọn thay cho các lệnh cũ; mọi cặp "ghi rồi đặt thời hạn" phải là một lệnh.

### 3.2 Ghi đè làm mất TTL

Đây là hành vi gây nhiều sự cố nhất của String: **`SET` không có tuỳ chọn thời hạn sẽ xoá TTL hiện có** của key.

Đã chạy thử:

```text
SET sess:1 a EX 100     → OK
SET sess:1 b            → OK
TTL sess:1              → -1      (không còn thời hạn)

SET sess:2 a EX 100     → OK
SET sess:2 b KEEPTTL    → OK
TTL sess:2              → 100     (giữ thời hạn)
```

`TTL` trả `-1` nghĩa là key tồn tại nhưng không có thời hạn; `-2` nghĩa là key không tồn tại.

Các lệnh khác **không** xoá TTL: `INCR`, `APPEND`, `SETRANGE`, `SETBIT` giữ nguyên thời hạn vì chúng sửa value tại chỗ. Lệnh `GETEX key PERSIST` xoá TTL có chủ đích; `GETEX key EX n` đặt lại TTL khi đọc.

Đây là nguyên nhân sự cố "session không bao giờ hết hạn" của ShopNow: cập nhật session bằng `SET` không kèm `KEEPTTL` (hoặc `EX`). Với Spring Data Redis, `opsForValue().set(key, value)` gửi đúng lệnh `SET key value` nên có cùng hành vi; dùng `set(key, value, Duration)` hoặc gọi thẳng lệnh với `KEEPTTL`.

**Hệ quả thực tế:** mọi lệnh ghi đè vào key có thời hạn phải kèm `EX`/`PX` (đặt lại) hoặc `KEEPTTL` (giữ nguyên); kiểm tra định kỳ số key không có TTL trong namespace lẽ ra có hạn.

### 3.3 Bộ đếm nguyên tử và giới hạn của nó

`INCR`, `INCRBY`, `DECR`, `DECRBY` coi value là số nguyên có dấu 64 bit:

- Key chưa có được coi là `0`. Đã thử: `INCR views:p1` trên key mới trả `1`, rồi `INCRBY views:p1 10` trả `11`.
- Value không phải số nguyên hợp lệ thì lỗi. Đã thử: `SET name abc` rồi `INCR name`: `ERR value is not an integer or out of range`. Chuỗi `"12.0"` cũng không phải số nguyên.
- Tràn số bị chặn. Đã thử: `SET big 9223372036854775807` rồi `INCR big`: `ERR increment or decrement would overflow`.
- **Không có cận dưới.** Đã thử: `SET stock 1`, `DECR stock` trả `0`, `DECR stock` lần nữa trả `-1`. Redis không biết "tồn kho không được âm"; đó là quy tắc nghiệp vụ, phải kiểm tra bằng Lua hoặc kiểm tra kết quả sau khi giảm (mục 4.4).

`INCRBYFLOAT` làm việc với số thực (độ chính xác long double), lưu kết quả dạng chuỗi số thập phân. Đã thử: `INCRBYFLOAT price 0.1` rồi `0.2` cho `0.3` (Redis làm tròn khi in nên không lộ sai số kiểu `0.30000000000000004`). Dù vậy, **không dùng số thực cho tiền**: lưu số nguyên đơn vị nhỏ nhất (đồng, xu) và dùng `INCRBY`.

Vì sao nguyên tử quan trọng: Redis xử lý lệnh tuần tự trên một luồng, nên `INCR` của hai client không bao giờ xen nhau; không cần khoá. Ngược lại, `GET` rồi `SET` từ ứng dụng là hai lệnh, và đó là sự cố "mất lượt xem" của ShopNow.

**Hệ quả thực tế:** bộ đếm dùng `INCR`/`INCRBY` trên số nguyên; ràng buộc nghiệp vụ (không âm, không vượt trần) kiểm tra trong cùng một bước bằng Lua hoặc bằng kết quả trả về.

### 3.4 Đọc kèm thao tác: GETDEL và GETEX

Hai lệnh (từ Redis 6.2) gộp đọc với một thao tác khác:

- **`GETDEL key`**: trả value và xoá key, nguyên tử. Đã thử: `SET otp 123456 EX 300`, `GETDEL otp` trả `123456`, `EXISTS otp` trả `0`. Hai request cùng gửi `GETDEL` thì chỉ một request nhận được mã, request kia nhận `(nil)`. Đây là cách sửa sự cố "OTP dùng hai lần".
- **`GETEX key [EX s | PX ms | EXAT | PXAT | PERSIST]`**: trả value và đổi thời hạn. Đã thử: `SET tok t EX 60`, `GETEX tok PERSIST` trả `t`, `TTL tok` thành `-1`. Dùng `GETEX key EX 1800` cho "sliding session": mỗi lần đọc gia hạn thêm 30 phút.

Với OTP cần đếm số lần nhập sai (không xoá khi sai), `GETDEL` chưa đủ: so sánh và tăng bộ đếm sai phải nằm trong một Lua script (bài [Bài toán thực tế](redis-real-world-problems), mục 4.2).

**Hệ quả thực tế:** "đọc rồi xoá" và "đọc rồi gia hạn" luôn dùng `GETDEL`/`GETEX`, không bao giờ hai lệnh rời.

### 3.5 Lệnh nhiều key: MSET, MGET, MSETNX

- `MSET k1 v1 k2 v2`: ghi nhiều key nguyên tử (không có tuỳ chọn TTL).
- `MGET k1 k2 k3`: đọc nhiều key một lượt; key không có trả `(nil)` đúng vị trí. Đã thử: `MGET a b zz` trả `1`, `2`, `(nil)`.
- `MSETNX k1 v1 k2 v2`: ghi tất cả **chỉ khi không key nào tồn tại**. Đã thử: có `a` rồi, `MSETNX a 9 c 3` trả `0` và `c` không được ghi.

`MGET` là cách giảm số vòng mạng khi cần nhiều giá trị (ví dụ giá của 50 sản phẩm trên một trang). Với Redis Cluster, các key trong một lệnh nhiều key phải cùng hash slot (bài [Redis Cluster](redis-cluster-hash-slots)); nếu không, client phải tách lệnh hoặc dùng pipelining.

`MSET` không đặt được TTL: muốn ghi nhiều key có TTL thì dùng pipelining nhiều lệnh `SET ... EX`.

**Hệ quả thực tế:** đọc nhiều key bằng `MGET` hoặc pipelining; chú ý giới hạn slot trong Cluster.

### 3.6 Encoding và bộ nhớ

Redis chọn cách lưu String tuỳ nội dung:

| Encoding | Khi nào | Ghi chú |
|---|---|---|
| `int` | Value là số nguyên vừa 64 bit | Lưu ngay trong object, không cấp chuỗi riêng |
| `embstr` | Chuỗi ngắn | Object và chuỗi cấp liền một khối |
| `raw` | Chuỗi dài hơn, hoặc chuỗi đã bị sửa | Chuỗi cấp riêng |

Đã thử trên Redis 8.2: `SET n 12345` cho `int`; chuỗi 5, 20, 30 byte cho `embstr`; 40, 44, 45 byte cho `raw`. Ngưỡng `embstr` phụ thuộc phiên bản (tài liệu cũ hay nêu 44 byte; trên 8.2 thử nghiệm cho thấy chuỗi 40 byte đã là `raw`), nên đừng thiết kế dựa vào một con số cụ thể. Sửa value tại chỗ (`APPEND`) chuyển sang `raw`: đã thử `APPEND n 6` trên `12345` (đang `int`), kết quả `123456` với encoding `raw`.

Bộ nhớ của **key** không chỉ là độ dài value. `MEMORY USAGE` trên Redis 8.2:

| Key | Value | Byte |
|---|---|---|
| `small` | `1` | 24 |
| `n` | `123456` (sau `APPEND`) | 40 |
| `str100` | chuỗi 100 byte | 144 |

Mỗi key còn tốn thêm trong bảng băm toàn cục và, nếu có TTL, trong bảng thời hạn. Đo bằng `INFO memory` khi ghi 100.000 bộ đếm dạng `SET u:{id}:pts <số>`: khoảng **4,7 MB**, tức khoảng 47 byte mỗi bộ đếm; thêm `EX 86400` cho mỗi key: khoảng **7,1 MB**. Đó là con số mà đội ShopNow ước lượng thiếu cả chục lần. Gom các bộ đếm nhỏ vào Hash giảm mạnh con số này (bài [Thiết kế key và mô hình dữ liệu](redis-key-design)).

Sơ đồ dưới đây theo hai request cùng dùng một OTP, so sánh cách `GET` rồi `DEL` với `GETDEL`.

```flow
title: Hai request dùng cùng một OTP: GET rồi DEL so với GETDEL
actors: Request A, Request B, Redis
Request A -> Redis: GET otp:901
Redis --> Request A: 123456 | Mã còn hiệu lực.
Request B -> Redis: GET otp:901 | Chen vào trước khi A kịp xoá.
Redis --> Request B: 123456
Request A -> Redis: DEL otp:901
Request B -> Redis: DEL otp:901 | Cả hai đều đăng nhập: OTP dùng hai lần.
note: Sửa bằng một lệnh nguyên tử
Request A -> Redis: GETDEL otp:901
Redis --> Request A: 123456 | Đọc và xoá trong một bước.
Request B -> Redis: GETDEL otp:901
Redis --> Request B: (nil) | Mã đã bị dùng: từ chối.
```

**Hệ quả thực tế:** ước lượng bộ nhớ theo số key nhân chi phí mỗi key (đo bằng `MEMORY USAGE` trên dữ liệu thật), không theo độ dài value.

## 4. Sử dụng trong thực tế

Mục này sửa sáu vấn đề của ShopNow ở mục 1.1. Lệnh đã chạy trên Redis 8.2; code Java dùng Spring Data Redis (`StringRedisTemplate`) trên Lettuce.

### 4.1 Session giữ TTL khi cập nhật

Bối cảnh: sửa sự cố "session không bao giờ hết hạn".

Với `redis-cli`:

```text
SET session:9f2c '{"userId":901,"lang":"vi"}' EX 1800
SET session:9f2c '{"userId":901,"lang":"en"}' KEEPTTL     # đổi ngôn ngữ, giữ thời hạn còn lại
GETEX session:9f2c EX 1800                                # mỗi request: đọc và gia hạn 30 phút
```

Với Spring Data Redis:

```java
@Service
class SessionStore {
    private static final Duration IDLE = Duration.ofMinutes(30);
    private final StringRedisTemplate redis;

    void create(String id, String json) {
        redis.opsForValue().set("session:" + id, json, IDLE);              // SET ... EX 1800
    }

    Optional<String> touch(String id) {
        return Optional.ofNullable(redis.opsForValue().getAndExpire("session:" + id, IDLE));   // GETEX ... EX
    }

    void update(String id, String json) {
        // KEEPTTL: giữ thời hạn hiện có, không làm session thành vĩnh viễn
        redis.execute((RedisCallback<Object>) c -> c.stringCommands().set(
                ("session:" + id).getBytes(StandardCharsets.UTF_8),
                json.getBytes(StandardCharsets.UTF_8),
                Expiration.keepTtl(), RedisStringCommands.SetOption.upsert()));
    }
}
```

`getAndExpire` gửi `GETEX` (Spring Data Redis 2.6 trở lên); `Expiration.keepTtl()` tạo tuỳ chọn `KEEPTTL`. Gọi `set(key, value)` không kèm thời hạn là lặp lại đúng sự cố cũ.

Kiểm tra định kỳ (job nhỏ, dùng `SCAN` chứ không `KEYS`): đếm key `session:*` có `TTL` bằng `-1`; khác 0 là có đường ghi đang làm mất TTL.

### 4.2 Đếm lượt xem không mất

Bối cảnh: sửa sự cố "đếm lượt xem bị mất".

```java
long views = redis.opsForValue().increment("views:p:" + productId);     // INCR: nguyên tử
```

Bộ đếm theo ngày có thời hạn để tự dọn:

```text
INCR views:p:1001:2026-12-05
EXPIRE views:p:1001:2026-12-05 172800 NX      # chỉ đặt TTL nếu chưa có (Redis 7.0+)
```

`EXPIRE ... NX` chỉ đặt thời hạn khi key chưa có thời hạn, nên gọi nó sau mỗi `INCR` không đẩy hạn lùi mãi. Hai lệnh này nên đi cùng nhau trong một pipeline (hoặc một Lua script) để tiết kiệm vòng mạng; nếu tiến trình chết giữa hai lệnh, key chỉ thiếu TTL tới lần `INCR` sau (khi lệnh `EXPIRE ... NX` kế tiếp chạy), không mất số đếm.

Lượt xem cuối cùng cần lưu bền thì gom về database định kỳ (bài [Bài toán thực tế](redis-real-world-problems), mục 4.4); Redis giữ số đếm nóng.

### 4.3 OTP dùng một lần

Bối cảnh: sửa sự cố "OTP dùng hai lần".

```java
boolean verifyOnce(long userId, String submitted) {
    String expected = redis.opsForValue().getAndDelete("otp:" + userId);   // GETDEL: chỉ một request nhận được
    return expected != null && MessageDigest.isEqual(
            expected.getBytes(StandardCharsets.UTF_8), submitted.getBytes(StandardCharsets.UTF_8));
}
```

Lưu ý thiết kế: `GETDEL` xoá mã ngay cả khi người dùng nhập **sai**, nên nhập sai một lần là phải xin mã mới. Nếu muốn cho thử lại vài lần, dùng Lua: so sánh, nếu đúng thì xoá, nếu sai thì tăng bộ đếm sai và xoá khi vượt ngưỡng; tất cả trong một lần chạy. So sánh bằng `MessageDigest.isEqual` để thời gian so sánh không phụ thuộc vị trí ký tự sai.

### 4.4 Tồn kho không xuống âm

Bối cảnh: sửa sự cố "tồn kho flash sale xuống âm". Hai cách, theo mức chặt:

**Cách 1: giảm rồi kiểm tra kết quả, hoàn lại nếu âm.**

```java
long left = redis.opsForValue().decrement("stock:sku-1001");
if (left < 0) {
    redis.opsForValue().increment("stock:sku-1001");     // trả lại
    throw new OutOfStockException();
}
```

Đúng về số đơn bán ra (không request nào nhận suất khi `left < 0`), nhưng giá trị có thể tạm thời âm và việc hoàn lại là lệnh thứ hai.

**Cách 2: Lua script kiểm tra và giảm trong một bước.**

```lua
-- KEYS[1] = stock:sku-1001, ARGV[1] = số lượng
local n = tonumber(redis.call('GET', KEYS[1]) or '0')
local q = tonumber(ARGV[1])
if n < q then return -1 end
return redis.call('DECRBY', KEYS[1], q)
```

```java
private static final RedisScript<Long> TAKE = RedisScript.of(new ClassPathResource("lua/take-stock.lua"), Long.class);

long left = redis.execute(TAKE, List.of("stock:sku-1001"), "1");
if (left < 0) throw new OutOfStockException();
```

Script chạy nguyên tử trên Redis, không bao giờ để giá trị âm, và hỗ trợ mua nhiều sản phẩm một lần. Đây là cách bài [Flash sale](system-design-flash-sale) dùng làm cổng tồn kho.

### 4.5 Giới hạn tần suất theo cửa sổ cố định

Bối cảnh: giới hạn mỗi IP 100 request mỗi phút ở API tìm kiếm.

```java
boolean allow(String ip) {
    String key = "rl:search:" + ip + ":" + (Instant.now().getEpochSecond() / 60);   // cửa sổ theo phút
    List<Object> r = redis.executePipelined((RedisCallback<Object>) c -> {
        byte[] k = key.getBytes(StandardCharsets.UTF_8);
        c.stringCommands().incr(k);
        c.keyCommands().expire(k, 120);                                           // dọn sau 2 phút
        return null;
    });
    return (Long) r.get(0) <= 100;
}
```

Cửa sổ cố định đơn giản và rẻ (một key mỗi IP mỗi phút) nhưng cho phép tới 200 request quanh ranh giới hai phút (100 cuối phút trước, 100 đầu phút sau). Khi cần chính xác hơn, dùng cửa sổ trượt bằng Sorted set (bài [Sorted set](redis-sorted-sets)) hoặc token bucket bằng Lua (bài [Distributed rate limiter](distributed-rate-limiter)).

### 4.6 Đo bộ nhớ trước khi triển khai

Bối cảnh: sửa sự cố "ước lượng bộ nhớ sai".

Cách đo trên môi trường thử với dữ liệu giống thật:

```bash
redis-cli INFO memory | grep '^used_memory:'          # trước
# nạp 100.000 bộ đếm theo đúng định dạng key và value thật
redis-cli INFO memory | grep '^used_memory:'          # sau
redis-cli MEMORY USAGE u:42:pts                        # một key mẫu
redis-cli OBJECT ENCODING u:42:pts                     # int / embstr / raw
```

Kết quả thử nghiệm: 100.000 key `u:{id}:pts` tốn khoảng 4,7 MB, khoảng 7,1 MB khi có TTL. Nhân lên cho 20 triệu khách hàng là gần 1 GB chỉ cho một loại bộ đếm, chưa tính replica. Con số này là lý do đổi thiết kế sang Hash gom nhóm (khoảng 0,55 MB cho cùng 100.000 giá trị, đo ở bài [Thiết kế key](redis-key-design)).


### 4.7 Kiểm chứng bằng test

Bối cảnh: giữ cho các sửa ở mục 4.1–4.4 không bị ai vô tình đảo ngược. Test tích hợp chạy với Redis thật trong Testcontainers (image `redis:8.2`), mỗi test một hành vi đã gây sự cố:

```java
@Test
void updatingSessionKeepsTtl() {
    sessions.create("t1", "{\"lang\":\"vi\"}");
    sessions.update("t1", "{\"lang\":\"en\"}");
    assertThat(redis.getExpire("session:t1")).isBetween(1700L, 1800L);      // không phải -1
}

@Test
void concurrentViewsAreNotLost() throws Exception {
    var pool = Executors.newFixedThreadPool(16);
    var tasks = IntStream.range(0, 1600).mapToObj(i -> (Callable<Long>) () ->
            redis.opsForValue().increment("views:p:1001")).toList();
    pool.invokeAll(tasks);
    assertThat(redis.opsForValue().get("views:p:1001")).isEqualTo("1600");
}

@Test
void otpCanBeUsedOnlyOnce() {
    redis.opsForValue().set("otp:901", "123456", Duration.ofMinutes(5));
    assertThat(auth.verifyOnce(901, "123456")).isTrue();
    assertThat(auth.verifyOnce(901, "123456")).isFalse();
}

@Test
void stockNeverGoesNegative() {
    redis.opsForValue().set("stock:sku-1001", "1");
    assertThat(redis.execute(TAKE, List.of("stock:sku-1001"), "1")).isEqualTo(0L);
    assertThat(redis.execute(TAKE, List.of("stock:sku-1001"), "1")).isEqualTo(-1L);   // hết hàng
    assertThat(redis.opsForValue().get("stock:sku-1001")).isEqualTo("0");            // không âm
}
```

Test đầu bắt lỗi quên `KEEPTTL`: nếu ai đó đổi `update` về `set(key, value)`, `getExpire` trả `-1` và test đỏ. Test thứ hai chỉ có ý nghĩa với Redis thật: một mock không tái hiện được tính nguyên tử. Thêm một test cho bộ nhớ nếu cần: nạp 10.000 key theo đúng định dạng thật và khẳng định `INFO memory` tăng dưới một ngưỡng, để phát hiện sớm khi ai đó đổi tên key dài ra hoặc thêm TTL cho hàng triệu key.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều đến từ việc coi String là "một cái biến" thay vì một key có thời hạn, có encoding và có giới hạn.

### 5.1 SET ghi đè làm mất TTL

- **Triệu chứng:** key lẽ ra hết hạn tồn tại mãi; bộ nhớ Redis tăng đều; `TTL` trả `-1`.
- **Nguyên nhân:** cập nhật bằng `SET key value` không kèm `EX`/`KEEPTTL` (mục 3.2).
- **Cách phát hiện:** quét `SCAN MATCH session:*` và đếm key có `TTL = -1`.
- **Cách sửa:** `KEEPTTL` hoặc đặt lại `EX`; trong Spring dùng phương thức có `Duration`.

### 5.2 Đọc–sửa–ghi bộ đếm từ ứng dụng

- **Triệu chứng:** số đếm thấp hơn thực tế, nhất là giờ cao điểm.
- **Nguyên nhân:** `GET` rồi `SET` là hai lệnh, client khác chen vào giữa (mục 3.3).
- **Cách phát hiện:** so tổng lượt đếm với log truy cập; tìm code `get(...)` rồi `set(...)` trên cùng key.
- **Cách sửa:** `INCR`/`INCRBY`; logic phức tạp hơn dùng Lua.

### 5.3 Bộ đếm tồn kho xuống âm

- **Triệu chứng:** số đơn bán ra vượt số hàng; key tồn kho có giá trị âm.
- **Nguyên nhân:** `DECR` không có cận dưới (mục 3.3).
- **Cách phát hiện:** cảnh báo khi giá trị âm; đối soát số đơn với tồn kho.
- **Cách sửa:** Lua kiểm tra rồi giảm; hoặc kiểm tra kết quả và hoàn lại.

### 5.4 INCR trên giá trị không phải số nguyên

- **Triệu chứng:** `ERR value is not an integer or out of range` sau khi một service khác ghi vào key.
- **Nguyên nhân:** value là `"12.0"`, JSON, hoặc dữ liệu serialize bằng JDK serializer (byte `\xac\xed...`) thay vì chuỗi số.
- **Cách phát hiện:** `GET` key lỗi; `OBJECT ENCODING` khác `int`.
- **Cách sửa:** quy ước key đếm chỉ ghi bằng `INCR`/`SET` số nguyên; dùng `StringRedisTemplate` hoặc serializer chuỗi (bài [Spring Data Redis](spring-data-redis-basics)).

### 5.5 SETNX rồi EXPIRE trong hai lệnh

- **Triệu chứng:** khoá không bao giờ được nhả sau khi một tiến trình bị kill; tác vụ dừng hẳn.
- **Nguyên nhân:** tiến trình chết giữa `SETNX` và `EXPIRE`, khoá không có thời hạn (mục 3.1).
- **Cách phát hiện:** key `lock:*` có `TTL = -1`.
- **Cách sửa:** `SET key token NX PX ms` trong một lệnh.

:::pitfall Lưu tiền bằng INCRBYFLOAT
`INCRBYFLOAT` làm việc với số thực dấu phẩy động; cộng dồn nhiều lần có thể sinh sai số, và mỗi client in số ra theo cách khác nhau. Tiền luôn lưu bằng số nguyên đơn vị nhỏ nhất (đồng) và dùng `INCRBY`; quy đổi khi hiển thị.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi dùng String.

**Lệnh cho những việc hay gặp:**

| Việc | Lệnh đúng | Tránh |
|---|---|---|
| Ghi có thời hạn | `SET k v EX n` | `SET` rồi `EXPIRE` |
| Ghi nếu chưa có | `SET k v NX [EX n]` | `SETNX` rồi `EXPIRE` |
| Cập nhật giữ thời hạn | `SET k v KEEPTTL` | `SET k v` |
| Đọc rồi xoá | `GETDEL` | `GET` rồi `DEL` |
| Đọc rồi gia hạn | `GETEX k EX n` | `GET` rồi `EXPIRE` |
| Đếm | `INCR`, `INCRBY` | `GET` + cộng + `SET` |
| Đếm có ràng buộc | Lua script | `DECR` không kiểm tra |
| Đọc nhiều key | `MGET` hoặc pipelining | Vòng lặp `GET` |

**String hay Hash cho object:**

| | JSON trong String | Hash |
|---|---|---|
| Đọc cả object | Một `GET` | `HGETALL` |
| Cập nhật một trường | Đọc–sửa–ghi cả object | `HSET` một trường |
| Bộ đếm theo trường | Không | `HINCRBY` |
| Lồng nhau | Có | Không (phẳng) |
| TTL | Theo key | Theo key, hoặc theo trường từ Redis 7.4 |

**Cây quyết định nhanh:**

```text
Lưu một giá trị đơn trong Redis?
├─ Số đếm                         → INCR/INCRBY; có ràng buộc (≥ 0, ≤ trần) → Lua
├─ Token / OTP / session           → SET ... EX; đọc một lần → GETDEL; trượt hạn → GETEX ... EX
│     cập nhật → KEEPTTL hoặc đặt lại EX
├─ Khoá đơn giản                   → SET ... NX PX (một lệnh)
├─ Object nhiều trường, sửa từng trường → Hash hoặc JSON, không phải String
├─ Rất nhiều giá trị nhỏ cùng nhóm → cân nhắc gom vào Hash để giảm chi phí mỗi key
└─ Tiền                            → số nguyên đơn vị nhỏ nhất, INCRBY; không INCRBYFLOAT
```

## 7. Góc phỏng vấn

Câu hỏi về String thường là câu khởi động ("Redis có những kiểu dữ liệu nào"), rồi đi sâu vào tính nguyên tử và TTL. Người phỏng vấn muốn thấy bạn biết các tuỳ chọn của `SET` và cái bẫy ghi đè.

:::interview "Làm bộ đếm lượt xem bằng Redis thế nào cho không mất lượt? Tồn kho thì sao?"
**Cấu trúc câu trả lời:**

1. Dùng `INCR`/`INCRBY`: Redis xử lý lệnh tuần tự, mỗi lệnh nguyên tử, nên không mất cập nhật; không dùng `GET` rồi `SET` từ ứng dụng.
2. Bộ đếm theo ngày: key có ngày, đặt thời hạn bằng `EXPIRE ... NX` để không đẩy hạn lùi mãi.
3. `INCR` không có cận dưới: tồn kho dùng Lua kiểm tra rồi `DECRBY` trong một bước, hoặc kiểm tra kết quả và hoàn lại.
4. Số đếm cần bền thì gom về database định kỳ.

**Điểm cộng:** `INCR` lỗi với value không phải số nguyên và chặn tràn 64 bit; tiền không dùng `INCRBYFLOAT`; chi phí bộ nhớ mỗi key (khoảng 47 byte cho bộ đếm nhỏ, hơn khi có TTL) và gom vào Hash.

**Câu trả lời bị trừ điểm:** "đọc giá trị, cộng 1, rồi ghi lại trong transaction của Spring".
:::

:::interview "Vì sao session trong Redis không bao giờ hết hạn dù lúc tạo đã đặt TTL?"
**Trả lời:** vì một đường cập nhật nào đó ghi đè session bằng `SET key value` không có tuỳ chọn thời hạn: `SET` mặc định xoá TTL hiện có, `TTL` trả `-1`. Sửa bằng `SET ... KEEPTTL` để giữ thời hạn, hoặc đặt lại `EX`; với sliding session dùng `GETEX ... EX`. `INCR`, `APPEND`, `SETRANGE` thì không xoá TTL. Kiểm tra định kỳ số key trong namespace có hạn mà `TTL = -1`.

**Câu trả lời bị trừ điểm:** "Redis bị lỗi không xoá key hết hạn".
:::

## Key takeaways

- String là byte tuỳ ý tới 512 MB; mỗi lệnh nguyên tử, còn chuỗi lệnh từ ứng dụng thì không.
- `SET` có NX, XX, GET, EX/PX và KEEPTTL; mọi cặp ghi rồi đặt hạn phải là một lệnh.
- `SET` không kèm thời hạn xoá TTL hiện có; cập nhật key có hạn bằng KEEPTTL hoặc đặt lại EX.
- `INCR` nguyên tử nhưng không có cận dưới; ràng buộc nghiệp vụ kiểm tra bằng Lua hoặc kết quả trả về.
- `GETDEL` cho token dùng một lần, `GETEX` cho gia hạn khi đọc; tiền lưu số nguyên, không dùng INCRBYFLOAT.
- Mỗi key tốn vài chục byte ngoài value; đo bằng MEMORY USAGE và gom giá trị nhỏ vào Hash khi số key lớn.
