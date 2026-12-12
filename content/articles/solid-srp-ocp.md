---
id: art-solid-srp-ocp
slug: solid-srp-ocp
title: "SOLID phần 1: tổng quan, Single Responsibility và Open/Closed"
summary: "Nhìn lại SOLID từ góc độ lập trình Java/Spring hàng ngày: cách nhận diện vi phạm SRP theo nhóm yêu cầu (actor), áp dụng OCP bằng đa hình/event/config để thêm tính năng mà không sửa code cũ, và biết điểm dừng."
topic: solid-clean
subtopic: "SOLID"
level: basic
readTimeMin: 30
tags: [solid, srp, ocp, single-responsibility, open-closed, refactoring]
updatedAt: 2026-12-12
relatedQuestions: [q-solid-clean-01, q-solid-clean-12, q-solid-clean-13]
relatedArticles: [clean-code-basics, design-principles-coupling-cohesion, solid-lsp-isp, solid-dip-di-ioc, strategy-pattern]
---

Đi làm Java backend nhiều năm, gần như ai cũng thuộc năm chữ cái SOLID để đi phỏng vấn, nhưng mở codebase thực tế ra vẫn thấy đầy những `@Service` dài cả nghìn dòng, constructor inject hơn chục bean và những hàm tính giá chằng chịt `if-else`. Bài này bỏ qua giọng sách giáo khoa để nhìn lại bức tranh chung của SOLID, rồi đi thẳng vào hai nguyên lý bạn va chạm mỗi tuần khi viết code và review PR: **Single Responsibility (SRP)** và **Open/Closed (OCP)** — biết tách ở đâu, mở rộng thế nào và dừng ở đâu để không over-engineer.

## 1. Tổng quan: SOLID là gì và tại sao cần

Mục này giải thích SOLID đang giải quyết nỗi đau nào trong dự án backend hàng ngày, và vì sao SRP với OCP là hai nguyên lý nên nắm chắc trước tiên.

### 1.1 Vấn đề cần giải quyết

Hãy nhìn một kịch bản quá quen trong dự án thương mại điện tử **ShopNow**. Class `OrderService` sau hai năm đã phình lên **1.100 dòng** với hơn chục dependency trong constructor. Nó gánh đủ thứ: tạo đơn, tính giảm giá, gọi cổng thanh toán, xuất hoá đơn PDF, gửi email xác nhận, đổ dữ liệu cho kế toán và xử lý huỷ đơn cho chăm sóc khách hàng.

Trong cùng một tuần, ba bên cùng đẩy Jira ticket chạm vào đúng file `OrderService.java`: Marketing muốn chèn ảnh sản phẩm vào email, Kế toán đổi cách làm tròn VAT trên hoá đơn PDF, còn CSKH thêm điều kiện huỷ đơn. Kết quả là merge conflict nổ liên tục. Nặng hơn, một lập trình viên sửa mẫu email tiện tay đổi thứ tự cột trong hàm helper `formatLines()` dùng chung với phần xuất PDF. Email chạy đẹp, nhưng hai ngày sau đó toàn bộ hoá đơn gửi khách đều bị thiếu dòng thuế — dù Kế toán không sửa một dòng code nào.

Cùng lúc đó, mỗi đợt sale (giảm %, giảm cố định, mua 2 tặng 1, giảm theo hạng thành viên), lập trình viên lại phải mở hàm `calculateDiscount()` chêm thêm nhánh `else if`. Mỗi lần thêm nhánh mới là một lần lo làm gãy logic cũ, còn viết unit test thì phải mock gần chục dependency chỉ để kiểm tra một phép trừ tiền.

### 1.2 SOLID là gì

**SOLID** là năm nguyên lý thiết kế hướng đối tượng do Robert C. Martin tổng hợp (Michael Feathers đặt tên viết tắt khoảng năm 2004). Thay vì xem như năm định luật hàn lâm, hãy nhìn SOLID dưới góc độ thực dụng: **giảm bán kính ảnh hưởng (blast radius) mỗi khi sửa code và giảm rủi ro khi thêm tính năng mới**, bằng cách giữ **coupling** thấp và **cohesion** cao (xem bài [Coupling và cohesion](design-principles-coupling-cohesion)).

| Chữ | Nguyên lý | Hiểu nhanh theo công việc hàng ngày | Bài chi tiết |
|---|---|---|---|
| **S** | Single Responsibility | Một class chỉ phục vụ một nhóm yêu cầu (actor); sửa việc của team này không làm gãy việc của team khác | Bài này |
| **O** | Open/Closed | Thêm biến thể mới bằng code mới, hạn chế mở code đang chạy ổn ra chêm `if-else` | Bài này |
| **L** | Liskov Substitution | Class con thay được class cha ở mọi nơi mà không gây hành vi bất ngờ hay ném lỗi lạ | [LSP và ISP](solid-lsp-isp) |
| **I** | Interface Segregation | Tách interface gọn theo nhu cầu bên gọi, không ép bên chỉ đọc phải phụ thuộc hàm ghi/xoá | [LSP và ISP](solid-lsp-isp) |
| **D** | Dependency Inversion | Nghiệp vụ lõi định nghĩa interface, lớp hạ tầng (DB, cổng thanh toán) cài đặt interface đó | [DIP, DI và IoC](solid-dip-di-ioc) |

