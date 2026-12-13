---
id: art-spring-file-upload-download
slug: spring-file-upload-download
title: "Upload và download file trong Spring MVC: multipart, giới hạn kích thước, tên file tiếng Việt và stream"
summary: "Xử lý upload/download an toàn trong Spring Boot 3.x: tránh OOM khi đọc MultipartFile, cấu hình giới hạn 413 và max-swallow-size, kiểm tra magic bytes, tên file UTF-8, Range 206, StreamingResponseBody và Presigned URL."
topic: spring
subtopic: "Spring MVC"
level: basic
readTimeMin: 19
tags: [multipart, file-upload, download, content-disposition, range-request, streaming]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-61, q-spring-62]
relatedArticles: [spring-mvc-rest-basics, spring-boot-basics]
---

Nhận ảnh sản phẩm, trả hoá đơn PDF hay xuất báo cáo CSV vài triệu dòng là những tính năng gần như dự án backend nào cũng có. Viết chạy được trong Spring MVC chỉ mất mười dòng, nhưng chính mười dòng quen tay đó lại dễ kéo theo `OutOfMemoryError`, lỗi tên file tiếng Việt trên trình duyệt khách hàng, hay lỗ hổng XSS khi ai đó đổi đuôi file HTML thành `.jpg`. Bài này mổ xẻ những đoạn code gây sự cố thật trên production và cách viết lại chuẩn mực trong Spring Boot 3.x.

*(Đã biết cơ chế `MultipartFile`? Bạn có thể nhảy thẳng sang Mục 2.2 cho phần kiểm tra magic bytes & lỗi `max-swallow-size`, hoặc Mục 3 cho `ContentDisposition` tiếng Việt, `StreamingResponseBody` và Presigned URL.)*

## 1. Bài toán thực tế và bản chất của Upload/Download trong Spring

### 1.1 Nỗi đau trong codebase thực tế

Hãy nhìn hai endpoint upload ảnh và download hoá đơn đời đầu của **ShopNow** — trông ngắn gọn nhưng đã gây ra đúng ba sự cố trong một quý:

```java
// TRƯỚC KHI SỬA: OOM, path traversal, XSS giả mạo ảnh và lỗi tên file tiếng Việt
@PostMapping("/products/{id}/images")
String upload(@PathVariable long id, @RequestParam MultipartFile file) throws IOException {
    byte[] bytes = file.getBytes();                              // LỖI 1: nạp toàn bộ file vào heap -> OOM!
    if (!"image/jpeg".equals(file.getContentType())) {           // LỖI 2: tin Content-Type client tự khai
        throw new IllegalArgumentException("Chỉ nhận JPEG");
    }
    Path dest = Path.of("/var/uploads", file.getOriginalFilename()); // LỖI 3: tin tên file -> path traversal ../../
    Files.write(dest, bytes);
    return "/uploads/" + file.getOriginalFilename();             // phục vụ từ chính domain shopnow.vn -> XSS!
}

@GetMapping("/orders/{id}/invoice")
ResponseEntity<byte[]> download(@PathVariable long id) throws IOException {
    byte[] pdf = Files.readAllBytes(invoicePath(id));            // thiếu kiểm tra chủ đơn (IDOR), không có Range
    return ResponseEntity.ok()
            .header("Content-Disposition",
                    "attachment; filename=Hóa đơn " + id + ".pdf") // LỖI 4: ghép tay tên UTF-8 -> lỗi trên trình duyệt
            .body(pdf);
}
```

Hậu quả trên production đến rất nhanh:
- **OOM đánh sập pod:** Người bán upload nhầm vài video 150 MB qua API ảnh; 6 request đồng thời gọi `file.getBytes()` ngốn gần 1 GB heap khiến pod nổ `OutOfMemoryError` và restart.
- **Lỗ hổng XSS từ ảnh giả mạo:** Một tài khoản gửi file tên `banner.jpg` kèm header `Content-Type: image/jpeg`, nhưng nội dung là trang HTML chứa script; khi phục vụ lại trên cùng domain ShopNow, trình duyệt khách chạy script đọc cookie.
- **Tên file hoá đơn bị hỏng:** Trình duyệt lưu thành `download` hoặc chuỗi ký tự méo mó vì header `Content-Disposition` không mã hoá UTF-8 theo chuẩn RFC 6266.

