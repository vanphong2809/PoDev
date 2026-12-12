---
id: art-design-principles-coupling-cohesion
slug: design-principles-coupling-cohesion
title: "Coupling, cohesion, Law of Demeter, Tell don't ask, DRY, KISS, YAGNI"
summary: "Nền tảng thiết kế code Java/Spring: đo và giảm coupling bằng jdeps/ArchUnit, tách OrderUtils tăng cohesion, sửa chuỗi train wreck theo Law of Demeter và Tell don't ask, và phân biệt DRY đúng với DRY gây hại."
topic: solid-clean
subtopic: "Nguyên lý thiết kế"
level: basic
readTimeMin: 24
tags: [coupling, cohesion, encapsulation, law-of-demeter, tell-dont-ask, dry, kiss, yagni]
updatedAt: 2026-12-12
relatedQuestions: [q-solid-clean-09, q-solid-clean-10, q-solid-clean-11]
relatedArticles: [clean-code-basics, solid-srp-ocp, solid-dip-di-ioc, ddd-building-blocks]
---

SOLID, Hexagonal Architecture, DDD hay gần như mọi design pattern rốt cuộc đều xoay quanh đúng hai câu hỏi thực dụng: **sửa một chỗ thì bao nhiêu file khác bị vỡ theo**, và **những thứ nằm chung một file có thực sự thuộc về nhau không**? Đó chính là **coupling** và **cohesion**. Nắm vững hai thước đo gốc này cùng **Law of Demeter**, **Tell, don't ask** và bộ ba **DRY / KISS / YAGNI**, bạn sẽ tự suy ra được quyết định thiết kế đúng trên mỗi PR thay vì học thuộc khẩu hiệu.

*(Đã thuộc định nghĩa cơ bản? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 2.2 về đo phụ thuộc với ArchUnit/`jdeps`, Mục 3 về refactor chuỗi `getA().getB().getC()` và Mục 4 về cách xử lý khi DRY mâu thuẫn với coupling.)*

## 1. Bài toán thực tế và bản chất của Coupling và Cohesion

### 1.1 Nỗi đau trong codebase: đổi định dạng quận, mở PR sửa 23 file

Đội **ShopNow** có một ticket tưởng chừng rất nhỏ: đổi tên quận/huyện trên địa chỉ giao hàng từ chuỗi tự do (`"Quận 1"`) sang mã hành chính chuẩn. Kết quả là PR phải chạm tới **23 file** trên khắp 4 module. Mở code ra, nguyên nhân hiện lên ngay trước mắt:

```java
// 1) COUPLING CAO (Train wreck): ShippingService đào qua 3 tầng cấu trúc
public long feeFor(Order order) {
    String district = order.getCustomer().getAddress().getDistrict();
    if (district.equals("Quận 1") || district.equals("Quận 3")) return 20_000;
    if (district.startsWith("Huyện")) return 45_000;
    return 30_000;
}

// 2) COHESION THẤP: OrderUtils 1.800 dòng ôm đủ thứ không liên quan
public class OrderUtils {
    public static long calcVat(long amount) { /* ... */ }
    public static String normalizePhone(String raw) { /* ... */ }
    public static boolean isFreeShipping(long total) { return total >= 300_000; } // chép ở 6 nơi!
}

// 3) ASK THAY VÌ TELL: service đọc hết dữ liệu rồi tự set, quy tắc bị chép nhiều nơi
if (order.getStatus() == OrderStatus.NEW) {
    long disc = calcDiscount(voucher, order.getItemsTotal());
    order.setDiscount(Math.min(disc, order.getItemsTotal()));
    order.setVoucherCode(voucher.getCode());
}
```

Không một dòng nào ở trên sai cú pháp, nhưng cấu trúc phụ thuộc khiến mọi thay đổi đều đắt đỏ: tri thức về địa chỉ rải ở 23 file, ngưỡng freeship `300.000` bị chép ở 6 nơi (hai nơi đã lệch thành `250.000`), còn `OrderUtils` biến thành bãi rác tiện ích ai cũng sửa và ai cũng sợ đụng.

### 1.2 Bản chất và mô hình tư duy: Low Coupling, High Cohesion

- **Coupling** (độ kết dính giữa các module) đo mức một module **phụ thuộc vào chi tiết bên trong** của module khác. Coupling cao đồng nghĩa đổi A kéo theo phải sửa B.
- **Cohesion** (độ gắn kết bên trong) đo mức các thành phần **bên trong** một class/package cùng phục vụ một mục đích duy nhất. Cohesion cao giúp mọi thứ luôn đổi cùng nhau nằm cạnh nhau.
- **Encapsulation** (đóng gói) là nền tảng để giữ coupling thấp: giấu cấu trúc dữ liệu bên trong và chỉ mở ra hành vi nghiệp vụ có kiểm soát.

