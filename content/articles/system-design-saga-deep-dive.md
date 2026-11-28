---
id: art-system-design-saga-deep-dive
slug: system-design-saga-deep-dive
title: "Saga chuyên sâu: máy trạng thái bền, timeout, kết quả không rõ, đổi phiên bản và vận hành"
summary: "Đưa saga lên production: nhật ký bước, deadline và trạng thái không rõ, hợp đồng participant (inbox, huỷ tới trước lệnh), saga đồng thời, đổi phiên bản khi đang chạy, workflow engine, case study."
topic: system-design
subtopic: "Chuyên gia"
level: expert
readTimeMin: 47
tags: [saga, orchestration, compensation, state-machine, temporal, workflow]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-71, q-system-design-72]
relatedArticles: [system-design-saga-outbox, system-design-distributed-transactions]
---

Vẽ một saga trên bảng trắng rất dễ: bốn ô, bốn mũi tên, bốn bù trừ. Chạy nó trên production với hàng trăm nghìn đơn mỗi ngày thì khác: message tới hai lần, phản hồi tới sau khi đã hết hạn chờ, lệnh huỷ tới trước lệnh thực hiện, khách bấm "huỷ đơn" giữa lúc saga đang thanh toán, một bản deploy đổi thứ tự bước trong khi 4.000 saga cũ vẫn đang chạy, và cổng thanh toán chậm 30 giây làm hàng nghìn saga cùng bù trừ một khoản tiền thực ra đã được trừ. Bài [Saga và transactional outbox](system-design-saga-outbox) đã trình bày cấu trúc saga, orchestration và choreography, bảng trạng thái, bù trừ và các biện pháp chống thiếu isolation. Bài này tiếp tục từ đó, đi vào những gì làm một saga **đúng khi mọi thứ hỏng cùng lúc** và **vận hành được** trong nhiều năm.

## 1. Tổng quan: saga trên production là gì và tại sao khó

Mục này trả lời: những gì bản thiết kế saga trên bảng trắng bỏ qua, một saga production cần những thành phần nào, và khi nào nên dùng workflow engine thay vì tự viết.

### 1.1 Vấn đề cần giải quyết

Saga đặt hàng của **ShopNow** (giữ hàng → tạo đơn `PENDING` → giữ chỗ vận chuyển → thu tiền → xác nhận) đã chạy sáu tháng theo thiết kế của bài saga và outbox. Đối soát cuối quý tìm ra bốn loại sai lệch, không loại nào là lỗi của một dòng code cụ thể:

- **2.140 đơn bị huỷ nhưng khách vẫn bị trừ tiền.** Trong một đợt cổng thanh toán chậm (phản hồi sau 25–40 giây), bước "thu tiền" hết thời gian chờ 20 giây của saga. Saga coi đó là thất bại, chạy bù trừ: trả hàng, huỷ đơn. Cổng thanh toán vẫn hoàn tất giao dịch sau đó.
- **Hàng bị giữ mãi.** Lệnh bù trừ "trả hàng" tới inventory service **trước** lệnh "giữ hàng" (lệnh giữ hàng bị chậm trên hàng đợi). Inventory trả lời "không có gì để trả", rồi lệnh giữ hàng tới và được thực hiện. Không ai trả lại phần giữ này.
- **Khách huỷ đơn nhưng đơn vẫn được giao.** Khách bấm "huỷ" lúc saga đang ở bước thu tiền. API huỷ đổi đơn sang `CANCELLED`; saga nhận "thu tiền thành công" ngay sau đó và chuyển đơn sang `CONFIRMED`, ghi đè trạng thái huỷ.
- **Sau một lần deploy, 600 saga kẹt.** Bản mới thêm bước "kiểm tra gian lận" trước bước thu tiền. Các saga đang chạy theo định nghĩa cũ nhận phản hồi mà code mới không hiểu; chúng đứng yên ở trạng thái `RUNNING` cho tới khi có người phát hiện ba ngày sau.

### 1.2 Saga production là gì

Ở mức khái niệm, **saga** là chuỗi transaction cục bộ với bù trừ cho các bước trước điểm không quay lui (pivot). Ở mức production, một saga là một **máy trạng thái bền**, chạy dài, giao tiếp qua message không tin cậy, và phải chịu được mọi kiểu xen kẽ của sự kiện. Nó gồm năm phần, mỗi phần trả lời một nhóm sự cố ở mục 1.1:

1. **Định nghĩa có phiên bản**: danh sách bước, bù trừ, pivot, timeout của từng bước; mỗi saga đang chạy gắn với đúng một phiên bản định nghĩa.
2. **Trạng thái và nhật ký bước bền**: saga đang ở đâu, từng bước đã gửi gì, nhận gì, lúc nào, bao nhiêu lần.
3. **Hợp đồng với participant**: mọi lệnh có định danh, idempotent; có lệnh hỏi trạng thái; huỷ được xử lý đúng kể cả khi tới trước lệnh gốc.
4. **Thời gian**: deadline cho từng bước, bộ hẹn giờ bền, và một trạng thái **không rõ** tách biệt với **thất bại**.
5. **Vận hành**: metric theo trạng thái, phát hiện saga kẹt, công cụ can thiệp có kiểm soát, đối soát.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới hồ sơ xin cấp phép xây nhà đi qua nhiều phòng ban. Hồ sơ có **số hồ sơ** (định danh), một **phiếu theo dõi** ghi rõ đã qua phòng nào, ngày nào, kết quả gì (nhật ký bước), và **thời hạn** cho từng phòng. Khi một phòng không trả lời đúng hạn, cán bộ không tự kết luận "bị từ chối", mà gọi điện hỏi "hồ sơ số này anh đã xử lý chưa" (hỏi trạng thái). Khi quy trình đổi (thêm một phòng), hồ sơ nộp trước ngày đổi vẫn đi theo quy trình cũ.

Phép so sánh đúng ở cả năm phần. Nó chỉ thiếu tốc độ và quy mô: hệ thống thật có hàng trăm nghìn "hồ sơ" mỗi ngày, mỗi phòng ban có thể nhận cùng một giấy tờ hai lần, và không có cán bộ nào ngồi xem từng phiếu: mọi quy tắc phải nằm trong code.

**Vị trí trong hệ thống.**

```text
                 ┌─────────────────────── Order service ────────────────────────┐
 Checkout ──▶    │ Saga orchestrator                                            │
                 │   saga_instance (trạng thái, phiên bản định nghĩa, version)  │
                 │   saga_step     (nhật ký từng lệnh/phản hồi, attempt, hạn)   │
                 │   outbox ──▶ Kafka "*-commands"     timers (deadline)        │
                 │   inbox  ◀── Kafka "saga-replies"                            │
                 └──────────────┬──────────────────────────────┬───────────────┘
                                ▼                              ▼
                 Inventory (inbox + tombstone)     Payment (inbox, GET status by key)
```

### 1.3 Dùng để làm gì

Mọi luồng nghiệp vụ dài qua nhiều service có bước cần huỷ cả luồng khi thất bại:

- **Đặt hàng** với tồn kho, vận chuyển, thanh toán.
- **Hoàn tiền và đổi trả**: nhận hàng trả về, kiểm định, hoàn tiền, cập nhật tồn kho.
- **Đặt vé, đặt phòng**: giữ chỗ, thanh toán, xuất vé, gửi xác nhận.
- **Mở tài khoản người bán**: xác minh giấy tờ, tạo ví, cấp quyền, ký hợp đồng.
- **Di chuyển dữ liệu nghiệp vụ dài** giữa các hệ thống (chuyển người bán giữa các cell).

### 1.4 Tự viết orchestrator hay dùng workflow engine

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Choreography (sự kiện, không bộ điều phối) | Không có thành phần trung tâm | Logic rải rác, khó thấy saga đang ở đâu, khó đổi thứ tự | Phản ứng phụ đơn giản, ít bước |
| **Orchestrator tự viết** trên database + outbox | Toàn quyền kiểm soát, không thêm hạ tầng, dữ liệu cùng chỗ | Tự làm timer, nhật ký, phiên bản, công cụ vận hành | Vài loại saga, đội hiểu rõ mô hình |
| **Workflow engine** (Temporal, Camunda, AWS Step Functions) | Có sẵn trạng thái bền, timer, retry, lịch sử, công cụ xem | Hạ tầng mới, mô hình lập trình mới (ràng buộc tất định), phụ thuộc | Nhiều loại workflow dài, cần công cụ vận hành mạnh |

**Khi nào không nên dùng saga:**

