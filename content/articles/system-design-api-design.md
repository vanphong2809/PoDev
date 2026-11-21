---
id: art-system-design-api-design
slug: system-design-api-design
title: "Thiết kế API: tài nguyên, phân trang, lỗi và tiến hoá không phá client"
summary: "API là hợp đồng khó đổi nhất của hệ thống: mô hình tài nguyên, ngữ nghĩa HTTP method và status code, phân trang offset hay cursor, định dạng lỗi Problem Details, việc chạy lâu và versioning."
topic: system-design
subtopic: "Nền tảng"
level: basic
readTimeMin: 19
tags: [api-design, rest, pagination, cursor, problem-details, versioning, backward-compatibility]
updatedAt: 2026-11-22
relatedQuestions: [q-system-design-35]
relatedArticles: [system-design-communication, system-design-idempotency, system-design-webhooks, system-design-id-generation]
---

Code bên trong một service có thể refactor mỗi tuần, nhưng một API đã có client gọi thì gần như đóng băng: ứng dụng mobile cũ vẫn chạy trên điện thoại khách hàng hàng năm trời, đối tác tích hợp không deploy theo lịch của bạn. Vì vậy trong buổi phỏng vấn system design, bước "định nghĩa API" không phải thủ tục: nó cho người phỏng vấn thấy bạn hiểu ai gọi hệ thống, gọi thế nào, và hệ thống sẽ tiến hoá ra sao mà không phá ai.

## 1. API là một hợp đồng

Phần này giải thích vì sao thiết kế API khó hơn viết code, để các quy tắc ở những phần sau có lý do chứ không phải "quy ước cho đẹp".

**API** (Application Programming Interface) ở đây là giao diện qua mạng mà service của bạn mở ra cho client: ứng dụng web, mobile, service khác, đối tác. Nó gồm đường dẫn, phương thức, định dạng dữ liệu vào ra, mã lỗi, và cả những hành vi ngầm như thứ tự phần tử trong danh sách hay thời gian trả lời.

Hình dung API như ổ cắm điện trong nhà. Bạn có thể thay toàn bộ dây điện trong tường, đổi cầu dao, chuyển sang điện mặt trời; miễn là ổ cắm vẫn đúng hình dạng và đúng điện áp, mọi thiết bị vẫn chạy. Đổi hình dạng ổ cắm thì mọi thiết bị phải đổi theo. Phép so sánh dừng ở chỗ ổ cắm có chuẩn quốc gia, còn API của bạn thì bạn tự đặt chuẩn, và chuẩn đó được định nghĩa bởi **mọi thứ client quan sát được**, kể cả những thứ bạn không hề hứa.

Điều cuối cùng có tên gọi riêng là **Hyrum's Law**: khi đủ nhiều người dùng một API, mọi hành vi quan sát được của nó sẽ có người phụ thuộc vào, bất kể tài liệu nói gì. Ví dụ ShopNow từng trả danh sách đơn hàng tình cờ sắp theo id tăng dần; một đối tác viết code lấy phần tử cuối làm "đơn mới nhất". Khi đội backend đổi sang truy vấn khác, thứ tự đổi, và báo cáo của đối tác sai mà không có lỗi nào được ném ra.

Hệ quả thực tế:

- **Thêm thì dễ, bớt và đổi thì khó.** Mỗi trường bạn trả ra là một lời hứa.
- **Quyết định sớm đắt nhất.** Kiểu dữ liệu của id, cách biểu diễn tiền, cách phân trang rất khó đổi sau khi đã có client.
- **API nên phản ánh nghiệp vụ, không phản ánh bảng database.** Bảng có thể tách, gộp, đổi tên; API thì không nên đổi theo.

## 2. Mô hình tài nguyên và ngữ nghĩa HTTP

Phần này trả lời câu hỏi đầu tiên khi thiết kế: client thao tác trên "cái gì" và bằng "động từ" nào.

### 2.1 Tài nguyên là danh từ

Phong cách **REST** tổ chức API quanh **tài nguyên** (*resource*): những danh từ nghiệp vụ có định danh, như đơn hàng, sản phẩm, khách hàng. Đường dẫn chỉ tài nguyên; phương thức HTTP là động từ.

