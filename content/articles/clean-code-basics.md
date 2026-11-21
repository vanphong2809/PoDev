---
id: art-clean-code-basics
slug: clean-code-basics
title: "Clean Code: đặt tên, hàm, xử lý lỗi và code smell trong Java"
summary: "Vì sao code sạch giảm chi phí đọc và sửa, quy tắc đặt tên và viết hàm, comment nói vì sao, xử lý lỗi không trả null và không nuốt exception, các code smell hay gặp và cách refactor an toàn có test bảo vệ."
topic: solid-clean
subtopic: "Clean Code"
level: basic
readTimeMin: 24
tags: [clean-code, naming, functions, error-handling, code-smell, refactoring]
updatedAt: 2026-11-13
relatedQuestions: [q-solid-clean-07, q-solid-clean-08, q-solid-clean-20]
relatedArticles: [design-principles-coupling-cohesion, solid-srp-ocp, refactoring-to-patterns]
---

Một lập trình viên dành phần lớn thời gian để **đọc** code, không phải để viết. Mỗi tên biến mơ hồ, mỗi hàm 300 dòng, mỗi khối `catch` rỗng là một khoản phí mà mọi người đọc sau phải trả, mỗi lần đọc. Clean Code là tập thói quen giúp code nói rõ nó làm gì và vì sao, để người sau sửa được mà không sợ làm hỏng. Phỏng vấn Junior hay hỏi "code sạch là gì" và "kể vài code smell"; câu trả lời được đánh giá cao luôn đi kèm ví dụ cụ thể và lý do, không phải danh sách quy tắc học thuộc.

## 1. Tổng quan: Clean Code là gì và tại sao cần

Mục này trả lời: code khó đọc gây ra thiệt hại gì, và "sạch" nghĩa là gì trong thực tế.

### 1.1 Vấn đề cần giải quyết

Module xử lý đơn hàng của **ShopNow** có một method `process(Map<String, Object> d)` dài 320 dòng, viết hai năm trước trong một đợt sale gấp. Biến tên `tmp`, `tmp2`, `flag`, `x`; một khối `catch (Exception e) {}` không làm gì; số `0.08` và `300000` xuất hiện ở năm chỗ mà không ai nhớ ý nghĩa.

Tháng trước, một khách bị tính sai phí vận chuyển. Lập trình viên mới mất hai ngày để tìm ra nguyên nhân: một lỗi đọc bảng giá bị nuốt trong khối `catch` rỗng, hàm trả về `null`, và `null` đó được hiểu là "miễn phí vận chuyển" ở một nhánh `if` cách đó 200 dòng. Bản sửa chỉ có một dòng; hai ngày còn lại là thời gian **đọc hiểu**.

### 1.2 Clean Code là gì

**Clean Code** (code sạch) là code mà một lập trình viên khác, không phải tác giả, đọc được, hiểu được ý định, và sửa được với rủi ro thấp. Nó không phải một phong cách cụ thể hay một bộ quy tắc cứng, mà là kết quả của nhiều thói quen nhỏ: tên nói đúng ý nghĩa, hàm làm một việc, lỗi được báo rõ ràng, không có bất ngờ.

Hình dung một căn bếp nhà hàng: bếp sạch không phải vì đẹp, mà vì đầu bếp ca sau tìm được dao ở đúng chỗ, biết hộp nào là đường hộp nào là muối nhờ nhãn rõ ràng, và không bị đứt tay vì một con dao để lẫn trong chậu rửa. Phép so sánh dừng ở chỗ: bếp được dọn mỗi tối, còn code thì phải giữ sạch ngay trong lúc viết, vì "dọn sau" thường không bao giờ đến.

```text
 Chi phí một thay đổi = thời gian đọc hiểu + thời gian sửa + rủi ro làm hỏng thứ khác
 Clean Code giảm cả ba; trong code bẩn, phần "đọc hiểu" thường lớn nhất.
```

### 1.3 Dùng để làm gì