- **Không có bước nào cần huỷ cả luồng**: chỉ là "làm A rồi cập nhật B sau": outbox và consumer idempotent đủ (bài [Giao dịch phân tán](system-design-distributed-transactions)).
- **Dữ liệu nên nằm cùng một database**: transaction cục bộ đơn giản hơn mọi saga.
- **Cần cô lập chặt** (người khác không được thấy trạng thái dở dang) và các bên hỗ trợ XA: cân nhắc 2PC.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Saga và transactional outbox](system-design-saga-outbox) (cấu trúc, pivot, bảng trạng thái, chống thiếu isolation), [Giao dịch phân tán](system-design-distributed-transactions), [Idempotency](system-design-idempotency).

- **Mục 2**: thuật ngữ và mô hình tư duy "mọi xen kẽ đều sẽ xảy ra".
- **Mục 3**: saga như máy trạng thái có nhật ký bước, deadline và trạng thái không rõ, hợp đồng phía participant (inbox, tombstone, hỏi trạng thái), thiết kế bù trừ không bao giờ thất bại vĩnh viễn, saga đồng thời trên cùng thực thể, đổi phiên bản định nghĩa, mô hình durable execution của workflow engine.
- **Mục 4**: cài đặt cho ShopNow: schema, định nghĩa saga có phiên bản, vòng xử lý phản hồi và timer, xử lý kết quả không rõ của thanh toán, participant inventory có tombstone, huỷ đơn giữa chừng bằng tín hiệu, cùng saga viết bằng Temporal, test bằng tiêm lỗi ở mọi ranh giới.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: metric, phát hiện saga kẹt, công cụ can thiệp, đối soát, và một case study sự cố.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn thiết kế được một saga không làm sai dữ liệu dưới message trùng, message đảo thứ tự, timeout và deploy, và vận hành được nó với công cụ thay vì đọc log.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy để kiểm tra một thiết kế saga.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Saga instance** | Một lần chạy cụ thể của saga | Saga cho đơn 5001 |
| **Saga definition** | Danh sách bước, bù trừ, pivot, timeout; có phiên bản | `order-saga@v3` |
| **Step record** | Bản ghi của một lần gửi lệnh tới participant và kết quả | `CHARGE`, attempt 2, `UNKNOWN` |
| **Command id** | Định danh duy nhất của một lệnh, dùng làm idempotency key ở participant | `5001:CHARGE` |
| **Deadline** | Thời điểm mà nếu chưa có phản hồi thì saga phải hành động | Thu tiền: 20 giây |
| **Unknown outcome** | Không biết participant đã thực hiện lệnh hay chưa | Timeout sau khi đã gửi `Charge` |
| **Status query** | Lệnh hỏi participant "lệnh có id X kết quả thế nào" | `GET /payments?key=5001:CHARGE` |
| **Inbox** | Bảng ở participant lưu id các lệnh đã xử lý để chống xử lý lặp | `inbox(command_id PRIMARY KEY)` |
| **Tombstone** | Dấu "đã huỷ" ghi lại khi huỷ tới trước lệnh gốc, để từ chối lệnh gốc tới sau | Giữ hàng tới sau trả hàng bị từ chối |
| **Signal** | Sự kiện từ bên ngoài gửi vào saga đang chạy | Khách bấm huỷ đơn |
| **Durable execution** | Mô hình của workflow engine: code workflow được ghi lại và phát lại để khôi phục trạng thái | Temporal |

**Mô hình tư duy: mọi xen kẽ đều sẽ xảy ra.**

```text
 Với mỗi bước, giả định TẤT CẢ các điều sau đều sẽ xảy ra trên production:
   lệnh tới participant 0, 1 hoặc nhiều lần          → participant idempotent theo command id
   phản hồi tới 0, 1 hoặc nhiều lần, bất kỳ lúc nào  → orchestrator bỏ qua phản hồi trùng/lỗi thời
   phản hồi tới SAU khi đã hết hạn chờ              → hết hạn ≠ thất bại: trạng thái UNKNOWN
   lệnh huỷ tới TRƯỚC lệnh gốc                      → tombstone ở participant
   orchestrator chết giữa mọi cặp thao tác          → trạng thái + outbox cùng transaction
   tín hiệu bên ngoài (huỷ) tới giữa hai bước        → saga là nơi duy nhất đổi trạng thái thực thể
   code được deploy khi saga đang chạy              → phiên bản định nghĩa gắn với instance

 Một thiết kế saga đúng khi, với mọi tổ hợp ở trên, kết quả cuối vẫn hợp lệ hoặc được đánh dấu cần xử lý.
```

Bốn sự cố ở mục 1.1 tương ứng bốn dòng trong bảng: hết hạn bị coi là thất bại, huỷ tới trước lệnh gốc, tín hiệu bên ngoài sửa trạng thái ngoài saga, và deploy không gắn phiên bản.

## 3. Cơ chế hoạt động

Mục này đi qua bảy cơ chế: saga như máy trạng thái có nhật ký, deadline và trạng thái không rõ, hợp đồng phía participant, bù trừ không được phép thất bại, saga đồng thời trên cùng thực thể, đổi phiên bản định nghĩa, và durable execution.

### 3.1 Saga như máy trạng thái có nhật ký bước

Bảng `order_sagas` của bài saga và outbox lưu **một dòng** cho mỗi saga: bước hiện tại và trạng thái. Đủ để chạy, nhưng không đủ để trả lời các câu hỏi vận hành: "bước thu tiền đã được gửi mấy lần, lúc nào, phản hồi gì", "saga này đổi từ RUNNING sang COMPENSATING vì sao". Saga production tách làm hai:

- **`saga_instance`**: trạng thái tổng (`RUNNING`, `WAITING_UNKNOWN`, `COMPENSATING`, `COMPLETED`, `COMPENSATED`, `NEEDS_ATTENTION`), bước hiện tại, phiên bản định nghĩa, cột `version` cho optimistic locking, dữ liệu đầu vào.
- **`saga_step`**: **mỗi lần** gửi lệnh một dòng: tên bước, loại (`ACTION` hay `COMPENSATION`), command id, số lần thử, thời điểm gửi, deadline, kết quả (`PENDING`, `SUCCEEDED`, `FAILED`, `UNKNOWN`), phản hồi thô.

Vòng xử lý của orchestrator là một hàm thuần **(trạng thái hiện tại, sự kiện) → (trạng thái mới, danh sách lệnh)**:

1. Nhận sự kiện: phản hồi từ participant, hết hạn của một bộ hẹn giờ, hoặc tín hiệu bên ngoài.
2. Trong **một transaction**: khoá dòng `saga_instance` (hoặc kiểm tra `version`), đọc trạng thái và các bước.
3. Gọi hàm quyết định của **đúng phiên bản định nghĩa** của instance đó.
4. Ghi trạng thái mới, cập nhật/ghi các dòng `saga_step`, ghi các lệnh mới vào outbox, đặt bộ hẹn giờ mới.
5. Commit. Lệnh chỉ rời orchestrator (qua relay của outbox) sau khi trạng thái đã bền.

Hàm quyết định thuần (không gọi mạng, không đọc đồng hồ trực tiếp, nhận thời gian qua tham số) có ba lợi ích lớn: test được bằng bảng tổ hợp mà không cần hạ tầng; phát lại được để điều tra sự cố ("với chuỗi sự kiện này, saga quyết định gì"); và hành vi chỉ phụ thuộc phiên bản định nghĩa.

**Hệ quả thực tế:** nhật ký bước biến "saga đang ở đâu và vì sao" từ việc đọc log của năm service thành một truy vấn SQL; hàm quyết định thuần biến logic saga thành thứ test được đầy đủ.

### 3.2 Deadline và trạng thái không rõ

Đây là sự cố lớn nhất của ShopNow (2.140 khách bị trừ tiền cho đơn đã huỷ). Sơ đồ dưới đây so sánh cách xử lý sai và đúng khi bước thu tiền hết hạn chờ.

```flow
title: Bước thu tiền hết hạn: thất bại hay không rõ?
actors: Saga orchestrator, Payment service, Cổng thanh toán, Inventory
Saga orchestrator -> Payment service: Charge (cmd 5001:CHARGE, deadline 20 s)
Payment service -> Cổng thanh toán: tạo giao dịch (ref 5001:CHARGE) | Cổng đang chậm: 35 giây mới xong.
Saga orchestrator -> Saga orchestrator: hết 20 giây, chưa có phản hồi
note: Cách SAI: coi hết hạn là thất bại
Saga orchestrator -x Inventory: ReleaseStock (bù trừ) + huỷ đơn | Trong khi cổng vẫn đang trừ tiền.
Cổng thanh toán --> Payment service: thành công sau 35 giây | Khách bị trừ tiền cho đơn đã huỷ.
note: Cách ĐÚNG: hết hạn trước pivot nhưng lệnh đã gửi = UNKNOWN
Saga orchestrator -> Saga orchestrator: bước CHARGE = UNKNOWN; saga = WAITING_UNKNOWN | Không bù trừ khi chưa biết.
Saga orchestrator -> Payment service: GetPaymentStatus(5001:CHARGE) theo lịch 30 s, 1 phút, 2 phút...
Payment service --> Saga orchestrator: SUCCEEDED | Kết quả đã rõ: đi tiếp như thu tiền thành công.
```

