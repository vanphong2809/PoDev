---
id: art-system-design-ride-hailing
slug: system-design-ride-hailing
title: "Case study gọi xe: chỉ mục không gian, vị trí tần suất cao và ghép tài xế"
summary: "Thiết kế lõi ứng dụng gọi xe: geohash, quadtree, S2, H3 và cách chọn; nhận 250.000 cập nhật vị trí mỗi giây; tìm tài xế gần theo ETA; gửi lời mời độc quyền không ghép trùng; chia theo thành phố và chịu lỗi."
topic: system-design
subtopic: "Chuyên gia"
level: expert
readTimeMin: 30
tags: [ride-hailing, geospatial, geohash, h3, quadtree, location-service, matching, case-study]
updatedAt: 2026-11-22
relatedQuestions: [q-system-design-44]
relatedArticles: [system-design-payment-ledger, system-design-consistent-hashing, system-design-flash-sale]
---

Một ứng dụng gọi xe trông giống một ứng dụng đặt hàng có bản đồ, nhưng phần lõi của nó là một bài toán hiếm gặp ở hệ thống thương mại thông thường: dữ liệu chính (vị trí tài xế) thay đổi vài giây một lần, chỉ có giá trị trong vài giây, được ghi với tốc độ hàng trăm nghìn lần mỗi giây, và phải trả lời câu hỏi không gian "ai đang ở gần điểm này" trong vài chục mili giây. Bài này thiết kế lõi đó cho **ShopNow Ride**: chọn chỉ mục không gian, nhận luồng vị trí, ghép tài xế mà không bao giờ giao một tài xế cho hai khách, và chịu được khi một phần hệ thống chết giữa giờ cao điểm.

## 1. Tổng quan

Phần này chốt yêu cầu, ước lượng để thấy điểm khó thật sự nằm ở đâu, và vẽ kiến trúc tổng thể làm bản đồ cho các phần sau.

### 1.1 Yêu cầu

**Chức năng:**

- Tài xế bật trạng thái nhận chuyến; app tài xế gửi vị trí định kỳ.
- Khách xem các xe gần mình trên bản đồ, đặt chuyến từ điểm A tới điểm B.
- Hệ thống tìm tài xế phù hợp, gửi lời mời; tài xế chấp nhận hoặc từ chối trong vài giây.
- Theo dõi chuyến: khách thấy xe di chuyển; kết thúc chuyến thì tính tiền và thanh toán.

**Phi chức năng:**

- Ghép xong (từ lúc đặt tới lúc có tài xế nhận) trong vài giây tới vài chục giây ở điều kiện bình thường.
- **Không bao giờ** giao một tài xế cho hai chuyến cùng lúc; không bao giờ hai tài xế cùng nhận một chuyến.
- Vị trí hiển thị cho khách trễ không quá vài giây.
- Sự cố ở một thành phố không ảnh hưởng thành phố khác.

**Không nằm trong phạm vi bài:** định giá động chi tiết, tính đường đi (routing engine được coi là một dịch vụ có sẵn), chống gian lận đầy đủ.

### 1.2 Ước lượng

Số liệu minh hoạ cho giờ cao điểm trên toàn bộ thị trường:

- **1 triệu tài xế** trực tuyến, mỗi tài xế gửi vị trí **mỗi 4 giây**: 1.000.000 / 4 = **250.000 cập nhật/giây**.
- Mỗi cập nhật khoảng 100 byte (id tài xế, vĩ độ, kinh độ, hướng, tốc độ, thời điểm, số thứ tự): 25 MB/giây đi vào, khoảng 2 TB/ngày nếu lưu toàn bộ lịch sử.
- **Trạng thái hiện tại** của mọi tài xế: 1 triệu × khoảng 100 byte ≈ **100 MB**. Vừa trong bộ nhớ của **một** máy.
- 20 triệu chuyến/ngày, đỉnh khoảng **1.000 yêu cầu đặt xe/giây**; mỗi yêu cầu cần một truy vấn "tài xế gần" cộng vài truy vấn ETA.
- Khách mở app xem xe xung quanh: đỉnh khoảng **50.000 truy vấn bản đồ/giây** (chỉ đọc, chấp nhận dữ liệu cũ vài giây).

Kết luận quan trọng từ ước lượng: dữ liệu **nhỏ** nhưng **ghi rất nhiều** và **chỉ sống vài giây**. Ghi 250.000 lần/giây vào một database bền vững (mỗi lần ghi fsync, nhân bản, cập nhật index B-Tree) là lãng phí và đắt cho một giá trị sẽ bị ghi đè sau 4 giây. Vị trí hiện tại là **trạng thái mềm** (*soft state*): mất thì chỉ cần chờ lần cập nhật tiếp theo.

### 1.3 Kiến trúc tổng thể