### 1.2 Bản chất và mô hình tư duy

Khi upload bằng `multipart/form-data`, request HTTP được chia thành nhiều **part** ngăn cách bởi một chuỗi **boundary**. Trong Spring Boot, **Tomcat** đọc luồng request, kiểm tra giới hạn dung lượng và ghi dữ liệu file ra **file tạm trên đĩa** (mặc định `file-size-threshold = 0B` nên mọi file đều xuống đĩa, không giữ trong RAM). Spring MVC chỉ bọc part đó thành **`MultipartFile`** — coi nó là **tay cầm trỏ tới file tạm** chứ không phải mảng byte trong heap, và file tạm sẽ tự bị xoá khi request kết thúc.

Ở chiều download, trả về `ResponseEntity<Resource>` (như `FileSystemResource`) cho phép Spring đọc theo luồng, tự điền `Content-Length` và tự động hỗ trợ **HTTP Range (`206 Partial Content`)**.

Quy tắc sống còn khi thiết kế bảo mật upload là phân rạch **thông tin nào tin được, thông tin nào không**:

```text
Thông tin             Nguồn       Tin được?  Cách dùng an toàn
----------------------------------------------------------------------
getOriginalFilename() Client      KHÔNG      Chỉ hiển thị sau làm sạch;
                                             CẤM dùng làm đường dẫn lưu
getContentType()      Client      KHÔNG      Chỉ tham khảo; tự đo lại
Nội dung byte         Client      Kiểm chứng Đọc magic bytes / giải mã
getSize()             Tomcat đo   CÓ         Kiểm tra giới hạn từng API
```

## 2. Upload an toàn và cố định bộ nhớ: Multipart, giới hạn 413 và Magic Bytes

### 2.1 Đường đi của request multipart và cơ chế chặn 413

Sơ đồ dưới đây mô tả quá trình Tomcat và Spring MVC xử lý một lần upload ảnh 3 MB thành công, và nhánh chặn ngay lập tức khi có file 150 MB vượt trần:

```flow
title: Upload file multipart qua Tomcat và Spring MVC
actors: Client, Tomcat, Spring MVC, Controller
Client -> Tomcat: POST /images (multipart/form-data, 3 MB)
Tomcat -> Tomcat: tách part theo boundary, đếm byte, ghi file tạm ra đĩa | file-size-threshold mặc định 0B -> luôn xuống đĩa.
Tomcat -> Spring MVC: request chứa danh sách Part | StandardServletMultipartResolver bọc thành MultipartFile.
Spring MVC -> Controller: upload(@RequestPart MultipartFile file) | MultipartFile chỉ là tay cầm trỏ tới file tạm.
Controller -> Controller: đọc 12 magic bytes -> stream sang storage -> sinh UUID
Controller --> Client: 201 Created
Tomcat -> Tomcat: request kết thúc -> cleanupMultipart() xoá file tạm
note: Nhánh lỗi: file 150 MB vượt max-file-size
Tomcat -x Spring MVC: dừng nhận -> MaxUploadSizeExceededException
Spring MVC -x Client: 413 Payload Too Large | Controller không bao giờ được gọi.
```

Mặc định Spring Boot phân tích multipart ngay khi request vào `DispatcherServlet` (`spring.servlet.multipart.resolve-lazily=false`), nên dữ liệu đã nằm sẵn trong file tạm trước khi controller chạy. Các giới hạn mặc định của Spring Boot 3.x:

| Thuộc tính cấu hình | Mặc định | Ý nghĩa vận hành |
|---|---|---|
| `spring.servlet.multipart.max-file-size` | `1MB` | Trần dung lượng cho **một** file (quá nhỏ với ảnh điện thoại 3–8 MB) |
| `spring.servlet.multipart.max-request-size` | `10MB` | Trần tổng dung lượng cả request multipart |
| `spring.servlet.multipart.file-size-threshold` | `0B` | File nhỏ hơn ngưỡng này giữ trong RAM; `0B` nghĩa là luôn ghi đĩa |
| `spring.servlet.multipart.location` | Thư mục tạm container | Nơi lưu file tạm trong suốt vòng đời request |
| `server.tomcat.max-swallow-size` | `2MB` | Số byte thừa tối đa Tomcat chịu đọc bỏ để kịp trả `413` thay vì đóng kết nối |

