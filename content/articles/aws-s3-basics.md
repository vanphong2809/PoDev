---
id: art-aws-s3-basics
slug: aws-s3-basics
title: "S3 cơ bản: bucket, object, presigned URL và upload file lớn"
summary: "S3 lưu dữ liệu thế nào: bucket, object, key, storage class, nhất quán đọc sau ghi, versioning, lifecycle, chặn truy cập công khai, presigned URL để trình duyệt upload thẳng, multipart upload và các sự cố hay gặp."
topic: aws
subtopic: "Lưu trữ"
level: basic
readTimeMin: 23
tags: [aws, s3, presigned-url, multipart-upload, lifecycle, storage-class]
updatedAt: 2026-11-14
relatedQuestions: [q-aws-12, q-aws-13]
relatedArticles: [aws-iam-basics, aws-fundamentals, aws-shopnow-architecture, aws-kms-secrets]
---

S3 là dịch vụ AWS mà gần như mọi hệ thống đều dùng: ảnh sản phẩm, file người dùng tải lên, bản sao lưu, log, dữ liệu phân tích. Nó đơn giản tới mức dễ dùng sai: cho file đi qua server ứng dụng làm cạn bộ nhớ, để bucket công khai làm lộ dữ liệu khách hàng, hoặc giữ mọi thứ ở lớp lưu trữ đắt nhất mãi mãi. Bài này giải thích S3 hoạt động thế nào và cách dùng nó đúng từ một ứng dụng Spring Boot.

## 1. Tổng quan: S3 là gì và tại sao cần

Mục này trình bày bài toán lưu file của ShopNow và vị trí của S3.

### 1.1 Vấn đề cần giải quyết

ShopNow cho người bán tải ảnh sản phẩm (mỗi ảnh tới 10 MB) và video giới thiệu (tới 500 MB). Phiên bản đầu lưu file vào ổ đĩa của máy chủ ứng dụng. Khi chuyển sang chạy nhiều task ECS, file tải lên task A không có ở task B; khi task bị thay thế, file mất theo. Đội chuyển sang lưu file vào cột `bytea` của PostgreSQL: database phình lên 400 GB, sao lưu mất 6 giờ, truy vấn chậm hẳn.

Thêm nữa, mỗi lần người bán tải video 500 MB, request đi qua ALB vào ứng dụng Spring Boot, ứng dụng đọc cả file vào bộ nhớ rồi mới ghi đi: vài người tải cùng lúc là task hết bộ nhớ và bị kill.

### 1.2 S3 là gì

**Amazon S3** (Simple Storage Service) là dịch vụ lưu trữ **object**: mỗi object là một khối dữ liệu (file) cùng metadata, được định danh bằng một **key** trong một **bucket**. Không có thư mục thật, không có sửa một phần file; bạn ghi cả object, đọc cả hoặc một khoảng byte, xoá cả object. S3 tự lưu dữ liệu dư thừa trên nhiều AZ và được thiết kế cho độ bền rất cao (AWS công bố 11 số 9 cho các lớp lưu trữ nhiều AZ).

Phép so sánh: S3 giống **kho gửi đồ khổng lồ** với tủ không giới hạn: mỗi món đồ có một mã (key), bạn gửi cả món và lấy cả món, không mở ra sửa bên trong được. Kho tự sao thêm bản ở các toà nhà khác. Bạn có thể đưa cho người khác một **phiếu lấy đồ có hạn** (presigned URL) để họ tự gửi hoặc lấy mà không cần bạn đi cùng.

### 1.3 Dùng để làm gì

- File người dùng tải lên: ảnh, video, tài liệu.
- Nội dung tĩnh của website, phục vụ qua CloudFront.
- Sao lưu database, xuất dữ liệu, log lưu trữ lâu dài.
- Hồ dữ liệu (data lake) cho phân tích với Athena, Spark.
- Đầu vào của luồng xử lý sự kiện: file mới tải lên kích hoạt tạo thumbnail.

### 1.4 Vì sao chọn S3 (và khi nào không)

