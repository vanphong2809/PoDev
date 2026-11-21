---
id: art-design-principles-coupling-cohesion
slug: design-principles-coupling-cohesion
title: "Coupling, cohesion, Law of Demeter, Tell don't ask, DRY, KISS, YAGNI"
summary: "Hai thước đo gốc của thiết kế: coupling và cohesion; đóng gói, Law of Demeter và Tell don't ask; DRY, KISS, YAGNI nghĩa là gì và khi nào chúng mâu thuẫn; cách đo và giảm phụ thuộc trong code Java."
topic: solid-clean
subtopic: "Nguyên lý thiết kế"
level: basic
readTimeMin: 23
tags: [coupling, cohesion, encapsulation, law-of-demeter, tell-dont-ask, dry, kiss, yagni]
updatedAt: 2026-11-13
relatedQuestions: [q-solid-clean-09, q-solid-clean-10, q-solid-clean-11]
relatedArticles: [clean-code-basics, solid-srp-ocp, solid-dip-di-ioc, ddd-building-blocks]
---

SOLID, Clean Architecture, DDD và hầu hết design pattern đều quay về hai câu hỏi đơn giản: một thay đổi phải chạm vào **bao nhiêu chỗ**, và các thứ nằm cùng một chỗ có **thật sự thuộc về nhau** không. Đó là coupling và cohesion. Hiểu hai khái niệm này, cùng vài nguyên lý đi kèm (Law of Demeter, Tell don't ask, DRY, KISS, YAGNI), bạn tự suy ra được phần lớn các quy tắc thiết kế thay vì học thuộc. Phỏng vấn Junior hay hỏi "low coupling, high cohesion là gì"; câu trả lời tốt giải thích được bằng một thay đổi cụ thể.

## 1. Tổng quan: coupling và cohesion là gì và tại sao cần

Mục này trả lời: vì sao có những codebase sửa một chỗ hỏng mười chỗ, và hai thước đo nào giúp tránh điều đó.

### 1.1 Vấn đề cần giải quyết

Đội **ShopNow** đổi cách lưu địa chỉ giao hàng: tách "quận/huyện" thành mã hành chính thay vì chuỗi tự do. Thay đổi tưởng nhỏ này buộc sửa 23 file. Lý do: code ở khắp nơi viết kiểu `order.getCustomer().getAddress().getDistrict()` rồi tự so sánh chuỗi; class `OrderUtils` 1.800 dòng chứa từ hàm tính thuế tới hàm định dạng số điện thoại; logic "miễn phí vận chuyển từ 300.000" được chép ở sáu nơi, trong đó hai nơi đã lệch thành 250.000.

Không có lỗi nào riêng lẻ là nghiêm trọng. Vấn đề là **cấu trúc phụ thuộc**: kiến thức về địa chỉ bị rải khắp codebase, và những thứ không liên quan bị nhét chung một chỗ.

### 1.2 Coupling và cohesion là gì

- **Coupling** (độ kết dính giữa các phần) đo mức một module **phụ thuộc vào chi tiết** của module khác. Coupling cao nghĩa là đổi A buộc phải đổi B.
- **Cohesion** (độ gắn kết bên trong) đo mức các thành phần **bên trong** một module cùng phục vụ một mục đích. Cohesion cao nghĩa là mọi thứ trong class đều liên quan tới cùng một khái niệm.

Mục tiêu kinh điển: **low coupling, high cohesion**. Thứ hay thay đổi cùng nhau thì đặt cạnh nhau; thứ thay đổi vì lý do khác nhau thì tách ra, và nói chuyện với nhau qua giao diện hẹp.

Hình dung một toà nhà: mỗi căn hộ có bếp, phòng tắm, phòng ngủ phục vụ cùng một gia đình (cohesion cao); các căn hộ chỉ nối với nhau qua hành lang và đường ống chung có quy chuẩn (coupling thấp). Sửa bếp căn 301 không cần đục tường căn 302. Phép so sánh dừng ở chỗ: trong code, "đục tường nhà hàng xóm" (truy cập thẳng vào field của object khác) chỉ tốn một dòng, nên rất dễ xảy ra.

```text
 Coupling cao, cohesion thấp            Coupling thấp, cohesion cao
 [OrderUtils: thuế, địa chỉ, SĐT]       [Money]  [Address]  [PhoneNumber]
     ^   ^   ^   ^   ^                      ^         ^          ^
  23 nơi gọi, biết chi tiết bên trong    mỗi nơi chỉ gọi method công khai cần thiết
```

### 1.3 Dùng để làm gì

- **Ước lượng chi phí thay đổi**: coupling cao báo trước "sửa chỗ này sẽ lan".
- **Quyết định đặt code ở đâu**: logic thuộc về class sở hữu dữ liệu nó dùng.
- **Đánh giá thiết kế khi review**: hỏi "class này có mấy lý do để thay đổi?", "nơi gọi biết bao nhiêu về bên trong?".
- **Nền cho SOLID và kiến trúc**: SRP là cohesion, DIP và ISP là cách giảm coupling, Hexagonal là coupling có hướng.

### 1.4 Vì sao dùng các thước đo này (và khi nào không cực đoan)

| Cách nghĩ | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Đặt code ở đâu cũng được, miễn chạy | Nhanh lúc đầu | Mỗi thay đổi lan rộng | Script ngắn |
| **Low coupling, high cohesion** | Thay đổi cục bộ, dễ test, dễ hiểu | Cần suy nghĩ ranh giới | Code sống lâu |
| Tách tối đa, mọi thứ qua interface | Coupling rất thấp trên giấy | Quá nhiều tầng, khó lần theo | Hiếm khi |

**Khi nào không nên cực đoan:**

- Coupling bằng 0 là không thể và không đáng: code phải gọi nhau mới làm được việc. Mục tiêu là coupling **ổn định và hẹp**, không phải không có.
- Hai class nhỏ luôn thay đổi cùng nhau thì gộp lại có thể tốt hơn tách ra.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Clean Code](clean-code-basics).