Hình dung SOLID như cách tổ chức một **nhà bếp lớn**: mỗi khu bếp phụ trách một nhóm món riêng nên đổi công thức tráng miệng không ảnh hưởng bếp món chính (SRP); thêm món mới thì mở thêm quầy chuyên món đó (OCP); thay bất kỳ đầu bếp nào trong quầy nướng vào đứng ca cũng ra đúng chuẩn (LSP); phục vụ chỉ đưa phiếu đồ uống cho quầy bar chứ không đưa cả sổ đặt bàn (ISP); nhà bếp nhập nguyên liệu theo tiêu chuẩn thay vì trói chặt vào một nhà cung cấp duy nhất (DIP). Phép so sánh dừng ở chỗ: trong code, phá ranh giới chỉ tốn một dòng `else if` hoặc gọi ké một hàm tiện ích.

### 1.3 Dùng để làm gì

- **SRP**: Chọn đúng chỗ tách class/package để nhiều loại ticket không giẫm chân nhau trên cùng một file; giữ constructor gọn nhẹ để viết unit test dễ dàng.
- **OCP**: Mở sẵn "ổ cắm" cho những phần hay phát sinh biến thể (khuyến mãi, cổng thanh toán, kênh thông báo) để PR mới ít đụng code cũ và giảm rủi ro regression.
- **Cả bộ SOLID**: Tạo ngôn ngữ chung khi review PR — chỉ thẳng vấn đề ("class này gánh ticket của cả Marketing lẫn Kế toán") thay vì góp ý cảm tính ("file này hơi dài").

### 1.4 Vì sao áp dụng SRP và OCP (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Một `@Service` lớn gánh mọi thứ | Mọi thứ ở một chỗ, viết nhanh lúc đầu | Merge conflict liên tục, sửa một chỗ gãy chỗ khác, khó test | Prototype, CRUD rất nhỏ |
| **Tách theo nhóm yêu cầu (SRP)** | Thay đổi khoanh vùng gọn, unit test đơn giản | Nhiều file hơn, cần nắm luồng điều phối | Dự án chạy lâu dài, nhiều bên đặt yêu cầu |
| **Mở điểm cắm cho chỗ hay đổi (OCP)** | Thêm biến thể mới bằng file mới, không đụng code cũ | Thêm lớp interface, cần chọn đúng chỗ hay đổi | Biến thể đã lặp lại nhiều lần trong thực tế |
| Tách nhỏ và tạo interface mọi nơi | Trông "chuẩn sách" | Đọc một luồng nhảy 10 file, tốn công bảo trì | Không nên dùng |

**Khi nào không nên áp dụng:**

- **Tách SRP máy móc "mỗi class một method"**: băm nhỏ một luồng gắn kết thành hàng loạt class `Helper`, `Validator`, `Processor` khiến đồng đội phải `Ctrl+Click` qua 10 file mới hiểu một API đơn giản.
- **Áp dụng OCP "phòng hờ tương lai" (vi phạm YAGNI)**: tạo interface rồi chỉ có đúng một class `*Impl` suốt hai năm vì nghĩ "biết đâu sau này đổi". Đó là chi phí bảo trì thuần tuý.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Coupling, cohesion và các nguyên lý nền](design-principles-coupling-cohesion).

- **Mục 2**: Quy đổi các thuật ngữ SRP/OCP sang ngôn ngữ dev đi làm hàng ngày.
- **Mục 3**: Cách định nghĩa ranh giới theo actor, 4 cơ chế OCP trong Java/Spring kèm sơ đồ luồng, và góc nhìn Java 17/21 (`sealed interface` vs interface thường).
- **Mục 4**: Refactor thực tế trên Spring Boot 3 (có Before/After): soi `git log`, tách `OrderService` kèm bẫy `@TransactionalEventListener`, thay `if-else` bằng `List<DiscountRule>`, và OCP bằng cấu hình.
- **Mục 5–7**: Các bẫy thực tế hay gặp (`*ServiceImpl`, shared `*Utils`), cây quyết định nhanh và góc phỏng vấn Senior.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới đây dịch nhanh các thuật ngữ hay xuất hiện trong sách và buổi phỏng vấn sang những gì bạn gặp hàng ngày trên Jira, Git và IDE.

| Thuật ngữ | Giải thích ngắn theo góc nhìn đi làm | Ví dụ trong ShopNow |
|---|---|---|
| **Actor** | Bộ phận nghiệp vụ hoặc nhóm người dùng có quyền mở ticket yêu cầu sửa một phần code | Đội Marketing, đội Kế toán, đội CSKH |
| **Responsibility** | Trách nhiệm theo nghĩa SRP: phần code phục vụ cho một actor cụ thể | Mẫu email xác nhận là trách nhiệm với Marketing |
| **Trục thay đổi** | Kiểu yêu cầu mới cứ lặp đi lặp lại theo cùng một chiều trong backlog | "Tháng nào cũng thêm loại khuyến mãi mới" |
| **Điểm mở rộng** | Chỗ "ổ cắm" thiết kế sẵn để thêm hành vi mới mà không sửa code cũ | Interface `DiscountRule`, event `OrderPlaced` |
| **Đa hình** | Gọi qua interface chung; cài đặt cụ thể nào chạy được chọn lúc runtime | `rule.discountFor(order)` |
| **Divergent change** | Một file bị sửa liên tục vì nhiều lý do không liên quan nhau (dấu hiệu vi phạm SRP) | `OrderService` sửa vì email, thuế, lẫn huỷ đơn |
| **Shotgun surgery** | Một yêu cầu nhỏ nhưng phải sửa rải rác nhiều file (tách sai hoặc thiếu OCP) | Thêm 1 kiểu giảm giá phải sửa 5 chỗ `if-else` |
| **Blast radius** | Bán kính ảnh hưởng: số tính năng có nguy cơ gãy theo khi sửa một đoạn code | Sửa format email làm gãy xuất hoá đơn thuế |

