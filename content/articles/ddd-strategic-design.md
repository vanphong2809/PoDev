---
id: art-ddd-strategic-design
slug: ddd-strategic-design
title: "DDD strategic: bounded context, context map và chia microservice"
summary: "Subdomain core, supporting, generic; bounded context và ngôn ngữ riêng; context map (ACL, shared kernel, customer–supplier, open host); chia microservice theo context; strangler fig; case study chia sai."
topic: solid-clean
subtopic: "DDD"
level: expert
readTimeMin: 33
tags: [ddd, bounded-context, context-map, anti-corruption-layer, microservices, strangler-fig, subdomain]
updatedAt: 2026-11-13
relatedQuestions: [q-solid-clean-29, q-solid-clean-30]
relatedArticles: [ddd-aggregates-domain-events, modular-monolith-spring-modulith, ddd-building-blocks, adapter-pattern]
---

Phần tactical của DDD trả lời "luật nghiệp vụ nằm ở đâu trong một mô hình". Phần **strategic** trả lời câu hỏi lớn hơn: **hệ thống nên có bao nhiêu mô hình**, ranh giới giữa chúng ở đâu, và chúng nói chuyện với nhau thế nào. Đây là nền tảng của mọi quyết định "chia module", "chia microservice", "đội nào sở hữu cái gì". Chia sai ở tầng này đắt hơn mọi lỗi code: microservice chia theo entity gọi nhau hàng chục lần cho một request, hoặc một mô hình "Product" 80 trường mà năm đội cùng sửa. Phỏng vấn Senior+ và Lead hay hỏi "bounded context là gì", "chia microservice thế nào"; câu trả lời tốt dựa trên ngôn ngữ và nghiệp vụ, có ví dụ chia sai và cách sửa.

## 1. Tổng quan: DDD strategic là gì và tại sao cần

Mục này trả lời: một mô hình chung cho cả hệ thống gây ra vấn đề gì, và strategic design chia hệ thống thành các mô hình nhỏ ra sao.

### 1.1 Vấn đề cần giải quyết

**ShopNow** có một class `Product` với 84 trường, dùng ở mọi nơi:

- Đội **catalog** cần tên, mô tả, ảnh, thuộc tính hiển thị.
- Đội **giá** cần giá niêm yết, giá vốn, luật làm tròn, thuế.
- Đội **kho** cần vị trí, số lượng, lô hàng, hạn sử dụng.
- Đội **vận chuyển** cần cân nặng, kích thước, nhóm hàng dễ vỡ.

Mỗi đội thêm trường cho nhu cầu của mình; mỗi thay đổi kiểu dữ liệu (cân nặng từ `int` gram sang `BigDecimal` kg) làm hỏng code của ba đội còn lại. Từ "sản phẩm" trong cuộc họp có bốn nghĩa khác nhau tuỳ người nói, và đã có lần đội kho xoá một "sản phẩm" (một mã hàng hết hàng vĩnh viễn) khiến trang catalog mất trang sản phẩm đang có đánh giá của khách.

Ban lãnh đạo quyết định "chuyển sang microservices". Bản đề xuất đầu tiên chia theo bảng: `product-service`, `customer-service`, `order-service`, `price-service`. Bài toán thật (bốn mô hình bị ép thành một) vẫn còn nguyên, chỉ là giờ cách nhau qua mạng.

### 1.2 DDD strategic là gì

**DDD strategic design** là tập khái niệm để chia một miền nghiệp vụ lớn thành các phần có mô hình riêng:

- **Subdomain**: một phần của **nghiệp vụ** (không phải của phần mềm): bán hàng, định giá, kho vận, chăm sóc khách hàng. Phân loại thành **core** (tạo khác biệt cạnh tranh), **supporting** (cần thiết, đặc thù nhưng không tạo khác biệt), **generic** (ai cũng cần, nên mua hoặc dùng sẵn).
- **Bounded context**: một ranh giới rõ ràng trong **phần mềm**, bên trong đó một mô hình và một ngôn ngữ nhất quán. "Sản phẩm" trong context catalog và "sản phẩm" trong context kho là hai khái niệm khác nhau, mỗi bên có mô hình riêng.
- **Context map**: bản đồ các bounded context và **quan hệ** giữa chúng (ai phụ thuộc ai, ai dịch mô hình của ai).

Hình dung một bệnh viện lớn: từ "bệnh nhân" ở khoa cấp cứu (tình trạng, mức ưu tiên), ở phòng thu ngân (bảo hiểm, công nợ), và ở phòng lưu trữ (hồ sơ, lịch sử khám) là ba góc nhìn về cùng một người. Mỗi bộ phận có biểu mẫu riêng, và khi chuyển bệnh nhân giữa các bộ phận, có quy trình bàn giao chuẩn. Không ai ép cả bệnh viện dùng một biểu mẫu 200 ô. Phép so sánh dừng ở chỗ: trong phần mềm, "quy trình bàn giao" là các hợp đồng tích hợp (API, sự kiện), và phải được thiết kế có chủ đích.

```text
 Một mô hình chung                       Nhiều bounded context
 [Product: 84 trường]                    Catalog: CatalogItem(tên, mô tả, ảnh)
   ^    ^    ^    ^                      Pricing: PricedItem(giá niêm yết, thuế)
 catalog giá kho vận chuyển              Inventory: StockItem(vị trí, số lượng, lô)
 mọi đội sửa chung một class             Shipping: Parcel(cân nặng, kích thước)
                                         Liên kết bằng SKU; mỗi đội sở hữu mô hình của mình
```

### 1.3 Dùng để làm gì

