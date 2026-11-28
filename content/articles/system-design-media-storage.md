---
id: art-system-design-media-storage
slug: system-design-media-storage
title: "Lưu trữ và phục vụ ảnh, video: object storage, CDN, xử lý bất đồng bộ và URL bất biến"
summary: "Thiết kế đường đi của file media: tải thẳng lên object storage bằng URL ký sẵn, xử lý ảnh và video bất đồng bộ thành nhiều biến thể, phục vụ qua CDN với URL bất biến, bảo vệ file riêng tư và kiểm soát chi phí."
topic: system-design
subtopic: "Nền tảng"
level: basic
readTimeMin: 31
tags: [object-storage, cdn, presigned-url, image-processing, media, cache-control]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-55, q-system-design-56]
relatedArticles: [system-design-caching, system-design-data-storage]
---

Ảnh sản phẩm chiếm phần lớn dung lượng tải về của một trang thương mại điện tử, và cũng là phần dễ làm chậm hệ thống nhất nếu đi sai đường: ảnh 8 MB từ điện thoại người bán được gửi nguyên cho điện thoại người mua, file đi qua service Java chiếm thread và băng thông, CDN trả ảnh cũ sau khi người bán đổi ảnh. Bài này thiết kế đường đi của file media từ lúc tải lên tới lúc hiển thị: lưu ở đâu, xử lý khi nào, phục vụ qua đâu, và đặt tên file thế nào để cache không bao giờ sai.

## 1. Tổng quan: hệ thống media là gì và tại sao cần thiết kế riêng

Mục này trả lời: file media khác dữ liệu thường ở đâu, các thành phần của một hệ thống media làm gì, và khi nào không cần dựng cả hệ thống này.

### 1.1 Vấn đề cần giải quyết

Ảnh sản phẩm của **ShopNow** đi theo đường đơn giản nhất: người bán tải lên service catalog, service lưu file lên đĩa (sau này là object storage) và trả URL `/images/{id}` do chính service đọc file và trả về. Khi số sản phẩm vượt 2 triệu, bốn vấn đề xuất hiện:

- **Trang danh mục nặng 25 MB.** Mỗi thẻ sản phẩm hiển thị ảnh gốc 3–8 MB chụp bằng điện thoại, trong khi thẻ chỉ rộng 300 điểm ảnh. Trên mạng 4G, trang mất hơn 10 giây mới tải xong ảnh.
- **Service catalog quá tải vì ảnh.** 80% băng thông và một nửa số thread của service dùng để đọc và gửi file ảnh, không phải để trả dữ liệu sản phẩm. Đợt sale, API sản phẩm chậm theo.
- **Đổi ảnh mà khách vẫn thấy ảnh cũ.** Sau khi thêm CDN, người bán thay ảnh bìa (cùng URL `/images/123`), CDN vẫn trả ảnh cũ suốt một ngày theo `max-age`; xoá cache CDN bằng tay cho từng ảnh vừa chậm vừa tốn phí.
- **Tải lên video 300 MB làm treo upload.** Video đi qua service, giữ một thread nhiều phút; vài người bán cùng tải là cạn thread.

### 1.2 Hệ thống media là gì

**File media** (ảnh, video, tài liệu) khác dữ liệu nghiệp vụ ở ba điểm: **lớn** (KB tới GB), **bất biến** sau khi tạo (một ảnh không bị sửa từng byte), và được **đọc rất nhiều lần** hơn ghi. Ba đặc điểm đó dẫn tới một kiến trúc riêng gồm bốn thành phần:

- **Object storage** (S3, Google Cloud Storage, MinIO): kho lưu file theo khoá, rẻ trên mỗi GB, bền rất cao. Đây là **nguồn sự thật** của file.
- **Pipeline xử lý**: từ file gốc, tạo các **biến thể** (variant) như ảnh thu nhỏ 300 px, 800 px, định dạng WebP/AVIF nhẹ hơn, video nhiều độ phân giải. Chạy **bất đồng bộ**, không trong request tải lên.
- **CDN** (content delivery network): mạng máy chủ đặt gần người dùng (edge), giữ bản sao file để trả nhanh; khi chưa có thì lấy từ **origin** (object storage).
- **Metadata trong database**: database chỉ lưu khoá object, kích thước, định dạng, trạng thái xử lý, chủ sở hữu. Không lưu byte của file.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một nhà xuất bản:

- **Object storage** là **kho bản thảo gốc**: an toàn, đầy đủ, không ai đọc trực tiếp ở đó.
- **Pipeline** là **xưởng in**: từ bản thảo, in ra bản bìa cứng, bản bỏ túi, bản điện tử cho từng nhu cầu.
- **CDN** là **mạng hiệu sách** khắp nơi: khách mua ở hiệu gần nhà, hiệu sách nhập từ kho khi hết.
- **Metadata** là **danh mục sách**: tên, mã, các ấn bản đang có, không chứa nội dung sách.

Phép so sánh đúng ở vai trò từng phần. Nó thiếu một chi tiết quan trọng: nếu nhà xuất bản sửa nội dung mà vẫn giữ nguyên mã sách, các hiệu sách sẽ tiếp tục bán bản cũ cho tới khi hết hàng. Với media cũng vậy: **đổi nội dung thì phải đổi tên file** (mục 3.4).

**Vị trí trong hệ thống.**

