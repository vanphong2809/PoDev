---
id: art-extensible-design-patterns
slug: extensible-design-patterns
title: "Thiết kế mở rộng được: pipeline, plugin, event bus và rules engine"
summary: "Bốn cơ chế mở rộng trong một service: pipeline Chain of Responsibility, plugin qua SPI và registry, event bus nội bộ, engine khuyến mãi với Specification và Strategy; cách vận hành, cô lập lỗi và một case study."
topic: design-pattern
subtopic: "Thiết kế & refactoring"
level: expert
readTimeMin: 40
tags: [extensibility, pipeline, chain-of-responsibility, plugin, spi, event-bus, specification, rules-engine, promotion]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-06, q-design-pattern-28, q-design-pattern-29, q-design-pattern-30]
relatedArticles: [refactoring-to-patterns, design-patterns-modern-java, design-patterns-in-spring, chain-of-responsibility-pattern, interpreter-pattern]
---

Một service thành công sẽ bị yêu cầu thay đổi liên tục, và phần lớn thay đổi rơi vào vài chỗ lặp đi lặp lại: thêm một bước kiểm tra, thêm một nhà cung cấp, thêm một việc phải làm sau khi đặt hàng, thêm một loại khuyến mãi. Thiết kế mở rộng được là biến những chỗ đó thành **điểm mở rộng** có hợp đồng rõ ràng, để tính năng mới được **thêm vào** thay vì **sửa vào** lõi. Ở phỏng vấn Senior+ và Lead, đây là dạng câu hỏi thiết kế mở: "thiết kế pipeline xử lý đơn", "thiết kế cơ chế plugin", "thiết kế engine khuyến mãi"; người phỏng vấn chấm cách bạn chọn cơ chế, nêu trade-off và nghĩ tới vận hành.

## 1. Tổng quan: thiết kế mở rộng được là gì và tại sao cần

Mục này trả lời: vì sao lõi của một service trở thành điểm nghẽn, và bốn cơ chế mở rộng trong bài giải quyết những dạng thay đổi nào.

### 1.1 Vấn đề cần giải quyết

Luồng checkout của **ShopNow** do một đội 6 người sở hữu, nhưng năm đội khác đều cần sửa nó:

- Đội chống gian lận muốn thêm bước chấm điểm rủi ro trước khi nhận đơn.
- Đội đối tác tích hợp thêm cổng thanh toán và hãng vận chuyển mỗi quý.
- Đội CRM muốn cộng điểm, gửi thông báo, đồng bộ dữ liệu sau mỗi đơn.
- Đội marketing ra loại khuyến mãi mới gần như mỗi tuần, có đợt cần trong hai ngày.

Mọi yêu cầu đều thành pull request vào `CheckoutService`. Hàng chờ review của đội checkout luôn trên 20 pull request; một lần phát hành gộp thay đổi của bốn đội, lỗi của một đội buộc hoàn tác cả bốn. Loại khuyến mãi "mua X tặng Y" mất ba tuần vì phải sửa code tính giá, test hồi quy toàn bộ và chờ đợt phát hành. Lõi vừa là điểm nghẽn về tổ chức, vừa là nơi mọi rủi ro dồn lại.

### 1.2 Thiết kế mở rộng được là gì

**Thiết kế mở rộng được** là xác định trước những **điểm mở rộng** (extension point): vị trí trong luồng mà hành vi mới có thể được cắm vào qua một **hợp đồng** (interface, sự kiện, hoặc định dạng dữ liệu) mà không sửa code lõi. Lõi quyết định *khi nào* và *theo thứ tự nào* các phần mở rộng chạy; phần mở rộng quyết định *làm gì*.

Hình dung hệ thống điện trong nhà: ổ cắm theo chuẩn là điểm mở rộng, thiết bị nào đúng chuẩn đều cắm được mà không phải đục tường đi lại dây; cầu dao bảo vệ cả nhà khi một thiết bị chập. Phép so sánh nhắc luôn hai điều hay bị quên: phải có **chuẩn ổn định** (hợp đồng), và phải có **cầu dao** (cô lập lỗi). Nó dừng ở chỗ: phần mềm còn cần quản lý **thứ tự** và **phiên bản** của các phần mở rộng.

Bài này bàn bốn cơ chế, mỗi cái cho một dạng thay đổi:

```text
 Dạng thay đổi                           Cơ chế              Pattern nền
 Thêm/bớt BƯỚC trong một luồng           Pipeline            Chain of Responsibility
 Thêm NHÀ CUNG CẤP cho một khả năng      Plugin + registry   Strategy, Abstract Factory, Adapter
 Thêm VIỆC PHẢN ỨNG sau một sự kiện      Event bus nội bộ    Observer
 Thêm LUẬT nghiệp vụ do người vận hành   Rules engine        Specification, Composite, Strategy
```

### 1.3 Dùng để làm gì

- **Pipeline**: kiểm tra và làm giàu đơn hàng trước khi nhận, xử lý webhook, import dữ liệu nhiều bước. Trong framework: servlet filter, `SecurityFilterChain`.
- **Plugin**: cổng thanh toán, hãng vận chuyển, kênh thông báo, nhà cung cấp hoá đơn điện tử. Trong JDK: driver JDBC được nạp qua `ServiceLoader`.
- **Event bus nội bộ**: cộng điểm, gửi thông báo, ghi kiểm toán, cập nhật bảng thống kê sau khi đơn được tạo.
- **Rules engine**: khuyến mãi, phí vận chuyển theo vùng, luật chống gian lận, điều kiện hiển thị sản phẩm.

### 1.4 Vì sao chọn (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Sửa thẳng vào lõi | Đơn giản, luồng rõ ràng | Lõi thành điểm nghẽn, phát hành dính chùm | Thay đổi hiếm, một đội sở hữu |
| **Điểm mở rộng trong service** | Thêm tính năng không sửa lõi, test riêng, tắt riêng | Gián tiếp hơn; cần hợp đồng, thứ tự, quan sát | Cùng một dạng thay đổi lặp lại nhiều lần |
| Tách thành service riêng | Triển khai và mở rộng tải độc lập, cô lập mạnh | Mạng, nhất quán dữ liệu, vận hành phức tạp | Đội riêng, tải riêng, code không tin cậy |

**Khi nào không nên:**

- Chưa có **bằng chứng** thay đổi lặp lại: một điểm mở rộng không ai dùng là chi phí thuần (xem [Refactor bằng pattern](refactoring-to-patterns)). Mở điểm mở rộng khi yêu cầu cùng dạng xuất hiện lần thứ ba.
- Phần mở rộng cần **giao dịch chung và kết quả ngay** với lõi theo cách phức tạp: gọi trực tiếp rõ ràng hơn.
- Luật thay đổi vài lần mỗi năm: viết bằng code, đừng xây rules engine.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Refactor bằng pattern](refactoring-to-patterns), [Design pattern trong JDK và Spring](design-patterns-in-spring), [Chain of Responsibility](chain-of-responsibility-pattern), [Interpreter](interpreter-pattern).