- Chia hệ thống thành module hoặc service theo ranh giới có ý nghĩa nghiệp vụ.
- Gán quyền sở hữu: mỗi đội sở hữu một hoặc vài bounded context.
- Quyết định đầu tư: dồn người giỏi vào core subdomain, mua hoặc dùng sẵn cho generic.
- Thiết kế tích hợp giữa các phần, và với hệ thống bên ngoài, mà không để mô hình của bên này "làm bẩn" bên kia.

### 1.4 Vì sao áp dụng (và khi nào không)

| Cách chia | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Một mô hình chung | Không phải đồng bộ giữa các mô hình | Class khổng lồ, mọi đội va nhau, nghĩa mơ hồ | Ứng dụng nhỏ, một đội |
| Chia theo entity/bảng | Dễ vẽ | Mô hình vẫn chung, chỉ bị cắt rời; gọi chéo dày đặc | Gần như không bao giờ |
| Chia theo tầng kỹ thuật | Quen thuộc | Không có ranh giới nghiệp vụ | Một đội, ứng dụng vừa |
| **Chia theo bounded context** | Mỗi phần một mô hình, một đội, thay đổi cục bộ | Cần dịch giữa các mô hình, cần hiểu nghiệp vụ | Nhiều đội, nghiệp vụ phức tạp |

**Khi nào không nên đầu tư nhiều vào strategic design:** ứng dụng nhỏ, một đội, một nghiệp vụ đơn giản; một bounded context là đủ, và chi phí dịch giữa mô hình không đáng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Aggregate và domain event](ddd-aggregates-domain-events), [Modular monolith](modular-monolith-spring-modulith).

- **Mục 2**: thuật ngữ.
- **Mục 3**: subdomain; bounded context và cách tìm ranh giới; các quan hệ trên context map; anti-corruption layer (có sơ đồ động); bounded context so với module và microservice; event storming.
- **Mục 4**: context map của ShopNow; mô hình "sản phẩm" theo từng context; ACL cho đơn hàng của sàn đối tác; published language cho sự kiện tích hợp; strangler fig khi tách một context (có sơ đồ động); quyền sở hữu dữ liệu; đội theo context.
- **Mục 5–6**: bẫy và cách chọn.
- **Mục 7**: vận hành production và case study chia microservice theo entity.
- **Mục 8**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Domain** | Toàn bộ lĩnh vực nghiệp vụ | Thương mại điện tử |
| **Subdomain** | Một phần của nghiệp vụ | Định giá và khuyến mãi, kho, vận chuyển |
| **Core / supporting / generic** | Tạo khác biệt / cần thiết, đặc thù / phổ biến, nên mua | Khuyến mãi cá nhân hoá / kho / xác thực, gửi email |
| **Bounded context** | Ranh giới phần mềm của một mô hình nhất quán | Context Ordering, Pricing, Inventory |
| **Context map** | Bản đồ các context và quan hệ giữa chúng | Sơ đồ ở mục 4.1 |
| **Upstream / downstream** | Bên cung cấp / bên dùng; thay đổi của upstream ảnh hưởng downstream | Catalog upstream của Ordering |
| **Anti-corruption layer (ACL)** | Tầng dịch bảo vệ mô hình của downstream khỏi mô hình của upstream | Dịch đơn hàng của sàn đối tác |
| **Published language** | Định dạng trao đổi chung, có tài liệu và phiên bản | Schema sự kiện `OrderPlaced v2` |
| **Strangler fig** | Thay dần hệ thống cũ bằng hệ thống mới, từng phần, phía sau một lớp định tuyến | Tách context Inventory khỏi monolith |
| **Conway's law** | Cấu trúc hệ thống phản ánh cấu trúc giao tiếp của tổ chức | Bốn đội, bốn context |

**Mô hình tư duy:** ranh giới đúng là nơi **ngôn ngữ đổi nghĩa**. Khi cùng một từ có hai định nghĩa khác nhau ở hai nhóm người, đó gần như luôn là ranh giới giữa hai bounded context.

## 3. Cơ chế hoạt động

Mục này đi từ nghiệp vụ (subdomain) tới phần mềm (bounded context), rồi tới quan hệ giữa các context và cách các khái niệm này ánh xạ sang module và service.

### 3.1 Subdomain: phân loại để đầu tư đúng chỗ

Không phải phần nào của hệ thống cũng xứng đáng được thiết kế công phu như nhau. Eric Evans phân loại subdomain theo giá trị chiến lược:

1. **Core subdomain**: nơi doanh nghiệp tạo khác biệt. Với ShopNow, đó là **định giá và khuyến mãi cá nhân hoá** và **trải nghiệm đặt hàng nhanh**. Đây là chỗ dùng rich domain model, đặt người giỏi nhất, và tự xây dựng.
2. **Supporting subdomain**: cần thiết và đặc thù với doanh nghiệp, nhưng không tạo khác biệt: kho, chăm sóc khách hàng, báo cáo nội bộ. Xây dựng đủ tốt, có thể đơn giản hơn (layered, transaction script).
3. **Generic subdomain**: mọi doanh nghiệp đều cần và đã có giải pháp tốt: xác thực, gửi email, thanh toán, kế toán. **Mua hoặc dùng sẵn** (Keycloak, dịch vụ email, cổng thanh toán), và tích hợp qua ACL.

Phân loại này thay đổi theo thời gian và theo doanh nghiệp: với một công ty logistics, vận chuyển là core; với ShopNow, nó là supporting (thuê đối tác).

**Hệ quả thực tế:** khi đội muốn viết lại hệ thống gửi email nội bộ "cho chuẩn DDD", câu hỏi đầu tiên là "đây có phải core không?". Nếu là generic, đầu tư đó nên chuyển sang phần tạo khác biệt.