```text
 App tài xế --(kết nối giữ lâu)--> Driver Gateway --+--> Location Service (bộ nhớ, chia shard)
                                                    |        |  chỉ mục không gian theo ô
                                                    |        +--> Kafka: lịch sử vị trí
                                                    |
 App khách ---- REST ----> Trip API ---> Matching Service --hỏi gần--> Location Service
     ^                         |              |  hỏi ETA ---------> Routing/ETA Service
     |                         |              |  gửi lời mời ------> Driver Gateway
     +-- vị trí xe (đẩy) ------+              v
                               |        Driver State (ai đang rảnh, ai đang được mời)
                               v
                         Trip Service (PostgreSQL: chuyến, trạng thái) --> Payment / Ledger
```

Đường đi **nóng** (vị trí, tìm kiếm) nằm trong bộ nhớ và chấp nhận mất mát ngắn; đường đi **quan trọng** (trạng thái chuyến, tiền) nằm trong database bền vững với nhất quán mạnh. Phân biệt rõ hai loại dữ liệu này là quyết định thiết kế số một của bài.

### 1.4 Bài viết đi qua những gì

Mục 2 là thuật ngữ. Mục 3 so sánh các chỉ mục không gian. Mục 4 thiết kế dịch vụ vị trí. Mục 5 là thuật toán ghép và tính độc quyền. Mục 6 là vòng đời chuyến. Mục 7 là code. Mục 8–9 là sự cố và vận hành, mục 10–11 là trade-off và phỏng vấn. Đọc xong bạn trình bày được thiết kế này với con số cụ thể và bảo vệ được từng lựa chọn trước các câu hỏi đào sâu.

## 2. Thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| **Spatial index** | Cấu trúc dữ liệu trả lời nhanh câu hỏi "điểm nào nằm gần/trong vùng này" | Tìm tài xế trong bán kính 2 km |
| **Space-filling curve** | Đường cong đi qua mọi ô của mặt phẳng, biến vị trí 2D thành một số 1D giữ được tính gần | Z-order (geohash), Hilbert (S2) |
| **Geohash** | Mã chuỗi base32 của một ô chữ nhật, tiền tố chung nghĩa là cùng vùng lớn | `w3gv2` ở khu vực Hà Nội |
| **Quadtree** | Cây chia mặt phẳng thành 4 ô con, chia tiếp ô quá đông | Ô trung tâm chia sâu hơn ô ngoại thành |
| **S2 / H3** | Hệ ô phân cấp phủ toàn cầu của Google (ô vuông trên khối lập phương) / Uber (lục giác) | H3 độ phân giải 9 |
| **k-ring / grid disk** | Tập các ô cách ô gốc không quá k bước | Ô gốc + 6 ô kề = k-ring 1 của H3 |
| **ETA** | Thời gian ước tính tài xế tới điểm đón, theo đường đi thực tế | 4 phút, dù chỉ cách 800 m đường chim bay |
| **Soft state** | Trạng thái tự làm mới định kỳ, mất thì tự phục hồi | Vị trí hiện tại của tài xế |
| **Dispatch / offer** | Gửi lời mời một chuyến tới một tài xế, có thời hạn trả lời | Mời trong 15 giây |

## 3. Chỉ mục không gian

Phần này trả lời câu hỏi kỹ thuật trung tâm: làm sao tìm nhanh các tài xế quanh một điểm khi họ liên tục di chuyển.

### 3.1 Vì sao không dùng index thường

Cách đầu tiên ai cũng nghĩ tới:

```sql
SELECT driver_id FROM driver_location
WHERE lat BETWEEN 21.020 AND 21.040
  AND lng BETWEEN 105.840 AND 105.860;
```

Index B-Tree trên `(lat, lng)` chỉ thu hẹp hiệu quả theo **cột đầu tiên**: nó tìm mọi tài xế có vĩ độ trong khoảng, tức một dải chạy ngang qua cả nước, rồi lọc kinh độ từng dòng. Hai điều kiện khoảng trên hai cột không dùng B-Tree hiệu quả được. Thêm vào đó, 250.000 lượt `UPDATE` mỗi giây trên bảng có index là đúng loại tải database quan hệ chịu kém nhất.

Mọi chỉ mục không gian đều giải bằng một ý: **chia mặt phẳng thành ô**, mỗi ô có một mã, tài xế được xếp vào ô chứa vị trí của họ; tìm "gần điểm P" thành tìm "trong ô của P và các ô xung quanh".

### 3.2 Geohash

**Geohash** chia đôi thế giới xen kẽ theo kinh độ và vĩ độ, mỗi lần chia cho một bit, rồi mã hoá chuỗi bit bằng base32. Mã càng dài, ô càng nhỏ; hai vị trí có chung tiền tố dài thì nằm trong cùng một ô lớn.

| Độ dài | Kích thước ô (xấp xỉ, ở xích đạo) |
|---|---|
| 5 | 4,9 km × 4,9 km |
| 6 | 1,2 km × 0,61 km |
| 7 | 153 m × 153 m |

Ưu điểm lớn: là một **chuỗi**, nên lưu được trong bất kỳ kho key-value hay index B-Tree nào, và truy vấn tiền tố là truy vấn khoảng. Redis GEO lưu vị trí trong sorted set với score là geohash 52 bit, và lệnh `GEOSEARCH` (Redis 6.2+) trả về các điểm trong bán kính.