Quy tắc xử lý khi một bước hết hạn:

1. **Lệnh chưa chắc đã rời orchestrator** (outbox chưa gửi): an toàn để huỷ hoặc gửi lại; thường là gửi lại cùng command id.
2. **Lệnh đã gửi và participant idempotent**: **gửi lại cùng command id** một số lần có giới hạn. Participant đã làm thì trả lại kết quả cũ; chưa làm thì làm.
3. **Vẫn không có phản hồi sau các lần gửi lại**: bước chuyển sang **`UNKNOWN`**, saga sang `WAITING_UNKNOWN`. Không bù trừ, không đi tiếp.
4. **Hỏi trạng thái** theo command id (participant phải có API này), với lịch tăng dần.
5. Kết quả rõ: `SUCCEEDED` thì đi tiếp như bình thường; `FAILED` (hoặc "không tìm thấy lệnh nào với id này" **và** participant cam kết sẽ từ chối lệnh đó nếu nó tới sau) thì bù trừ.
6. Quá một thời hạn dài (ví dụ 24 giờ) vẫn không rõ: `NEEDS_ATTENTION`, chuyển cho đối soát.

Điều kiện ở bước 5 rất quan trọng: "không tìm thấy" chỉ có nghĩa là "chưa làm" nếu participant **chặn** được lệnh đó về sau (tombstone, mục 3.3). Nếu không, lệnh đang trên đường tới có thể được thực hiện ngay sau khi saga đã bù trừ.

Deadline của từng bước không phải là một con số đoán: nó dựa trên p99.9 của bước đó cộng với thời gian gửi lại, và được ghi trong định nghĩa saga. Deadline của **cả saga** (ví dụ 15 phút cho đặt hàng) phải nhỏ hơn thời hạn giữ chỗ tồn kho, để giữ chỗ không hết hạn trong khi saga vẫn đang chạy.

**Hệ quả thực tế:** hết hạn chờ chỉ chứng minh "chưa biết", không bao giờ chứng minh "thất bại"; saga cần một trạng thái chờ có hỏi lại, và mọi participant có tác động khó đảo ngược phải có API hỏi trạng thái theo command id.

### 3.3 Hợp đồng phía participant

Orchestrator đúng tới đâu cũng không cứu được participant xử lý lệnh sai. Mỗi participant của saga phải tuân thủ năm điều:

1. **Idempotent theo command id.** Lưu command id cùng kết quả trong **inbox**, trong cùng transaction với tác động nghiệp vụ; lệnh trùng trả lại kết quả cũ.
2. **Bù trừ idempotent** theo command id của bù trừ (ví dụ `5001:RELEASE_STOCK`).
3. **Bù trừ tới trước lệnh gốc thì ghi tombstone.** Đây là sự cố "hàng bị giữ mãi" ở mục 1.1:
   1. Lệnh `ReleaseStock(5001)` tới, inventory không tìm thấy phần giữ nào của đơn 5001.
   2. Thay vì trả "không có gì để trả" rồi quên, inventory ghi một tombstone `5001: CANCELLED` và trả "đã huỷ".
   3. Khi `ReserveStock(5001)` tới sau, inventory thấy tombstone và **từ chối** (trả "đã bị huỷ"), không giữ hàng.
4. **Có API hỏi trạng thái** theo command id: `SUCCEEDED`, `FAILED`, `NOT_FOUND`, `CANCELLED`. Kết hợp với tombstone, `NOT_FOUND` có thể được chuyển thành `CANCELLED` bằng một thao tác "huỷ nếu chưa có" nguyên tử, cho orchestrator một câu trả lời chắc chắn.
5. **Phản hồi có định danh**: mỗi phản hồi mang command id, để orchestrator ghép đúng bước và bỏ qua phản hồi lỗi thời.

Tombstone phải sống ít nhất lâu bằng thời gian một lệnh có thể bị chậm trên hàng đợi cộng thời gian giữ message của broker (ví dụ 7 ngày với retention của Kafka); dọn bằng job theo tuổi.

**Hệ quả thực tế:** viết hợp đồng participant thành tài liệu chung cho mọi đội (định dạng command id, inbox, tombstone, API trạng thái); một participant thiếu một trong năm điều là đủ làm sai dữ liệu của cả saga.

### 3.4 Bù trừ không được phép thất bại vĩnh viễn

Một bước tiến (action) có thể thất bại, và saga phản ứng bằng bù trừ. Nhưng nếu **bù trừ** thất bại thì sao? Không có "bù trừ của bù trừ". Vì vậy bù trừ phải được thiết kế để **luôn thành công khi thử lại đủ lâu**:

1. **Bù trừ không có điều kiện nghiệp vụ có thể sai**: "trả hàng đã giữ" luôn làm được (cộng lại `available`); "hoàn tiền" về cùng phương thức thanh toán luôn được cổng chấp nhận (có thể chậm). Không thiết kế bù trừ phụ thuộc vào thứ có thể không còn (ví dụ "huỷ voucher" khi voucher có thể đã hết hạn: bù trừ đúng là "cấp lại một lượt dùng", luôn làm được).
2. **Thử lại vô hạn với backoff**, chỉ dừng ở lỗi vĩnh viễn thật (bug), và khi đó saga sang `NEEDS_ATTENTION` thay vì đứng im.
3. **Bù trừ có thể chạy song song** khi chúng độc lập (trả hàng và huỷ giữ chỗ vận chuyển); chạy tuần tự ngược thứ tự khi bù trừ sau phụ thuộc bù trừ trước.
4. **Bù trừ là nghiệp vụ, không phải rollback kỹ thuật**: đơn huỷ vẫn còn trong lịch sử với lý do; tiền hoàn là một giao dịch mới, không phải xoá giao dịch cũ; email "đã huỷ" được gửi thay vì "un-send" email cũ.
5. **Bù trừ một bước `UNKNOWN`** dùng thao tác "huỷ nếu chưa có, hoặc đảo ngược nếu đã có" (void-or-refund) ở participant, để orchestrator không phải biết bước đó đã xảy ra hay chưa.

Thanh toán cho thấy rõ điểm 5: trước khi tiền được quyết toán, cổng thường cho **void** (huỷ giao dịch, khách không bị trừ); sau đó chỉ còn **refund** (hoàn tiền, có thể mất vài ngày). Một lệnh "đảo ngược thanh toán theo id" ở payment service chọn đúng thao tác theo trạng thái thật của giao dịch.

**Hệ quả thực tế:** khi thiết kế mỗi bước, viết luôn bù trừ và tự hỏi "bù trừ này có trường hợp nào không làm được không"; nếu có, bước đó phải nằm sau pivot hoặc thiết kế lại.

### 3.5 Saga đồng thời trên cùng thực thể

Sự cố "khách huỷ nhưng vẫn được giao" là hai luồng cùng sửa một đơn: API huỷ đơn và saga. Ba nguyên tắc:

1. **Một saga đang hoạt động cho mỗi thực thể**: ràng buộc duy nhất `(entity_id) WHERE status IN (RUNNING, WAITING_UNKNOWN, COMPENSATING)` ngăn hai saga cùng sửa một đơn.
2. **Saga là nơi duy nhất đổi trạng thái của thực thể khi saga đang chạy.** Các yêu cầu từ bên ngoài (khách huỷ, admin sửa) trở thành **tín hiệu** gửi vào saga, không sửa thẳng bảng đơn hàng.
3. **Hàm quyết định xử lý tín hiệu theo vị trí hiện tại**:
   - Tín hiệu "huỷ" tới **trước pivot**: chuyển sang bù trừ, đơn thành `CANCELLED`.
   - Tới **khi bước pivot đang `PENDING` hoặc `UNKNOWN`**: ghi nhận "khách muốn huỷ"; khi pivot có kết quả: nếu thất bại thì bù trừ bình thường, nếu thành công thì chuyển sang luồng huỷ sau thanh toán (hoàn tiền).
   - Tới **sau pivot**: không quay lui saga; bắt đầu một saga "huỷ đơn đã thanh toán" (hoàn tiền, trả hàng) sau khi saga hiện tại kết thúc, hoặc trả lời khách "đơn đã xử lý, vui lòng yêu cầu đổi trả".

API huỷ trả về `202 Accepted` ("đã nhận yêu cầu huỷ") thay vì `200 OK` ("đã huỷ"), vì kết quả phụ thuộc vào saga.