### 3.2 Bounded context và cách tìm ranh giới

Bounded context là ranh giới mà **trong đó** mọi từ có đúng một nghĩa và mô hình nhất quán. Ranh giới không vẽ được bằng sơ đồ cơ sở dữ liệu; nó được tìm bằng các tín hiệu sau:

1. **Ngôn ngữ đổi nghĩa**: "sản phẩm" của catalog (thứ khách xem) khác "sản phẩm" của kho (thứ nằm trên kệ, có lô và hạn dùng). "Đơn hàng" của bán hàng (khách đặt gì, trả bao nhiêu) khác "đơn hàng" của vận chuyển (kiện hàng đi từ đâu tới đâu).
2. **Luật nghiệp vụ khác nhau** cho cùng một danh từ: giá có luật làm tròn và thuế; tồn kho có luật nhập trước xuất trước.
3. **Người khác nhau** quyết định và yêu cầu thay đổi (giống actor của SRP, ở quy mô lớn hơn).
4. **Nhịp thay đổi khác nhau**: luật khuyến mãi đổi hằng tuần, luật kho đổi vài lần một năm.
5. **Quyền sở hữu dữ liệu tự nhiên**: ai là nguồn sự thật cho dữ liệu này.

Kích thước của một bounded context: đủ lớn để chứa một mô hình nhất quán phục vụ một khả năng nghiệp vụ, đủ nhỏ để một đội hiểu và sở hữu trọn. Một context thường chứa nhiều aggregate.

**Hệ quả thực tế:** "Product" ở ShopNow trở thành bốn khái niệm trong bốn context, liên kết với nhau bằng một định danh chung (SKU). Mỗi context chỉ giữ những trường nó cần.

### 3.3 Context map: các kiểu quan hệ

Giữa hai context luôn có một quan hệ, dù có được đặt tên hay không. Evans mô tả các kiểu quan hệ sau (được Vaughn Vernon và cộng đồng bổ sung):

| Quan hệ | Mô tả | Khi nào dùng |
|---|---|---|
| **Partnership** | Hai đội cùng thành công hoặc cùng thất bại, phối hợp chặt khi thay đổi | Hai context phát triển cùng nhau, cùng ưu tiên |
| **Shared kernel** | Hai context chia sẻ một phần mô hình nhỏ (code chung) | Phần nhỏ, ổn định (`Money`, `Sku`); cần phối hợp mỗi khi đổi |
| **Customer–supplier** | Upstream (supplier) cung cấp, downstream (customer) có tiếng nói trong ưu tiên của upstream | Hai đội nội bộ, downstream phụ thuộc upstream |
| **Conformist** | Downstream chấp nhận mô hình của upstream như nó là | Upstream không quan tâm tới downstream, và mô hình của upstream đủ tốt |
| **Anti-corruption layer** | Downstream dịch mô hình upstream sang mô hình của mình | Mô hình upstream xa lạ, kém, hoặc hay đổi (hệ thống cũ, đối tác) |
| **Open host service** | Upstream cung cấp một API công khai, ổn định cho nhiều downstream | Nhiều bên dùng, không thể làm riêng cho từng bên |
| **Published language** | Định dạng trao đổi chung có tài liệu (schema sự kiện, chuẩn ngành) | Thường đi cùng open host service |
| **Separate ways** | Không tích hợp; mỗi bên tự làm phần mình | Chi phí tích hợp lớn hơn lợi ích |

Hướng quan trọng: trong mọi quan hệ upstream–downstream, thay đổi của upstream lan xuống downstream. Context map giúp thấy context nào là upstream của nhiều context khác (thay đổi của nó đắt) và context nào đang phụ thuộc vào một mô hình nó không kiểm soát (cần ACL).

**Hệ quả thực tế:** vẽ context map hiện trạng (không phải mong muốn) thường lộ ra các quan hệ conformist ngầm: một context đang dùng thẳng mô hình của hệ thống cũ hoặc đối tác mà không ai quyết định như vậy.

### 3.4 Anti-corruption layer

ACL là tầng dịch đứng ở biên của downstream: nhận dữ liệu và khái niệm của upstream, dịch sang mô hình của downstream, và ngược lại. Về kỹ thuật, nó thường gồm các [Adapter](adapter-pattern) và [Facade](facade-pattern), cộng các bộ dịch dữ liệu. Sơ đồ dưới đây theo một đơn hàng của sàn đối tác đi vào context Ordering qua ACL:

```flow
title: Đơn của sàn đối tác đi qua anti-corruption layer vào context Ordering
actors: Sàn đối tác (upstream), ACL của Ordering, Context Ordering, Context Catalog
Sàn đối tác (upstream) -> ACL của Ordering: webhook: item_code, qty, buyer_tier, ship_method_cd | Mô hình và mã của đối tác, có thể đổi bất kỳ lúc nào.
ACL của Ordering -> Context Catalog: tra item_code của đối tác -> SKU của ShopNow | Bảng ánh xạ thuộc ACL, không thuộc mô hình Ordering.
Context Catalog --> ACL của Ordering: SKU-1042
ACL của Ordering -> ACL của Ordering: ship_method_cd "02" -> ShippingMethod.EXPRESS; buyer_tier bỏ qua | Dịch mã, bỏ khái niệm không có trong mô hình của mình.
ACL của Ordering -> Context Ordering: PlaceOrderCommand(source=PARTNER, sku, quantity, shipping) | Ordering chỉ thấy ngôn ngữ của chính nó.
Context Ordering --> ACL của Ordering: OrderId
ACL của Ordering --> Sàn đối tác (upstream): phản hồi theo định dạng của đối tác | Dịch ngược ở chiều ra.
note: Đối tác đổi API: chỉ ACL phải sửa; mô hình Ordering không biết
```