- **Sửa lỗi nhanh**: tên và cấu trúc dẫn thẳng tới chỗ cần sửa.
- **Thêm tính năng an toàn**: hàm nhỏ, ít tác dụng phụ ẩn, thay đổi một chỗ không lan sang chỗ khác.
- **Review hiệu quả**: người review tập trung vào nghiệp vụ thay vì đoán nghĩa biến.
- **Onboarding**: người mới đọc được code mà không cần tác giả ngồi cạnh.

### 1.4 Vì sao chọn Clean Code (và khi nào không cần cầu toàn)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Viết nhanh, "chạy được là được" | Nhanh hôm nay | Chậm dần mỗi lần sửa, lỗi ẩn | Script dùng một lần |
| **Clean Code ở mức thói quen** | Đọc nhanh, sửa an toàn, chi phí thấp lúc viết | Cần kỷ luật và review | Code sống lâu, nhiều người sửa |
| Trừu tượng hoá quá mức | Trông "chuyên nghiệp" | Khó đọc không kém code bẩn | Gần như không bao giờ |

**Khi nào không cần cầu toàn:**

- Script một lần, prototype sẽ bỏ: đủ rõ để chính bạn đọc lại là được.
- Code sinh tự động (mapper, client từ OpenAPI): đừng sửa tay cho "sạch", sửa ở bộ sinh.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [OOP trong Java](java-oop-fundamentals), [Xử lý exception](java-exception-handling).

- **Mục 2**: thuật ngữ (code smell, refactoring, side effect...).
- **Mục 3**: các nguyên tắc làm code dễ đọc: đặt tên, hàm, comment, xử lý lỗi, danh mục code smell (có sơ đồ động).
- **Mục 4**: refactor method `process()` của ShopNow từng bước; xử lý lỗi với `Optional` và exception nghiệp vụ; công cụ.
- **Mục 5–6**: bẫy khi "làm sạch" quá tay, và cách cân nhắc.
- **Mục 7**: trả lời phỏng vấn.

Đọc xong, bạn nhận ra được code smell, sửa được một method dài thành các hàm có tên rõ, và xử lý lỗi theo cách không giấu vấn đề.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Code smell** | Dấu hiệu bề mặt gợi ý vấn đề thiết kế; không phải lỗi, nhưng làm lỗi dễ xuất hiện | Method 320 dòng |
| **Refactoring** | Đổi cấu trúc code mà không đổi hành vi | Tách `calculateShippingFee()` khỏi `process()` |
| **Side effect** | Tác dụng ngoài giá trị trả về: ghi database, đổi field, gửi email | `isValid()` mà lại cập nhật trạng thái |
| **Command-query separation** | Hàm hoặc **trả lời** (query) hoặc **làm** (command), không vừa làm vừa trả lời | `total()` không được ghi gì |
| **Magic number** | Hằng số xuất hiện trong code mà không có tên | `300000`, `0.08` |
| **Primitive obsession** | Dùng kiểu nguyên thuỷ cho khái niệm nghiệp vụ | Tiền là `long`, email là `String` |
| **Guard clause** | Kiểm tra điều kiện ở đầu hàm và thoát sớm | `if (cart.isEmpty()) throw ...` |
| **Characterization test** | Test ghi lại hành vi hiện tại để refactor an toàn | Bảng 40 trường hợp tính phí |

**Mô hình tư duy:** đọc code giống đọc một bài báo. Tên class là tiêu đề, tên method công khai là các đề mục, thân method là chi tiết. Người đọc lướt tiêu đề và đề mục để biết có cần đọc chi tiết hay không. Code sạch cho phép **dừng đọc sớm**.

## 3. Cơ chế hoạt động

Code sạch không có "cơ chế chạy" như một thư viện; nó hoạt động bằng cách giảm lượng thông tin người đọc phải giữ trong đầu cùng lúc. Mục này đi qua từng thói quen, mỗi thói quen kèm lý do và hệ quả thực tế.

### 3.1 Đặt tên: tên là tài liệu duy nhất luôn được cập nhật

Tên tốt trả lời ba câu hỏi: **nó là gì, nó làm gì, dùng thế nào**, mà không cần đọc thân hàm. Các quy tắc dưới đây là hệ quả của mục tiêu đó.

