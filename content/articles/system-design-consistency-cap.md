---
id: art-system-design-consistency-cap
slug: system-design-consistency-cap
title: "CAP, PACELC và các mô hình nhất quán: chọn đúng cho từng chức năng"
summary: "CAP nói gì thật sự khi mạng bị chia cắt, PACELC bổ sung đánh đổi độ trễ, các mô hình nhất quán từ linearizable tới eventual, quorum R + W > N, giải quyết xung đột, và chọn mức nhất quán cho từng chức năng."
topic: system-design
subtopic: "Nâng cao"
level: advanced
readTimeMin: 32
tags: [cap, pacelc, consistency, linearizability, eventual-consistency, quorum, crdt, read-your-writes]
updatedAt: 2026-11-13
relatedQuestions: [q-system-design-05, q-system-design-24, q-system-design-25]
relatedArticles: [system-design-consistent-hashing, system-design-saga-outbox, system-design-interview-approach, system-design-consensus-leader-election]
---

"Hệ thống của bạn là CP hay AP?" là câu hỏi phỏng vấn kinh điển, và cũng là câu hay được trả lời sai nhất: "chọn hai trong ba" là cách hiểu phổ biến nhưng không đúng. CAP chỉ nói về một tình huống cụ thể (mạng bị chia cắt), và phần lớn thời gian hệ thống phải đánh đổi một thứ khác: độ trễ. Bài này giải thích CAP và PACELC theo đúng nghĩa, các mức nhất quán mà một hệ thống có thể hứa, và cách chọn mức phù hợp cho từng chức năng thay vì cho cả hệ thống.

## 1. Tổng quan: nhất quán là gì và vì sao phải đánh đổi

Mục này trả lời: nhất quán trong hệ phân tán nghĩa là gì, vì sao không có hệ thống nào vừa luôn nhất quán vừa luôn sẵn sàng, và câu hỏi đúng cần đặt ra.

### 1.1 Vấn đề cần giải quyết

**ShopNow** mở rộng sang hai vùng (Hà Nội và TP.HCM), mỗi vùng có bản sao dữ liệu riêng để khách đọc gần hơn. Bốn hiện tượng xuất hiện:

- Khách đổi địa chỉ giao hàng ở app, tải lại trang thì thấy địa chỉ cũ; tải lại lần nữa thì thấy địa chỉ mới.
- Đường truyền giữa hai vùng đứt 4 phút. Cả hai vùng vẫn bán chiếc tai nghe cuối cùng; hai khách cùng mua thành công.
- Khách thêm sản phẩm vào giỏ trên điện thoại khi đang ở chỗ mất sóng, rồi thêm sản phẩm khác trên máy tính; khi điện thoại có mạng lại, một trong hai thay đổi bị mất.
- Đội kỹ thuật tranh luận: có nên chặn mọi ghi khi hai vùng mất liên lạc không? Kinh doanh không chấp nhận "không bán được hàng 4 phút", nhưng cũng không chấp nhận bán vượt kho.

Mỗi hiện tượng là một câu hỏi khác nhau về **nhất quán**, và mỗi chức năng cần một câu trả lời khác nhau.

### 1.2 Nhất quán là gì

Khi dữ liệu có nhiều bản sao trên nhiều máy, **nhất quán** (*consistency*) mô tả những gì một client **có thể thấy** khi đọc, so với những gì đã được ghi. Có nhiều mức hứa:

- **Mạnh nhất (linearizable)**: hệ thống hành xử như thể chỉ có **một** bản dữ liệu; một lần ghi đã hoàn tất thì mọi lần đọc sau đó, ở bất kỳ đâu, đều thấy nó.
- **Yếu nhất (eventual)**: nếu ngừng ghi, **cuối cùng** mọi bản sao sẽ giống nhau; trong lúc đó, đọc có thể thấy dữ liệu cũ, thậm chí thấy mới rồi lại thấy cũ.
- Ở giữa là các mức hứa một phần: **read-your-writes** (luôn thấy dữ liệu chính mình vừa ghi), **causal** (thấy nguyên nhân trước kết quả)...

**Định lý CAP** (Eric Brewer, 2000; chứng minh hình thức bởi Gilbert và Lynch, 2002): khi mạng bị **chia cắt** (*partition*) giữa các node, hệ thống phải chọn giữa **nhất quán** (linearizable: từ chối phục vụ ở phía không chắc có dữ liệu mới nhất) và **sẵn sàng** (mọi node còn sống đều trả lời, chấp nhận trả lời có thể cũ hoặc ghi có thể xung đột).

Hình dung hai chi nhánh ngân hàng giữ sổ tài khoản chung, đồng bộ qua điện thoại. Đường dây điện thoại đứt. Khách đến chi nhánh A rút tiền. Chi nhánh A có hai lựa chọn: từ chối ("chúng tôi không liên lạc được với chi nhánh B, không chắc số dư hiện tại") là chọn nhất quán; hoặc cho rút theo sổ của mình ("có thể ở B khách cũng vừa rút") là chọn sẵn sàng. Không có lựa chọn thứ ba khi đường dây đã đứt.

### 1.3 Dùng để làm gì

- **Chọn database và cấu hình**: hiểu một hệ thống hứa gì khi mất mạng và khi bình thường.
- **Thiết kế từng chức năng**: tồn kho cần mức nào, giỏ hàng cần mức nào, lượt xem sản phẩm cần mức nào.
- **Giải thích hành vi "lạ"**: thấy dữ liệu cũ sau khi ghi, thấy dữ liệu "nhảy lùi".
- **Trả lời phỏng vấn system design**: mọi thiết kế có nhiều bản sao đều phải nói rõ đánh đổi này.

