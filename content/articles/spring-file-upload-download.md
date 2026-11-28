---
id: art-spring-file-upload-download
slug: spring-file-upload-download
title: "Upload và download file trong Spring MVC: multipart, giới hạn kích thước, tên file tiếng Việt và stream"
summary: "Multipart được Tomcat và Spring xử lý thế nào, giới hạn kích thước và lỗi 413, kiểm tra file an toàn, trả file có tên tiếng Việt và Range, stream file lớn, upload thẳng lên object storage."
topic: spring
subtopic: "Spring MVC"
level: basic
readTimeMin: 34
tags: [multipart, file-upload, download, content-disposition, range-request, streaming]
updatedAt: 2026-11-28
relatedQuestions: [q-spring-61, q-spring-62]
relatedArticles: [spring-mvc-rest-basics, spring-boot-basics]
---

Người bán tải ảnh sản phẩm lên, khách tải hoá đơn PDF về, kế toán tải file CSV báo cáo: gần như mọi hệ thống thương mại điện tử đều phải nhận và trả file qua HTTP. Code tối thiểu để làm việc này trong Spring chỉ vài dòng, nhưng vài dòng đó dễ gây ra sự cố thật: một file 200 MB làm hết bộ nhớ, tên file "Báo cáo tháng 11.csv" thành chuỗi ký tự lạ trên máy kế toán, hoặc một file `.jpg` thực chất là trang HTML chứa mã độc. Bài này giải thích upload và download đi qua những tầng nào trong Spring Boot và cách làm cho đúng.

## 1. Tổng quan: upload và download file trong Spring là gì và tại sao cần làm đúng

Mục này trả lời: file đi qua HTTP thế nào, Spring hỗ trợ những gì, và khi nào không nên để file đi qua ứng dụng của bạn.

### 1.1 Vấn đề cần giải quyết

Ba sự cố trong một quý ở **ShopNow**:

- **Upload ảnh làm treo service.** Code cũ đọc cả file vào `byte[]` bằng `file.getBytes()` rồi mới xử lý. Một đợt người bán tải video quảng cáo (khoảng 150 MB mỗi file) qua nhầm API ảnh: 6 request đồng thời là gần 1 GB heap, pod bị `OutOfMemoryError` và khởi động lại, mọi request khác trên pod đó thất bại.
- **Tên file hoá đơn bị lỗi.** Khách tải "Hóa đơn ShopNow 11-2026.pdf", trình duyệt lưu thành `download` hoặc `H_a___n_ShopNow.pdf` tuỳ trình duyệt, vì header `Content-Disposition` được ghép tay với tên tiếng Việt.
- **File giả mạo.** Một tài khoản người bán tải lên file tên `banner.jpg`, header `Content-Type: image/jpeg`, nhưng nội dung là một trang HTML. Trang được phục vụ lại từ domain của ShopNow, trình duyệt của khách chạy mã trong đó.

Cả ba đều đến từ việc coi file như một chuỗi byte bình thường, không để ý tới **kích thước**, **cách mã hoá tên file** và **độ tin cậy của thông tin client gửi lên**.

### 1.2 Upload và download trong Spring là gì

**Upload** trong web dùng request `multipart/form-data`: một request HTTP có thân gồm nhiều **phần** (part), mỗi phần có header riêng (tên trường, tên file, kiểu nội dung) và dữ liệu riêng, ngăn cách nhau bằng một chuỗi **boundary**. Một form có ô "tên sản phẩm" và ô "ảnh" gửi lên một request hai phần.

Trong Spring Boot, phần việc chia như sau:

- **Tomcat** (servlet container) đọc thân request, tách các part, và ghi dữ liệu file ra **file tạm trên đĩa** (hoặc giữ trong bộ nhớ nếu nhỏ hơn một ngưỡng).
- **Spring MVC** bọc mỗi part file thành một object **`MultipartFile`** và đưa vào tham số controller. `MultipartFile` không phải là nội dung file trong bộ nhớ, mà là **tay cầm** trỏ tới file tạm.

**Download** là chiều ngược lại: controller trả về một **`Resource`** (file trên đĩa, dữ liệu trong classpath, luồng byte) kèm các header nói cho trình duyệt biết đây là file gì (`Content-Type`), có tên gì và nên lưu hay mở (`Content-Disposition`), dài bao nhiêu (`Content-Length`).

**Một hình ảnh để dễ nhớ.** Upload multipart giống gửi một thùng hàng qua bưu điện có nhiều gói nhỏ bên trong, mỗi gói dán nhãn "gói này là gì". Nhân viên bưu điện (Tomcat) mở thùng, cất từng gói vào kho tạm, rồi đưa cho bạn **phiếu nhận hàng** (`MultipartFile`), không phải bê cả gói vào tận bàn làm việc. Bạn quyết định chuyển gói đi đâu, và kho tạm được dọn khi ngày làm việc kết thúc (request kết thúc).

Phép so sánh đúng ở chỗ "phiếu nhận, không phải món hàng" và "nhãn do người gửi tự dán". Điểm thứ hai rất quan trọng: tên file và `Content-Type` là **nhãn do client tự ghi**, không ai kiểm tra giúp bạn rằng gói "ảnh" có thật là ảnh.

**Vị trí trong hệ thống.**

```text
 Upload:   Trình duyệt ──multipart──▶ Tomcat ──▶ file tạm trên đĩa
                                         │  (giới hạn max-file-size, max-request-size)
                                         ▼
                              Spring MVC: MultipartFile ──▶ Controller ──▶ kiểm tra ──▶ lưu trữ
                                                                                (đĩa/S3)
 Download: Controller ──▶ ResponseEntity<Resource> + header ──▶ Spring ghi luồng byte ──▶ trình duyệt
                                                              (hỗ trợ Range: 206)
```

### 1.3 Dùng để làm gì

- **Người dùng tải file lên:** ảnh sản phẩm, ảnh đại diện, file đính kèm khiếu nại, file CSV nhập hàng loạt.
- **Trả file đã có:** hoá đơn PDF, ảnh đã lưu, tài liệu hướng dẫn.
- **Trả file sinh ra lúc chạy:** báo cáo CSV, file Excel xuất dữ liệu.
- **Tải file lớn có thể tạm dừng và tiếp tục:** video hướng dẫn, gói dữ liệu cho đối tác (HTTP Range).
- **Cấp quyền tải trực tiếp từ object storage:** URL ký sẵn có thời hạn, file không đi qua ứng dụng.