- **Mục 2**: thuật ngữ (extension point, SPI, registry, Specification, blast radius...).
- **Mục 3**: cách tìm điểm mở rộng và cơ chế của bốn kỹ thuật.
- **Mục 4**: cài đặt pipeline checkout, registry plugin, sự kiện, engine khuyến mãi.
- **Mục 5–6**: bẫy và bảng chọn cơ chế.
- **Mục 7**: vận hành: quan sát theo từng phần mở rộng, công tắc ngắt, kiểm tra cấu hình, case study.
- **Mục 8**: trả lời câu hỏi thiết kế mở.

Đọc xong, bạn chọn được cơ chế mở rộng cho một yêu cầu cụ thể, thiết kế hợp đồng và thứ tự, và nêu được cách vận hành nó an toàn.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom thuật ngữ của bốn cơ chế.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Extension point** | Vị trí trong luồng cho phép cắm hành vi mới qua hợp đồng | Danh sách bước kiểm tra trước khi nhận đơn |
| **Contract** | Interface, sự kiện hoặc định dạng dữ liệu mà hai bên cam kết | `CheckoutStep`, `OrderPlaced`, JSON khuyến mãi |
| **Pipeline** | Chuỗi bước xử lý một ngữ cảnh theo thứ tự | Kiểm tra giỏ → hạn mức → gian lận |
| **Context** | Object mang dữ liệu đi qua các bước | `CheckoutContext` |
| **SPI** | Service Provider Interface: interface do lõi định nghĩa để bên khác cài đặt | `PaymentGateway` trong module `payment-spi` |
| **Plugin** | Gói code cài đặt SPI, thêm vào mà không sửa lõi | `plugin-momo` |
| **Registry** | Nơi lõi tra phần mở rộng theo key | `GatewayRegistry.get("momo")` |
| **Event bus nội bộ** | Cơ chế phát và nghe sự kiện trong một process | `ApplicationEventPublisher` |
| **Specification** | Object biểu diễn một điều kiện, kết hợp được bằng and/or/not | "VIP và đơn từ 500.000" |
| **Rule** | Điều kiện + hành động, lưu dưới dạng dữ liệu | Một khuyến mãi |
| **Kill switch** | Công tắc tắt một phần mở rộng lúc chạy | Tắt plugin hoặc khuyến mãi đang lỗi |
| **Blast radius** | Phạm vi ảnh hưởng khi một phần hỏng | Plugin treo làm treo cả checkout hay chỉ một cổng? |

**Mô hình tư duy:** chia hệ thống thành **lõi ổn định** và **rìa hay đổi**. Lõi sở hữu luồng, giao dịch và các bất biến (không bán quá tồn kho, tổng tiền không âm). Rìa cung cấp biến thể. Mũi tên phụ thuộc luôn chỉ từ rìa vào hợp đồng của lõi, không bao giờ ngược lại.

```text
              +------------------- LÕI (ổn định) -------------------+
 request ---> | pipeline: [bước 1] [bước 2] ... -> tính giá -> lưu  | --- event --->  listener
              |              ^            ^           ^             |                 (rìa)
              +--------------|------------|-----------|-------------+
                        bước của      plugin      luật khuyến mãi
                        đội khác     (registry)    (dữ liệu)
```

## 3. Cơ chế hoạt động

Mục này bắt đầu từ câu hỏi khó nhất, mở ở đâu, rồi đi qua cơ chế của từng kỹ thuật.

### 3.1 Tìm điểm mở rộng: phân tích trục thay đổi

Điểm mở rộng đặt sai chỗ tệ hơn không có. Quy trình tìm:

1. **Lấy dữ liệu thay đổi thật**: 6–12 tháng lịch sử commit và backlog của vùng code. Nhóm các thay đổi theo dạng ("thêm bước kiểm tra", "thêm cổng", "thêm loại khuyến mãi").
2. **Chọn dạng lặp lại từ ba lần trở lên**. Dạng xuất hiện một lần không đáng mở.
3. **Xác định ai thay đổi**: lập trình viên đội khác (pipeline, plugin, event) hay người vận hành không viết code (rules dạng dữ liệu).
4. **Xác định quan hệ với lõi**: phần mở rộng có được *chặn* luồng không (bước pipeline), có *trả kết quả* cho lõi không (plugin), hay chỉ *phản ứng* (event)?
5. **Viết hợp đồng nhỏ nhất** đủ cho ba ví dụ thật, và ghi rõ lõi cam kết gì (thứ tự, giao dịch, timeout).

### 3.2 Pipeline

Pipeline là Chain of Responsibility với danh sách bước tường minh. Có hai kiểu điều phối:

```text
 Kiểu vòng lặp (linear)                 Kiểu bọc (around, như servlet filter)
 for step in steps:                     step.handle(ctx, chain):
   r = step.apply(ctx)                    việc TRƯỚC
   if r.rejected: return r                result = chain.proceed(ctx)   // các bước sau
 return accepted                          việc SAU (thấy kết quả, bắt lỗi)
                                          return result
 + đơn giản, đo từng bước chính xác     + bước có thể bọc các bước sau (transaction, retry,
 - bước không can thiệp được               đo tổng thời gian, dọn dẹp)
   vào kết quả của bước sau             - khó hơn; quên gọi proceed là đứt chuỗi
```

Bốn quyết định thiết kế của một pipeline:

1. **Thứ tự** do ai định: annotation `@Order` trên từng bước (phân tán, dễ đụng nhau) hay một danh sách khai báo ở lõi (tập trung, đọc một chỗ). Với luồng quan trọng, thứ tự nên nằm ở lõi.
2. **Context**: bất biến (mỗi bước trả về context mới) an toàn nhất; nếu mutable thì quy định rõ bước nào được ghi trường nào.
3. **Dừng sớm**: bước trả về kết quả "từ chối kèm lý do" thay vì ném exception cho trường hợp nghiệp vụ; exception dành cho lỗi kỹ thuật.
4. **Lỗi của bước tuỳ chọn**: bước chấm điểm gian lận hết thời gian chờ thì chặn đơn (fail-closed) hay cho qua (fail-open)? Đây là quyết định nghiệp vụ phải ghi vào hợp đồng của từng bước.

So với cơ chế có sẵn của Spring: servlet `Filter` và `SecurityFilterChain` chạy trước `DispatcherServlet`, hợp cho việc cấp HTTP (xác thực, CORS, log); `HandlerInterceptor` biết handler đích; AOP chặn theo method. Pipeline nghiệp vụ tự viết dành cho các bước **thuộc về use case**, cần test và sắp xếp độc lập với tầng web.

### 3.3 Plugin: SPI, phát hiện, registry

```text
 payment-spi (hợp đồng)      core                        plugin-momo
 PaymentGateway        <---- GatewayRegistry             MomoGateway implements PaymentGateway
 PaymentRequest/Result       tra theo id, bọc cô lập     META-INF/services/...PaymentGateway
 PluginDescriptor                                         hoặc @AutoConfiguration
        ^                                                        |
        +-------------------- phụ thuộc -------------------------+
```