**Mô hình tư duy dễ nhớ:** SRP trả lời **"Cắt ở đâu?"** (cắt theo ranh giới giữa các actor để sửa việc này không chạm việc kia). OCP trả lời **"Cắm thêm tính năng mới thế nào?"** (đặt sẵn điểm mở rộng bên trong phần hay phát sinh biến thể).

```text
  [ God OrderService (1.100 dòng, 3 actor cùng sửa) ]
                         |
            SRP: Cắt theo nhóm yêu cầu (actor)
       +-----------------+-----------------+------------------+
       v                 v                 v                  v
PlaceOrderService  DiscountCalculator  InvoiceService  OrderMailer
  (đội đặt hàng)    (đội khuyến mãi)    (đội kế toán)   (marketing)
                         |
            OCP: Cắm thêm biến thể mới không sửa code cũ
                         v
              List<DiscountRule> (mỗi promo = 1 class mới)
```

Thứ tự tự nhiên khi dọn codebase thực tế: cắt ranh giới sạch sẽ bằng SRP trước, rồi chỗ nào có lịch sử phát sinh biến thể liên tục mới mở điểm cắm OCP.

## 3. Cơ chế hoạt động

Mục này giải thích cách xác định ranh giới SRP bằng tiêu chí rõ ràng (không đoán theo số dòng) và bốn cơ chế làm OCP trong Java/Spring.

### 3.1 SRP: đừng đếm số dòng, hãy đếm xem ai sẽ mở ticket sửa class đó

Câu nói quen miệng "một class chỉ làm một việc" rất dễ gây hiểu nhầm: hàm `placeOrder()` phải kiểm tra đơn, áp giảm giá, gọi thanh toán và lưu DB — chẳng lẽ phải tách thành 4 class? Trong *Clean Architecture* (2017), Robert C. Martin làm rõ lại: **một module chỉ nên chịu trách nhiệm trước một actor duy nhất**. "Lý do để thay đổi" chính là **người hoặc bộ phận có quyền yêu cầu thay đổi phần code đó**.

Một điểm quan trọng hay bị bỏ quên: **SRP có hai chiều** — vừa **tách** những thứ đổi vì các actor khác nhau, vừa **gom chung** những thứ luôn đổi cùng một actor. Tách vụn logic của cùng một actor ra 5 class nhỏ lại đẻ ra **shotgun surgery**.

Năm bước thực chiến để soi một God Service:

1. **Liệt kê các khối nghiệp vụ** dựa vào method `public` và danh sách dependency trong constructor.
2. **Hỏi ai sẽ mở Jira ticket sửa từng phần**: mẫu email thuộc Marketing; thuế VAT và hoá đơn thuộc Kế toán; luật huỷ đơn thuộc CSKH.
3. **Gom nhóm theo actor**: nếu cùng một file gánh từ hai actor trở lên, nó đang bị **divergent change**.
4. **Soi kỹ phần code dùng chung giữa các nhóm**: đây là nguồn gốc bug chéo nguy hiểm nhất (ví dụ hàm `formatLines()` dùng chung cho cả email lẫn hoá đơn).
5. **Tách thành class riêng theo từng nhóm**: mỗi bên tự chủ phần mình; chỉ dùng chung các khái niệm lõi thật sự ổn định (`Money`, `OrderId`, `Address`).

Sơ đồ dưới đây tái hiện lại sự cố hoá đơn thiếu thuế ở mục 1.1 khi một class phục vụ chung ba actor:

```flow
title: Một class, ba actor: sửa email làm hỏng hoá đơn
actors: Đội marketing, OrderService (1.100 dòng), Phần sinh hoá đơn, Đội tài chính
Đội marketing -> OrderService (1.100 dòng): yêu cầu thêm ảnh sản phẩm vào email | Actor thứ nhất mở ticket sửa class này.
OrderService (1.100 dòng) -> OrderService (1.100 dòng): sửa hàm formatLines() dùng chung | Hàm helper này phục vụ cả email lẫn hoá đơn.
OrderService (1.100 dòng) -> Phần sinh hoá đơn: formatLines() đổi thứ tự cột dữ liệu | Thay đổi vô tình lan sang luồng của actor khác.
Phần sinh hoá đơn -> Phần sinh hoá đơn: đọc cột thuế ở vị trí cũ | Đội tài chính không hề thay đổi gì.
Phần sinh hoá đơn --> Đội tài chính: hoá đơn gửi khách bị thiếu thuế | Bug production lộ ra ở nơi không liên quan tới PR.
note: Tách theo actor: email và hoá đơn mỗi bên tự định dạng riêng, bỏ formatLines() dùng chung
```

Đừng đo SRP bằng số dòng code: một class 400 dòng chỉ tính thuế cho đội Kế toán có thể hoàn toàn ổn, trong khi class 80 dòng vừa format email vừa tính thuế lại rất rủi ro. Ngoài cấp class, SRP còn áp dụng ở **cấp module và shared library**: nếu thư viện `common-order` bị hai đội cùng sửa và phải chờ nhau release, hãy tách mô hình riêng theo ngữ cảnh từng đội và chỉ giữ hợp đồng dữ liệu chung thật nhỏ.

### 3.2 OCP: thêm biến thể mới qua PR "chỉ tạo file mới"

Bertrand Meyer phát biểu Open/Closed Principle năm 1988: module nên **mở để mở rộng** (thêm hành vi) và **đóng với sửa đổi** (không phải sửa code đã kiểm thử và chạy ổn định). Meyer dùng kế thừa; còn trong Java/Spring hiện đại (theo Robert C. Martin), OCP chủ yếu đạt được bằng **interface + đa hình**, **sự kiện** hoặc **cấu hình**.

