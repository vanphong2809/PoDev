---
id: art-clean-code-basics
slug: clean-code-basics
title: "Clean Code: đặt tên, hàm, xử lý lỗi và code smell trong Java"
summary: "Thực chiến Clean Code trong Java 21 / Spring Boot 3: đặt tên nói ý định, cấu trúc hàm một mức trừu tượng, nhận diện 10 code smell, refactor an toàn bằng characterization test và xử lý lỗi với Optional, ProblemDetail."
topic: solid-clean
subtopic: "Clean Code"
level: basic
readTimeMin: 25
tags: [clean-code, naming, functions, error-handling, code-smell, refactoring]
updatedAt: 2026-12-12
relatedQuestions: [q-solid-clean-07, q-solid-clean-08, q-solid-clean-20]
relatedArticles: [design-principles-coupling-cohesion, solid-srp-ocp, refactoring-to-patterns]
---

Đi làm backend, tỷ lệ thời gian **đọc code** so với **viết code mới** thường lớn hơn 5:1. Một hàm 300 dòng đầy biến `tmp`, hằng số không tên và khối `catch` rỗng có thể giúp bạn xong ticket nhanh hơn 15 phút hôm nay, nhưng sẽ bắt cả team trả lãi mỗi lần điều tra bug hay thêm tính năng sau đó. Bài này bỏ qua khẩu hiệu chung chung để đi thẳng vào cách refactor một hàm tính đơn hàng "nặng mùi" ở ShopNow, chuẩn hoá xử lý lỗi trong Spring Boot 3 bằng `Optional` và `ProblemDetail`, kèm bộ checklist dùng ngay khi review PR.

*(Đã quen các quy tắc đặt tên cơ bản? Bạn có thể lướt nhanh Mục 1–2.1 rồi tập trung vào Mục 2.2 về characterization test khi refactor legacy code và Mục 3 về xử lý lỗi sạch trong Spring Boot 3.)*

## 1. Bài toán thực tế và bản chất của Clean Code

### 1.1 Nỗi đau trong codebase: hai ngày điều tra cho một dòng sửa lỗi

Đây là đoạn rút gọn của method `process()` dài 320 dòng trong module đơn hàng **ShopNow**, được viết gấp trong một đợt flash sale hai năm trước:

```java
// TRƯỚC KHI DỌN: tên mơ hồ, Map thay kiểu nghiệp vụ, magic number và nuốt exception
public Map<String, Object> process(Map<String, Object> d) {
    List<Map<String, Object>> items = (List<Map<String, Object>>) d.get("items");
    long t = 0;
    for (Map<String, Object> x : items) {
        t += (long) x.get("price") * (int) x.get("qty");
    }
    long f = 0;
    try {
        Long r = rateRepo.find((String) d.get("district"));
        if (r != null) f = t >= 300000 ? 0 : r;
    } catch (Exception e) { } // điểm nổ: lỗi đọc file bị nuốt hoàn toàn!
    long disc = 0;
    if (d.get("voucher") != null) {
        Voucher v = voucherRepo.find((String) d.get("voucher"));
        if (v != null && v.getType().equals("PCT")) disc = t * v.getValue() / 100;
        if (v != null && v.getType().equals("FIX")) disc = v.getValue();
    }
    long tax = Math.round((t - disc) * 0.08);
    Map<String, Object> res = new HashMap<>();
    res.put("total", t - disc + f + tax);
    // ... còn 200 dòng lưu DB, phát hành hoá đơn, gửi email phía dưới
    return res;
}
```

Tháng trước, kế toán đối soát phát hiện hàng trăm đơn hàng giao tỉnh bị tính phí vận chuyển bằng `0`. Một lập trình viên mới mất trọn hai ngày lần log và đọc từng dòng `process()` mới thấy nguyên nhân: file bảng giá bị lỗi I/O lúc cập nhật, khối `catch (Exception e) {}` nuốt sạch lỗi rồi trả `null`, còn nhánh `if` phía sau lại coi `null` là miễn phí vận chuyển. Bản vá chỉ dài vài dòng; gần như toàn bộ hai ngày đó là chi phí **đọc hiểu**.

### 1.2 Bản chất và mô hình tư duy

**Clean Code** không phải là code ngắn nhất hay dùng nhiều cú pháp thông minh nhất. Code sạch là code mà **một đồng nghiệp khác (không phải tác giả)** đọc hiểu đúng ý định trong vài phút và sửa được với rủi ro làm gãy chỗ khác ở mức thấp nhất.

```text
  Chi phí thay đổi = Thời gian đọc hiểu + Thời gian sửa + Rủi ro lỗi
                     ^^^^^^^^^^^^^^^^^^
           (Trong codebase bẩn, phần này chiếm lớn nhất)
```