Không có ACL, mã `ship_method_cd` và khái niệm `buyer_tier` của đối tác sẽ dần lọt vào mô hình đơn hàng, và mỗi đối tác mới thêm một bộ khái niệm lạ.

**Hệ quả thực tế:** ACL là chi phí đáng trả khi upstream là hệ thống cũ, đối tác bên ngoài, hoặc một context có mô hình khác hẳn; với quan hệ nội bộ ổn định, conformist hay customer–supplier có thể đủ.

### 3.5 Bounded context, module và microservice

Ba khái niệm hay bị đánh đồng:

1. **Bounded context** là ranh giới **mô hình** (ngôn ngữ, luật). Nó là khái niệm thiết kế.
2. **Module** là ranh giới **mã nguồn** trong một deployable. Một bounded context thường là một module trong modular monolith (xem [Modular monolith](modular-monolith-spring-modulith)).
3. **Microservice** là ranh giới **triển khai và vận hành**. Một bounded context có thể là một service, hoặc (hiếm hơn) vài service nếu có lý do vận hành (tải khác nhau). Ngược lại, **một service không nên chứa nhiều phần của nhiều context khác nhau**, và **không nên** cắt một context thành nhiều service theo entity.

Thứ tự ra quyết định hợp lý: tìm bounded context trước; triển khai chúng như module trong một monolith; chỉ tách thành service khi có lý do vận hành (mở rộng tải riêng, đội riêng cần phát hành riêng, công nghệ riêng). Đổi ranh giới module rẻ; đổi ranh giới service đắt.

**Hệ quả thực tế:** câu hỏi "chia microservice thế nào" có câu trả lời ngắn: chia theo bounded context, không chia theo entity hay bảng, và không chia khi chưa cần.

### 3.6 Tìm ranh giới cùng nghiệp vụ: event storming

Ranh giới không được tìm ra bởi lập trình viên ngồi một mình. **Event storming** (Alberto Brandolini) là kỹ thuật workshop: chuyên gia nghiệp vụ và đội kỹ thuật dán lên tường các **sự kiện nghiệp vụ** ở thì quá khứ (đơn đã đặt, hàng đã giữ, thanh toán đã nhận, hàng đã giao) theo trình tự thời gian, rồi thêm lệnh, người thực hiện, quy tắc, hệ thống bên ngoài. Các bước chính:

1. Liệt kê sự kiện, không tranh luận.
2. Sắp theo thời gian, làm lộ các khoảng trống và mâu thuẫn trong hiểu biết.
3. Đánh dấu chỗ ngôn ngữ đổi nghĩa và chỗ đổi người phụ trách: ứng viên ranh giới.
4. Gom sự kiện thành cụm: ứng viên bounded context và aggregate.

**Hệ quả thực tế:** một buổi event storming vài giờ với đúng người thường lộ ra ranh giới tốt hơn nhiều tuần phân tích sơ đồ cơ sở dữ liệu.

### 3.7 Một khái niệm qua nhiều context: dịch ở ranh giới

Khi một đơn hàng đi qua hệ thống, nó **không** phải là một object đi xuyên qua mọi context; mỗi context có khái niệm riêng, và ở mỗi ranh giới có một bước dịch:

1. **Ordering** có `Order`: khách, dòng hàng, giá đã chốt, trạng thái thanh toán. Ngôn ngữ: đặt, xác nhận, huỷ.
2. Khi đơn được xác nhận, Ordering phát `OrderConfirmed`. **Shipping** nhận và tạo `Shipment` của riêng mình: địa chỉ giao, các kiện hàng (`Parcel`) với cân nặng và kích thước, hãng vận chuyển. Ngôn ngữ: đóng gói, bàn giao, giao thành công, hoàn hàng. Shipment không có giá hay voucher.
3. **Inventory** nhận cùng sự kiện và chuyển trạng thái giữ hàng thành xuất kho (`StockIssue`): lô hàng nào, vị trí nào. Ngôn ngữ: giữ, xuất, nhập lại.
4. **Customer service** nhìn đơn qua `CaseTimeline`: một dòng thời gian tổng hợp sự kiện từ nhiều context, chỉ đọc.

Mỗi context lưu **định danh tương quan** (`orderId`) để truy vết, nhưng không ai lưu hay sửa object của context khác. Khi Shipping báo "giao thất bại", nó phát `DeliveryFailed`; Ordering tự quyết định điều đó có nghĩa gì với đơn (giữ chờ giao lại, hay huỷ và hoàn tiền) theo luật của chính nó.

Cách nghĩ này tránh được câu hỏi vô tận "trạng thái của đơn hàng có bao nhiêu giá trị?": đơn trong Ordering có vài trạng thái thương mại; shipment có trạng thái vận chuyển của nó; không có một enum 25 giá trị gộp mọi thứ.

**Hệ quả thực tế:** khi một enum trạng thái phình to với các giá trị thuộc về nhiều đội (`PACKED`, `IN_TRANSIT`, `REFUND_PENDING`, `INVOICED` trong cùng một enum), đó là dấu hiệu nhiều context đang dùng chung một mô hình.

## 4. Sử dụng trong thực tế

Mục này vẽ context map của ShopNow, viết mô hình theo context, ACL cho đối tác, hợp đồng sự kiện, và tách một context ra khỏi monolith.

### 4.1 Context map của ShopNow