Chi tiết `max-swallow-size` giải thích lỗi rất khó chịu ở app mobile: khi file vượt `max-file-size`, Tomcat cố đọc bỏ phần thân còn lại để gửi về mã `413 Payload Too Large`. Nếu phần thừa vượt `max-swallow-size` (mặc định 2 MB), Tomcat **cắt ngang TCP connection** khiến client thấy "connection reset / lỗi mạng" thay vì 413. Giải pháp chuẩn là đặt `max-swallow-size` ngang mức `max-request-size`, kết hợp kiểm tra kích thước ở phía client trước khi bấm upload.

### 2.2 Refactor upload ảnh: Magic Bytes, UUID key, Stream và trả lỗi 413 rõ ràng

Giới hạn trong `application.yml` áp cho **toàn bộ ứng dụng**, vì vậy hãy đặt bằng mức trần lớn nhất cần thiết (ví dụ 20 MB cho API nhập CSV), rồi từng endpoint tự siết chặt lại bằng `file.getSize()` (ảnh chỉ 8 MB):

```yaml
spring:
  servlet:
    multipart:
      max-file-size: 20MB
      max-request-size: 25MB
      file-size-threshold: 0B
server:
  tomcat:
    max-swallow-size: 25MB # Đọc bỏ đủ để kịp trả 413 JSON thay vì connection reset
```

Controller mới đọc đúng 12 byte đầu bằng `getInputStream()` để nhận diện định dạng thật (**magic bytes**: JPEG bắt đầu bằng `FF D8 FF`, PNG là `89 50 4E 47`, WebP là `RIFF....WEBP`), sinh tên lưu bằng `UUID` và chép theo luồng với bộ nhớ cố định (hoặc dùng `file.transferTo(path)` nếu lưu cùng ổ đĩa để Tomcat chỉ đổi tên file tạm):

```java
@RestController
@RequestMapping("/seller/products/{productId}/images")
class ProductImageController {
    private static final long MAX_IMAGE_BYTES = 8L * 1024 * 1024;
    private final ImageStorage storage;

    ProductImageController(ImageStorage storage) {
        this.storage = storage;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<ImageDto> upload(
            @PathVariable long productId,
            @RequestPart("file") MultipartFile file) throws IOException {
        if (file.isEmpty()) {
            throw new InvalidUploadException("File rỗng");
        }
        if (file.getSize() > MAX_IMAGE_BYTES) {
            throw new InvalidUploadException("Ảnh tối đa 8 MB");
        }

        ImageType type = detectType(file);
        String key = "products/%d/%s.%s".formatted(productId, UUID.randomUUID(), type.extension());
        try (InputStream in = file.getInputStream()) {
            storage.save(key, in, file.getSize(), type.mimeType()); // Chép theo luồng, không gọi getBytes()
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(new ImageDto(key, type.mimeType()));
    }

    private static ImageType detectType(MultipartFile file) throws IOException {
        byte[] head = new byte[12];
        int read;
        try (InputStream in = file.getInputStream()) {
            read = in.readNBytes(head, 0, head.length);
        }
        return ImageType.fromMagicBytes(Arrays.copyOf(head, read))
                .orElseThrow(() -> new InvalidUploadException("Chỉ nhận ảnh JPEG, PNG hoặc WebP"));
    }
}
```

Với ảnh từ người dùng trên production, bước phòng thủ chắc chắn hơn magic bytes là **giải mã rồi mã hoá lại (resize/re-encode)** bằng thư viện xử lý ảnh: vừa loại bỏ dữ liệu lạ nhúng cuối file lẫn metadata EXIF (toạ độ GPS của người chụp), vừa nhớ kiểm tra kích thước điểm ảnh (ví dụ tối đa `6000 × 6000`) trước khi giải mã để chặn **decompression bomb** (file nén vài MB bung ra hàng GB RAM).

Bắt `MaxUploadSizeExceededException` trong `@RestControllerAdvice` để trả về mã lỗi có cấu trúc giúp app mobile hiển thị đúng thông báo:

```java
@RestControllerAdvice
class UploadErrorHandler {

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ProblemDetail tooLarge(MaxUploadSizeExceededException ex) {
        var pd = ProblemDetail.forStatusAndDetail(
                HttpStatus.PAYLOAD_TOO_LARGE, "File vượt quá kích thước cho phép");
        pd.setProperty("code", "FILE_TOO_LARGE");
        return pd;
    }

    @ExceptionHandler(InvalidUploadException.class)
    ProblemDetail invalid(InvalidUploadException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        pd.setProperty("code", "INVALID_FILE");
        return pd;
    }
}
```

### 2.3 Kiểm thử upload (và lý do `MockMvc` không bắt được lỗi 413)

`MockMvc` với `MockMultipartFile` chạy qua giả lập Servlet mà bỏ qua hoàn toàn bước phân tích multipart của Tomcat, nên bạn có thể truyền file 100 MB vào `MockMvc` mà test vẫn pass. Dùng `MockMvc` để test logic chặn file HTML đổi đuôi `.jpg`, còn để kiểm chứng giới hạn `max-file-size` (413) bắt buộc dùng `@SpringBootTest(webEnvironment = RANDOM_PORT)` kèm HTTP client thật:

```java
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.servlet.multipart.max-file-size=1MB", "server.tomcat.max-swallow-size=5MB"})
class UploadSizeLimitIT {
    @LocalServerPort int port;

    @Test
    void oversizedUploadReturns413WithErrorCode() {
        var body = new LinkedMultiValueMap<String, Object>();
        body.add("file", new ByteArrayResource(new byte[2 * 1024 * 1024]) {
            @Override public String getFilename() { return "huge.jpg"; }
        });
        RestClient client = RestClient.create("http://localhost:" + port);

        var res = client.post().uri("/seller/products/42/images")
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(body)
                .exchange((req, resp) -> resp.getStatusCode());

        assertThat(res).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
    }
}
```

## 3. Download đúng chuẩn, Stream dữ liệu lớn và Presigned URL

### 3.1 Download hoá đơn tiếng Việt, hỗ trợ Range (206) và chống IDOR

Không bao giờ ghép tay header `Content-Disposition`. Hãy dùng builder `ContentDisposition` của Spring — nó tự sinh cả `filename*=UTF-8''...` (chuẩn RFC 6266/5987 cho trình duyệt hiện đại) lẫn `filename` dự phòng, tránh méo dấu tiếng Việt lẫn lỗ hổng header injection khi tên file có dấu `"` hay ký tự xuống dòng:

```java
@RestController
class InvoiceController {
    private final InvoiceService invoices;

    InvoiceController(InvoiceService invoices) {
        this.invoices = invoices;
    }

    @GetMapping("/orders/{orderId}/invoice")
    ResponseEntity<Resource> download(
            @PathVariable long orderId,
            @AuthenticationPrincipal ShopUser user) {
        // Kiểm tra chủ sở hữu đơn hàng trước khi trả file -> chống lỗ hổng IDOR
        Path pdf = invoices.pdfPathFor(orderId, user.customerId());

        ContentDisposition cd = ContentDisposition.attachment()
                .filename("Hóa đơn ShopNow " + orderId + ".pdf", StandardCharsets.UTF_8)
                .build();

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
                .header("X-Content-Type-Options", "nosniff") // Trình duyệt không tự đoán MIME thành HTML
                .contentType(MediaType.APPLICATION_PDF)
                .body(new FileSystemResource(pdf));          // Tự đặt Content-Length + hỗ trợ Range 206
    }
}
```

Điểm lợi lớn của **`FileSystemResource`** (hoặc các `Resource` đọc lại được nhiều lần): Spring MVC tự thêm `Accept-Ranges: bytes`; khi client gửi `Range: bytes=0-99` (tải dở nối tiếp hoặc tua video), Spring tự trả `206 Partial Content` kèm `Content-Range: bytes 0-99/1000`. Ngược lại, `InputStreamResource` chỉ đọc một lần và không biết độ dài trước nên không hỗ trợ Range.

Về bảo mật khi phục vụ lại file người dùng upload (ảnh sản phẩm, tài liệu): **phục vụ từ domain riêng** (`img.shopnow-cdn.vn`) tách biệt cookie với domain ứng dụng chính, kèm `Content-Type` do server xác định, `X-Content-Type-Options: nosniff` và luôn dùng `attachment` cho file không phải ảnh.

### 3.2 Xuất báo cáo CSV lớn bằng `StreamingResponseBody`