```text
  Coupling CAO, Cohesion THẤP         Coupling THẤP, Cohesion CAO
  [ OrderUtils: thuế, SĐT, địa chỉ ]  [Money] [Address] [PhoneNumber]
      ^     ^     ^     ^     ^          ^        ^           ^
   23 nơi gọi, đào sâu vào cấu trúc    chỉ gọi hành vi công khai cần
```

**Mô hình tư duy:** mỗi câu lệnh `import` hay lời gọi `x.y()` đều tạo ra một sợi dây phụ thuộc. Mục tiêu không phải cắt sạch dây (coupling bằng 0 là bất khả thi), mà là **nối dây từ thứ hay thay đổi vào giao diện hẹp và ổn định** — đây cũng chính là gốc rễ của [SRP, OCP](solid-srp-ocp) và [DIP](solid-dip-di-ioc).

## 2. Coupling và Cohesion: thang đo, tách `OrderUtils` và chặn vòng phụ thuộc

Để không tranh cãi bằng cảm tính trên PR, bạn cần gọi đúng tên mức độ coupling/cohesion và đo phụ thuộc bằng công cụ tự động.

### 2.1 Thang mức coupling, cohesion và hướng phụ thuộc ổn định

Coupling có thang bậc rõ ràng từ chặt nhất (nguy hiểm nhất) tới lỏng nhất (đáng hướng tới):

| Mức coupling | Biểu hiện trong Java | Tác động thực tế |
|---|---|---|
| **Content** | Truy cập/sửa thẳng field `public` của object khác (`order.items.add(...)`) | Phá bất biến từ bên ngoài |
| **Global / Common** | Nhiều class cùng đọc ghi biến `static` dùng chung | Lỗi chéo khó lần, không chạy test song song được |
| **Control** | Truyền cờ `boolean`/`int` điều khiển nhánh bên trong (`export(list, true)`) | Bên gọi phải biết luồng rẽ nhánh nội bộ |
| **Stamp** | Truyền cả object lớn (`ship(Order)`) khi chỉ cần 1 field (`Address`) | Kéo phụ thuộc thừa, khó tái dùng & khó mock |
| **Data** | Chỉ truyền đúng giá trị cần (`ship(Address)`) | An toàn, chấp nhận được |
| **Message** | Gọi qua interface hẹp không biết cài đặt (`ShippingRates.rateFor(zone)`) | Lỏng nhất, dễ mở rộng và test |

Ở cấp package/module, bạn đánh giá hướng phụ thuộc qua hai chỉ số: **Afferent coupling (Ca)** là số module khác phụ thuộc vào module này (Ca cao → đổi rất tốn kém), và **Efferent coupling (Ce)** là số module mà module này phụ thuộc vào (Ce cao → dễ vỡ khi nơi khác đổi). Quy tắc bất biến: **phụ thuộc phải đi từ nơi hay thay đổi (Ce cao) vào nơi ổn định (Ca cao, Ce thấp)** như `Money` hay `OrderId`.

Tương tự, cohesion đi từ thấp tới cao: **Coincidental** (gom ngẫu nhiên như `OrderUtils`) → **Logical** (cùng loại việc khác ngữ cảnh như `ValidationUtils`) → **Temporal** (chạy cùng lúc như `StartupTasks`) → **Communicational** (cùng đọc một tập dữ liệu) → **Functional** (mọi thành phần cùng phục vụ một khái niệm duy nhất như `Money`). Dấu hiệu nhanh nhất nhận ra cohesion thấp là **các method trong cùng class dùng những tập field không giao nhau**.

### 2.2 Tách `OrderUtils` theo dữ liệu và khóa phụ thuộc bằng ArchUnit

Để dọn một `OrderUtils` 1.800 dòng mà không gây "big bang" conflict cả team, hãy gom các hàm theo **dữ liệu chúng thao tác** rồi chuyển dần từng nhóm về khái niệm sở hữu:

| Nhóm hàm trong `OrderUtils` | Dữ liệu thao tác | Chuyển về class có Functional Cohesion |
|---|---|---|
| `formatVnd`, `roundToThousand`, `addMoney` | Số tiền | `Money` (value object) |
| `normalizePhone`, `isValidPhone` | Số điện thoại | `PhoneNumber` |
| `calcVat`, `vatRateFor` | Tiền, nhóm thuế | `TaxPolicy` |
| `isWeekendSale`, `saleMultiplier` | Thời gian, chiến dịch | `Campaign` |