- **Mục 2**: thuật ngữ.
- **Mục 3**: các mức coupling và cohesion, đóng gói, Law of Demeter, Tell don't ask (có sơ đồ động), DRY, KISS, YAGNI.
- **Mục 4**: sửa bài toán địa chỉ của ShopNow, tách `OrderUtils`, DRY đúng và sai, đo phụ thuộc bằng công cụ.
- **Mục 5–6**: bẫy và cách cân nhắc khi các nguyên lý mâu thuẫn.
- **Mục 7**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Coupling** | Mức phụ thuộc vào chi tiết của module khác | 23 file biết cấu trúc `Address` |
| **Cohesion** | Mức các phần trong module cùng một mục đích | `Money` chỉ lo tiền |
| **Encapsulation** (đóng gói) | Giấu dữ liệu và chi tiết, chỉ lộ hành vi cần thiết | `Order` không có setter cho `status` |
| **Law of Demeter** | Một method chỉ nói chuyện với "bạn trực tiếp", không với "bạn của bạn" | Tránh `a.getB().getC().doX()` |
| **Tell, don't ask** | Bảo object làm việc, thay vì hỏi dữ liệu rồi tự làm thay nó | `order.applyVoucher(v)` thay vì tự tính rồi set |
| **DRY** | Mỗi mẩu kiến thức có một nơi đại diện duy nhất | Ngưỡng miễn phí vận chuyển ở một hằng số |
| **KISS** | Giải pháp đơn giản nhất làm được việc | `if` thay cho ba class |
| **YAGNI** | Không xây cho nhu cầu chưa có | Không viết plugin system cho hai kênh thông báo |
| **Afferent / efferent coupling** | Số module phụ thuộc vào module này / module này phụ thuộc vào | `Money` có Ca cao, Ce thấp |

**Mô hình tư duy:** mỗi khi viết một lời gọi `x.y()`, bạn tạo ra một sợi dây phụ thuộc. Câu hỏi không phải "có dây hay không", mà "dây nối vào **giao diện ổn định** hay vào **chi tiết hay đổi**".

## 3. Cơ chế hoạt động