Điều quan trọng nhất: **không thiết kế nào đóng được với mọi thay đổi**. Bạn chỉ đóng theo **một trục thay đổi** lặp đi lặp lại trong thực tế dự án. Các bước áp dụng:

1. **Chọn trục thay đổi từ lịch sử ticket**: yêu cầu nào lặp đi lặp lại? ("thêm loại khuyến mãi" xuất hiện 9 lần trong năm).
2. **Định nghĩa interface theo nhu cầu bên gọi**: `DiscountRule.discountFor(Order)`.
3. **Tách từng nhánh `if-else` cũ thành một class cài interface**.
4. **Thay đoạn chọn nhánh bằng cơ chế tự gom**: Spring tự inject `List<DiscountRule>` hoặc dựng `Map<Key, DiscountRule>`.
5. **Kiểm chứng bằng unit test**: truyền thêm một rule giả vào test; nếu không phải sửa dòng nào trong class tính giá cũ mà rule mới vẫn chạy đúng, điểm mở rộng đã chuẩn.

Bốn cơ chế triển khai OCP trong Java backend, xếp từ nhẹ tới nặng:

| Cơ chế | Thêm hành vi bằng | Ví dụ thực tế trong Spring Boot |
|---|---|---|
| **Cấu hình / Dữ liệu** | Sửa YAML hoặc thêm bản ghi DB | Ngưỡng freeship, % giảm theo hạng thành viên |
| **Đa hình (Strategy + DI)** | Thêm một `@Component` mới cài interface | Loại khuyến mãi mới, cổng thanh toán mới |
| **Sự kiện (Event / Observer)** | Thêm một `@EventListener` mới | Tích điểm, bắn Kafka sau khi đặt đơn |
| **Plugin / SPI** | Nạp module JAR độc lập qua `ServiceLoader` | Nhiều đội/đối tác cắm cổng thanh toán riêng (xem [thiết kế mở rộng được](extensible-design-patterns)) |

Hãy luôn **chọn cơ chế nhẹ nhất đủ dùng**: đổi con số bằng config rẻ hơn tạo interface; tạo interface với Spring DI rẻ hơn dựng hệ thống plugin.

Sơ đồ dưới đây cho thấy cơ chế Spring DI giúp `DiscountCalculator` đóng hoàn toàn với trục "thêm loại khuyến mãi mới":

```flow
title: OCP với Spring DI: thêm khuyến mãi mới chỉ là thêm một bean
actors: Spring container, MemberTierRule (mới), DiscountCalculator, PlaceOrderService
Spring container -> MemberTierRule (mới): khởi tạo bean | Dev chỉ tạo 1 file mới gắn @Component.
Spring container -> DiscountCalculator: inject List<DiscountRule> | Spring tự gom mọi implementation kể cả class mới.
PlaceOrderService -> DiscountCalculator: bestDiscountFor(order)
DiscountCalculator -> DiscountCalculator: duyệt toàn bộ rules, chọn mức giảm lớn nhất | File này không đổi trong PR.
DiscountCalculator -> MemberTierRule (mới): discountFor(order) | Gọi đa hình qua interface DiscountRule.
MemberTierRule (mới) --> DiscountCalculator: 50.000
DiscountCalculator --> PlaceOrderService: 50.000
note: Git diff của PR chỉ có file mới và test mới; code cũ đang chạy trên production không bị chạm tới
```

Lưu ý: OCP **không cấm sửa code cũ**. Sửa bug, đổi công thức của một khuyến mãi đã có hay refactor đều là sửa đổi hợp lệ; OCP chỉ nhắm tới việc **thêm biến thể mới** trên trục đã chọn mà không đụng code cũ.

### 3.3 SRP và OCP phối hợp với nhau như thế nào

Khi refactor legacy code, luôn làm **SRP trước, OCP sau**:

1. **SRP cắt ranh giới**: tách phần tính giá ra khỏi `OrderService` thành `DiscountCalculator`. Từ đây, PR khuyến mãi không còn va chạm với PR email hay hoá đơn.
2. **OCP mở điểm cắm bên trong ranh giới đó**: chuyển chuỗi `if-else` trong `DiscountCalculator` thành `List<DiscountRule>`.

Nếu bỏ qua SRP mà nhét interface vào thẳng một God Service, thay đổi từ các actor khác vẫn tiếp tục gây conflict và rủi ro trên cùng một file.

### 3.4 Tận dụng Java hiện đại và Spring Boot 3

Một số công cụ sẵn có giúp SRP và OCP nhẹ nhàng hơn nhiều:

- **`sealed interface` + pattern matching `switch` (từ Java 17/21)**: Nếu tập biến thể là **cố định** và bạn muốn compiler ép xử lý đủ mọi nhánh (ví dụ trạng thái đơn hàng `Pending | Paid | Cancelled`), hãy dùng `sealed interface`. Ngược lại, khi biến thể **thêm liên tục** (loại khuyến mãi, cổng thanh toán), dùng interface thường để mở rộng theo OCP.
- **`ApplicationEventPublisher`**: tách tác vụ phụ sau một sự kiện nghiệp vụ mà không phải sửa nơi phát.
- **`@ConfigurationProperties` với Java `record`**: đưa ngưỡng và tỉ lệ thay đổi theo chiến dịch ra cấu hình bất biến, kiểm tra kiểu lúc startup.
- **Package theo tính năng** (`order.placement`, `order.pricing`, `order.invoice`, `order.notification`): nhìn cây thư mục là thấy ngay ranh giới SRP của từng đội.

## 4. Sử dụng trong thực tế