```text
 Người bán ──(1) xin URL──▶ Catalog API ──(2) presigned PUT──▶ Người bán ──(3) PUT file──▶ Object storage
                                 ▲                                                         │ (4) sự kiện "object mới"
                                 │ (6) cập nhật metadata: READY, các khoá biến thể         ▼
                                 └──────────────────────────────────────────────── Image worker
                                                                                   (5) tạo 300px, 800px, WebP
 Người mua ──(7) <img src="https://img.shopnow-cdn.vn/p/42/9c1f...-800.webp">──▶ CDN edge ──miss──▶ Object storage
```

### 1.3 Dùng để làm gì

- **Ảnh sản phẩm**: nhiều kích thước cho thẻ sản phẩm, trang chi tiết, phóng to.
- **Ảnh đại diện, ảnh đánh giá** do người dùng tải lên.
- **Video giới thiệu sản phẩm**: nhiều độ phân giải, phát theo đoạn (HLS/DASH) để tự đổi chất lượng theo mạng.
- **Tài liệu riêng tư**: hoá đơn PDF, giấy tờ xác minh người bán, chỉ chủ sở hữu được tải.
- **File tĩnh của web**: JavaScript, CSS, font (cùng nguyên tắc URL bất biến).

### 1.4 Vì sao chọn kiến trúc này (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Lưu trong database (`bytea`, `BLOB`) | Một chỗ, cùng transaction | Database phình, backup chậm, mỗi lần xem tốn tài nguyên DB | Gần như không bao giờ cho media |
| Đĩa của server ứng dụng | Đơn giản | Không dùng chung giữa các instance, mất khi đổi máy, không scale | Thử nghiệm một máy |
| Object storage, phục vụ qua service | File bền, dùng chung | Mọi byte đi qua service: tốn thread, băng thông | Ít lưu lượng, cần kiểm tra quyền mỗi lần |
| **Object storage + CDN + biến thể** | Nhanh gần người dùng, service không chạm byte, đúng kích thước | Nhiều thành phần; phải thiết kế tên file và quyền truy cập | Ảnh/video công khai, lưu lượng lớn |
| Dịch vụ media chuyên dụng (xử lý ảnh theo URL, video streaming) | Không tự viết pipeline | Chi phí, phụ thuộc nhà cung cấp | Đội nhỏ, nhu cầu biến đổi ảnh đa dạng |

**Khi nào không cần dựng cả hệ thống:**

- **Vài nghìn file, ít người xem**: object storage cùng một URL ký sẵn khi cần tải là đủ; không cần CDN và pipeline biến thể.
- **Tài liệu riêng tư hiếm khi được xem lại** (giấy tờ xác minh): không cache ở CDN; trả link ký sẵn ngắn hạn mỗi lần cần.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Caching trong system design](system-design-caching) (phần cache ở tầng HTTP và CDN), [Chọn kho dữ liệu](system-design-data-storage) (object storage là một loại kho). Bài upload và download trong chủ đề Spring trình bày phía code Spring của việc nhận file.

- **Mục 2**: thuật ngữ và mô hình tư duy "file bất biến, tên đổi theo nội dung".
- **Mục 3**: tải lên trực tiếp bằng URL ký sẵn, pipeline xử lý bất đồng bộ, CDN trả file thế nào, URL bất biến và cache, file riêng tư.
- **Mục 4**: luồng tải ảnh sản phẩm của ShopNow, worker tạo biến thể, đặt tên và header cache, ảnh đáp ứng theo màn hình, video, dọn file mồ côi, ước lượng chi phí.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn thiết kế được đường đi của file media sao cho service ứng dụng không chạm vào byte nào, người dùng nhận đúng kích thước, và cache không bao giờ trả file cũ.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy về tên file và cache.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Bucket / object / key** | Vùng chứa / một file / tên định danh file trong bucket | Bucket `shopnow-media`, key `p/42/9c1f.jpg` |
| **Presigned URL** | URL có chữ ký và hạn dùng, cho phép đúng một thao tác (PUT/GET) trên đúng một key | Hết hạn sau 10 phút |
| **Variant** (biến thể) | Phiên bản dẫn xuất từ file gốc | `-300.webp`, `-800.webp`, `-1600.jpg` |
| **CDN edge / origin** | Máy chủ CDN gần người dùng / nơi CDN lấy file khi chưa có | Edge Hà Nội / bucket S3 |
| **Cache hit ratio** | Tỉ lệ request CDN trả được mà không phải về origin | 98% |
| **`Cache-Control`** | Header nói ai được cache, bao lâu | `public, max-age=31536000, immutable` |
| **Content-addressed name** | Tên file chứa hash của nội dung; nội dung đổi thì tên đổi | `9c1f3a...-800.webp` |
| **Invalidation** | Yêu cầu CDN xoá bản đang giữ trước khi hết hạn | Xoá `/p/42/*` |
| **Signed URL/cookie của CDN** | Cho phép tải file riêng tư qua CDN trong thời hạn | Hoá đơn chỉ chủ đơn tải được |
| **Egress** | Dữ liệu đi ra khỏi cloud tới Internet, thường tính phí theo GB | Phần chi phí lớn nhất của media |

**Mô hình tư duy: file bất biến, tên đổi theo nội dung.**