Nhược điểm cần nói được khi phỏng vấn: **vấn đề biên**. Hai điểm cách nhau 10 m nhưng nằm hai bên ranh giới ô có thể có mã khác nhau từ ký tự đầu tiên. Vì vậy truy vấn luôn phải xét **ô của điểm và 8 ô xung quanh**, không chỉ ô của điểm. Ngoài ra ô geohash có kích thước cố định theo độ dài mã: ô ở trung tâm thành phố có thể chứa 500 tài xế, ô ở ngoại thành chứa 0.

### 3.3 Quadtree

**Quadtree** bắt đầu bằng một ô phủ cả vùng; ô nào chứa quá ngưỡng (ví dụ 100 tài xế) thì chia thành 4 ô con, đệ quy. Vùng đông được chia mịn, vùng thưa giữ ô lớn, nên mỗi ô lá có số tài xế xấp xỉ nhau. Tìm "k tài xế gần nhất" là đi xuống lá chứa điểm rồi mở rộng sang lá lân cận.

Quadtree thường nằm **trong bộ nhớ**. Điểm khó là dữ liệu di chuyển liên tục: tài xế đi từ lá này sang lá khác, lá cần chia hoặc gộp. Một cách thực dụng là dựng lại cây định kỳ (vài giây đến vài phút) từ ảnh chụp vị trí, kết hợp cập nhật tại chỗ cho di chuyển nhỏ.

### 3.4 S2 và H3

Hai hệ ô phân cấp toàn cầu được dùng rộng rãi:

- **S2** (Google): chiếu Trái Đất lên 6 mặt của một khối lập phương, chia mỗi mặt bằng quadtree, đánh số ô theo **đường cong Hilbert** (giữ tính gần tốt hơn Z-order của geohash). Mỗi ô có id 64 bit, 31 cấp độ. S2 mạnh ở việc **phủ** một vùng bất kỳ (đa giác khu vực phục vụ) bằng tập ô nhiều cấp.
- **H3** (Uber, mã nguồn mở năm 2018): phủ Trái Đất bằng **lục giác** ở 16 độ phân giải (0–15). Điểm mạnh của lục giác: **6 ô kề đều cách tâm như nhau**, không có hàng xóm "chéo góc" xa hơn như ô vuông, nên mở rộng vòng tìm kiếm (k-ring) cho vùng gần như tròn và phép phân tích theo ô (cung, cầu, giá) đồng đều hơn.

| Độ phân giải H3 | Diện tích ô (trung bình, xấp xỉ) | Cạnh lục giác (xấp xỉ) |
|---|---|---|
| 7 | 5,2 km² | 1,4 km |
| 8 | 0,74 km² | 530 m |
| 9 | 0,1 km² | 200 m |

### 3.5 So sánh và lựa chọn

| | Geohash | Quadtree | S2 | H3 |
|---|---|---|---|---|
| Hình dạng ô | Chữ nhật | Vuông, kích thước thích nghi | Gần vuông | Lục giác |
| Lưu trong KV/DB thường | Rất dễ (chuỗi) | Khó (cấu trúc cây) | Dễ (id 64 bit) | Dễ (id 64 bit) |
| Thích nghi mật độ | Không | Có | Phủ nhiều cấp | Không (chọn độ phân giải) |
| Hàng xóm | 8, khoảng cách không đều | Phụ thuộc cây | 8, không đều | 6, đều |
| Hợp với | Bắt đầu nhanh, Redis GEO | Chỉ mục trong bộ nhớ, mật độ chênh lệch lớn | Phủ vùng, truy vấn đa giác | Phân tích theo ô, tìm kiếm theo vòng |

Lựa chọn cho ShopNow Ride: **H3 độ phân giải 9** làm khoá chỉ mục trong bộ nhớ của Location Service (ô khoảng 200 m, đủ mịn để vòng đầu tiên thường đủ ứng viên ở trung tâm), và **H3 độ phân giải 7** làm đơn vị chia shard và tính cung cầu. Ở quy mô nhỏ hơn (vài chục nghìn tài xế), Redis GEO là lựa chọn đơn giản và đủ tốt.

Cho dữ liệu **tĩnh** (vùng phục vụ, địa điểm cố định), database có chỉ mục không gian thật như PostGIS (index GiST, kiểu R-tree) là công cụ đúng; điều bài này tránh là đặt dữ liệu **thay đổi 250.000 lần/giây** vào đó.

## 4. Dịch vụ vị trí

Phần này thiết kế đường đi của 250.000 cập nhật mỗi giây, từ app tài xế tới chỉ mục, và cách chia nó ra nhiều máy.

### 4.1 Từ app tới gateway

App tài xế giữ một **kết nối sống lâu** tới Driver Gateway (WebSocket hoặc gRPC streaming). Kết nối này dùng cho cả hai chiều: vị trí đi lên, lời mời chuyến đi xuống. Mở một request HTTP mới mỗi 4 giây cho mỗi tài xế tốn bắt tay TLS, pin và băng thông di động.