**Mô hình tư duy "đọc code như đọc báo":** tên class là tiêu đề bài báo, tên method `public` là các đề mục, còn thân hàm private là nội dung chi tiết. Code sạch cho phép người đọc **dừng đọc sớm** — nhìn qua tên hàm cấp cao là hiểu luồng nghiệp vụ, chỉ cần bấm vào hàm con khi đúng bước đó đang gặp bug.

## 2. Đặt tên, viết hàm và refactor code smell an toàn

Phần này đi trọn vòng từ quy tắc đặt tên, thiết kế hàm, nhận diện các **code smell** (dấu hiệu bề mặt gợi ý thiết kế đang có vấn đề) cho tới cách refactor `process()` an toàn mà không làm gãy production.

### 2.1 Đặt tên nói ý định, hàm một mức trừu tượng và comment đúng chỗ

**Đặt tên** là tài liệu duy nhất luôn được compiler và IDE cập nhật theo code:

- **Nói ý định và dùng đúng từ của nghiệp vụ:** `activeCustomers`, `shippingFeeFor(cart)` thay cho `list2`, `calc(c)`. Thống nhất **một khái niệm — một từ** trên toàn codebase (`Order`, `Voucher`, `shippingFee`; không trộn lẫn `Bill`, `Coupon`, `deliveryCost`). Nếu cần comment giải thích một biến, hãy đổi tên biến.
- **Loại từ theo vai trò:** class/biến là danh từ (`OrderQuote`, `invoice`), method là động từ (`placeOrder`, `reserveStock`), biến/hàm `boolean` đọc như câu hỏi (`isPaid`, `hasVoucher`, `canCancel`).
- **Độ dài tỷ lệ với phạm vi sống:** biến vòng lặp ba dòng có thể tên `i`, nhưng field sống suốt vòng đời object hoặc method `public` gọi từ xa cần tên đầy đủ (`pendingRefundAmount`). Tránh viết tắt khó đoán (`custAddr`, `strName`) và tránh tên chung chung vô nghĩa (`OrderHelper`, `DataManager`, `CommonUtil`).

**Viết hàm dễ giữ trọn trong đầu:**

- **Làm một việc (một câu không có chữ "và"):** `validateAndSaveAndNotify` rõ ràng đang ôm ba việc.
- **Một mức trừu tượng, sắp xếp từ trên xuống:** hàm cấp cao đọc như danh sách bước nghiệp vụ (`itemsTotalOf` → `discountFor` → `shippingFeeFor` → `vatOn`), chi tiết nằm ở các hàm `private` ngay bên dưới.
- **Ít tham số và bỏ cờ `boolean`:** từ 3 tham số trở lên nên gom vào một `record` (`QuoteRequest`). Tham số `boolean` gần như luôn là dấu hiệu hàm làm hai việc khác nhau — hãy tách thành hai hàm rõ tên:

```java
// TRƯỚC: nhìn lời gọi calc(cart, true) không ai đoán được true là gì
public long calc(Cart c, boolean f) { /* ... */ }

// SAU: tên nói thẳng ý định, tách hai hành vi thay vì truyền cờ boolean
public Money shippingFeeFor(Cart cart) { /* ... */ }
public Money expressShippingFeeFor(Cart cart) { /* ... */ }
```

- **Command-Query Separation (CQS) — không side effect ẩn:** một hàm chỉ nên **hỏi** (query: trả giá trị, không đổi dữ liệu) hoặc **làm** (command: thay đổi trạng thái). Một hàm tên `isEligibleForVoucher()` nhưng lại ngầm đánh dấu voucher đã dùng là **side effect** (tác dụng phụ ẩn) cực kỳ nguy hiểm.
- **Guard clause thay cho `if` lồng sâu:** kiểm tra điều kiện biên/không hợp lệ ở đầu hàm rồi thoát sớm (`return` hoặc `throw`), giữ luồng chính phẳng ở mức thụt lề thấp nhất.

**Comment chỉ nói *vì sao*, không lặp lại *cái gì*:** giữ comment cho lý do nghiệp vụ đặc biệt (`// Làm tròn xuống nghìn đồng theo ticket FIN-212`), cảnh báo kỹ thuật (`// Không gọi trong @Transactional vì API vận chuyển timeout 10s`), hoặc Javadoc cho API dùng chung. Xoá ngay comment lặp lại code (`// tăng biến đếm`), comment đóng ngoặc và code bị comment lại "phòng khi cần" (Git đã lưu toàn bộ lịch sử).

### 2.2 Nhận diện code smell và refactor `process()` có test bảo vệ