```text
 Sai:  /images/123          ← cùng URL, nội dung đổi → mọi cache trên đường đi giữ bản cũ
 Đúng: /p/42/9c1f3a-800.webp ← URL gắn với đúng một nội dung, không bao giờ đổi
          │
          ├─ cache được "vĩnh viễn" (max-age 1 năm, immutable): không cần invalidation
          ├─ đổi ảnh = tạo file mới với tên mới + cập nhật metadata trỏ sang tên mới
          └─ file cũ vẫn còn cho tới khi được dọn: trang cũ đang mở không bị vỡ ảnh
```

Gần như mọi vấn đề cache của media đến từ việc dùng một URL cho nhiều nội dung theo thời gian. Đổi tên theo nội dung loại bỏ cả lớp vấn đề đó.

## 3. Cơ chế hoạt động

Mục này đi qua năm cơ chế: tải lên trực tiếp bằng URL ký sẵn, pipeline xử lý bất đồng bộ, CDN trả file thế nào, URL bất biến và header cache, và bảo vệ file riêng tư.

### 3.1 Tải lên trực tiếp bằng URL ký sẵn

Để service không phải nhận byte nào (vấn đề thứ hai và thứ tư của ShopNow), client tải file **thẳng** lên object storage:

1. Client gọi API: "tôi muốn tải lên một ảnh JPEG 3 MB cho sản phẩm 42".
2. API kiểm tra quyền (người bán có sở hữu sản phẩm 42), kiểm tra loại và kích thước khai báo, **sinh key** (ví dụ `uploads/42/<uuid>`), và tạo bản ghi metadata ở trạng thái `PENDING`.
3. API tạo **presigned PUT URL** cho đúng key đó, hạn 10 phút, ràng buộc `Content-Type` (và kích thước nếu storage hỗ trợ điều kiện kích thước, ví dụ presigned POST policy của S3 có `content-length-range`).
4. Client `PUT` file lên URL đó. Object storage kiểm tra chữ ký và hạn; sai thì từ chối.
5. Khi object được tạo, storage phát **sự kiện** (S3 Event Notifications tới SQS/SNS/EventBridge, hoặc tương đương), hoặc client gọi API "đã tải xong".
6. Pipeline xử lý bắt đầu (mục 3.2).

Chữ ký được tính bằng khoá bí mật của service, nên client không bao giờ có khoá truy cập storage. URL chỉ mở được đúng một thao tác trên đúng một key, trong thời gian ngắn.

**Hệ quả thực tế:** service chỉ tạo URL và cập nhật metadata, tốn vài mili giây; video 300 MB đi thẳng từ client tới storage. Đổi lại, file đã nằm trong storage trước khi được kiểm tra, nên **mọi kiểm tra nội dung phải làm ở pipeline**, và file chưa qua kiểm tra không bao giờ được phục vụ công khai.

### 3.2 Pipeline xử lý bất đồng bộ

Sơ đồ dưới đây theo một ảnh sản phẩm từ lúc người bán tải xong tới lúc hiển thị cho người mua.

```flow
title: Pipeline xử lý ảnh sản phẩm
actors: Object storage, Image worker, Catalog DB, CDN
Object storage -> Image worker: sự kiện ObjectCreated uploads/42/7f3a | Qua hàng đợi (SQS hoặc tương đương), có thử lại.
Image worker -> Object storage: GET file gốc
Image worker -> Image worker: kiểm tra: magic bytes, kích thước điểm ảnh, giải mã được | Ảnh hỏng hoặc quá lớn: đánh dấu REJECTED.
Image worker -> Image worker: xoay theo EXIF, xoá metadata, tính hash nội dung 9c1f
Image worker -> Image worker: tạo biến thể 300, 800, 1600 px (WebP và JPEG) | Giải mã một lần, thu nhỏ dần từ bản lớn.
Image worker -> Object storage: PUT p/42/9c1f-300.webp ... (Cache-Control: immutable)
Image worker -> Catalog DB: ảnh 42/7f3a: READY, hash 9c1f, danh sách biến thể | Chỉ lúc này ảnh mới được gắn vào sản phẩm.
note: Người mua mở trang: HTML trỏ tới https://img.shopnow-cdn.vn/p/42/9c1f-800.webp
CDN -> Object storage: miss lần đầu: GET p/42/9c1f-800.webp
Object storage --> CDN: file + Cache-Control | CDN giữ bản sao; các lần sau trả từ edge.
```

Các bước của worker:

1. **Nhận sự kiện** qua hàng đợi (không xử lý trong callback đồng bộ), để lỗi tạm thời được thử lại và nhiều worker chia tải.
2. **Kiểm tra** nội dung thật: định dạng theo magic bytes, kích thước điểm ảnh tối đa (chống "decompression bomb": file nén vài MB giải mã ra hàng GB), giải mã thành công.
3. **Chuẩn hoá**: xoay ảnh theo thông tin EXIF rồi **xoá EXIF** (có thể chứa toạ độ GPS nơi chụp), đưa về hệ màu chuẩn (sRGB).
4. **Tính hash** của nội dung đã chuẩn hoá: dùng làm tên file (mục 3.4) và để phát hiện ảnh trùng.
5. **Tạo biến thể** theo danh sách kích thước cố định, ghi lên storage với header cache dài.
6. **Cập nhật metadata** thành `READY`; ứng dụng chỉ hiển thị ảnh `READY`.
7. Lỗi vĩnh viễn (file không phải ảnh): `REJECTED`, báo cho người bán. Lỗi tạm thời: để hàng đợi giao lại.