Với báo cáo 2 triệu dòng sinh ra động từ database, gom vào `StringBuilder` hay `byte[]` sẽ làm nổ heap. **`StreamingResponseBody`** chuyển request sang **Servlet async** — trả ngay thread Tomcat về pool và chạy callback `writeTo(OutputStream)` trên `applicationTaskExecutor`:

```java
@GetMapping("/admin/reports/orders.csv")
ResponseEntity<StreamingResponseBody> exportOrders(@RequestParam YearMonth month) {
    reportAccess.checkCanExport(month); // BẮT BUỘC kiểm tra quyền/tham số TRƯỚC khi trả stream

    StreamingResponseBody body = out -> {
        var writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        writer.write('\uFEFF'); // BOM để Excel mở đúng tiếng Việt UTF-8
        writer.write("Mã đơn,Khách hàng,Tổng tiền (VND)\n");
        orderExporter.forEachOrderIn(month, row -> writeLine(writer, row)); // Đọc cursor từng lô
        writer.flush(); // Chỉ flush, KHÔNG close() vì Spring quản lý stream response
    };

    ContentDisposition cd = ContentDisposition.attachment()
            .filename("Đơn hàng " + month + ".csv", StandardCharsets.UTF_8)
            .build();
    return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
            .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
            .body(body);
}
```

Ba điểm cần cấu hình kèm `StreamingResponseBody`:
- Đặt `spring.mvc.async.request-timeout: 5m` trong `application.yml` vì mặc định async timeout của Tomcat chỉ 30 giây sẽ cắt ngang báo cáo đang xuất.
- Kiểm tra toàn bộ quyền và tham số **trước** khi trả `StreamingResponseBody`: một khi đã ghi byte đầu tiên ra response, HTTP status `200 OK` đã đi xuống client, lỗi xảy ra giữa chừng không thể đổi thành 500 mà chỉ để lại một file bị cụt.
- Dùng `Semaphore` giới hạn số lần xuất báo cáo đồng thời (ví dụ tối đa 3) để tránh vài request export chiếm cạn connection database.

### 3.3 File rất lớn hoặc tải cao: Upload thẳng lên Object Storage bằng Presigned URL

Khi người bán tải video 500 MB hay lưu lượng upload lớn, cho file đi qua Spring Boot sẽ giữ chặt băng thông và kết nối của ứng dụng suốt nhiều phút. Mô hình đúng là để backend chỉ cấp **Presigned URL** ngắn hạn (S3/MinIO), client đẩy thẳng lên storage rồi worker hậu kỳ kiểm tra:

```flow
title: Upload video 500 MB trực tiếp lên Object Storage bằng Presigned URL
actors: App người bán, ShopNow API, Object Storage, Worker kiểm tra
App người bán -> ShopNow API: POST /videos/upload-url {size, contentType} | Chỉ gửi metadata, chưa đẩy file.
ShopNow API -> ShopNow API: kiểm tra quyền, giới hạn size, sinh key pending/<uuid>
ShopNow API --> App người bán: presigned PUT URL (hết hạn sau 10 phút) | Khóa chặt đúng key và phương thức PUT.
App người bán -> Object Storage: PUT video 500 MB trực tiếp | Không đi qua băng thông hay thread của API.
Object Storage --> App người bán: 200 OK
App người bán -> ShopNow API: POST /videos/complete {key}
ShopNow API -> Worker kiểm tra: đẩy job kiểm tra định dạng thật & quét mã độc
Worker kiểm tra -> Object Storage: hợp lệ -> chuyển sang approved/<uuid> | Chỉ vùng approved/ được CDN phục vụ.
note Object Storage: Lifecycle rule tự xoá file trong pending/ sau 24 giờ nếu client bỏ dở
```

Chiều download file nằm trên object storage cũng tương tự: backend kiểm tra quyền chủ sở hữu rồi trả `302 Found` tới một presigned GET URL ngắn hạn (có sẵn Range và băng thông của storage/CDN).

## 4. Bẫy thường gặp và sự cố

### 4.1 Gọi `file.getBytes()` hoặc dựng cả file báo cáo trong heap