```text
GET    /orders?customerId=42        liệt kê đơn của khách 42
POST   /orders                      tạo đơn mới
GET    /orders/ord_8f3k2            xem một đơn
PATCH  /orders/ord_8f3k2            sửa một phần (ví dụ địa chỉ giao)
GET    /orders/ord_8f3k2/items      tài nguyên con: các dòng hàng
POST   /orders/ord_8f3k2/cancellation   hành động nghiệp vụ: huỷ đơn
```

Dòng cuối là chỗ người mới hay lúng túng. "Huỷ đơn" là một **hành động**, không phải sửa một trường. Nếu cho client `PATCH status=CANCELLED`, bạn buộc client biết luật chuyển trạng thái và mất chỗ để gắn lý do huỷ, hoàn tiền. Mô hình hoá hành động thành một tài nguyên ("một lần huỷ") giữ được ngữ nghĩa REST mà vẫn rõ nghiệp vụ. Nhiều API lớn chọn cách thực dụng hơn là `POST /orders/{id}:cancel` (phong cách của Google API) hoặc `POST /orders/{id}/cancel`; điều quan trọng là **thống nhất** trong toàn bộ API.

### 2.2 Phương thức: an toàn và idempotent

Hai tính chất của phương thức HTTP quyết định client và hạ tầng (proxy, load balancer, thư viện HTTP) được phép làm gì:

- **Safe** (an toàn): không thay đổi trạng thái phía server. Cache và prefetch được.
- **Idempotent**: gọi một lần hay mười lần thì trạng thái cuối cùng như nhau. Thử lại được khi mất kết nối.

| Method | Safe | Idempotent | Dùng cho |
|---|---|---|---|
| `GET` | Có | Có | Đọc |
| `PUT` | Không | Có | Thay thế toàn bộ tài nguyên ở một địa chỉ đã biết |
| `DELETE` | Không | Có | Xoá |
| `PATCH` | Không | Không bắt buộc | Sửa một phần |
| `POST` | Không | Không | Tạo mới, hành động |

`POST /orders` không idempotent: client gửi, mạng đứt trước khi nhận trả lời, client gửi lại thì có thể tạo hai đơn. Cách xử lý chuẩn là **idempotency key** do client sinh và gửi kèm header; bài [Idempotency](system-design-idempotency) đi sâu cơ chế này. Ở bước thiết kế API, bạn chỉ cần nhớ: **mọi `POST` có tác dụng tiền bạc hoặc tạo dữ liệu quan trọng nên nhận idempotency key**.

:::pitfall GET không được thay đổi dữ liệu
Một link `GET /orders/123/confirm` trong email có vẻ tiện, nhưng trình quét link của hộp thư, trình duyệt prefetch hay crawler đều tự gọi `GET`. Đơn hàng bị "xác nhận" khi chưa ai bấm. Hành động thay đổi trạng thái luôn dùng `POST` (hoặc `PUT`/`PATCH`/`DELETE`).
:::

### 2.3 Status code: ít mà đúng

Bạn không cần dùng hết hơn 60 mã HTTP. Một bộ nhỏ, dùng nhất quán, đủ cho client phân nhánh xử lý:

| Mã | Khi nào | Client nên làm gì |
|---|---|---|
| `200 OK` | Đọc hoặc thao tác thành công có body | Dùng kết quả |
| `201 Created` | Tạo mới thành công, kèm header `Location` | Lưu id mới |
| `202 Accepted` | Đã nhận, sẽ xử lý sau | Theo dõi trạng thái |
| `204 No Content` | Thành công, không có body | Không làm gì thêm |
| `400 Bad Request` | Request sai cú pháp hoặc sai dữ liệu | Sửa request, **không** thử lại nguyên văn |
| `401` / `403` | Chưa xác thực / không có quyền | Đăng nhập lại / báo không có quyền |
| `404 Not Found` | Không có tài nguyên | Không thử lại |
| `409 Conflict` | Xung đột trạng thái (đơn đã huỷ, sửa đè phiên bản cũ) | Tải lại trạng thái rồi quyết định |
| `422 Unprocessable Content` | Đúng cú pháp nhưng vi phạm luật nghiệp vụ | Hiện lỗi cho người dùng |
| `429 Too Many Requests` | Vượt hạn mức, kèm `Retry-After` | Chờ rồi thử lại |
| `500` / `503` | Lỗi phía server / tạm thời không phục vụ | Thử lại có backoff (nếu thao tác idempotent) |