Mỗi cập nhật mang **số thứ tự tăng dần** do app sinh. Mạng di động có thể giao gói sai thứ tự hoặc giao một loạt gói dồn lại sau khi xe ra khỏi hầm; Location Service bỏ qua cập nhật có số thứ tự nhỏ hơn số đã thấy, để vị trí không "nhảy lùi".

### 4.2 Chỉ mục trong bộ nhớ

Location Service giữ hai cấu trúc trong bộ nhớ:

```text
 driverState:  driverId -> {lat, lng, cell, seq, updatedAt, status}
 cellIndex:    h3Cell (res 9) -> {driverId, driverId, ...}

 Cập nhật vị trí của d-17:
   1. bỏ qua nếu seq <= driverState[d-17].seq
   2. newCell = latLngToCell(lat, lng, 9)
   3. nếu newCell != oldCell: xoá d-17 khỏi cellIndex[oldCell], thêm vào cellIndex[newCell]
   4. ghi driverState[d-17]
```

Phần lớn cập nhật **không đổi ô** (xe đi 4 giây được vài chục mét trong ô 200 m), nên bước 3 hiếm khi chạy. Tài xế không gửi cập nhật quá ngưỡng (ví dụ 30 giây) bị coi là **mất tín hiệu** và loại khỏi chỉ mục tìm kiếm bởi một tác vụ quét định kỳ; họ có thể đang trong hầm, mất mạng, hoặc đã tắt app mà không báo.

Song song, mỗi cập nhật được đẩy vào **Kafka** (khoá theo `driverId` để giữ thứ tự từng tài xế) cho các bên tiêu thụ không cần thời gian thực: lưu lịch sử hành trình để tính tiền và giải quyết khiếu nại, huấn luyện mô hình ETA, phát hiện gian lận. Đường ghi Kafka này tách khỏi đường cập nhật chỉ mục: Kafka chậm không làm vị trí trong chỉ mục cũ đi.

### 4.3 Chia shard

100 MB dữ liệu vừa một máy, nhưng 250.000 cập nhật và hàng chục nghìn truy vấn mỗi giây, cộng yêu cầu sự cố một nơi không kéo cả nước, cần chia ra nhiều máy. Cách chia tự nhiên là **theo địa lý**:

- **Theo thành phố** ở mức trên cùng: mỗi thành phố (hoặc nhóm thành phố nhỏ) có cụm Location Service, Matching và Driver State riêng. Chuyến đi gần như không bao giờ vượt thành phố, nên hầu hết truy vấn nằm gọn trong một cụm. Đây cũng là ranh giới cô lập sự cố.
- **Theo ô H3 cấp thô** trong một thành phố lớn: mỗi shard phụ trách một tập ô độ phân giải 7. Ô được gán cho shard bằng consistent hashing (xem bài [Consistent hashing](system-design-consistent-hashing)) để thêm bớt máy chỉ di chuyển một phần ô.

Hai hệ quả cần xử lý. Thứ nhất, **truy vấn ở gần ranh giới shard** cần hỏi nhiều shard: vòng k-ring của điểm đón có thể chứa ô của shard bên cạnh; Matching gửi truy vấn song song tới mọi shard sở hữu các ô trong vòng rồi gộp. Thứ hai, **shard nóng**: ô trung tâm vào giờ tan tầm hay khu vực sân vận động sau trận đấu có mật độ gấp hàng chục lần ngoại ô. Gán ô cho shard theo **tải đo được** (không chỉ theo số ô), và tách ô nóng xuống độ phân giải mịn hơn khi cần.

Uber từng mô tả việc dùng **Ringpop** (thư viện mã nguồn mở năm 2015, kết hợp gossip SWIM với consistent hashing) để các instance dịch vụ dispatch tự chia nhau không gian khoá mà không cần điều phối trung tâm. Ý tưởng chung đáng nhớ: dữ liệu mềm, chia theo khoá địa lý, mỗi node biết node nào sở hữu khoá nào.

### 4.4 Một shard chết thì sao

Vì vị trí là trạng thái mềm, Location Service **không cần nhân bản đồng bộ**. Khi một node chết:

1. Ô của nó được gán lại cho node khác (qua consistent hashing hoặc bộ điều phối).
2. Node mới bắt đầu với chỉ mục rỗng cho các ô đó.
3. Trong vòng **một chu kỳ cập nhật** (4 giây), mọi tài xế đang hoạt động trong vùng đã gửi vị trí mới, chỉ mục đầy trở lại.

Cái giá là vài giây khu vực đó "không có xe" trên bản đồ và yêu cầu đặt xe bị chậm. So với chi phí nhân bản đồng bộ 250.000 lượt ghi mỗi giây, đây là đánh đổi hợp lý. Nếu muốn rút ngắn khoảng trống, node mới có thể nạp nhanh vị trí gần nhất từ Kafka (đọc vài giây cuối của luồng).

## 5. Ghép tài xế

Phần này thiết kế đường đi từ lúc khách bấm "Đặt xe" tới lúc một tài xế nhận chuyến, với hai yêu cầu cứng: nhanh và không bao giờ ghép trùng.

### 5.1 Tìm ứng viên