Mục này thực hành trực tiếp trên Java 21 và Spring Boot 3.x: từ việc dùng `git log` lấy bằng chứng thuyết phục team, tới code Before/After cho cả SRP lẫn OCP cùng những lưu ý production dễ bị sót.

### 4.1 Dùng lịch sử Git để tìm bằng chứng trước khi tách

Thay vì xin thời gian refactor bằng cảm giác ("file này có vẻ vi phạm SRP"), hãy thống kê commit chạm vào `OrderService.java` trong một năm qua:

```bash
git log --since="1 year ago" --format="%h %s" -- src/main/java/vn/shopnow/order/OrderService.java
```

Phân loại 140 commit theo mã Jira ticket (số liệu minh hoạ):

| Bộ phận đặt yêu cầu (Actor) | Số commit | Phần code bị sửa |
|---|---|---|
| Marketing | 46 | Mẫu email xác nhận, chương trình khuyến mãi |
| Chăm sóc khách hàng / Vận hành | 38 | Điều kiện huỷ đơn, hoàn tiền, đổi địa chỉ |
| Kế toán / Tài chính | 31 | Hoá đơn PDF, công thức thuế VAT, xuất sổ kế toán |
| Đội đặt hàng (chủ sở hữu) | 25 | Luồng tạo đơn cốt lõi |

Bảng này chỉ rõ ranh giới cần tách và là bằng chứng trực quan để thống nhất với team. Bạn cũng nên kiểm tra thêm các file **thường sửa cùng một commit** (co-change): nếu `OrderService.java` luôn đổi cùng `InvoicePdfTemplate.java`, phần hoá đơn rõ ràng thuộc về cùng nhà với template đó.

### 4.2 Refactor SRP: bóc tách `OrderService` (Before → After)

Đoạn code dưới đây mô phỏng `OrderService` **trước khi tách**: constructor ôm nhiều dependency, và `formatLines()` bị dùng chung giữa hai actor khác nhau.

```java
// TRƯỚC KHI TÁCH: 1 class phục vụ 3 actor, sửa chỗ này dễ làm gãy chỗ kia
@Service
public class OrderService {
    private final OrderRepository orders;
    private final PaymentGateway payments;
    private final InvoiceRepository invoices;
    private final TaxPolicy tax;
    private final MailClient mail;
    private final EmailTemplates templates;
    // ... thực tế còn thêm nhiều dependency cho huỷ đơn, khuyến mãi, báo cáo

    @Transactional
    public OrderId placeOrder(PlaceOrderCommand cmd) {
        Order order = Order.from(cmd);
        order.applyDiscount(calculateDiscount(order)); // chuỗi if-else dài
        payments.authorize(order.id(), order.total());
        orders.save(order);

        List<String> lines = formatLines(order);       // điểm nổ: dùng chung cho 2 actor!
        invoices.save(Invoice.issueFor(order, lines, tax));
        mail.send(templates.orderConfirmation(order, lines));
        return order.id();
    }
}
```

Khi viết unit test cho `placeOrder()`, bạn buộc phải mock cả `InvoiceRepository`, `TaxPolicy`, `MailClient` và `EmailTemplates` chỉ để test logic đặt hàng. Tệ hơn, gửi email chậm hoặc lỗi SMTP sẽ giữ kết nối DB lâu hơn hoặc làm rollback luôn đơn hàng đã thanh toán.

Phiên bản **sau khi tách theo actor**: `PlaceOrderService` chỉ còn điều phối luồng đặt hàng cốt lõi và phát sự kiện `OrderPlaced`:

```java
// SAU KHI TÁCH: Đội đặt hàng chỉ lo luồng cốt lõi
@Service
public class PlaceOrderService {
    private final OrderRepository orders;
    private final DiscountCalculator discounts;
    private final PaymentGateway payments;
    private final ApplicationEventPublisher events;

    public PlaceOrderService(OrderRepository orders, DiscountCalculator discounts,
                             PaymentGateway payments, ApplicationEventPublisher events) {
        this.orders = orders;
        this.discounts = discounts;
        this.payments = payments;
        this.events = events;
    }

    @Transactional
    public OrderId place(PlaceOrderCommand command) {
        Order order = Order.from(command);
        order.applyDiscount(discounts.bestDiscountFor(order));
        payments.authorize(order.id(), order.total());
        orders.save(order);
        events.publishEvent(new OrderPlaced(order.id(), order.customerId(), order.total()));
        return order.id();
    }
}
```

Hai actor còn lại nghe `OrderPlaced` ở hai class độc lập. Hãy để ý annotation transaction ở `InvoiceService`:

```java
// Đội tài chính: tự quản lý thuế và định dạng hoá đơn
@Service
class InvoiceService {
    private final InvoiceRepository invoices;
    private final TaxPolicy tax;

    InvoiceService(InvoiceRepository invoices, TaxPolicy tax) {
        this.invoices = invoices;
        this.tax = tax;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW) // mở tx mới vì tx gốc đã commit
    void on(OrderPlaced event) {
        invoices.save(Invoice.issueFor(event, tax));
    }
}

// Đội marketing: tự định dạng email, chạy bất đồng bộ để không chậm response
@Component
class OrderConfirmationMailer {
    private final MailClient mail;
    private final EmailTemplates templates;

    OrderConfirmationMailer(MailClient mail, EmailTemplates templates) {
        this.mail = mail;
        this.templates = templates;
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void on(OrderPlaced event) {
        mail.send(templates.orderConfirmation(event));
    }
}
```

Ba điểm kỹ thuật quan trọng khi đưa vào hệ thống Spring Boot thật:

- **Bẫy `@TransactionalEventListener` khi ghi DB**: pha `AFTER_COMMIT` chạy *sau khi* transaction gốc đã kết thúc. Nếu `InvoiceService` không mở transaction mới bằng `Propagation.REQUIRES_NEW`, thao tác `invoices.save(...)` có thể không được commit vào DB. Ngoài ra, nếu nghiệp vụ yêu cầu **tuyệt đối không mất hoá đơn** khi server sập giữa chừng sau commit, hãy gọi trực tiếp trong cùng transaction hoặc dùng **Transactional Outbox**.
- **Đạt luôn OCP cho tác vụ phụ**: `PlaceOrderService` không biết về hoá đơn hay email. Sau này thêm tính năng cộng điểm thưởng sau đặt hàng, bạn chỉ cần thêm một listener mới.
- **Xoá `formatLines()` dùng chung**: mỗi bên tự định dạng riêng dù hôm nay code có thể hơi giống nhau. **DRY** là không lặp lại cùng một *tri thức nghiệp vụ*, không phải ép hai actor có hướng thay đổi khác nhau dùng chung một hàm tiện ích.

:::tip Cách kiểm chứng sau khi tách
Sau 3–4 tuần, chạy lại lệnh `git log` cho từng file mới. Nếu ranh giới đúng, mỗi file sẽ chỉ nhận commit từ đúng một nhóm actor và số lần merge conflict trên package `order` giảm rõ rệt.
:::

### 4.3 Refactor OCP: thay chuỗi `if-else` khuyến mãi bằng `DiscountRule`

Đoạn code **trước khi áp dụng OCP** — mỗi đợt khuyến mãi mới lại phải mở file đang chạy ổn định ra chêm nhánh `else if`:

```java
// TRƯỚC KHI ÁP DỤNG OCP: mỗi loại khuyến mãi mới lại phải sửa file này
@Service
public class DiscountCalculator {
    public Money bestDiscountFor(Order order) {
        Money best = Money.ZERO;
        if (order.hasPercentVoucher()) {
            best = best.max(calcPercentVoucher(order));
        }
        if (order.hasFixedVoucher()) {
            best = best.max(calcFixedVoucher(order));
        }
        // Thêm MemberTier, Buy2Get1, FlashSale... lại mở file này ra chêm tiếp!
        return best;
    }
}
```

Áp dụng OCP: định nghĩa interface `DiscountRule`, mỗi loại khuyến mãi là một `@Component` riêng biệt:

```java
public interface DiscountRule {
    String code();                  // dùng cho log, metric và audit
    Money discountFor(Order order); // trả Money.ZERO nếu không áp dụng
}

@Component
class PercentVoucherRule implements DiscountRule {
    @Override
    public String code() { return "PERCENT_VOUCHER"; }

    @Override
    public Money discountFor(Order order) {
        return order.voucher()
            .filter(v -> v.type() == VoucherType.PERCENT)
            .map(v -> order.itemsTotal().percent(v.value()).min(v.cap()))
            .orElse(Money.ZERO);
    }
}

// Chương trình mới: PR chỉ cần thêm file này và unit test tương ứng
@Component
class MemberTierRule implements DiscountRule {
    private final MemberTiers tiers;

    MemberTierRule(MemberTiers tiers) { this.tiers = tiers; }

    @Override
    public String code() { return "MEMBER_TIER"; }

    @Override
    public Money discountFor(Order order) {
        return order.itemsTotal().percent(tiers.discountPercentFor(order.customerId()));
    }
}
```

`DiscountCalculator` chỉ nhận `List<DiscountRule>` qua constructor. Khi ứng dụng khởi động, Spring tự gom mọi bean cài `DiscountRule` (kể cả rule mới) và truyền vào:

```java
@Service
public class DiscountCalculator {
    private final List<DiscountRule> rules;

    public DiscountCalculator(List<DiscountRule> rules) {
        this.rules = List.copyOf(rules);
    }

    public Money bestDiscountFor(Order order) {
        return rules.stream()
            .map(rule -> rule.discountFor(order))
            .max(Comparator.naturalOrder())
            .orElse(Money.ZERO);
    }
}
```

Ba lưu ý thực chiến cho lập trình viên Java backend:

- **Tra cứu theo key (`O(1)`) thay vì duyệt list**: bài toán trên cần chạy hết các rule để lấy `max`, nên dùng `List<DiscountRule>`. Với bài toán chọn đúng một implementation theo key (như `PaymentGateway` theo `PaymentMethod` `VNPAY`/`MOMO`), vẫn inject `List<PaymentGateway>` nhưng dựng `Map<PaymentMethod, PaymentGateway>` trong constructor (`Collectors.toUnmodifiableMap`) để tra cứu nhanh và bắt ngay lỗi trùng key lúc startup.
- **Biết giới hạn của trục đóng**: `DiscountCalculator` đóng với trục **"thêm loại khuyến mãi mới"**, nhưng chưa đóng với trục **"đổi luật kết hợp"** (cộng dồn hay loại trừ). Chỉ khi luật kết hợp thực sự hay đổi mới cần tách thêm abstraction (xem [thiết kế mở rộng được](extensible-design-patterns)).
- **Kiểm chứng OCP không cần Spring**: viết JUnit test truyền thẳng một rule giả qua lambda `new DiscountCalculator(List.of(ruleCu, o -> Money.vnd(100_000)))` và kiểm tra kết quả mà không sửa dòng nào trong `DiscountCalculator`.

### 4.4 OCP bằng cấu hình: đừng tạo class khi chỉ đổi con số

Ngưỡng freeship hay % giảm theo hạng thành viên đổi theo quý nhưng không đổi cách tính. Đưa ra `@ConfigurationProperties` là cách làm OCP gọn nhất:

```java
@ConfigurationProperties(prefix = "shopnow.pricing")
public record PricingProperties(
    long freeShippingThreshold,
    Map<String, Integer> memberTierPercent
) {}
```

Kèm cấu hình trong `application.yml`:

```yaml
shopnow:
  pricing:
    free-shipping-threshold: 300000
    member-tier-percent:
      SILVER: 2
      GOLD: 5
      DIAMOND: 8
```

Đổi tỉ lệ hạng `GOLD` từ 5% lên 7% chỉ là sửa cấu hình, không phải phát hành code. Nếu Marketing cần đổi trong ngày mà không qua đội kỹ thuật (ví dụ flash sale 11/11), chuyển bảng tham số này vào database kèm giao diện quản trị và validation khi lưu.

### 4.5 Biết điểm dừng khi refactor

Ba quy tắc thực dụng giúp đội ShopNow giữ codebase sạch mà không over-engineer:

1. **Tách SRP khi có bằng chứng đau thật** (nhiều actor sửa chung file, merge conflict, test phải mock quá nhiều dependency), không tách theo số dòng.
2. **Quy tắc số 3 (Rule of Three) cho OCP**: thấy cùng một kiểu biến thể buộc sửa cùng một chỗ lặp lại **2–3 lần** rồi hãy mở interface.
3. **Tên class nói rõ vai trò nghiệp vụ** (`InvoiceService`, `OrderConfirmationMailer`), tránh kiểu `OrderServiceHelper` hay `OrderServiceV2`.

Theo dõi sau 1–3 tháng: nếu số file phải sửa trung bình cho mỗi ticket và tần suất merge conflict cùng giảm là bạn đã tách đúng; nếu một ticket đơn giản lại phải đụng 3–4 class mới tách, hãy mạnh dạn gộp lại.

## 5. Bẫy thường gặp và sự cố

Đây là những lỗi mà lập trình viên Java backend nhiều năm kinh nghiệm vẫn dễ vấp phải khi áp dụng SRP và OCP trong dự án Spring Boot.

### 5.1 Hội chứng `FooService` + `FooServiceImpl` và tách mỗi method một class

- **Triệu chứng:** Mọi `@Service` đều đi kèm một interface dù suốt nhiều năm chỉ có đúng 1 bản cài đặt; hoặc một luồng bị băm thành hàng loạt class `OrderValidator`, `OrderValidationHelper`, `OrderValidationExecutor`. Đọc một API đơn giản phải nhảy qua 10 file chỉ chuyển tiếp lời gọi.
- **Nguyên nhân:** Hiểu máy móc SRP là "một class một thao tác kỹ thuật", cộng thói quen cũ thời Spring XML luôn tạo interface cho mọi bean.
- **Cách phát hiện:** Tìm implementation của interface trong IDE chỉ thấy 1 class `*Impl` không có lý do tách port; hoặc một ticket nhỏ của duy nhất một team phải sửa 4–5 file (shotgun surgery).
- **Cách sửa:** Gom các mảnh luôn đổi cùng một actor về chung một class gắn kết; bỏ interface thừa nếu không phải điểm mở rộng OCP hay ranh giới hạ tầng cần giả lập khi test.

### 5.2 Đặt điểm mở rộng sai chỗ (đoán mò tương lai)

- **Triệu chứng:** Dựng tầng `PaymentGateway` đầy đủ factory và strategy nhưng suốt hai năm chỉ kết nối đúng VNPay; trong khi luật hoàn tiền tháng nào cũng đổi lại nằm trong khối `switch` 150 dòng.
- **Nguyên nhân:** Đoán trước chỗ thay đổi lúc thiết kế thay vì dựa vào lịch sử thực tế.
- **Cách phát hiện:** So sánh danh sách interface chỉ có 1 implementation với top 10 file có số commit cao nhất trong 6 tháng trên Git.
- **Cách sửa:** Gỡ bớt abstraction không dùng (YAGNI), chuyển công sức sang đặt điểm mở rộng ở đúng file hay sửa nhất (xem [Refactor bằng pattern](refactoring-to-patterns)).

### 5.3 Tách class xong nhưng vẫn dính nhau qua lớp `*Utils` dùng chung

- **Triệu chứng:** Đã tách `InvoiceService` và `OrderConfirmationMailer`, nhưng cả hai vẫn gọi `OrderFormatUtils.formatLines()`. Marketing sửa format email khiến hoá đơn thuế lại hỏng như cũ.
- **Nguyên nhân:** Sợ lặp vài dòng code giống nhau (hiểu sai DRY) nên giữ hàm helper dùng chung cho hai actor có hướng thay đổi khác nhau.
- **Cách phát hiện:** Rà các class `*Utils` / `*Helper` trong package `common` được nhiều nghiệp vụ gọi tới và hay có commit sửa logic.
- **Cách sửa:** Tách phần định dạng về từng actor tự giữ (chấp nhận lặp code cục bộ); chỉ dùng chung các khái niệm lõi ổn định như `Money`, `Address`.

:::pitfall OCP không có nghĩa là "cấm sửa code cũ"
"Đóng với sửa đổi" không cấm sửa file cũ khi nó sai. Sửa bug, đổi công thức của một biến thể đang có hay refactor đều hoàn toàn hợp lệ; OCP chỉ nói về việc **thêm biến thể mới** trên trục đã chọn mà không phải chêm `if-else` vào code cũ.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Giảm độ phức tạp bên trong từng file luôn đi kèm việc tăng số lượng file và độ gián tiếp khi đọc code. Mục tiêu của lập trình viên Senior là giữ cân bằng ở cột giữa.