**Hệ quả thực tế:** khi có saga, trạng thái của thực thể chỉ được đổi qua saga; mọi thao tác khác là tín hiệu, và hàm quyết định là nơi duy nhất giải quyết xung đột.

### 3.6 Đổi phiên bản định nghĩa khi saga đang chạy

Saga sống từ vài giây tới vài ngày (đổi trả có thể chờ khách gửi hàng một tuần). Mỗi lần deploy, có hàng nghìn saga đang ở giữa chừng. Đổi định nghĩa (thêm, bớt, đổi thứ tự bước) mà không có chiến lược là sự cố 600 saga kẹt ở mục 1.1.

Ba chiến lược, kết hợp theo loại thay đổi:

1. **Gắn phiên bản vào instance**: `saga_instance.definition_version = 3`. Code giữ **cả** định nghĩa cũ và mới; instance cũ chạy theo định nghĩa cũ tới khi kết thúc, instance mới dùng định nghĩa mới. Xoá định nghĩa cũ khi không còn instance nào dùng nó (truy vấn đếm).
2. **Thay đổi tương thích trong cùng phiên bản**: thêm trường tuỳ chọn vào lệnh/phản hồi, sửa lỗi trong bước mà không đổi thứ tự; deploy bình thường.
3. **Di chuyển có kiểm soát**: với thay đổi khẩn (bước cũ có lỗi nghiêm trọng), viết một migration chuyển instance đang ở trạng thái X của v2 sang trạng thái tương ứng của v3, chạy dưới dạng thao tác vận hành có review.

Bên cạnh đó, **hợp đồng message** với participant cũng có phiên bản: participant phải hiểu lệnh của cả phiên bản cũ và mới trong suốt thời gian chuyển đổi (deploy participant trước, orchestrator sau, như với mọi thay đổi API).

**Hệ quả thực tế:** mỗi saga đang chạy gắn với đúng một phiên bản định nghĩa, và code giữ các phiên bản cũ cho tới khi không còn instance nào cần chúng; "phát hiện saga kẹt" (mục 7) là lưới an toàn cho lần quên.

### 3.7 Durable execution của workflow engine

Workflow engine như **Temporal** (hậu duệ của Cadence ở Uber) cho cách viết saga khác: viết saga như một **hàm tuần tự bình thường**, engine lo phần bền:

1. Code workflow gọi các **activity** (thao tác có tác dụng bên ngoài: gọi payment, gọi inventory) qua stub do engine cung cấp.
2. Mỗi lần activity được lên lịch, hoàn thành, hoặc mỗi lần timer kêu, engine ghi một **sự kiện** vào lịch sử của workflow (lưu bền trên cụm của engine).
3. Worker chạy code workflow chết giữa chừng: worker khác **phát lại** code workflow từ đầu, nhưng thay vì gọi lại activity, engine trả ngay kết quả đã ghi trong lịch sử. Code chạy tới đúng chỗ cũ với đúng trạng thái biến cục bộ.
4. Timer (`Workflow.sleep`, timeout của activity) là sự kiện bền: chờ 3 ngày không giữ thread nào.

Để phát lại đúng, code workflow phải **tất định**: không đọc đồng hồ hệ thống, không sinh số ngẫu nhiên, không gọi mạng trực tiếp, không dùng thread riêng; mọi thứ đó đi qua API của engine (`Workflow.currentTimeMillis()`, activity). Đổi code workflow khi có instance đang chạy cần API phiên bản của engine (`Workflow.getVersion`), cùng ý tưởng với mục 3.6.

Workflow engine không loại bỏ yêu cầu ở mục 3.3: activity vẫn có thể chạy hơn một lần (at-least-once), nên participant vẫn phải idempotent; và kết quả "không rõ" của một activity gọi cổng thanh toán vẫn phải được làm rõ bằng hỏi trạng thái.

**Hệ quả thực tế:** workflow engine thay phần "máy trạng thái bền, timer, retry, lịch sử, công cụ xem" bằng hạ tầng có sẵn; đổi lại là một hệ thống phải vận hành và một mô hình lập trình có ràng buộc tất định.

## 4. Sử dụng trong thực tế

Mục này cài đặt lại saga đặt hàng của ShopNow để sửa bốn sự cố ở mục 1.1. Code dùng Java 21, Spring Boot 3.x, `JdbcClient`, PostgreSQL, outbox như bài [Transactional outbox](system-design-transactional-outbox); phần hàm quyết định là Java thuần.

### 4.1 Schema: instance, nhật ký bước, timer

Bối cảnh: tách trạng thái tổng và nhật ký từng lệnh, thêm phiên bản định nghĩa và bộ hẹn giờ bền.

```sql
CREATE TABLE saga_instance (
    saga_id             uuid PRIMARY KEY,
    saga_type           varchar(50)  NOT NULL,       -- 'order'
    definition_version  int          NOT NULL,       -- 3
    entity_id           varchar(50)  NOT NULL,       -- id đơn hàng
    status              varchar(30)  NOT NULL,       -- RUNNING, WAITING_UNKNOWN, COMPENSATING, COMPLETED, COMPENSATED, NEEDS_ATTENTION
    current_step        varchar(50),
    cancel_requested    boolean      NOT NULL DEFAULT false,
    input               jsonb        NOT NULL,
    version             int          NOT NULL DEFAULT 0,
    started_at          timestamptz  NOT NULL DEFAULT now(),
    deadline_at         timestamptz  NOT NULL,       -- hạn của cả saga
    updated_at          timestamptz  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_one_active_saga_per_entity ON saga_instance (saga_type, entity_id)
    WHERE status IN ('RUNNING', 'WAITING_UNKNOWN', 'COMPENSATING');

CREATE TABLE saga_step (
    saga_id      uuid         NOT NULL REFERENCES saga_instance(saga_id),
    step_name    varchar(50)  NOT NULL,
    kind         varchar(15)  NOT NULL,              -- ACTION, COMPENSATION
    command_id   varchar(100) NOT NULL,              -- '5001:CHARGE'
    attempt      int          NOT NULL,
    status       varchar(15)  NOT NULL,              -- PENDING, SUCCEEDED, FAILED, UNKNOWN
    sent_at      timestamptz  NOT NULL,
    deadline_at  timestamptz  NOT NULL,
    reply        jsonb,
    PRIMARY KEY (saga_id, step_name, kind, attempt)
);

CREATE TABLE saga_timer (
    saga_id    uuid        NOT NULL,
    fire_at    timestamptz NOT NULL,
    purpose    varchar(30) NOT NULL,                 -- STEP_DEADLINE, STATUS_QUERY, SAGA_DEADLINE
    step_name  varchar(50),
    PRIMARY KEY (saga_id, purpose, fire_at)
);
CREATE INDEX ON saga_timer (fire_at);
```

Ràng buộc `uq_one_active_saga_per_entity` thực hiện nguyên tắc 1 ở mục 3.5: không thể có hai saga đặt hàng cùng hoạt động cho một đơn. Bảng `saga_timer` được một worker nhận việc bằng `FOR UPDATE SKIP LOCKED` như hàng đợi job (bài job nền trong chủ đề này): timer là một job có `run_at`.

### 4.2 Định nghĩa saga có phiên bản và hàm quyết định

Bối cảnh: định nghĩa saga là dữ liệu (danh sách bước, pivot, deadline); hàm quyết định là Java thuần, nhận trạng thái và sự kiện, trả trạng thái mới và các hiệu ứng.

```java
import java.time.Duration;
import java.time.Instant;
import java.util.List;

public record StepDef(String name, String service, Duration deadline, int maxSends, boolean pivot,
                      String compensation) {}                         // compensation = null nếu sau pivot

public record SagaDefinition(String type, int version, List<StepDef> steps) {
    StepDef step(String name) { return steps.stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow(); }
    StepDef next(String name) {
        int i = steps.indexOf(step(name));
        return i + 1 < steps.size() ? steps.get(i + 1) : null;
    }
    boolean beforePivot(String name) {
        for (StepDef s : steps) { if (s.pivot()) return false; if (s.name().equals(name)) return true; }
        return true;
    }
}

final class OrderSagaDefinitions {
    static final SagaDefinition V3 = new SagaDefinition("order", 3, List.of(
            new StepDef("RESERVE_STOCK", "inventory", Duration.ofSeconds(5),  3, false, "RELEASE_STOCK"),
            new StepDef("CREATE_ORDER",  "order",     Duration.ofSeconds(5),  3, false, "CANCEL_ORDER"),
            new StepDef("HOLD_SHIPMENT", "shipping",  Duration.ofSeconds(10), 3, false, "RELEASE_SHIPMENT"),
            new StepDef("FRAUD_CHECK",   "risk",      Duration.ofSeconds(8),  2, false, null),   // chỉ đọc: không cần bù trừ
            new StepDef("CHARGE",        "payment",   Duration.ofSeconds(20), 3, true,  null),   // pivot
            new StepDef("CONFIRM_SHIPMENT", "shipping", Duration.ofSeconds(10), 10, false, null),
            new StepDef("CONFIRM_ORDER", "order",     Duration.ofSeconds(5),  10, false, null)));

    static final SagaDefinition V2 = /* như V3 nhưng không có FRAUD_CHECK; giữ tới khi không còn instance v2 */ null;
}
```