### 1.4 Vì sao phải đánh đổi (và khi nào không cần nghĩ tới)

| Lựa chọn khi mạng chia cắt | Được | Mất | Hợp với |
|---|---|---|---|
| **CP** (ưu tiên nhất quán) | Không bao giờ thấy hay ghi dữ liệu mâu thuẫn | Một phần hệ thống từ chối phục vụ trong lúc chia cắt | Tồn kho, thanh toán, số dư |
| **AP** (ưu tiên sẵn sàng) | Mọi node vẫn trả lời, vẫn nhận ghi | Dữ liệu có thể cũ, ghi có thể xung đột cần giải quyết sau | Giỏ hàng, lượt xem, đánh giá |

**Khi nào không cần nghĩ tới:** dữ liệu nằm trên **một** database primary mà mọi đọc ghi quan trọng đều đi vào đó (kiến trúc của phần lớn hệ thống vừa và nhỏ). Khi đó database cho nhất quán mạnh, và câu hỏi CAP chỉ xuất hiện ở chỗ bạn **chủ động** thêm bản sao: replica để đọc (bài [Replication](database-replication)), cache (bài [Caching](system-design-caching)), nhiều vùng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Replication](database-replication) (đồng bộ và bất đồng bộ, replication lag); [Consistent hashing](system-design-consistent-hashing) (dữ liệu chia và nhân bản trên nhiều node).

- **Mục 2**: thuật ngữ.
- **Mục 3**: CAP đúng nghĩa; PACELC; thang các mô hình nhất quán; quorum `R + W > N`; giải quyết xung đột; chọn mức cho từng chức năng.
- **Mục 4**: read-your-writes bằng phiên bản, mức nhất quán theo từng truy vấn trên Cassandra, tồn kho theo hướng CP, giỏ hàng theo hướng AP với quy tắc gộp, kiểm thử khi mạng chia cắt.
- **Mục 5–7**: các bẫy; so sánh; vận hành.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn phát biểu CAP chính xác, phân biệt được các mức nhất quán, giải thích quorum đảm bảo gì và không đảm bảo gì, và chọn mức nhất quán có lý do cho từng chức năng.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Network partition** | Một nhóm node không liên lạc được với nhóm khác, nhưng mỗi nhóm vẫn chạy | Đường truyền giữa hai vùng đứt |
| **Linearizability** | Mọi thao tác như xảy ra tức thời tại một thời điểm, theo một thứ tự khớp thời gian thực | Ghi xong thì mọi người đọc thấy |
| **Eventual consistency** | Không có ghi mới thì cuối cùng các bản sao giống nhau | DNS, nhiều cache |
| **Read-your-writes** | Một client luôn thấy những gì chính nó đã ghi | Đổi địa chỉ xong thấy ngay |
| **Monotonic reads** | Một client không bao giờ thấy dữ liệu "lùi" về cũ hơn lần đọc trước | Không thấy mới rồi lại thấy cũ |
| **Causal consistency** | Nếu B phụ thuộc A, ai thấy B thì cũng thấy A | Thấy câu trả lời thì thấy câu hỏi |
| **Quorum** | Số node tối thiểu phải đồng ý cho một thao tác | Ghi cần 2 trên 3 bản sao |
| **Last-write-wins (LWW)** | Xung đột giải quyết bằng giữ bản có thời điểm lớn nhất | Cassandra mặc định |
| **CRDT** | Kiểu dữ liệu có phép gộp tự động, không cần phối hợp | Bộ đếm, tập hợp gộp được |
| **PACELC** | Khi chia cắt (P) chọn A hoặc C; ngược lại (E) chọn độ trễ (L) hoặc nhất quán (C) | DynamoDB: PA/EL |

**Mô hình tư duy:** nhất quán mạnh đòi hỏi các bản sao **phối hợp** (hỏi nhau) trước khi trả lời. Phối hợp tốn **thời gian** khi mạng tốt, và **không làm được** khi mạng đứt. Mọi đánh đổi trong bài này là câu hỏi "chức năng này có đáng để chờ phối hợp không".

## 3. Cơ chế hoạt động

Mục này phát biểu lại CAP và PACELC, đi qua thang các mô hình nhất quán, cơ chế quorum, cách giải quyết xung đột, và cách chọn cho từng chức năng.

### 3.1 CAP đúng nghĩa

Ba hiểu lầm phổ biến về CAP:

1. **"Chọn hai trong ba."** Trong hệ phân tán thật, chia cắt mạng **sẽ** xảy ra (switch hỏng, cáp đứt, GC pause dài làm node không trả lời), nên P không phải thứ để "chọn bỏ". Câu đúng là: **khi** có chia cắt, chọn C hay A.
2. **"C trong CAP là C trong ACID."** Không: C trong ACID là ràng buộc dữ liệu (bài [Transaction và ACID](database-transactions-acid)); C trong CAP là **linearizability**.
3. **"Hệ thống CP thì không sẵn sàng."** Hệ CP vẫn phục vụ bình thường khi mạng tốt; trong lúc chia cắt, chỉ **phía thiểu số** (không chắc có dữ liệu mới nhất) từ chối, phía đa số vẫn phục vụ.

Sơ đồ dưới đây cho thấy hai lựa chọn với sự cố "hai vùng cùng bán chiếc tai nghe cuối cùng":