1. **Module SPI** chỉ chứa interface và kiểu dữ liệu; thay đổi chậm và tương thích ngược. Lõi và plugin cùng phụ thuộc vào nó; plugin không phụ thuộc lõi.
2. **Phát hiện**: `ServiceLoader` đọc file `META-INF/services/<tên đầy đủ của interface>` trong mỗi jar (hoặc khai báo `provides ... with` trong module Java 9+). Trong Spring Boot, plugin là một jar có lớp `@AutoConfiguration` đăng ký trong `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`; lõi inject `List<PaymentGateway>`.
3. **Registry** dựng bảng tra theo id nghiệp vụ, từ chối id trùng và plugin không tương thích phiên bản SPI.
4. **Cô lập**: mỗi lời gọi vào plugin đi qua một lớp bọc có timeout, bắt exception và circuit breaker, để một plugin hỏng không kéo sập luồng chung.
5. **Phiên bản hợp đồng**: thêm khả năng mới bằng method `default` hoặc interface tuỳ chọn; thay đổi phá vỡ tăng major version và registry từ chối plugin cũ một cách tường minh.

Nạp và gỡ plugin **lúc chạy** không khởi động lại đòi hỏi class loader riêng cho từng plugin (để gỡ được class và tránh xung đột thư viện); đó là bài toán của các framework chuyên dụng như PF4J hoặc OSGi. Phần lớn backend chỉ cần plugin lúc build: thêm một dependency, phát hành lại.

Plugin chạy trong cùng JVM có toàn quyền của process. Cơ chế này chỉ dành cho code **tin cậy**; code của bên thứ ba không kiểm soát được phải chạy ở process riêng sau một API.

### 3.4 Event bus nội bộ

Lõi phát một sự kiện mô tả điều **đã xảy ra** (`OrderPlaced`); các module khác đăng ký nghe. Lõi không biết ai nghe. Ba mức đảm bảo, chọn theo từng listener:

| Mức | Cách làm trong Spring | Đảm bảo | Dùng cho |
|---|---|---|---|
| Cùng transaction | `@EventListener` | Cùng thành công hoặc cùng rollback | Cập nhật dữ liệu phải nhất quán ngay trong cùng database |
| Sau commit, trong bộ nhớ | `@TransactionalEventListener` (+ `@Async`) | Không ảnh hưởng đơn; **có thể mất** nếu process tắt | Thông báo, cache, thống kê gần đúng |
| Bền vững | Ghi outbox cùng transaction, tiến trình khác gửi đi | Ít nhất một lần, có thử lại | Tích hợp không được mất, giao tiếp ra service khác |

Sự kiện là **hợp đồng**: tên ở thì quá khứ nghiệp vụ, payload đủ dùng và ổn định, chỉ thêm trường chứ không đổi nghĩa trường cũ. Trong modular monolith, Spring Modulith cung cấp một sổ ghi các sự kiện đã phát để phát lại những sự kiện mà listener chưa xử lý xong, nằm giữa mức hai và mức ba. Cơ chế chi tiết của event trong Spring đã có ở bài [Design pattern trong JDK và Spring](design-patterns-in-spring).

### 3.5 Rules engine: luật là dữ liệu

Khi người thay đổi luật không phải lập trình viên và tần suất là hằng tuần, luật phải rời khỏi code. Mô hình tối thiểu gồm ba phần:

```text
 Promotion = ĐIỀU KIỆN            + PHẦN THƯỞNG           + SIÊU DỮ LIỆU ÁP DỤNG
             Specification (cây)    Reward (Strategy)       priority, exclusiveGroup,
             And / Or / Not         PercentOff, AmountOff,   thời hạn, version
             MinTotal, InCategory   FreeShipping, Gift
```

1. **Điều kiện** là cây Specification: lá là điều kiện nguyên tố có tham số (`MinTotal(500000)`), nút là `And`, `Or`, `Not`. Đây là Composite; cây được dựng từ JSON do công cụ quản trị lưu.
2. **Phần thưởng** là Strategy: nhận giỏ hàng và tổng hiện tại, trả về số tiền giảm.
3. **Bộ áp dụng** là một pipeline nhỏ: lọc luật còn hiệu lực và thoả điều kiện, sắp theo ưu tiên, giải quyết xung đột (nhóm loại trừ), áp lần lượt, chặn bằng **trần giảm giá toàn cục**.
4. Kết quả gồm cả **lời giải thích**: luật nào được áp, luật nào bị bỏ và vì sao.

Tập loại điều kiện và phần thưởng vẫn là code (thêm loại mới cần lập trình viên), nhưng **tổ hợp** chúng thành khuyến mãi cụ thể là dữ liệu. Ranh giới này giữ cho engine nhỏ, type-safe và test được.

### 3.6 Cái giá của mỗi điểm mở rộng

Mỗi điểm mở rộng (interface SPI, sự kiện công khai, ngôn ngữ luật) là một **API phải giữ ổn định** lâu hơn hầu hết code xung quanh nó. Chi phí đến từ năm nguồn:

1. **Tương thích ngược**: đổi chữ ký một method trong SPI làm hỏng mọi plugin; đổi nghĩa một trường trong sự kiện làm sai mọi listener mà không có lỗi biên dịch nào báo.
2. **Gián tiếp**: người đọc luồng checkout phải nhảy qua registry, pipeline, danh sách bước được cấu hình để biết thứ gì thật sự chạy. Gỡ lỗi cần thêm công cụ (log từng bước, mục 4.1).
3. **Tổ hợp kiểm thử**: N plugin và M cấu hình cho N × M tổ hợp; không thể test hết, nên cần hợp đồng rõ và test hợp đồng (mục 4.5).
4. **Hiệu năng**: mỗi tầng bọc (cô lập, timeout, metric) thêm chi phí; với điểm mở rộng gọi trong vòng lặp nóng, chi phí này đáng đo.
5. **Bảo mật**: mỗi cách đưa logic từ bên ngoài vào (luật, script, plugin) là một bề mặt tấn công (bài Interpreter, mục an toàn).

Câu hỏi trước khi mở một điểm mở rộng: **ai** sẽ mở rộng (đội khác, đối tác, bộ phận kinh doanh)? **Bao lâu một lần**? Nhu cầu đó có giải được bằng **cấu hình** (bật tắt, tham số) thay vì code mới không? Chưa có ít nhất hai cài đặt thật (hoặc một cài đặt thật và một nhu cầu cụ thể sắp tới), một interface nội bộ thông thường là đủ; nâng nó thành SPI công khai khi có người thứ hai thật sự cần.

### 3.7 Khi nhiều phần mở rộng cùng tác động một chỗ

Pipeline, plugin và luật hiếm khi đứng một mình: ba chương trình khuyến mãi cùng khớp một giỏ hàng, hai plugin cùng muốn sửa phí vận chuyển. Ngữ nghĩa khi kết hợp phải được **định nghĩa tường minh**, nếu không nó được quyết định ngẫu nhiên bởi thứ tự nạp:

| Ngữ nghĩa | Quy tắc | Ví dụ |
|---|---|---|
| **Người đầu tiên thắng** | Theo độ ưu tiên, phần mở rộng đầu tiên trả kết quả thì dừng | Chọn cổng thanh toán cho một phương thức |
| **Tất cả cùng áp dụng** | Mọi phần mở rộng chạy, kết quả cộng dồn theo thứ tự | Nhiều bước làm giàu dữ liệu đơn hàng |
| **Quyền phủ quyết** | Mọi phần mở rộng phải đồng ý, một bên từ chối là dừng | Kiểm tra gian lận, kiểm tra hạn mức |
| **Chọn tốt nhất** | Đánh giá tất cả, chọn một theo tiêu chí | Chọn khuyến mãi có lợi nhất cho khách |
| **Nhóm loại trừ** | Trong mỗi nhóm chỉ một phần tử được áp dụng, giữa các nhóm thì cộng dồn | Một mã giảm giá đơn hàng + một mã miễn phí ship |