Mục này đi qua từng khái niệm: chúng đo gì, biểu hiện trong code thế nào, và hệ quả cho người viết code.

### 3.1 Các mức coupling, từ tệ tới chấp nhận được

Coupling không chỉ có "cao" và "thấp". Bảng dưới xếp các dạng phổ biến từ chặt nhất tới lỏng nhất (cách phân loại kinh điển, rút gọn cho code Java):

| Dạng | Biểu hiện trong Java | Vì sao có hại |
|---|---|---|
| Content coupling | Sửa trực tiếp field của object khác (`order.items.add(...)` vì field `public`) | Bất biến của object bị phá từ bên ngoài |
| Common / global coupling | Nhiều class cùng đọc ghi một biến `static` dùng chung | Thay đổi ở một nơi ảnh hưởng nơi không ngờ, khó test |
| Control coupling | Truyền cờ để điều khiển luồng bên trong (`export(orders, true)`) | Bên gọi phải biết bên trong có những nhánh nào |
| Stamp coupling | Truyền cả object lớn khi chỉ cần một phần (`ship(Order)` chỉ dùng địa chỉ) | Phụ thuộc vào cấu trúc không cần thiết |
| Data coupling | Chỉ truyền đúng dữ liệu cần (`ship(Address)`) | Chấp nhận được |
| Message coupling | Gọi qua interface hẹp, không biết cài đặt | Lỏng nhất, mục tiêu khi có thể |

Hai chỉ số giúp nhìn coupling ở mức package hay module:

1. **Afferent coupling (Ca)**: bao nhiêu module khác phụ thuộc vào module này. Ca cao nghĩa là module này **khó đổi**, vì đổi sẽ ảnh hưởng nhiều nơi.
2. **Efferent coupling (Ce)**: module này phụ thuộc vào bao nhiêu module khác. Ce cao nghĩa là module này **dễ bị ảnh hưởng** khi người khác đổi.

Module được nhiều nơi dùng (Ca cao) như `Money` nên ổn định và ít phụ thuộc (Ce thấp). Module nghiệp vụ hay thay đổi như `CheckoutService` thì ngược lại. Phụ thuộc nên đi **từ thứ hay đổi vào thứ ổn định**, không ngược lại.

**Hệ quả thực tế:** khi thêm một `import`, hỏi "class mình đang phụ thuộc vào có ổn định hơn class của mình không?". Nếu không, đó là phụ thuộc sai hướng.

### 3.2 Các mức cohesion

Cohesion cũng có thang bậc. Từ thấp tới cao:

1. **Coincidental**: các method nằm chung chỉ vì tình cờ (`Utils`, `Helper`): định dạng số điện thoại cạnh tính thuế.
2. **Logical**: cùng "loại" việc nhưng khác ngữ cảnh (`ValidationUtils` chứa kiểm tra email, đơn hàng, voucher).
3. **Temporal**: cùng chạy vào một thời điểm (`StartupTasks` làm sáu việc không liên quan khi khởi động).
4. **Communicational**: cùng làm việc trên một dữ liệu (các hàm báo cáo đều đọc bảng đơn hàng).
5. **Functional**: mọi phần cùng phục vụ một trách nhiệm duy nhất (`Money`: cộng, trừ, làm tròn, so sánh tiền).

Dấu hiệu cohesion thấp: các method trong class dùng **những tập field khác nhau**, không giao nhau. Nếu nửa số method dùng `taxRate`, nửa kia dùng `phoneRegex`, class đó thực chất là hai class.

**Hệ quả thực tế:** class tên `...Utils`, `...Helper`, `...Manager` gần như luôn có cohesion thấp. Khi thấy chúng, hỏi "mỗi hàm ở đây thực sự thuộc về khái niệm nào?" và chuyển hàm về đó.

### 3.3 Đóng gói và Law of Demeter

**Đóng gói** là điều kiện để coupling thấp: object giấu dữ liệu và chỉ lộ hành vi. Nếu `Order` lộ `getItems()` trả về danh sách sửa được, mọi nơi đều có thể (và sẽ) sửa nó, tức là đều phụ thuộc vào cấu trúc bên trong của `Order`.