```text
                       [Identity] (generic, mua: Keycloak) --conformist--> mọi context
 [Catalog] --open host + published language--> [Ordering] <--customer/supplier-- [Pricing & Promotion] (core)
     |                                             |   ^
     | SKU, tên hiển thị                            |   | ACL
     v                                             |  [Sàn đối tác] (bên ngoài)
 [Inventory] <--sự kiện OrderPlaced/Cancelled------+
     |                                             |
     +--sự kiện StockReserved----------------------> [Ordering]
 [Ordering] --sự kiện OrderConfirmed--> [Shipping] --ACL--> [Hãng vận chuyển] (bên ngoài)
 [Ordering] --ACL--> [Cổng thanh toán] (generic, bên ngoài)
 Shared kernel nhỏ: Money, Sku, CustomerId
```

Đọc bản đồ: Pricing là core và là supplier của Ordering (Ordering có tiếng nói trong ưu tiên của Pricing); Catalog là open host cho nhiều context; mọi hệ thống bên ngoài đi qua ACL; shared kernel giữ ở ba kiểu giá trị.

### 4.2 "Sản phẩm" trong từng context

Mỗi context giữ đúng những gì nó cần, liên kết bằng `Sku`:

```java
// Context Catalog
public record CatalogItem(Sku sku, String name, String description, List<ImageUrl> images, Map<String, String> attributes) {}

// Context Pricing & Promotion
public record PricedItem(Sku sku, Money listPrice, TaxClass taxClass, RoundingRule rounding) {}

// Context Inventory (aggregate)
public class StockItem { private Sku sku; private int onHand; private int reserved; private List<Lot> lots; /* ... */ }

// Context Shipping
public record ParcelItem(Sku sku, Weight weight, Dimensions dimensions, boolean fragile) {}
```

Hệ quả cụ thể của sự cố ở mục 1.1: kho "xoá" một SKU hết hàng vĩnh viễn nghĩa là `StockItem` chuyển sang trạng thái ngừng kinh doanh **trong context kho**; catalog nghe sự kiện `SkuDiscontinued` và tự quyết định (ẩn nút mua, giữ trang và đánh giá). Không context nào xoá dữ liệu của context khác.

Cách kiểm chứng: không còn class nào dùng chung giữa các context ngoài shared kernel; luật kiến trúc (Spring Modulith `verify()` hoặc ArchUnit) chặn import chéo.

### 4.3 ACL cho đơn hàng của sàn đối tác

```java
@Component
class PartnerOrderTranslator {                                   // thuộc ACL của context Ordering
    private final PartnerSkuMapping skuMapping;                  // bảng ánh xạ mã đối tác -> SKU

    PlaceOrderCommand translate(PartnerOrderPayload p) {
        List<NewLine> lines = p.items().stream()
            .map(i -> new NewLine(skuMapping.toSku(p.partnerId(), i.itemCode())
                                    .orElseThrow(() -> new UnmappedPartnerItemException(p.partnerId(), i.itemCode())),
                                  Quantity.of(i.qty())))
            .toList();
        return new PlaceOrderCommand(OrderSource.PARTNER, CustomerRef.partnerBuyer(p.partnerId(), p.buyerRef()),
                                     lines, shippingMethodOf(p.shipMethodCd()), addressOf(p.shipping()));
    }

    private ShippingMethod shippingMethodOf(String code) {
        return switch (code) {
            case "01" -> ShippingMethod.STANDARD;
            case "02" -> ShippingMethod.EXPRESS;
            default -> throw new UnsupportedPartnerShippingException(code);   // mã lạ: từ chối rõ ràng, không đoán
        };
    }
}
```

Ba điểm quyết định:

- **Bảng ánh xạ mã sản phẩm thuộc ACL**: mô hình Ordering chỉ biết `Sku`; khi đối tác đổi mã, chỉ bảng ánh xạ đổi.
- **Mã không biết thì từ chối**: ACL không "đoán" `ShippingMethod.STANDARD` cho mã lạ; đơn bị từ chối với lỗi rõ ràng để đối tác và đội vận hành biết.
- **Khái niệm của đối tác không có trong mô hình** (`buyer_tier`) bị bỏ qua có chủ đích; nếu sau này cần, nó được dịch sang một khái niệm của ShopNow.

Cách kiểm chứng: test hợp đồng với các payload mẫu của đối tác (lưu trong repo, cập nhật khi đối tác phát hành phiên bản mới); metric đếm đơn đối tác bị từ chối theo lý do.

### 4.4 Published language: hợp đồng sự kiện có phiên bản

Sự kiện giữa context là hợp đồng công khai. ShopNow định nghĩa **sự kiện tích hợp** tách khỏi domain event nội bộ, với schema có phiên bản:

```java
// Domain event nội bộ của Ordering: có thể đổi tự do trong context
record OrderPlaced(OrderId id, CustomerRef customer, List<OrderLine> lines, Money total) {}

// Sự kiện tích hợp công bố cho context khác: hợp đồng ổn định
public record OrderPlacedV2(String eventId, String orderId, String customerId,
                            List<Line> lines, long totalAmount, String currency, Instant occurredAt) {
    public record Line(String sku, int quantity) {}
}
```

Một bộ dịch trong Ordering đổi domain event sang sự kiện tích hợp trước khi phát ra ngoài context. Quy tắc tiến hoá schema: chỉ **thêm** trường tuỳ chọn trong cùng phiên bản; đổi nghĩa hay xoá trường thì phát hành phiên bản mới (`V3`) và phát song song cả hai trong thời gian chuyển tiếp, cho tới khi mọi bên nghe đã chuyển. Khi dùng Kafka, schema registry (Avro, JSON Schema, Protobuf) kiểm tra tương thích ngược tự động khi đăng ký schema mới.