Điểm cốt lõi của bảng là cột cuối: **mã 4xx nghĩa là lỗi của client, thử lại nguyên văn vô ích; mã 5xx và 429 nghĩa là có thể thử lại**. Trả `200` kèm `{"success": false}` cho mọi lỗi phá vỡ quy ước này: retry của thư viện HTTP, cảnh báo theo tỉ lệ 5xx, cache của CDN đều hiểu sai.

## 3. Thiết kế dữ liệu vào ra

Phần này đi qua những quyết định nhỏ trong body JSON mà sau này rất đắt để sửa.

### 3.1 Những quy ước nên chốt từ ngày đầu

- **Id là chuỗi**, kể cả khi bên trong là số. JavaScript chỉ biểu diễn chính xác số nguyên tới 2^53 − 1; một id 64 bit kiểu Snowflake gửi dưới dạng số JSON sẽ bị làm tròn ở trình duyệt. Chuỗi cũng cho phép đổi cách sinh id sau này (xem bài [Sinh ID trong hệ phân tán](system-design-id-generation)). Tiền tố như `ord_`, `cus_` giúp đọc log và chặn nhầm loại id.
- **Tiền là số nguyên ở đơn vị nhỏ nhất kèm mã tiền tệ**: `{"amount": 125000, "currency": "VND"}` hoặc `{"amount": 1999, "currency": "USD"}` (19,99 USD). Không dùng số thực: `0.1 + 0.2` không bằng `0.3` ở dạng dấu phẩy động.
- **Thời gian theo ISO 8601 có múi giờ**, mặc định UTC: `"2026-11-22T03:15:00Z"`. Không trả epoch không rõ đơn vị giây hay mili giây.
- **Enum là chuỗi** (`"status": "SHIPPED"`) và client phải chịu được giá trị lạ. Ngày bạn thêm trạng thái `RETURNED`, app cũ không được crash.
- **Một quy ước đặt tên** cho toàn bộ API (`camelCase` hoặc `snake_case`), không trộn.

### 3.2 Bọc kết quả hay không

Hai trường phái: trả thẳng tài nguyên (`{ "id": ..., "status": ... }`) hoặc bọc trong envelope (`{ "data": {...}, "meta": {...} }`). Envelope có ích cho **danh sách** vì cần chỗ đặt thông tin phân trang; với tài nguyên đơn lẻ, trả thẳng là đủ. Quan trọng hơn chọn bên nào là không đổi giữa chừng.

## 4. Phân trang, lọc và sắp xếp

Mọi API trả danh sách đều phải phân trang ngay từ đầu, kể cả khi hôm nay bảng chỉ có 50 dòng. Thêm phân trang sau này là thay đổi phá client: client cũ tưởng mình nhận đủ danh sách.

### 4.1 Offset và cursor

**Offset pagination** dùng `?page=3&size=20` hoặc `?offset=40&limit=20`. Dễ hiểu, cho phép nhảy tới trang bất kỳ. **Cursor pagination** (còn gọi là keyset) trả về một **con trỏ** mờ (*opaque cursor*) đánh dấu vị trí phần tử cuối; trang tiếp theo gửi lại con trỏ đó: `?after=eyJ0IjoiMjAyNi0x...&limit=20`.

```text
 Offset: "bỏ qua 10.000 dòng đầu, lấy 20 dòng"
   DB phải đọc rồi vứt 10.000 dòng  -> càng về sau càng chậm
   Có dòng mới chèn vào đầu  -> trang sau lặp lại phần tử cũ

 Cursor: "lấy 20 dòng có (createdAt, id) nhỏ hơn (t, id) cuối trang trước"
   DB nhảy thẳng tới vị trí nhờ index  -> mọi trang nhanh như nhau
   Dòng mới chèn vào đầu  -> không ảnh hưởng các trang phía sau
```

| | Offset | Cursor |
|---|---|---|
| Nhảy tới trang N | Được | Không (chỉ trước/sau) |
| Hiệu năng trang sâu | Giảm dần | Ổn định |
| Dữ liệu thay đổi trong lúc lật trang | Lặp hoặc sót phần tử | Ổn định |
| Hợp với | Trang quản trị, bảng nhỏ, cần "trang 7/42" | Feed, lịch sử giao dịch, API công khai, đồng bộ dữ liệu |

Con trỏ nên là chuỗi mã hoá (base64 của JSON, có thể ký HMAC) chứ không phải id trần, để server đổi cách sắp xếp mà không phá client. Bài [Index nâng cao](database-index-advanced) giải thích câu SQL keyset và index cần có.

### 4.2 Code: danh sách đơn hàng với cursor