Ba quy tắc thực tế đi kèm: luôn có **giới hạn tổng** (khuyến mãi cộng dồn không vượt 50% giá trị đơn) để tổ hợp ngoài dự kiến không gây thiệt hại; **độ ưu tiên** là dữ liệu cấu hình được và hiển thị được, không phải thứ tự đăng ký bean; và kết quả cuối ghi lại **phần mở rộng nào đã tác động** (để trả lời "vì sao đơn này được giảm 300.000").

## 4. Sử dụng trong thực tế

Mục này cài đặt bốn cơ chế cho checkout của ShopNow. Code rút gọn phần constructor và import.

### 4.1 Pipeline checkout có quan sát từng bước

Hợp đồng của một bước và kết quả của nó. Để ý `failOpen()`: mỗi bước tự khai báo hành vi khi gặp lỗi kỹ thuật.

```java
public interface CheckoutStep {
    String name();                                   // dùng cho metric và log
    StepResult apply(CheckoutContext ctx);
    default boolean failOpen() { return false; }     // lỗi kỹ thuật: mặc định chặn đơn
}

public sealed interface StepResult {
    record Continue(CheckoutContext ctx) implements StepResult {}      // context mới, bất biến
    record Reject(String code, String message) implements StepResult {}
}
```

Bộ điều phối kiểu vòng lặp, thứ tự khai báo tại lõi. Để ý mỗi bước được đo và gắn tag riêng.

```java
@Service
public class CheckoutPipeline {
    private final List<CheckoutStep> steps;          // thứ tự do CheckoutPipelineConfig quyết định
    private final MeterRegistry registry;

    public StepResult run(CheckoutContext ctx) {
        for (CheckoutStep step : steps) {
            Timer.Sample sample = Timer.start(registry);
            String outcome = "continue";
            try {
                StepResult r = step.apply(ctx);
                if (r instanceof StepResult.Reject) { outcome = "reject"; return r; }
                ctx = ((StepResult.Continue) r).ctx();
            } catch (RuntimeException e) {
                outcome = step.failOpen() ? "error_skipped" : "error_blocked";
                log.error("Bước {} lỗi, failOpen={}", step.name(), step.failOpen(), e);
                if (!step.failOpen()) return new StepResult.Reject("STEP_ERROR", "Không xử lý được đơn, vui lòng thử lại");
            } finally {
                sample.stop(registry.timer("checkout.step", "step", step.name(), "outcome", outcome));
            }
        }
        return new StepResult.Continue(ctx);
    }
}
```

Sơ đồ động dưới đây theo một đơn bị từ chối ở bước kiểm tra hạn mức:

```flow
title: Pipeline checkout: một bước từ chối thì các bước sau không chạy
actors: CheckoutPipeline, NonEmptyCartStep, PurchaseLimitStep, FraudScoreStep
CheckoutPipeline -> NonEmptyCartStep: apply(ctx)
NonEmptyCartStep --> CheckoutPipeline: Continue | Bước rẻ chạy trước; pipeline ghi timer checkout.step cho từng bước.
CheckoutPipeline -> PurchaseLimitStep: apply(ctx)
PurchaseLimitStep --> CheckoutPipeline: Reject(LIMIT) | Khách đã vượt hạn mức mua trong ngày.
note FraudScoreStep: không được gọi
CheckoutPipeline -> CheckoutPipeline: trả Reject cho nơi gọi | Dừng sớm: bước chấm điểm gian lận (gọi dịch vụ ngoài, tốn tiền) không chạy.
```

Thứ tự nằm trong một lớp cấu hình duy nhất, đọc từ trên xuống:

```java
@Configuration
class CheckoutPipelineConfig {
    @Bean
    List<CheckoutStep> checkoutSteps(NonEmptyCartStep cart, BlockedCustomerStep blocked,
                                     PurchaseLimitStep limit, StockStep stock, FraudScoreStep fraud) {
        return List.of(cart, blocked, limit, stock, fraud);   // rẻ trước, đắt (gọi dịch vụ ngoài) sau
    }
}
```

Đội chống gian lận sở hữu `FraudScoreStep` trong module của họ; đội checkout chỉ thêm một dòng vào danh sách. Metric `checkout.step` cho biết ngay bước nào chậm, bước nào từ chối nhiều. Khi một bước cần bọc các bước sau (ví dụ mở một khoá theo khách hàng cho toàn bộ phần còn lại), chuyển sang kiểu bọc: bước nhận thêm tham số `chain` và gọi `chain.proceed(ctx)` ở giữa.

### 4.2 Registry plugin có kiểm tra phiên bản và cô lập lỗi

Registry nạp plugin qua `ServiceLoader`. Để ý ba kiểm tra: phiên bản SPI, id trùng, và danh sách plugin bị tắt.

```java
public final class GatewayRegistry {
    private static final int SPI_MAJOR = 2;
    private final Map<String, PaymentGateway> gateways = new HashMap<>();

    public GatewayRegistry(Set<String> disabledIds, GatewayGuard guard) {
        for (PaymentGateway g : ServiceLoader.load(PaymentGateway.class)) {
            PluginDescriptor d = g.descriptor();
            if (d.spiMajor() != SPI_MAJOR) {
                log.error("Bỏ qua plugin {}: SPI v{} (lõi cần v{})", d.id(), d.spiMajor(), SPI_MAJOR);
                continue;
            }
            if (disabledIds.contains(d.id())) { log.warn("Plugin {} đang bị tắt bằng cấu hình", d.id()); continue; }
            if (gateways.putIfAbsent(d.id(), guard.wrap(d.id(), g)) != null) {
                throw new IllegalStateException("Hai plugin cùng id: " + d.id());
            }
        }
        log.info("Đã nạp cổng thanh toán: {}", gateways.keySet());
    }

    public PaymentGateway get(String id) {
        PaymentGateway g = gateways.get(id);
        if (g == null) throw new UnknownGatewayException(id);
        return g;
    }
}
```

`GatewayGuard.wrap` là một Decorator: bọc mọi lời gọi vào plugin bằng giới hạn thời gian, circuit breaker và metric gắn `pluginId`. Ví dụ dưới dùng Resilience4j; để ý exception lạ của plugin được đổi thành exception của lõi.

```java
public PaymentGateway wrap(String pluginId, PaymentGateway plugin) {
    CircuitBreaker breaker = breakers.circuitBreaker("gateway-" + pluginId);
    TimeLimiter limiter = TimeLimiter.of(Duration.ofSeconds(8));
    return new PaymentGateway() {
        public PluginDescriptor descriptor() { return plugin.descriptor(); }
        public PaymentResult charge(PaymentRequest req) {
            Supplier<CompletableFuture<PaymentResult>> call =
                () -> CompletableFuture.supplyAsync(() -> plugin.charge(req), pluginExecutor);
            try {
                return breaker.executeCallable(() -> limiter.executeFutureSupplier(call));
            } catch (Exception e) {                               // timeout, breaker mở, lỗi của plugin
                throw new PaymentUnavailableException(pluginId, e);
            }
        }
    };
}
```

Sơ đồ động dưới đây cho thấy lớp bọc xử lý một plugin bị treo:

```flow
title: Plugin treo: lớp bọc cô lập lỗi
actors: Checkout, GatewayGuard, Plugin Momo
Checkout -> GatewayGuard: charge(request)
GatewayGuard -> Plugin Momo: charge(request) | Chạy trên executor riêng, giới hạn 8 giây.
note Plugin Momo: treo, không trả lời
GatewayGuard -> GatewayGuard: hết 8 giây: TimeLimiter cắt | Circuit breaker ghi nhận một lần thất bại.
GatewayGuard -x Checkout: PaymentUnavailableException | Checkout nhận exception của lõi và có thể mời khách chọn cổng khác.
Checkout -> GatewayGuard: charge(request) của khách khác
GatewayGuard -x Checkout: từ chối ngay vì breaker đang mở | Sau nhiều lần thất bại, breaker mở: không gọi plugin nữa, không giữ thread.
```

Một cổng thanh toán treo giờ chỉ làm cổng đó báo "tạm thời không dùng được" sau 8 giây, rồi circuit breaker ngắt hẳn; khách vẫn chọn được cổng khác. Lưu ý với thao tác trừ tiền: hết thời gian chờ **không** có nghĩa là giao dịch thất bại; kết quả phải là "chưa rõ" và được đối soát, và lời gọi lại cần idempotency key.

### 4.3 Sự kiện: lõi không biết ai đang nghe

Lõi chỉ phát sự kiện; mỗi module chọn mức đảm bảo cho listener của mình.

```java
public record OrderPlaced(long orderId, long customerId, long total, Instant placedAt) {}

@Component
class LoyaltyListener {                       // sau commit, chấp nhận mất, có đối soát hằng đêm
    @Async("crmExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void on(OrderPlaced e) { loyalty.addPoints(e.customerId(), e.total() / 10_000); }
}

@Component
class WarehouseOutboxListener {               // không được mất: ghi outbox trong CÙNG transaction
    @EventListener
    void on(OrderPlaced e) { outbox.save(OutboxMessage.of("warehouse.order-placed", e)); }
}
```

Luồng của sự kiện gửi sang kho, từ lúc đặt hàng tới lúc kho nhận được:

```flow
title: Sự kiện không được mất: outbox trong cùng transaction
actors: placeOrder(), Database, Outbox relay, Hệ thống kho
placeOrder() -> Database: INSERT orders
placeOrder() -> Database: INSERT outbox: warehouse.order-placed | WarehouseOutboxListener ghi sự kiện vào bảng outbox, cùng transaction với đơn.
placeOrder() -> Database: COMMIT | Đơn và sự kiện cùng được lưu, hoặc cùng không.
Outbox relay -> Database: đọc dòng outbox chưa gửi | Tiến trình riêng, chạy định kỳ.
Outbox relay -> Hệ thống kho: gửi order-placed
Hệ thống kho -x Outbox relay: timeout | Gửi lỗi: dòng outbox vẫn còn đó.
Outbox relay -> Hệ thống kho: gửi lại order-placed | Thử lại tới khi thành công; phía nhận phải xử lý được tin trùng (idempotent).
Hệ thống kho --> Outbox relay: 200 OK
Outbox relay -> Database: đánh dấu đã gửi
```

Listener thứ hai chạy đồng bộ trong transaction của đơn hàng, nhưng việc nó làm chỉ là một lệnh `INSERT` vào bảng outbox cùng database: nhanh, và cùng commit hoặc cùng rollback với đơn. Việc gửi sang kho do tiến trình đọc outbox đảm nhận, có thử lại.

### 4.4 Engine khuyến mãi: điều kiện, phần thưởng, bộ áp dụng

Điều kiện là cây Specification bằng sealed interface và record. Để ý cây này ánh xạ một-một với JSON do công cụ quản trị lưu.

```java
public sealed interface Spec permits Spec.MinTotal, Spec.InCategory, Spec.CustomerTier,
                                     Spec.And, Spec.Or, Spec.Not {
    boolean test(Cart cart);

    record MinTotal(long amount) implements Spec { public boolean test(Cart c) { return c.total() >= amount; } }
    record InCategory(String category) implements Spec { public boolean test(Cart c) { return c.hasCategory(category); } }
    record CustomerTier(String tier) implements Spec { public boolean test(Cart c) { return c.customerTier().equals(tier); } }
    record And(List<Spec> parts) implements Spec { public boolean test(Cart c) { return parts.stream().allMatch(p -> p.test(c)); } }
    record Or(List<Spec> parts) implements Spec { public boolean test(Cart c) { return parts.stream().anyMatch(p -> p.test(c)); } }
    record Not(Spec inner) implements Spec { public boolean test(Cart c) { return !inner.test(c); } }
}

public interface Reward { long discount(Cart cart, long currentTotal); }
public record PercentOff(int percent) implements Reward {
    public long discount(Cart cart, long currentTotal) { return currentTotal * percent / 100; }
}

public record Promotion(String id, int version, int priority, String exclusiveGroup, Spec condition, Reward reward) {}
```

Bộ áp dụng giải quyết thứ tự, loại trừ và trần giảm. Để ý `floor`: dù cấu hình sai thế nào, tổng không xuống dưới mức sàn.

```java
public PricingResult apply(Cart cart, List<Promotion> active) {
    long total = cart.total();
    long floor = cart.total() * (100 - maxTotalDiscountPercent) / 100;   // trần giảm toàn cục, ví dụ 60%
    Set<String> usedGroups = new HashSet<>();
    List<Applied> applied = new ArrayList<>();
    List<Skipped> skipped = new ArrayList<>();

    List<Promotion> ordered = active.stream()
        .sorted(Comparator.comparingInt(Promotion::priority).reversed().thenComparing(Promotion::id)).toList();
    for (Promotion p : ordered) {
        if (!p.condition().test(cart)) { skipped.add(new Skipped(p.id(), "Không đủ điều kiện")); continue; }
        if (p.exclusiveGroup() != null && !usedGroups.add(p.exclusiveGroup())) {
            skipped.add(new Skipped(p.id(), "Đã áp khuyến mãi khác cùng nhóm")); continue;
        }
        long amount = Math.min(p.reward().discount(cart, total), total - floor);
        if (amount <= 0) { skipped.add(new Skipped(p.id(), "Đã chạm trần giảm giá")); continue; }
        total -= amount;
        applied.add(new Applied(p.id(), p.version(), amount));
    }
    return new PricingResult(total, applied, skipped);
}
```

`thenComparing(Promotion::id)` làm thứ tự **xác định** khi hai khuyến mãi cùng ưu tiên: cùng một giỏ hàng luôn cho cùng kết quả. `PricingResult` mang cả danh sách đã áp (kèm `version`, lưu vào đơn hàng) và danh sách bị bỏ kèm lý do, để chăm sóc khách hàng trả lời được "vì sao tôi không được giảm". Loại khuyến mãi "mua X tặng Y" giờ là một `Reward` mới cộng với dữ liệu, không chạm vào lõi tính giá.

### 4.5 Bộ test hợp đồng cho người viết plugin

Mỗi plugin cổng thanh toán do một đội khác nhau viết. Lõi cung cấp kèm module SPI một **lớp test trừu tượng** mô tả hợp đồng; người viết plugin chỉ cần kế thừa và cung cấp instance của mình (một bộ kiểm tra tương thích thu nhỏ):