Worker phải **idempotent**: hàng đợi có thể giao một sự kiện hai lần; tạo lại các biến thể cùng tên từ cùng nội dung cho cùng kết quả, cập nhật metadata theo `(image_id)` không tạo bản ghi trùng.

**Hệ quả thực tế:** tải lên trả lời ngay, xử lý chạy nền và mở rộng bằng cách thêm worker; danh sách kích thước biến thể cố định để cache hiệu quả (không cho client yêu cầu kích thước tuỳ ý theo từng pixel).

### 3.3 CDN trả file thế nào

Khi trình duyệt yêu cầu `https://img.shopnow-cdn.vn/p/42/9c1f-800.webp`:

1. DNS trả về địa chỉ của **edge gần người dùng** (ví dụ edge ở Hà Nội).
2. Edge tra cache theo **cache key** (mặc định là URL, có thể gồm cả một số header hoặc query string).
3. **Hit**: trả ngay từ edge, vài mili giây tới vài chục mili giây.
4. **Miss**: edge (hoặc một tầng cache trung gian của CDN) gửi request tới **origin** (bucket object storage), nhận file kèm header `Cache-Control`, lưu lại theo thời hạn đó, rồi trả cho người dùng.
5. Các người dùng khác ở gần edge đó nhận bản đã cache.

Ba yếu tố quyết định tỉ lệ hit:

- **Số URL khác nhau cho cùng một nội dung.** Thêm query string ngẫu nhiên (`?t=1700000000`) hay để kích thước tuỳ ý (`?w=317`) làm mỗi URL thành một mục cache riêng, tỉ lệ hit giảm mạnh.
- **Thời hạn cache.** File có `max-age` ngắn bị edge hỏi lại origin thường xuyên.
- **Độ phổ biến.** Ảnh của sản phẩm hiếm người xem có thể bị edge loại khỏi cache; một tầng cache trung gian (origin shield) giảm số lần về origin trong trường hợp đó.

**Hệ quả thực tế:** CDN chỉ hiệu quả khi mỗi nội dung có **một** URL ổn định với thời hạn cache dài; tỉ lệ hit trên 95% với ảnh sản phẩm là mức có thể đạt được.

### 3.4 URL bất biến và header cache

Vấn đề thứ ba của ShopNow (đổi ảnh mà khách vẫn thấy ảnh cũ) xảy ra vì URL `/images/123` giữ nguyên trong khi nội dung đổi, và mọi tầng cache (CDN, trình duyệt, proxy của nhà mạng) đều đúng khi giữ bản cũ theo `max-age`.

Cách giải quyết là **URL bất biến**:

1. Tên file chứa hash của nội dung (`9c1f3a-800.webp`) hoặc một phiên bản tăng dần (`v3-800.webp`).
2. File được ghi **một lần**, không bao giờ ghi đè cùng key.
3. Header khi ghi lên storage (và được CDN chuyển tiếp):

```text
Cache-Control: public, max-age=31536000, immutable
```

`max-age=31536000` là một năm; `immutable` báo trình duyệt không cần hỏi lại kể cả khi người dùng bấm tải lại trang.

4. Đổi ảnh: pipeline tạo file mới với hash mới; metadata trỏ sang tên mới; trang sản phẩm render URL mới. URL cũ không còn được trang nào dùng, tự hết hạn trong cache.

So sánh hai cách đổi ảnh:

| | Ghi đè cùng URL + invalidation | URL bất biến |
|---|---|---|
| Thời điểm khách thấy ảnh mới | Sau khi invalidation lan khắp edge (vài giây tới vài phút); trình duyệt có thể vẫn giữ bản cũ | Ngay khi trang render URL mới |
| Chi phí | Invalidation thường tính phí hoặc giới hạn số lượng | Không |
| Trang cũ đang mở | Ảnh có thể đổi giữa chừng | Không đổi, vẫn đúng |
| Cache | Phải để `max-age` ngắn để giảm rủi ro | Cache một năm |

Invalidation vẫn cần trong trường hợp **khẩn cấp**: một ảnh vi phạm phải gỡ ngay. Khi đó xoá file trên origin và gửi yêu cầu invalidation cho đúng URL đó.

**Hệ quả thực tế:** HTML và API (thay đổi thường xuyên) có cache ngắn hoặc không cache; mọi file media và file tĩnh có tên theo nội dung và cache một năm.

### 3.5 File riêng tư

Hoá đơn PDF, giấy tờ xác minh người bán không được ai đoán URL rồi tải về. Bucket chứa chúng **không công khai**, và có ba cách cấp quyền:

1. **Presigned GET URL ngắn hạn**: service kiểm tra quyền rồi trả URL có hạn vài phút (hoặc redirect 302 tới đó). Đơn giản, file đi thẳng từ storage.
2. **Signed URL hoặc signed cookie của CDN**: CDN kiểm tra chữ ký trước khi trả file từ cache. Dùng khi file riêng tư nhưng được xem nhiều (khoá học video chỉ dành cho người đã mua).
3. **Đi qua service**: service kiểm tra quyền mỗi lần, đọc từ storage và trả về. Chậm nhất, chỉ dùng khi cần kiểm soát từng byte (đánh dấu nước, ghi log chi tiết).

Với cách 1 và 2, URL có thể bị chia sẻ trong thời gian còn hạn; chọn thời hạn ngắn theo rủi ro, và không cache công khai file riêng tư (`Cache-Control: private` hoặc không cache ở CDN).