Controller dưới đây trả danh sách đơn của một khách theo thứ tự mới nhất trước. Để ý ba điểm: `limit` bị chặn trên, con trỏ được giải mã thành cặp `(createdAt, id)` để hoà trận khi hai đơn cùng thời điểm, và server lấy dư một phần tử để biết còn trang sau hay không.

```java
@GetMapping("/orders")
public OrderPage listOrders(@RequestParam String customerId,
                            @RequestParam(required = false) String after,
                            @RequestParam(defaultValue = "20") int limit) {
    int size = Math.min(Math.max(limit, 1), 100);          // chặn trên: client không xin 1 triệu dòng
    Cursor cursor = after == null ? Cursor.START : Cursor.decode(after);

    // WHERE customer_id = ? AND (created_at, id) < (?, ?)
    // ORDER BY created_at DESC, id DESC LIMIT size + 1
    List<Order> rows = orderRepository.findPage(customerId, cursor.createdAt(), cursor.id(), size + 1);

    boolean hasMore = rows.size() > size;                   // lấy dư 1 để biết còn trang sau
    List<Order> page = hasMore ? rows.subList(0, size) : rows;
    String next = hasMore ? Cursor.of(page.getLast()).encode() : null;
    return new OrderPage(page.stream().map(OrderDto::from).toList(), next);
}

public record OrderPage(List<OrderDto> data, String nextCursor) {}
```

Client chỉ cần lặp: gọi lần đầu không có `after`, rồi gửi `nextCursor` cho tới khi nó là `null`. Không có tổng số dòng: `COUNT(*)` trên bảng lớn tốn kém, và phần lớn giao diện cuộn vô hạn không cần nó.

### 4.3 Lọc và sắp xếp

Lọc qua query parameter có tên rõ (`?status=SHIPPED&createdFrom=2026-11-01`) và **chỉ cho phép lọc, sắp xếp trên những trường có index hỗ trợ**. Mở `?sort=anyField` cho client tự chọn là mở cửa cho một truy vấn quét toàn bảng mỗi lần ai đó bấm vào tiêu đề cột.

## 5. Lỗi phải đọc được bằng máy

Khi request thất bại, client cần biết ba điều: có nên thử lại không (status code đã nói), lỗi thuộc loại gì để code xử lý, và thông điệp gì để hiện cho người. **RFC 9457 Problem Details** (thay thế RFC 7807 từ năm 2023) chuẩn hoá đúng điều đó với content type `application/problem+json`:

```json
{
  "type": "https://api.shopnow.vn/problems/insufficient-stock",
  "title": "Không đủ hàng",
  "status": 422,
  "detail": "Sản phẩm SKU-1001 chỉ còn 2, bạn đặt 5.",
  "instance": "/orders",
  "code": "INSUFFICIENT_STOCK",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

`type` là định danh ổn định của loại lỗi (client so sánh trên trường này hoặc trên `code`, không so sánh trên câu chữ `detail`). Các trường mở rộng như `code`, `traceId` được phép thêm. `traceId` giúp đội hỗ trợ tìm log khi khách gửi ảnh chụp màn hình lỗi.

Spring Boot 3 hỗ trợ sẵn kiểu `ProblemDetail`. Đoạn dưới ánh xạ một exception nghiệp vụ thành lỗi 422 có `code` riêng; bật `spring.mvc.problemdetails.enabled=true` để các lỗi mặc định của Spring MVC (sai kiểu tham số, thiếu body) cũng trả cùng định dạng.

```java
@RestControllerAdvice
class ApiErrorHandler {
    @ExceptionHandler(InsufficientStockException.class)
    ProblemDetail insufficientStock(InsufficientStockException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "Sản phẩm %s chỉ còn %d, bạn đặt %d.".formatted(ex.sku(), ex.available(), ex.requested()));
        pd.setType(URI.create("https://api.shopnow.vn/problems/insufficient-stock"));
        pd.setTitle("Không đủ hàng");
        pd.setProperty("code", "INSUFFICIENT_STOCK");   // client phân nhánh theo trường này
        return pd;
    }
}
```

Lỗi xác thực dữ liệu nên trả **tất cả** trường sai trong một lần (một mảng `errors` với tên trường và lý do), không phải từng lỗi một khiến người dùng sửa xong ô này mới thấy ô kia sai.

:::pitfall Lộ chi tiết nội bộ trong lỗi
Stack trace, câu SQL, tên bảng, phiên bản thư viện trong body lỗi 500 là thông tin cho kẻ tấn công. Lỗi 5xx chỉ nên trả thông điệp chung kèm `traceId`; chi tiết nằm trong log phía server.
:::

## 6. Việc chạy lâu và thao tác hàng loạt

Không phải thao tác nào cũng xong trong vài trăm mili giây. Xuất báo cáo doanh thu một năm, nhập 50.000 sản phẩm từ file Excel có thể mất vài phút; giữ kết nối HTTP mở chừng ấy thời gian sẽ chạm timeout của load balancer (thường 60 giây) và giữ thread của server.

Mẫu chuẩn là **tài nguyên công việc** (*job resource*):

```text
 POST /exports                 -> 202 Accepted
                                  Location: /exports/exp_71
 GET  /exports/exp_71          -> {"status":"RUNNING","progress":40}
 GET  /exports/exp_71          -> {"status":"DONE","downloadUrl":"..."}