- **Triệu chứng:** Heap tăng dựng đứng và nổ `OutOfMemoryError` khi vài người dùng cùng upload/export file lớn; pod restart kéo chết toàn bộ request đang chạy cùng lúc.
- **Nguyên nhân:** `file.getBytes()`, `ByteArrayResource` hoặc ghép báo cáo vào `StringBuilder` nạp toàn bộ dung lượng file nhân với số request đồng thời vào RAM.
- **Cách phát hiện:** Phân tích heap dump thấy các mảng `byte[]` khổng lồ; tìm kiếm `.getBytes()` trên kiểu `MultipartFile` trong codebase.
- **Cách sửa:** Đọc upload qua `getInputStream()` hoặc `transferTo(Path)`; trả download bằng `FileSystemResource` hoặc `StreamingResponseBody`.

### 4.2 Tin `getOriginalFilename()` và `getContentType()` do client gửi

- **Triệu chứng:** Kẻ tấn công ghi đè file hệ thống qua tên `../../config.yml`, hai người upload trùng tên `avatar.jpg` đè mất ảnh nhau, hoặc file HTML/SVG đổi đuôi `.jpg` chạy mã độc XSS trên trình duyệt người dùng.
- **Nguyên nhân:** Tên file và `Content-Type` là chuỗi văn bản trong request do client toàn quyền giả mạo, Tomcat không kiểm chứng nội dung thật.
- **Cách phát hiện:** Kiểm thử bảo mật (hoặc OWASP ZAP) gửi tên `../../x.txt` và file HTML giả dạng `image/jpeg`.
- **Cách sửa:** Nhận diện bằng magic bytes (tốt nhất decode + re-encode ảnh, kiểm tra kích thước điểm ảnh), server tự sinh tên UUID, phục vụ từ domain riêng với `X-Content-Type-Options: nosniff`.

### 4.3 Ghép chuỗi thủ công cho `Content-Disposition`

- **Triệu chứng:** File tiếng Việt bị đổi tên thành `download` hoặc vỡ font trên Safari/Chrome/Edge; tên chứa dấu ngoặc kép `"` hoặc xuống dòng gây lỗi header.
- **Nguyên nhân:** Tự nối `"attachment; filename=" + name` không mã hoá UTF-8 theo RFC 6266/5987.
- **Cách phát hiện:** Gọi `curl -I` kiểm tra header trả về và test tải file có dấu tiếng Việt trên nhiều trình duyệt.
- **Cách sửa:** Luôn dựng header qua `ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build()`.

### 4.4 Để mặc định `1MB` và quên `max-swallow-size` của Tomcat

- **Triệu chứng:** Người dùng không tải được ảnh chụp điện thoại (~4 MB) và app báo "Lỗi kết nối mạng" thay vì "File quá lớn".
- **Nguyên nhân:** `spring.servlet.multipart.max-file-size` mặc định chỉ `1MB`; khi file vượt tiếp `server.tomcat.max-swallow-size` (mặc định `2MB`), Tomcat ngắt luôn kết nối TCP trước khi gửi kịp phản hồi 413.
- **Cách phát hiện:** Log server xuất hiện `MaxUploadSizeExceededException` trong khi phía client ghi nhận `ECONNRESET` / `SocketException`.
- **Cách sửa:** Cấu hình chủ động `max-file-size`, `max-request-size`, `max-swallow-size` đồng bộ; kiểm tra dung lượng ngay phía client trước khi gửi và trả JSON 413 có mã lỗi rõ ràng.

:::pitfall `MockMvc` không kiểm tra giới hạn upload của Tomcat
`MockMvc` cùng `MockMultipartFile` bỏ qua tầng phân tích multipart của Tomcat nên file 100 MB vẫn lọt tới controller bình thường trong test. Luôn bổ sung ít nhất một integration test `@SpringBootTest(webEnvironment = RANDOM_PORT)` gửi request HTTP thật để khoá chặt cấu hình 413.
:::

## 5. Trade-off và khi nào không dùng

**So sánh phương án Upload:**

| Phương án | Đi qua app? | Bộ nhớ | Phù hợp khi |
|---|---|---|---|
| `MultipartFile.getBytes()` | Có | Tỉ lệ kích thước file × tải | Chỉ file cực nhỏ có giới hạn chặt (vài trăm KB) |
| `MultipartFile` + stream / `transferTo` | Có | Cố định | Ảnh, PDF, CSV vài MB đến vài chục MB |
| **Presigned URL → Object Storage** | **Không** | **Không** | Video, file lớn (trăm MB+), lưu lượng upload cao |