1. **Tên theo ý định, không theo cài đặt.** `activeCustomers` thay cho `customerList2`; `shippingFeeFor(cart)` thay cho `calc(cart)`. Nếu cần comment để giải thích một biến, hãy đổi tên biến.
2. **Dùng từ của nghiệp vụ.** Đội ShopNow nói "đơn", "phí vận chuyển", "mã giảm giá"; code dùng `Order`, `shippingFee`, `Voucher`, không tự đặt ra `Bill`, `deliveryCost`, `Coupon` cho cùng khái niệm. Một khái niệm, một từ, trong cả codebase.
3. **Loại từ theo vai trò.** Class và biến là danh từ (`Order`, `invoice`); method là động từ (`placeOrder`, `reserveStock`); boolean đọc như câu hỏi (`isPaid`, `hasVoucher`, `canCancel`).
4. **Độ dài tên tỉ lệ với phạm vi.** Biến vòng lặp ba dòng có thể là `i`; field sống suốt đời object cần tên đầy đủ (`pendingRefundAmount`). Method `public` tên càng rõ càng tốt vì được gọi từ xa.
5. **Tránh viết tắt và mã hoá kiểu.** `custAddr`, `strName`, `iCount` buộc người đọc giải mã. IDE đã hiển thị kiểu; tên không cần chứa kiểu.
6. **Tránh tên chung chung.** `Manager`, `Processor`, `Helper`, `Util`, `Data` không nói gì; một class tên `OrderHelper` sớm muộn chứa mọi thứ liên quan tới đơn hàng.

**Hệ quả thực tế:** khi tên đúng, phần lớn comment trở nên thừa, và lỗi kiểu "dùng nhầm biến" (truyền `discount` vào chỗ cần `shippingFee`) dễ lộ ra khi đọc.

### 3.2 Hàm: nhỏ, một việc, một mức trừu tượng

Một hàm dễ đọc khi người đọc giữ được toàn bộ nó trong đầu. Năm quy tắc giúp điều đó:

1. **Một việc.** Kiểm tra: mô tả hàm bằng một câu không có chữ "và". `validateAndSaveAndNotify` là ba việc.
2. **Một mức trừu tượng.** Thân `placeOrder()` nên đọc như các bước nghiệp vụ (`validate`, `reserveStock`, `charge`, `save`), không lẫn bước nghiệp vụ với chi tiết như nối chuỗi SQL. Các hàm sắp xếp theo kiểu **từ trên xuống**: hàm cấp cao ở trên, chi tiết ở dưới, đọc như một bài báo.
3. **Ít tham số.** Không, một, hai tham số là tốt; ba trở lên thường là dấu hiệu cần gom thành object (`ShippingRequest`). Tham số `boolean` (`export(orders, true)`) gần như luôn nghĩa là hàm làm hai việc; tách thành hai hàm có tên.
4. **Không tác dụng phụ ẩn.** `isEligibleForVoucher()` mà lại đánh dấu voucher đã dùng là bẫy: người gọi hỏi một câu hỏi và vô tình làm thay đổi dữ liệu. Áp dụng command-query separation.
5. **Guard clause thay cho `if` lồng.** Kiểm tra các trường hợp không hợp lệ ở đầu và thoát sớm; phần chính của hàm nằm ở mức thụt lề thấp nhất.

Kích thước bao nhiêu là "nhỏ" không có con số tuyệt đối; dấu hiệu thực dụng là hàm vừa một màn hình, và có thể đặt tên cho mọi khối bên trong.

**Hệ quả thực tế:** hàm nhỏ có tên cho phép test từng bước, review từng bước, và khi có lỗi, stack trace trỏ thẳng vào bước sai (`calculateShippingFee` dòng 12) thay vì "`process` dòng 214".

### 3.3 Comment: nói vì sao, không nói cái gì

Code nói **cái gì** và **thế nào**; comment chỉ nên nói điều code không thể nói:

- **Vì sao** chọn cách này: "Làm tròn xuống nghìn đồng theo yêu cầu của đội tài chính, xem ticket FIN-212".
- **Cảnh báo**: "Không gọi trong transaction: API hãng vận chuyển có thể chậm 10 giây".
- **Tài liệu API công khai** (Javadoc) cho thư viện dùng chung: tham số, giá trị trả về, exception.

Comment xấu: lặp lại code (`// tăng i lên 1`), comment "đóng ngoặc", code bị comment lại "phòng khi cần" (đã có Git), và comment **sai** vì code đã đổi mà comment thì không. Comment sai còn tệ hơn không có comment, vì người đọc tin nó.

**Hệ quả thực tế:** trước khi viết comment giải thích một đoạn code, thử tách đoạn đó thành hàm có tên. Nếu tên đủ rõ, comment không cần nữa.

### 3.4 Xử lý lỗi: báo rõ, không giấu

Xử lý lỗi là chỗ code bẩn gây thiệt hại lớn nhất, vì lỗi bị giấu sẽ lộ ra ở một nơi khác, lúc khác, dưới hình dạng khác. Sơ đồ dưới đây là đúng sự cố ở mục 1.1:

```flow
title: Exception bị nuốt ở tầng dưới, lỗi lộ ra thành NPE ở tầng trên
actors: OrderController, OrderService, ShippingRateRepository, File bảng giá
OrderController -> OrderService: placeOrder(cart) | Khách đặt đơn giao tới Cần Thơ.
OrderService -> ShippingRateRepository: findRate(district) | Cần bảng giá để tính phí.
ShippingRateRepository -> File bảng giá: đọc dòng của quận
File bảng giá -x ShippingRateRepository: IOException: file đang được ghi đè | Lỗi thật xảy ra ở đây.
ShippingRateRepository --> OrderService: null | catch (Exception e) {} return null; lỗi bị nuốt, không log.
OrderService -> OrderService: rate == null nên phí = 0 | Nhánh if cũ hiểu null là "miễn phí vận chuyển".
OrderService --> OrderController: đơn với phí vận chuyển 0 | Không ai biết đã có lỗi.
note: Hai ngày sau mới phát hiện, khi đối soát thấy hàng trăm đơn miễn phí sai
```

Bốn quy tắc rút ra:

1. **Không nuốt exception.** Khối `catch` hoặc xử lý được lỗi (thử lại, dùng giá trị dự phòng có chủ đích và ghi log), hoặc ném lại kèm ngữ cảnh. `catch (Exception e) {}` không bao giờ đúng.
2. **Không trả `null` để báo "không có" hay "lỗi".** `null` không mang thông tin, và người gọi rất dễ quên kiểm tra. Dùng `Optional<T>` cho "có thể không có" ở giá trị trả về, và exception cho "đã có lỗi".
3. **Exception mang ngữ cảnh.** `throw new ShippingRateUnavailableException(districtId, e)` thay cho `throw new RuntimeException(e)`: người đọc log biết ngay quận nào, và giữ nguyên nguyên nhân gốc.
4. **Phân biệt lỗi nghiệp vụ và lỗi kỹ thuật.** "Hết hàng" là kết quả nghiệp vụ hợp lệ, trả về cho khách thông báo rõ; "không đọc được bảng giá" là lỗi kỹ thuật, cần log, cảnh báo, và không được biến thành một con số sai.

**Hệ quả thực tế:** lỗi được báo ở đúng nơi nó xảy ra, với đủ thông tin, nên thời gian điều tra giảm từ ngày xuống phút.

### 3.5 Danh mục code smell hay gặp

Code smell là dấu hiệu, không phải bản án; mỗi smell gợi ý một câu hỏi để xem xét.