### 4.5 Strangler fig: tách context Inventory khỏi monolith

Inventory cần tách thành service riêng vì tải giữ hàng trong đợt sale khác hẳn phần còn lại. Strangler fig (tên do Martin Fowler đặt) thay phần cũ từng bước, phía sau một lớp định tuyến:

```flow
title: Strangler fig: chuyển dần đường giữ hàng sang service mới
actors: Ordering (monolith), InventoryApi (định tuyến), Module kho cũ, Inventory service mới
Ordering (monolith) -> InventoryApi (định tuyến): reserve(order, lines) | Ordering chỉ biết API của context, không biết bên nào xử lý.
InventoryApi (định tuyến) -> InventoryApi (định tuyến): SKU thuộc nhóm đã chuyển? (cờ theo danh mục) | Bước 1: chỉ hàng điện tử; tăng dần theo tuần.
InventoryApi (định tuyến) -> Inventory service mới: reserve qua HTTP (nhóm điện tử) | Service mới là nguồn sự thật cho nhóm đã chuyển.
Inventory service mới --> InventoryApi (định tuyến): Reservation
InventoryApi (định tuyến) -> Module kho cũ: reserve trong process (nhóm chưa chuyển)
Module kho cũ --> InventoryApi (định tuyến): Reservation
note: Khi mọi nhóm đã chuyển và chạy ổn: xoá module kho cũ và lớp định tuyến
```

Các bước ShopNow làm:

1. **Ranh giới module đã sạch** (Inventory chỉ được dùng qua `InventoryApi` và sự kiện); nếu chưa, làm việc này trước, trong monolith.
2. **Dựng service mới** với database riêng, sao chép dữ liệu tồn kho của nhóm hàng đầu tiên, giữ đồng bộ bằng sự kiện từ module cũ trong thời gian chuyển tiếp.
3. **Lớp định tuyến** trong cài đặt `InventoryApi` chọn đích theo nhóm hàng (cờ cấu hình); Ordering không đổi.
4. **Chuyển từng nhóm**, theo dõi sai lệch tồn kho giữa hai bên bằng job đối soát; sai lệch vượt ngưỡng thì chuyển cờ về đích cũ.
5. **Xoá module cũ** khi mọi nhóm đã chuyển và đối soát sạch trong một chu kỳ nghiệp vụ đủ dài.

### 4.6 Dữ liệu khi tách: không chia sẻ database

Hai service dùng chung một database (cùng bảng) là một monolith phân tán: thay đổi schema của một bên làm hỏng bên kia, và không bên nào thực sự sở hữu dữ liệu. Nguyên tắc khi tách:

1. **Mỗi context sở hữu dữ liệu của mình**; context khác lấy qua API hoặc giữ bản sao của riêng mình cập nhật qua sự kiện.
2. **Bản sao chỉ chứa đúng trường cần**: Shipping giữ cân nặng và kích thước của SKU (nhận từ sự kiện của Catalog), không truy vấn database của Catalog.
3. **Giai đoạn chuyển tiếp** có thể dùng change data capture (Debezium đọc log của database cũ) để đồng bộ sang database mới; đây là cầu tạm, không phải kiến trúc đích.

### 4.7 Đội theo context: Conway's law có chủ đích

Conway's law nói cấu trúc hệ thống phản ánh cấu trúc giao tiếp của tổ chức. ShopNow dùng nó có chủ đích ("inverse Conway maneuver"): mỗi đội sở hữu trọn một hoặc vài bounded context (code, dữ liệu, vận hành), quan hệ trên context map trùng với quan hệ giữa các đội. Đội Pricing là supplier của đội Ordering, nên đội Ordering tham gia lập kế hoạch quý của Pricing. Một context có hai đội cùng sửa là dấu hiệu context quá lớn hoặc ranh giới đội sai.

### 4.8 Giữ hợp đồng giữa context bằng contract test

Quan hệ customer–supplier chỉ bền khi thay đổi của supplier không vô tình làm hỏng customer. Ngoài schema registry cho sự kiện (mục 4.4), ShopNow dùng **consumer-driven contract test** cho API đồng bộ giữa context:

1. **Bên dùng (Ordering) viết hợp đồng** mô tả đúng những gì nó cần từ Pricing: request báo giá với hai dòng hàng, response có `quoteId`, `total`, `expiresAt`. Hợp đồng không mô tả mọi trường Pricing có, chỉ những trường Ordering dùng.
2. **Hợp đồng được công bố** cho bên cung cấp (thư viện như Pact hoặc Spring Cloud Contract hỗ trợ việc này).
3. **Build của Pricing chạy mọi hợp đồng của các bên dùng** trên API thật của mình; một thay đổi làm hỏng hợp đồng nào thì build đỏ, kèm tên bên dùng bị ảnh hưởng.
4. **Bên dùng chạy test của mình với stub sinh từ hợp đồng**, không cần Pricing thật.

Ba điểm quyết định:

- **Hợp đồng do bên dùng viết** nên supplier biết chính xác trường nào đang được dùng; xoá một trường không ai dùng là an toàn, xoá trường có trong hợp đồng thì phải phối hợp.
- **Không thay thế test tích hợp đầu cuối hoàn toàn**, nhưng giảm mạnh số test đầu cuối cần có giữa các đội.
- **Với ACL hướng ra đối tác ngoài** (mục 4.3), hợp đồng là các payload mẫu của đối tác lưu trong repo; khi đối tác công bố phiên bản API mới, cập nhật mẫu và chạy lại test của ACL trước khi đối tác chuyển.

Cách kiểm chứng: thử xoá trường `expiresAt` khỏi response của Pricing trên một nhánh; build của Pricing phải đỏ với thông báo hợp đồng của Ordering bị vi phạm.