```java
// Trong module payment-spi-tck, phát hành cùng phiên bản với SPI
public abstract class PaymentGatewayContractTest {

    protected abstract PaymentGateway gateway();                  // plugin cung cấp, cấu hình sandbox
    protected abstract PaymentRequest approvedRequest();          // dữ liệu mà sandbox chắc chắn duyệt

    @Test
    void descriptorIsValid() {
        PluginDescriptor d = gateway().descriptor();
        assertThat(d.id()).matches("[a-z0-9-]{2,32}");
        assertThat(d.spiMajor()).isEqualTo(2);
    }

    @Test
    void sameIdempotencyKeyDoesNotChargeTwice() {
        PaymentRequest req = approvedRequest();
        PaymentResult first = gateway().charge(req);
        PaymentResult second = gateway().charge(req);              // gửi lại cùng mã idempotency
        assertThat(second).isEqualTo(first);
    }

    @Test
    void timeoutsBecomeUnavailableNotGenericErrors() {
        assertThatThrownBy(() -> gateway().charge(requestThatTimesOut()))
                .isInstanceOf(GatewayUnavailableException.class);   // kiểu lỗi lõi dựa vào để thử lại
    }

    protected PaymentRequest requestThatTimesOut() { return approvedRequest().withTimeoutHint(); }
}

// Trong plugin-momo
class MomoGatewayContractTest extends PaymentGatewayContractTest {
    protected PaymentGateway gateway() { return new MomoGateway(MomoTestConfig.sandbox()); }
    protected PaymentRequest approvedRequest() { return MomoTestData.approved(); }
}
```

Các điểm quyết định:

1. **Hợp đồng là code chạy được**, không chỉ là tài liệu: những gì lõi giả định về plugin (idempotency, kiểu exception, định dạng id) được kiểm tra trên **mọi** plugin.
2. **Phát hành cùng phiên bản SPI**: SPI v2 đi kèm bộ test v2; plugin nâng lên SPI v3 phải qua bộ test v3.
3. **Lõi chạy lại bộ test** cho mọi plugin trong pipeline tích hợp trước khi nâng phiên bản plugin trên production.

### 4.6 Mở rộng ngoài tiến trình bằng webhook có chữ ký

Đối tác bán hàng muốn chạy logic riêng khi có đơn mới (đồng bộ sang hệ thống kho của họ). Code của họ không thể chạy trong JVM của ShopNow (mục 3.3: plugin trong process chỉ dành cho code tin cậy). Cách mở rộng là gửi sự kiện tới URL của họ, có chữ ký để họ xác thực:

```java
@Component
class PartnerWebhookSender {
    private final RestClient http;                     // cấu hình connect/read timeout ngắn (2 s / 5 s)
    private final WebhookSubscriptionRepository subs;

    void deliver(WebhookDelivery d) {                  // chạy từ outbox, có thử lại với backoff
        WebhookSubscription sub = subs.get(d.subscriptionId());
        String body = d.payloadJson();
        long ts = Instant.now().getEpochSecond();
        String signature = hmacSha256Hex(sub.secret(), ts + "." + body);   // ký cả thời điểm để chống phát lại

        http.post().uri(sub.url())
            .header("X-ShopNow-Event", d.eventType())
            .header("X-ShopNow-Delivery", d.id().toString())               // khoá idempotency cho bên nhận
            .header("X-ShopNow-Signature", "t=" + ts + ",v1=" + signature)
            .contentType(MediaType.APPLICATION_JSON)
            .body(body)
            .retrieve()
            .toBodilessEntity();                        // lỗi 4xx/5xx ném exception: outbox lên lịch thử lại
    }
}
```

Các điểm quyết định:

1. **Gửi từ outbox** (bài `@Transactional`, mục outbox): sự kiện được ghi cùng transaction với đơn, gửi bất đồng bộ, thử lại khi đối tác lỗi, không bao giờ làm chậm hay hỏng việc đặt hàng.
2. **Chữ ký HMAC trên cả thời điểm và nội dung**: bên nhận kiểm tra chữ ký và từ chối request cũ hơn vài phút, chặn giả mạo và phát lại.
3. **Mã giao nhận cố định** qua các lần thử lại để bên nhận xử lý idempotent; ShopNow cam kết "ít nhất một lần", không phải "đúng một lần".
4. **Giới hạn thử lại và tự tắt**: sau N lần thất bại liên tiếp trong nhiều giờ, tạm ngừng đăng ký đó và báo cho đối tác, để một endpoint chết không làm hàng đợi phình mãi.

### 4.7 Theo dõi sức khoẻ của từng phần mở rộng

Hệ thống nhiều điểm mở rộng cần trả lời nhanh câu hỏi "phần mở rộng nào đang gây chậm hoặc lỗi". Gắn cùng một bộ tag cho mọi metric phát ra từ lớp bọc cô lập (mục 4.2), pipeline (mục 4.1) và webhook (mục 4.6):

```java
Timer.builder("extension.call")
     .tag("kind", "payment-gateway")              // loại điểm mở rộng: payment-gateway, checkout-step, webhook
     .tag("id", descriptor.id())                  // tập id hữu hạn, do lõi kiểm soát
     .tag("outcome", outcome)                     // success, error, timeout, circuit-open
     .register(registry)
     .record(elapsed);
```

Dashboard tương ứng có ba bảng: p99 thời gian theo `kind` và `id`, tỉ lệ `outcome` khác `success` theo `id`, và số lần circuit breaker mở. Cảnh báo theo `id` giúp chuyển đúng sự cố cho đúng đội sở hữu phần mở rộng đó (ghi trong `PluginDescriptor` một trường `owner`), thay vì đội lõi nhận mọi cảnh báo.

Hai quy tắc giữ hệ thống giám sát dùng được: tag `id` chỉ lấy từ danh sách đã đăng ký (không bao giờ từ dữ liệu đối tác gửi lên, tránh bùng nổ số chuỗi metric), và mỗi phần mở rộng bị tắt bằng cấu hình (mục 4.2) vẫn xuất một metric trạng thái bằng 0 để dashboard cho thấy nó đang tắt chứ không phải "mất tích". Kiểm chứng định kỳ bằng một bài diễn tập: cố ý làm chậm sandbox của một plugin trên staging và xác nhận cảnh báo tới đúng đội trong vài phút.

## 5. Bẫy thường gặp và sự cố

Mỗi cơ chế mở rộng đổi một rủi ro tập trung ở lõi lấy những rủi ro phân tán; các bẫy dưới đây là mặt trái đó.

### 5.1 Thứ tự ngầm giữa các bước

- **Triệu chứng:** thêm một bước mới, một bước cũ bắt đầu lỗi `NullPointerException` vì trường trong context chưa được điền; hoặc bước chấm điểm gian lận (tốn tiền mỗi lần gọi) chạy cho cả giỏ hàng rỗng.
- **Nguyên nhân:** thứ tự phân tán qua `@Order` ở nhiều module; bước này ngầm dựa vào dữ liệu do bước kia ghi.
- **Cách phát hiện:** test khẳng định danh sách thứ tự; context có trường `null` ở nửa đầu pipeline.
- **Cách sửa:** thứ tự khai báo tại một chỗ ở lõi; context bất biến với kiểu khác nhau theo giai đoạn (bước sau nhận kiểu đã có đủ dữ liệu) hoặc mỗi bước khai báo dữ liệu nó cần.