**Hệ quả thực tế:** tách bucket công khai (ảnh sản phẩm qua CDN) và bucket riêng tư (tài liệu, chỉ qua URL ký sẵn); không bao giờ đặt file riêng tư vào đường phục vụ công khai chỉ vì "URL khó đoán".

## 4. Sử dụng trong thực tế

Mục này dựng lại đường đi ảnh sản phẩm của ShopNow theo kiến trúc ở mục 3. Code dùng Java 21, Spring Boot 3.x, AWS SDK for Java v2 (cùng API dùng được với MinIO và storage tương thích S3); xử lý ảnh minh hoạ bằng `javax.imageio` của JDK.

### 4.1 Metadata của ảnh

Bối cảnh: database chỉ lưu thông tin về ảnh, không lưu byte.

```sql
CREATE TABLE product_images (
    id            uuid PRIMARY KEY,
    product_id    bigint NOT NULL REFERENCES products(id),
    status        varchar(20) NOT NULL,          -- PENDING, READY, REJECTED
    upload_key    varchar(300) NOT NULL,         -- uploads/42/<uuid>, bucket riêng tư
    content_hash  varchar(64),                   -- hash nội dung sau chuẩn hoá
    width_px      int,
    height_px     int,
    variants      jsonb,                         -- {"300":"p/42/9c1f-300.webp", "800":"...", ...}
    reject_reason text,
    position      int NOT NULL DEFAULT 0,        -- thứ tự hiển thị
    created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ON product_images (product_id, position) WHERE status = 'READY';
```

Hai bucket: `shopnow-uploads` (riêng tư, chứa file gốc chưa kiểm tra, có lifecycle xoá sau 7 ngày) và `shopnow-media` (CDN đọc được, chỉ chứa biến thể đã kiểm tra).

### 4.2 API cấp URL tải lên

Bối cảnh: vấn đề thứ tư. Người bán xin URL rồi tải thẳng lên storage.

```java
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

@RestController
class ImageUploadController {
    private static final Set<String> ALLOWED = Set.of("image/jpeg", "image/png", "image/webp");
    private static final long MAX_BYTES = 15L * 1024 * 1024;
    private final S3Presigner presigner;
    private final ProductImageRepository images;
    private final ProductAccess access;

    record UploadRequest(String contentType, long sizeBytes) {}
    record UploadTicket(UUID imageId, String uploadUrl, long expiresInSeconds) {}

    @PostMapping("/seller/products/{productId}/images")
    UploadTicket requestUpload(@PathVariable long productId, @RequestBody UploadRequest req,
                               @AuthenticationPrincipal SellerUser seller) {
        access.requireOwner(seller, productId);                              // chỉ chủ sản phẩm
        if (!ALLOWED.contains(req.contentType()) || req.sizeBytes() > MAX_BYTES) {
            throw new InvalidUploadException("Chỉ nhận JPEG/PNG/WebP tối đa 15 MB");
        }
        UUID id = UUID.randomUUID();
        String key = "uploads/" + productId + "/" + id;                    // server sinh key
        images.createPending(id, productId, key);

        var put = PutObjectRequest.builder().bucket("shopnow-uploads").key(key)
                .contentType(req.contentType()).build();
        var presigned = presigner.presignPutObject(PutObjectPresignRequest.builder()
                .signatureDuration(Duration.ofMinutes(10))
                .putObjectRequest(put).build());
        return new UploadTicket(id, presigned.url().toString(), 600);
    }
}
```

Các quyết định:

- **Kiểm tra khai báo ở API** (loại, kích thước) chỉ để từ chối sớm; client có thể nói dối, nên worker vẫn kiểm tra nội dung thật.
- **Key do server sinh**, chứa `productId` để dễ dọn và phân quyền; không dùng tên file của client.
- **`contentType` được ký vào URL**: client phải gửi đúng header đó, nếu không chữ ký không khớp.
- **Bucket upload riêng tư** với lifecycle xoá file sau 7 ngày: file tải lên nhưng không bao giờ được xử lý (người bán bỏ dở) tự biến mất.

Giới hạn kích thước chặt ở phía storage cần presigned POST với policy `content-length-range` (S3 hỗ trợ), vì presigned PUT không ràng buộc kích thước; nếu không, worker phải kiểm tra kích thước object và từ chối file quá lớn.

### 4.3 Worker tạo biến thể

Bối cảnh: vấn đề thứ nhất. Từ file gốc, tạo các biến thể theo danh sách cố định và tên theo nội dung.

```java
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.imageio.ImageIO;

class ImageVariantWorker {
    private static final int[] WIDTHS = {300, 800, 1600};            // danh sách cố định
    private static final int MAX_PIXELS = 40_000_000;               // ~ 6.300 × 6.300

    void process(UUID imageId) throws Exception {
        ProductImage img = images.find(imageId);
        if (img.status() != Status.PENDING) return;                    // đã xử lý: idempotent

        BufferedImage source;
        try (var in = storage.read("shopnow-uploads", img.uploadKey())) {
            source = ImageIO.read(in);                                 // null nếu không phải ảnh đọc được
        }
        if (source == null || (long) source.getWidth() * source.getHeight() > MAX_PIXELS) {
            images.reject(imageId, "Không phải ảnh hợp lệ hoặc quá lớn");
            return;
        }

        byte[] normalized = encodeJpeg(source, 0.92f);                // ghi lại: bỏ EXIF và dữ liệu lạ
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(normalized)).substring(0, 16);

        Map<String, String> variants = new LinkedHashMap<>();
        for (int w : WIDTHS) {
            if (w > source.getWidth()) continue;                       // không phóng to ảnh nhỏ
            BufferedImage resized = resize(source, w);
            String key = "p/%d/%s-%d.jpg".formatted(img.productId(), hash, w);
            storage.putPublic("shopnow-media", key, encodeJpeg(resized, 0.85f),
                    "image/jpeg", "public, max-age=31536000, immutable");
            variants.put(String.valueOf(w), key);
        }
        images.markReady(imageId, hash, source.getWidth(), source.getHeight(), variants);
    }

    private static BufferedImage resize(BufferedImage src, int width) {
        int height = (int) Math.round(src.getHeight() * (width / (double) src.getWidth()));
        BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src, 0, 0, width, height, null);
        g.dispose();
        return out;
    }
}
```

