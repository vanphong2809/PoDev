---
id: art-ddd-strategic-design
slug: ddd-strategic-design
title: "DDD strategic: bounded context, context map và chia microservice"
summary: "Áp dụng DDD strategic để chia module và microservice đúng ranh giới: phân loại subdomain, tìm bounded context qua event storming, context map và ACL, tách monolith bằng strangler fig kèm CDC."
topic: solid-clean
subtopic: "DDD"
level: expert
readTimeMin: 28
tags: [ddd, bounded-context, context-map, anti-corruption-layer, microservices, strangler-fig, subdomain]
updatedAt: 2026-12-12
relatedQuestions: [q-solid-clean-29, q-solid-clean-30]
relatedArticles: [ddd-aggregates-domain-events, modular-monolith-spring-modulith, ddd-building-blocks, adapter-pattern]
---

Nếu DDD tactical giải quyết câu hỏi *"đặt luật nghiệp vụ vào class nào"*, thì **DDD strategic** giải quyết bài toán đắt đỏ hơn gấp nhiều lần: **hệ thống nên có bao nhiêu mô hình, ranh giới giữa chúng nằm ở đâu và các đội tích hợp với nhau thế nào**? Sai một hàm trong service sửa mất 10 phút; nhưng chia microservice theo bảng DB thành một mạng lưới gọi chéo chằng chịt, hoặc ép năm đội dùng chung một class `Product` 84 trường, có thể kéo lùi cả tổ chức suốt nhiều năm. Bài này đi thẳng vào cách xác định **Bounded Context**, thiết kế **Context Map / ACL**, và lộ trình tách monolith bằng **Strangler Fig** an toàn trên production.

*(Đã quen khái niệm Subdomain và Bounded Context? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 3–5 để xem cài đặt ACL, Consumer-driven Contract Test, Strangler Fig + Debezium CDC và case study chia sai microservice.)*

## 1. Bài toán thực tế và bản chất của DDD Strategic Design

### 1.1 Nỗi đau của mô hình "Product 84 trường" và chia service theo bảng

Rất nhiều hệ thống thương mại điện tử như **ShopNow** lớn lên với một class `ProductEntity` khổng lồ và một enum trạng thái gom đủ mọi phòng ban:

```java
// TRƯỚC KHI CHIA CONTEXT: 4 đội nghiệp vụ nhồi chung 84 trường vào 1 class Product
@Entity
@Table(name = "products")
public class ProductEntity {
    @Id String sku;
    // Đội Catalog:
    String displayName;
    String htmlDescription;
    String thumbnailUrlsJson;
    // Đội Giá & Khuyến mãi:
    BigDecimal listPrice;
    String taxClassCode;
    // Đội Kho vận:
    int onHandQuantity;
    String warehouseBinLocation;
    LocalDate nearestExpiryDate;
    // Đội Vận chuyển:
    int weightGrams;              // đổi sang BigDecimal kg -> làm vỡ code của 3 đội còn lại!
    boolean fragile;
    // ... và thêm 70 trường khác cho kế toán, SEO, đối tác sàn
}
```

Cái giá mà cả bốn đội phải trả hằng tuần:

- **Ngôn ngữ xung đột gây sự cố dữ liệu:** trong cuộc họp, *"xoá sản phẩm"* ở đội Kho nghĩa là mã hàng hết nhập vĩnh viễn; một lần đội Kho xoá cứng bản ghi đó đã làm trang **Catalog** mất trắng trang sản phẩm cùng hàng nghìn đánh giá của khách.
- **Mọi thay đổi đều va nhau:** đổi kiểu dữ liệu cân nặng từ `int` gram sang `BigDecimal` kg làm gãy biên dịch ở đội Pricing và Catalog; một enum `OrderStatus` phình lên 25 giá trị trộn lẫn cả `PAID`, `PACKED`, `IN_TRANSIT`, `INVOICED`, `REFUND_PENDING`.
- **Cái bẫy tách microservice theo bảng:** khi lãnh đạo kêu gọi tách microservices, bản vẽ đầu tiên cắt thẳng theo danh từ DB: `product-service`, `price-service`, `stock-service`, `order-service`. Bốn mô hình vẫn dính chặt vào nhau — chỉ là giờ mỗi dòng hàng phải gọi qua mạng HTTP thay vì gọi hàm cục bộ.

### 1.2 Bản chất: Subdomain, Bounded Context và mô hình tư duy

**DDD strategic design** cung cấp ba công cụ tư duy để cắt một miền nghiệp vụ lớn đúng theo tự nhiên:

- **Subdomain (miền con)** thuộc về **không gian nghiệp vụ** (không phải code), chia thành ba nhóm để phân bổ ngân sách kỹ thuật thông minh:
  - **Core subdomain:** tạo lợi thế cạnh tranh cốt lõi (ở ShopNow là *Pricing & Promotion cá nhân hoá* và *Ordering*). Dồn kỹ sư giỏi nhất, tự xây bằng rich domain model.
  - **Supporting subdomain:** cần thiết và đặc thù cho công ty nhưng không phải điểm tạo khác biệt (*Kho*, *CSKH*). Xây đủ sạch, có thể dùng thiết kế gọn nhẹ hơn.
  - **Generic subdomain:** bài toán ai cũng có và đã có sản phẩm thương mại/mã nguồn mở làm rất tốt (*Identity/Auth*, *Email*, *Thanh toán*, *Kế toán*). **Ưu tiên mua hoặc dùng sẵn** (Keycloak, cổng thanh toán) và tích hợp qua tầng dịch.