### 5.2 Phần mở rộng phá bất biến của lõi

- **Triệu chứng:** một plugin trả về `PaymentResult.success` với số tiền khác số yêu cầu; một bước pipeline sửa giá trong context.
- **Nguyên nhân:** lõi tin tuyệt đối vào kết quả của phần mở rộng.
- **Cách phát hiện:** đối soát; kiểm tra kết quả ở ranh giới.
- **Cách sửa:** lõi **kiểm tra lại** bất biến sau mỗi lời gọi ra rìa (số tiền khớp, tổng không âm, tồn kho không âm). Hợp đồng nói rõ phần mở rộng được và không được thay đổi gì.

### 5.3 Đổi hợp đồng làm gãy phần mở rộng

- **Triệu chứng:** sau khi nâng cấp lõi, một plugin ném `AbstractMethodError` hoặc `NoSuchMethodError` lúc chạy; một listener đọc trường sự kiện đã đổi nghĩa và cộng sai điểm.
- **Nguyên nhân:** thêm method trừu tượng vào SPI, đổi tên hoặc đổi nghĩa trường của sự kiện.
- **Cách phát hiện:** test tương thích: chạy bộ test hợp đồng của SPI với bản plugin cũ; kiểm tra phiên bản khi nạp.
- **Cách sửa:** chỉ thêm (method `default`, trường mới tuỳ chọn); thay đổi phá vỡ thì tăng major version, hỗ trợ song song hai phiên bản trong thời gian chuyển tiếp.

### 5.4 Chuỗi sự kiện dây chuyền

- **Triệu chứng:** một đơn hàng sinh ra hàng chục sự kiện; vòng lặp `OrderUpdated → PointsChanged → CustomerUpdated → OrderUpdated`; không ai giải thích được vì sao email bị gửi hai lần.
- **Nguyên nhân:** listener phát sự kiện mới; không ai nắm đồ thị tổng thể.
- **Cách phát hiện:** trace cho thấy cây span sâu bất thường; đếm sự kiện phát ra trên mỗi request.
- **Cách sửa:** sự kiện mô tả sự việc nghiệp vụ đã hoàn tất, không phải "có gì đó đổi"; tài liệu hoá ai phát, ai nghe; listener idempotent; hạn chế listener phát sự kiện cùng loại miền.

### 5.5 Luật xung đột cho ra kết quả không ai định

- **Triệu chứng:** đơn được giảm 70–80%; hai khuyến mãi tưởng loại trừ nhau lại cùng áp.
- **Nguyên nhân:** người cấu hình quên nhóm loại trừ; engine không có trần toàn cục; thứ tự áp không xác định.
- **Cách phát hiện:** metric tỉ lệ giảm trên mỗi đơn có cảnh báo; chạy thử cấu hình mới trên đơn lịch sử.
- **Cách sửa:** trần toàn cục trong engine, kiểm tra cấu hình khi lưu, thứ tự xác định; xem case study ở mục 7.

:::pitfall Điểm mở rộng không ai dùng
Một SPI công phu với đúng một cài đặt sau hai năm là over-engineering đã được trả tiền mỗi ngày. Mỗi điểm mở rộng cần ít nhất hai ba người dùng thật ngay khi ra đời; nếu không, gọi trực tiếp và mở sau.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Bốn cơ chế khác nhau ở quan hệ giữa phần mở rộng và lõi.

| | Pipeline | Plugin | Event nội bộ | Rules dạng dữ liệu |
|---|---|---|---|---|
| Ai mở rộng | Lập trình viên | Lập trình viên / đối tác | Lập trình viên | Người vận hành |
| Chặn được luồng? | Có | Trả kết quả cho lõi | Không (nên thế) | Qua kết quả tính |
| Lõi biết phần mở rộng? | Biết thứ tự | Biết hợp đồng, tra theo key | Không | Biết loại luật |
| Thay đổi không cần phát hành | Không | Không (trừ nạp động) | Không | **Có** |
| Rủi ro chính | Thứ tự, context dùng chung | Hợp đồng, cô lập lỗi | Mất sự kiện, khó lần luồng | Luật xung đột, khó kiểm thử |

```text
Thay đổi là thêm/bớt một BƯỚC có thể chặn luồng?           -> pipeline
Thay đổi là thêm một NHÀ CUNG CẤP cùng khả năng?            -> plugin + registry
Thay đổi là thêm một việc PHẢN ỨNG, lõi không cần kết quả?  -> event (chọn mức đảm bảo)
Thay đổi do NGƯỜI VẬN HÀNH, hằng tuần?                      -> rules dạng dữ liệu
Phần mở rộng không tin cậy, hoặc cần tải/triển khai riêng?  -> service riêng sau API
Chưa có 3 ví dụ thật của dạng thay đổi này?                 -> chưa mở; sửa thẳng vào lõi
```

**Tự viết engine hay dùng rule engine có sẵn (ví dụ Drools):** mô hình tự viết nhỏ, type-safe, test bằng unit test thường, giải thích được từng quyết định, đủ cho đa số bài toán khuyến mãi. Rule engine tổng quát hợp khi số loại điều kiện rất lớn và luật do chuyên viên nghiệp vụ viết bằng ngôn ngữ luật; đổi lại là thứ tự kích hoạt khó đoán hơn, kiểm thử và debug cần công cụ riêng, và một ngôn ngữ nữa mà đội phải làm chủ. Bắt đầu bằng mô hình tự viết; chuyển khi giới hạn của nó thành chi phí thật.

## 7. Vận hành production

Hệ thống mở rộng được chỉ an toàn khi mỗi phần mở rộng **nhìn thấy được**, **tắt được** và **kiểm tra được trước khi bật**.

### 7.1 Quan sát theo từng phần mở rộng

| Tín hiệu | Tag | Dùng để |
|---|---|---|
| `checkout.step` (timer) | `step`, `outcome` | Bước nào chậm, bước nào từ chối hoặc lỗi nhiều |
| `gateway.call` (timer) + trạng thái circuit breaker | `pluginId`, `outcome` | Plugin nào đang suy giảm; breaker nào đang mở |
| `event.listener` (timer) + độ dài hàng đợi executor | `listener`, `outcome` | Listener bất đồng bộ bị dồn hoặc lỗi âm thầm |
| Số dòng outbox chưa gửi, tuổi dòng cũ nhất | `topic` | Tích hợp bị nghẽn |
| `promotion.applied` (counter) | `promotionId` | Khuyến mãi nào đang được dùng, đột biến bất thường |
| Phân phối **tỉ lệ giảm trên mỗi đơn** | — | Phát hiện luật xung đột; đặt cảnh báo theo ngưỡng |

Mỗi bước, mỗi lời gọi plugin, mỗi listener là một span trong trace, gắn id của phần mở rộng. Log khi khởi động in danh sách plugin đã nạp, thứ tự pipeline và phiên bản cấu hình luật; khi điều tra sự cố, câu hỏi đầu tiên luôn là "bản đang chạy gồm những gì".

### 7.2 Công tắc ngắt và phát hành an toàn