```java
sealed interface SagaEvent permits StepSucceeded, StepFailed, StepDeadlinePassed, StatusResolved, CancelRequested {}
record StepSucceeded(String step, String commandId) implements SagaEvent {}
record StepFailed(String step, String commandId, String reason) implements SagaEvent {}
record StepDeadlinePassed(String step) implements SagaEvent {}
record StatusResolved(String step, Outcome outcome) implements SagaEvent {}     // kết quả của hỏi trạng thái
record CancelRequested(String reason) implements SagaEvent {}

sealed interface Effect permits SendCommand, QueryStatus, StartCompensation, Complete, Escalate {}
record SendCommand(StepDef step, int attempt) implements Effect {}
record QueryStatus(StepDef step, Duration after) implements Effect {}
record StartCompensation(String reason) implements Effect {}
record Complete() implements Effect {}
record Escalate(String reason) implements Effect {}

enum Outcome { SUCCEEDED, FAILED, CANCELLED, STILL_UNKNOWN }
```

Hàm quyết định cho các sự kiện quan trọng nhất:

```java
final class OrderSagaDecider {

    static List<Effect> decide(SagaDefinition def, SagaSnapshot s, SagaEvent e) {
        return switch (e) {
            case StepSucceeded ok when !ok.step().equals(s.currentStep()) -> List.of();     // phản hồi lỗi thời: bỏ qua
            case StepSucceeded ok -> {
                if (s.cancelRequested() && def.beforePivot(ok.step()) && !def.step(ok.step()).pivot()) {
                    yield List.of(new StartCompensation("khách huỷ"));                     // tín hiệu huỷ tới trước pivot
                }
                StepDef next = def.next(ok.step());
                yield next == null ? List.of(new Complete()) : List.of(new SendCommand(next, 1));
            }
            case StepFailed f when def.beforePivot(f.step()) || def.step(f.step()).pivot() ->
                    List.of(new StartCompensation(f.reason()));                              // pivot thất bại rõ: bù trừ
            case StepFailed f -> List.of(new SendCommand(def.step(f.step()), s.attempts(f.step()) + 1)); // sau pivot: thử lại
            case StepDeadlinePassed d -> {
                StepDef step = def.step(d.step());
                int sent = s.attempts(d.step());
                if (sent < step.maxSends()) yield List.of(new SendCommand(step, sent + 1));  // gửi lại cùng command id
                yield List.of(new QueryStatus(step, Duration.ofSeconds(30)));               // hết lượt gửi: UNKNOWN, hỏi trạng thái
            }
            case StatusResolved r -> switch (r.outcome()) {
                case SUCCEEDED -> decide(def, s, new StepSucceeded(r.step(), s.commandId(r.step())));
                case FAILED, CANCELLED -> List.of(new StartCompensation("bước " + r.step() + " không thực hiện"));
                case STILL_UNKNOWN -> s.unknownSince(r.step()).isBefore(s.now().minus(Duration.ofHours(24)))
                        ? List.of(new Escalate("không rõ kết quả " + r.step() + " sau 24 giờ"))
                        : List.of(new QueryStatus(def.step(r.step()), Duration.ofMinutes(5)));
            };
            case CancelRequested c -> def.beforePivot(s.currentStep()) && !s.stepInFlightIsPivot()
                    ? List.of(new StartCompensation(c.reason()))
                    : List.of();                                                             // ghi cờ cancel_requested; xử lý khi pivot có kết quả
        };
    }
}
```

Các quyết định quan trọng:

- **Hết hạn không bao giờ dẫn thẳng tới bù trừ** (`StepDeadlinePassed` chỉ gửi lại hoặc hỏi trạng thái): sửa sự cố 2.140 khách bị trừ tiền.
- **Pivot thất bại rõ ràng thì bù trừ** (thanh toán bị từ chối là kết quả chắc chắn), còn **pivot không rõ thì chờ**.
- **Tín hiệu huỷ tới khi pivot đang bay**: chỉ ghi cờ, quyết định khi có kết quả (nếu thu tiền thành công, saga đi tiếp và một saga hoàn tiền được khởi động sau đó; phần đó lược đi cho gọn).
- **Hàm thuần**: thời gian hiện tại đi vào qua `SagaSnapshot.now()`, không gọi `Instant.now()`.

`SagaSnapshot` là view chỉ đọc của `saga_instance` và các dòng `saga_step` (rút gọn, không in ra). Hàm quyết định được chọn theo `definition_version` của instance: instance v2 dùng `V2`, instance v3 dùng `V3`.

### 4.3 Vòng xử lý sự kiện và timer

Bối cảnh: mỗi sự kiện (phản hồi từ Kafka, timer đến hạn, tín hiệu từ API) đi qua cùng một hàm, trong một transaction.

```java
@Service
class SagaEngine {

    @Transactional
    public void handle(UUID sagaId, SagaEvent event) {
        SagaRow row = sagas.lockForUpdate(sagaId);                       // SELECT ... FOR UPDATE
        if (row.isTerminal()) return;                                    // đã xong: bỏ qua sự kiện muộn
        SagaDefinition def = definitions.get(row.type(), row.definitionVersion());
        SagaSnapshot snap = snapshots.load(row, clock);
        recordReply(row, event);                                         // cập nhật dòng saga_step tương ứng

        for (Effect eff : OrderSagaDecider.decide(def, snap, event)) {
            switch (eff) {
                case SendCommand c -> {
                    String commandId = row.entityId() + ":" + c.step().name();          // giống nhau mọi lần gửi lại
                    steps.insertAttempt(row, c.step(), commandId, c.attempt(), clock);
                    outbox.add(c.step().service() + "-commands", row.entityId(),
                            commands.build(c.step(), commandId, row.input()));
                    timers.schedule(sagaId, "STEP_DEADLINE", c.step().name(), clock.instant().plus(c.step().deadline()));
                    sagas.update(row.withCurrentStep(c.step().name()).withStatus("RUNNING"));
                }
                case QueryStatus q -> {
                    steps.markUnknown(row, q.step().name());
                    outbox.add(q.step().service() + "-commands", row.entityId(),
                            commands.statusQuery(q.step(), row.entityId() + ":" + q.step().name()));
                    timers.schedule(sagaId, "STATUS_QUERY", q.step().name(), clock.instant().plus(q.after()));
                    sagas.update(row.withStatus("WAITING_UNKNOWN"));
                }
                case StartCompensation sc -> compensations.start(row, def, snap, sc.reason());   // gửi bù trừ cho các bước đã SUCCEEDED/UNKNOWN
                case Complete done -> sagas.update(row.withStatus("COMPLETED"));
                case Escalate esc -> { sagas.update(row.withStatus("NEEDS_ATTENTION")); alerts.raise(row, esc.reason()); }
            }
        }
    }
}
```

Mọi thứ trong một transaction: khoá instance, ghi nhật ký bước, ghi lệnh vào outbox, đặt timer, đổi trạng thái. Orchestrator chết ở bất kỳ đâu thì transaction rollback; sự kiện (message Kafka chưa commit offset, hoặc timer chưa đánh dấu xong) được xử lý lại; hàm quyết định cho cùng kết quả.

Consumer phản hồi từ Kafka gọi `handle` và chỉ commit offset sau khi transaction commit; phản hồi trùng đi vào nhánh "lỗi thời" hoặc cập nhật lại cùng dòng `saga_step` (idempotent). Worker timer nhận các timer đến hạn bằng `SKIP LOCKED`, gọi `handle` với `StepDeadlinePassed` hoặc sự kiện hỏi trạng thái, rồi xoá timer trong cùng transaction.

Bù trừ (`compensations.start`) gửi lệnh bù trừ cho **mọi** bước có trạng thái `SUCCEEDED` **hoặc** `UNKNOWN` (bù trừ phải xử lý được bước chưa chắc đã xảy ra, mục 3.4), đổi saga sang `COMPENSATING`, và mỗi bù trừ có nhật ký, timer, thử lại vô hạn với backoff như mọi bước.

### 4.4 Thanh toán: hỏi trạng thái và void-or-refund

Bối cảnh: payment service cung cấp hai thao tác saga cần: hỏi trạng thái theo command id, và đảo ngược theo command id.