**Code smell** là câu hỏi cần xem xét, không phải bản án tự động — quyết định có sửa hay không phụ thuộc tần suất vùng code đó bị đụng tới. Khi review PR, gọi đúng tên 10 smell phổ biến dưới đây giúp team trao đổi cực nhanh:

| Code smell | Dấu hiệu nhận diện | Hướng xử lý thực dụng |
|---|---|---|
| **Long method** | Hàm dài cả trăm dòng, nhiều đoạn có comment tiêu đề | Extract Method theo từng khối có nghĩa |
| **God class** | Class nghìn dòng, constructor 10+ dependency | Tách theo actor (xem [SRP và OCP](solid-srp-ocp)) |
| **Long parameter list** | 5–8 tham số, nhiều cái cùng kiểu `String`/`long` | Gom thành `record` tham số hoặc Builder |
| **Primitive obsession** | Tiền là `long`, email là `String`, giỏ hàng là `Map` | Dùng Value Object tự kiểm tra (`Money`, `Email`) |
| **Data clumps** | Nhóm `street, district, city` luôn đi cặp với nhau | Gom thành `record Address` |
| **Feature envy** | Hàm đọc 4–5 getter của class khác để tự tính | Chuyển hàm về class sở hữu dữ liệu |
| **Shotgun surgery** | Đổi một luật nhỏ phải mở 5–6 file | Gom tri thức nghiệp vụ về một chỗ |
| **Duplicated code** | Cùng một quy tắc kinh doanh bị chép nhiều nơi | Gộp khi cùng nguồn tri thức (xem [DRY](design-principles-coupling-cohesion)) |
| **Magic number / string** | `300000`, `0.08`, `"PCT"` rải khắp nơi | Hằng số có tên, `enum`, cấu hình |
| **Dead code** | Hàm không ai gọi, đoạn code bị comment bỏ | Xoá thẳng (Git giữ lịch sử) |

Nguyên tắc vàng khi refactor một hàm legacy 300 dòng chưa có test: **Bước 0 luôn là khoá hành vi hiện tại bằng characterization test** (test ghi nhận kết quả đang chạy — kể cả hành vi bug hiện hữu — để tách bạch bước *refactor cấu trúc* với bước *sửa logic*):

```java
@ParameterizedTest
@CsvSource({
    // itemsTotal, district, voucher, expectedTotal
    "250000, Q1, ,      300000", // 250k + ship 30k + VAT 8% trên 250k (20k)
    "400000, Q1, ,      432000", // freeship từ 300k
    "400000, Q1, PCT10, 388800",
    "400000, CT, ,      432000"  // quận lỗi bảng giá: đang ra phí 0 (ghi nhận trước, sửa ở commit sau)
})
void locksCurrentBehaviourBeforeRefactoring(long itemsTotal, String district,
                                            String voucher, long expected) {
    assertThat(process(requestOf(itemsTotal, district, voucher)).get("total"))
        .isEqualTo(expected);
}
```

Sau khi có lưới test bảo vệ, đi từng nhịp nhỏ bằng phím tắt tự động của IDE (`Rename`, `Extract Method`, `Introduce Constant`) và chạy test sau mỗi bước:

```flow
title: Nhịp refactor an toàn: bước nhỏ, IDE tự động, test xanh mới commit
actors: Dev, IntelliJ IDEA, JUnit Test, Git
Dev -> IntelliJ IDEA: Rename biến t thành itemsTotal | Thao tác tự động, không sót chỗ dùng.
Dev -> JUnit Test: chạy characterization test
JUnit Test --> Dev: xanh | Hành vi chưa thay đổi.
Dev -> Git: commit "refactor: đặt lại tên biến trong process()"
Dev -> IntelliJ IDEA: Extract Method khối tính phí thành shippingFeeFor()
Dev -> JUnit Test: chạy lại test
JUnit Test -x Dev: đỏ ở ca số 2 | Bước vừa tách đã làm lệch logic.
Dev -> Git: revert bước vừa làm | Làm lại bằng bước nhỏ hơn thay vì vá chắp.
note: Tách riêng commit refactor (không đổi hành vi) khỏi commit sửa bug
```

**Sau khi refactor**, phần tính giá của `process()` trở nên phẳng, nói đúng ngôn ngữ nghiệp vụ và đọc từ trên xuống như một đoạn văn:

```java
// SAU KHI REFACTOR: có kiểu nghiệp vụ rõ ràng, hằng số có tên, một mức trừu tượng
private static final Money FREE_SHIPPING_THRESHOLD = Money.vnd(300_000);
private static final BigDecimal VAT_RATE = new BigDecimal("0.08");

public OrderQuote quote(QuoteRequest request) {
    Money itemsTotal = itemsTotalOf(request.items());
    Money discount = discountFor(request.voucherCode(), itemsTotal);
    Money shippingFee = shippingFeeFor(request.district(), itemsTotal);
    Money tax = vatOn(itemsTotal.minus(discount));
    return new OrderQuote(itemsTotal, discount, shippingFee, tax);
}

private Money itemsTotalOf(List<QuoteItem> items) {
    return items.stream()
        .map(QuoteItem::lineTotal)
        .reduce(Money.ZERO, Money::plus);
}

private Money shippingFeeFor(String district, Money itemsTotal) {
    if (itemsTotal.isAtLeast(FREE_SHIPPING_THRESHOLD)) {
        return Money.ZERO; // guard clause: đủ ngưỡng freeship thì thoát sớm
    }
    return shippingRates.rateFor(district);
}

private Money vatOn(Money taxable) {
    return taxable.times(VAT_RATE).roundToDong();
}
```

Ba điểm thay đổi mang lại giá trị lớn nhất: thay `Map<String, Object>` bằng `QuoteRequest` / `OrderQuote` để compiler kiểm soát key; thay `long` bằng `Money` để chặn nhầm lẫn giữa tiền và số lượng; và rút toàn bộ phần lưu đơn/gửi email ra service/listener riêng theo [SRP và OCP](solid-srp-ocp).

## 3. Xử lý lỗi sạch: không trả `null`, không nuốt exception

Một tên biến xấu chỉ làm đồng nghiệp mất thời gian đọc; còn xử lý lỗi cẩu thả sẽ biến sự cố kỹ thuật thành dữ liệu sai âm thầm trên production (xem thêm nền tảng tại [Xử lý exception](java-exception-handling)).

### 3.1 Vì sao `null` và khối `catch` rỗng nguy hiểm nhất

Sơ đồ dưới đây tái hiện đúng chuỗi sự cố ở Mục 1.1: lỗi xảy ra ở tầng đọc file nhưng bị nuốt sạch và chỉ bị phát hiện hai ngày sau qua đối soát tài chính:

```flow
title: Nuốt exception và trả null biến lỗi I/O thành đơn miễn phí sai
actors: OrderController, OrderService, ShippingRateRepo, File bảng giá
OrderController -> OrderService: placeOrder(cart) | Đơn giao tới Cần Thơ.
OrderService -> ShippingRateRepo: findRate("CT")
ShippingRateRepo -> File bảng giá: đọc bảng giá quận
File bảng giá -x ShippingRateRepo: IOException: file đang bị ghi đè | Sự cố thật xảy ra tại đây.
ShippingRateRepo --> OrderService: null | catch (Exception e) {} return null; nuốt lỗi, không log.
OrderService -> OrderService: rate == null -> phí = 0 | Nhánh cũ hiểu null là miễn phí vận chuyển.
OrderService --> OrderController: 200 OK (phí = 0) | Khách vẫn đặt được đơn sai giá.
note: Báo lỗi ngay tại nguồn giúp thời gian điều tra giảm từ 2 ngày xuống 5 phút
```

Năm nguyên tắc xử lý lỗi thực chiến trong Java / Spring Boot:

1. **Không nuốt exception:** chỉ `catch` khi bạn thực sự làm được việc có ích (retry, fallback có chủ đích kèm log, hoặc bọc sang exception mang ngữ cảnh mới và **giữ nguyên cause gốc**). Không bao giờ viết `catch (Exception e) {}` hay chỉ `e.printStackTrace()`.
2. **Không trả `null` để báo "không có" hay "lỗi":** trả **collection rỗng** (`List.of()`) thay cho `null` với danh sách; trả **`Optional<T>`** khi "không tìm thấy" là kết quả nghiệp vụ bình thường (`findByEmail`); ném **exception có ngữ cảnh** khi có lỗi thật.
3. **Fail fast ngay tại cửa vào:** kiểm tra điều kiện bất biến ngay trong compact constructor của `record` / value object (`Objects.requireNonNull`, `amount >= 0`) để object sai không bao giờ lọt sâu vào hệ thống.
4. **Phân biệt lỗi nghiệp vụ và lỗi kỹ thuật:** "quận chưa hỗ trợ giao hàng" hay `InsufficientStockException` là lỗi nghiệp vụ (trả 4xx rõ mã lỗi cho client); "mất kết nối DB / lỗi I/O bảng giá" là lỗi kỹ thuật (log stack trace **một lần duy nhất** ở tầng biên, bật alert, trả 5xx).
5. **Unchecked exception và Spring `@Transactional`:** mặc định trong Spring, transaction chỉ tự động rollback với `RuntimeException` và `Error`, không rollback với checked exception (trừ khi khai báo `rollbackFor`). Vì thế exception nghiệp vụ trong Spring thường kế thừa `RuntimeException` và không dùng exception để điều khiển luồng bình thường.