### 1.4 Vì sao làm theo cách của Spring (và khi nào không cho file đi qua ứng dụng)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Đọc file vào `byte[]`/`String` | Code ngắn | Bộ nhớ tỉ lệ với kích thước file × số request đồng thời | Chỉ file rất nhỏ, có giới hạn chặt (vài trăm KB) |
| **`MultipartFile` + chép theo luồng** | Bộ nhớ cố định, Spring/Tomcat lo phân tích multipart và dọn file tạm | File vẫn đi qua ứng dụng (băng thông, thread) | Ảnh, tài liệu vài MB tới vài chục MB |
| **Client tải thẳng lên object storage bằng URL ký sẵn** | File không đi qua ứng dụng, mở rộng tốt, hỗ trợ file rất lớn | Thêm bước xác nhận sau upload, phải kiểm tra file ở phía sau | File lớn (video), lưu lượng upload cao |
| `StreamingResponseBody` khi download | Trả dữ liệu sinh ra dần, không cần file tạm | Không hỗ trợ Range, cần cấu hình async timeout | Xuất báo cáo lớn sinh ra lúc chạy |

**Khi nào không nên cho file đi qua ứng dụng:**

- **File lớn (hàng trăm MB trở lên) hoặc lưu lượng upload cao:** mỗi upload giữ một thread và băng thông của service suốt thời gian truyền, có thể vài phút với mạng di động. Cho client tải thẳng lên object storage (mục 4.6).
- **File tĩnh công khai** (ảnh sản phẩm đã duyệt): phục vụ qua CDN trỏ vào object storage, không qua controller.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Xây REST API với Spring MVC](spring-mvc-rest-basics) (controller, xử lý lỗi), [Spring Boot cơ bản](spring-boot-basics) (cấu hình). Bài I/O và file trong chủ đề Java bổ trợ cho phần chép theo luồng, nhưng không bắt buộc.

- **Mục 2**: thuật ngữ và mô hình tư duy "phiếu nhận, nhãn tự dán".
- **Mục 3**: request multipart được phân tích thế nào, giới hạn kích thước hoạt động ra sao và trả 413, `MultipartFile` nằm ở đâu, header của download (tên file tiếng Việt, Range), stream dữ liệu lớn.
- **Mục 4**: API upload ảnh có kiểm tra, cấu hình giới hạn và thông báo lỗi, download hoá đơn có tên tiếng Việt, xuất CSV lớn bằng stream, kiểm soát quyền tải, upload trực tiếp lên object storage, test.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn nhận file với bộ nhớ cố định, chặn được file giả mạo, trả file có tên tiếng Việt đúng trên mọi trình duyệt, và biết khi nào chuyển sang upload trực tiếp.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy cho thông tin đi kèm file.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **`multipart/form-data`** | Kiểu nội dung cho request gồm nhiều phần, dùng để gửi file | Form có `<input type="file">` |
| **Part** | Một phần của request multipart, có header và dữ liệu riêng | Phần `file`, phần `name` |
| **Boundary** | Chuỗi ngăn cách các part, khai báo trong header `Content-Type` | `boundary=----x` |
| **`MultipartFile`** | Object Spring đại diện cho một part file | `getOriginalFilename()`, `getInputStream()` |
| **`Content-Disposition`** | Header nói trình duyệt hiển thị hay lưu, và tên file | `attachment; filename*=UTF-8''...` |
| **`Content-Type` / MIME type** | Loại nội dung | `image/jpeg`, `application/pdf` |
| **Magic bytes** | Vài byte đầu file xác định định dạng thật | JPEG bắt đầu bằng `FF D8 FF` |
| **Range request** | Client yêu cầu một đoạn byte của file | `Range: bytes=0-99` → `206 Partial Content` |
| **`Resource`** | Abstraction của Spring cho nguồn dữ liệu đọc được | `FileSystemResource`, `InputStreamResource` |
| **Presigned URL** | URL có chữ ký và thời hạn, cho phép tải lên/xuống object storage mà không cần khoá truy cập | URL S3 hết hạn sau 10 phút |

**Mô hình tư duy: ba loại thông tin đi kèm một file upload.**

```text
 Thông tin               Ai cung cấp       Tin được không        Dùng làm gì
 ───────────────────────────────────────────────────────────────────────────────
 Tên file gốc            client            KHÔNG (có thể là      hiển thị (sau khi làm sạch);
 ("../../x.jsp")                           đường dẫn, mã độc)    KHÔNG dùng làm đường dẫn lưu
 Content-Type            client            KHÔNG                 gợi ý; kiểm tra lại bằng nội dung
 ("image/jpeg")
 Nội dung (byte)         client            là thứ duy nhất       đọc magic bytes, giải mã ảnh,
                                           kiểm chứng được       quét mã độc
 Kích thước              Tomcat đo         Có (do server đo)     chặn file quá lớn
```

Mọi quyết định an toàn (lưu ở đâu, cho phép loại gì, phục vụ lại thế nào) dựa vào cột "tin được". Hai cột đầu chỉ là thông tin tham khảo.

## 3. Cơ chế hoạt động

Mục này đi qua năm cơ chế: request multipart được phân tích ra sao, giới hạn kích thước hoạt động và trả lỗi thế nào, `MultipartFile` thật sự chứa gì, header download quyết định tên file và Range ra sao, và stream dữ liệu lớn hoạt động thế nào.

### 3.1 Một request upload đi qua những bước nào

Sơ đồ dưới đây theo một lần người bán ShopNow tải ảnh sản phẩm 3 MB lên, cả nhánh thành công và nhánh file quá lớn.