### 4.9 Khi nào gộp hai context lại

Ranh giới không cố định; phát hiện ranh giới sai và gộp lại là kết quả bình thường của việc học về nghiệp vụ. Dấu hiệu nên gộp:

1. **Hầu như mọi thay đổi** của context A kéo theo thay đổi ở context B trong cùng đợt phát hành.
2. **Hai context gọi nhau đồng bộ theo cả hai chiều** cho các luồng chính, hoặc liên tục cần dữ liệu tức thì của nhau.
3. **Cùng một đội** sở hữu cả hai, và không có lý do vận hành nào để tách.
4. **Ngôn ngữ thật ra giống nhau**: khi ngồi với nghiệp vụ, không ai phân biệt được hai khái niệm.

ShopNow từng tách "Promotion" và "Pricing" thành hai context; sau sáu tháng, 90% thay đổi chạm cả hai và chúng gọi nhau cho mọi báo giá. Đội gộp thành một context "Pricing & Promotion" như trên context map ở mục 4.1. Trước khi gộp, đội kiểm tra lại bằng dữ liệu: tỉ lệ pull request chạm cả hai context trong ba tháng, và số lời gọi qua lại giữa chúng trên mỗi báo giá từ tracing. Trong modular monolith, việc gộp là di chuyển package và xoá API trung gian; nếu đã là hai service, nó đắt hơn nhiều, thêm một lý do để thử ranh giới trong monolith trước.

## 5. Bẫy thường gặp và sự cố

### 5.1 Microservice theo entity

- **Triệu chứng:** `product-service`, `price-service`, `stock-service` cho cùng một khái niệm; một request đặt hàng gọi chéo hàng chục lần; sự cố một service kéo sập luồng chính.
- **Nguyên nhân:** chia theo bảng hoặc danh từ thay vì theo context.
- **Cách sửa:** gộp lại theo context, hoặc quay về module trong monolith tới khi ranh giới rõ (case study ở mục 7).

### 5.2 Shared kernel phình to

- **Triệu chứng:** thư viện "common-model" chứa entity, DTO, luật nghiệp vụ; mọi service phụ thuộc vào nó; phát hành một thay đổi cần phát hành lại tất cả.
- **Nguyên nhân:** dùng shared kernel như nơi chứa mọi thứ dùng chung.
- **Cách sửa:** shared kernel chỉ chứa vài kiểu giá trị ổn định; còn lại mỗi context tự định nghĩa và dịch qua sự kiện hoặc API.

### 5.3 Bỏ qua ACL với hệ thống ngoài

- **Triệu chứng:** mã trạng thái và khái niệm của đối tác xuất hiện trong mô hình lõi; đối tác đổi API làm hỏng nhiều nơi.
- **Nguyên nhân:** tích hợp trực tiếp "cho nhanh" (conformist ngầm).
- **Cách sửa:** đặt ACL ở biên; mọi khái niệm ngoài phải được dịch hoặc bỏ có chủ đích.

:::pitfall Tách service trước khi tìm ra ranh giới
Ranh giới sai giữa hai module sửa bằng cách di chuyển code; ranh giới sai giữa hai service sửa bằng cách đổi API, di chuyển dữ liệu giữa hai database, và phối hợp phát hành của nhiều đội. Tìm và thử ranh giới trong monolith trước.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Quan hệ | Chi phí cho downstream | Độc lập của downstream | Hợp khi |
|---|---|---|---|
| Conformist | Thấp | Thấp | Mô hình upstream tốt, ổn định |
| Customer–supplier | Trung bình (phối hợp) | Trung bình | Hai đội nội bộ, có kênh trao đổi |
| ACL | Cao (viết và giữ bộ dịch) | Cao | Upstream xa lạ, cũ, đối tác ngoài |
| Shared kernel | Phối hợp mỗi lần đổi | Thấp ở phần chung | Phần chung rất nhỏ, ổn định |
| Separate ways | Không tích hợp | Cao nhất | Tích hợp không đáng |

```text
Cùng một từ có nghĩa khác nhau ở hai nhóm?          -> hai bounded context
Phần tạo khác biệt cạnh tranh?                      -> core: tự xây, rich model, người giỏi nhất
Phần ai cũng có (auth, email, thanh toán)?          -> generic: mua hoặc dùng sẵn, tích hợp qua ACL
Tích hợp hệ thống ngoài hoặc hệ thống cũ?           -> ACL
Chia microservice?                                  -> theo bounded context, sau khi đã thử trong monolith
Một context, lý do vận hành để tách?                -> strangler fig, dữ liệu riêng, không chia sẻ database
```

## 7. Vận hành production

### 7.1 Tín hiệu cần theo dõi

- **Mức gọi chéo giữa context**: số lời gọi đồng bộ sang context khác cho mỗi request của người dùng (từ tracing). Con số cao và tăng dần là dấu hiệu ranh giới sai hoặc thiếu bản sao dữ liệu cục bộ.
- **Độ tươi của bản sao**: với dữ liệu sao chép qua sự kiện (cân nặng ở Shipping), đo độ trễ từ lúc nguồn thay đổi tới lúc bản sao cập nhật.
- **Sức khoẻ ACL**: số thông điệp bị ACL từ chối theo lý do (mã chưa ánh xạ, trường thiếu); tăng đột biến thường là đối tác vừa đổi API.
- **Hợp đồng sự kiện**: schema registry từ chối schema không tương thích; theo dõi các bên nghe còn dùng phiên bản cũ trước khi dừng phát phiên bản đó.
- **Đối soát khi chuyển tiếp**: trong strangler fig, sai lệch dữ liệu giữa hệ thống cũ và mới là chỉ số quyết định có tiếp tục chuyển hay quay lại.