```flow
title: Mạng giữa hai vùng đứt: hệ CP từ chối ở phía thiểu số, hệ AP nhận cả hai ghi rồi xung đột
actors: Khách Hà Nội, Vùng Hà Nội, Vùng TP.HCM, Khách TP.HCM
note: Tồn kho tai nghe = 1, ba bản sao: Hà Nội giữ 1, TP.HCM giữ 2
Vùng Hà Nội -x Vùng TP.HCM: mất liên lạc | Mỗi vùng vẫn chạy, chỉ không nói chuyện được với nhau.
Khách TP.HCM -> Vùng TP.HCM: mua tai nghe | TP.HCM giữ 2 trên 3 bản sao: là phía đa số.
Vùng TP.HCM --> Khách TP.HCM: thành công, tồn kho = 0 | Cả hệ CP và AP đều chấp nhận ở phía đa số.
Khách Hà Nội -> Vùng Hà Nội: mua tai nghe | Hà Nội chỉ có 1 trên 3: không đạt đa số.
Vùng Hà Nội --> Khách Hà Nội: hệ CP: "tạm thời không đặt được" | Từ chối vì không chắc dữ liệu mới nhất.
note Vùng Hà Nội: hệ AP: nhận đơn theo bản sao cục bộ (còn 1) | Sẵn sàng, nhưng đã bán vượt.
Vùng Hà Nội -> Vùng TP.HCM: mạng hồi phục, đồng bộ | Hệ AP phát hiện hai lần bán một chiếc: phải xử lý (huỷ một đơn, xin lỗi khách).
```

Hệ quả thực tế: CAP không phân loại **cả hệ thống** mà phân loại **hành vi khi chia cắt** của **từng loại thao tác**. Cùng một hệ thống có thể xử lý tồn kho theo kiểu CP và giỏ hàng theo kiểu AP (mục 3.6).

### 3.2 PACELC: phần lớn thời gian, đánh đổi là độ trễ

Chia cắt mạng hiếm; hệ thống chạy bình thường gần như mọi lúc. Daniel Abadi (2010) chỉ ra rằng ngay cả khi mạng tốt vẫn có đánh đổi: muốn nhất quán mạnh thì ghi phải **chờ** các bản sao xác nhận, nghĩa là **thêm độ trễ**. PACELC phát biểu: nếu có **P**artition, chọn **A** hoặc **C**; **E**lse (khi bình thường), chọn **L**atency hoặc **C**onsistency.

| Hệ thống (cấu hình phổ biến) | Khi chia cắt | Khi bình thường | Ghi chú |
|---|---|---|---|
| PostgreSQL một primary, replica bất đồng bộ | Phía primary phục vụ; replica bị cô lập vẫn cho đọc dữ liệu cũ | Ưu tiên độ trễ (replica có thể trễ) | Đọc từ primary thì nhất quán mạnh |
| PostgreSQL với replica đồng bộ | Commit treo nếu không đủ replica đồng bộ | Ưu tiên nhất quán, trả giá độ trễ mỗi commit | Bài [Replication](database-replication) |
| Cassandra, DynamoDB (mặc định) | Sẵn sàng | Ưu tiên độ trễ | Chỉnh được theo từng truy vấn (mục 4.2) |
| Spanner, CockroachDB | Nhất quán (phía thiểu số từ chối) | Nhất quán, trả giá độ trễ đồng thuận | Ghi qua giao thức đồng thuận |

Hệ quả thực tế: câu hỏi hằng ngày không phải "khi mạng đứt thì sao" mà là "mỗi lần ghi có đáng chờ thêm 20–100 ms để mọi vùng xác nhận không". Với đơn hàng, thường là có; với lượt xem sản phẩm, không.

### 3.3 Thang các mô hình nhất quán

Giữa linearizable và eventual có nhiều mức trung gian. Mỗi mức hứa thêm một điều, và mỗi điều có giá:

| Mức | Hứa gì | Ví dụ vi phạm nếu thiếu | Giá phải trả |
|---|---|---|---|
| **Linearizable** | Như một bản dữ liệu duy nhất, theo thời gian thực | Hai khách cùng mua chiếc cuối | Phối hợp mỗi thao tác; phía thiểu số ngừng khi chia cắt |
| **Sequential** | Mọi client thấy các thao tác theo **cùng một** thứ tự (không nhất thiết khớp thời gian thực) | Hai client thấy hai thay đổi theo thứ tự ngược nhau | Vẫn cần phối hợp thứ tự |
| **Causal** | Thao tác có quan hệ nhân quả được thấy đúng thứ tự | Thấy câu trả lời đánh giá trước khi thấy câu hỏi | Theo dõi phụ thuộc (version vector) |
| **Read-your-writes** | Client thấy các ghi của chính nó | Đổi địa chỉ xong thấy địa chỉ cũ (mục 1.1) | Định tuyến hoặc theo dõi phiên bản theo phiên (mục 4.1) |
| **Monotonic reads** | Không thấy dữ liệu lùi lại | Tải lại trang thấy mới rồi thấy cũ | Gắn phiên vào một bản sao, hoặc theo dõi phiên bản |
| **Eventual** | Ngừng ghi thì cuối cùng giống nhau | (mọi thứ ở trên đều có thể xảy ra) | Rẻ nhất, nhanh nhất |