```flow
title: Upload ảnh sản phẩm qua Spring MVC
actors: Trình duyệt, Tomcat, Spring MVC, ProductImageController
Trình duyệt -> Tomcat: POST /products/42/images (multipart, 3 MB) | Thân request: part "file" kèm filename và Content-Type do client tự ghi.
Tomcat -> Tomcat: tách part theo boundary, đếm byte | Vượt max-file-size hoặc max-request-size thì dừng đọc ngay.
Tomcat -> Tomcat: ghi dữ liệu part ra file tạm trên đĩa | Ngưỡng file-size-threshold mặc định 0: luôn ghi ra đĩa.
Tomcat -> Spring MVC: request đã có danh sách Part
Spring MVC -> ProductImageController: upload(@RequestPart MultipartFile file) | MultipartFile là tay cầm trỏ tới file tạm, không phải byte[] trong heap.
ProductImageController -> ProductImageController: kiểm tra magic bytes, kích thước ảnh, chép sang nơi lưu | Đọc theo luồng, bộ nhớ cố định.
ProductImageController --> Trình duyệt: 201 Created
Tomcat -> Tomcat: request kết thúc: xoá file tạm | File tạm không sống quá request.
note: Nhánh lỗi: file 150 MB
Tomcat -x Spring MVC: vượt giới hạn khi đang đọc | Spring nhận MaxUploadSizeExceededException.
Spring MVC -x Trình duyệt: 413 Payload Too Large | Controller không bao giờ được gọi.
```

Các bước chi tiết:

1. **Spring Boot cấu hình multipart:** với Spring MVC trên servlet container, `MultipartAutoConfiguration` đăng ký `StandardServletMultipartResolver` và khai báo `MultipartConfigElement` với các giới hạn từ `spring.servlet.multipart.*`.
2. **Khi request tới**, `DispatcherServlet` hỏi resolver: request có phải multipart không (dựa vào `Content-Type: multipart/...`).
3. **Tomcat phân tích thân request** (Servlet 3.0 `request.getParts()`): đọc tuần tự, tách theo boundary, đếm kích thước từng part và cả request.
4. **Lưu dữ liệu part:** part có kích thước nhỏ hơn `file-size-threshold` được giữ trong bộ nhớ, lớn hơn thì ghi ra file tạm trong thư mục `location` (mặc định là thư mục tạm của Tomcat). Mặc định ngưỡng là **0 byte**, tức mọi file đều ghi ra đĩa.
5. **Spring bọc** mỗi part file thành `StandardMultipartFile` và gán vào tham số có `@RequestParam`/`@RequestPart`. Các part không phải file (trường text) đọc được bằng `@RequestParam String name`.
6. **Controller chạy.** Khi request kết thúc, Spring gọi `cleanupMultipart`, Tomcat xoá file tạm.

Mặc định Spring Boot phân tích multipart **ngay khi** request vào DispatcherServlet (`spring.servlet.multipart.resolve-lazily=false`), trước cả khi biết controller nào xử lý. Hệ quả: một request upload tới endpoint không tồn tại, hoặc người dùng không có quyền, vẫn bị đọc hết thân và ghi ra đĩa trước khi bị từ chối.

**Hệ quả thực tế:** dữ liệu upload đã nằm trên đĩa trước khi controller chạy; việc của bạn là kiểm tra và chuyển nó đi bằng luồng, không đọc lại toàn bộ vào bộ nhớ.

### 3.2 Giới hạn kích thước và lỗi 413

Spring Boot có các thuộc tính sau (giá trị mặc định của Spring Boot 3.x):

| Thuộc tính | Mặc định | Ý nghĩa |
|---|---|---|
| `spring.servlet.multipart.max-file-size` | `1MB` | Kích thước tối đa của **một** file |
| `spring.servlet.multipart.max-request-size` | `10MB` | Tổng kích thước request multipart |
| `spring.servlet.multipart.file-size-threshold` | `0B` | Nhỏ hơn ngưỡng này thì giữ trong bộ nhớ |
| `spring.servlet.multipart.location` | thư mục tạm của container | Nơi ghi file tạm |
| `server.tomcat.max-swallow-size` | `2MB` | Tomcat đọc bỏ tối đa bao nhiêu byte thân request sau khi đã từ chối |

Khi vượt giới hạn:

1. Tomcat ngừng nhận dữ liệu cho part đó và báo lỗi khi Spring gọi `getParts()`.
2. Spring đổi lỗi thành `MaxUploadSizeExceededException`.
3. `DefaultHandlerExceptionResolver` của Spring MVC (Spring Framework 6) trả **413 Payload Too Large**. Đã chạy thử trên Spring Boot 3.4.9 với giới hạn mặc định: file 0,5 MB được nhận (200), file 1,5 MB và 5 MB đều nhận 413, controller không chạy.

Chi tiết về `max-swallow-size`: sau khi từ chối, Tomcat cố đọc bỏ phần thân còn lại để có thể gửi phản hồi 413 và giữ kết nối. Nếu phần còn lại lớn hơn `max-swallow-size`, Tomcat **đóng kết nối**; tuỳ client và tốc độ mạng, client có thể thấy lỗi "connection reset" thay vì nhận được 413. Đây là lý do một số app báo "lỗi mạng" khó hiểu khi người dùng chọn file quá lớn. Cách tốt nhất là **kiểm tra kích thước ở phía client trước khi gửi**, và giữ thông báo 413 ở server làm lưới an toàn.

Giới hạn này áp cho **toàn ứng dụng**. Muốn API ảnh giới hạn 5 MB mà API nhập CSV cho 50 MB, đặt giới hạn chung bằng mức lớn nhất cần thiết và kiểm tra `file.getSize()` trong từng controller.

**Hệ quả thực tế:** mặc định 1 MB thường quá nhỏ cho ảnh điện thoại (3–8 MB); tăng có chủ đích, kèm kiểm tra theo từng API, và trả thông báo lỗi rõ ràng cho 413 (mục 4.2).

### 3.3 `MultipartFile` thật sự chứa gì

`MultipartFile` có các method chính:

| Method | Trả về | Tin được không |
|---|---|---|
| `getOriginalFilename()` | Tên file client gửi, có thể chứa đường dẫn, ký tự đặc biệt | Không |
| `getContentType()` | `Content-Type` của part do client gửi | Không |
| `getSize()` | Kích thước đã nhận | Có |
| `getInputStream()` | Luồng đọc nội dung (từ file tạm) | Nội dung là dữ liệu thật |
| `transferTo(Path)` | Chuyển file tạm tới đích (có thể chỉ là đổi tên nếu cùng ổ đĩa) | |
| `getBytes()` | **Toàn bộ** nội dung dưới dạng `byte[]` | Nguy hiểm với file lớn |

Đã chạy thử: client gửi `filename="Áo khoác.jpg"` và `Content-Type: image/jpeg` cho một khối byte toàn số 0; `MultipartFile` trả đúng tên và kiểu đó, không có kiểm tra nào. Server chỉ biết đó không phải ảnh khi tự đọc nội dung.

Ba cách đọc nội dung, theo chi phí bộ nhớ:

1. `getBytes()`: nạp cả file vào heap. 150 MB file là 150 MB heap mỗi request (lỗi thứ nhất của ShopNow).
2. `getInputStream()` + đọc theo khối: bộ nhớ cố định, chỉ vài KB buffer.
3. `transferTo(path)`: Tomcat chuyển (move) file tạm sang đích nếu có thể, gần như không tốn gì; nếu khác ổ đĩa thì chép theo luồng.

**Hệ quả thực tế:** đọc vài byte đầu bằng `getInputStream()` để kiểm tra định dạng, rồi `transferTo` hoặc chép theo luồng sang nơi lưu; không bao giờ gọi `getBytes()` cho file không giới hạn chặt.

### 3.4 Header của download: tên file và Range

**Tên file.** Header `Content-Disposition` quyết định trình duyệt **mở** file (`inline`, ví dụ PDF mở trong tab) hay **lưu** (`attachment`), và lưu với tên gì. Header HTTP ban đầu chỉ chắc chắn an toàn với ký tự ASCII; tên tiếng Việt cần mã hoá theo RFC 6266 (dùng cú pháp `filename*` của RFC 5987/8187).

Spring có `ContentDisposition` builder làm đúng việc này. Đã chạy thử với tên "Báo cáo tháng 11.csv", header sinh ra:

```text
attachment; filename="=?UTF-8?Q?B=C3=A1o_c=C3=A1o_th=C3=A1ng_11.csv?="; filename*=UTF-8''B%C3%A1o%20c%C3%A1o%20th%C3%A1ng%2011.csv
```

Header có hai tham số: `filename*` (mã hoá phần trăm UTF-8, các trình duyệt hiện đại đọc tham số này trước) và `filename` dự phòng cho client cũ. Ghép tay `"attachment; filename=" + name` với tên có dấu cho kết quả khác nhau giữa trình duyệt, và tên chứa dấu `"` hay xuống dòng có thể phá vỡ header (header injection). Đó là lỗi thứ hai của ShopNow.

**Range.** Khi controller trả `ResponseEntity<Resource>` mà `Resource` đọc được nhiều lần (ví dụ `FileSystemResource`), Spring MVC tự hỗ trợ **HTTP Range**:

1. Phản hồi thường có header `Accept-Ranges: bytes`, báo cho client rằng có thể yêu cầu từng đoạn.
2. Request có `Range: bytes=0-99` nhận về **206 Partial Content**, chỉ 100 byte, kèm `Content-Range: bytes 0-99/1000`.
3. Client tải dở (mạng di động rớt) có thể tiếp tục từ byte đã có, trình phát video tua được.

Đã chạy thử trên Spring Boot 3.4.9: tải bình thường nhận 200 với `Accept-Ranges: bytes`; gửi `Range: bytes=0-99` nhận 206, 100 byte, `Content-Range: bytes 0-99/1000`. `InputStreamResource` (chỉ đọc được một lần, không biết độ dài trước) thì không hỗ trợ Range.

**Hệ quả thực tế:** luôn dựng `Content-Disposition` bằng `ContentDisposition`, không ghép chuỗi; trả file có sẵn bằng `FileSystemResource` (hoặc tương đương) để có Range miễn phí.

### 3.5 Stream dữ liệu sinh ra lúc chạy

Báo cáo CSV 2 triệu dòng sinh ra từ database không có sẵn trên đĩa. Có ba cách trả về:

| Cách | Bộ nhớ | Thread Tomcat | Range | Ghi chú |
|---|---|---|---|---|
| Dựng `byte[]`/`String` rồi trả | Toàn bộ báo cáo | Giữ tới khi xong | Không | Chỉ cho dữ liệu nhỏ |
| Ghi ra file tạm rồi trả `FileSystemResource` | Cố định | Giữ khi sinh file và khi gửi | Có | Đơn giản, tốn đĩa, dọn file tạm |
| **`StreamingResponseBody`** | Cố định | Được trả ngay, việc ghi chạy trên thread async | Không | Ghi dần vào `OutputStream` của response |

`StreamingResponseBody` là một functional interface `void writeTo(OutputStream out)`. Khi controller trả nó (bọc trong `ResponseEntity` để đặt header):

1. Spring MVC chuyển request sang **chế độ async** của Servlet: thread Tomcat được trả về pool.
2. Spring giao `writeTo` cho một `TaskExecutor` (executor async của MVC; Spring Boot dùng bean `applicationTaskExecutor`).
3. Code của bạn ghi từng dòng vào `out`; dữ liệu được gửi dần tới client.
4. `writeTo` trả về thì response hoàn tất.

Hai điều cần cấu hình:

- **Timeout async:** `spring.mvc.async.request-timeout`. Không đặt thì dùng timeout của container (Tomcat mặc định 30 giây cho async); báo cáo mất 2 phút sẽ bị cắt giữa chừng.
- **Header phải đặt trước khi ghi byte đầu tiên.** Một khi đã gửi dữ liệu, không thể đổi mã trạng thái sang 500 nếu lỗi xảy ra giữa chừng: client nhận một file bị cụt. Kiểm tra mọi điều kiện (quyền, tham số) **trước** khi trả `StreamingResponseBody`.

**Hệ quả thực tế:** dữ liệu lớn sinh ra lúc chạy dùng `StreamingResponseBody` cùng một nguồn dữ liệu đọc theo luồng (cursor database), với timeout async đủ dài; nếu cần Range hoặc tải lại nhiều lần, sinh file một lần rồi phục vụ file.