### 7.2 Case study: microservice chia theo entity

Đây là một tình huống minh hoạ, gộp các lỗi điển hình của việc chia service theo entity; số liệu là số minh hoạ.

**Bối cảnh.** Bản đề xuất đầu tiên ở mục 1.1 được triển khai cho một phần hệ thống: `product-service` (thông tin sản phẩm), `price-service` (giá), `stock-service` (tồn kho), mỗi service sở hữu một bảng từ mô hình `Product` cũ. Luồng đặt hàng trong monolith giờ gọi ba service cho mỗi dòng hàng.

```text
 Tuần 1   Đơn 10 dòng: 30 lời gọi HTTP đồng bộ; độ trễ đặt hàng tăng từ 180 ms lên 900 ms
 Tuần 2   Thêm cache ở phía gọi; xuất hiện đơn tính theo giá cũ sau khi đổi giá khuyến mãi
 Tuần 3   price-service chậm do GC dài; luồng đặt hàng timeout hàng loạt; stock-service vẫn khoẻ nhưng vô ích
 Tuần 4   Đổi trường "đơn vị" của sản phẩm cần phát hành phối hợp ba service và monolith cùng một đêm
```

**Nguyên nhân gốc.** Ba service là ba mảnh của **cùng một mô hình** cũ, không phải ba bounded context. Luồng đặt hàng cần cả ba mảnh cùng lúc cho mỗi dòng hàng, nên ranh giới mạng nằm đúng giữa một luồng nghiệp vụ gắn kết chặt. Ngôn ngữ không hề được tách: "sản phẩm" vẫn có một nghĩa chung bị chia theo cột.

**Khắc phục.**

1. **Event storming với các đội catalog, giá, kho, vận chuyển**: lộ ra bốn context (Catalog, Pricing & Promotion, Inventory, Shipping) với bốn nghĩa của "sản phẩm".
2. **Gộp `product-service` và phần hiển thị của `price-service` vào context Catalog** (open host, chỉ đọc cho đặt hàng), đưa luật giá và khuyến mãi về context Pricing, giữ Inventory làm context riêng vì có lý do tải.
3. **Ordering giữ bản chụp giá tại thời điểm báo giá** (một `Quote` có hạn dùng), không gọi giá theo từng dòng mỗi lần đặt; đặt hàng chỉ gọi đồng bộ hai điểm: xác nhận báo giá và giữ hàng.
4. **Mỗi context sở hữu dữ liệu riêng**, đồng bộ phần cần thiết qua sự kiện tích hợp có phiên bản.
5. Kết quả sau hai tháng: số lời gọi đồng bộ cho một đơn từ 30 xuống 2, độ trễ đặt hàng về khoảng 220 ms, và thay đổi "đơn vị" chỉ còn nằm trong context Catalog.

Bài học: số lượng service không đo chất lượng kiến trúc. Câu hỏi đúng là **mỗi service có phải một bounded context với ngôn ngữ và dữ liệu riêng không**, và **luồng nghiệp vụ chính cần bao nhiêu lời gọi đồng bộ qua mạng**.

## 8. Góc phỏng vấn

:::interview "Bounded context là gì? Context map (ACL, shared kernel, customer–supplier) dùng để chia microservice thế nào?"
Bounded context là ranh giới trong phần mềm mà bên trong đó một mô hình và ngôn ngữ nhất quán; ranh giới nằm ở chỗ ngôn ngữ đổi nghĩa ("sản phẩm" của catalog khác của kho). Context map vẽ các context và quan hệ: customer–supplier (downstream có tiếng nói), conformist (chấp nhận mô hình upstream), ACL (dịch để bảo vệ mô hình mình), shared kernel (chung phần rất nhỏ), open host và published language (API, schema ổn định cho nhiều bên). Chia microservice theo context, không theo entity; thử ranh giới trong modular monolith trước; mỗi service sở hữu dữ liệu riêng. Bị trừ điểm: "mỗi bảng một service".
:::

:::interview "Tách monolith thành microservices theo bounded context: các bước, dữ liệu dùng chung, rủi ro?"
Bước: tìm context (event storming), làm sạch ranh giới module trong monolith (API công khai, sự kiện, không truy cập chéo), chọn context có lý do vận hành để tách, strangler fig: lớp định tuyến sau API của context, chuyển từng phần, đối soát dữ liệu, quay lại được, xoá phần cũ khi ổn. Dữ liệu: không chia sẻ database; context khác dùng API hoặc bản sao qua sự kiện; CDC làm cầu tạm. Rủi ro: ranh giới sai thành gọi chéo dày đặc, nhất quán phân tán, phối hợp phát hành, chi phí vận hành; theo dõi số lời gọi đồng bộ mỗi request. Bị trừ điểm: "viết lại toàn bộ rồi chuyển một lần".
:::

## Key takeaways

- Subdomain là phần của nghiệp vụ (core, supporting, generic); đầu tư công phu cho core, mua hoặc dùng sẵn cho generic.
- Bounded context là ranh giới của một mô hình và ngôn ngữ nhất quán; ranh giới nằm ở chỗ ngôn ngữ đổi nghĩa.
- Context map gọi tên quan hệ giữa các context; dùng ACL với hệ thống ngoài, cũ, hoặc có mô hình xa lạ.
- Chia microservice theo bounded context, không theo entity; thử ranh giới trong modular monolith trước.
- Tách bằng strangler fig, mỗi context sở hữu dữ liệu riêng, theo dõi số lời gọi đồng bộ qua mạng mỗi request.