**So sánh phương án Download:**

| Phương án | `Content-Length` | Range (`206`) | Phù hợp khi |
|---|---|---|---|
| `FileSystemResource` | Có | **Có (miễn phí)** | File có sẵn trên đĩa cục bộ |
| `InputStreamResource` | Không chắc | Không | Luồng đọc một lần từ SDK/hệ thống khác |
| `StreamingResponseBody` | Không (chunked) | Không | Báo cáo lớn sinh động lúc chạy |
| `302` tới Presigned GET URL | Storage lo | **Có (storage lo)** | File lưu trên S3/MinIO, cần kiểm tra quyền trước khi tải |

**Khi nào KHÔNG cho file đi qua Spring Boot:** File tĩnh công khai (ảnh sản phẩm đã duyệt) hãy đưa thẳng lên object storage + CDN; file lớn hàng trăm MB hoặc nhiều người upload cùng lúc hãy dùng presigned URL để không đốt băng thông và thread của ứng dụng.

```text
Upload:
├─ File > vài chục MB hoặc tải upload cao -> Presigned URL + worker quét sau
└─ File nhỏ/vừa -> MultipartFile + stream/transferTo (cấm getBytes)
                   + magic bytes / re-encode + tên UUID

Download:
├─ File có sẵn trên đĩa     -> FileSystemResource (có sẵn Range 206)
├─ File trên object storage -> kiểm tra quyền -> 302 tới Presigned GET URL
├─ Báo cáo lớn sinh động    -> StreamingResponseBody + async timeout + check quyền trước
└─ Luôn có: ContentDisposition UTF-8, nosniff, chống IDOR
```

## 6. Checklist khi Review PR

- **Có chỗ nào gọi `file.getBytes()` hay `Files.readAllBytes()` cho file không giới hạn chặt không?** Đổi sang stream/`transferTo`/`FileSystemResource`.
- **Đường dẫn lưu file có dùng bất kỳ mảnh nào từ `getOriginalFilename()` không?** Phải thay hoàn toàn bằng key/UUID do server sinh.
- **Loại file có chỉ kiểm tra đuôi tên hay `getContentType()` không?** Yêu cầu kiểm tra magic bytes (hoặc giải mã ảnh + giới hạn pixel chống decompression bomb).
- **Header `Content-Disposition` có ghép chuỗi tay không?** Yêu cầu dùng `ContentDisposition.attachment().filename(..., UTF_8)`.
- **Endpoint download có kiểm tra quyền chủ sở hữu (chống IDOR) và gắn `X-Content-Type-Options: nosniff` không?** Với `StreamingResponseBody`, kiểm tra quyền đã chạy *trước* khi trả stream và đã cấu hình `spring.mvc.async.request-timeout` chưa.
- **File ảnh/tài liệu của người dùng có đang bị phục vụ trực tiếp từ cùng domain đăng nhập chính không?** Tách sang domain CDN riêng.

## 7. Góc phỏng vấn

:::interview "Upload file trong Spring Boot hoạt động thế nào? Làm sao nhận file lớn mà không hết bộ nhớ?"
1. Request `multipart/form-data` được **Tomcat** phân tích ngay khi vào `DispatcherServlet` (`resolve-lazily=false`); dữ liệu ghi ra file tạm trên đĩa vì `file-size-threshold` mặc định `0B`. Spring bọc mỗi part thành **`MultipartFile`** (tay cầm trỏ tới file tạm) và tự xoá file tạm khi request kết thúc.
2. Giới hạn mặc định: `max-file-size = 1MB`, `max-request-size = 10MB`; vượt ngưỡng sẽ ném `MaxUploadSizeExceededException` và Spring 6 trả `413 Payload Too Large` trước khi vào controller.
3. Tránh OOM bằng cách **tuyệt đối không gọi `getBytes()`**: chỉ đọc vài byte đầu kiểm tra định dạng rồi chép theo luồng (`getInputStream()`) hoặc gọi `transferTo(Path)`. Với file rất lớn hoặc lưu lượng cao, dùng **Presigned URL** cho client upload thẳng lên object storage.