| Smell | Dấu hiệu | Vì sao có hại | Hướng sửa |
|---|---|---|---|
| Long method | Hàm dài vài trăm dòng, nhiều khối có comment tiêu đề | Khó hiểu, khó test từng phần | Extract method theo từng khối |
| Large class / God class | Class nghìn dòng, hàng chục phụ thuộc | Nhiều lý do để thay đổi, xung đột merge | Tách theo trách nhiệm (xem [SRP](solid-srp-ocp)) |
| Long parameter list | 5–8 tham số, nhiều cái cùng kiểu | Dễ truyền nhầm thứ tự | Gom thành object tham số hoặc Builder |
| Primitive obsession | Tiền là `long`, email là `String` | Không có chỗ đặt kiểm tra, dễ nhầm đơn vị | Value object (`Money`, `Email`) |
| Duplicated code | Cùng logic ở nhiều nơi | Sửa một nơi, quên nơi khác | Tách hàm dùng chung (khi thật sự cùng ý nghĩa) |
| Feature envy | Hàm dùng dữ liệu của class khác nhiều hơn của chính nó | Logic đặt sai chỗ | Chuyển hàm sang class sở hữu dữ liệu |
| Data clumps | Cùng nhóm biến luôn đi cùng nhau (`street, district, city`) | Khái niệm chưa được đặt tên | Gom thành class (`Address`) |
| Shotgun surgery | Một thay đổi nhỏ buộc sửa nhiều file | Kiến thức bị rải rác | Gom về một chỗ |
| Magic number / string | `300000`, `"PAID"` rải rác | Không biết ý nghĩa, sửa sót | Hằng số có tên, `enum` |
| Dead code | Code không ai gọi, bị comment lại | Gây nhiễu, người đọc tưởng còn dùng | Xoá (Git còn lưu) |

**Hệ quả thực tế:** khi review, gọi đúng tên smell ("chỗ này là feature envy") ngắn gọn hơn nhiều so với giải thích lại từ đầu, giống cách tên pattern giúp nói về thiết kế.

## 4. Sử dụng trong thực tế

Mục này refactor method `process()` của ShopNow từng bước, rồi áp dụng các quy tắc xử lý lỗi và công cụ hỗ trợ.

### 4.1 Trước: một method biết mọi thứ

Đoạn dưới là phiên bản rút gọn của `process()`. Để ý tên biến, số không có tên, và khối `catch` rỗng.

```java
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
    } catch (Exception e) { }
    long disc = 0;
    if (d.get("voucher") != null) {
        Voucher v = voucherRepo.find((String) d.get("voucher"));
        if (v != null && v.getType().equals("PCT")) disc = t * v.getValue() / 100;
        if (v != null && v.getType().equals("FIX")) disc = v.getValue();
    }
    long tax = Math.round((t - disc) * 0.08);
    Map<String, Object> res = new HashMap<>();
    res.put("total", t - disc + f + tax);
    // TODO lưu đơn, gửi email (khoảng 200 dòng nữa)
    return res;
}
```

Mọi vấn đề của mục 3 đều có mặt: tên không nói gì (`d`, `t`, `f`, `x`), `Map<String, Object>` thay cho kiểu nghiệp vụ (primitive obsession ở mức cấu trúc), số `300000` và `0.08` không tên, exception bị nuốt, và một hàm làm bốn việc.

### 4.2 Bước 0: khoá hành vi bằng test

Trước khi đổi bất kỳ dòng nào, ghi lại hành vi hiện tại. Test dạng bảng dưới đây gọi `process()` với các tổ hợp đầu vào và khẳng định đúng kết quả **đang có**, kể cả kết quả trông sai:

```java
@ParameterizedTest
@CsvSource({
    // tổng hàng, quận, voucher, tổng thanh toán mong đợi
    "250000, Q1,  ,     300000",    // 250.000 + phí 30.000 + thuế 8% trên 250.000 (20.000)
    "400000, Q1,  ,     432000",    // miễn phí vận chuyển từ 300.000
    "400000, Q1,  PCT10, 388800",
    "400000, CT,  ,     432000"     // quận lỗi bảng giá: phí 0 (hành vi sai, ghi nhận trước)
})
void keepsCurrentBehaviour(long itemsTotal, String district, String voucher, long expected) {
    assertThat(process(requestOf(itemsTotal, district, voucher)).get("total")).isEqualTo(expected);
}
```

Dòng cuối ghi nhận đúng lỗi ở mục 1.1. Nó sẽ được sửa ở một bước **riêng**, sau khi cấu trúc đã sạch; nếu sửa cùng lúc, khi test đỏ bạn sẽ không biết do refactor hay do sửa lỗi.