1. Tính ô H3 của điểm đón, lấy **k-ring 1** (ô gốc và 6 ô kề, bán kính khoảng 400–600 m ở độ phân giải 9).
2. Hỏi Location Service các tài xế trong những ô đó, lọc: đang `AVAILABLE`, đúng loại xe, cập nhật gần đây.
3. Chưa đủ số ứng viên tối thiểu (ví dụ 10)? Mở rộng **k = 2, 3...** tới bán kính tối đa (ví dụ 5 km). Vẫn không có thì báo khách "không có xe".
4. Với các ứng viên, hỏi **ETA thực tế** từ dịch vụ routing (đường đi, một chiều, tắc đường), không dùng khoảng cách đường chim bay: tài xế cách 300 m nhưng ở bên kia sông có thể mất 15 phút.
5. Xếp hạng theo ETA, kết hợp các yếu tố khác (tỉ lệ nhận chuyến, đánh giá, công bằng phân phối chuyến).

Gọi routing cho 30 ứng viên mỗi yêu cầu, ở 1.000 yêu cầu/giây, là 30.000 lượt tính đường mỗi giây. Hai kỹ thuật giảm tải: lọc trước bằng khoảng cách đường chim bay (chỉ lấy 10 gần nhất để tính ETA), và cache ETA xấp xỉ giữa các cặp ô trong vài phút.

### 5.2 Gửi lời mời độc quyền

Ứng viên tốt nhất nhận lời mời, có **15 giây** để trả lời. Hai bất biến phải giữ:

- Một tài xế không nhận hai lời mời cùng lúc (nếu không, họ có thể chấp nhận cả hai).
- Một chuyến chỉ có một tài xế được mời tại một thời điểm (với chiến lược mời tuần tự) và chỉ một tài xế được gán.

Cả hai quy về **chuyển trạng thái có điều kiện** (*compare-and-set*) trên trạng thái tài xế:

```text
 AVAILABLE --mời (CAS)--> OFFERED(tripId, hết hạn lúc t+15s) --chấp nhận--> ON_TRIP
     ^                          |  từ chối / hết hạn
     +--------------------------+
```

Chuyển `AVAILABLE → OFFERED` chỉ thành công nếu trạng thái hiện tại **đúng là** `AVAILABLE`. Hai Matching instance cùng chọn tài xế d-17 cho hai chuyến khác nhau: chỉ một bên CAS thành công, bên kia chuyển sang ứng viên tiếp theo. Trạng thái `OFFERED` có thời hạn; quá hạn mà không có phản hồi thì tự trở về `AVAILABLE` (lazy, kiểm tra khi đọc, hoặc job quét).

Chấp nhận chuyến là một chuyển trạng thái quan trọng, phải **bền vững**: Trip Service ghi `trip.driver_id = d-17, status = ACCEPTED` vào PostgreSQL với điều kiện `status = 'SEARCHING'` (chuyến chưa được ai nhận), trong cùng thao tác xác nhận tài xế đang giữ lời mời của chính chuyến này. Đây là nơi duy nhất trong luồng cần nhất quán mạnh và lưu bền.

```flow
title: Ghép tài xế với lời mời độc quyền
actors: Matching, DriverState, DriverApp, TripService
Matching -> DriverState: CAS d-17: AVAILABLE -> OFFERED(trip t-55, 15 s) | Matching khác cũng chọn d-17 sẽ CAS thất bại.
DriverState --> Matching: ok
Matching -> DriverApp: offer(t-55, điểm đón, ETA 4 phút) | Qua kết nối sống lâu của Driver Gateway.
DriverApp -> TripService: accept(t-55, offer của d-17)
TripService -> TripService: UPDATE trip SET driver=d-17, status=ACCEPTED WHERE status=SEARCHING | Bền vững, có điều kiện.
TripService -> DriverState: d-17: OFFERED(t-55) -> ON_TRIP
TripService --> DriverApp: đã nhận chuyến
note: Nếu tài xế từ chối hoặc hết 15 giây, d-17 về AVAILABLE và Matching mời ứng viên kế tiếp
```

### 5.3 Ghép tham lam hay ghép theo lô

Cách ở trên là **tham lam** (*greedy*): mỗi yêu cầu lấy tài xế tốt nhất **cho nó** ngay khi tới. Nhanh, đơn giản, nhưng không tối ưu toàn cục:

```text
 Khách A đặt trước, Khách B đặt sau 1 giây.
 Tài xế X: cách A 2 phút, cách B 3 phút.  Tài xế Y: cách A 4 phút, cách B 12 phút.
 Tham lam: A nhận X (2'), B nhận Y (12')  -> tổng 14 phút chờ
 Theo lô:  A nhận Y (4'), B nhận X (3')   -> tổng 7 phút chờ
```

**Ghép theo lô** gom các yêu cầu trong một khu vực trong một cửa sổ ngắn (1–2 giây), giải **bài toán phân công** (ghép mỗi khách với một tài xế sao cho tổng chi phí nhỏ nhất, ví dụ bằng thuật toán Hungarian hoặc các heuristic nhanh hơn cho bài lớn) rồi gửi lời mời. Đổi lại thêm 1–2 giây chờ cho mỗi yêu cầu và độ phức tạp tính toán. Thực tế nhiều hệ thống kết hợp: tham lam khi cung dồi dào, theo lô khi cung khan hiếm (giờ cao điểm), vì đó là lúc tối ưu toàn cục đáng giá nhất.