## 4. Sử dụng trong thực tế

Mục này sửa ba sự cố của ShopNow ở mục 1.1 và đi qua các tình huống upload/download hay gặp. Code dùng Java 21, Spring Boot 3.4 với `spring-boot-starter-web`; các hành vi đã chạy thử trên Tomcat nhúng.

### 4.1 Upload ảnh sản phẩm có kiểm tra

Bối cảnh: sự cố thứ nhất và thứ ba. API nhận ảnh JPEG/PNG/WebP tối đa 8 MB, lưu với tên do server sinh, và từ chối mọi thứ không phải ảnh thật.

```java
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.util.Arrays;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/seller/products/{productId}/images")
class ProductImageController {
    private static final long MAX_IMAGE_BYTES = 8L * 1024 * 1024;
    private final ImageStorage storage;

    ProductImageController(ImageStorage storage) { this.storage = storage; }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<ImageDto> upload(@PathVariable long productId,
                                    @RequestPart("file") MultipartFile file) throws IOException {
        if (file.isEmpty()) throw new InvalidUploadException("File rỗng");
        if (file.getSize() > MAX_IMAGE_BYTES) throw new InvalidUploadException("Ảnh tối đa 8 MB");

        ImageType type = detectType(file);                       // dựa vào nội dung, không dựa vào tên/Content-Type
        String key = "products/%d/%s.%s".formatted(productId, UUID.randomUUID(), type.extension());

        try (InputStream in = file.getInputStream()) {
            storage.save(key, in, file.getSize(), type.mimeType());   // chép theo luồng
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(new ImageDto(key, type.mimeType()));
    }

    private static ImageType detectType(MultipartFile file) throws IOException {
        byte[] head = new byte[12];
        int n;
        try (InputStream in = file.getInputStream()) { n = in.readNBytes(head, 0, head.length); }
        return ImageType.fromMagicBytes(Arrays.copyOf(head, n))
                .orElseThrow(() -> new InvalidUploadException("Chỉ nhận ảnh JPEG, PNG hoặc WebP"));
    }
}
```

```java
import java.util.Optional;

enum ImageType {
    JPEG("jpg", "image/jpeg"), PNG("png", "image/png"), WEBP("webp", "image/webp");

    private final String extension;
    private final String mimeType;

    ImageType(String extension, String mimeType) { this.extension = extension; this.mimeType = mimeType; }
    String extension() { return extension; }
    String mimeType() { return mimeType; }

    static Optional<ImageType> fromMagicBytes(byte[] h) {
        if (h.length >= 3 && (h[0] & 0xFF) == 0xFF && (h[1] & 0xFF) == 0xD8 && (h[2] & 0xFF) == 0xFF) return Optional.of(JPEG);
        if (h.length >= 8 && (h[0] & 0xFF) == 0x89 && h[1] == 'P' && h[2] == 'N' && h[3] == 'G') return Optional.of(PNG);
        if (h.length >= 12 && h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F'
                && h[8] == 'W' && h[9] == 'E' && h[10] == 'B' && h[11] == 'P') return Optional.of(WEBP);
        return Optional.empty();
    }
}
```

Các quyết định:

- **Không gọi `getBytes()`**: chỉ đọc 12 byte đầu để nhận diện, rồi chép theo luồng. Bộ nhớ cố định dù file 8 MB hay 150 MB (file 150 MB đã bị Tomcat chặn trước đó).
- **Nhận diện bằng magic bytes**, bỏ qua `getContentType()` và đuôi file: file HTML đổi tên `.jpg` bị từ chối (sự cố thứ ba).
- **Tên lưu do server sinh** (`UUID`), đuôi file theo loại **đã nhận diện**. Tên gốc của client không bao giờ thành đường dẫn, nên không có path traversal (`../../`).
- **Lưu kèm `Content-Type` đã xác định**, để khi phục vụ lại, server gửi đúng `image/jpeg` chứ không phải thứ client khai.

Magic bytes chỉ xác nhận **phần đầu** file đúng định dạng. Với ảnh từ người dùng, bước tốt hơn là **giải mã và mã hoá lại** (resize bằng một thư viện ảnh): ảnh hỏng hoặc chứa dữ liệu lạ không đi qua được, và metadata EXIF (có thể chứa toạ độ GPS của người chụp) được loại bỏ. Kiểm tra cả kích thước điểm ảnh (ví dụ tối đa 6.000 × 6.000) trước khi giải mã để tránh "decompression bomb": file nén vài MB nhưng giải mã ra hàng GB.

**Cách kiểm chứng:** test gửi một file HTML có tên `banner.jpg` và `Content-Type: image/jpeg`, khẳng định 400; gửi ảnh JPEG thật, khẳng định 201 và key kết thúc bằng `.jpg`.

### 4.2 Cấu hình giới hạn và thông báo lỗi rõ ràng

Bối cảnh: mặc định 1 MB làm mọi ảnh chụp từ điện thoại bị 413. ShopNow cần ảnh tới 8 MB, file CSV nhập hàng tới 20 MB.

```yaml
spring:
  servlet:
    multipart:
      max-file-size: 20MB          # mức lớn nhất trong mọi API; từng API tự kiểm tra chặt hơn
      max-request-size: 25MB       # vài file + các trường text
      file-size-threshold: 0B      # mặc định: luôn ghi ra đĩa, không giữ trong heap
server:
  tomcat:
    max-swallow-size: 25MB         # đọc bỏ đủ để trả được 413 thay vì đóng kết nối
```

Trả 413 với thông báo mà app hiển thị được:

```java
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

@RestControllerAdvice
class UploadErrorHandler {

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ProblemDetail tooLarge(MaxUploadSizeExceededException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.PAYLOAD_TOO_LARGE,
                "File vượt quá kích thước cho phép");
        pd.setProperty("code", "FILE_TOO_LARGE");
        return pd;
    }

    @ExceptionHandler(InvalidUploadException.class)
    ProblemDetail invalid(InvalidUploadException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        pd.setProperty("code", "INVALID_FILE");
        return pd;
    }
}
```