### 3.2 Áp dụng `Optional`, exception nghiệp vụ và `ProblemDetail` (Spring Boot 3)

**Sau khi sửa**, `FileShippingRateRepository` tách bạch rạch ròi giữa *"không có quận này trong bảng"* (`Optional.empty()` → `UnsupportedDistrictException`) và *"lỗi đọc file"* (`IOException` → `ShippingRateUnavailableException` giữ nguyên cause):

```java
public class FileShippingRateRepository implements ShippingRates {
    @Override
    public Money rateFor(String district) {
        return findRate(district)
            .orElseThrow(() -> new UnsupportedDistrictException(district)); // lỗi nghiệp vụ
    }

    Optional<Money> findRate(String district) {
        try {
            return Optional.ofNullable(loadTable().get(district)).map(Money::vnd);
        } catch (IOException e) {
            throw new ShippingRateUnavailableException(district, e);        // lỗi kỹ thuật, giữ cause
        }
    }
}
```

Ở biên HTTP, dùng một `@RestControllerAdvice` duy nhất để dịch exception sang chuẩn **RFC 9457 `ProblemDetail`** (có sẵn từ Spring Framework 6 / Spring Boot 3) và log tập trung một lần duy nhất:

```java
@RestControllerAdvice
class ApiErrorHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiErrorHandler.class);

    @ExceptionHandler(UnsupportedDistrictException.class)
    ProblemDetail unsupported(UnsupportedDistrictException e) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
            HttpStatus.UNPROCESSABLE_ENTITY, "Chưa hỗ trợ giao tới " + e.district());
        detail.setProperty("code", "UNSUPPORTED_DISTRICT");
        return detail;
    }

    @ExceptionHandler(ShippingRateUnavailableException.class)
    ProblemDetail unavailable(ShippingRateUnavailableException e) {
        log.error("Không đọc được bảng giá cho quận {}", e.district(), e); // log đúng 1 lần tại biên
        return ProblemDetail.forStatus(HttpStatus.SERVICE_UNAVAILABLE);
    }
}
```

Kiểm chứng nhanh bằng `@WebMvcTest` để đảm bảo lỗi kỹ thuật không bao giờ biến thành mã 200 kèm phí `0`:

```java
@Test
void returns503WhenShippingRateFileIsUnavailable() throws Exception {
    when(quoteService.quote(any()))
        .thenThrow(new ShippingRateUnavailableException("CT", new IOException("locked")));

    mockMvc.perform(post("/api/quotes").contentType(APPLICATION_JSON).content(samplePayload()))
        .andExpect(status().isServiceUnavailable());
}
```

*(Lưu ý Java 21: với những luồng mà "thất bại" xảy ra thường xuyên như kết quả bình thường — ví dụ gọi cổng thanh toán có 3 nhánh `Success | Declined | Pending` — dùng `sealed interface` làm **Result type** kết hợp pattern matching `switch` sẽ rõ ràng và ít chi phí hơn ném exception.)*

## 4. Bẫy thường gặp và over-engineering

### 4.1 Tách hàm quá vụn (over-extraction)

- **Triệu chứng:** Đọc một luồng nghiệp vụ đơn giản phải `Ctrl+Click` nhảy qua 15 hàm chỉ dài 1–2 dòng, tên hàm dài hơn cả phần thân.
- **Nguyên nhân:** Áp dụng máy móc lời khuyên "mỗi hàm tối đa 5 dòng" mà tách cả những phép tính không mang ý nghĩa nghiệp vụ riêng.
- **Cách phát hiện:** Hàm `private` chỉ được gọi đúng 1 chỗ và thân hàm đọc còn nhanh hơn đọc tên hàm.
- **Cách sửa:** Inline lại các hàm thừa; chỉ tách khi khối code đại diện cho một bước có thể đặt tên rõ nghĩa hoặc cần tái sử dụng trong cùng ngữ cảnh.

### 4.2 Comment nói dối và code bị comment bỏ

- **Triệu chứng:** Comment ghi `// freeship đơn từ 500k` trong khi dòng code dưới so sánh `>= 300_000`; hoặc giữa file có 40 dòng code cũ bị `/* ... */` để lại "phòng khi rollback".
- **Nguyên nhân:** Dev sửa code nhưng quên sửa comment; sợ xoá code cũ dù đã dùng Git.
- **Cách phát hiện:** Rà các comment lặp lại con số/logic trong code hoặc khối code bị comment khi review PR.
- **Cách sửa:** Đưa tri thức vào tên hằng số/method (`FREE_SHIPPING_THRESHOLD`), xoá toàn bộ dead code và comment mô tả lại những gì code đã tự nói rõ.