Quy trình an toàn từng PR nhỏ: tạo class đích, chuyển logic sang đó, giữ hàm cũ trong `OrderUtils` uỷ quyền sang hàm mới kèm `@Deprecated`, chạy test và commit. Khi IDE báo 0 chỗ gọi hàm cũ thì xoá.

Song song đó, đo và khóa chặt ranh giới coupling bằng công cụ thay vì nhắc miệng trong buổi review: dùng `jdeps -verbose:package target/classes`, **Analyze Dependency Matrix** trong IntelliJ, và đặc biệt là **ArchUnit** chạy thẳng trong JUnit CI để chặn phụ thuộc sai hướng và **vòng phụ thuộc (cyclic dependency)** — dạng coupling tệ nhất vì A và B không thể đổi, test hay tách rời độc lập nhau:

```java
@AnalyzeClasses(packages = "vn.shopnow")
class DependencyRulesTest {
    @ArchTest
    static final ArchRule shippingDoesNotDependOnCustomer = noClasses()
        .that().resideInAPackage("..shipping..")
        .should().dependOnClassesThat().resideInAPackage("..customer..");

    @ArchTest
    static final ArchRule packagesMustBeFreeOfCycles = slices()
        .matching("vn.shopnow.(*)..")
        .should().beFreeOfCycles();
}
```

Với codebase cũ đang sẵn nhiều vi phạm, bọc rule bằng `FreezingArchRule.freeze(...)` để ghi nhận danh sách lỗi cũ và chỉ chặn các PR tạo ra vi phạm mới.

## 3. Law of Demeter và "Tell, don't ask": cắt train wreck và kéo logic về cạnh dữ liệu

Hai nguyên lý thực chiến nhất để giảm coupling ở mức class chính là **Law of Demeter** (đừng đào sâu sang nhà hàng xóm) và **Tell, don't ask** (đừng tự làm thay object khác).

### 3.1 Law of Demeter: sửa chuỗi `a.getB().getC()` bằng đúng chủ sở hữu

**Law of Demeter (LoD)** quy định một method của object `O` chỉ nên gọi method trên: (1) chính `O`, (2) tham số truyền vào, (3) object do chính method đó tạo ra, và (4) các field trực tiếp của `O` — **không đào sâu qua object trả về từ lời gọi khác**.

Sơ đồ dưới đây cho thấy một dòng `order.getCustomer().getAddress().getDistrict()` (gọi là **train wreck**) đã kéo `ShippingService` dính vào cấu trúc của cả 3 class phía sau thế nào:

```flow
title: Train wreck: một dòng code kéo phụ thuộc qua bốn class
actors: ShippingService, Order, Customer, Address
ShippingService -> Order: getCustomer() | Phụ thuộc 1: Order phải có Customer.
Order --> ShippingService: Customer
ShippingService -> Customer: getAddress() | Phụ thuộc 2: dính cấu trúc Customer.
Customer --> ShippingService: Address
ShippingService -> Address: getDistrict() | Phụ thuộc 3: dính kiểu chuỗi của Address.
Address --> ShippingService: "Quận 1" | Đổi sang mã hành chính -> ShippingService vỡ theo.
note: Sai cả nghiệp vụ: đơn tặng quà giao tới địa chỉ khác địa chỉ thường trú của khách!
```

**Sau khi refactor**, ta hỏi *ai thực sự sở hữu thông tin*: `Order` sở hữu địa chỉ giao hàng riêng (`shippingAddress()`), còn `Address` tự trả lời câu hỏi nghiệp vụ (`zone()`):

```java
// SAU KHI SỬA: mỗi khái niệm giữ đúng dữ liệu và trả lời đúng câu hỏi của nó
public record Address(String street, DistrictCode district, String city) {
    public ShippingZone zone() {
        return ShippingZone.of(district);
    }
}

public class Order {
    private final Address shippingAddress;

    public Order(Address shippingAddress) {
        this.shippingAddress = Objects.requireNonNull(shippingAddress);
    }

    public Address shippingAddress() {
        return shippingAddress;
    }
}

@Service
public class ShippingService {
    private final ShippingRates rates;

    public ShippingService(ShippingRates rates) {
        this.rates = rates;
    }

    public Money feeFor(Order order) {
        return rates.rateFor(order.shippingAddress().zone());
    }
}
```