- **Bounded Context (ngữ cảnh giới hạn)** thuộc về **không gian giải pháp phần mềm**: một ranh giới rõ ràng mà *bên trong đó*, mỗi thuật ngữ có duy nhất một nghĩa và một mô hình nhất quán.
- **Context Map (bản đồ ngữ cảnh)** mô tả các Bounded Context và **quan hệ tích hợp/phối hợp** giữa chúng.

```text
Một mô hình chung (tránh)     Nhiều Bounded Context (mục tiêu)
+---------------------+       Catalog:   CatalogItem(tên, ảnh, mô tả)
| Product (84 trường) |       Pricing:   PricedItem(giá, thuế, luật)
+---------------------+       Inventory: StockItem(vị trí, tồn, lô)
  ^     ^     ^     ^         Shipping:  ParcelItem(nặng, kích thước)
 Cat  Price  Inv   Ship       -> Liên kết qua SKU; mỗi đội tự chủ
```

Đừng đánh đồng ba khái niệm hay bị dùng lẫn nhau: **Bounded Context** là ranh giới *mô hình/ngôn ngữ*; **Module** là ranh giới *mã nguồn* trong một deployable (xem [Modular monolith](modular-monolith-spring-modulith)); **Microservice** là ranh giới *triển khai/vận hành*. Thứ tự ra quyết định rẻ nhất là tìm Bounded Context → chạy như các Module trong monolith → chỉ tách thành Microservice khi có lý do vận hành rõ ràng. Một microservice không bao giờ được chứa mảnh chắp vá của nhiều context lẫn lộn, và cũng không cắt vụn một context thành nhiều service theo từng bảng DB.

**Mô hình tư duy cốt lõi:** ranh giới Bounded Context nằm ở **đúng nơi ngôn ngữ nghiệp vụ đổi nghĩa**. Khi cùng một từ (*"sản phẩm"*, *"đơn hàng"*, *"khách hàng"*) có hai bộ thuộc tính và hai vòng đời khác nhau ở hai nhóm người, đó gần như chắc chắn là hai Bounded Context.

## 2. Tìm Bounded Context và mô hình hoá bằng ngôn ngữ riêng

### 2.1 Năm tín hiệu ranh giới và workshop Event Storming

Ranh giới tốt không tìm ra bằng cách ngồi vẽ sơ đồ ERD trong phòng kín. Hãy quan sát năm tín hiệu thực tế:

1. **Cùng một danh từ nhưng đổi nghĩa:** *"đơn hàng"* với đội Bán hàng là giá, voucher, thanh toán; với đội Giao vận là kiện hàng, cân nặng, hãng ship, mã vận đơn.
2. **Nhóm luật nghiệp vụ khác nhau:** giá thay đổi theo thuế và chiến dịch; tồn kho vận hành theo FIFO/lô hàng và hạn sử dụng.
3. **Nhóm ra quyết định (actor) và nhịp thay đổi khác nhau:** khuyến mãi sửa hằng tuần, quy trình kho sửa vài lần mỗi năm.
4. **Quyền sở hữu dữ liệu tự nhiên:** ai là nguồn sự thật (*source of truth*) tạo và sửa dữ liệu đó.
5. **Workshop Event Storming** (Alberto Brandolini): mời cả chuyên gia nghiệp vụ lẫn kỹ sư cùng dán sticky note lên bảng theo 4 bước: (1) liệt kê mọi **sự kiện nghiệp vụ** ở thì quá khứ (`OrderPlaced`, `StockReserved`, `ParcelDispatched`) không tranh luận; (2) xếp theo trục thời gian để lộ các điểm mơ hồ và mâu thuẫn hiểu biết; (3) bổ sung lệnh (*command*), tác nhân (*actor*), quy tắc và hệ thống ngoài; (4) khoanh vùng các điểm ngôn ngữ đổi nghĩa hoặc đổi đội phụ trách — đó chính là ứng viên Bounded Context và Aggregate. Một buổi Event Storming nửa ngày thường cho ra ranh giới chuẩn hơn nhiều tuần phân tích bảng DB.

### 2.2 Tách mô hình theo ngữ cảnh và dịch ở ranh giới

Sau khi tách theo Bounded Context, class `Product` 84 trường biến mất; mỗi context chỉ giữ đúng tập thuộc tính mình cần, liên kết qua mã `Sku`:

```java
// Context Catalog: phục vụ hiển thị cho khách mua
public record CatalogItem(
    Sku sku, String name, String description, List<ImageUrl> images) {}

// Context Pricing & Promotion (Core): chỉ quan tâm giá và thuế
public record PricedItem(
    Sku sku, Money listPrice, TaxClass taxClass, RoundingRule rounding) {}

// Context Inventory: aggregate bảo vệ tồn kho theo lô
public class StockItem {
    private Sku sku;
    private int onHand;
    private int reserved;
    private List<StockLot> lots;
    // hành vi reserve(), release(), discontinue()
}

// Context Shipping: chỉ quan tâm đóng gói và giao nhận
public record ParcelItem(
    Sku sku, Weight weight, Dimensions dimensions, boolean fragile) {}
```