```java
@Transactional
public PaymentStatus statusOf(String commandId) {
    return payments.findByIdempotencyKey(commandId)
            .map(Payment::status)                                   // SUCCEEDED, FAILED, PROCESSING
            .orElseGet(() -> {
                tombstones.insertIfAbsent(commandId);               // chưa từng thấy: chặn mọi lệnh Charge tới sau
                return PaymentStatus.CANCELLED;
            });
}

@Transactional
public ReverseResult reverse(String commandId) {                    // bù trừ, idempotent
    Payment p = payments.findByIdempotencyKey(commandId).orElse(null);
    if (p == null) { tombstones.insertIfAbsent(commandId); return ReverseResult.NOTHING_TO_REVERSE; }
    return switch (p.gatewayState()) {
        case AUTHORIZED -> gateway.voidAuthorization(p);           // chưa quyết toán: void, khách không bị trừ
        case CAPTURED   -> gateway.refund(p, p.amount());           // đã quyết toán: hoàn tiền
        case VOIDED, REFUNDED -> ReverseResult.ALREADY_REVERSED;
    };
}
```

`statusOf` không bao giờ trả lời "không tìm thấy" một cách mơ hồ: nó ghi tombstone rồi trả `CANCELLED`, nên orchestrator có thể bù trừ an toàn; lệnh `Charge` cùng id tới muộn sẽ bị từ chối (payment kiểm tra tombstone trước khi gọi cổng). `PROCESSING` (đã gửi cổng, cổng chưa trả lời) giữ saga ở `WAITING_UNKNOWN`; payment service tự hỏi cổng theo mã tham chiếu cho tới khi rõ.

Với sự cố 2.140 khách, cùng đợt cổng chậm 35 giây giờ diễn ra như sau: bước `CHARGE` hết hạn, được gửi lại 2 lần (payment trả `PROCESSING`), chuyển `UNKNOWN`, hỏi trạng thái sau 30 giây, nhận `SUCCEEDED`, saga đi tiếp. Không có bù trừ sai.

### 4.5 Participant inventory: inbox và tombstone

Bối cảnh: sửa sự cố "hàng bị giữ mãi" khi lệnh trả hàng tới trước lệnh giữ hàng.

Sơ đồ dưới đây theo đơn 5001: lệnh giữ hàng bị kẹt ở một consumer cũ, saga hết hạn và gửi lệnh trả hàng, rồi lệnh giữ hàng mới tới.

```flow
title: Lệnh trả hàng tới trước lệnh giữ hàng: tombstone trong inbox chặn giữ hàng muộn
actors: Saga orchestrator, Kafka inventory-commands, Inventory, inventory_inbox
Saga orchestrator -> Kafka inventory-commands: RESERVE_STOCK 5001 | Consumer nhận lệnh bị treo trước khi xử lý.
Saga orchestrator -> Saga orchestrator: hết hạn bước giữ hàng, bắt đầu bù trừ
Saga orchestrator -> Kafka inventory-commands: RELEASE_STOCK 5001
Kafka inventory-commands -> Inventory: RELEASE_STOCK 5001 | Không có gì để trả: releaseHoldIfAny không làm gì.
Inventory -> inventory_inbox: insert 5001:RELEASE_STOCK = RELEASED | Bản ghi này là tombstone.
Kafka inventory-commands -> Inventory: RESERVE_STOCK 5001, giao lại sau rebalance
Inventory -> inventory_inbox: có 5001:RELEASE_STOCK? có
Inventory -> inventory_inbox: insert 5001:RESERVE_STOCK = CANCELLED | Không giữ hàng.
Inventory --> Saga orchestrator: CANCELLED | Saga đã ở nhánh bù trừ, chỉ ghi nhận.
note: Không có tombstone, lệnh giữ hàng muộn sẽ giữ 3 sản phẩm cho một đơn đã huỷ, và không ai trả lại
```

```sql
CREATE TABLE inventory_inbox (
    command_id  varchar(100) PRIMARY KEY,       -- '5001:RESERVE_STOCK' hoặc '5001:RELEASE_STOCK'
    result      varchar(20)  NOT NULL,          -- RESERVED, REJECTED, RELEASED, CANCELLED
    created_at  timestamptz  NOT NULL DEFAULT now()
);
```

```java
@Transactional
public String reserve(String orderId, List<Line> lines) {
    String cmd = orderId + ":RESERVE_STOCK";
    var done = inbox.find(cmd);
    if (done.isPresent()) return done.get();                                    // lệnh trùng
    if (inbox.find(orderId + ":RELEASE_STOCK").isPresent()) {                   // tombstone: đã bị huỷ trước
        inbox.insert(cmd, "CANCELLED");
        return "CANCELLED";
    }
    String result = stock.tryHold(orderId, lines) ? "RESERVED" : "REJECTED";
    inbox.insert(cmd, result);                                                 // cùng transaction với giữ hàng
    return result;
}

@Transactional
public String release(String orderId) {
    String cmd = orderId + ":RELEASE_STOCK";
    var done = inbox.find(cmd);
    if (done.isPresent()) return done.get();
    stock.releaseHoldIfAny(orderId);                                           // có giữ thì trả; không có thì thôi
    inbox.insert(cmd, "RELEASED");                                             // bản ghi này chính là tombstone cho RESERVE tới sau
    return "RELEASED";
}
```

Bản ghi inbox của lệnh `RELEASE_STOCK` đóng hai vai: chống xử lý lặp lệnh trả hàng, và là tombstone chặn lệnh giữ hàng tới muộn. Có một khả năng tranh chấp: `reserve` và `release` cùng đơn chạy đồng thời trên hai consumer. Cách đơn giản là xử lý lệnh của cùng một đơn tuần tự (Kafka partition theo `orderId`) hoặc khoá theo đơn (`SELECT ... FOR UPDATE` trên một dòng theo `orderId`) trong cả hai method.

Inbox được dọn theo tuổi (ví dụ sau 14 ngày, lâu hơn retention của topic lệnh), để lệnh giữ hàng cũ nhất có thể được giao lại vẫn gặp tombstone.

### 4.6 Huỷ đơn giữa chừng bằng tín hiệu

Bối cảnh: sửa sự cố "khách huỷ nhưng vẫn được giao". API huỷ không sửa bảng `orders`; nó gửi tín hiệu vào saga.

```java
@PostMapping("/orders/{id}/cancel")
ResponseEntity<CancelResponse> cancel(@PathVariable String id, @AuthenticationPrincipal ShopUser user) {
    orders.requireOwner(id, user);
    Optional<UUID> active = sagas.activeSagaFor("order", id);
    if (active.isPresent()) {
        sagaEngine.handle(active.get(), new CancelRequested("khách huỷ"));   // saga quyết định
        return ResponseEntity.accepted().body(new CancelResponse("REQUESTED"));
    }
    return ResponseEntity.ok(postSagaCancellation.request(id));            // đơn đã xong saga: luồng đổi trả/hoàn tiền
}
```

Trong `handle`, nếu hàm quyết định trả về rỗng (pivot đang bay), engine ghi `cancel_requested = true` để lần quyết định sau thấy. Trang đơn hàng hiển thị "đang xử lý yêu cầu huỷ" khi cờ được bật. Vì `CONFIRM_ORDER` là bước của saga, không có luồng nào khác có thể đổi đơn sang `CONFIRMED` sau khi đã huỷ.

### 4.7 Cùng saga viết bằng Temporal

Bối cảnh: để so sánh, đây là saga đặt hàng (rút gọn, bỏ bước gian lận và hỏi trạng thái) viết bằng Temporal Java SDK. Engine lưu lịch sử, timer và retry; code trông như tuần tự.

```java
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.workflow.*;
import java.time.Duration;

@WorkflowInterface
public interface OrderWorkflow {
    @WorkflowMethod void place(PlaceOrder cmd);
    @SignalMethod  void cancel(String reason);
}

public class OrderWorkflowImpl implements OrderWorkflow {
    private final OrderActivities act = Workflow.newActivityStub(OrderActivities.class,
            ActivityOptions.newBuilder()
                    .setStartToCloseTimeout(Duration.ofSeconds(20))
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(3).build())
                    .build());
    private boolean cancelRequested;

    @Override public void cancel(String reason) { cancelRequested = true; }   // tín hiệu từ bên ngoài

    @Override
    public void place(PlaceOrder cmd) {
        Saga saga = new Saga(new Saga.Options.Builder().setParallelCompensation(true).build());
        try {
            act.reserveStock(cmd.orderId(), cmd.lines());
            saga.addCompensation(act::releaseStock, cmd.orderId());
            act.createPendingOrder(cmd);
            saga.addCompensation(act::cancelOrder, cmd.orderId());
            if (cancelRequested) throw new CancelledByCustomer();
            act.charge(cmd.orderId() + ":CHARGE", cmd.amountVnd());           // pivot; activity idempotent theo key
            act.confirmOrder(cmd.orderId());                                    // sau pivot: retry tới khi được
        } catch (ActivityFailure | CancelledByCustomer e) {
            saga.compensate();                                                  // chạy các bù trừ đã đăng ký
            throw e;
        }
    }
}
```