Ba mức read-your-writes, monotonic reads, cùng hai mức về ghi (monotonic writes, writes-follow-reads) được gọi chung là **session guarantees**: chúng chỉ hứa trong phạm vi **một phiên** của một client, nên rẻ hơn nhiều so với hứa cho mọi client, nhưng đã giải quyết phần lớn trải nghiệm "lạ" mà người dùng nhận thấy. Hiện tượng đầu tiên ở mục 1.1 (đổi địa chỉ rồi thấy địa chỉ cũ, rồi thấy mới) vi phạm cả read-your-writes lẫn monotonic reads, và sửa được mà không cần nhất quán mạnh.

### 3.4 Quorum: R + W > N đảm bảo gì

Hệ thống kiểu Dynamo (Cassandra, Riak, DynamoDB bên trong) lưu mỗi khoá trên **N** bản sao (bài [Consistent hashing](system-design-consistent-hashing), mục nhân bản trên vòng). Mỗi lần ghi chờ **W** bản sao xác nhận; mỗi lần đọc hỏi **R** bản sao và lấy phiên bản mới nhất trong số đó.

```flow
title: Ghi W = 2 và đọc R = 2 trên N = 3: tập đọc luôn giao tập ghi
actors: Client, Bản sao 1, Bản sao 2, Bản sao 3
Client -> Bản sao 1: ghi địa chỉ mới (phiên bản t=105)
Client -> Bản sao 2: ghi địa chỉ mới (t=105)
Bản sao 1 --> Client: OK
Bản sao 2 --> Client: OK | Đủ W = 2: ghi được coi là thành công.
note Bản sao 3: chưa nhận được (mạng chậm), vẫn giữ t=98
Client -> Bản sao 2: đọc | Đọc hỏi R = 2 bản sao bất kỳ.
Client -> Bản sao 3: đọc
Bản sao 2 --> Client: địa chỉ t=105
Bản sao 3 --> Client: địa chỉ t=98 | Bản sao cũ.
Client -> Client: chọn t=105 (mới nhất) | Vì R + W = 4 > N = 3, ít nhất một bản sao trong tập đọc có bản ghi mới.
Client -> Bản sao 3: read repair: ghi t=105 | Sửa bản sao cũ ngay trong lúc đọc.
```

Lập luận: tập W bản sao đã ghi và tập R bản sao được đọc, nếu `R + W > N`, **phải có ít nhất một phần tử chung**, nên lần đọc luôn gặp ít nhất một bản sao có bản ghi mới nhất. Các cấu hình phổ biến với N = 3:

| W | R | Tính chất |
|---|---|---|
| 2 (QUORUM) | 2 (QUORUM) | Đọc thấy ghi đã hoàn tất; chịu được mất 1 bản sao cho cả đọc và ghi |
| 3 (ALL) | 1 | Đọc nhanh; ghi thất bại khi mất bất kỳ bản sao nào |
| 1 | 3 | Ghi nhanh; đọc thất bại khi mất bất kỳ bản sao nào |
| 1 | 1 | Nhanh nhất, chỉ eventual |

Những gì quorum **không** đảm bảo:

1. **Không phải linearizable trong mọi trường hợp**: hai lần ghi đồng thời vào cùng khoá từ hai client, mỗi lần tới một tập bản sao hơi khác nhau, có thể để các bản sao giữ hai giá trị khác nhau; đọc thấy giá trị nào phụ thuộc cách giải quyết xung đột (mục 3.5). Một lần ghi **thất bại** (chỉ 1 bản sao nhận, chưa đủ W) vẫn có thể để lại giá trị đó trên bản sao kia và được đọc thấy sau này.
2. **Sloppy quorum và hinted handoff**: khi một số bản sao "chính thức" không liên lạc được, một số hệ thống (cấu hình kiểu Dynamo) ghi tạm vào node khác để vẫn đủ W; khi đó tập ghi và tập đọc có thể **không** giao nhau, và lời hứa ở trên không còn.
3. **Không có giao dịch nhiều khoá**: quorum áp dụng cho từng khoá riêng lẻ.

Hệ quả thực tế: `R + W > N` cho "đọc thấy những ghi đã hoàn tất trước đó" trong điều kiện bình thường, đủ cho nhiều chức năng; nó không thay thế được giao thức đồng thuận (Raft, Paxos) khi cần linearizable thật sự cho thao tác kiểu "trừ kho".

### 3.5 Khi hệ AP có xung đột: giải quyết thế nào

Hệ thống chọn A trong lúc chia cắt sẽ có lúc nhận hai lần ghi mâu thuẫn vào cùng dữ liệu. Có bốn cách gộp:

1. **Last-write-wins (LWW)**: giữ bản có dấu thời gian lớn nhất, bỏ bản kia. Đơn giản, là mặc định của Cassandra. Nhưng dữ liệu bị **mất âm thầm**, và phụ thuộc đồng hồ: máy có đồng hồ chạy nhanh 2 giây sẽ "thắng" mọi xung đột trong 2 giây đó, kể cả trước các lần ghi thật sự mới hơn.
2. **Version vector**: mỗi bản ghi mang một vector "đã thấy phiên bản bao nhiêu từ mỗi node". So sánh hai vector cho biết bản này **mới hơn** bản kia, hay hai bản **đồng thời** (không bản nào thấy bản nào). Đồng thời thì giữ **cả hai** và để bước gộp quyết định, thay vì bỏ một bản.
3. **CRDT** (*conflict-free replicated data type*): thiết kế kiểu dữ liệu sao cho mọi bản sao gộp với nhau theo cùng một phép gộp có tính giao hoán, kết hợp và luỹ đẳng, nên thứ tự nhận cập nhật không quan trọng. Ví dụ: bộ đếm chỉ tăng (mỗi node giữ phần đếm của mình, giá trị là tổng), tập hợp chỉ thêm, tập hợp thêm-xoá có quy tắc rõ.
4. **Gộp theo nghiệp vụ**: ứng dụng nhận cả hai phiên bản và áp quy tắc riêng. Ví dụ nổi tiếng từ bài báo Dynamo của Amazon: giỏ hàng gộp bằng **hợp** các sản phẩm, chấp nhận rằng sản phẩm đã xoá đôi khi xuất hiện lại, vì "mất món khách vừa thêm" tệ hơn "món đã xoá quay lại".