Nhìn lại sự cố xoá sản phẩm ở Mục 1.1: khi đội Kho đánh dấu ngừng nhập hàng, `StockItem` chuyển trạng thái trong context **Inventory** và phát sự kiện `SkuDiscontinued`. Context **Catalog** tự nghe sự kiện đó rồi quyết định ẩn nút mua nhưng vẫn giữ nguyên trang sản phẩm và đánh giá khách hàng. Tương tự, khi `Ordering` phát `OrderConfirmed`, `Shipping` tạo ra `Shipment` với vòng đời đóng gói/giao hàng riêng và `Inventory` tạo `StockIssue` riêng — mỗi bên chỉ lưu `orderId` làm mã tương quan, không còn enum 25 trạng thái dùng chung.

**Khi nào nên gộp hai context lại?** Ranh giới thiết kế không bất biến. ShopNow từng tách riêng `Promotion` và `Pricing`, nhưng sau 6 tháng đo lịch sử Git thấy **90% PR chạm đồng thời cả hai** và mỗi lượt báo giá phải gọi đồng bộ hai chiều. Đội lập tức gộp lại thành `Pricing & Promotion`. Trong modular monolith, gộp hai context chỉ là dời package; nếu đã lỡ tách thành hai microservice thì chi phí gộp lớn hơn gấp nhiều lần.

## 3. Context Map, Anti-Corruption Layer và Hợp đồng tích hợp

### 3.1 Các quan hệ trên Context Map

Mọi cặp context giao tiếp với nhau đều tồn tại một quan hệ **Upstream (bên cung cấp) → Downstream (bên phụ thuộc)**, nơi thay đổi của Upstream ảnh hưởng trực tiếp tới Downstream:

| Quan hệ Context Map | Bản chất | Khi nào áp dụng |
|---|---|---|
| **Customer–Supplier** | Downstream có tiếng nói trong roadmap/ưu tiên của Upstream | Hai đội nội bộ phụ thuộc trực tiếp (`Ordering` ← `Pricing`) |
| **Conformist** | Downstream chấp nhận nguyên xi mô hình của Upstream | Upstream lớn không đổi vì mình và mô hình họ đủ tốt (Keycloak) |
| **Anti-Corruption Layer (ACL)** | Downstream dựng tầng dịch bảo vệ mô hình mình khỏi Upstream | Tích hợp ERP cũ, sàn đối tác ngoài hoặc hệ thống mô hình rối |
| **Shared Kernel** | Hai đội đồng sở hữu một thư viện nhỏ, sửa phải cùng đồng ý | Rất nhỏ và cực ổn định (`Money`, `Sku`, `CustomerId`) |
| **Open Host Service + Published Language** | Upstream mở API/schema sự kiện chuẩn hoá, có phiên bản | Một context phục vụ rất nhiều bên nghe (`Catalog`, `Ordering`) |
| **Partnership / Separate Ways** | Cùng kế hoạch phát hành chung / hoặc không tích hợp vì không đáng | Hai đội cùng mục tiêu chặt / hoặc mỗi bên tự lo rẻ hơn |

Context Map tổng thể của ShopNow sau khi rà soát:

```text
[Identity (Keycloak)] --conformist--> mọi context
[Catalog] --open host/pub lang--> [Ordering] <--cust/supp-- [Pricing]
    |                                |  ^
    v (sự kiện SKU)                  |  | ACL
[Inventory] <--OrderPlaced/Cancel----+ [Sàn đối tác ngoài]
    |                                |
    +----StockReserved-------------->+
[Ordering] --OrderConfirmed--> [Shipping] --ACL--> [Hãng vận chuyển]
[Ordering] --ACL--> [Cổng thanh toán (generic)]
* Shared kernel tối giản: Money, Sku, CustomerId
```

### 3.2 Anti-Corruption Layer (ACL): chặn mô hình xấu tràn vào lõi

Khi tích hợp với sàn thương mại đối tác hay hệ thống ERP kế thừa 10 năm tuổi (đầy mã số khó hiểu như `ship_method_cd = "02"`, `buyer_tier = "X9"`), **ACL** là lớp tường lửa dịch ở ranh giới (cài đặt bằng [Adapter](adapter-pattern) và Translator) để mô hình `Ordering` chỉ nói đúng ngôn ngữ của ShopNow:

```flow
title: Đơn hàng đối tác đi qua Anti-Corruption Layer vào Ordering
actors: Sàn đối tác (upstream), ACL của Ordering, Context Catalog, Context Ordering
Sàn đối tác (upstream) -> ACL của Ordering: webhook(item_code, qty, buyer_tier, ship_method_cd) | Schema đối tác có thể đổi bất kỳ lúc nào.
ACL của Ordering -> Context Catalog: tra item_code đối tác -> SKU ShopNow | Bảng ánh xạ nằm trong ACL, không rò vào lõi.
Context Catalog --> ACL của Ordering: SKU-1042
ACL của Ordering -> ACL của Ordering: dịch "02" -> EXPRESS; chủ động bỏ buyer_tier | Cô lập khái niệm lạ ngoài biên.
ACL của Ordering -> Context Ordering: PlaceOrderCommand(PARTNER, SKU-1042, EXPRESS) | Lõi chỉ thấy ngôn ngữ của chính mình.
Context Ordering --> ACL của Ordering: OrderId
ACL của Ordering --> Sàn đối tác (upstream): phản hồi theo định dạng đối tác | Dịch ngược ở chiều ra.
```