### 5.4 Cung, cầu và giá

Định giá động nằm ngoài phạm vi, nhưng dữ liệu của nó đến từ đúng thiết kế này: đếm **số tài xế rảnh** và **số yêu cầu** theo từng ô H3 độ phân giải 7 trong cửa sổ trượt vài phút (stream processing trên luồng Kafka vị trí và luồng yêu cầu), tỉ lệ cầu trên cung của ô là đầu vào cho hệ số giá. Lục giác của H3 làm phép làm mịn giữa các ô kề (ô có giá cao không nằm sát ô giá thấp một cách đột ngột) đơn giản hơn.

## 6. Vòng đời chuyến và tiền

Phần này nối phần thời gian thực với phần bền vững: chuyến đi và thanh toán.

Trip Service lưu chuyến trong PostgreSQL với máy trạng thái `SEARCHING → ACCEPTED → ARRIVED → IN_PROGRESS → COMPLETED` (cùng các nhánh `CANCELLED_BY_RIDER`, `CANCELLED_BY_DRIVER`, `NO_DRIVER`). Mọi chuyển trạng thái là `UPDATE ... WHERE status = <trạng thái mong đợi>` và **idempotent**: app tài xế mất mạng rồi gửi lại "đã đón khách" không làm hỏng gì.

Trong chuyến, vị trí tài xế được đẩy tới app khách qua kênh thời gian thực; Location Service phát sự kiện vị trí của tài xế đang có chuyến tới kênh của chuyến đó. Lịch sử hành trình (từ Kafka) dùng để tính quãng đường thực tế cho giá cước và làm bằng chứng khi khách khiếu nại đi vòng.

Tiền đi theo mẫu **giữ rồi thu** của bài [Sổ cái thanh toán](system-design-payment-ledger): khi đặt chuyến, giữ một khoản theo giá ước tính trên thẻ hoặc ví; khi hoàn thành, thu số tiền thực tế và giải phóng phần thừa; chuyến bị huỷ thì giải phóng toàn bộ (hoặc thu phí huỷ). Tách thanh toán khỏi đường đi nóng: tài xế không phải chờ cổng thanh toán trả lời mới bắt đầu chuyến tiếp theo.

## 7. Code minh hoạ

Phần này cho hai đoạn: chỉ mục ô H3 trong bộ nhớ với tìm kiếm mở rộng theo vòng, và CAS trạng thái tài xế bằng Lua trên Redis.

Đoạn đầu là lõi của Location Service, dùng thư viện `com.uber:h3` (API phiên bản 4: `latLngToCell`, `gridDisk`). Để ý việc bỏ qua cập nhật cũ theo `seq` và việc chỉ sửa chỉ mục ô khi tài xế thực sự đổi ô.

```java
public final class DriverCellIndex {
    private static final int RES = 9;
    private final H3Core h3 = H3Core.newInstance();
    private final ConcurrentHashMap<String, DriverPos> drivers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Set<String>> cells = new ConcurrentHashMap<>();

    public void update(String driverId, double lat, double lng, long seq, Instant at) {
        long cell = h3.latLngToCell(lat, lng, RES);
        drivers.compute(driverId, (id, old) -> {
            if (old != null && seq <= old.seq()) return old;                 // gói đến muộn: bỏ qua
            if (old == null || old.cell() != cell) {
                if (old != null) cells.getOrDefault(old.cell(), Set.of()).remove(id);
                cells.computeIfAbsent(cell, c -> ConcurrentHashMap.newKeySet()).add(id);
            }
            return new DriverPos(lat, lng, cell, seq, at);
        });
    }

    /** Mở rộng vòng cho tới khi đủ ứng viên hoặc chạm bán kính tối đa. */
    public List<String> nearby(double lat, double lng, int wanted, int maxK, Instant freshAfter) {
        long origin = h3.latLngToCell(lat, lng, RES);
        Set<String> found = new LinkedHashSet<>();
        for (int k = 1; k <= maxK && found.size() < wanted; k++) {
            for (long c : h3.gridDisk(origin, k)) {                          // gồm cả các vòng trong
                for (String id : cells.getOrDefault(c, Set.of())) {
                    DriverPos p = drivers.get(id);
                    if (p != null && p.at().isAfter(freshAfter)) found.add(id); // loại tài xế mất tín hiệu
                }
            }
        }
        return List.copyOf(found);
    }

    record DriverPos(double lat, double lng, long cell, long seq, Instant at) {}
}
```

`gridDisk(origin, k)` trả về mọi ô trong bán kính k, gồm cả các vòng nhỏ hơn, nên vòng lặp quét lại ô cũ khi mở rộng; `LinkedHashSet` loại trùng. Bản tối ưu dùng `gridRing` (chỉ vòng ngoài cùng) cho mỗi bước. Việc lọc trạng thái `AVAILABLE` và loại xe diễn ra ở Matching, dựa trên Driver State.