Hệ quả thực tế: chọn AP nghĩa là **phải** thiết kế phép gộp. Chọn AP rồi để mặc định LWW là chấp nhận mất dữ liệu mỗi khi có xung đột, thường mà không ai biết.

### 3.6 Chọn mức nhất quán cho từng chức năng của ShopNow

Câu hỏi để chọn: **sai thì hậu quả gì, và chậm hoặc từ chối thì hậu quả gì?**

| Chức năng | Sai (dữ liệu cũ hoặc xung đột) dẫn tới | Từ chối hoặc chậm dẫn tới | Lựa chọn |
|---|---|---|---|
| Trừ tồn kho khi đặt hàng | Bán vượt, huỷ đơn, mất uy tín | Không bán được vài phút | **CP**: một nguồn sự thật, trừ có điều kiện |
| Thanh toán, số dư ví | Mất tiền | Thanh toán thất bại, khách thử lại | **CP** + idempotency |
| Giỏ hàng | Món bị mất hoặc món đã xoá quay lại | Khách không thêm được vào giỏ | **AP** + gộp theo nghiệp vụ |
| Địa chỉ, hồ sơ khách | Khách thấy dữ liệu cũ của chính mình | | Eventual + **read-your-writes** |
| Số lượt xem, số lượt thích | Lệch vài đơn vị | | **Eventual**, bộ đếm CRDT hoặc cộng dồn |
| Hiển thị tồn kho trên trang sản phẩm | "Còn hàng" khi vừa hết, khách thất vọng ở bước đặt | Trang chậm | **Eventual** (cache vài giây); bước đặt hàng mới kiểm tra CP |

Dòng cuối cho thấy một mẫu hay gặp: **hiển thị** có thể yếu, **quyết định** phải mạnh. Trang sản phẩm đọc tồn kho từ cache để nhanh; khi đặt hàng, tồn kho được trừ có điều kiện trên nguồn sự thật, và từ chối nếu thật sự hết.

## 4. Sử dụng trong thực tế

Phần này áp dụng mục 3.6 cho ShopNow: read-your-writes cho hồ sơ khách, mức nhất quán theo từng truy vấn trên Cassandra, tồn kho theo hướng CP, giỏ hàng theo hướng AP, và kiểm thử khi mạng chia cắt.

### 4.1 Read-your-writes bằng phiên bản

Hồ sơ khách được đọc từ replica gần nhất và có cache. Sau khi khách đổi địa chỉ, lần đọc tiếp theo có thể rơi vào replica chưa cập nhật (hiện tượng đầu tiên ở mục 1.1). Thay vì đọc mọi thứ từ primary, cho mỗi hồ sơ một **số phiên bản** tăng mỗi lần ghi, và để client mang theo phiên bản tối thiểu nó cần thấy:

```java
@Service
public class ProfileService {
    private final ProfileRepository primary;        // ghi và đọc nhất quán
    private final ProfileReadModel replica;         // replica hoặc cache, có thể trễ

    @Transactional
    public long updateAddress(long customerId, Address address) {
        return primary.updateAddress(customerId, address);     // UPDATE ... SET version = version + 1 RETURNING version
    }

    public Profile read(long customerId, long minVersion) {
        Profile p = replica.find(customerId);
        if (p != null && p.version() >= minVersion) {
            return p;                                           // bản sao đủ mới: đọc nhanh
        }
        return primary.find(customerId);                        // bản sao trễ hơn mức cần: đọc nguồn
    }
}
```

```java
@PutMapping("/api/me/address")
ResponseEntity<Void> update(@AuthenticationPrincipal ShopNowUser u, @RequestBody Address a, HttpServletResponse res) {
    long v = profiles.updateAddress(u.customerId(), a);
    res.addCookie(versionCookie("profile_v", v));               // client nhớ phiên bản vừa ghi
    return ResponseEntity.noContent().build();
}

@GetMapping("/api/me")
Profile me(@AuthenticationPrincipal ShopNowUser u, @CookieValue(name = "profile_v", defaultValue = "0") long minV) {
    return profiles.read(u.customerId(), minV);
}
```

Các điểm quyết định:

1. **Chỉ client vừa ghi mới đọc từ nguồn**, và chỉ cho tới khi replica bắt kịp; mọi client khác vẫn đọc replica. Chi phí tăng tải primary rất nhỏ.
2. **Phiên bản đồng thời cho monotonic reads**: nếu client cũng lưu phiên bản **lớn nhất đã từng đọc** (không chỉ đã ghi), nó không bao giờ thấy dữ liệu lùi lại.
3. **Phiên bản lưu ở client** (cookie, hoặc trong state của app) nên phiên làm việc chuyển sang instance khác vẫn giữ được lời hứa.
4. Biến thể với PostgreSQL: lưu LSN sau commit thay cho số phiên bản riêng, và kiểm tra replica đã phát lại tới LSN đó chưa (bài [Replication](database-replication), mục read-your-writes).