```java
@Component
class PartnerOrderTranslator {
    private final PartnerSkuMapping skuMapping;

    PartnerOrderTranslator(PartnerSkuMapping skuMapping) {
        this.skuMapping = skuMapping;
    }

    PlaceOrderCommand translate(PartnerOrderPayload p) {
        List<NewLine> lines = p.items().stream()
            .map(item -> new NewLine(
                skuMapping.toSku(p.partnerId(), item.itemCode())
                    .orElseThrow(() -> new UnmappedPartnerItemException(p.partnerId(), item.itemCode())),
                new Quantity(item.qty())))
            .toList();
        return new PlaceOrderCommand(
            OrderSource.PARTNER,
            CustomerRef.partnerBuyer(p.partnerId(), p.buyerRef()),
            lines,
            shippingMethodOf(p.shipMethodCd()));
    }

    private ShippingMethod shippingMethodOf(String code) {
        return switch (code) {
            case "01" -> ShippingMethod.STANDARD;
            case "02" -> ShippingMethod.EXPRESS;
            default -> throw new UnsupportedPartnerShippingException(code); // từ chối rõ ràng, không đoán mò
        };
    }
}
```

Kiểm thử ACL luôn lưu kèm bộ **payload JSON mẫu thật của đối tác/ERP** trong `src/test/resources` để chạy unit test hồi quy mỗi khi đối tác công bố phiên bản API mới:

```java
@Test
void rejectsUnknownPartnerShippingCodeExplicitly() {
    PartnerOrderPayload payload = samplePayloadWithShippingCode("99");

    assertThatThrownBy(() -> translator.translate(payload))
        .isInstanceOf(UnsupportedPartnerShippingException.class);
}
```

### 3.3 Published Language và Consumer-Driven Contract Test

Với tích hợp bất đồng bộ giữa các context, tách **Integration Event (Published Language)** khỏi domain event nội bộ và gắn phiên bản rõ ràng:

```java
// Domain event nội bộ trong Ordering: tự do refactor
record OrderPlaced(OrderId id, CustomerRef customer, List<OrderLine> lines, Money total) {}

// Published Language công bố qua Kafka: hợp đồng ổn định có phiên bản
public record OrderPlacedV2(
    String eventId, String orderId, String customerId,
    List<Line> lines, long totalAmount, String currency, Instant occurredAt) {
    public record Line(String sku, int quantity) {}
}
```

Quy tắc tiến hoá schema: chỉ thêm trường tuỳ chọn trong cùng phiên bản; khi đổi nghĩa hoặc xoá trường, phát hành `V3` song song cho tới khi mọi consumer nâng cấp xong (dùng Confluent Schema Registry kiểm tra backward compatibility tự động cho Avro/Protobuf/JSON Schema).

Với tích hợp API đồng bộ theo quan hệ **Customer–Supplier**, dùng **Consumer-Driven Contract Test** (Pact hoặc Spring Cloud Contract): bên gọi (`Ordering`) khai báo đúng các trường mình dùng (`quoteId`, `total`, `expiresAt`); pipeline CI của bên cung cấp (`Pricing`) tự chạy xác minh toàn bộ hợp đồng của các bên gọi. Nếu `Pricing` vô tình đổi tên `expiresAt`, build của `Pricing` đỏ ngay trước khi merge mà không cần dựng môi trường end-to-end đầy đủ.

## 4. Tách Monolith bằng Strangler Fig, tách dữ liệu và Conway's Law

Khi một Bounded Context thực sự có lý do vận hành để tách thành microservice riêng (ví dụ `Inventory` cần scale độc lập trong các đợt flash sale), **tuyệt đối không Big Bang Rewrite** (đập đi viết lại toàn bộ rồi cắt chuyển một đêm). Thay vào đó, áp dụng mẫu **Strangler Fig** (Martin Fowler):

```flow
title: Strangler Fig: chuyển dần luồng giữ tồn kho sang Inventory Service mới
actors: Ordering (monolith), InventoryApi (router), Module kho cũ, Inventory Service mới
Ordering (monolith) -> InventoryApi (router): reserve(order, lines) | Bên gọi chỉ biết interface InventoryApi, không đổi code.
InventoryApi (router) -> InventoryApi (router): kiểm tra feature flag theo danh mục SKU | Tuần 1 chỉ chuyển nhóm Điện tử (5% lưu lượng).
InventoryApi (router) -> Inventory Service mới: HTTP/gRPC reserve (nhóm đã chuyển) | Service mới là nguồn sự thật cho nhóm này.
Inventory Service mới --> InventoryApi (router): Reservation
InventoryApi (router) -> Module kho cũ: gọi cục bộ trong process (nhóm chưa chuyển)
Module kho cũ --> InventoryApi (router): Reservation
note: Đối soát tồn kho liên tục; có thể rollback ngay bằng feature flag; ổn định 100% mới xoá module cũ
```