**Follow-up hay gặp:**
- *"Vì sao test bằng `MockMvc` không phát hiện được file vượt `max-file-size`?"* → Vì `MockMvc` với `MockMultipartFile` bỏ qua tầng phân tích multipart của Tomcat; phải viết integration test `@SpringBootTest(RANDOM_PORT)` với HTTP client thật.
- *"Presigned URL hoạt động thế nào và có bỏ được bước kiểm tra bảo mật không?"* → Backend kiểm tra quyền và cấp URL có chữ ký ngắn hạn gắn chặt với key `pending/<uuid>`; client PUT thẳng lên storage. Storage không quét nội dung giúp bạn, nên vẫn phải có worker đọc kiểm tra định dạng/mã độc rồi mới chuyển sang `approved/` (kèm lifecycle rule dọn file bỏ dở).

**Bị trừ điểm:** nói "tăng `max-file-size` lên 1 GB là nhận được file lớn", hoặc dùng `getBytes()` mà không phân tích giới hạn heap.
:::

:::interview "Làm sao chặn người dùng tải lên file độc hại giả dạng ảnh, và trả file download tiếng Việt + hỗ trợ tải tiếp (Range) ra sao?"
- **Bảo mật upload theo nhiều lớp:** Không tin `getOriginalFilename()` (tránh path traversal) và `getContentType()`. Kiểm tra **magic bytes** (JPEG `FF D8 FF`, PNG `89 50 4E 47`, WebP `RIFF....WEBP`), tốt hơn nữa là giải mã & mã hoá lại ảnh (loại dữ liệu lạ và EXIF/GPS, nhớ kiểm tra số pixel trước để tránh decompression bomb). Server tự sinh tên UUID và phục vụ ảnh từ **domain riêng** kèm `X-Content-Type-Options: nosniff`.
- **Download chuẩn:** Dựng `Content-Disposition` bằng `ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build()` (sinh `filename*` chuẩn RFC 5987). Trả `FileSystemResource` để Spring MVC tự thêm `Accept-Ranges: bytes` và hỗ trợ `206 Partial Content` (`InputStreamResource` không làm được). Luôn kiểm tra quyền chủ sở hữu (chống IDOR). Dữ liệu sinh động lớn dùng `StreamingResponseBody` kèm `spring.mvc.async.request-timeout`.

**Follow-up hay gặp:**
- *"Nếu xảy ra lỗi DB giữa chừng lúc đang stream báo cáo CSV bằng `StreamingResponseBody` thì client nhận được gì?"* → HTTP status `200 OK` và header đã được gửi từ lúc ghi byte đầu tiên nên không thể đổi sang `500`; kết nối bị đóng giữa chừng và client nhận một file CSV bị cụt. Vì vậy phải kiểm tra quyền/tham số trước khi trả stream.
- *"Vì sao phải phục vụ ảnh người dùng tải lên từ một domain riêng?"* → Để tách biệt cookie/origin với domain chính; ngay cả khi một file HTML/SVG chứa script lọt qua kiểm duyệt, script đó cũng không thể đọc session cookie hay gọi API dưới danh nghĩa người dùng.

**Bị trừ điểm:** nói chỉ cần kiểm tra đuôi `.jpg` là đủ, hoặc ghép chuỗi thủ công `"attachment; filename=" + name`.
:::

## Key takeaways

- `MultipartFile` là tay cầm trỏ tới file tạm do Tomcat ghi (`file-size-threshold = 0B`); luôn đọc bằng `getInputStream()` hoặc `transferTo()`, cấm `getBytes()` cho file lớn.
- Giới hạn mặc định `1MB`/file và `10MB`/request (vượt trả 413); đồng bộ thêm `server.tomcat.max-swallow-size` để client nhận 413 rõ ràng thay vì connection reset.
- Tên file và `Content-Type` từ client không tin được: kiểm tra magic bytes (hoặc re-encode ảnh), tự sinh tên UUID và phục vụ file người dùng từ domain riêng có `nosniff`.
- Dùng `ContentDisposition.attachment().filename(name, UTF_8)` cho tên tiếng Việt và `FileSystemResource` để có sẵn HTTP Range (`206 Partial Content`).
- Báo cáo lớn sinh động dùng `StreamingResponseBody` (nhớ tăng `spring.mvc.async.request-timeout` và kiểm tra quyền trước byte đầu tiên); file trăm MB dùng Presigned URL.