### 4.2 Mức nhất quán theo từng truy vấn trên Cassandra

Lịch sử xem sản phẩm của ShopNow lưu trên Cassandra (bài [SQL hay NoSQL](database-sql-vs-nosql)), keyspace có hệ số nhân bản 3 ở mỗi vùng. Mỗi truy vấn chọn mức nhất quán riêng:

```java
CqlSession session = CqlSession.builder().withKeyspace("shopnow").build();

// Ghi lượt xem: nhanh là chính, mất một vài lượt không sao
SimpleStatement recordView = SimpleStatement
        .newInstance("INSERT INTO product_views_by_user (user_id, month, viewed_at, product_id) VALUES (?, ?, ?, ?)",
                     userId, month, Instant.now(), productId)
        .setConsistencyLevel(DefaultConsistencyLevel.LOCAL_ONE);       // một bản sao trong vùng là đủ

// Đọc lịch sử để hiển thị "vừa xem": cần thấy các lượt vừa ghi trong cùng vùng
SimpleStatement recent = SimpleStatement
        .newInstance("SELECT product_id FROM product_views_by_user WHERE user_id = ? AND month = ? LIMIT 50",
                     userId, month)
        .setConsistencyLevel(DefaultConsistencyLevel.LOCAL_QUORUM);    // 2 trên 3 bản sao trong vùng

session.execute(recordView);
ResultSet rs = session.execute(recent);
```

Các điểm quyết định:

1. **`LOCAL_` giới hạn quorum trong vùng hiện tại**: không chờ vùng kia, nên độ trễ chỉ là vòng mạng nội vùng và vẫn chạy khi đường giữa hai vùng đứt (chọn A ở mức liên vùng, C ở mức trong vùng).
2. **Ghi `LOCAL_ONE`, đọc `LOCAL_QUORUM`**: `1 + 2 = 3`, không lớn hơn 3, nên đọc **không** chắc thấy lượt vừa ghi; chấp nhận được cho lượt xem. Nếu cần chắc, ghi cũng `LOCAL_QUORUM`.
3. **Cassandra giải quyết xung đột bằng LWW** theo dấu thời gian (mục 3.5): với dữ liệu chỉ thêm như lượt xem, xung đột hầu như không xảy ra; với dữ liệu sửa đi sửa lại, đồng hồ các node phải được đồng bộ tốt (NTP), và nên tránh mô hình "đọc, sửa, ghi lại" trên Cassandra.

### 4.3 Tồn kho theo hướng CP

Tồn kho thuộc nhóm "sai thì bán vượt". ShopNow giữ **một nguồn sự thật** cho số lượng có thể bán: bảng `inventory` trên PostgreSQL primary của vùng chính, trừ bằng câu lệnh có điều kiện (bài [Khoá trong database](database-locking)):

```java
@Transactional
public Reservation reserve(long productId, int qty, String orderId) {
    int updated = jdbc.sql("""
            UPDATE inventory SET available = available - :qty
            WHERE product_id = :pid AND available >= :qty
            """).param("qty", qty).param("pid", productId).update();
    if (updated == 0) {
        throw new OutOfStockException(productId);
    }
    return reservations.create(orderId, productId, qty);
}
```

Khi vùng TP.HCM mất liên lạc với primary ở Hà Nội, các request đặt hàng từ TP.HCM **không** được tự trừ kho trên một bản sao cục bộ; chúng thất bại với thông báo rõ ràng và được thử lại khi mạng hồi phục, hoặc được chuyển tới vùng chính qua đường dự phòng. Đây là lựa chọn C trong lúc chia cắt, áp dụng cho **đúng** thao tác trừ kho; xem sản phẩm, giỏ hàng ở TP.HCM vẫn chạy bình thường.

Hai biện pháp giảm cái giá của lựa chọn CP:

1. **Chia tồn kho theo vùng**: mỗi vùng sở hữu một phần số lượng (kho Hà Nội giữ 60 chiếc, kho TP.HCM giữ 40) và trừ cục bộ không cần phối hợp liên vùng. Hết phần của mình thì xin chuyển thêm (một thao tác CP hiếm khi xảy ra). Mất liên lạc chỉ ảnh hưởng tới việc chuyển phần, không ảnh hưởng việc bán.
2. **Bản sao chỉ để hiển thị**: trang sản phẩm ở TP.HCM đọc tồn kho từ cache hoặc replica (eventual), chấp nhận hiển thị "còn hàng" khi vừa hết; bước đặt hàng là nơi quyết định.

### 4.4 Giỏ hàng theo hướng AP với quy tắc gộp

Giỏ hàng được sửa từ nhiều thiết bị, có lúc ngoại tuyến (hiện tượng thứ ba ở mục 1.1). Thay vì LWW làm mất thay đổi, lưu giỏ hàng như một tập các thao tác có thể gộp: mỗi dòng có số lượng và dấu "đã xoá" kèm phiên bản theo từng thiết bị. Quy tắc gộp đơn giản hoá:

```java
public record CartLine(String sku, int quantity, boolean removed, long updatedAtMillis) {}

public final class CartMerge {
    private CartMerge() {}

    /** Gộp hai phiên bản giỏ hàng; giao hoán, kết hợp, gộp với chính nó không đổi gì. */
    public static Map<String, CartLine> merge(Map<String, CartLine> a, Map<String, CartLine> b) {
        Map<String, CartLine> result = new HashMap<>(a);
        b.forEach((sku, lineB) -> result.merge(sku, lineB, CartMerge::pick));
        return result;
    }

    private static CartLine pick(CartLine x, CartLine y) {
        if (x.updatedAtMillis() != y.updatedAtMillis()) {
            return x.updatedAtMillis() > y.updatedAtMillis() ? x : y;   // thay đổi mới hơn trên cùng một dòng thắng
        }
        if (x.removed() != y.removed()) return x.removed() ? y : x;     // trùng thời điểm: ưu tiên giữ món (không mất món)
        return x.quantity() >= y.quantity() ? x : y;                    // trùng hết: lấy số lượng lớn hơn
    }
}
```