### 4.1 Năm bước Strangler Fig và kỹ thuật tách dữ liệu an toàn

Phần khó nhất khi tách service **không phải tách code Java mà là tách dữ liệu** — nếu tách code mà hai service vẫn đọc/ghi chung bảng trong cùng database, bạn vừa tự tạo ra một **Distributed Monolith** (gánh trọn độ phức tạp mạng của microservices nhưng vẫn bị khoá chặt schema và release chung như monolith).

1. **Làm sạch ranh giới ngay bên trong monolith trước:** cắt sạch JOIN chéo bảng và khoá ngoại sang `inventory` (ép monolith đọc qua `InventoryApi` nội bộ).
2. **Dựng service mới với database riêng và cầu đồng bộ tạm:** không dùng **dual write** (ghi cùng lúc vào 2 DB từ một request vì nếu DB thứ 2 lỗi sẽ lệch dữ liệu). Thay vào đó dùng **CDC (Change Data Capture) với Debezium** đọc transaction log (WAL của PostgreSQL / binlog của MySQL) hoặc **Transactional Outbox** để sao chép dữ liệu theo thời gian thực sang DB mới trong giai đoạn chuyển tiếp.
3. **Đặt lớp định tuyến phía sau `InventoryApi`:** chuyển lưu lượng dần theo danh mục SKU, phần trăm hoặc nhóm khách hàng; có thể bật **shadow traffic** (gửi bản sao request đọc sang service mới để so sánh kết quả mà chưa trả về cho người dùng) để tăng độ tự tin.
4. **Chạy job đối soát và sẵn sàng rollback:** so sánh liên tục tồn kho giữa hai hệ thống; nếu phát hiện sai lệch, gạt feature flag quay về module cũ ngay lập tức.
5. **Tắt cầu đồng bộ và xoá module cũ** khi 100% lưu lượng đã chạy ổn qua một chu kỳ nghiệp vụ đủ dài.

Với các context khác cần một vài thuộc tính chỉ đọc của context khác (như `Shipping` cần cân nặng của `SKU` từ `Catalog`), hãy để `Shipping` tự lưu một **bản sao read model tối giản** cập nhật qua sự kiện của `Catalog`, thay vì gọi HTTP đồng bộ hoặc truy vấn chéo DB.

### 4.2 Inverse Conway Maneuver và phòng thủ rủi ro phân tán

**Conway's Law** chỉ ra kiến trúc hệ thống luôn phản chiếu sơ đồ giao tiếp của các đội. Thay vì để tổ chức phá vỡ kiến trúc, hãy chủ động áp dụng **Inverse Conway Maneuver**: bố trí mỗi đội sở hữu trọn vẹn từ 1 đến 2 Bounded Context (code, DB, pipeline, trực on-call) để quan hệ trên Context Map trùng khớp với cách các đội phối hợp.

Đồng thời, trước khi tách service đầu tiên, chuẩn bị sẵn 4 lưới an toàn của hệ thống phân tán:
- **Không còn ACID xuyên service:** dùng Saga, bước bù trừ và idempotency.
- **Chặn lỗi dây chuyền:** cấu hình timeout chặt, circuit breaker và bulkhead cho mọi lời gọi mạng.
- **Quan sát xuyên tiến trình:** bắt buộc có Distributed Tracing (OpenTelemetry) và `traceId`/`correlationId` trong mọi log và header sự kiện.
- **Độc lập triển khai:** mỗi service phải có pipeline CI/CD và database riêng, không phải hẹn nhau deploy cùng đêm.

## 5. Vận hành production và Case Study chia Microservice theo Entity

### 5.1 Năm tín hiệu cần giám sát cho kiến trúc nhiều Context

- **Số lời gọi đồng bộ chéo context trên mỗi request (từ Distributed Tracing):** con số này cao hoặc tăng dần theo quý là dấu hiệu rõ nhất của ranh giới sai hoặc thiếu bản sao read model cục bộ.
- **Độ trễ đồng bộ (replication lag) của read model:** thời gian từ lúc `Catalog` đổi cân nặng tới khi bản sao ở `Shipping` cập nhật.
- **Tỉ lệ từ chối của ACL theo từng lý do:** `UnmappedPartnerItemException` hay mã vận chuyển lạ vọt lên thường báo hiệu đối tác vừa âm thầm đổi API.
- **Tương thích Schema Registry và theo dõi consumer phiên bản cũ:** biết chính xác khi nào không còn ai tiêu thụ `OrderPlacedV1` để tắt phát song song.
- **Tỉ lệ sai lệch đối soát trong giai đoạn Strangler Fig:** thước đo quyết định mở rộng hay rollback lưu lượng chuyển tiếp.

### 5.2 Case study: trả giá vì chia Microservice theo Entity

Đây là tình huống minh hoạ tổng hợp lỗi kinh điển khi tách microservice theo danh từ bảng DB (số liệu minh hoạ).