Lần tới khi Nhà nước sáp nhập quận/huyện hay đổi mã hành chính, bạn chỉ sửa `DistrictCode` và `ShippingZone.of()` (2 file thay vì 23 file). Kiểm chứng nhanh bằng ArchUnit ở Mục 2.2: số file import `vn.shopnow.customer` trong package `shipping` về đúng `0`.

*(Ngoại lệ quan trọng: **fluent API** như `Builder`, `Stream` (`list.stream().filter(...).map(...).toList()`) hay `Optional` chaining **không** vi phạm tinh thần Law of Demeter vì mỗi bước trả về cùng một kiểu trừu tượng/dòng dữ liệu, không đào sâu vào cấu trúc nội bộ của các domain object khác nhau.)*

### 3.2 Tell, don't ask: bỏ setter bừa bãi, đưa quy tắc về đúng object

Trong khi Law of Demeter khuyên **đừng đi xa**, **Tell, don't ask** khuyên **đừng hỏi dữ liệu rồi tự tính và tự gọi setter thay cho object**. Hãy bảo object tự thực hiện hành vi nghiệp vụ để bất biến luôn được bảo vệ tại một nơi duy nhất (nền tảng của Rich Domain Model trong [DDD building blocks](ddd-building-blocks)):

```flow
title: Tell, don't ask: Order tự kiểm tra bất biến và áp voucher
actors: CheckoutService, Order, Voucher
CheckoutService -> Order: applyVoucher(voucher) | Bảo Order làm thay vì đọc getter rồi setDiscount().
Order -> Order: kiểm tra status == NEW | Bất biến được bảo vệ ở đúng một chỗ.
Order -> Voucher: discountFor(itemsTotal) | Voucher tự tính mức giảm theo loại của nó.
Voucher --> Order: 40.000
Order -> Order: giữ discount <= itemsTotal; lưu voucherCode
Order --> CheckoutService: hoàn tất (hoặc ném OrderAlreadyPlacedException)
note: Mọi kênh (web, mobile, admin) gọi chung 1 dòng order.applyVoucher(voucher)
```

Kết hợp Java 21 `sealed interface` cho `Voucher`, đoạn code trở nên gọn, không còn `setDiscount()` hay `setStatus()` công khai:

```java
public sealed interface Voucher permits PercentVoucher, FixedVoucher {
    String code();
    Money discountFor(Money itemsTotal);
}

public class Order {
    private final OrderId id;
    private final List<OrderLine> lines;
    private OrderStatus status = OrderStatus.NEW;
    private Money discount = Money.ZERO;
    private String voucherCode;

    public void applyVoucher(Voucher voucher) {
        if (status != OrderStatus.NEW) {
            throw new OrderAlreadyPlacedException(id);
        }
        Money computed = voucher.discountFor(itemsTotal());
        this.discount = computed.min(itemsTotal()); // bất biến: giảm giá không vượt tổng đơn
        this.voucherCode = voucher.code();
    }
}
```

Lợi ích thấy ngay ở **unit test**: kiểm tra toàn bộ quy tắc áp voucher bằng JUnit thuần không cần Spring hay Mockito:

```java
@Test
void capsVoucherDiscountAtOrderItemsTotal() {
    Order order = Order.withSingleItem(Money.vnd(100_000));
    order.applyVoucher(new FixedVoucher("SALE150", Money.vnd(150_000)));

    assertThat(order.discount()).isEqualTo(Money.vnd(100_000));
    assertThat(order.payableTotal()).isEqualTo(Money.ZERO);
}
```

*(Biến thể thực tế: nếu quy tắc áp voucher đòi hỏi dữ liệu nằm ngoài `Order` — ví dụ kiểm tra khách đã dùng mã này 3 lần chưa — hãy đặt phần phối hợp đó trong một **Domain Service** nhận cả `Order` và lịch sử khách, còn `Order` vẫn tự bảo vệ bất biến nội bộ của chính nó.)*

## 4. DRY, KISS, YAGNI: phân biệt đúng – sai và giải quyết xung đột

Ba khẩu hiệu này bị trích dẫn nhiều nhất khi tranh luận trên PR, nhưng cũng bị áp dụng ngược đời nhiều nhất.

### 4.1 DRY đúng và DRY sai: tri thức nghiệp vụ vs hình dạng code