| Cách lưu file | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Ổ đĩa máy chủ (EBS) | Nhanh, quen thuộc | Gắn với một máy, mất khi thay máy, không dùng chung | Dữ liệu tạm của một máy |
| Database (`bytea`, BLOB) | Giao dịch cùng dữ liệu | Database phình, sao lưu chậm, đắt | File rất nhỏ, rất ít |
| EFS (hệ thống file mạng) | Nhiều máy dùng chung như thư mục | Đắt hơn S3, độ trễ cao hơn ổ cục bộ | Phần mềm cần hệ thống file POSIX |
| S3 | Gần như vô hạn, bền, rẻ, có presigned URL, sự kiện, lifecycle | Không sửa một phần, độ trễ mỗi request cao hơn đĩa | File người dùng, sao lưu, nội dung tĩnh |

Khi nào **không** dùng S3: dữ liệu cần sửa từng phần nhỏ liên tục (database); cần độ trễ thấp hàng nghìn lần mỗi giây trên dữ liệu nhỏ (cache hoặc database); phần mềm bắt buộc hệ thống file thật.

### 1.5 Bài viết này đi qua những gì

- Thuật ngữ: bucket, object, key, prefix, storage class, presigned URL.
- Cơ chế: S3 lưu và trả dữ liệu thế nào, nhất quán, bảo vệ truy cập công khai, versioning và lifecycle, presigned URL, multipart upload.
- Thực hành: upload thẳng từ trình duyệt bằng presigned URL, tải xuống có hạn, multipart cho file lớn, lifecycle tiết kiệm chi phí, sự kiện tạo thumbnail.
- Năm sự cố S3 hay gặp.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Bucket | Thùng chứa object, tên duy nhất toàn cầu, thuộc một Region | `shopnow-media-prod` |
| Object | Dữ liệu cùng metadata, tối đa 5 TB | Một ảnh JPEG |
| Key | Tên đầy đủ của object trong bucket | `products/1001/main.jpg` |
| Prefix | Phần đầu của key, dùng như "thư mục" | `products/1001/` |
| Storage class | Lớp lưu trữ với giá và tốc độ truy xuất khác nhau | Standard, Standard-IA, Glacier |
| Versioning | Giữ mọi phiên bản của object khi ghi đè hoặc xoá | Khôi phục ảnh bị xoá nhầm |
| Lifecycle rule | Quy tắc tự chuyển lớp hoặc xoá object theo tuổi | Sau 30 ngày chuyển sang IA |
| Presigned URL | URL có chữ ký, cho phép một thao tác trong thời gian giới hạn | Upload ảnh trong 5 phút |
| Multipart upload | Chia object lớn thành nhiều phần tải song song | Video 500 MB |
| Block Public Access | Thiết lập chặn mọi cách làm bucket thành công khai | Bật ở mức account |

Mô hình tư duy: **S3 là một bảng băm khổng lồ** từ (bucket, key) tới object, truy cập qua HTTP. "Thư mục" chỉ là quy ước đặt tên key có dấu `/`. Mọi thao tác là một request HTTP có ký, và mỗi request có giá.

## 3. Cơ chế hoạt động

Mục này đi qua cách S3 lưu dữ liệu, cách giữ an toàn, và hai cơ chế quan trọng cho ứng dụng: presigned URL và multipart upload.

### 3.1 Ghi, đọc và mức nhất quán

Khi ứng dụng gọi `PutObject`:

1. Request HTTP có chữ ký SigV4 tới endpoint S3 của Region.
2. S3 kiểm tra quyền (IAM của người gọi, bucket policy), ghi dữ liệu dư thừa trên nhiều AZ (với các lớp nhiều AZ), rồi mới trả `200 OK`.
3. Từ tháng 12/2020, S3 bảo đảm **nhất quán mạnh đọc sau ghi**: ngay sau khi `PutObject` thành công, mọi `GetObject` và `ListObjects` đều thấy phiên bản mới, kể cả ghi đè và xoá. Trước đó, ghi đè và xoá chỉ nhất quán dần, và nhiều tài liệu cũ vẫn mô tả hành vi cũ.
4. Ghi đồng thời cùng một key: bản ghi có thời điểm muộn nhất thắng; S3 không có khoá. Từ 2024, S3 hỗ trợ ghi có điều kiện (`If-None-Match`, `If-Match`) để tránh ghi đè ngoài ý muốn.