### 4.3 Lạm dụng `Optional` cho field, tham số hoặc gọi `.get()` trần

- **Triệu chứng:** Entity hoặc DTO có field `Optional<String> voucherCode`, method nhận tham số `Optional<Money>`, hoặc code đầy `opt.get()` không kiểm tra.
- **Nguyên nhân:** Hiểu sai quy tắc "tránh `null`" thành "bọc mọi thứ bằng `Optional`". `Optional` không `Serializable`, tốn bộ nhớ wrapper và làm API gọi khó chịu hơn khi dùng làm tham số.
- **Cách phát hiện:** Cảnh báo của SonarLint / IntelliJ inspection (`OptionalUsedAsFieldOrParameterType`, `OptionalGetWithoutIsPresent`).
- **Cách sửa:** Chỉ dùng `Optional` cho **kiểu trả về**; dùng overload hoặc `@Nullable` cho tham số tuỳ chọn; luôn xử lý bằng `orElseThrow`, `map`, `orElse`, `ifPresent`.

### 4.4 Gộp code giống hình dạng (DRY sai chỗ)

- **Triệu chứng:** Hai công thức tính phí trông giống nhau được gộp vào một hàm dùng chung, vài tháng sau phải nhét thêm cờ `boolean isWarehouse` để rẽ nhánh.
- **Nguyên nhân:** Tưởng Clean Code là không bao giờ có hai dòng code giống nhau, bỏ qua việc hai đoạn đó thuộc hai quy tắc kinh doanh độc lập.
- **Cách phát hiện:** Hàm tiện ích dùng chung liên tục được thêm tham số `boolean` hoặc `enum` loại để phục vụ từng nơi gọi khác nhau.
- **Cách sửa:** Tách lại thành hai hàm độc lập theo đúng nguồn tri thức (xem chi tiết tại [Coupling, cohesion và DRY](design-principles-coupling-cohesion)).

:::pitfall Trộn refactor và sửa bug vào chung một commit
Nếu vừa đổi cấu trúc hàm 300 dòng vừa sửa công thức tính phí trong cùng một commit, khi test đỏ bạn sẽ không phân biệt được lỗi do refactor sai hay do sửa logic. Luôn commit (và tốt nhất là mở PR) tách riêng: một bước refactor giữ nguyên 100% hành vi, một bước sửa bug kèm test mới.
:::

## 5. Trade-off, công cụ tự động hoá và khi nào không cần cầu toàn

Giữ code sạch trong một team nhiều người không thể chỉ dựa vào trí nhớ; hãy để công cụ gánh phần máy móc để con người tập trung review tên và ý định nghiệp vụ:

| Công cụ | Việc công cụ làm tốt nhất | Cấu hình thực dụng nên bật |
|---|---|---|
| **Spotless / google-java-format** | Định dạng dấu cách, xuống dòng tự động | Chạy trong Maven/Gradle build, chấm dứt tranh luận format trên PR |
| **IntelliJ IDEA Inspections** | Bắt `empty catch`, `Optional.get()`, biến/hàm thừa | Dùng phím tắt Rename / Extract Method thay vì sửa tay |
| **SonarQube / SonarLint** | Đo cognitive complexity, trùng lặp, lỗi nuốt exception | Đặt Quality Gate cho **New Code** để không chặn dự án cũ |
| **Checkstyle / PMD** | Giới hạn số tham số, magic number | Ngưỡng vừa phải (ví dụ tối đa 4–5 tham số) |

Mức độ đầu tư cho Clean Code cũng cần cân đối theo vòng đời của đoạn code:

| Khía cạnh | Chạy được là được | Clean Code vừa đủ (mục tiêu) | Cầu toàn quá mức |
|---|---|---|---|
| **Đặt tên & cấu trúc hàm** | `tmp`, `d`, hàm 300 dòng | Tên sát nghiệp vụ, hàm đọc từ trên xuống vừa màn hình | Tên biến cục bộ dài 60 ký tự, tách hàm 1 dòng vô nghĩa |
| **Xử lý lỗi** | Trả `null`, `catch {}` rỗng | `Optional` trả về, exception có ngữ cảnh, `@RestControllerAdvice` | Bọc `Optional` cả field/tham số, viết custom exception cho mọi lỗi vụn |