Mặc định Spring đã trả 413 (đã chạy thử), nhưng thân phản hồi rỗng. Advice thêm mã lỗi `FILE_TOO_LARGE` để app hiển thị "Ảnh tối đa 8 MB, vui lòng chọn ảnh khác" thay vì "Có lỗi xảy ra".

Tăng `max-swallow-size` để Tomcat đọc bỏ phần còn lại và gửi được 413; đổi lại, server phải nhận hết tối đa 25 MB dữ liệu thừa. Đặt mức này bằng `max-request-size` là cân bằng hợp lý. Với file lớn hơn nhiều, chuyển sang upload trực tiếp (mục 4.6).

**Cách kiểm chứng:** test tích hợp với `@SpringBootTest(webEnvironment = RANDOM_PORT)` và một HTTP client thật (MockMvc không đi qua bước phân tích multipart của Tomcat nên không kiểm được giới hạn này), gửi file lớn hơn giới hạn và khẳng định 413 kèm `code`.

### 4.3 Download hoá đơn PDF có tên tiếng Việt

Bối cảnh: sự cố thứ hai. Khách tải hoá đơn của chính mình, tên file "Hóa đơn ShopNow <mã đơn>.pdf".

```java
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
class InvoiceController {
    private final InvoiceService invoices;

    InvoiceController(InvoiceService invoices) { this.invoices = invoices; }

    @GetMapping("/orders/{orderId}/invoice")
    ResponseEntity<Resource> download(@PathVariable long orderId, @AuthenticationPrincipal ShopUser user) {
        Path pdf = invoices.pdfPathFor(orderId, user.customerId());   // kiểm tra quyền: chỉ chủ đơn mới tải được

        ContentDisposition cd = ContentDisposition.attachment()
                .filename("Hóa đơn ShopNow " + orderId + ".pdf", StandardCharsets.UTF_8)
                .build();

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
                .contentType(MediaType.APPLICATION_PDF)
                .header("X-Content-Type-Options", "nosniff")          // trình duyệt không tự đoán kiểu
                .body(new FileSystemResource(pdf));                   // có Content-Length và Range tự động
    }
}
```

Các quyết định:

- **`ContentDisposition.attachment().filename(name, UTF_8)`** sinh cả `filename*` và `filename` dự phòng (mục 3.4, đã chạy thử). Tên tiếng Việt hiển thị đúng trên Chrome, Firefox, Safari, Edge.
- **`attachment`** để trình duyệt lưu file. Muốn mở PDF ngay trong tab, dùng `ContentDisposition.inline()`.
- **`FileSystemResource`**: Spring đặt `Content-Length` và hỗ trợ `Range` (206) tự động.
- **`X-Content-Type-Options: nosniff`**: trình duyệt dùng đúng `Content-Type` server gửi, không tự "đoán" một file thành HTML. Spring Security thêm header này mặc định nếu dự án có dùng.
- **Kiểm tra quyền trong `pdfPathFor`**: chỉ người đặt đơn được tải. Đoán được `orderId` không có nghĩa là tải được hoá đơn của người khác (lỗi IDOR).

Nếu hoá đơn nằm trên object storage thay vì đĩa, có hai lựa chọn: đọc bằng SDK và trả `InputStreamResource` (mất Range, file đi qua ứng dụng), hoặc trả `302` tới một presigned URL có thời hạn ngắn (mục 4.6), để trình duyệt tải thẳng từ storage.

### 4.4 Xuất báo cáo CSV lớn bằng stream

Bối cảnh: kế toán xuất toàn bộ đơn hàng tháng (khoảng 2 triệu dòng). Dựng chuỗi CSV trong bộ nhớ thì hết heap.

```java
import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@GetMapping("/admin/reports/orders.csv")
ResponseEntity<StreamingResponseBody> exportOrders(@RequestParam YearMonth month) {
    reportAccess.checkCanExport(month);                    // kiểm tra TRƯỚC khi gửi byte nào

    StreamingResponseBody body = out -> {
        var w = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        w.write('﻿');                                 // BOM để Excel nhận UTF-8
        w.write("Mã đơn,Khách hàng,Tổng tiền (VND)\n");
        orderExporter.forEachOrderIn(month, row ->          // đọc theo luồng từ database
                writeLine(w, row));
        w.flush();                                         // không close(): Spring quản lý luồng response
    };

    ContentDisposition cd = ContentDisposition.attachment()
            .filename("Đơn hàng " + month + ".csv", StandardCharsets.UTF_8).build();
    return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
            .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
            .body(body);
}
```

```yaml
spring:
  mvc:
    async:
      request-timeout: 5m          # báo cáo lớn cần nhiều phút; mặc định của Tomcat ngắn hơn nhiều
```

Các quyết định:

- **Kiểm tra quyền trước khi trả `StreamingResponseBody`**: lỗi trong `writeTo` sau khi đã gửi byte không đổi được mã trạng thái, client nhận file cụt (mục 3.5).
- **`orderExporter.forEachOrderIn`** đọc database theo luồng (cursor có `fetchSize`, trong transaction chỉ đọc), nên bộ nhớ không phụ thuộc số dòng; xem bài JdbcClient về cách đọc dữ liệu lớn.
- **Không `Content-Length`**: không biết trước độ dài; response dùng chunked transfer encoding.
- **`flush`, không `close`**: luồng response do Spring đóng.

`writeTo` chạy trên executor async của Spring MVC. Với nhiều báo cáo chạy đồng thời, giới hạn số lượng (ví dụ cho phép tối đa 3 lần xuất cùng lúc bằng `Semaphore`, vượt thì trả 429) để báo cáo không chiếm hết connection database.

**Cách kiểm chứng:** xuất một tháng dữ liệu cỡ production trên staging với `-Xmx256m`, theo dõi heap không tăng theo số dòng; dùng `curl -o /dev/null -w '%{size_download}'` để đo kích thước nhận được.

### 4.5 Phục vụ ảnh đã tải lên mà không mở lỗ bảo mật

Bối cảnh: ảnh người bán tải lên cần hiển thị trên trang sản phẩm. Phục vụ chúng từ cùng domain với ứng dụng (`shopnow.vn/uploads/...`) là nơi sự cố thứ ba gây hại: một file HTML được phục vụ từ domain chính có thể đọc cookie và gọi API như người dùng.