Giới hạn tốc độ: mỗi **prefix** chịu được ít nhất 3.500 request ghi và 5.500 request đọc mỗi giây; S3 tự chia nhỏ phân vùng khi tải tăng dần. Tải tăng đột ngột lên một prefix có thể nhận lỗi `503 Slow Down` trong lúc S3 điều chỉnh.

**Hệ quả thực tế:** không cần hack "đợi vài giây sau khi ghi" như hướng dẫn cũ; nhưng cần thiết kế key để tải trải trên nhiều prefix khi lưu lượng rất lớn, và retry có backoff với `503`.

### 3.2 Bảo vệ khỏi truy cập công khai

S3 có nhiều cơ chế cấp quyền chồng lên nhau: IAM policy của người gọi, **bucket policy**, ACL của bucket và object (cơ chế cũ), và **Block Public Access** ở mức bucket và account. Các mặc định hiện nay đã an toàn hơn trước nhiều:

- Từ tháng 4/2023, bucket mới mặc định bật Block Public Access và tắt ACL (chế độ Object Ownership "bucket owner enforced").
- Từ tháng 1/2023, mọi object mới được mã hoá mặc định phía server (SSE-S3).

Block Public Access thắng mọi policy và ACL cho phép công khai. Muốn phục vụ ảnh cho người dùng, cách đúng là qua **CloudFront** với Origin Access Control (CloudFront được phép đọc bucket, bucket vẫn riêng tư), hoặc presigned URL cho nội dung riêng.

**Hệ quả thực tế:** bật Block Public Access ở mức **account**, không chỉ từng bucket; không bao giờ "tạm mở public" để chia sẻ file.

### 3.3 Versioning, lifecycle và storage class

**Versioning** giữ mọi phiên bản: ghi đè tạo phiên bản mới, xoá chỉ thêm một "delete marker"; khôi phục bằng cách xoá marker hoặc đọc phiên bản cũ. Đổi lại, dung lượng tăng theo số phiên bản, nên versioning phải đi kèm lifecycle xoá phiên bản cũ.

**Storage class** đánh đổi giá lưu trữ với giá và tốc độ truy xuất:

| Lớp | Dùng cho | Đặc điểm (rút gọn) |
|---|---|---|
| Standard | Dữ liệu dùng thường xuyên | Giá lưu cao nhất, không phí truy xuất |
| Intelligent-Tiering | Không đoán được tần suất | Tự chuyển lớp theo truy cập, có phí theo dõi nhỏ mỗi object |
| Standard-IA, One Zone-IA | Ít truy cập nhưng cần nhanh | Rẻ hơn khi lưu, có phí mỗi GB truy xuất, thời gian lưu tối thiểu |
| Glacier Instant Retrieval | Lưu trữ, thỉnh thoảng cần ngay | Rất rẻ khi lưu, truy xuất đắt hơn |
| Glacier Flexible Retrieval, Deep Archive | Lưu trữ dài hạn | Rẻ nhất, khôi phục mất từ phút tới hàng giờ |

**Lifecycle rule** tự chuyển object sang lớp rẻ hơn theo tuổi, xoá object hết hạn, xoá phiên bản cũ, và huỷ multipart upload dở dang.

**Hệ quả thực tế:** chọn lớp theo tần suất đọc thật; các lớp IA và Glacier có thời gian lưu tối thiểu và phí truy xuất, chuyển object nhỏ hoặc hay đọc sang đó có thể **đắt hơn**.

### 3.4 Presigned URL: cho người khác thao tác thay bạn

**Presigned URL** là URL của một thao tác S3 (PUT hoặc GET một key cụ thể) đã được ký sẵn bằng credential của ứng dụng, kèm thời hạn. Ai cầm URL đều làm được đúng thao tác đó tới khi hết hạn, không cần credential AWS. Luồng upload ảnh của ShopNow:

1. Trình duyệt gọi API ShopNow: "tôi muốn tải `main.jpg`, 3 MB, kiểu `image/jpeg`".
2. Ứng dụng kiểm tra quyền nghiệp vụ (người bán sở hữu sản phẩm), sinh key (không dùng tên file của người dùng), ký URL PUT có hạn 5 phút, trả về.
3. Trình duyệt PUT file **thẳng lên S3** bằng URL đó; file không đi qua ứng dụng.
4. S3 phát sự kiện `ObjectCreated`, kích hoạt xử lý (tạo thumbnail, quét virus).
5. Trình duyệt báo ứng dụng đã tải xong; ứng dụng kiểm tra object tồn tại rồi lưu metadata vào database.

```flow
title: Upload thẳng lên S3 bằng presigned URL, file không đi qua ứng dụng
actors: Trình duyệt, API ShopNow, S3, Lambda thumbnail
Trình duyệt -> API ShopNow: POST /uploads {sản phẩm 1001, image/jpeg, 3 MB}
API ShopNow -> API ShopNow: kiểm tra quyền, sinh key products/1001/7c1e.jpg, ký URL PUT hạn 5 phút | Ký cục bộ: không gọi S3.
API ShopNow --> Trình duyệt: presigned URL
Trình duyệt -> S3: PUT file 3 MB lên presigned URL | Băng thông và bộ nhớ của ứng dụng không bị dùng.
S3 --> Trình duyệt: 200 OK
S3 -> Lambda thumbnail: sự kiện ObjectCreated | Tạo ảnh thu nhỏ, ghi vào thumbnails/.
Trình duyệt -> API ShopNow: POST /uploads/7c1e/complete
API ShopNow -> S3: HeadObject kiểm tra tồn tại, kích thước, kiểu | Không tin dữ liệu trình duyệt gửi.
API ShopNow --> Trình duyệt: ảnh đã được gắn vào sản phẩm
```

Ký URL là phép tính cục bộ bằng credential của ứng dụng, không gọi S3. Thời hạn tối đa phụ thuộc credential: với credential tạm thời của role, URL không thể sống lâu hơn phiên của role.

**Hệ quả thực tế:** presigned URL bỏ ứng dụng khỏi đường truyền file, nhưng ứng dụng vẫn phải kiểm soát: key do ứng dụng sinh, hạn ngắn, kiểm tra lại object sau khi tải, và giới hạn kích thước (mục 4.2).

### 3.5 Multipart upload cho file lớn

Một request `PutObject` đơn tối đa 5 GB và nếu đứt giữa chừng thì phải tải lại từ đầu. **Multipart upload** chia file thành nhiều phần:

1. `CreateMultipartUpload` trả về `uploadId`.
2. Tải từng phần (5 MB tới 5 GB mỗi phần, trừ phần cuối; tối đa 10.000 phần) bằng `UploadPart`, song song được; mỗi phần trả về một ETag.
3. `CompleteMultipartUpload` với danh sách số phần và ETag; S3 ghép thành một object.
4. Phần nào lỗi thì tải lại riêng phần đó. Huỷ bằng `AbortMultipartUpload`.

Sơ đồ dưới cho thấy một video 500 MB được tải thành các phần song song và một phần lỗi được tải lại:

```flow
title: Multipart upload: tải song song từng phần, phần lỗi tải lại riêng
actors: Trình duyệt, API ShopNow, S3
Trình duyệt -> API ShopNow: muốn tải video 500 MB
API ShopNow -> S3: CreateMultipartUpload | Nhận uploadId.
API ShopNow --> Trình duyệt: uploadId và 50 presigned URL (mỗi phần 10 MB)
Trình duyệt -> S3: UploadPart 1..50, song song 4 phần một lúc | Mỗi phần trả về một ETag.
S3 -x Trình duyệt: phần 23 lỗi mạng
Trình duyệt -> S3: tải lại riêng phần 23 | Không phải tải lại 500 MB.
Trình duyệt -> API ShopNow: danh sách 50 cặp số phần và ETag
API ShopNow -> S3: CompleteMultipartUpload | S3 ghép thành một object.
S3 --> API ShopNow: object hoàn chỉnh
```