**Khi nào KHÔNG cần cầu toàn dọn code:**
- Script chạy một lần (migration data dùng xong xoá) hoặc prototype thử nghiệm sẽ vứt bỏ.
- Code được sinh tự động (OpenAPI generator, MapStruct, jOOQ) — hãy sửa template cấu hình thay vì sửa tay file sinh ra.
- Một module legacy chạy ổn định nhiều năm và gần như không ai có ticket sửa tới — đừng đập ra dọn khi chưa có lý do kinh doanh (xem [Refactor bằng pattern](refactoring-to-patterns)).

```text
Code sống lâu, team sửa thường xuyên? -> giữ sạch + CI check
Code cũ bẩn, không có ticket chạm?    -> để yên, tránh rủi ro
Code cũ bẩn và sắp phải sửa?          -> characterization test trước
Team hay tranh cãi format?            -> bật Spotless tự động trước
```

## 6. Checklist khi Review PR

Năm điểm kiểm tra nhanh bạn có thể áp dụng cho mọi PR Java/Spring trong team:

- **Tên biến, hàm có dùng đúng từ nghiệp vụ không?** Thấy `tmp`, `data`, `flag`, `Helper`, `Manager` hoặc tham số `boolean` khó đoán ý nghĩa → đề nghị đặt lại tên hoặc tách hàm.
- **Đọc thân hàm public có hiểu luồng trong dưới 30 giây không?** Nếu `if-else` lồng 4–5 cấp hoặc trộn lẫn bước nghiệp vụ với chi tiết nối chuỗi/parsing → đề nghị dùng guard clause và tách hàm con cùng mức trừu tượng.
- **Có `catch (Exception e) {}`, `e.printStackTrace()` hay `return null` bất thường không?** Chặn ngay; yêu cầu trả `Optional`/collection rỗng hoặc ném exception có ngữ cảnh giữ nguyên cause gốc.
- **PR có trộn refactor cấu trúc với sửa hành vi trong cùng một commit lớn không?** Nếu diff dài khó review, đề nghị tách commit refactor riêng để dễ kiểm chứng.
- **Có log trùng lặp cùng một exception ở nhiều tầng không?** Yêu cầu chỉ log stack trace **một lần** tại điểm xử lý cuối (`@RestControllerAdvice` hoặc boundary job/consumer).

## 7. Góc phỏng vấn

:::interview "Code sạch là gì? Những quy tắc đặt tên và viết hàm nào bạn áp dụng hằng ngày?"
Code sạch là code mà người khác (không phải tác giả) đọc hiểu đúng ý định và sửa được với rủi ro thấp, vì chi phí đọc hiểu thường chiếm phần lớn nhất của mỗi lần bảo trì.

- **Đặt tên:** nói ý định và dùng đúng ngôn ngữ nghiệp vụ (một khái niệm một từ), class là danh từ, method là động từ, boolean đọc như câu hỏi, độ dài tỷ lệ với phạm vi sống, tránh viết tắt và tránh tên chung chung (`Helper`, `Manager`).
- **Viết hàm:** làm một việc (mô tả không cần chữ *"và"*), một mức trừu tượng xếp từ trên xuống, ít tham số (≥ 3 thì gom thành `record`, tránh cờ `boolean`), áp dụng **Command-Query Separation** để không có side effect ẩn, và dùng guard clause giảm lồng `if`.
- **Comment:** chỉ giải thích *vì sao* (quyết định nghiệp vụ, cảnh báo kỹ thuật), không lặp lại *cái gì*; comment sai còn hại hơn không có.

**Follow-up hay gặp:**
- *"Hàm bao nhiêu dòng thì bị coi là quá dài?"* → Không có con số cứng như 10 hay 20 dòng; dấu hiệu thực tế là hàm vượt quá một màn hình, trộn lẫn nhiều mức trừu tượng, hoặc bên trong có nhiều khối phải gắn comment tiêu đề mới hiểu.
- *"Bạn giữ quy tắc đặt tên và chất lượng code thống nhất trong cả team bằng cách nào?"* → Tự động hoá phần cơ học bằng Spotless/Checkstyle + SonarQube Quality Gate cho code mới; thống nhất bảng từ vựng nghiệp vụ (glossary) và tập trung PR review vào tên, ranh giới hàm và xử lý lỗi thay vì tranh cãi dấu cách.

**Bị trừ điểm:** đọc thuộc danh sách quy tắc như sách giáo khoa mà không giải thích lý do hay ví dụ code trước/sau; hoặc đồng nhất "code sạch" với "code ngắn nhất".
:::

:::interview "Code smell là gì? Kể các smell bạn hay gặp trong dự án Java và cách refactor an toàn một hàm 300 dòng chưa có test."
**Code smell** là dấu hiệu bề mặt cho thấy thiết kế có nguy cơ gây bug hoặc khó bảo trì — nó là câu hỏi để kiểm tra chứ không phải lỗi biên dịch. Các smell phổ biến nhất trong codebase Java/Spring: **Long method**, **God class**, **Primitive obsession** (`long` cho tiền, `String` cho email thay vì `Money`/`Email`), **Data clumps** (`Address`), **Feature envy**, **Magic number**, **Duplicated code** và **Dead code**.