**Bối cảnh:** Bản đề xuất đầu tiên ở Mục 1.1 được triển khai: tách `Product` thành `product-service`, `price-service` và `stock-service`, mỗi service ôm một mảnh bảng cũ. Khi khách đặt một đơn có 10 dòng hàng, `order-service` gọi đồng bộ cả ba service cho từng dòng:

```text
Tuần 1  Đơn 10 dòng = 30 lời gọi HTTP; p95 đặt hàng 180ms -> 900ms
Tuần 2  Thêm cache phía gọi -> nổ bug tính sai giá khuyến mãi mới
Tuần 3  price-service dính GC pause -> đặt hàng timeout hàng loạt
Tuần 4  Đổi field "đơn vị tính" phải hẹn 4 đội release cùng 1 đêm
```

**Root cause:** Ba service thực chất chỉ là ba mảnh cắt cột của **cùng một mô hình cũ**, không phải ba Bounded Context. Luồng đặt hàng buộc phải ghép cả ba mảnh cho mọi dòng hàng, nên ranh giới mạng bị đặt ngay giữa một luồng nghiệp vụ gắn kết chặt — tạo ra một **Distributed Monolith** điển hình.

**Khắc phục:**
1. Tổ chức **Event Storming** với bốn đội để chốt lại bốn Bounded Context (`Catalog`, `Pricing & Promotion`, `Inventory`, `Shipping`) với bốn mô hình riêng.
2. Gộp phần thông tin hiển thị và giá niêm yết đọc về `Catalog` (Open Host cho trang xem hàng); gom toàn bộ luật tính giá và khuyến mãi về `Pricing`; chỉ giữ `Inventory` tách riêng vì có nhu cầu scale độc lập.
3. `Ordering` làm việc với một `Quote` (bản chụp báo giá có thời hạn) từ `Pricing` thay vì hỏi giá từng dòng khi checkout — giảm số lời gọi đồng bộ mỗi đơn từ **30 xuống còn 2** (xác nhận báo giá và giữ hàng), p95 đặt hàng quay về ~220 ms và các đội triển khai độc lập trở lại.

## 6. Bẫy thường gặp và over-engineering

### 6.1 Chia Microservice theo bảng / thực thể thay vì Bounded Context

- **Triệu chứng:** Hệ thống có `user-service`, `product-service`, `price-service`, `order-line-service`; một màn hình hoặc một lệnh ghi phải gọi chéo qua 6–8 service và thường xuyên phải deploy đồng bộ nhiều service cùng lúc.
- **Nguyên nhân:** Cắt theo sơ đồ ERD cơ sở dữ liệu thay vì cắt theo hành vi nghiệp vụ và ngôn ngữ chung.
- **Cách phát hiện:** Xem flamegraph trên Distributed Tracing thấy chuỗi fan-out dày đặc cho một use case đơn lẻ; tỷ lệ PR phải mở đồng thời trên nhiều repo vượt quá 30%.
- **Cách sửa:** Gộp các service bị cắt vụn quay về đúng ranh giới Bounded Context (hoặc về modular monolith cho tới khi ranh giới ổn định).

### 6.2 Shared Kernel phình thành thư viện `common-model` khổng lồ

- **Triệu chứng:** Thư viện `shopnow-common-model` chứa đầy entity, DTO, enum trạng thái và utility nghiệp vụ; mỗi khi một đội thêm trường mới phải nâng version thư viện và ép 10 service build/deploy lại theo.
- **Nguyên nhân:** Ngại lặp vài trường dữ liệu nhỏ giữa các context nên quăng tất cả vào thư viện dùng chung.
- **Cách phát hiện:** Kiểm tra tần suất release của repo `common-model` — nếu tăng đều hằng tuần và kéo theo release dây chuyền, Shared Kernel đã hỏng.
- **Cách sửa:** Chỉ giữ lại vài Value Object siêu ổn định (`Money`, `Sku`, `CustomerId`); còn lại chấp nhận mỗi context tự định nghĩa model riêng và trao đổi qua Published Language.

### 6.3 Tích hợp hệ thống ngoài/ERP không có ACL (Conformist ngầm)

- **Triệu chứng:** Mã lỗi, tên cột viết tắt và trạng thái kỳ quặc của ERP cũ hoặc sàn đối tác nằm rải rác trong các `if-else` ở tận tầng domain cốt lõi.
- **Nguyên nhân:** Nối thẳng DTO của đối tác vào service lõi "cho kịp sprint".
- **Cách phát hiện:** Tìm tên đối tác hoặc mã định danh đặc thù của hệ thống ngoài xuất hiện bên trong package `domain` / `application`.
- **Cách sửa:** Dựng tầng ACL ở rìa để dịch toàn bộ khái niệm ngoài sang ngôn ngữ nội bộ (hoặc từ chối mã lạ rõ ràng), kèm bộ test hợp đồng bằng payload mẫu.

:::pitfall Tách Microservice khi chưa tìm ra ranh giới và vẫn dùng chung Database
Đổi ranh giới giữa hai module trong monolith tốn 1–2 ngày refactor code; đổi ranh giới giữa hai microservice tốn nhiều tháng migrate DB và đổi API công khai. Và nếu tách service nhưng vẫn trỏ chung vào một bảng DB, bạn đã rơi thẳng vào **Distributed Monolith** — gánh đủ nhược điểm của cả monolith lẫn microservices mà không nhận được sự độc lập nào.
:::