Các quyết định:

- **Kiểm tra số điểm ảnh trước khi xử lý tiếp**: chặn ảnh khổng lồ làm hết bộ nhớ worker. Lưu ý `ImageIO.read` đã giải mã toàn bộ ảnh; với ảnh từ người dùng, đọc kích thước từ header trước bằng `ImageReader.getWidth(0)`/`getHeight(0)` để từ chối **trước** khi giải mã.
- **Ghi lại ảnh thay vì sao chép file gốc**: metadata EXIF và mọi dữ liệu lạ chèn trong file bị bỏ.
- **Hash 16 ký tự hex đầu** của SHA-256 trên nội dung chuẩn hoá: đủ để tên không trùng giữa các nội dung trong phạm vi một sản phẩm.
- **Không phóng to**: ảnh gốc 600 px không có biến thể 800 và 1600.

`javax.imageio` của JDK không xoay ảnh theo EXIF và không ghi WebP/AVIF; hệ thống thật thường dùng thư viện xử lý ảnh chuyên dụng (libvips qua binding, hoặc dịch vụ của cloud) để nhanh hơn, ít bộ nhớ hơn và hỗ trợ định dạng hiện đại. Kiến trúc không đổi: worker nhận sự kiện, kiểm tra, tạo biến thể theo danh sách, ghi với tên theo nội dung.

### 4.4 Hiển thị đúng kích thước theo màn hình

Bối cảnh: tiếp vấn đề thứ nhất. Trang danh mục cần ảnh nhỏ, trang chi tiết cần ảnh lớn, màn hình độ phân giải cao cần gấp đôi.

API sản phẩm trả danh sách biến thể; web dùng `srcset` để trình duyệt tự chọn:

```json
{
  "images": [{
    "alt": "Áo khoác nam màu đen",
    "variants": {
      "300":  "https://img.shopnow-cdn.vn/p/42/9c1f3a7b2e4d8c01-300.jpg",
      "800":  "https://img.shopnow-cdn.vn/p/42/9c1f3a7b2e4d8c01-800.jpg",
      "1600": "https://img.shopnow-cdn.vn/p/42/9c1f3a7b2e4d8c01-1600.jpg"
    },
    "width": 2400, "height": 3200
  }]
}
```

```text
<img src="https://img.shopnow-cdn.vn/p/42/9c1f3a7b2e4d8c01-800.jpg"
     srcset="...-300.jpg 300w, ...-800.jpg 800w, ...-1600.jpg 1600w"
     sizes="(max-width: 600px) 50vw, 300px"
     width="300" height="400" loading="lazy" alt="Áo khoác nam màu đen">
```

Trình duyệt biết độ rộng hiển thị (`sizes`) và mật độ điểm ảnh của màn hình, nên tự chọn biến thể nhỏ nhất đủ nét. `width`/`height` giúp trang không bị nhảy bố cục khi ảnh tải xong; `loading="lazy"` hoãn tải ảnh nằm ngoài màn hình.

Kết quả ước tính cho trang danh mục 24 sản phẩm (số liệu minh hoạ): từ 24 × 4 MB ≈ 96 MB ảnh gốc xuống 24 × khoảng 40 KB ≈ 1 MB với biến thể 300 px JPEG; WebP hoặc AVIF còn nhỏ hơn đáng kể.

### 4.5 Video: chia đoạn và nhiều độ phân giải

Bối cảnh: video giới thiệu sản phẩm, xem trên mạng di động không ổn định.

Video dùng cùng kiến trúc (tải thẳng lên, xử lý nền, phục vụ qua CDN), nhưng bước xử lý là **chuyển mã** (transcode) thành nhiều độ phân giải và chia thành các **đoạn** ngắn theo chuẩn HLS (hoặc DASH):

```text
p/42/video/a81c/master.m3u8          ← danh sách các chất lượng
p/42/video/a81c/720p/index.m3u8      ← danh sách đoạn của bản 720p
p/42/video/a81c/720p/seg-00001.ts    ← mỗi đoạn vài giây
p/42/video/a81c/360p/...
```

Trình phát tải file danh sách, đo tốc độ mạng, và chọn chất lượng phù hợp cho từng đoạn: mạng yếu thì tự xuống 360p thay vì dừng để tải. Mỗi đoạn là một file nhỏ, bất biến, nên CDN cache tốt. Chuyển mã tốn CPU hơn xử lý ảnh nhiều lần; thường dùng dịch vụ chuyển mã của cloud hoặc một cụm worker riêng chạy ffmpeg, kích thước cụm theo hàng đợi việc.