Phần đã tải của một upload chưa hoàn tất vẫn **tính tiền lưu trữ** và không hiện khi liệt kê object; lifecycle rule `AbortIncompleteMultipartUpload` dọn chúng.

**Hệ quả thực tế:** file trên khoảng 100 MB nên dùng multipart (S3 Transfer Manager của SDK tự làm); và luôn có lifecycle dọn upload dở dang.

## 4. Sử dụng trong thực tế

Mục này hiện thực upload, tải xuống và quản lý vòng đời file cho ShopNow với AWS SDK for Java v2.

### 4.1 Tạo bucket an toàn

Terraform cho bucket ảnh sản phẩm:

```hcl
resource "aws_s3_bucket" "media" {
  bucket = "shopnow-media-prod"
}

resource "aws_s3_bucket_public_access_block" "media" {
  bucket                  = aws_s3_bucket.media.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_versioning" "media" {
  bucket = aws_s3_bucket.media.id
  versioning_configuration { status = "Enabled" }
}

resource "aws_s3_bucket_cors_configuration" "media" {
  bucket = aws_s3_bucket.media.id
  cors_rule {
    allowed_methods = ["PUT"]
    allowed_origins = ["https://seller.shopnow.vn"]   # chỉ trang người bán được PUT từ trình duyệt
    allowed_headers = ["content-type"]
    max_age_seconds = 3000
  }
}
```

CORS cần thiết vì trình duyệt PUT từ domain `seller.shopnow.vn` sang domain của S3; thiếu nó, trình duyệt chặn request dù URL hợp lệ. Versioning bảo vệ khỏi xoá nhầm, đi kèm lifecycle ở mục 4.5.

### 4.2 Sinh presigned URL để upload

```java
@Service
public class UploadService {
    private static final long MAX_IMAGE_BYTES = 10 * 1024 * 1024;
    private final S3Presigner presigner;    // bean, tạo một lần: S3Presigner.builder().region(...).build()

    public UploadService(S3Presigner presigner) { this.presigner = presigner; }

    public UploadTicket createImageUpload(long productId, String contentType, long sizeBytes) {
        if (!Set.of("image/jpeg", "image/png", "image/webp").contains(contentType))
            throw new IllegalArgumentException("Định dạng không hỗ trợ");
        if (sizeBytes > MAX_IMAGE_BYTES) throw new IllegalArgumentException("Ảnh tối đa 10 MB");

        String key = "products/%d/%s".formatted(productId, UUID.randomUUID());
        PutObjectRequest put = PutObjectRequest.builder()
            .bucket("shopnow-media-prod").key(key)
            .contentType(contentType)
            .contentLength(sizeBytes)                       // ký kèm: tải khác kích thước sẽ bị từ chối
            .build();
        PresignedPutObjectRequest signed = presigner.presignPutObject(r -> r
            .signatureDuration(Duration.ofMinutes(5))
            .putObjectRequest(put));
        return new UploadTicket(key, signed.url().toString(), signed.signedHeaders());
    }
}
```

Các quyết định: key do server sinh (UUID) để người dùng không ghi đè file người khác hay chèn đường dẫn lạ; `contentType` và `contentLength` nằm trong chữ ký, nên trình duyệt phải gửi đúng header đó, không thể tải file 2 GB lên URL được cấp cho 3 MB; hạn 5 phút đủ cho một lần tải. Trình duyệt phải gửi đúng các header trong `signedHeaders`. Với giới hạn chặt hơn (khoảng kích thước, prefix), S3 có presigned POST với policy, nhưng SDK Java v2 chưa có API dựng sẵn; nhiều đội tự ký hoặc dùng cách trên.

### 4.3 Hoàn tất upload và tải xuống có hạn

Khi trình duyệt báo đã tải xong, ứng dụng kiểm tra object thật:

```java
public void completeUpload(long productId, String key) {
    if (!key.startsWith("products/" + productId + "/")) throw new AccessDeniedException("Key không thuộc sản phẩm");
    HeadObjectResponse head = s3.headObject(b -> b.bucket("shopnow-media-prod").key(key));
    if (head.contentLength() > MAX_IMAGE_BYTES) throw new IllegalStateException("File quá lớn");
    productImageRepository.save(new ProductImage(productId, key, head.contentType(), head.contentLength()));
}

public URI downloadUrl(String key) {    // cho tài liệu riêng tư, ví dụ hoá đơn
    return URI.create(presigner.presignGetObject(r -> r
        .signatureDuration(Duration.ofMinutes(10))
        .getObjectRequest(g -> g.bucket("shopnow-invoices-prod").key(key))).url().toString());
}
```

`headObject` không tải nội dung, chỉ lấy metadata. Ảnh sản phẩm công khai được phục vụ qua CloudFront (bucket vẫn riêng tư); presigned GET chỉ dùng cho tài liệu riêng như hoá đơn, với hạn ngắn vì URL bị chia sẻ thì ai cầm cũng tải được.

### 4.4 Video lớn với S3 Transfer Manager

Với file do server xử lý (ví dụ xuất báo cáo 2 GB), Transfer Manager tự chia multipart và tải song song:

```java
S3AsyncClient async = S3AsyncClient.crtBuilder()            // client CRT tối ưu cho truyền dữ liệu lớn
    .region(Region.AP_SOUTHEAST_1)
    .targetThroughputInGbps(5.0)
    .minimumPartSizeInBytes(16L * 1024 * 1024)               // phần 16 MB
    .build();
S3TransferManager tm = S3TransferManager.builder().s3Client(async).build();

FileUpload upload = tm.uploadFile(u -> u
    .putObjectRequest(p -> p.bucket("shopnow-exports-prod").key("reports/2026-11.csv"))
    .source(Paths.get("/tmp/report-2026-11.csv")));
upload.completionFuture().join();
```

Client CRT cần thêm phụ thuộc `aws-crt`. Với video người bán tải từ trình duyệt, cùng nguyên tắc nhưng ký presigned URL cho từng phần (`UploadPart`) và để trình duyệt tải song song, rồi ứng dụng gọi `CompleteMultipartUpload`.

### 4.5 Lifecycle giảm chi phí

```hcl
resource "aws_s3_bucket_lifecycle_configuration" "media" {
  bucket = aws_s3_bucket.media.id
  rule {
    id     = "cleanup"
    status = "Enabled"
    filter {}
    abort_incomplete_multipart_upload { days_after_initiation = 3 }
    noncurrent_version_expiration { noncurrent_days = 30 }      # giữ phiên bản cũ 30 ngày
  }
  rule {
    id     = "uploads-tmp"
    status = "Enabled"
    filter { prefix = "tmp/" }
    expiration { days = 1 }                                       # file tạm xoá sau 1 ngày
  }
}
```

Ba quy tắc trả lời ba nguồn tốn tiền âm thầm: multipart dở dang, phiên bản cũ do versioning, và file tạm. ShopNow không chuyển ảnh sản phẩm sang IA vì ảnh được đọc thường xuyên qua CloudFront; bucket sao lưu database thì chuyển sang Glacier sau 30 ngày và xoá sau 1 năm. Kiểm chứng bằng **S3 Storage Lens** hoặc báo cáo dung lượng theo lớp lưu trữ mỗi tháng.

### 4.6 Sự kiện S3 kích hoạt xử lý

Cấu hình bucket gửi sự kiện `s3:ObjectCreated:*` với prefix `products/` tới hàng đợi SQS (hoặc thẳng tới Lambda, hoặc EventBridge). Worker đọc hàng đợi, tạo thumbnail, ghi vào `thumbnails/`. Ba lưu ý: sự kiện S3 được giao **ít nhất một lần** nên xử lý phải idempotent (thumbnail ghi đè cùng key là an toàn); không ghi kết quả vào cùng prefix kích hoạt sự kiện, nếu không sẽ tạo vòng lặp vô hạn (Lambda ghi vào `products/` lại kích hoạt chính nó); và đi qua SQS thay vì gọi thẳng Lambda để có DLQ khi xử lý lỗi (bài 2.5).

### 4.7 Kiểm thử không cần account thật

Test tích hợp của ShopNow chạy S3 giả lập bằng LocalStack trong Testcontainers. Client trỏ tới endpoint của container với credential giả, nên test không bao giờ chạm account thật:

```java
@Container
static LocalStackContainer localstack =
    new LocalStackContainer(DockerImageName.parse("localstack/localstack:4.0")).withServices(Service.S3);

S3Client s3 = S3Client.builder()
    .endpointOverride(localstack.getEndpoint())
    .region(Region.of(localstack.getRegion()))
    .credentialsProvider(StaticCredentialsProvider.create(
        AwsBasicCredentials.create(localstack.getAccessKey(), localstack.getSecretKey())))
    .forcePathStyle(true)
    .build();
```

Ba test quan trọng: sinh presigned URL rồi dùng `HttpClient` PUT file đúng kích thước (thành công) và sai kích thước (bị từ chối); `completeUpload` từ chối key không thuộc sản phẩm; worker thumbnail xử lý cùng một sự kiện hai lần vẫn cho kết quả đúng. Giả lập không giống S3 thật ở mọi chi tiết (giới hạn tốc độ, một số mã lỗi, chính sách IAM thường không được kiểm tra), nên bổ sung một test khói chạy trên account staging trong pipeline hằng đêm, với bucket riêng có lifecycle xoá dữ liệu test sau một ngày.

## 5. Bẫy thường gặp và sự cố

### 5.1 Bucket công khai làm lộ dữ liệu khách hàng

- **Triệu chứng:** nhà nghiên cứu bảo mật báo có thể tải hoá đơn của khách hàng bằng URL dự đoán được.
- **Nguyên nhân:** ai đó tắt Block Public Access và thêm bucket policy `"Principal": "*"` để "chia sẻ nhanh" cho đối tác.
- **Phát hiện:** IAM Access Analyzer cho S3 cảnh báo bucket chia sẻ công khai; AWS Config rule.
- **Khắc phục:** bật lại Block Public Access, kiểm tra log truy cập S3 (server access logs hoặc CloudTrail data events) để biết dữ liệu nào đã bị tải.
- **Phòng ngừa:** Block Public Access ở mức account, SCP chặn tắt nó; chia sẻ bằng presigned URL có hạn.

### 5.2 Upload qua ứng dụng làm task hết bộ nhớ

- **Triệu chứng:** task ECS bị kill (`OutOfMemoryError`, exit code 137) khi nhiều người bán tải video cùng lúc.
- **Nguyên nhân:** file đi qua ứng dụng và được đọc cả vào bộ nhớ (`MultipartFile.getBytes()`).
- **Phát hiện:** metric bộ nhớ task tăng vọt trùng với request upload lớn.
- **Khắc phục:** giới hạn kích thước request tạm thời.
- **Phòng ngừa:** presigned URL để trình duyệt tải thẳng lên S3 (mục 4.2); nếu bắt buộc qua ứng dụng, stream thẳng sang S3 thay vì đọc cả file.

### 5.3 Chi phí lưu trữ tăng mãi vì phiên bản cũ và upload dở dang

- **Triệu chứng:** dung lượng bucket theo hoá đơn gấp ba dung lượng mà `aws s3 ls --recursive` cộng lại.
- **Nguyên nhân:** versioning bật nhưng không có lifecycle xoá phiên bản cũ; multipart upload dở dang không bao giờ được huỷ.
- **Phát hiện:** S3 Storage Lens (chỉ số noncurrent version bytes, incomplete multipart upload bytes).
- **Khắc phục:** thêm lifecycle rule như mục 4.5.
- **Phòng ngừa:** module Terraform chuẩn cho bucket luôn kèm lifecycle.

### 5.4 Lambda tạo thumbnail chạy vô hạn

- **Triệu chứng:** số lần gọi Lambda tăng theo cấp số, bucket đầy ảnh `thumb_thumb_thumb_...`, hoá đơn tăng nhanh.
- **Nguyên nhân:** Lambda ghi kết quả vào cùng prefix kích hoạt sự kiện.
- **Phát hiện:** metric `Invocations` của Lambda tăng đột biến; tên object lặp lại.
- **Khắc phục:** tắt trigger (đặt reserved concurrency của Lambda về 0), xoá object thừa.
- **Phòng ngừa:** ghi kết quả vào prefix hoặc bucket khác với nguồn kích hoạt; cảnh báo số lần gọi bất thường.