- **Cách refactor an toàn một hàm 300 dòng chưa có test:**
  1. Viết **characterization test** (`@ParameterizedTest` phủ các tổ hợp đầu vào/đầu ra đang chạy, kể cả hành vi lỗi hiện tại) để khóa chặt hành vi.
  2. Refactor từng bước cực nhỏ bằng công cụ tự động của IDE (`Rename`, `Extract Method`, `Introduce Constant`), chạy test sau mỗi bước và commit nhỏ.
  3. Tách hoàn toàn commit refactor khỏi commit sửa bug hoặc thêm tính năng mới.

**Follow-up hay gặp:**
- *"Nếu một hàm legacy quá dính vào static call hoặc DB khiến khó viết unit test thì làm sao?"* → Chấp nhận viết characterization test ở mức cao hơn một chút (ví dụ integration test với Testcontainers hoặc mock ở biên HTTP/repository) để khoá hành vi trước, rồi mới rút dần phần logic thuần ra class riêng để viết unit test nhanh.

**Bị trừ điểm:** lao vào viết lại toàn bộ hàm 300 dòng mà không khoá hành vi bằng test trước, hoặc gộp mọi đoạn code trông giống nhau vào chung một hàm `Utils`.
:::

:::interview "Xử lý lỗi theo Clean Code: vì sao không trả `null`, không nuốt exception? Bạn dùng `Optional` và exception nghiệp vụ trong Spring thế nào?"
Trả `null` buộc mọi nơi gọi nhớ kiểm tra, quên một chỗ là `NullPointerException` nổ cách xa nguồn lỗi; còn nuốt exception (`catch (Exception e) {}`) giấu mất sự cố và làm dữ liệu sai âm thầm.

- **`Optional` đúng chỗ:** chỉ dùng làm kiểu trả về cho hàm tìm kiếm có thể rỗng (`findByEmail`), trả collection rỗng thay `null` cho danh sách; không dùng cho field hay tham số, không gọi `.get()` trần mà dùng `orElseThrow`/`map`/`orElse`.
- **Exception nghiệp vụ vs kỹ thuật:** dùng unchecked exception có tên rõ ràng và mang ngữ cảnh (`InsufficientStockException`, `UnsupportedDistrictException`) — mặc định tự rollback trong Spring `@Transactional`; luôn giữ cause gốc khi bọc exception kỹ thuật, log một lần duy nhất ở biên và dịch sang RFC 9457 `ProblemDetail` qua `@RestControllerAdvice`.

**Follow-up hay gặp:**
- *"Vì sao lỗi nghiệp vụ trong Spring thường dùng unchecked exception thay vì checked exception?"* → Checked exception buộc mọi tầng trung gian phải khai báo `throws` (phá đóng gói, vướng lambda/Stream API) và mặc định không kích hoạt rollback của `@Transactional` trong Spring nếu không cấu hình `rollbackFor`.
- *"Khi nào nên dùng Result type (`sealed interface`) thay cho exception?"* → Khi nhánh thất bại xảy ra thường xuyên như một kết quả nghiệp vụ dự kiến (ví dụ `PaymentResult`: `Success | Declined | Pending`) và bạn muốn compiler ép bên gọi xử lý đủ mọi nhánh bằng `switch` pattern matching.

**Bị trừ điểm:** dùng `Optional` làm field của JPA entity hoặc tham số method; hoặc `catch (Exception e)` rồi log xong vẫn cho luồng chạy tiếp với dữ liệu sai.
:::

## Key takeaways

- Clean Code nhằm giảm thời gian đọc hiểu và rủi ro khi sửa — phần tốn kém nhất trong vòng đời một codebase sống lâu.
- Đặt tên theo ý định và từ vựng nghiệp vụ; giữ hàm một việc, một mức trừu tượng, ít tham số, không cờ boolean và không side effect ẩn.
- Comment chỉ giải thích vì sao hoặc cảnh báo kỹ thuật; nếu cần comment để giải thích cái gì, hãy đổi tên hoặc tách hàm.
- Không trả null báo lỗi, không nuốt exception; dùng Optional cho kết quả có thể rỗng, exception mang ngữ cảnh và `@RestControllerAdvice` trả `ProblemDetail`.
- Refactor legacy luôn bắt đầu bằng characterization test, đi từng bước nhỏ bằng IDE và tách riêng commit refactor với commit đổi hành vi.