Đoạn thứ hai là CAS trạng thái tài xế. Nếu Driver State đặt trong Redis, script Lua đảm bảo kiểm tra và ghi là **một thao tác nguyên tử** (xem bài [Nguyên tử trong Redis](redis-atomicity-lua)):

```lua
-- KEYS[1] = driver:{d-17}:state   ARGV: tripId, ttlSeconds
local cur = redis.call('HGET', KEYS[1], 'status')
if cur ~= 'AVAILABLE' then
  return 0                                   -- đã bị mời hoặc đang chở khách
end
redis.call('HSET', KEYS[1], 'status', 'OFFERED', 'trip', ARGV[1])
redis.call('HSET', KEYS[1], 'offerExpiresAt', redis.call('TIME')[1] + tonumber(ARGV[2]))
return 1
```

Script dùng đồng hồ của Redis (`TIME`) cho thời hạn lời mời, để các Matching instance không phụ thuộc đồng hồ của nhau. CAS trên Redis đủ cho **lời mời** (trạng thái ngắn hạn, sai thì chỉ tốn một lời mời); việc **gán chuyến** cuối cùng vẫn được xác nhận bằng `UPDATE` có điều kiện trong PostgreSQL như ở mục 5.2, vì Redis có thể mất dữ liệu khi failover.

## 8. Sự cố và cách hệ thống phản ứng

Các tình huống dưới đây là minh hoạ tổng hợp từ những kiểu lỗi đặc trưng của hệ thống định vị thời gian thực.

### 8.1 Deploy gateway làm tài xế biến mất

- **Triệu chứng:** sau mỗi lần deploy Driver Gateway, khu vực trung tâm "hết xe" trên bản đồ khoảng 1 phút, tỉ lệ `NO_DRIVER` tăng vọt.
- **Nguyên nhân:** gateway đóng đồng loạt hàng chục nghìn kết nối; app tài xế kết nối lại cùng lúc, gateway mới quá tải bắt tay TLS, nhiều tài xế không gửi được vị trí quá 30 giây và bị loại khỏi chỉ mục.
- **Cách sửa:** đóng kết nối dần dần khi tắt instance; app kết nối lại với backoff có jitter; ngưỡng "mất tín hiệu" tính đến trạng thái deploy, hoặc giữ tài xế trong chỉ mục với cờ "chưa xác nhận" thêm một khoảng ngắn.

### 8.2 Một tài xế nhận hai chuyến

- **Triệu chứng:** hai khách cùng được báo tài xế d-17 đang tới.
- **Nguyên nhân:** kiểm tra `status == AVAILABLE` rồi ghi `OFFERED` bằng hai lệnh riêng; hai Matching instance cùng đọc `AVAILABLE` trước khi bên nào kịp ghi.
- **Cách phát hiện:** bất biến "một tài xế có tối đa một chuyến ở trạng thái ACCEPTED/IN_PROGRESS", kiểm tra bằng truy vấn định kỳ và ràng buộc unique có điều kiện (partial unique index trên `driver_id` với các trạng thái đang hoạt động).
- **Cách sửa:** CAS nguyên tử; ràng buộc trong database làm lưới an toàn cuối cùng.

### 8.3 Vị trí nhảy và giả mạo

- **Triệu chứng:** xe "bay" qua sông trong 4 giây; một nhóm tài xế luôn xuất hiện sát điểm đón của khu vực có giá cao.
- **Nguyên nhân:** GPS sai số trong khu nhà cao tầng; hoặc tài xế dùng app giả lập vị trí.
- **Cách sửa:** lọc cập nhật có vận tốc ngầm định phi lý; khớp vị trí vào đường (*map matching*) cho hiển thị và tính quãng đường; luồng phát hiện gian lận trên dữ liệu lịch sử.

### 8.4 Sự kiện đông người

- **Triệu chứng:** 50.000 người rời sân vận động cùng lúc; shard sở hữu vài ô quanh sân CPU 100%, các yêu cầu khác cùng shard chậm theo.
- **Nguyên nhân:** chia shard theo ô với tải đồng đều trung bình; một vài ô nhận tải gấp trăm lần trong 30 phút.
- **Cách sửa:** gán lại ô nóng cho shard riêng theo tải đo được; biết trước lịch sự kiện thì tách sẵn; hạn chế tần suất truy vấn bản đồ của khách trong vùng nóng (dữ liệu bản đồ chấp nhận cũ hơn).

## 9. Vận hành production

| Chỉ số | Ý nghĩa |
|---|---|
| Tốc độ cập nhật vị trí nhận được theo thành phố, so với số tài xế trực tuyến | Phát hiện gateway hoặc app có vấn đề |
| Độ tuổi vị trí p99 trong chỉ mục | Vị trí có còn "tươi" |
| Latency truy vấn gần p99 theo shard | Phát hiện shard nóng |
| Thời gian ghép (đặt → có tài xế nhận) p50/p95 | Trải nghiệm khách, chỉ số kinh doanh chính |
| Tỉ lệ `NO_DRIVER`, tỉ lệ tài xế từ chối hoặc để hết hạn lời mời | Cung thiếu hay ghép kém |
| Sai số ETA (dự đoán so với thực tế) | Chất lượng xếp hạng ứng viên |
| Số vi phạm bất biến "một tài xế, một chuyến" | Phải bằng 0 |