| Nguyên lý | Không áp dụng | Áp dụng vừa đủ (mục tiêu) | Áp dụng quá đà |
|---|---|---|---|
| **SRP** | God Service nghìn dòng, nhiều team sửa chung, test mock cả chục bean | Mỗi class một actor rõ ràng, tên sát nghiệp vụ, test gọn nhẹ | Mỗi method một class, nhảy 10 file mới hiểu một luồng |
| **OCP** | Chuỗi `if-else` phình mỗi tháng, thêm feature luôn sợ gãy tính năng cũ | Mở interface/event/config ở trục đã lặp lại 2–3 lần | Tạo interface và `*Impl` cho mọi class để "phòng hờ" |

Cây quyết định nhanh trước khi tách class hoặc mở interface:

```text
Một file bị sửa bởi nhiều team / loại ticket? -> tách theo actor (SRP)
Cùng kiểu biến thể lặp 2–3 lần ở một chỗ?     -> mở điểm cắm (OCP)
Thứ hay đổi chỉ là ngưỡng, tỉ lệ, con số?     -> cấu hình / DB
Cần gắn tác vụ phụ sau nghiệp vụ chính?       -> event + listener
Mới viết lần đầu, chưa có bằng chứng đổi?     -> giữ đơn giản (YAGNI)
```

## 7. Góc phỏng vấn

Phỏng vấn Senior Java Backend không chấm điểm học thuộc định nghĩa; interviewer muốn nghe **bạn dùng SOLID xử lý vấn đề thật trong dự án ra sao và tránh over-engineering thế nào**.

:::interview "Giải thích 5 nguyên lý SOLID, mỗi nguyên lý kèm một ví dụ Java ngắn."
Trả lời theo công thức **1 câu bản chất + 1 ví dụ Java/Spring thật**:

- **S (SRP):** Một module chịu trách nhiệm trước một actor (nguồn yêu cầu thay đổi). Ví dụ: tách `InvoiceService` và `OrderConfirmationMailer` khỏi `PlaceOrderService` để sửa email không làm hỏng hoá đơn.
- **O (OCP):** Thêm biến thể mới bằng code mới thay vì sửa code cũ trên một trục thay đổi. Ví dụ: interface `DiscountRule`, mỗi khuyến mãi là một `@Component`, `DiscountCalculator` nhận `List<DiscountRule>`.
- **L (LSP):** Class con thay được class cha ở mọi nơi mà không phá hành vi kỳ vọng. Ví dụ: cổng thanh toán không hỗ trợ hoàn tiền mà cài `refund()` ném `UnsupportedOperationException` là vi phạm.
- **I (ISP):** Thiết kế interface gọn theo nhu cầu bên gọi. Ví dụ: job báo cáo chỉ cần `OrderReader`, không bị ép phụ thuộc repository lớn có cả `delete` và `bulkUpdate`.
- **D (DIP):** Nghiệp vụ lõi và hạ tầng cùng phụ thuộc abstraction do tầng nghiệp vụ định nghĩa. Ví dụ: use case định nghĩa `PaymentGateway`, `VnPayAdapter` ở tầng hạ tầng cài đặt nó.

**Bị trừ điểm:** đọc thuộc định nghĩa không kèm ví dụ; hiểu SRP là "mỗi class một method"; hoặc nhầm DIP (nguyên lý thiết kế) với DI (kỹ thuật inject của Spring).
:::

:::interview "Single Responsibility nghĩa là 'một lý do để thay đổi' thế nào? Bạn tách một God Service trong dự án ra sao?"
Trả lời theo quy trình thực chiến:

1. **Chốt đúng bản chất:** "Một lý do để thay đổi" là một **actor** (nhóm nghiệp vụ / nguồn mở ticket), không đo bằng số dòng hay số method. SRP có hai chiều: tách thứ đổi khác lý do và gom chung thứ đổi cùng lý do.
2. **Dùng dữ liệu trước khi cắt:** chạy `git log` phân loại commit theo ticket/actor và xem file hay sửa chung (co-change) để xác định ranh giới.
3. **Gỡ điểm nguy hiểm nhất:** tìm các hàm helper/utils dùng chung giữa hai actor (như `formatLines()`) rồi tách riêng, chấp nhận lặp code cục bộ.
4. **Nối lại tuỳ yêu cầu nghiệp vụ:** dùng `ApplicationEventPublisher` + `@TransactionalEventListener` (nhớ `REQUIRES_NEW` hoặc Outbox nếu ghi DB), hoặc gọi trực tiếp trong cùng transaction nếu bắt buộc nhất quán tức thời.

**Bị trừ điểm:** nói sẽ tách class theo ngưỡng số dòng (ví dụ quá 200 dòng) hoặc tách thành từng class 1 method.
:::

## Key takeaways

- SOLID giúp giảm bán kính ảnh hưởng khi sửa code; SRP giải bài toán "cắt ở đâu", còn OCP giải bài toán "cắm thêm tính năng mới thế nào".
- SRP đo bằng số actor (nhóm yêu cầu thay đổi), không đo bằng số dòng; tách thứ đổi khác lý do và giữ chung thứ luôn đổi cùng nhau.
- Hàm tiện ích dùng chung giữa hai actor là nguồn bug chéo nguy hiểm nhất; hãy tách riêng hoặc nhân đôi có chủ đích thay vì ép DRY máy móc.
- OCP áp dụng theo một trục thay đổi cụ thể qua cấu hình, đa hình (Spring DI), sự kiện hoặc plugin; luôn ưu tiên cơ chế nhẹ nhất đủ dùng.
- Dùng lịch sử Git và quy tắc 3 lần để chọn đúng chỗ tách/mở rộng; tránh tạo interface `*Impl` thừa cho những thứ chưa từng thay đổi.