### 4.6 Dọn file mồ côi và theo dõi

Bối cảnh: theo thời gian, storage tích luỹ file không còn ai dùng: biến thể của ảnh đã bị thay, ảnh của sản phẩm đã xoá, file tải lên dở dang.

Ba cơ chế dọn dẹp:

1. **Lifecycle rule** của bucket upload: xoá object sau 7 ngày (file gốc chỉ cần tới khi xử lý xong; nếu cần giữ để xử lý lại, chuyển sang lớp lưu trữ rẻ thay vì giữ ở lớp chuẩn).
2. **Xoá có độ trễ** khi ảnh bị thay hoặc sản phẩm bị xoá: đánh dấu biến thể cũ "chờ xoá", một job xoá sau 30 ngày. Độ trễ để các trang và email cũ còn trỏ tới URL cũ không vỡ ảnh ngay, và để khôi phục được nếu xoá nhầm.
3. **Đối soát định kỳ**: liệt kê key trong bucket media, so với danh sách biến thể trong database, xoá key không ai tham chiếu (cẩn thận với file vừa được tạo nhưng metadata chưa kịp cập nhật: chỉ xoá file cũ hơn vài ngày).

Chỉ số nên theo dõi:

| Chỉ số | Ý nghĩa |
|---|---|
| Cache hit ratio của CDN | Thấp: URL không ổn định, `max-age` ngắn, hoặc kích thước tuỳ ý |
| Băng thông origin (egress từ storage) | Tăng bất thường: CDN không cache được, hoặc bị hotlink |
| Độ trễ pipeline (từ tải lên tới `READY`) | Worker không theo kịp |
| Tỉ lệ `REJECTED` | Tấn công, hoặc kiểm tra quá chặt |
| Dung lượng theo bucket và lớp lưu trữ | Chi phí, hiệu quả dọn dẹp |

**Ước lượng chi phí** (số liệu minh hoạ, giá thay đổi theo nhà cung cấp): 2 triệu sản phẩm × 5 ảnh × 4 biến thể × trung bình 80 KB ≈ 3,2 TB lưu trữ. Phần lớn chi phí media thường nằm ở **băng thông ra Internet**, không phải lưu trữ; tỉ lệ hit CDN cao và ảnh đúng kích thước là hai cách giảm chi phí hiệu quả nhất.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây làm hệ thống media chậm, tốn tiền, hoặc phục vụ nội dung không an toàn.

### 5.1 Ghi đè cùng URL khi đổi nội dung

- **Triệu chứng:** người bán đổi ảnh nhưng khách vẫn thấy ảnh cũ nhiều giờ; một số khách thấy ảnh mới, số khác thấy ảnh cũ.
- **Nguyên nhân:** cùng URL cho nội dung khác nhau theo thời gian; CDN, trình duyệt giữ bản cũ theo `max-age` (mục 3.4).
- **Cách phát hiện:** so sánh header `ETag`/`Last-Modified` giữa các edge; khiếu nại "đổi ảnh không ăn".
- **Cách sửa:** tên file theo nội dung hoặc phiên bản; ghi một lần, không ghi đè; cache một năm với `immutable`.

### 5.2 Phục vụ ảnh gốc cho mọi màn hình

- **Triệu chứng:** trang nặng hàng chục MB; điểm hiệu năng web thấp; chi phí băng thông cao.
- **Nguyên nhân:** không có biến thể; hoặc có nhưng giao diện luôn dùng bản lớn nhất.
- **Cách phát hiện:** công cụ đo hiệu năng web (Lighthouse) báo ảnh quá lớn so với kích thước hiển thị; kích thước trung bình mỗi ảnh tải về.
- **Cách sửa:** danh sách biến thể cố định, `srcset`/`sizes`, định dạng hiện đại, lazy loading.

### 5.3 Phục vụ file chưa kiểm tra

- **Triệu chứng:** file HTML, SVG chứa script, hoặc ảnh vi phạm được hiển thị trên domain của hệ thống; người dùng bị lộ vị trí qua EXIF.
- **Nguyên nhân:** file tải thẳng lên bucket công khai, được dùng trước khi pipeline kiểm tra (mục 3.1).
- **Cách phát hiện:** kiểm tra bucket công khai có file không theo quy ước tên của pipeline; test tải lên file giả dạng ảnh.
- **Cách sửa:** tải lên vào bucket riêng tư; chỉ worker ghi vào bucket công khai sau khi kiểm tra và ghi lại ảnh; phục vụ từ domain riêng.

### 5.4 Cho client yêu cầu kích thước tuỳ ý

- **Triệu chứng:** tỉ lệ hit CDN thấp; worker resize theo yêu cầu quá tải; ai đó gửi hàng triệu request với `?w=1`, `?w=2`... làm tốn CPU.
- **Nguyên nhân:** dịch vụ resize theo tham số URL không giới hạn.
- **Cách phát hiện:** số URL khác nhau cho cùng một ảnh; tải CPU của dịch vụ resize theo tham số.
- **Cách sửa:** chỉ cho phép danh sách kích thước cố định; nếu dùng resize theo yêu cầu, ký URL hoặc làm tròn về kích thước gần nhất trong danh sách.