## 7. Trade-off và khi nào không dùng

Đừng áp dụng DDD strategic đầy đủ cho một startup 4 lập trình viên làm ứng dụng CRUD gọn nhẹ: chi phí tách mô hình, viết ACL và đồng bộ sự kiện sẽ lớn hơn rất nhiều so với lợi ích. Với quy mô nhỏ, **một Bounded Context duy nhất** chạy gọn gàng là quyết định đúng đắn nhất.

| Quan hệ / Chiến lược | Chi phí duy trì cho Downstream | Mức độc lập của Downstream | Phù hợp nhất khi |
|---|---|---|---|
| **Conformist** | Thấp | Thấp | Mô hình upstream sạch, chuẩn ngành và ổn định (Keycloak, Stripe chuẩn) |
| **Customer–Supplier** | Trung bình (cần phối hợp sprint) | Trung bình | Hai đội nội bộ có thể thương lượng ưu tiên & chạy Contract Test |
| **ACL** | Cao (viết & bảo trì bộ dịch) | Cao nhất | Upstream là ERP cũ, đối tác ngoài hoặc mô hình hay đổi/xấu |
| **Shared Kernel** | Phối hợp mỗi lần nâng version | Thấp ở phần chung | Chỉ gồm vài kiểu giá trị rất nhỏ và gần như không đổi |
| **Separate Ways** | Không có chi phí tích hợp | Tuyệt đối | Chi phí tích hợp lớn hơn lợi ích mang lại |

Cây quyết định nhanh cho kiến trúc hệ thống và chiến lược tách dịch vụ:

```text
Đội nhỏ (<= 6 dev), 1 miền gọn?      -> 1 context / Modular Monolith
Cùng 1 từ đổi nghĩa ở 2 bộ phận?     -> Tách 2 Bounded Context
Phần tạo khác biệt (Core subdomain)? -> Tự xây, đầu tư rich model
Phần phổ biến (Auth, Mail, Payment)? -> Mua/dùng sẵn + bọc ACL
Cần tách 1 context ra microservice?  -> Cắt sạch trong monolith trước
                                     -> Strangler Fig + DB riêng + CDC
```

## 8. Checklist khi Review thiết kế & PR

Dùng 6 dấu hiệu sau khi review RFC thiết kế kiến trúc hoặc PR liên context:

- **Có mô hình `Product`, `User` hay `Order` nào đang chứa các field "chỉ dành cho phòng X" không?** Dấu hiệu đỏ cho thấy nhiều Bounded Context đang bị nhồi chung một class.
- **Enum trạng thái có đang trộn lẫn nhiều vòng đời khác nhau không?** (Ví dụ gộp trạng thái thanh toán, đóng gói, giao hàng và xuất hoá đơn vào chung một enum.)
- **Tích hợp với API đối tác hoặc hệ thống cũ đã có lớp ACL dịch dữ liệu và từ chối rõ mã lạ chưa?** Chặn ngay nếu mã đối tác rò vào tầng domain.
- **PR có nhét thêm entity hay DTO nghiệp vụ vào thư viện `shared-kernel` / `common-model` không?** Yêu cầu tách về riêng từng context.
- **Thiết kế tách service mới có đang dùng chung bảng DB hoặc thực hiện dual write không?** Bắt buộc có DB riêng, dùng CDC (Debezium) hoặc Transactional Outbox làm cầu chuyển tiếp.
- **Thay đổi trên sự kiện tích hợp (Published Language) có đảm bảo tương thích ngược không?** Kiểm tra không đổi nghĩa hay xoá field trên phiên bản đang chạy (`V2`).

## 9. Góc phỏng vấn

:::interview "Bounded context là gì? Context map (ACL, shared kernel, customer–supplier) dùng để chia microservice thế nào?"
**Trả lời mẫu:**
- **Bounded Context** là ranh giới trong phần mềm mà bên trong đó một mô hình và **ngôn ngữ chung (ubiquitous language)** có nghĩa hoàn toàn nhất quán — ranh giới xuất hiện đúng chỗ ngôn ngữ đổi nghĩa (ví dụ *"sản phẩm"* ở Catalog là tên/ảnh, ở Inventory là SKU/vị trí/lô, ở Shipping là cân nặng/kích thước). Trước đó cần phân loại **Subdomain** (Core đầu tư mạnh nhất, Supporting vừa đủ, Generic ưu tiên mua/dùng sẵn).
- **Context Map** chỉ rõ chiều phụ thuộc Upstream → Downstream và chọn chiến lược tích hợp phù hợp: **Customer–Supplier** (hai đội nội bộ phối hợp kèm Contract Test), **Conformist** (chấp nhận mô hình upstream tốt/ổn định), **ACL** (dựng lớp dịch bảo vệ lõi khỏi ERP cũ/đối tác), **Shared Kernel** (dùng chung vài kiểu giá trị rất nhỏ như `Money`, `Sku`), **Open Host Service + Published Language** (API/sự kiện có phiên bản cho nhiều bên dùng).
- **Chia microservice:** chia theo ranh giới Bounded Context (không chia theo bảng/entity), thử và chỉnh ranh giới trong modular monolith trước, mỗi service sở hữu dữ liệu riêng và giao tiếp qua API/sự kiện.