**Law of Demeter** (nguyên lý "ít hiểu biết nhất") cụ thể hoá điều đó: một method của object `O` chỉ nên gọi method của:

1. chính `O`;
2. tham số của method;
3. object do method tạo ra;
4. field trực tiếp của `O`.

Không gọi method trên object **được trả về** từ một lời gọi khác. Chuỗi `order.getCustomer().getAddress().getDistrict()` vi phạm: `ShippingService` giờ biết rằng đơn có khách, khách có địa chỉ, địa chỉ có quận. Sơ đồ dưới đây cho thấy sợi dây phụ thuộc kéo dài thế nào:

```flow
title: "Train wreck": một dòng code kéo phụ thuộc qua bốn class
actors: ShippingService, Order, Customer, Address
ShippingService -> Order: getCustomer() | Bước 1: phụ thuộc vào việc Order có Customer.
Order --> ShippingService: Customer
ShippingService -> Customer: getAddress() | Bước 2: giờ phụ thuộc cả cấu trúc của Customer.
Customer --> ShippingService: Address
ShippingService -> Address: getDistrict() | Bước 3: và cả cấu trúc của Address.
Address --> ShippingService: "Quận 7" (chuỗi) | Đổi quận sang mã hành chính: ShippingService vỡ dù không liên quan tới khách hàng.
note: Đơn hàng giao tới địa chỉ khác địa chỉ của khách? Chuỗi này còn sai cả về nghiệp vụ.
```

Cách sửa không phải là thêm method chuyển tiếp ở mọi tầng (`order.getCustomerAddressDistrict()`), mà là hỏi **ai thật sự sở hữu thông tin**: đơn hàng có **địa chỉ giao hàng** của riêng nó. `ShippingService` cần `order.shippingAddress()`, và nhờ `Address` tự trả lời câu hỏi nghiệp vụ (`address.zone()`).

Lưu ý: chuỗi gọi trên **cấu trúc dữ liệu** hoặc API fluent (`builder.a().b().c()`, `stream.filter().map()`) không vi phạm tinh thần của Law of Demeter, vì mỗi bước trả về cùng một loại object hoặc giá trị, không đào sâu vào cấu trúc của object khác.

**Hệ quả thực tế:** mỗi dấu chấm thứ hai trong một biểu thức là một câu hỏi để xem xét, không phải lỗi tự động.

### 3.4 Tell, don't ask

Law of Demeter nói **đừng đi xa**; Tell, don't ask nói **đừng tự làm thay**. Thay vì hỏi object về trạng thái rồi tự quyết định và tự thay đổi nó, hãy bảo object làm việc đó, để logic nằm cạnh dữ liệu:

```flow
title: Tell, don't ask: đơn hàng tự áp voucher và tự kiểm tra
actors: CheckoutService, Order, Voucher
CheckoutService -> Order: applyVoucher(voucher) | Bảo đơn làm, không hỏi dữ liệu để tự tính.
Order -> Order: trạng thái còn NEW? | Đơn tự kiểm tra bất biến của nó.
Order -> Voucher: discountFor(itemsTotal) | Voucher tự biết cách tính giảm giá của nó.
Voucher --> Order: 40.000
Order -> Order: giảm giá không vượt tổng tiền; ghi nhận voucher | Quy tắc nằm ở đúng một chỗ.
Order --> CheckoutService: xong (hoặc exception nghiệp vụ)
note: Phiên bản "ask": service tự đọc status, items, tự tính, tự gọi setDiscount(); quy tắc rải ở mọi service
```

Phiên bản "ask" có cùng kết quả hôm nay, nhưng quy tắc "giảm giá không vượt tổng tiền" phải được chép ở mọi nơi áp voucher (checkout web, app, quản trị viên tạo đơn hộ), và sớm muộn một nơi quên.

**Hệ quả thực tế:** khi thấy service đọc ba getter của một object rồi gọi một setter trên chính object đó, đó là ứng viên để chuyển logic vào object (smell "feature envy" ở bài [Clean Code](clean-code-basics)).

### 3.5 DRY, KISS, YAGNI

Ba nguyên lý ngắn gọn, hay được trích dẫn và hay bị hiểu sai:

1. **DRY** (Don't Repeat Yourself, sách *The Pragmatic Programmer*): mỗi mẩu **kiến thức** có một nơi đại diện duy nhất. Trọng tâm là kiến thức, không phải dòng code. Hai đoạn code giống hệt nhau nhưng đại diện cho hai quy tắc nghiệp vụ khác nhau **không** vi phạm DRY; gộp chúng lại mới là lỗi, vì khi một quy tắc đổi, quy tắc kia bị đổi theo.
2. **KISS** (Keep It Simple): chọn giải pháp đơn giản nhất giải quyết được bài toán **hiện tại**. Đơn giản không có nghĩa là ngắn nhất; nó có nghĩa là ít khái niệm phải hiểu nhất.
3. **YAGNI** (You Aren't Gonna Need It, từ Extreme Programming): không xây chức năng hay điểm mở rộng cho nhu cầu đoán trước. Chi phí của việc xây trước gồm cả thời gian viết, độ phức tạp phải mang theo, và rủi ro đoán sai hướng.

Chúng mâu thuẫn ở đâu:

- **DRY và coupling**: gộp hai đoạn code tương tự vào một hàm dùng chung tạo ra coupling giữa hai nơi gọi. Nếu chúng thay đổi vì lý do khác nhau, sự lặp lại rẻ hơn sự kết dính.
- **KISS và low coupling**: một interface tách hai class làm coupling thấp hơn nhưng thêm một khái niệm. Với hai class nhỏ, ổn định, gọi trực tiếp đơn giản hơn.
- **YAGNI và Open/Closed**: thiết kế để mở rộng là đầu tư trước. Chỉ đáng khi đã có bằng chứng sẽ có biến thể (thường là biến thể thứ hai, thứ ba thật sự xuất hiện).

**Hệ quả thực tế:** khi các nguyên lý kéo về hai hướng, quay lại câu hỏi gốc: **lựa chọn nào làm thay đổi tiếp theo rẻ hơn**, dựa trên những thay đổi đã thực sự xảy ra (lịch sử commit), không dựa trên phỏng đoán.

## 4. Sử dụng trong thực tế

Mục này áp dụng các nguyên lý vào bài toán địa chỉ của ShopNow, tách `OrderUtils`, xử lý trùng lặp đúng cách, và đo phụ thuộc bằng công cụ.

### 4.1 Sửa "train wreck" bằng đúng người sở hữu thông tin

Trước: `ShippingService` đào sâu vào khách hàng để lấy quận, rồi tự so sánh chuỗi.

```java
public long feeFor(Order order) {
    String district = order.getCustomer().getAddress().getDistrict();   // biết 3 tầng cấu trúc
    if (district.equals("Quận 1") || district.equals("Quận 3")) return 20_000;
    if (district.startsWith("Huyện")) return 45_000;
    return 30_000;
}
```

Sau: đơn hàng có địa chỉ giao hàng của riêng nó; địa chỉ tự trả lời "thuộc vùng giá nào". `ShippingService` chỉ nói chuyện với bạn trực tiếp.

```java
public record Address(String street, DistrictCode district, String city) {
    public ShippingZone zone() {                     // địa chỉ tự trả lời câu hỏi nghiệp vụ
        return ShippingZone.of(district);
    }
}

public class Order {
    private final Address shippingAddress;           // địa chỉ giao hàng, có thể khác địa chỉ khách
    public Address shippingAddress() { return shippingAddress; }
}

@Service
public class ShippingService {
    private final ShippingRates rates;
    public ShippingService(ShippingRates rates) { this.rates = rates; }

    public Money feeFor(Order order) {
        return rates.rateFor(order.shippingAddress().zone());   // một bước, tới thứ ổn định
    }
}
```

Ba điểm quyết định:

- **`DistrictCode` thay cho chuỗi**: khi đổi từ tên quận sang mã hành chính, chỉ `DistrictCode` và `ShippingZone.of()` thay đổi.
- **`shippingAddress` thuộc về `Order`**: đúng nghiệp vụ (giao tới văn phòng, giao làm quà) và cắt bỏ phụ thuộc vào `Customer`.
- **`ShippingRates` là interface**: `ShippingService` không biết bảng giá đọc từ file, database hay API.

Cách kiểm chứng: đếm số file import `Customer` trong package vận chuyển trước và sau (`grep -rl "import vn.shopnow.customer" src/main/java/vn/shopnow/shipping`); con số nên về 0. Lần đổi cấu trúc quận tiếp theo chỉ chạm 2 file thay vì 23.

### 4.2 Tell, don't ask: chuyển quy tắc vào `Order`

Trước: mỗi nơi áp voucher tự kiểm tra và tự tính.

```java
// CheckoutService (và cả AdminOrderService, MobileCheckoutService...)
if (order.getStatus() == OrderStatus.NEW) {
    long discount = voucher.getType().equals("PCT")
        ? order.getItemsTotal() * voucher.getValue() / 100 : voucher.getValue();
    order.setDiscount(Math.min(discount, order.getItemsTotal()));
    order.setVoucherCode(voucher.getCode());
}
```

Sau: đơn hàng tự áp, voucher tự tính; setter biến mất.

```java
public class Order {
    private OrderStatus status = OrderStatus.NEW;
    private Money discount = Money.ZERO;
    private String voucherCode;

    public void applyVoucher(Voucher voucher) {
        if (status != OrderStatus.NEW) throw new OrderAlreadyPlacedException(id);
        Money amount = voucher.discountFor(itemsTotal());
        this.discount = amount.min(itemsTotal());       // giảm giá không vượt tổng: một chỗ duy nhất
        this.voucherCode = voucher.code();
    }
}

public sealed interface Voucher permits PercentVoucher, FixedVoucher {
    String code();
    Money discountFor(Money itemsTotal);
}
```

Mọi nơi áp voucher giờ gọi một dòng `order.applyVoucher(voucher)`. Cách kiểm chứng: unit test cho `Order` thuần Java (không Spring, không database) phủ các trường hợp: đơn đã đặt, giảm giá vượt tổng, voucher phần trăm và cố định. Biến thể: nếu quy tắc áp voucher cần dữ liệu ngoài đơn (khách đã dùng voucher này chưa), phần đó thuộc về một **domain service** nhận cả đơn và lịch sử khách; đơn vẫn giữ quy tắc của riêng nó.

### 4.3 Tách `OrderUtils` theo cohesion

`OrderUtils` 1.800 dòng có cohesion "tình cờ". Cách tách an toàn: nhóm các hàm theo **dữ liệu chúng dùng**, rồi chuyển từng nhóm về class sở hữu khái niệm đó.

| Nhóm hàm trong `OrderUtils` | Dữ liệu dùng | Chuyển về |
|---|---|---|
| `formatVnd`, `roundToThousand`, `addMoney` | số tiền | `Money` (value object) |
| `normalizePhone`, `isValidPhone` | số điện thoại | `PhoneNumber` |
| `calcVat`, `vatRateFor` | tiền, loại hàng | `TaxPolicy` |
| `isWeekendSale`, `saleMultiplier` | thời gian, chiến dịch | `Campaign` |

Mỗi bước: tạo class đích, chuyển một hàm (IDE: Move), để hàm cũ trong `OrderUtils` gọi sang hàm mới và đánh dấu `@Deprecated`, chạy test, commit. Khi không còn nơi gọi hàm cũ, xoá nó. Sau vài tuần `OrderUtils` biến mất, và mỗi class mới có cohesion chức năng: tên nói đúng nó làm gì.

### 4.4 DRY đúng và DRY sai

Hai đoạn code dưới đây giống hệt nhau về hình dạng:

```java
long packagingFee = itemsCount <= 3 ? 5_000 : 5_000 + (itemsCount - 3) * 1_000;   // phí đóng gói
long handlingFee  = itemsCount <= 3 ? 5_000 : 5_000 + (itemsCount - 3) * 1_000;   // phí xử lý kho
```

Có nên gộp thành `feeByItemCount(itemsCount)`? Câu hỏi đúng là: **hai quy tắc này có cùng một nguồn kiến thức không?** Phí đóng gói do đội vận hành quyết định, phí xử lý kho do hợp đồng với kho bên thứ ba; chúng **tình cờ** bằng nhau. Gộp lại thì lần sau hợp đồng kho đổi giá, phí đóng gói đổi theo một cách vô tình. Ở đây, giữ hai hàm riêng với tên riêng là đúng DRY.

Ngược lại, ngưỡng "miễn phí vận chuyển từ 300.000" xuất hiện ở sáu nơi là **cùng một** quy tắc kinh doanh: phải có một nơi duy nhất (`ShippingPolicy.FREE_SHIPPING_THRESHOLD` hoặc cấu hình), vì khi marketing đổi ngưỡng, cả sáu nơi phải đổi cùng lúc.

Cách kiểm chứng: dùng công cụ tìm code trùng lặp (SonarQube "duplicated blocks", PMD CPD) để **phát hiện**, nhưng quyết định gộp hay không là việc của người hiểu nghiệp vụ.

### 4.5 Đo phụ thuộc bằng công cụ

Coupling đo được, nên không cần dựa vào cảm giác:

| Công cụ | Đo gì | Cách dùng |
|---|---|---|
| `jdeps` (có sẵn trong JDK) | Phụ thuộc giữa package và module | `jdeps -verbose:package -cp libs/* target/classes` |
| IntelliJ "Analyze Dependency Matrix" | Ma trận phụ thuộc giữa package, phát hiện vòng | Menu Code → Analyze Code |
| ArchUnit | Viết luật phụ thuộc thành test | Chặn package `shipping` phụ thuộc `customer` |
| SonarQube | Độ phức tạp, trùng lặp, vòng phụ thuộc | Quality gate cho code mới |

Luật ArchUnit cho ví dụ ở mục 4.1, chạy trong bộ test thường:

```java
@AnalyzeClasses(packages = "vn.shopnow")
class DependencyRulesTest {
    @ArchTest
    static final ArchRule shippingDoesNotKnowCustomers = noClasses()
        .that().resideInAPackage("..shipping..")
        .should().dependOnClassesThat().resideInAPackage("..customer..");

    @ArchTest
    static final ArchRule noCycles = slices().matching("vn.shopnow.(*)..").should().beFreeOfCycles();
}
```

Luật thứ hai chặn **vòng phụ thuộc** giữa các package, dạng coupling khó gỡ nhất: A cần B, B cần A, không thể đổi một bên mà không chạm bên kia. Biến thể: với codebase cũ nhiều vi phạm, ArchUnit có cơ chế "freeze" để ghi nhận vi phạm hiện có và chỉ chặn vi phạm mới.

## 5. Bẫy thường gặp và sự cố

### 5.1 Method chuyển tiếp ở mọi tầng

- **Triệu chứng:** `Order.getCustomerAddressDistrictName()` gọi `customer.getAddressDistrictName()` gọi `address.getDistrictName()`.
- **Nguyên nhân:** "sửa" Law of Demeter bằng cách giấu chuỗi gọi, không đổi ai sở hữu thông tin.
- **Cách sửa:** hỏi object nào nên **trả lời câu hỏi nghiệp vụ**, chuyển logic về đó (mục 4.1).

### 5.2 DRY theo hình dạng code

- **Triệu chứng:** hàm dùng chung có tham số `boolean` hoặc `type` để phục vụ từng nơi gọi; sửa cho nơi này làm hỏng nơi kia.
- **Nguyên nhân:** gộp các đoạn giống nhau về hình dạng nhưng khác về ý nghĩa.
- **Cách sửa:** tách lại; chỉ gộp khi cùng một nguồn kiến thức.

### 5.3 Getter và setter cho mọi field

- **Triệu chứng:** mọi logic nằm ở service, entity chỉ là túi dữ liệu; quy tắc bị chép nhiều nơi.
- **Nguyên nhân:** sinh getter/setter tự động (Lombok `@Data`) cho mọi class, đóng gói chỉ còn trên danh nghĩa.
- **Cách sửa:** bỏ setter, thêm method nghiệp vụ có kiểm tra (Tell, don't ask). Mô hình này được bàn kỹ ở bài [DDD building blocks](ddd-building-blocks).

:::pitfall YAGNI làm cớ để không thiết kế
YAGNI nói không xây **tính năng** chưa cần, không nói bỏ qua **cấu trúc** cho tính năng đang làm. Đặt logic đúng chỗ, tên đúng nghĩa, phụ thuộc đúng hướng không tốn thêm thời gian đáng kể và không phải là "xây trước".
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Nguyên lý | Câu hỏi nó đặt ra | Khi áp máy móc thì hại |
|---|---|---|
| Low coupling | Đổi A có buộc đổi B? | Interface cho mọi thứ, quá nhiều tầng |
| High cohesion | Mọi thứ trong class có cùng mục đích? | Tách vụn thành hàng trăm class nhỏ |
| Law of Demeter | Mình có đang đào sâu vào object khác? | Method chuyển tiếp vô nghĩa |
| Tell, don't ask | Logic có nằm cạnh dữ liệu? | Entity ôm cả logic cần dữ liệu ngoài |
| DRY | Kiến thức này có một nơi đại diện? | Gộp hai quy tắc tình cờ giống nhau |
| KISS, YAGNI | Có cách đơn giản hơn cho nhu cầu hiện tại? | Bỏ qua cấu trúc cơ bản |

```text
Một thay đổi phải sửa nhiều file?         -> coupling cao: gom kiến thức về một chỗ
Class có tên Utils/Helper/Manager?        -> cohesion thấp: chuyển hàm về khái niệm sở hữu
Chuỗi a.getB().getC()?                    -> ai nên trả lời câu hỏi này?
Service đọc getter rồi gọi setter?        -> chuyển logic vào object (Tell, don't ask)
Hai đoạn code giống nhau?                 -> cùng một quy tắc thì gộp, tình cờ giống thì giữ
```

## 7. Góc phỏng vấn

:::interview "Coupling và cohesion là gì? Vì sao nói low coupling, high cohesion?"
Coupling là mức một module phụ thuộc vào chi tiết của module khác; cohesion là mức các phần trong một module cùng phục vụ một mục đích. Coupling thấp làm thay đổi không lan; cohesion cao làm thứ thay đổi cùng nhau nằm cạnh nhau. Ví dụ: 23 file biết cấu trúc địa chỉ (coupling cao), `OrderUtils` chứa đủ thứ (cohesion thấp); sửa bằng cách để `Address` tự trả lời câu hỏi vùng giá và tách `OrderUtils` theo khái niệm. Điểm cộng: nêu phụ thuộc nên đi từ thứ hay đổi vào thứ ổn định. Bị trừ điểm: chỉ đọc định nghĩa.
:::

:::interview "DRY, KISS, YAGNI là gì? Khi nào DRY áp dụng máy móc lại gây hại?"
DRY: mỗi mẩu kiến thức một nơi đại diện; KISS: giải pháp đơn giản nhất cho nhu cầu hiện tại; YAGNI: không xây cho nhu cầu đoán trước. DRY gây hại khi gộp hai đoạn code giống nhau về hình dạng nhưng là hai quy tắc khác nhau: tạo coupling giữa hai nơi, và hàm chung phải thêm cờ để phục vụ từng nơi. Câu hỏi quyết định: hai đoạn có thay đổi vì cùng một lý do không.
:::

## Key takeaways

- Coupling đo mức phụ thuộc vào chi tiết của module khác; cohesion đo mức các phần trong module cùng một mục đích.
- Phụ thuộc nên đi từ thứ hay thay đổi vào thứ ổn định; vòng phụ thuộc là dạng khó gỡ nhất.
- Law of Demeter: không đào sâu qua object khác; sửa bằng cách hỏi ai sở hữu thông tin, không bằng method chuyển tiếp.
- Tell, don't ask: bảo object làm việc để quy tắc nằm cạnh dữ liệu và ở một chỗ.
- DRY là về kiến thức, không về hình dạng code; khi các nguyên lý mâu thuẫn, chọn cách làm thay đổi tiếp theo rẻ hơn.