Những gì engine làm thay: trạng thái bền (lịch sử sự kiện), timeout và retry của activity, tín hiệu, phát lại khi worker chết, giao diện xem lịch sử từng workflow. Những gì vẫn là việc của bạn:

- **Activity idempotent** (Temporal giao activity ít nhất một lần): `charge` dùng key `orderId:CHARGE`.
- **Kết quả không rõ của activity**: timeout của `charge` sau khi cổng đã nhận vẫn là "không rõ"; activity `charge` nên tự hỏi trạng thái theo key trước khi báo lỗi, thay vì để workflow bù trừ ngay.
- **Code workflow tất định**: không gọi `Instant.now()`, không `new Random()`, không gọi HTTP trực tiếp trong workflow.
- **Phiên bản**: đổi code workflow khi có instance đang chạy dùng `Workflow.getVersion(...)`.

Lớp `io.temporal.workflow.Saga` có sẵn trong SDK để đăng ký và chạy bù trừ (tuần tự ngược hoặc song song). Đây là ví dụ minh hoạ API ở mức rút gọn; cấu hình worker, task queue và client được lược đi.

### 4.8 Test bằng tiêm lỗi ở mọi ranh giới

Bối cảnh: các sự cố ở mục 1.1 đều là xen kẽ hiếm gặp; test "đường vui" không bao giờ thấy chúng. Vì hàm quyết định là thuần (mục 3.1), có thể test nó bằng bảng tổ hợp sự kiện.

```java
@ParameterizedTest
@MethodSource("allInterleavings")
void every_interleaving_ends_valid(List<SagaEvent> events) {
    var sim = new SagaSimulator(OrderSagaDefinitions.V3, fakeParticipants());   // participant giả có inbox, tombstone
    events.forEach(sim::deliver);                                                // giao theo thứ tự, có trùng, có muộn
    sim.runTimersUntilQuiet();

    Invariants.check(sim.state(), sim.participants());
    // Bất biến: (1) saga kết thúc ở COMPLETED, COMPENSATED hoặc NEEDS_ATTENTION
    //           (2) COMPLETED  => tồn kho đã xác nhận, đã thu tiền đúng 1 lần, đơn CONFIRMED
    //           (3) COMPENSATED => không còn giữ hàng, không bị trừ tiền (hoặc đã hoàn), đơn CANCELLED
    //           (4) không bao giờ: đơn CANCELLED và tiền bị trừ mà không có hoàn tiền đang chạy
}
```

`allInterleavings` sinh các kịch bản: mỗi phản hồi giao 0, 1 hoặc 2 lần; phản hồi muộn sau deadline; lệnh bù trừ tới trước lệnh gốc; tín hiệu huỷ chèn vào giữa mọi cặp bước; orchestrator "chết" (huỷ transaction) giữa mọi cặp thao tác. Các bất biến là định nghĩa của "dữ liệu không sai". Bốn sự cố của ShopNow đều là phản ví dụ mà bộ test này tìm ra ở phiên bản cũ.

Ở mức tích hợp, chạy saga thật với Testcontainers (PostgreSQL, Kafka) và một proxy gây lỗi đặt trước payment service: chậm 35 giây, đóng kết nối sau khi gửi, trả lỗi ngẫu nhiên; khẳng định các bất biến trên dữ liệu thật sau mỗi lần chạy.

## 5. Bẫy thường gặp và sự cố

Mỗi bẫy dưới đây tương ứng một dòng trong mô hình "mọi xen kẽ đều sẽ xảy ra".

### 5.1 Hết hạn chờ được coi là thất bại

- **Triệu chứng:** đơn bị huỷ và tồn kho bị trả trong khi thanh toán (hoặc bước khác) thực ra đã thành công; tăng vọt mỗi khi một participant chậm.
- **Nguyên nhân:** timeout dẫn thẳng tới bù trừ; participant không có API hỏi trạng thái (mục 3.2).
- **Cách phát hiện:** đối soát giữa saga `COMPENSATED` và giao dịch thành công ở participant; tương quan với độ trễ của participant.
- **Cách sửa:** gửi lại cùng command id, rồi `UNKNOWN` + hỏi trạng thái; participant ghi tombstone khi trả lời "chưa từng thấy".

### 5.2 Bù trừ tới trước lệnh gốc

- **Triệu chứng:** tài nguyên bị giữ hoặc tác động được thực hiện **sau** khi saga đã bù trừ xong; không ai dọn.
- **Nguyên nhân:** participant trả "không có gì để huỷ" rồi quên; lệnh gốc tới muộn vẫn được thực hiện (mục 3.3).
- **Cách phát hiện:** đối soát tài nguyên đang giữ với saga đang hoạt động; tìm phần giữ của đơn đã `COMPENSATED`.
- **Cách sửa:** tombstone (bản ghi inbox của lệnh huỷ) chặn lệnh gốc tới sau; xử lý lệnh của cùng thực thể tuần tự.

### 5.3 Trạng thái thực thể bị sửa ngoài saga

- **Triệu chứng:** trạng thái cuối không khớp với lịch sử (đơn huỷ nhưng được xác nhận, hoặc ngược lại).
- **Nguyên nhân:** API, admin, job khác sửa thẳng bảng trong khi saga đang chạy; hai saga cùng hoạt động trên một thực thể (mục 3.5).
- **Cách phát hiện:** so `updated_at`/lịch sử thay đổi của thực thể với nhật ký bước của saga; tìm thực thể có hai saga hoạt động.
- **Cách sửa:** ràng buộc một saga hoạt động mỗi thực thể; mọi thay đổi bên ngoài thành tín hiệu; chỉ saga đổi trạng thái khi đang chạy.

### 5.4 Deploy đổi định nghĩa khi saga đang chạy

- **Triệu chứng:** sau deploy, một nhóm saga đứng yên ở `RUNNING`; phản hồi tới mà không được xử lý; không có lỗi rõ ràng.
- **Nguyên nhân:** code mới không hiểu trạng thái hoặc phản hồi của định nghĩa cũ (mục 3.6).
- **Cách phát hiện:** phát hiện saga kẹt (mục 7); đếm instance theo `definition_version`.
- **Cách sửa:** phiên bản định nghĩa gắn với instance; giữ code của các phiên bản đang có instance; migration có review cho thay đổi khẩn.

:::pitfall Bù trừ có thể thất bại vĩnh viễn
Một bù trừ như "huỷ voucher đã dùng" thất bại khi voucher đã hết hạn, và saga đứng giữa chừng không tiến cũng không lùi được. Thiết kế bù trừ không có điều kiện có thể sai ("cấp lại một lượt dùng"), thử lại vô hạn với backoff, và khi gặp lỗi vĩnh viễn thật thì chuyển `NEEDS_ATTENTION` có cảnh báo, không bao giờ để im lặng.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi đưa saga lên production.

**Tự viết orchestrator hay workflow engine:**

| Tiêu chí | Orchestrator tự viết (DB + outbox) | Workflow engine (Temporal...) |
|---|---|---|
| Trạng thái, timer, retry, lịch sử | Tự làm (bảng, worker timer) | Có sẵn |
| Công cụ xem và can thiệp | Tự làm | Có sẵn (UI, CLI) |
| Cùng transaction với dữ liệu nghiệp vụ | Có (cùng database) | Không: activity là ranh giới riêng |
| Mô hình lập trình | Máy trạng thái tường minh | Code tuần tự, ràng buộc tất định |
| Phiên bản | Tự quản lý | API phiên bản của engine |
| Vận hành | Không thêm hạ tầng | Một cụm mới (hoặc dịch vụ cloud) |
| Hợp khi | Vài loại saga, đội muốn kiểm soát | Nhiều workflow dài, nhiều đội |

**Xử lý hết hạn theo loại bước:**

| Loại bước | Khi hết hạn |
|---|---|
| Trước pivot, participant idempotent | Gửi lại cùng command id; hết lượt thì hỏi trạng thái |
| Pivot (thanh toán) | Gửi lại; rồi `UNKNOWN`, hỏi trạng thái tới khi rõ; không bù trừ khi chưa rõ |
| Sau pivot | Thử lại tới khi được (bước phải luôn thành công khi thử lại) |
| Bù trừ | Thử lại vô hạn với backoff; lỗi vĩnh viễn: `NEEDS_ATTENTION` |

**Cây quyết định nhanh:**