:::pitfall Xử lý ảnh trong request tải lên
Resize ảnh ngay trong request upload làm request chậm theo kích thước ảnh, giữ thread và bộ nhớ của service API, và mất việc nếu pod khởi động lại giữa chừng. Đưa xử lý ra worker nhận sự kiện qua hàng đợi; request tải lên chỉ trả về id ảnh ở trạng thái `PENDING`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn cho từng phần của hệ thống media.

**Cách tải lên:**

| Cách | Service chạm byte | Kích thước phù hợp | Kiểm tra nội dung |
|---|---|---|---|
| Qua service (multipart) | Có | Tới vài chục MB | Ngay trong request được |
| Presigned PUT/POST thẳng lên storage | Không | Rất lớn (multipart upload của storage cho file GB) | Ở pipeline sau khi tải |

**Cách tạo biến thể:**

| Cách | Ưu | Nhược |
|---|---|---|
| Tạo sẵn khi tải lên (pipeline) | Phục vụ nhanh, chi phí xử lý một lần | Thêm kích thước mới phải xử lý lại toàn bộ |
| Tạo khi có yêu cầu đầu tiên, rồi cache | Linh hoạt, không tạo thứ không dùng | Request đầu chậm; cần giới hạn tham số |
| Dịch vụ xử lý ảnh của cloud/CDN | Không tự vận hành | Chi phí, phụ thuộc nhà cung cấp |

**Cách đổi nội dung trên CDN:**

| Cách | Khi nào |
|---|---|
| URL bất biến theo nội dung | Mặc định cho mọi media và file tĩnh |
| Invalidation | Gỡ khẩn cấp nội dung vi phạm |
| `max-age` ngắn | Nội dung buộc phải giữ URL cố định (hiếm) |

**Cây quyết định nhanh:**

```text
File này là gì?
├─ Media công khai (ảnh sản phẩm, video)
│   → tải thẳng lên bucket riêng tư bằng presigned URL
│   → worker kiểm tra, chuẩn hoá, tạo biến thể cố định, tên theo hash
│   → ghi vào bucket công khai, Cache-Control 1 năm immutable, phục vụ qua CDN domain riêng
├─ Tài liệu riêng tư (hoá đơn, giấy tờ)
│   → bucket riêng tư; kiểm tra quyền rồi trả presigned GET ngắn hạn (hoặc signed URL CDN)
└─ Ít file, ít người xem
    → object storage + presigned URL là đủ, chưa cần CDN và pipeline
Luôn: database chỉ giữ metadata; lifecycle và xoá có độ trễ cho file mồ côi
```

## 7. Góc phỏng vấn

Hệ thống media xuất hiện trong nhiều bài system design (Instagram, YouTube, thương mại điện tử). Người phỏng vấn muốn thấy bạn tách đường đi của byte khỏi service ứng dụng và hiểu cache.

:::interview "Thiết kế hệ thống tải lên và hiển thị ảnh sản phẩm cho hàng triệu sản phẩm."
**Cấu trúc câu trả lời:**

1. Tải lên: API kiểm tra quyền, sinh key, tạo metadata `PENDING`, trả presigned URL; client tải thẳng lên bucket riêng tư.
2. Xử lý: sự kiện object mới vào hàng đợi; worker kiểm tra nội dung thật, xoá EXIF, tạo biến thể theo danh sách cố định, đặt tên theo hash nội dung, ghi vào bucket công khai, cập nhật metadata `READY`.
3. Phục vụ: CDN trước bucket công khai, `Cache-Control: public, max-age=31536000, immutable`; web dùng `srcset` chọn biến thể.
4. Đổi ảnh: tạo file mới tên mới, metadata trỏ sang; không ghi đè, không cần invalidation.
5. Dọn dẹp: lifecycle cho bucket upload, xoá có độ trễ cho biến thể cũ.

**Điểm cộng:** ước lượng dung lượng và băng thông; nêu chi phí egress là phần lớn; file riêng tư dùng presigned GET hoặc signed URL của CDN.

**Câu trả lời bị trừ điểm:** lưu ảnh trong database, hoặc cho service đọc và trả mọi file.
:::

:::interview "Người bán đổi ảnh nhưng khách vẫn thấy ảnh cũ. Vì sao và sửa thế nào?"
**Trả lời:** URL giữ nguyên trong khi nội dung đổi, nên CDN và trình duyệt đúng khi giữ bản cũ theo `max-age`. Invalidation giải quyết một phần (chậm, tốn phí, trình duyệt vẫn có thể giữ bản cũ). Cách đúng là URL bất biến: tên file chứa hash nội dung, đổi ảnh tạo file mới, trang render URL mới; file media cache một năm với `immutable`, HTML/API cache ngắn.

**Câu trả lời bị trừ điểm:** "đặt `max-age=0` cho ảnh" (mất toàn bộ lợi ích của CDN).
:::

## Key takeaways

- File media lớn, bất biến, đọc nhiều: lưu ở object storage, database chỉ giữ metadata, phục vụ qua CDN.
- Client tải thẳng lên bucket riêng tư bằng presigned URL; service không chạm byte nào.
- Worker kiểm tra nội dung thật, xoá EXIF, tạo biến thể theo danh sách cố định; chỉ file đã kiểm tra mới công khai.
- Tên file theo hash nội dung, ghi một lần, cache một năm `immutable`; đổi ảnh là tạo tên mới, không invalidation.
- File riêng tư dùng presigned GET ngắn hạn hoặc signed URL của CDN; dọn file mồ côi bằng lifecycle và xoá có độ trễ.