**DRY (Don't Repeat Yourself)** — xuất phát từ sách *The Pragmatic Programmer* — phát biểu: *mỗi mẩu **tri thức** phải có một biểu diễn duy nhất, rõ ràng và có thẩm quyền trong hệ thống*. Từ khoá sống còn là **tri thức (knowledge)**, không phải dòng code giống nhau.

Hãy nhìn hai dòng code giống hệt nhau về mặt cú pháp dưới đây ở ShopNow:

```java
// Tình cờ giống công thức hôm nay, nhưng thuộc HAI nguồn quyết định hoàn toàn độc lập:
long packagingFee = itemsCount <= 3 ? 5_000 : 5_000 + (itemsCount - 3) * 1_000; // đội Vận hành quyết
long handlingFee  = itemsCount <= 3 ? 5_000 : 5_000 + (itemsCount - 3) * 1_000; // hợp đồng kho 3PL quyết
```

- **DRY sai:** gộp hai dòng trên vào một hàm `feeByItemCount(itemsCount)`. Tháng sau kho 3PL ký lại hợp đồng tăng phụ phí lên `1.500`, dev sửa hàm chung và vô tình làm tăng luôn phí đóng gói của khách — hoặc phải nhét thêm cờ `boolean isWarehouse` biến hàm thành Control Coupling.
- **DRY đúng:** ngưỡng *"miễn phí vận chuyển từ 300.000"* bị chép ở 6 file khác nhau. Cả 6 chỗ cùng nói về **một quy tắc kinh doanh duy nhất**; khi Marketing đổi ngưỡng thành `250.000`, cả 6 chỗ bắt buộc phải đổi đồng thời → phải gom về một hằng số hoặc cấu hình duy nhất.

Câu hỏi chốt hạ trước khi gộp hai đoạn code giống nhau: **"Nếu một bên đổi yêu cầu kinh doanh, bên còn lại có BẮT BUỘC phải đổi theo không?"**. Nếu câu trả lời là *Không*, giữ riêng hai đoạn code rẻ hơn rất nhiều so với một abstraction sai.

### 4.2 KISS, YAGNI, Rule of Three và cách giải quyết mâu thuẫn

- **KISS (Keep It Simple):** chọn giải pháp đơn giản nhất giải quyết trọn vẹn bài toán **hiện tại** — ít khái niệm phải nạp vào đầu nhất, không phải ít ký tự nhất.
- **YAGNI (You Aren't Gonna Need It)** — từ Extreme Programming: không tốn công xây tính năng hay điểm mở rộng cho nhu cầu đoán mò trong tương lai.
- **Rule of Three (Quy tắc số 3):** chấp nhận lặp cục bộ lần 1 và lần 2; chỉ khi cùng một quy tắc/biến thể thực sự lặp lại **lần thứ 3** mới rút ra abstraction chung để tránh đoán sai hướng.

Khi các nguyên lý kéo về hai phía trái ngược nhau, hãy quyết định bằng **chi phí của thay đổi tiếp theo** dựa trên lịch sử `git log`:

- **DRY vs Coupling:** nếu gộp tạo ra coupling giữa hai đội/hai quy tắc độc lập → chọn Low Coupling (chấp nhận lặp).
- **YAGNI vs Open/Closed (OCP):** mới có 1–2 kênh thông báo thì viết thẳng `if` (YAGNI/KISS); đã có bằng chứng backlog thêm kênh thứ 3–4 thì mở interface Strategy (OCP).

:::tip Dùng SonarQube CPD làm radar, không làm quan toà
Công cụ phát hiện trùng lặp (SonarQube Duplicated Blocks, PMD CPD) rất giỏi chỉ ra những đoạn code giống nhau về cú pháp, nhưng **chỉ người hiểu nghiệp vụ** mới biết đó là trùng lặp tri thức cần gộp hay trùng lặp tình cờ cần giữ riêng.
:::

## 5. Bẫy thường gặp và over-engineering

### 5.1 "Sửa" Law of Demeter bằng hàm chuyển tiếp ở mọi tầng

- **Triệu chứng:** `Order` thêm `getCustomerAddressDistrictName()` gọi `customer.getAddressDistrictName()` gọi `address.getDistrictName()`.
- **Nguyên nhân:** Muốn hết nhiều dấu chấm trên một dòng để qua mắt reviewer mà không thay đổi quyền sở hữu thông tin.
- **Cách phát hiện:** Các hàm getter dài lê thê kiểu `getXxxYyyZzz()` chỉ chuyển tiếp nguyên xi lời gọi qua nhiều lớp.
- **Cách sửa:** Hỏi object nào sở hữu thông tin nghiệp vụ (`Order.shippingAddress()`) và để object đích tự trả lời câu hỏi nghiệp vụ (`Address.zone()`).

### 5.2 Gộp code theo hình dạng (DRY máy móc)

- **Triệu chứng:** Hàm helper dùng chung bị gắn thêm 2–3 tham số `boolean` hoặc `enum` mode; sửa logic cho màn hình A làm vỡ màn hình B.
- **Nguyên nhân:** Áp DRY lên mọi đoạn code giống nhau về cú pháp thay vì xét cùng nguồn tri thức.
- **Cách phát hiện:** Một hàm `CommonUtils` được gọi từ hai nghiệp vụ khác nhau và liên tục có commit rẽ nhánh `if (fromReport) ... else ...`.
- **Cách sửa:** Tách (inline/duplicate có chủ đích) trả lại cho từng nghiệp vụ tự tiến hoá độc lập.

### 5.3 Rắc Lombok `@Data` sinh getter/setter cho mọi entity

- **Triệu chứng:** Mọi entity chỉ là túi dữ liệu (Anemic Model); quy tắc kiểm tra trạng thái nằm rải rác ở 4–5 `@Service`; bất kỳ đâu cũng gọi được `order.setStatus(PAID)`.
- **Nguyên nhân:** Tiện tay gắn `@Data` / `@Setter` lên toàn bộ class, làm mất hẳn tính đóng gói (encapsulation) và kéo theo smell Feature Envy (xem [Clean Code](clean-code-basics)).
- **Cách phát hiện:** Service đọc 3–4 getter từ cùng một object rồi gọi ngược setter trên chính object đó.
- **Cách sửa:** Bỏ `@Data` và setter công khai trên entity/aggregate; thay bằng method nghiệp vụ mang ý định (`applyVoucher`, `cancel`, `pay`).

:::pitfall Dùng YAGNI làm cớ để bỏ qua cấu trúc cơ bản
YAGNI cấm xây **tính năng** và **abstraction thừa** cho tương lai chưa tồn tại, tuyệt đối không phải lý do để đặt tên bừa bãi, nhét hết logic vào `OrderUtils`, hay để `ShippingService` chọc thẳng vào `Customer`. Đặt logic đúng chỗ ngay từ đầu gần như không tốn thêm thời gian nhưng cứu bạn khỏi nợ kỹ thuật kéo dài.
:::

## 6. Trade-off và khi nào không dùng

Mọi nguyên lý đều có điểm rơi tối ưu; kéo sang bất kỳ cực nào cũng phản tác dụng:

| Nguyên lý | Câu hỏi cốt lõi | Mức vừa đủ (mục tiêu) | Khi áp máy móc gây hại |
|---|---|---|---|
| **Low coupling** | Đổi A có kéo B vỡ theo? | Phụ thuộc vào interface/value object ổn định | Tạo interface + DTO chuyển đổi giữa 2 class nội bộ luôn đổi cùng nhau |
| **High cohesion** | Các phần có cùng một mục đích? | Mỗi class gọn quanh 1 khái niệm rõ ràng | Băm vụn thành hàng trăm class 10 dòng khó lần luồng |
| **Law of Demeter** | Có đang đào sâu cấu trúc object khác? | Chỉ gọi bạn trực tiếp; giữ fluent/Stream API | Viết hàng loạt method chuyển tiếp `getABc()` vô nghĩa |
| **Tell, don't ask** | Quy tắc đã nằm cạnh dữ liệu chưa? | Entity tự giữ bất biến nội bộ | Nhồi cả repository/HTTP client vào Entity để "ép" Tell |
| **DRY** | Có cùng một nguồn tri thức? | Gom hằng số/luật chung sau 2–3 lần lặp | Gộp hai quy tắc tình cờ giống nhau → tạo coupling chéo |
| **KISS / YAGNI** | Có cách đơn giản hơn cho hiện tại? | Giải pháp gọn nhất đủ sạch cho yêu cầu thật | Bỏ qua đóng gói, đặt tên ẩu lấy cớ "cho nhanh" |

**Khi nào KHÔNG cần tách thêm:**
- Hai class nhỏ trong cùng một package luôn thay đổi cùng một commit và chỉ phục vụ duy nhất một tính năng — gộp chung rõ hơn là tách ra.
- Đừng cố đưa coupling về `0`: các thành phần phải giao tiếp với nhau mới tạo ra hệ thống; chỉ cần đảm bảo không có vòng phụ thuộc và phụ thuộc hướng về phần ổn định.

```text
Đổi chi tiết nhỏ phải sửa 5–20 file? -> coupling cao: gom tri thức
Class Utils/Helper/Manager phình to? -> cohesion thấp: tách theo data
Chuỗi order.getA().getB().getC()?    -> tìm đúng chủ sở hữu (LoD)
Service đọc getter rồi gọi setter?   -> kéo về object (Tell don't ask)
Hai đoạn code giống hệt nhau?        -> cùng quy tắc thì gộp; khác giữ
```

## 7. Checklist khi Review PR

Năm dấu hiệu thực dụng bạn có thể soi ngay trên mọi PR:

- **PR có nhét thêm hàm mới vào `*Utils` / `*Helper` dùng chung không?** Hỏi ngay hàm này thao tác trên dữ liệu nào và đề nghị chuyển về value object/class sở hữu dữ liệu đó.
- **Có chuỗi gọi dài qua nhiều domain object (`a.getB().getC().getD()`) không?** Kiểm tra xem có phải class gọi đang dính quá sâu vào cấu trúc tầng dưới hoặc sai chủ sở hữu dữ liệu không.
- **Service có đang đọc nhiều getter của một entity rồi tự gọi `set...()` không?** Đề nghị chuyển quy tắc đó thành một method nghiệp vụ trên chính entity (Tell, don't ask).
- **PR có thêm cờ `boolean` vào một hàm helper dùng chung để rẽ nhánh cho hai nghiệp vụ khác nhau không?** Dấu hiệu điển hình của DRY sai chỗ — đề nghị tách riêng hai hàm.
- **PR có tạo vòng phụ thuộc giữa hai package/service không?** Kiểm tra bằng ArchUnit `beFreeOfCycles()` ngay trong CI.

## 8. Góc phỏng vấn

:::interview "Coupling và cohesion là gì? Vì sao luôn hướng tới 'low coupling, high cohesion'?"
**Coupling** là mức độ một module phụ thuộc vào chi tiết bên trong của module khác (coupling cao → sửa A kéo B vỡ theo). **Cohesion** là mức độ các thành phần bên trong một module cùng phục vụ một mục đích duy nhất (cohesion cao → thứ hay đổi cùng nhau nằm cạnh nhau). Low coupling chặn thay đổi lan rộng; high cohesion giúp đọc hiểu và bảo trì cục bộ trong một nơi.

- **Ví dụ thực tế:** 23 file viết `order.getCustomer().getAddress().getDistrict()` là coupling cao (sửa bằng `order.shippingAddress().zone()`); `OrderUtils` 1.800 dòng trộn tính thuế, định dạng SĐT và khuyến mãi là cohesion thấp (tách về `Money`, `PhoneNumber`, `TaxPolicy`, `Campaign`).
- **Chiều phụ thuộc & đo đạc:** phụ thuộc nên đi từ module hay thay đổi vào module ổn định (Ca cao, Ce thấp); đo và khóa bằng `jdeps`, IntelliJ Dependency Matrix và ArchUnit.

**Follow-up hay gặp:**
- *"Vòng phụ thuộc (circular dependency) giữa hai package có hại gì và phát hiện ra sao?"* → Khi A phụ thuộc B và B phụ thuộc A, hai package trở thành một khối dính chặt: không thể biên dịch, test hay tách thành module/service riêng lẻ; thay đổi một bên dễ tạo hiệu ứng dây chuyền. Phát hiện tự động trong CI bằng ArchUnit `slices().matching(...).should().beFreeOfCycles()` hoặc `jdeps`.
- *"Class tên `Utils` hay `Helper` thường có vấn đề thiết kế gì?"* → Chúng thường có **coincidental cohesion** (tụ tập các hàm không liên quan), làm nơi khác bị kéo phụ thuộc thừa và dễ trở thành điểm gộp DRY sai chỗ; nên chuyển từng nhóm hàm về class sở hữu dữ liệu tương ứng.

**Bị trừ điểm:** chỉ đọc thuộc định nghĩa mà không cho được ví dụ thay đổi lan rộng trong Java, hoặc nói mục tiêu là "coupling bằng 0".
:::

:::interview "DRY, KISS, YAGNI là gì? Khi nào áp dụng DRY máy móc lại gây hại?"
- **DRY** (*The Pragmatic Programmer*): mỗi mẩu **tri thức nghiệp vụ** có một nơi đại diện duy nhất (không phải mỗi dòng code).
- **KISS:** giải pháp đơn giản nhất (ít khái niệm phải hiểu nhất) giải quyết được bài toán hiện tại.
- **YAGNI** (Extreme Programming): không xây tính năng hoặc abstraction cho nhu cầu đoán mò chưa xuất hiện.
- **Khi DRY gây hại:** khi bạn gộp hai đoạn code **giống nhau về hình dạng nhưng khác nhau về nguồn tri thức** — ví dụ phí đóng gói (Vận hành quyết) và phí xử lý kho (hợp đồng 3PL) tình cờ dùng chung công thức hôm nay. Gộp chúng tạo coupling chéo giữa hai đội và sớm buộc bạn nhét cờ `boolean` vào hàm chung. Câu hỏi quyết định luôn là: *"Hai đoạn này có thay đổi vì cùng một lý do kinh doanh không?"*

**Follow-up hay gặp:**
- *"Rule of Three là gì?"* → Chấp nhận trùng lặp cục bộ 1–2 lần để quan sát; chỉ khi cùng một tri thức hoặc mẫu biến thể lặp lại lần thứ 3 mới rút ra abstraction chung nhằm tránh tạo abstraction sai sớm.
- *"YAGNI có mâu thuẫn với Open/Closed (OCP) không?"* → Chúng cân bằng lẫn nhau: mới viết lần đầu chưa có bằng chứng đổi thì chọn YAGNI/KISS; khi lịch sử backlog cho thấy cùng một trục biến thể đã lặp lại 2–3 lần mới đầu tư mở điểm cắm theo OCP.

**Bị trừ điểm:** hiểu DRY là "không bao giờ có hai dòng code giống nhau", hoặc lấy YAGNI làm cớ để bỏ qua đóng gói và đặt tên cẩu thả.
:::

:::interview "Law of Demeter và 'Tell, don't ask' là gì? Vì sao `order.getCustomer().getAddress().getCity()` là dấu hiệu xấu?"
- **Law of Demeter:** một method chỉ nên gọi method của chính object, tham số, object nó tự tạo và field trực tiếp — không đào sâu qua object trả về từ lời gọi khác. Chuỗi `order.getCustomer().getAddress().getCity()` làm nơi gọi dính cấu trúc của 3 class (`Order`, `Customer`, `Address`) và thường sai luôn nghiệp vụ (địa chỉ giao đơn có thể khác địa chỉ của khách).
- **Cách sửa đúng:** hỏi ai sở hữu thông tin — `Order` giữ `shippingAddress()` riêng và `Address` tự trả lời câu hỏi nghiệp vụ (`zone()`). **Không** sửa bằng cách tạo method chuyển tiếp ở mọi tầng (`order.getCustomerAddressCity()`).
- **Tell, don't ask:** bảo object thực hiện công việc (`order.applyVoucher(voucher)`) thay vì đọc `getStatus()`, `getItemsTotal()` rồi tự tính và gọi `setDiscount()`, để bất biến nằm tại một nơi duy nhất cạnh dữ liệu.

**Follow-up hay gặp:**
- *"Java Stream API (`list.stream().filter().map().toList()`) có vi phạm Law of Demeter không?"* → Không, vì đó là fluent pipeline biến đổi cùng một kiểu trừu tượng (`Stream`) chứ không đào sâu vào cấu trúc nội bộ của nhiều domain object khác nhau.
- *"Sinh getter và setter cho mọi field (như `@Data`) ảnh hưởng gì tới đóng gói?"* → Phá vỡ đóng gói vì mọi nơi ngoài class đều tự ý sửa trạng thái mà bỏ qua luật bất biến, kéo logic nghiệp vụ rò rỉ ra các service (Anemic Model / Feature Envy).

**Bị trừ điểm:** đề xuất sửa train wreck bằng cách bọc thêm hàng loạt method chuyển tiếp ở `Order` và `Customer`.
:::

## Key takeaways

- Coupling đo mức phụ thuộc vào chi tiết module khác; cohesion đo mức các phần trong cùng module phục vụ chung một mục đích.
- Phụ thuộc nên hướng từ phần hay thay đổi vào phần ổn định (Ca cao, Ce thấp); chặn vòng phụ thuộc sớm trong CI bằng ArchUnit.
- Law of Demeter cắt chuỗi train wreck bằng cách trả thông tin về đúng chủ sở hữu thay vì tạo hàm chuyển tiếp ở mọi tầng.
- Tell, don't ask dẹp setter công khai và đưa quy tắc bất biến về cạnh dữ liệu (`order.applyVoucher(voucher)`).
- DRY nói về trùng lặp tri thức nghiệp vụ, không phải hình dạng code; khi các nguyên lý xung đột, chọn cách làm thay đổi tiếp theo rẻ hơn.