Các điểm quyết định:

1. **Gộp theo từng dòng**, không theo cả giỏ: thêm món A trên điện thoại và thêm món B trên máy tính đều được giữ, vì là hai dòng khác nhau.
2. **Phép gộp có tính giao hoán, kết hợp và luỹ đẳng** (gộp A với B bằng B với A; gộp nhiều lần như một lần): đó là điều kiện để các bản sao gộp theo mọi thứ tự đều về cùng kết quả (ý tưởng của CRDT).
3. **Trong cùng một dòng vẫn dùng thời điểm** (LWW theo dòng), chấp nhận rủi ro đồng hồ thiết bị lệch; thời điểm nên do server gán khi nhận thay đổi, không lấy từ đồng hồ của điện thoại.
4. **Khi đặt hàng**, giỏ hàng được kiểm tra lại với tồn kho và giá hiện tại (CP), nên một món "sống lại" sau khi đã xoá chỉ gây phiền nhẹ, không gây sai đơn.

Test các tính chất của phép gộp bằng property-based testing (thư viện jqwik): sinh ngẫu nhiên ba giỏ hàng A, B, C và khẳng định `merge(A, B) == merge(B, A)`, `merge(merge(A, B), C) == merge(A, merge(B, C))`, `merge(A, A) == A`.

### 4.5 Kiểm thử hành vi khi mạng chia cắt

Lựa chọn CP hay AP chỉ đáng tin khi đã thấy nó chạy lúc mạng thật sự đứt. Trên staging, dùng Toxiproxy (hoặc quy tắc tường lửa) đứng giữa ứng dụng của vùng TP.HCM và primary ở Hà Nội:

```bash
# Cắt kết nối từ vùng TP.HCM tới primary trong 4 phút
toxiproxy-cli toggle postgres-primary-hn
sleep 240
toxiproxy-cli toggle postgres-primary-hn
```

Trong 4 phút đó, chạy load test mô phỏng khách ở TP.HCM và kiểm tra từng chức năng theo đúng lựa chọn ở mục 3.6:

| Chức năng | Kỳ vọng trong lúc chia cắt | Kỳ vọng sau khi hồi phục |
|---|---|---|
| Đặt hàng (trừ kho) | Lỗi rõ ràng, không đơn nào thành công bằng bản sao cục bộ | Tổng đã bán không vượt tồn kho ban đầu |
| Giỏ hàng | Thêm, xoá bình thường | Thay đổi từ hai vùng được gộp, không mất món |
| Hồ sơ khách | Đọc được (có thể cũ), ghi lỗi hoặc xếp hàng | Khách thấy thay đổi của mình |
| Trang sản phẩm | Hiển thị bình thường từ cache | |

Đối soát sau thử nghiệm quan trọng hơn quan sát trong lúc chạy: đếm số đơn đã tạo so với số lượng kho đã trừ, và so giỏ hàng cuối cùng với chuỗi thao tác đã gửi. Một sai lệch dù nhỏ nghĩa là có đường đi nào đó đã ghi theo kiểu AP vào dữ liệu cần CP.

## 5. Bẫy thường gặp và sự cố

### 5.1 Hiểu CAP là "chọn hai trong ba" cho cả hệ thống

- **Triệu chứng:** thiết kế ghi "hệ thống của chúng tôi là AP" rồi dùng cùng cơ chế cho cả giỏ hàng và tồn kho; bán vượt khi có sự cố mạng.
- **Nguyên nhân:** coi CAP là thuộc tính của cả hệ thống thay vì của từng thao tác.
- **Cách sửa:** chọn theo chức năng (mục 3.6); thao tác cần CP đi qua một nguồn sự thật.

### 5.2 Tin quorum là linearizable

- **Triệu chứng:** dùng Cassandra với `QUORUM` để "trừ kho an toàn", vẫn bán vượt dưới tải đồng thời.
- **Nguyên nhân:** quorum không ngăn hai lần đọc-sửa-ghi đồng thời; LWW giữ một và bỏ một (mục 3.4).
- **Cách sửa:** thao tác so sánh và đổi dùng cơ chế đồng thuận (Cassandra lightweight transaction `IF`, chậm hơn nhiều), hoặc đặt dữ liệu đó ở hệ thống hỗ trợ giao dịch.

### 5.3 LWW với đồng hồ lệch

- **Triệu chứng:** cập nhật mới bị "mất", giá trị cũ thắng.
- **Nguyên nhân:** một node có đồng hồ chạy nhanh; dấu thời gian của nó luôn lớn hơn.
- **Cách phát hiện:** theo dõi độ lệch đồng hồ (offset NTP) của mọi node.
- **Cách sửa:** đồng bộ đồng hồ chặt chẽ; với dữ liệu sửa nhiều lần, dùng phiên bản do server gán hoặc version vector thay cho thời gian.

### 5.4 Chỉ nghĩ tới chia cắt, quên độ trễ