Các lớp phòng thủ, từ quan trọng nhất:

1. **Phục vụ file người dùng từ domain riêng** (`img.shopnow-cdn.vn`), không chung cookie với ứng dụng. Mã độc lọt qua cũng không đọc được phiên đăng nhập.
2. **Chỉ lưu file đã qua kiểm tra** (mục 4.1) và đã mã hoá lại nếu là ảnh.
3. **Gửi `Content-Type` do server xác định** và `X-Content-Type-Options: nosniff`.
4. **Với file không phải ảnh** (tài liệu đính kèm), luôn trả `Content-Disposition: attachment` để trình duyệt không mở trực tiếp.

Nếu buộc phải phục vụ qua controller (ảnh riêng tư cần kiểm tra quyền), trả `FileSystemResource` như mục 4.3, đặt `Cache-Control` phù hợp (`private, max-age=3600` cho ảnh riêng tư), và kiểm tra quyền ở mỗi request.

### 4.6 Upload trực tiếp lên object storage bằng presigned URL

Bối cảnh: người bán tải video giới thiệu sản phẩm tới 500 MB. Cho đi qua service nghĩa là giữ một thread Tomcat và băng thông trong nhiều phút cho mỗi video.

Thay vì nhận file, backend chỉ **cấp quyền tải lên** trong thời gian ngắn. Sơ đồ dưới đây cho thấy luồng với một object storage tương thích S3:

```flow
title: Upload video trực tiếp lên object storage
actors: App người bán, ShopNow API, Object storage, Worker kiểm tra
App người bán -> ShopNow API: POST /seller/videos/upload-url {size, contentType} | Chỉ gửi thông tin, chưa gửi file.
ShopNow API -> ShopNow API: kiểm tra quyền, giới hạn kích thước, sinh key pending/<uuid> | Server quyết định tên và nơi lưu.
ShopNow API --> App người bán: presigned PUT URL (hết hạn sau 10 phút) | URL có chữ ký, chỉ cho PUT đúng key đó.
App người bán -> Object storage: PUT video (500 MB) | File không đi qua ShopNow API.
Object storage --> App người bán: 200 OK
App người bán -> ShopNow API: POST /seller/videos/complete {key} | Báo đã tải xong.
ShopNow API -> Worker kiểm tra: xếp việc kiểm tra key | Kiểm tra định dạng thật, kích thước, quét mã độc.
Worker kiểm tra -> Object storage: đọc, kiểm tra, chuyển sang approved/<uuid> | File chưa qua kiểm tra không bao giờ được phục vụ công khai.
note: Object storage có lifecycle rule xoá file trong pending/ sau 24 giờ: upload bỏ dở tự được dọn.
```

Các điểm then chốt của thiết kế:

- **Server sinh key và giới hạn**: presigned URL ràng buộc đúng key, phương thức `PUT`, và (nếu storage hỗ trợ) `Content-Type`, kích thước. Client không ghi được vào chỗ khác.
- **URL ngắn hạn** (vài phút): lộ URL cũng không dùng lại được lâu.
- **Kiểm tra sau khi tải lên**: storage không kiểm tra nội dung giúp bạn; mọi kiểm tra ở mục 4.1 vẫn cần, chỉ chuyển sang chạy ở worker.
- **Tách vùng `pending/` và `approved/`**: chỉ vùng đã duyệt được CDN phục vụ.

Code sinh presigned URL phụ thuộc SDK của nhà cung cấp (AWS SDK `S3Presigner`, MinIO client...), thường chỉ vài dòng; chủ đề AWS có bài chi tiết về S3. Với download, áp dụng ngược lại: backend kiểm tra quyền rồi trả `302` tới presigned GET URL.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều chạy được trong test đơn giản và chỉ lộ ra với file thật, người dùng thật.

### 5.1 Đọc cả file vào bộ nhớ

- **Triệu chứng:** heap tăng vọt hoặc `OutOfMemoryError` khi có vài upload lớn đồng thời; pod bị khởi động lại kéo theo các request khác.
- **Nguyên nhân:** `file.getBytes()`, `new String(file.getBytes())`, `ByteArrayResource` cho file lớn; hoặc dựng toàn bộ CSV trong `StringBuilder` khi download (mục 3.3).
- **Cách phát hiện:** heap dump có `byte[]` lớn bằng kích thước file; grep `getBytes()` trên `MultipartFile`.
- **Cách sửa:** `getInputStream()`/`transferTo()` khi upload; `FileSystemResource` hoặc `StreamingResponseBody` khi download.

### 5.2 Tin tên file và `Content-Type` của client

- **Triệu chứng:** file bị ghi ra ngoài thư mục upload; file HTML/SVG chứa script được phục vụ như ảnh; hai người tải file cùng tên ghi đè lên nhau.
- **Nguyên nhân:** dùng `getOriginalFilename()` để ghép đường dẫn lưu; dùng `getContentType()` để quyết định loại file (mục 2, mục 3.3).
- **Cách phát hiện:** test với tên `../../x.txt`, tên chứa ký tự điều khiển, file HTML đổi đuôi `.jpg`; công cụ quét bảo mật (OWASP ZAP) có kiểm tra upload.
- **Cách sửa:** server sinh tên (UUID), nhận diện bằng nội dung, mã hoá lại ảnh, phục vụ từ domain riêng với `nosniff`.

### 5.3 Ghép tay `Content-Disposition`

- **Triệu chứng:** tên file tiếng Việt thành ký tự lạ hoặc mất hẳn trên một số trình duyệt; tên chứa dấu `"` làm hỏng header.
- **Nguyên nhân:** `"attachment; filename=" + name` không mã hoá theo RFC 6266/5987 (mục 3.4).
- **Cách phát hiện:** test tải file có tên tiếng Việt, có dấu ngoặc kép, có dấu `;` trên vài trình duyệt; xem header thô bằng `curl -I`.
- **Cách sửa:** `ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build()`.

### 5.4 Giới hạn mặc định 1 MB và lỗi "mạng" khó hiểu