### 4.3 Bước 1–3: đổi tên, tách hàm, đặt tên cho hằng số

Các bước nhỏ, mỗi bước chạy test, đều là thao tác có sẵn trong IDE (Rename, Extract Method, Introduce Constant). Sơ đồ dưới đây là nhịp làm việc:

```flow
title: Refactor an toàn: mỗi bước nhỏ đều chạy test
actors: Lập trình viên, IDE, Bộ test, Git
Lập trình viên -> IDE: Rename t thành itemsTotal | Thao tác tự động: IDE đổi mọi chỗ dùng, không bỏ sót.
Lập trình viên -> Bộ test: chạy test
Bộ test --> Lập trình viên: xanh | Hành vi không đổi.
Lập trình viên -> Git: commit "rename biến trong process()" | Bước nhỏ, dễ hoàn tác.
Lập trình viên -> IDE: Extract Method khối tính phí thành shippingFeeFor()
Lập trình viên -> Bộ test: chạy test
Bộ test --> Lập trình viên: đỏ: sai tổng ở dòng 2 | Bước vừa rồi đã đổi hành vi.
Lập trình viên -> Git: hoàn tác bước vừa rồi | Không vá: làm lại bước đó nhỏ hơn.
note: Cứ thế cho tới khi process() chỉ còn gọi các hàm có tên
```

Sau ba bước, hàm cấp cao đọc như các bước nghiệp vụ. Để ý mỗi dòng là một câu, và các hàm phía dưới được sắp xếp theo thứ tự chúng xuất hiện:

```java
private static final long FREE_SHIPPING_THRESHOLD = 300_000;   // miễn phí vận chuyển từ mức này
private static final BigDecimal VAT_RATE = new BigDecimal("0.08");

public OrderQuote quote(QuoteRequest request) {
    Money itemsTotal = itemsTotalOf(request.items());
    Money discount = discountFor(request.voucherCode(), itemsTotal);
    Money shippingFee = shippingFeeFor(request.district(), itemsTotal);
    Money tax = vatOn(itemsTotal.minus(discount));
    return new OrderQuote(itemsTotal, discount, shippingFee, tax);
}

private Money itemsTotalOf(List<QuoteItem> items) {
    return items.stream().map(QuoteItem::lineTotal).reduce(Money.ZERO, Money::plus);
}

private Money shippingFeeFor(String district, Money itemsTotal) {
    if (itemsTotal.isAtLeast(Money.vnd(FREE_SHIPPING_THRESHOLD))) return Money.ZERO;
    return shippingRates.rateFor(district);          // ném exception nếu không có bảng giá
}

private Money vatOn(Money taxable) {
    return taxable.times(VAT_RATE).roundToDong();
}
```

Ba điểm quyết định trong code:

- **`Map<String, Object>` đổi thành `QuoteRequest` và `OrderQuote`**: compiler bắt lỗi gõ sai tên khoá, và IDE gợi ý được trường.
- **`long` đổi thành `Money`**: phép cộng tiền và làm tròn nằm ở một chỗ; không còn khả năng cộng nhầm tiền với số lượng.
- **`shippingFeeFor` không còn `try/catch`**: nếu thiếu bảng giá, exception đi lên tới nơi xử lý chung (mục 4.4) thay vì biến thành phí 0.

Phần lưu đơn và gửi email (200 dòng còn lại) được tách tương tự thành `OrderPlacementService` và listener gửi email; việc tách theo trách nhiệm là chủ đề của bài [SRP và OCP](solid-srp-ocp).

### 4.4 Xử lý lỗi: `Optional`, exception nghiệp vụ, xử lý tập trung

Repository trả `Optional` khi "không có" là kết quả hợp lệ, và ném exception khi có lỗi kỹ thuật. Để ý hai trường hợp được tách bạch:

```java
public class FileShippingRateRepository implements ShippingRates {
    @Override
    public Money rateFor(String district) {
        return findRate(district)
            .orElseThrow(() -> new UnsupportedDistrictException(district));   // nghiệp vụ: quận chưa phục vụ
    }

    Optional<Money> findRate(String district) {
        try {
            return Optional.ofNullable(loadTable().get(district)).map(Money::vnd);
        } catch (IOException e) {
            throw new ShippingRateUnavailableException(district, e);         // kỹ thuật: giữ nguyên nhân gốc
        }
    }
}
```

Ở biên HTTP, một chỗ duy nhất đổi exception thành response, nên các tầng bên trong không phải lo định dạng lỗi:

```java
@RestControllerAdvice
class ApiErrorHandler {
    @ExceptionHandler(UnsupportedDistrictException.class)
    ProblemDetail unsupported(UnsupportedDistrictException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY,
            "Chưa hỗ trợ giao tới " + e.district());
    }

    @ExceptionHandler(ShippingRateUnavailableException.class)
    ProblemDetail unavailable(ShippingRateUnavailableException e) {
        log.error("Không đọc được bảng giá cho {}", e.district(), e);       // log đủ ngữ cảnh một lần
        return ProblemDetail.forStatus(HttpStatus.SERVICE_UNAVAILABLE);
    }
}
```

`ProblemDetail` có từ Spring Framework 6 (Spring Boot 3), theo chuẩn RFC 9457. Cách kiểm chứng: test `@WebMvcTest` gọi endpoint với quận không hỗ trợ, khẳng định mã 422 và nội dung; test với repository giả ném `ShippingRateUnavailableException`, khẳng định mã 503 và có dòng log lỗi.

Hai lưu ý khi dùng `Optional`: dùng cho **giá trị trả về**, không cho field hay tham số; và không gọi `get()` khi chưa kiểm tra, hãy dùng `orElseThrow`, `map`, `orElse`.

### 4.5 Công cụ giữ code sạch mỗi ngày

Thói quen tốt cần công cụ nhắc, vì con người quên:

| Công cụ | Làm gì | Cấu hình đáng bật |
|---|---|---|
| IDE (IntelliJ IDEA) | Refactoring tự động: Rename, Extract Method/Variable/Constant, Inline, Change Signature | Bật inspection "empty catch block", "unused declaration" |
| Formatter (google-java-format, Spotless) | Định dạng thống nhất, hết tranh luận về dấu cách | Chạy trong build, chặn commit chưa định dạng |
| SonarQube / SonarLint | Phát hiện smell: cognitive complexity, code trùng lặp, exception bị nuốt | Quality gate trên code mới: không thêm smell mức "major" |
| Checkstyle / PMD | Quy tắc độ dài hàm, số tham số, magic number | Ngưỡng thực dụng, ví dụ tối đa 5 tham số |
| Review | Con người kiểm tra tên và ý định, điều công cụ không làm được | Checklist ngắn trong mô tả pull request |

Cách kiểm chứng hiệu quả: theo dõi số smell mới mỗi tuần trên SonarQube và thời gian từ khi phát hiện lỗi tới khi sửa; khi code sạch dần, con số thứ hai giảm rõ.

**Biến thể khi điều kiện khác đi:** codebase lớn có nhiều code cũ thì đặt quality gate cho **code mới** (chỉ chặn phần thay đổi), không bắt sửa toàn bộ một lần; đội mới thì thống nhất formatter trước, tranh luận phong cách sau.

## 5. Bẫy thường gặp và sự cố

### 5.1 Tách hàm quá vụn

- **Triệu chứng:** đọc một luồng đơn giản phải nhảy qua 15 hàm hai dòng; tên hàm dài hơn thân hàm.
- **Nguyên nhân:** áp quy tắc "hàm nhỏ" máy móc, tách cả những bước không có ý nghĩa riêng.
- **Cách phát hiện:** hàm chỉ được gọi một lần và tên của nó không nói thêm gì so với một dòng code.
- **Cách sửa:** chỉ tách khi khối code có một ý nghĩa đặt tên được; inline lại các hàm không thêm giá trị.

### 5.2 Comment nói dối

- **Triệu chứng:** comment ghi "miễn phí vận chuyển từ 500.000", code dùng 300.000.
- **Nguyên nhân:** sửa code mà không sửa comment.
- **Cách sửa:** đưa thông tin vào tên (`FREE_SHIPPING_THRESHOLD`) thay vì comment; xoá comment lặp lại code.