```text
Đưa saga lên production:
├─ Mỗi lệnh có command id ổn định; participant: inbox, tombstone, API hỏi trạng thái
├─ Hết hạn ≠ thất bại: gửi lại → UNKNOWN → hỏi trạng thái → rõ thì đi tiếp/bù trừ; quá hạn dài → NEEDS_ATTENTION
├─ Bù trừ luôn làm được, idempotent, xử lý cả bước UNKNOWN (void-or-refund), thử lại vô hạn
├─ Một saga hoạt động mỗi thực thể; thay đổi bên ngoài là tín hiệu
├─ Phiên bản định nghĩa gắn với instance; giữ code cũ tới khi hết instance
├─ Hàm quyết định thuần, test bằng tổ hợp xen kẽ và bất biến
└─ Nhiều loại workflow dài, cần công cụ vận hành mạnh → cân nhắc workflow engine
```

## 7. Vận hành production

Mục này nêu metric, phát hiện saga kẹt, công cụ can thiệp, đối soát, và một case study sự cố.

**Metric cần có:**

| Metric | Ý nghĩa | Cảnh báo |
|---|---|---|
| Số saga theo `status` và `definition_version` | Phân bố trạng thái; còn bao nhiêu instance phiên bản cũ | `NEEDS_ATTENTION` > 0; `WAITING_UNKNOWN` tăng vọt |
| Tuổi của saga hoạt động lâu nhất theo loại | Saga kẹt | Vượt deadline của cả saga |
| Thời gian từng bước (gửi → phản hồi) theo participant | Participant nào chậm | p99 tiến gần deadline của bước |
| Số lần gửi lại và số lần chuyển `UNKNOWN` theo bước | Participant đang có vấn đề | Tăng đột biến |
| Tỉ lệ saga kết thúc `COMPENSATED` theo lý do | Thay đổi hành vi nghiệp vụ hoặc lỗi | Tăng bất thường theo một lý do |
| Độ trễ xử lý timer | Worker timer theo kịp không | Timer quá hạn chưa xử lý |

**Phát hiện saga kẹt.** Một job định kỳ tìm saga hoạt động mà không có timer nào đang chờ, hoặc có `updated_at` cũ hơn deadline của bước hiện tại cộng một khoảng: đây là dấu hiệu code không xử lý được trạng thái đó (ví dụ phiên bản bị xoá nhầm). Saga kẹt được chuyển `NEEDS_ATTENTION` kèm cảnh báo.

**Công cụ can thiệp** (endpoint quản trị có phân quyền chặt và ghi audit):

- Xem một saga: trạng thái, nhật ký bước theo thời gian, phản hồi thô.
- **Gửi lại bước hiện tại** với cùng command id.
- **Đánh dấu kết quả bước** sau khi đã xác minh bằng tay (ví dụ xác nhận với cổng thanh toán qua cổng quản trị của họ): sinh sự kiện `StatusResolved` đi qua hàm quyết định như mọi sự kiện, không sửa thẳng trạng thái.
- **Bắt đầu bù trừ** cho một saga `NEEDS_ATTENTION`.

Nguyên tắc: mọi can thiệp đi qua cùng hàm quyết định, để bất biến vẫn được giữ; không bao giờ `UPDATE saga_instance SET status = ...` bằng tay.

**Đối soát.** Hằng ngày so: saga `COMPLETED` với giao dịch thanh toán thành công và tồn kho đã xác nhận; saga `COMPENSATED` với việc không có thanh toán thành công chưa hoàn; phần giữ tồn kho đang tồn tại với saga đang hoạt động. Mọi chênh lệch là một ticket.

**Case study (tình huống giả định, tổng hợp từ các dạng sự cố thường gặp).** Tối 11/11, cổng thanh toán của một đối tác ví điện tử bắt đầu trả lời chậm 30–60 giây lúc 20:05 do quá tải phía họ.

- **20:05–20:07:** p99 bước `CHARGE` tăng từ 2 giây lên hơn 20 giây. Bước hết hạn, được gửi lại; payment service trả `PROCESSING` cho các lần gửi lại (nhờ idempotency key, không có giao dịch trùng). Metric "chuyển `UNKNOWN`" tăng từ gần 0 lên khoảng 300 mỗi phút; cảnh báo bật.
- **20:08:** đội trực thấy số saga `WAITING_UNKNOWN` tăng đều, không có saga bù trừ sai (nhờ quy tắc ở mục 3.2). Rủi ro mới: giữ chỗ tồn kho có hạn 15 phút; saga chờ lâu có thể làm phần giữ hết hạn trước khi thanh toán rõ. Đội dùng cấu hình động kéo dài hạn giữ chỗ lên 45 phút cho các đơn đang `WAITING_UNKNOWN`, và tạm ẩn phương thức thanh toán của đối tác đó ở checkout (giảm saga mới đi vào đường chậm).
- **20:30:** cổng hồi phục. Các lần hỏi trạng thái trả về kết quả: khoảng 92% `SUCCEEDED` (saga đi tiếp), 8% `FAILED` (saga bù trừ: trả hàng, huỷ đơn, gửi email). Khoảng 40 saga vẫn `UNKNOWN` vì cổng không có bản ghi.
- **Hôm sau:** đối soát file giao dịch của cổng xác định 40 saga đó: 37 không có giao dịch (bù trừ), 3 có giao dịch được ghi muộn (đi tiếp). Không khách nào bị trừ tiền cho đơn đã huỷ.

Bài học đội ghi lại: (1) hạn giữ chỗ tồn kho phải được kéo dài tự động khi saga ở `WAITING_UNKNOWN`, không phải bằng tay; (2) cần một "công tắc" ẩn phương thức thanh toán khi độ trễ vượt ngưỡng; (3) đối soát với file của cổng phải chạy ngay khi sự cố kết thúc, không chờ cuối ngày.

## 8. Góc phỏng vấn

Ở mức expert, câu hỏi về saga không dừng ở "orchestration hay choreography". Người phỏng vấn sẽ đưa ra một xen kẽ cụ thể và hỏi saga của bạn xử lý thế nào.

:::interview "Bước thanh toán trong saga bị timeout. Bạn làm gì?"
**Cấu trúc câu trả lời:**

1. Timeout là kết quả **không rõ**, không phải thất bại: tiền có thể đã bị trừ.
2. Gửi lại cùng command id (payment idempotent theo key) một số lần có giới hạn.
3. Vẫn không có kết quả: bước `UNKNOWN`, saga `WAITING_UNKNOWN`, không bù trừ, không đi tiếp; hỏi trạng thái theo key với lịch tăng dần.
4. Participant trả lời chắc chắn: `SUCCEEDED` thì đi tiếp; "chưa từng thấy" chỉ an toàn để bù trừ nếu participant ghi tombstone chặn lệnh tới muộn.
5. Quá hạn dài: `NEEDS_ATTENTION` và đối soát với cổng; trong lúc chờ, kéo dài giữ chỗ tồn kho.

**Điểm cộng:** void-or-refund cho bù trừ; deadline từng bước dựa trên p99.9; metric `UNKNOWN` như tín hiệu sự cố của participant.

**Câu trả lời bị trừ điểm:** "timeout thì chạy bù trừ".
:::

:::interview "Làm sao triển khai một thay đổi thứ tự bước saga khi đang có hàng nghìn saga chạy?"
**Trả lời:** gắn `definition_version` vào mỗi instance; deploy code chứa cả định nghĩa cũ và mới; instance mới dùng định nghĩa mới, instance cũ chạy hết theo định nghĩa cũ; hợp đồng message với participant tương thích cả hai (deploy participant trước). Khi số instance phiên bản cũ về 0, xoá định nghĩa cũ. Thay đổi khẩn: migration có review chuyển instance từ trạng thái của v2 sang trạng thái tương ứng của v3. Phát hiện saga kẹt làm lưới an toàn. Với Temporal, dùng `Workflow.getVersion`.

**Câu trả lời bị trừ điểm:** "dừng hệ thống, chờ mọi saga xong rồi deploy".
:::

## Key takeaways

- Saga production là máy trạng thái bền có nhật ký từng bước, phiên bản định nghĩa, timer và hàm quyết định thuần.
- Hết hạn chờ là kết quả không rõ: gửi lại cùng command id, rồi `UNKNOWN` và hỏi trạng thái; không bao giờ bù trừ khi chưa rõ.
- Participant phải idempotent theo command id, có API hỏi trạng thái, và ghi tombstone khi lệnh huỷ tới trước lệnh gốc.
- Bù trừ phải luôn làm được, idempotent, xử lý cả bước không rõ (void-or-refund), thử lại vô hạn rồi mới leo thang.
- Một saga hoạt động mỗi thực thể; mọi thay đổi bên ngoài là tín hiệu; phiên bản định nghĩa gắn với instance.
- Vận hành bằng metric theo trạng thái, phát hiện saga kẹt, can thiệp qua hàm quyết định, và đối soát sau mỗi sự cố.