```

Client theo dõi bằng cách hỏi định kỳ, hoặc nhận thông báo khi xong. Với đối tác server, **webhook** (server của bạn gọi URL do đối tác đăng ký khi job xong) là lựa chọn phổ biến; bài [Webhook](system-design-webhooks) đi sâu cách gửi đáng tin và nhận an toàn.

Thao tác hàng loạt (`POST /products:batchCreate` với 500 sản phẩm) cần trả lời câu hỏi mà nhiều API bỏ quên: **một phần tử lỗi thì sao?** Hoặc là tất cả hoặc không (một transaction), hoặc trả kết quả từng phần tử. Chọn một và ghi vào tài liệu.

## 7. Tiến hoá API mà không phá client

Phần này là lý do mục 1 nói API là hợp đồng: bạn sẽ phải đổi nó, và cần biết đổi thế nào là an toàn.

### 7.1 Thay đổi tương thích và không tương thích

| Thay đổi | Tương thích ngược? | Ghi chú |
|---|---|---|
| Thêm endpoint mới | Có | |
| Thêm trường mới vào response | Có, nếu client bỏ qua trường lạ | Client phải là "tolerant reader" |
| Thêm tham số request **tuỳ chọn** có mặc định giữ hành vi cũ | Có | |
| Thêm giá trị enum mới | Có điều kiện | App cũ phải xử lý giá trị lạ |
| Đổi tên hoặc xoá trường | **Không** | |
| Đổi kiểu dữ liệu (số sang chuỗi) | **Không** | |
| Thêm tham số request **bắt buộc** | **Không** | |
| Đổi ý nghĩa một trường, đổi mặc định | **Không** | Nguy hiểm nhất vì không ai thấy lỗi |

**Tolerant reader** là nguyên tắc phía client: chỉ đọc những trường mình cần, bỏ qua trường lạ, không giả định thứ tự. Với Jackson, mặc định của Spring Boot đã tắt `FAIL_ON_UNKNOWN_PROPERTIES`; client tự cấu hình `ObjectMapper` cần giữ như vậy.

### 7.2 Versioning: khi buộc phải phá

Khi thay đổi không tương thích là bắt buộc, bạn mở **phiên bản mới** và chạy song song với bản cũ:

- **Trong đường dẫn**: `/v1/orders`, `/v2/orders`. Dễ thấy, dễ định tuyến ở gateway, dễ cache. Phổ biến nhất.
- **Trong header**: `Accept: application/vnd.shopnow.v2+json` hoặc header riêng. Đường dẫn "sạch" hơn nhưng khó thử bằng trình duyệt và dễ quên khi debug.
- **Theo ngày**: client gắn một phiên bản dạng ngày; server giữ lớp chuyển đổi giữa các phiên bản. Mạnh nhưng tốn công duy trì, thường chỉ thấy ở API công khai lớn.

Versioning theo phiên bản lớn chỉ dùng khi thật cần. Mỗi phiên bản còn sống là một bộ code, test và tài liệu phải duy trì. Phần lớn tiến hoá nên đi đường tương thích ở bảng trên.

### 7.3 Ngừng hỗ trợ có kế hoạch

Bỏ một phiên bản cũ là một quy trình, không phải một commit:

1. Công bố lịch ngừng hỗ trợ, gắn header `Deprecation` (RFC 9745) và `Sunset` (RFC 8594, ghi ngày tắt) vào response của bản cũ.
2. Đo lượng gọi bản cũ theo client (cần định danh client: API key, header `User-Agent` của app có số phiên bản).
3. Liên hệ trực tiếp những client còn gọi nhiều.
4. Với mobile: dùng cơ chế buộc cập nhật app cho phiên bản quá cũ.
5. Tắt theo từng bước (trả lỗi một tỉ lệ nhỏ trước) thay vì tắt hẳn một lúc.

## 8. REST, GraphQL hay gRPC

REST không phải lựa chọn duy nhất. Bảng dưới tóm tắt khi nào chọn gì; bài [Giao tiếp giữa các service](system-design-communication) đi sâu hơn về REST và gRPC giữa service nội bộ.

| | REST + JSON | GraphQL | gRPC |
|---|---|---|---|
| Ai gọi | Mọi loại client, đối tác | Frontend cần nhiều dạng dữ liệu khác nhau | Service nội bộ |
| Điểm mạnh | Đơn giản, cache HTTP, công cụ phổ biến | Client chọn đúng trường cần, một request lấy nhiều tài nguyên | Hợp đồng chặt (Protobuf), nhanh, streaming |
| Điểm yếu | Thừa hoặc thiếu dữ liệu, nhiều lượt gọi | Khó cache, truy vấn đắt khó kiểm soát, phân quyền theo trường | Trình duyệt không gọi trực tiếp được, khó debug bằng mắt |

Một cấu hình phổ biến: gRPC giữa các service, REST cho đối tác và mobile, có thể thêm một tầng **BFF** (Backend for Frontend) hoặc GraphQL cho web nếu giao diện cần ghép dữ liệu từ nhiều service.

## 9. Góc phỏng vấn

Trong bài system design, phần API thường chỉ chiếm 3–5 phút. Mục tiêu là cho thấy bạn nghĩ tới client và tiến hoá, không phải liệt kê hết endpoint.

:::interview Thiết kế API cho chức năng lịch sử đơn hàng của một sàn thương mại điện tử
**Trả lời tốt** đi theo thứ tự: (1) Tài nguyên và thao tác: `GET /v1/orders` lọc theo trạng thái và khoảng thời gian, `GET /v1/orders/{id}`, `POST /v1/orders/{id}/cancellation`. (2) Phân trang bằng cursor theo `(createdAt, id)` vì lịch sử dài và đơn mới liên tục chèn vào đầu; chặn `limit` tối đa 100. (3) Id dạng chuỗi, tiền là số nguyên kèm mã tiền tệ, thời gian ISO 8601 UTC. (4) Huỷ đơn nhận idempotency key; huỷ đơn đã giao trả `409` với Problem Details có `code`. (5) Tiến hoá: chỉ thêm trường, client bỏ qua trường lạ, phiên bản lớn trong đường dẫn khi buộc phải phá.

**Bị trừ điểm:** endpoint kiểu động từ không nhất quán (`/getOrders`, `/doCancel`), trả `200` cho mọi lỗi, danh sách không phân trang, dùng số thực cho tiền, không nhắc gì tới việc client gửi lại request.
:::

Câu hỏi nối tiếp hay gặp: "Nếu đối tác cần đồng bộ toàn bộ đơn hàng mỗi đêm thì sao?" Trả lời tốt nhắc tới cursor ổn định khi dữ liệu thay đổi, lọc theo `updatedAt` để chỉ lấy phần thay đổi, và giới hạn tốc độ riêng cho đối tác.

## Key takeaways

- API là hợp đồng: mọi hành vi client quan sát được đều có thể bị phụ thuộc (Hyrum's Law), nên thêm thì dễ, bớt và đổi thì rất đắt.
- Tài nguyên là danh từ, method là động từ; GET không đổi dữ liệu, POST có tác dụng quan trọng nên nhận idempotency key.
- 4xx là lỗi client, đừng thử lại nguyên văn; 5xx và 429 thử lại có backoff. Lỗi trả theo RFC 9457 Problem Details có code ổn định.
- Id là chuỗi, tiền là số nguyên kèm mã tiền tệ, thời gian ISO 8601 UTC: chốt từ đầu vì đổi sau gần như không thể.
- Phân trang từ ngày đầu; cursor cho danh sách dài và thay đổi liên tục, offset cho trang quản trị cần nhảy trang.
- Tiến hoá bằng thay đổi tương thích và tolerant reader; versioning chỉ khi buộc phá, kèm lịch ngừng hỗ trợ có đo đếm.