- **Kill switch cho từng phần mở rộng**: tắt một plugin, một bước `failOpen`, một khuyến mãi bằng cấu hình đổi lúc chạy, không cần phát hành. Thử công tắc định kỳ; công tắc chưa từng được bấm là công tắc không chắc hoạt động.
- **Kiểm tra cấu hình khi lưu, không phải khi dùng**: cây điều kiện hợp lệ, phần trăm trong khoảng 0–100, thời hạn hợp lý, cảnh báo khi hai khuyến mãi cùng phạm vi không có nhóm loại trừ. Cấu hình không hợp lệ bị từ chối và engine giữ bản đang chạy.
- **Chạy thử trên dữ liệu lịch sử (dry run)**: trước khi bật một khuyến mãi, áp cấu hình mới lên vài nghìn giỏ hàng gần đây và xem phân phối tỉ lệ giảm, tổng chi phí ước tính.
- **Bật dần**: khuyến mãi và bước mới bật cho một phần trăm nhỏ khách trước; bước pipeline mới chạy ở **chế độ quan sát** (ghi kết quả, không chặn) một thời gian trước khi được quyền từ chối đơn.
- **Phiên bản hoá**: đơn hàng lưu id và version của khuyến mãi đã áp, cùng phiên bản plugin đã xử lý thanh toán, để tái hiện được mọi quyết định cũ.

### 7.3 Case study: hai khuyến mãi cộng dồn trong đợt sale

Tình huống minh hoạ dưới đây gộp các lỗi điển hình của engine khuyến mãi thiếu hàng rào; số liệu là số minh hoạ.

**Bối cảnh.** Trước đợt sale, marketing tạo hai khuyến mãi: A "giảm 50% ngành hàng điện tử" và B "giảm 40% cho đơn đầu tiên trên ứng dụng". Cả hai để trống nhóm loại trừ. Engine khi đó chưa có trần toàn cục, và B tính trên giá sau khi đã trừ A.

```text
 00:00  Sale bắt đầu. Khách mới mua đồ điện tử: 1.000.000 -> A: 500.000 -> B: 300.000 (giảm 70%)
 00:04  Link "mẹo săn sale" lan trên mạng xã hội; lượng khách mới mua điện tử tăng vọt
 00:09  Cảnh báo "tỉ lệ đặt hàng thành công tăng bất thường" bị coi là tin tốt
 00:14  Nhân viên trực thấy giá trị trung bình đơn điện tử giảm mạnh, mở vài đơn và thấy cả A và B
 00:15  Tắt khuyến mãi B bằng kill switch; đơn mới về mức giảm 50%
 Tổng 14 phút đầu: 1.200 đơn bị giảm quá mức, trung bình thiệt 350.000 đồng mỗi đơn (tổng 420 triệu đồng)
```

**Nguyên nhân gốc.** Không phải một lỗi code đơn lẻ: (1) cấu hình thiếu nhóm loại trừ và công cụ quản trị không cảnh báo; (2) engine không có trần giảm toàn cục; (3) không có chạy thử trên dữ liệu lịch sử cho tổ hợp khuyến mãi; (4) không có metric tỉ lệ giảm trên mỗi đơn, nên tín hiệu duy nhất là một cảnh báo bị hiểu ngược.

**Khắc phục.**

1. Thêm `maxTotalDiscountPercent` vào engine như ở mục 4.4: hàng rào cuối cùng, độc lập với cấu hình.
2. Công cụ quản trị từ chối lưu khuyến mãi phần trăm lớn nếu trùng phạm vi với khuyến mãi khác mà không cùng nhóm loại trừ, trừ khi người duyệt xác nhận cho cộng dồn.
3. Bắt buộc dry run trên giỏ hàng lịch sử trước khi kích hoạt; hiển thị mức giảm tối đa có thể xảy ra khi tổ hợp với các khuyến mãi đang chạy.
4. Thêm metric phân phối tỉ lệ giảm và cảnh báo khi phân vị 95 vượt ngưỡng.
5. Quy trình: khuyến mãi mới của đợt sale bật trước cho 1% khách trong một giờ.

Bài học chung cho mọi cơ chế mở rộng: càng trao quyền thay đổi cho bên ngoài lõi (đội khác, đối tác, người vận hành), lõi càng phải **tự bảo vệ bất biến** của mình, thay vì tin rằng mọi phần mở rộng và mọi cấu hình đều đúng.

## 8. Góc phỏng vấn

Câu hỏi thiết kế mở được chấm theo cấu trúc: làm rõ yêu cầu, chọn cơ chế, nêu hợp đồng, trade-off, vận hành.

:::interview "Thiết kế pipeline xử lý đơn hàng bằng Chain of Responsibility. So với Filter/Interceptor của Spring?"
Hỏi lại: bước có chặn luồng không, ai sở hữu bước, cần xử lý trước và sau không. Thiết kế: interface bước có tên, kết quả `Continue`/`Reject` thay vì exception nghiệp vụ, context bất biến, thứ tự khai báo tập trung ở lõi (rẻ trước, đắt sau), mỗi bước khai báo fail-open hay fail-closed khi lỗi kỹ thuật. Vận hành: metric và span theo từng bước, kill switch, bước mới chạy chế độ quan sát trước. So sánh: Filter và Security chain ở cấp HTTP, Interceptor biết handler, AOP theo method; pipeline nghiệp vụ thuộc use case và test độc lập với web. Bị trừ điểm: thứ tự dựa vào `@Order` rải rác, handler giữ trạng thái, không nói tới lỗi và quan sát.
:::

:::interview "Thiết kế engine khuyến mãi với nhiều quy tắc kết hợp, ưu tiên và loại trừ nhau."
Tách ba phần: điều kiện là Specification dạng cây and/or/not (Composite) dựng từ dữ liệu; phần thưởng là Strategy; bộ áp dụng là pipeline: lọc, sắp theo ưu tiên với thứ tự xác định, nhóm loại trừ, áp lần lượt, trần giảm toàn cục. Kết quả kèm giải thích và version lưu vào đơn. Vận hành: kiểm tra cấu hình khi lưu, dry run trên đơn lịch sử, bật dần, metric tỉ lệ giảm, kill switch từng khuyến mãi. Trade-off: tự viết (nhỏ, type-safe, dễ test) so với rule engine (linh hoạt, khó debug). Bị trừ điểm: `if-else` trong method tính giá, không xử lý xung đột và trần giảm, không nghĩ tới người cấu hình sai.
:::

## Key takeaways

- Mở điểm mở rộng theo bằng chứng: dạng thay đổi lặp lại từ ba lần, hợp đồng nhỏ nhất đủ cho các ví dụ thật.
- Chọn cơ chế theo quan hệ với lõi: bước chặn luồng → pipeline; nhà cung cấp → plugin; phản ứng → event; luật vận hành → dữ liệu.
- Thứ tự pipeline khai báo tập trung; mỗi bước nêu rõ fail-open hay fail-closed và được đo riêng.
- Plugin phụ thuộc module SPI có phiên bản; mọi lời gọi vào plugin có timeout, circuit breaker và metric theo pluginId.
- Sự kiện là hợp đồng; chọn mức đảm bảo cho từng listener: cùng transaction, sau commit, hoặc outbox.
- Lõi tự bảo vệ bất biến (trần giảm giá, kiểm tra kết quả); mọi phần mở rộng phải thấy được, tắt được, thử được trước khi bật.