### 5.5 Liệt kê object liên tục làm chậm và tốn tiền

- **Triệu chứng:** job đồng bộ chạy mỗi phút ngày càng chậm, phí request S3 tăng.
- **Nguyên nhân:** mỗi lần chạy, job gọi `ListObjectsV2` duyệt cả bucket hàng triệu object để tìm file mới (mỗi lần trả tối đa 1.000 key, mỗi lần là một request tính tiền).
- **Phát hiện:** CloudTrail data events hoặc metric request theo loại; thời gian chạy của job tăng theo số object.
- **Khắc phục:** chuyển sang sự kiện S3 (mục 4.6) để biết file mới.
- **Phòng ngừa:** không dùng S3 như một hệ thống file để quét; lưu chỉ mục ở database; với báo cáo định kỳ dùng S3 Inventory.

## 6. Trade-off, so sánh và khi nào không dùng

| Quyết định | Lựa chọn | Đánh đổi |
|---|---|---|
| File đi qua ứng dụng hay presigned URL | Presigned URL | Phải xử lý CORS, kiểm tra lại sau khi tải |
| Phục vụ ảnh công khai | CloudFront + bucket riêng tư | Thêm một dịch vụ, nhưng nhanh hơn, rẻ hơn khi truyền ra Internet |
| Versioning | Bật cho dữ liệu quan trọng | Tốn dung lượng, cần lifecycle |
| Storage class | Theo tần suất đọc đo được | IA/Glacier có phí truy xuất, thời gian lưu tối thiểu |
| Sự kiện tới Lambda hay SQS | SQS ở giữa | Thêm một thành phần, có DLQ và kiểm soát tốc độ |

## 7. Góc phỏng vấn

:::interview "S3 lưu dữ liệu thế nào? Storage class, versioning, lifecycle và mức nhất quán của S3?"
S3 lưu object (dữ liệu và metadata) theo key trong bucket, dư thừa trên nhiều AZ; không sửa một phần object, "thư mục" chỉ là prefix của key. Từ 12/2020 S3 nhất quán mạnh đọc sau ghi, kể cả ghi đè, xoá và liệt kê. Storage class đánh đổi giá lưu với phí và tốc độ truy xuất (Standard, Intelligent-Tiering, IA, Glacier). Versioning giữ mọi phiên bản để khôi phục, cần lifecycle xoá phiên bản cũ; lifecycle còn chuyển lớp theo tuổi, xoá object hết hạn, huỷ multipart dở dang. Bị trừ điểm: nói S3 chỉ nhất quán dần (thông tin cũ).
:::

:::interview "Cho người dùng upload file lớn lên S3 thế nào để không đi qua server?"
Server kiểm tra quyền nghiệp vụ, sinh key, ký presigned URL PUT với hạn ngắn, ký kèm `Content-Type` và `Content-Length`; trình duyệt PUT thẳng lên S3 (bucket cấu hình CORS). File lớn dùng multipart: tạo upload, ký URL cho từng phần, trình duyệt tải song song, server gọi `CompleteMultipartUpload`. Sau khi tải, server `HeadObject` kiểm tra kích thước, kiểu rồi mới lưu metadata; sự kiện S3 qua SQS kích hoạt xử lý; lifecycle dọn upload dở dang. Điểm cộng: nói được vì sao key phải do server sinh.
:::

## Key takeaways

- S3 lưu object theo key trong bucket, nhất quán mạnh đọc sau ghi từ 2020; mỗi request có giá.
- Bật Block Public Access ở mức account; phục vụ nội dung qua CloudFront hoặc presigned URL có hạn.
- Presigned URL cho trình duyệt tải thẳng lên S3; key do server sinh, ký kèm kiểu và kích thước, kiểm tra lại sau.
- File lớn dùng multipart upload; luôn có lifecycle huỷ upload dở dang và xoá phiên bản cũ.
- Sự kiện S3 giao ít nhất một lần; xử lý idempotent và không ghi vào prefix kích hoạt chính nó.