Kiến trúc **theo ô** (cell-based) theo thành phố còn là công cụ vận hành: triển khai phiên bản mới cho một thành phố nhỏ trước, quan sát, rồi mới mở rộng; sự cố ở một cụm chỉ ảnh hưởng thành phố đó.

## 10. Trade-off

| Quyết định | Lựa chọn | Đổi lại |
|---|---|---|
| Lưu vị trí hiện tại | Bộ nhớ, không nhân bản đồng bộ | Mất vài giây dữ liệu khi node chết |
| Chỉ mục | H3 độ phân giải 9 | Không thích nghi mật độ; bù bằng mở rộng vòng |
| Chia shard | Thành phố, rồi ô thô theo tải | Truy vấn gần ranh giới hỏi nhiều shard |
| Khoảng cách | ETA theo đường đi | Gọi routing tốn kém, cần cache và lọc trước |
| Ghép | Tham lam, theo lô khi khan hiếm | Thêm 1–2 giây chờ khi theo lô |
| Độc quyền | CAS cho lời mời, UPDATE có điều kiện cho gán chuyến | Hai tầng trạng thái phải đồng bộ cẩn thận |
| Tần suất cập nhật | 4 giây | Ngắn hơn thì tươi hơn nhưng tốn pin, băng thông, tải ghi |

Khi nào thiết kế này **quá mức**: dịch vụ giao hàng nội thành với vài nghìn shipper, cập nhật mỗi 15–30 giây, có thể chỉ cần Redis GEO, một Matching instance và PostgreSQL. Bắt đầu đơn giản và để số liệu đo được quyết định khi nào cần chia shard.

## 11. Góc phỏng vấn

:::interview "Thiết kế hệ thống tìm và ghép tài xế cho ứng dụng gọi xe"
**Trả lời tốt:** Chốt yêu cầu và ước lượng: 1 triệu tài xế × cập nhật mỗi 4 giây = 250.000 lượt ghi/giây, trạng thái hiện tại chỉ khoảng 100 MB, nên vị trí là trạng thái mềm trong bộ nhớ, không vào database bền vững. Giải thích vì sao B-Tree trên lat/lng không đủ, so sánh geohash (vấn đề biên, xét 9 ô), quadtree (thích nghi mật độ), H3 (lục giác, hàng xóm đều) và chọn có lý do. Chia shard theo thành phố rồi theo ô thô, xử lý truy vấn ở ranh giới và shard nóng; node chết thì chỉ mục tự đầy lại sau một chu kỳ cập nhật. Ghép: mở rộng vòng, xếp hạng theo ETA thật, lời mời độc quyền bằng CAS có hạn, gán chuyến bằng UPDATE có điều kiện trong database. Nhắc ghép theo lô khi khan hiếm và thanh toán giữ rồi thu.

**Bị trừ điểm:** ghi mỗi cập nhật vị trí vào PostgreSQL; tìm gần bằng khoảng cách đường chim bay trên toàn bảng; không nhắc vấn đề biên của geohash; kiểm tra rồi ghi trạng thái tài xế bằng hai lệnh riêng; một cụm toàn cầu không có ranh giới cô lập sự cố.
:::

Câu hỏi nối tiếp hay gặp: "Khách muốn thấy các xe gần mình trên bản đồ ngay khi mở app, 50.000 lượt mỗi giây, xử lý thế nào?" Trả lời tốt: đây là truy vấn đọc chấp nhận dữ liệu cũ vài giây, nên tính sẵn ảnh chụp tài xế theo ô mỗi 2–3 giây, phục vụ từ cache (thậm chí làm tròn vị trí để tăng tỉ lệ trúng cache và bảo vệ quyền riêng tư tài xế), tách hẳn khỏi đường truy vấn của Matching.

## Key takeaways

- Vị trí hiện tại là trạng thái mềm: nhỏ (cỡ 100 MB) nhưng ghi rất nhiều; giữ trong bộ nhớ, mất thì tự đầy lại sau một chu kỳ.
- B-Tree không trả lời tốt truy vấn hai chiều; chia mặt phẳng thành ô: geohash phải xét 9 ô, H3 có 6 hàng xóm cách đều.
- Chia shard theo thành phố rồi theo ô thô theo tải đo được; truy vấn gần ranh giới hỏi nhiều shard, ô nóng tách riêng.
- Xếp hạng ứng viên theo ETA đường đi, không theo khoảng cách chim bay; ghép theo lô đáng giá khi cung khan hiếm.
- Độc quyền bằng CAS có hạn cho lời mời và UPDATE có điều kiện trong database cho gán chuyến; bất biến một tài xế một chuyến.
- Đường nóng chấp nhận mất mát ngắn; chuyến và tiền đi đường bền vững, nhất quán mạnh, tách khỏi đường nóng.