**Follow-up hay gặp:**
- *"Một buổi Event Storming tìm ranh giới diễn ra thực tế thế nào?"* → Mời cả người nghiệp vụ và kỹ sư cùng dán các sự kiện quá khứ (màu cam) lên bảng không tranh luận → xếp theo trình tự thời gian để lộ mâu thuẫn → thêm lệnh, người thực hiện, quy tắc và hệ thống ngoài → đánh dấu các điểm từ vựng đổi nghĩa hoặc đổi đội sở hữu để gom thành ứng viên Bounded Context và Aggregate.
- *"Thiết kế ACL cho một hệ thống ERP cũ nhiều mã khó hiểu ra sao?"* → Đặt lớp Adapter/Translator ở rìa downstream: giữ bảng ánh xạ mã riêng trong ACL, dịch dữ liệu ERP sang command/value object mang ngôn ngữ nội bộ, chủ động bỏ các trường ERP không liên quan, từ chối rõ mã lạ (không đoán mặc định), và khoá hành vi bằng bộ unit test chứa payload mẫu thật của ERP.

**Bị trừ điểm:** đề xuất chia "mỗi bảng hoặc mỗi entity một microservice"; dùng một class `Product` chung cho cả công ty; hoặc không phân biệt được Bounded Context với Microservice.
:::

:::interview "Tách monolith thành microservices theo bounded context: các bước (strangler fig), xử lý dữ liệu dùng chung và rủi ro?"
**Trả lời mẫu:**
- **Lộ trình Strangler Fig (tuyệt đối không Big Bang Rewrite):**
  1. Làm sạch ranh giới **ngay bên trong monolith trước** (tách module, bỏ JOIN chéo và khoá ngoại chéo).
  2. Chọn một context ít phụ thuộc và có lợi ích vận hành rõ nhất để tách đầu tiên.
  3. Dựng service mới có **database riêng**, đồng bộ dữ liệu chuyển tiếp bằng **CDC (Debezium)** hoặc **Transactional Outbox** (tuyệt đối tránh dual write không an toàn).
  4. Đặt lớp định tuyến (API gateway hoặc router sau interface nội bộ) chuyển lưu lượng dần theo phần trăm/nhóm hàng, kết hợp shadow traffic, job đối soát dữ liệu và công tắc rollback tức thời.
  5. Khi đối soát sạch qua chu kỳ nghiệp vụ đủ dài mới tắt cầu đồng bộ và xoá code cũ.
- **Rủi ro chính & cách giảm thiểu:** Transaction phân tán (dùng Saga, bù trừ, idempotency), lỗi dây chuyền qua mạng (timeout, circuit breaker, bulkhead), khó điều tra sự cố (OpenTelemetry Distributed Tracing), và nguy cơ rơi vào **Distributed Monolith**.

**Follow-up hay gặp:**
- *"Dấu hiệu nhận biết hệ thống đang là một Distributed Monolith?"* → Nhiều service đọc/ghi chung một bảng DB; thêm một tính năng nhỏ phải sửa và hẹn deploy cùng lúc 3–4 service (lockstep deployment); một request người dùng phải gọi đồng bộ chằng chịt qua hàng chục service khiến một service lỗi là kéo sập toàn luồng.
- *"CDC với Debezium hoạt động thế nào khi tách dữ liệu?"* → Thay vì ứng dụng phải tự ghi 2 database (dual write), Debezium kết nối vào transaction log của database cũ (như PostgreSQL WAL hoặc MySQL binlog), đọc mọi thay đổi đã commit theo đúng thứ tự với độ trễ thấp mà không gây tải nặng lên bảng chính, rồi đẩy thành sự kiện lên Kafka để service mới tiêu thụ và dựng dữ liệu vào database riêng của nó.

**Bị trừ điểm:** đề xuất viết lại toàn bộ rồi cắt chuyển một lần; tách code thành service mới nhưng vẫn trỏ chung vào database cũ; hoặc bỏ qua kế hoạch đối soát và rollback.
:::

## Key takeaways

- Phân loại Subdomain (Core, Supporting, Generic) để đầu tư đúng chỗ: tự xây rich model cho Core và ưu tiên mua/dùng sẵn bọc ACL cho Generic.
- Ranh giới Bounded Context nằm ở đúng nơi ngôn ngữ nghiệp vụ đổi nghĩa; dùng Event Storming với người nghiệp vụ thay vì chia theo sơ đồ bảng DB.
- Context Map giúp gọi tên quan hệ giữa các đội; luôn dựng Anti-Corruption Layer trước ERP cũ/đối tác và giữ Shared Kernel tối giản để tránh release dây chuyền.
- Chia microservice theo Bounded Context sau khi đã thử sạch ranh giới trong Modular Monolith; tránh chia theo entity gây bão gọi HTTP và Distributed Monolith.
- Tách dịch vụ bằng Strangler Fig: mỗi service sở hữu database riêng, đồng bộ chuyển tiếp bằng CDC (Debezium) hoặc Outbox, luôn có đối soát và công tắc rollback.