- **Triệu chứng:** bật nhân bản đồng bộ giữa hai vùng "cho chắc", mọi lần ghi chậm thêm 40 ms, trang thanh toán chậm thấy rõ.
- **Nguyên nhân:** bỏ qua phần ELC của PACELC.
- **Cách sửa:** chỉ trả giá độ trễ cho dữ liệu cần; dữ liệu khác nhân bản bất đồng bộ.

:::pitfall Hiển thị và quyết định dùng chung một nguồn yếu
Đọc tồn kho từ cache để hiển thị là hợp lý; dùng **chính** giá trị đó để quyết định có cho đặt hàng không là bán vượt. Hiển thị có thể eventual, quyết định phải kiểm tra lại trên nguồn sự thật.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Lựa chọn | Ưu | Nhược | Chọn khi |
|---|---|---|---|
| Một primary, đọc ghi quan trọng đều vào đó | Nhất quán mạnh, đơn giản | Primary là giới hạn; vùng xa chịu độ trễ | Phần lớn hệ thống, mặc định |
| Replica bất đồng bộ + session guarantees | Đọc nhanh, gần; người dùng không thấy "lạ" | Người khác có thể thấy dữ liệu cũ vài giây | Hồ sơ, nội dung, danh mục |
| Nhân bản đồng bộ, đồng thuận (Raft, Spanner) | Linearizable, chịu mất node | Độ trễ mỗi ghi; phía thiểu số ngừng khi chia cắt | Tiền, tồn kho đa vùng |
| AP + gộp theo nghiệp vụ hoặc CRDT | Luôn nhận ghi, kể cả ngoại tuyến | Phải thiết kế phép gộp; dữ liệu có thể "sống lại" | Giỏ hàng, bộ đếm, cộng tác |
| AP + LWW mặc định | Đơn giản | Mất dữ liệu âm thầm khi xung đột | Dữ liệu chỉ thêm, không sửa |

## 7. Vận hành production

- **Đo độ trễ nhân bản** (replication lag) và cảnh báo khi vượt mức mà các lời hứa read-your-writes dựa vào; lag lớn làm tải dồn về primary (mục 4.1).
- **Đo độ lệch đồng hồ** của mọi node dùng LWW; cảnh báo khi lệch vượt vài chục mili giây.
- **Đếm xung đột** được gộp (giỏ hàng, dữ liệu AP khác): số xung đột tăng đột biến là dấu hiệu chia cắt mạng hoặc lỗi client.
- **Đối soát định kỳ** dữ liệu CP: tổng đã bán so với tồn kho đã trừ, số dư ví so với lịch sử giao dịch.
- **Diễn tập chia cắt** định kỳ (mục 4.5), vì hành vi khi mất mạng là thứ dễ bị phá vỡ nhất bởi một thay đổi nhỏ (thêm cache, thêm đường đọc từ replica).
- **Ghi rõ lựa chọn trong tài liệu thiết kế**: mỗi loại dữ liệu nằm ở đâu, mức nhất quán nào, khi chia cắt thì hành xử ra sao. Người mới vào đội cần biết điều này trước khi thêm một đường đọc mới.

## 8. Góc phỏng vấn

:::interview "Giải thích CAP và PACELC. Cho ví dụ hệ CP và AP."
CAP: khi mạng chia cắt, chọn nhất quán (linearizable, phía thiểu số từ chối) hoặc sẵn sàng (mọi node trả lời, chấp nhận cũ hoặc xung đột); P không phải thứ được bỏ. C của CAP khác C của ACID. PACELC: khi bình thường vẫn đánh đổi độ trễ lấy nhất quán. Ví dụ CP: hệ dựa trên đồng thuận (etcd, Spanner), PostgreSQL với nhân bản đồng bộ; AP: Cassandra, DynamoDB mặc định. Điểm cộng: chọn theo từng chức năng (tồn kho CP, giỏ hàng AP), không theo cả hệ thống.
:::

:::interview "Strong, read-your-writes, eventual khác nhau thế nào? Quorum R + W > N đảm bảo gì?"
Strong (linearizable): như một bản duy nhất; read-your-writes: thấy những gì chính mình ghi, rẻ hơn nhiều và giải quyết phần lớn trải nghiệm lạ; eventual: cuối cùng giống nhau. Quorum: tập đọc giao tập ghi nên đọc thấy ghi đã hoàn tất; không đảm bảo linearizable với ghi đồng thời, ghi thất bại một phần, sloppy quorum; không có giao dịch nhiều khoá. Điểm cộng: nói được cách giải quyết xung đột (LWW và rủi ro đồng hồ, version vector, CRDT, gộp theo nghiệp vụ như giỏ hàng của Dynamo).
:::

## Key takeaways

- CAP nói về lúc mạng chia cắt: chọn nhất quán (phía thiểu số từ chối) hoặc sẵn sàng (chấp nhận cũ và xung đột); P không phải thứ được bỏ.
- PACELC: khi bình thường vẫn phải chọn giữa độ trễ và nhất quán; đó là đánh đổi gặp hằng ngày.
- Giữa linearizable và eventual có các session guarantee như read-your-writes và monotonic reads, rẻ mà giải quyết phần lớn trải nghiệm "lạ".
- Quorum `R + W > N` cho đọc thấy ghi đã hoàn tất, nhưng không phải linearizable và không thay được đồng thuận cho thao tác trừ kho.
- Chọn mức nhất quán theo từng chức năng: tồn kho và tiền CP, giỏ hàng AP với phép gộp có chủ đích, hiển thị có thể eventual nhưng quyết định phải mạnh.