### 5.3 DRY sai chỗ

- **Triệu chứng:** hai đoạn code trông giống nhau được gộp thành một hàm, rồi sau đó hàm phải thêm tham số `boolean` để phục vụ từng nơi.
- **Nguyên nhân:** gộp hai đoạn **giống về hình dạng** nhưng **khác về ý nghĩa** (phí vận chuyển và phí đóng gói tình cờ cùng công thức).
- **Cách sửa:** tách lại; chỉ gộp khi hai đoạn cùng thay đổi vì cùng một lý do. Chi tiết ở bài [Coupling, cohesion và DRY](design-principles-coupling-cohesion).

:::pitfall Refactor và sửa hành vi trong cùng một commit
Khi test đỏ, bạn không biết lỗi đến từ bước đổi cấu trúc hay từ bước sửa logic. Giữ hai loại thay đổi trong hai commit (và tốt nhất là hai pull request), như mục 4.2.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Quy tắc | Lợi ích | Khi áp dụng máy móc thì hại |
|---|---|---|
| Hàm nhỏ | Dễ đọc, dễ test | Luồng bị băm vụn |
| Không comment | Code tự giải thích | Mất lý do của quyết định khó |
| DRY | Một nơi để sửa | Gộp nhầm hai khái niệm khác nhau |
| Tên dài, đầy đủ | Rõ ý định | Tên 60 ký tự cho biến cục bộ ba dòng |
| Không `null` | Ít NPE | `Optional` dùng cho field, tham số làm code rối |

```text
Code sống lâu, nhiều người sửa?          -> giữ sạch ngay khi viết, review tên và ý định
Code cũ, rất bẩn, ít khi sửa?             -> để yên; chỉ dọn phần sắp phải sửa
Code cũ, bẩn, hay phải sửa?               -> test bao quanh rồi refactor từng bước
Đội chưa thống nhất phong cách?           -> formatter tự động trước, quy tắc sau
```

## 7. Góc phỏng vấn

:::interview "Code sạch là gì? Những quy tắc đặt tên và viết hàm nào bạn áp dụng hằng ngày?"
Code sạch là code người khác đọc hiểu được ý định và sửa được với rủi ro thấp. Đặt tên theo ý định và theo từ nghiệp vụ, class là danh từ, method là động từ, boolean đọc như câu hỏi, không viết tắt. Hàm làm một việc, một mức trừu tượng, ít tham số, không tác dụng phụ ẩn, dùng guard clause. Comment nói vì sao, không nói cái gì. Điểm cộng: kể một lần bạn refactor có test bảo vệ. Bị trừ điểm: đọc danh sách quy tắc mà không nêu lý do.
:::

:::interview "Xử lý lỗi theo Clean Code: vì sao không trả null, không nuốt exception?"
`null` không mang thông tin và dễ bị quên kiểm tra; lỗi bị nuốt lộ ra ở nơi khác dưới dạng khác (NPE, con số sai). Dùng `Optional` cho "có thể không có" ở giá trị trả về; exception có ngữ cảnh cho lỗi; phân biệt lỗi nghiệp vụ với lỗi kỹ thuật; xử lý tập trung ở biên (`@RestControllerAdvice`). Bị trừ điểm: `catch (Exception e) { e.printStackTrace(); }` rồi đi tiếp.
:::

## Key takeaways

- Code được đọc nhiều hơn được viết; Clean Code giảm thời gian đọc hiểu, phần lớn nhất của chi phí sửa đổi.
- Tên nói ý định và dùng từ nghiệp vụ; hàm làm một việc, ít tham số, không tác dụng phụ ẩn.
- Comment nói vì sao; nếu cần comment để giải thích cái gì, hãy đổi tên hoặc tách hàm.
- Không nuốt exception, không trả null để báo lỗi; dùng Optional và exception có ngữ cảnh.
- Refactor từng bước nhỏ có test bảo vệ, tách riêng khỏi thay đổi hành vi.