- **Triệu chứng:** người dùng báo không tải được ảnh chụp từ điện thoại; app hiển thị "lỗi kết nối" thay vì "file quá lớn".
- **Nguyên nhân:** `max-file-size` mặc định 1 MB; file lớn hơn `max-swallow-size` (mặc định 2 MB) khiến Tomcat đóng kết nối thay vì gửi 413 tới client (mục 3.2).
- **Cách phát hiện:** log có `MaxUploadSizeExceededException`; đối chiếu với báo lỗi phía client.
- **Cách sửa:** đặt giới hạn có chủ đích (mục 4.2), kiểm tra kích thước ở client trước khi gửi, trả mã lỗi rõ ràng.

:::pitfall MockMvc không kiểm tra giới hạn upload
Test bằng `MockMvc` với `MockMultipartFile` bỏ qua bước phân tích multipart của Tomcat, nên file 100 MB vẫn tới controller trong test. Đừng kết luận cấu hình giới hạn đúng chỉ từ test MockMvc; dùng `@SpringBootTest(webEnvironment = RANDOM_PORT)` với HTTP client thật cho phần này.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi nhận và trả file.

**Nhận file:**

| Cách | File đi qua ứng dụng | Bộ nhớ | Phù hợp |
|---|---|---|---|
| `MultipartFile` + `getBytes()` | Có | Tỉ lệ kích thước file | File rất nhỏ, giới hạn chặt |
| `MultipartFile` + luồng/`transferTo` | Có | Cố định | Ảnh, tài liệu tới vài chục MB |
| Presigned URL tới object storage | Không | Không | File lớn, lưu lượng cao |

**Trả file:**

| Cách | Content-Length | Range (206) | Phù hợp |
|---|---|---|---|
| `FileSystemResource` (hoặc `Resource` đọc lại được) | Có | Có | File có sẵn trên đĩa |
| `InputStreamResource` | Không chắc | Không | Luồng từ SDK, đọc một lần |
| `StreamingResponseBody` | Không | Không | Dữ liệu sinh ra lúc chạy, lớn |
| `302` tới presigned GET URL | (storage lo) | Có (storage lo) | File trên object storage |

**Cây quyết định nhanh:**

```text
Upload:
├─ File > vài chục MB hoặc lưu lượng upload cao → presigned URL + worker kiểm tra
└─ Còn lại → MultipartFile, giới hạn có chủ đích, kiểm tra theo từng API
     ├─ Nhận diện bằng nội dung (magic bytes, giải mã ảnh), không theo tên/Content-Type
     ├─ Tên lưu do server sinh
     └─ Chép theo luồng, không getBytes()
Download:
├─ File có sẵn trên đĩa       → FileSystemResource (Range miễn phí)
├─ File trên object storage    → 302 tới presigned URL (hoặc InputStreamResource)
├─ Dữ liệu sinh ra, lớn        → StreamingResponseBody + async timeout, kiểm tra trước khi ghi
└─ Luôn: ContentDisposition builder, nosniff, kiểm tra quyền từng file
```

## 7. Góc phỏng vấn

Câu hỏi về upload/download thường kiểm tra bạn có nghĩ tới bộ nhớ, giới hạn và bảo mật, không chỉ cú pháp `MultipartFile`.

:::interview "Upload file trong Spring Boot hoạt động thế nào? Làm sao nhận file lớn mà không hết bộ nhớ?"
**Ý chính:**

1. Request `multipart/form-data` được Tomcat phân tích; dữ liệu part ghi ra file tạm (ngưỡng `file-size-threshold` mặc định 0). Spring bọc thành `MultipartFile`, là tay cầm tới file tạm; file tạm bị xoá khi request kết thúc.
2. Giới hạn `max-file-size` (mặc định 1 MB) và `max-request-size` (10 MB); vượt thì `MaxUploadSizeExceededException`, Spring 6 trả 413.
3. Không dùng `getBytes()`; đọc `getInputStream()` theo luồng hoặc `transferTo(path)`; file lớn hoặc lưu lượng cao thì cho client tải thẳng lên object storage bằng presigned URL.

**Điểm cộng:** nhắc `max-swallow-size` của Tomcat (client thấy reset thay vì 413), và MockMvc không kiểm tra giới hạn của Tomcat.

**Câu trả lời bị trừ điểm:** "tăng `max-file-size` lên 1 GB là xong".
:::

:::interview "Làm sao chặn người dùng tải lên file độc hại giả dạng ảnh?"
**Trả lời theo lớp:**

- Không tin `getOriginalFilename()` và `getContentType()`: nhận diện bằng magic bytes, tốt hơn là giải mã và mã hoá lại ảnh (loại bỏ dữ liệu lạ, EXIF), kiểm tra kích thước điểm ảnh để tránh decompression bomb.
- Tên lưu do server sinh, không dùng tên client làm đường dẫn.
- Phục vụ file người dùng từ domain riêng, gửi `Content-Type` do server xác định kèm `X-Content-Type-Options: nosniff`; file không phải ảnh trả `attachment`.
- Với file tài liệu, quét mã độc ở worker trước khi cho tải.

**Câu trả lời bị trừ điểm:** "kiểm tra đuôi file là `.jpg` là đủ".
:::

## Key takeaways

- `MultipartFile` là tay cầm tới file tạm do Tomcat ghi; đọc theo luồng hoặc `transferTo`, không `getBytes()` cho file lớn.
- Giới hạn mặc định 1 MB/file, 10 MB/request; vượt thì 413; đặt giới hạn có chủ đích và trả mã lỗi rõ ràng.
- Tên file và `Content-Type` do client tự ghi: nhận diện bằng nội dung, server sinh tên lưu, phục vụ từ domain riêng.
- Dựng `Content-Disposition` bằng `ContentDisposition` để tên tiếng Việt đúng; `FileSystemResource` có sẵn Range 206.
- Dữ liệu lớn sinh lúc chạy dùng `StreamingResponseBody`, kiểm tra quyền trước khi ghi byte đầu tiên.
- File lớn hoặc lưu lượng upload cao: presigned URL tới object storage, kiểm tra file ở worker phía sau.
