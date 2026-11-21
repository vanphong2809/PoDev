---
id: art-threat-modeling-secure-sdlc
slug: threat-modeling-secure-sdlc
title: "Threat modeling và phát triển an toàn: STRIDE, audit log, sự cố, chuỗi cung ứng"
summary: "Thiết kế an toàn từ đầu: threat modeling với sơ đồ luồng dữ liệu và STRIDE, nhật ký kiểm toán không sửa được, ứng phó sự cố như lộ khoá API, bảo vệ chuỗi cung ứng phần mềm và bảo mật trong CI/CD."
topic: security
subtopic: "Chuyên gia"
level: expert
readTimeMin: 37
tags: [threat-modeling, stride, audit-log, incident-response, supply-chain, sbom, ci-cd, secure-sdlc]
updatedAt: 2026-11-13
relatedQuestions: [q-security-33, q-security-34]
relatedArticles: [owasp-injection-ssrf, service-to-service-security, cryptography-secrets]
---

Các bài trước trong chủ đề này trả lời "làm sao để đúng" cho từng kỹ thuật: lưu mật khẩu, kiểm tra token, chống injection, mã hoá. Bài này trả lời câu hỏi ở tầng trên: **làm sao để biết mình đã nghĩ tới đủ**, và hệ thống phản ứng thế nào khi, dù đã cẩn thận, điều xấu vẫn xảy ra. Đó là việc của threat modeling, nhật ký kiểm toán, quy trình ứng phó sự cố, và bảo vệ chính quy trình tạo ra phần mềm (chuỗi cung ứng). Đây là phần mà người phỏng vấn Senior+ thường dùng để phân biệt người "biết các kỹ thuật bảo mật" với người "chịu trách nhiệm bảo mật cho một hệ thống".

## 1. Tổng quan: thiết kế an toàn là một quy trình

Mục này trả lời: vì sao kỹ thuật đúng từng chỗ vẫn chưa đủ, threat modeling và quy trình phát triển an toàn là gì, và chúng đáng làm ở mức nào.

### 1.1 Vấn đề cần giải quyết

**ShopNow** ra mắt **Ví ShopNow** (nạp tiền, thanh toán bằng số dư, hoàn tiền vào ví) trong sáu tuần. Mọi endpoint đều có xác thực, mọi truy vấn đều tham số hoá. Ba tháng sau:

- Luồng hoàn tiền nhận `walletId` đích từ request: kẻ gian mua hàng bằng thẻ bị đánh cắp, yêu cầu hoàn tiền về **ví khác** rồi rút ra. Không ai từng hỏi "hoàn tiền nên đi về đâu".
- Webhook nạp tiền từ cổng thanh toán được kiểm tra chữ ký, nhưng không chống phát lại: gửi lại cùng một thông báo hợp lệ là được cộng tiền lần nữa.
- Một nhân viên hỗ trợ điều chỉnh số dư cho người quen; log ứng dụng chỉ ghi "balance updated", không ghi ai làm, và log được giữ 14 ngày.
- Một lập trình viên đẩy nhầm khoá API của cổng thanh toán lên repository công khai cá nhân; trong vòng vài phút, bot quét đã dùng khoá thử tạo giao dịch.
- Một thư viện phụ thuộc gián tiếp của ứng dụng web bị chèn mã độc ở phiên bản mới; build tự động lấy phiên bản đó vì phạm vi phiên bản không được ghim.

Không lỗi nào là lỗi kỹ thuật phức tạp. Chúng là những câu hỏi không ai đặt ra lúc thiết kế, và những quy trình không ai chuẩn bị trước.

### 1.2 Threat modeling và quy trình phát triển an toàn là gì

**Threat modeling** là cách có cấu trúc để tìm ra **những gì có thể sai** trong một thiết kế, **trước khi** xây nó. Khung phổ biến nhất là bốn câu hỏi (Adam Shostack):

1. Chúng ta đang xây gì? (mô hình hoá hệ thống)
2. Điều gì có thể sai? (liệt kê mối đe doạ, ví dụ theo STRIDE)
3. Chúng ta sẽ làm gì với nó? (biện pháp, chấp nhận, chuyển giao)
4. Chúng ta đã làm tốt chưa? (kiểm chứng, xem lại)

**Quy trình phát triển an toàn** (*secure SDLC*) là đưa các hoạt động bảo mật vào từng giai đoạn: threat modeling khi thiết kế, quy tắc code và review khi viết, kiểm thử tự động trong CI, bảo vệ quá trình build và phát hành, giám sát và ứng phó khi vận hành.

Hình dung xây một toà nhà. Kiến trúc sư không chờ có cháy mới nghĩ tới lối thoát hiểm; họ hỏi ngay trên bản vẽ "cháy ở tầng 5 thì người tầng 6 đi đâu". Toà nhà có sổ ghi ai ra vào phòng máy chủ (nhật ký kiểm toán), có diễn tập phòng cháy định kỳ (ứng phó sự cố), và kiểm tra vật liệu nhà cung cấp giao tới có đúng tiêu chuẩn không (chuỗi cung ứng).

### 1.3 Dùng để làm gì

- **Tìm lỗi thiết kế** lúc sửa còn rẻ: đổi một mũi tên trên sơ đồ rẻ hơn nhiều so với vá hệ thống đang có tiền chạy qua.
- **Ưu tiên công sức bảo mật** theo rủi ro thật, thay vì làm mọi thứ hoặc làm theo cảm tính.
- **Truy vết và chống chối bỏ**: biết ai đã làm gì khi có tranh chấp hay điều tra.
- **Giảm thời gian và thiệt hại khi có sự cố**: đã có quy trình, có công cụ, có người chịu trách nhiệm.
- **Không để phần mềm bị chiếm từ khâu build**: phụ thuộc độc hại, pipeline bị lợi dụng.

### 1.4 Ở mức nào là đủ

Threat modeling không cần là buổi họp ba ngày với tài liệu 50 trang. Một buổi 60–90 phút cho mỗi tính năng có **thay đổi ranh giới tin cậy** (thêm điểm vào, thêm bên thứ ba, xử lý tiền hay dữ liệu cá nhân) là đủ để bắt phần lớn vấn đề. Tính năng chỉ thay đổi giao diện hay logic nội bộ không đụng ranh giới thì không cần. Tương tự, quy trình ứng phó sự cố của một đội nhỏ có thể là một trang runbook, miễn là nó tồn tại và đã được diễn tập.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** các bài nấc trước của chủ đề, đặc biệt [OWASP cho backend Java](owasp-injection-ssrf), [Mã hoá và quản lý bí mật](cryptography-secrets), [Bảo mật service-to-service](service-to-service-security).

- **Mục 2**: thuật ngữ.
- **Mục 3**: bốn câu hỏi; mô hình hoá bằng sơ đồ luồng dữ liệu; STRIDE; đánh giá và xử lý rủi ro; nhật ký kiểm toán; vòng đời ứng phó sự cố; chuỗi cung ứng phần mềm.
- **Mục 4**: threat model cho Ví ShopNow, biến mối đe doạ thành test, nhật ký kiểm toán không sửa được, pipeline CI an toàn, runbook khi lộ khoá API, đo lường.
- **Mục 5–7**: bẫy; so sánh; vận hành.
- **Mục 8**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Threat model** | Mô tả hệ thống, mối đe doạ và biện pháp | Tài liệu cho luồng ví |
| **DFD** | Sơ đồ luồng dữ liệu: thực thể ngoài, tiến trình, kho dữ liệu, luồng, ranh giới tin cậy | Khách → API ví → database |
| **STRIDE** | Sáu loại đe doạ: Spoofing, Tampering, Repudiation, Information disclosure, Denial of service, Elevation of privilege | Giả mạo webhook là Spoofing |
| **Abuse case** | Kịch bản sử dụng có chủ đích xấu | Hoàn tiền về ví người khác |
| **Audit log** | Nhật ký các hành động có ý nghĩa bảo mật và nghiệp vụ, không sửa được | Ai điều chỉnh số dư, lúc nào |
| **Incident response** | Quy trình phát hiện, khoanh vùng, khắc phục, rút kinh nghiệm | Runbook khi lộ khoá |
| **SCA** | Phân tích thành phần phần mềm: phụ thuộc và lỗ hổng đã biết | OWASP Dependency-Check |
| **SAST / DAST** | Phân tích tĩnh mã nguồn / kiểm thử động ứng dụng đang chạy | Semgrep / OWASP ZAP |
| **SBOM** | Danh sách thành phần của một sản phẩm phần mềm | CycloneDX, SPDX |
| **SLSA** | Khung mức độ bảo đảm toàn vẹn của quá trình build | Provenance có chữ ký |

**Mô hình tư duy:** bảo mật của một hệ thống là bảo mật của **quy trình** tạo ra và vận hành nó. Kỹ thuật đúng từng chỗ trả lời "đã làm đúng chưa"; threat modeling trả lời "đã làm đúng **cái cần làm** chưa"; nhật ký và ứng phó sự cố trả lời "khi sai thì sao"; chuỗi cung ứng trả lời "thứ chạy trên production có đúng là thứ mình đã viết không".

## 3. Cơ chế hoạt động

Mục này đi qua cách tiến hành threat modeling từ sơ đồ tới quyết định, rồi tới các cơ chế cho phép phát hiện và phản ứng (nhật ký, ứng phó sự cố), và cách bảo vệ chuỗi cung ứng.

### 3.1 Bốn câu hỏi và thời điểm làm

Một buổi threat modeling cho một tính năng diễn ra như sau:

1. **Người tham gia**: kỹ sư thiết kế tính năng, một người từ đội khác (mắt nhìn mới), một người có kinh nghiệm bảo mật (security champion của đội hoặc đội bảo mật), chủ sản phẩm cho phần nghiệp vụ.
2. **Câu hỏi 1** (15–20 phút): vẽ sơ đồ luồng dữ liệu (mục 3.2), đánh dấu ranh giới tin cậy, ghi tài sản cần bảo vệ (tiền, dữ liệu cá nhân, khả năng phục vụ).
3. **Câu hỏi 2** (30–40 phút): đi qua từng luồng cắt ranh giới tin cậy và từng thành phần, áp dụng STRIDE (mục 3.3); thêm câu hỏi nghiệp vụ "kẻ gian muốn kiếm lợi gì từ tính năng này".
4. **Câu hỏi 3** (15–20 phút): với mỗi mối đe doạ, chọn biện pháp hoặc ghi rõ chấp nhận rủi ro, tạo ticket.
5. **Câu hỏi 4**: biện pháp được kiểm chứng bằng test (mục 4.2), threat model được xem lại khi thiết kế thay đổi hoặc sau sự cố.

**Khi nào làm**: khi thiết kế tính năng mới chạm ranh giới tin cậy; khi thêm bên thứ ba (cổng thanh toán, đối tác); khi thay đổi cách xác thực, phân quyền; khi xử lý tiền, dữ liệu cá nhân; và sau mỗi sự cố bảo mật (threat model đã bỏ sót gì).

Hệ quả thực tế: kết quả của threat modeling không phải tài liệu mà là **danh sách ticket và test**. Tài liệu chỉ có giá trị khi được cập nhật cùng thiết kế; ShopNow giữ nó dạng Markdown trong cùng repository với code, review cùng pull request thay đổi thiết kế.

### 3.2 Mô hình hoá bằng sơ đồ luồng dữ liệu

**DFD** dùng năm loại phần tử:

- **Thực thể ngoài**: người dùng, hệ thống bên ngoài (khách hàng, cổng thanh toán).
- **Tiến trình**: code xử lý dữ liệu (API ví, job đối soát).
- **Kho dữ liệu**: database, cache, hàng đợi, file.
- **Luồng dữ liệu**: mũi tên giữa các phần tử, ghi dữ liệu gì, giao thức gì.
- **Ranh giới tin cậy**: đường cắt qua các luồng, nơi mức tin cậy thay đổi (internet và hệ thống, service này và service khác, ứng dụng và database).

```text
                          ┊ ranh giới: internet / ShopNow
 [Khách hàng] ──(1) nạp tiền, thanh toán, hoàn tiền──┊──► (API Ví) ──(4)──► [DB ví: số dư, giao dịch]
                                                    ┊       │ ▲
 [Cổng thanh toán] ──(2) webhook nạp tiền thành công─┊───────┘ │(5) đọc lịch sử
                                                    ┊         │
 [Nhân viên hỗ trợ] ──(3) điều chỉnh số dư───────────┊──► (Công cụ quản trị) ──(6)──► (API Ví)
                                                    ┊
                     ranh giới: ứng dụng / database ┊ (4), (5)
```

Mỗi mũi tên cắt ranh giới là nơi tập trung câu hỏi: ai gửi, làm sao biết đúng là họ, dữ liệu có thể bị sửa không, có thể bị gửi lại không, họ có quyền làm việc này với đối tượng này không.

Hệ quả thực tế: chỉ việc vẽ sơ đồ đã lộ ra sự cố thứ nhất ở mục 1.1: luồng (1) "hoàn tiền" mang `walletId` đích từ phía khách, cắt qua ranh giới tin cậy, nên câu hỏi "ai quyết định tiền đi về đâu" xuất hiện tự nhiên.

### 3.3 STRIDE: sáu loại mối đe doạ

**STRIDE** (phát triển ở Microsoft) chia mối đe doạ thành sáu loại, mỗi loại vi phạm một thuộc tính bảo mật:

| Loại | Vi phạm | Câu hỏi | Biện pháp điển hình |
|---|---|---|---|
| **S**poofing | Xác thực | Có giả làm người hoặc hệ thống khác được không? | Xác thực mạnh, chữ ký webhook, mTLS |
| **T**ampering | Toàn vẹn | Có sửa được dữ liệu trên đường hoặc khi lưu không? | TLS, chữ ký, tính toán ở server, ràng buộc database |
| **R**epudiation | Chống chối bỏ | Có chối được việc mình đã làm không? | Nhật ký kiểm toán không sửa được |
| **I**nformation disclosure | Bí mật | Có lộ dữ liệu cho người không được phép không? | Phân quyền, mã hoá, không lộ lỗi chi tiết |
| **D**enial of service | Sẵn sàng | Có làm sập hoặc làm chậm được không? | Rate limit, giới hạn kích thước, timeout |
| **E**levation of privilege | Phân quyền | Có làm được việc vượt quyền không? | Kiểm tra quyền theo đối tượng, quyền tối thiểu |

Áp dụng theo từng phần tử của DFD: thực thể ngoài chủ yếu bị Spoofing và Repudiation; luồng dữ liệu bị Tampering, Information disclosure, DoS; kho dữ liệu bị Tampering, Information disclosure, DoS (và Repudiation nếu là nhật ký); tiến trình chịu cả sáu.

Sơ đồ dưới đây đi qua luồng thanh toán bằng số dư ví, dừng ở mỗi bước để hỏi STRIDE:

```flow
title: Phân tích STRIDE trên luồng thanh toán bằng số dư ví
actors: Khách, API Ví, DB ví, Nhật ký kiểm toán
Khách -> API Ví: POST /wallet/payments {orderId, amount}, kèm token | S: token có thể bị đánh cắp? MFA cho số tiền lớn, token ngắn hạn. T: amount do khách gửi? Lấy từ đơn hàng ở server.
API Ví -> API Ví: kiểm tra đơn thuộc khách, chưa thanh toán, ví thuộc khách | E: thanh toán đơn của người khác, dùng ví người khác? Kiểm tra sở hữu cả đơn lẻ lẫn ví.
API Ví -> DB ví: UPDATE wallets SET balance = balance - :amount WHERE id = :w AND balance >= :amount | T: hai request đồng thời tiêu gấp đôi? Cập nhật có điều kiện, khoá dòng, khoá idempotency.
DB ví --> API Ví: 1 dòng: trừ thành công | D: hàng nghìn request vào cùng ví? Rate limit theo người dùng.
API Ví -> Nhật ký kiểm toán: ai, ví nào, đơn nào, số tiền, kết quả, request id | R: khách chối đã thanh toán? Nhật ký append-only, giữ đủ lâu.
API Ví --> Khách: 200 kèm mã giao dịch | I: response lộ số dư hay thông tin ví khác? Chỉ trả trường cần thiết.
note: Mỗi câu hỏi chưa có câu trả lời thành một ticket; mỗi biện pháp đã chọn thành ít nhất một test
```

Ngoài STRIDE, với tính năng có tiền, thêm một lượt câu hỏi **nghiệp vụ**: kẻ gian kiếm lợi bằng cách nào (hoàn tiền về nơi khác, tạo giao dịch âm, khai thác chênh lệch làm tròn, lạm dụng khuyến mãi); đây là chỗ STRIDE thuần kỹ thuật dễ bỏ sót.

Hệ quả thực tế: STRIDE là **danh mục để không quên**, không phải thuật toán ra đáp án. Giá trị nằm ở việc ép nhóm hỏi đủ sáu câu cho từng mũi tên cắt ranh giới.

### 3.4 Đánh giá và xử lý rủi ro

Mỗi mối đe doạ được đánh giá sơ bộ theo **khả năng xảy ra** và **mức thiệt hại** (thấp, trung bình, cao), cho ra mức ưu tiên. Bốn cách xử lý:

1. **Giảm thiểu**: thêm biện pháp (phần lớn trường hợp).
2. **Tránh**: bỏ hoặc đổi tính năng (không cho chọn ví đích khi hoàn tiền: tiền luôn về phương thức thanh toán gốc).
3. **Chuyển giao**: bảo hiểm, hoặc để bên chuyên môn gánh (dùng trang thanh toán của cổng thanh toán thay vì tự nhận số thẻ, giảm phạm vi PCI DSS).
4. **Chấp nhận**: ghi rõ ai chấp nhận, lý do, và thời hạn xem lại.

Quyết định được ghi lại cùng threat model; rủi ro được chấp nhận phải có **người chịu trách nhiệm** đứng tên, không phải "cả đội".

Hệ quả thực tế: sự cố thứ nhất ở mục 1.1 được xử lý bằng **tránh**, không phải giảm thiểu: thay vì thêm kiểm tra phức tạp cho ví đích, bỏ luôn khả năng chọn ví đích. Lựa chọn thay đổi thiết kế thường rẻ và chắc chắn hơn thêm kiểm tra.

### 3.5 Nhật ký kiểm toán

Log ứng dụng phục vụ gỡ lỗi; **nhật ký kiểm toán** phục vụ trả lời "ai đã làm gì" với giá trị chứng cứ. Khác biệt về yêu cầu:

1. **Nội dung**: ai (người dùng, và service nếu có `act`), làm gì (hành động nghiệp vụ, không phải tên method), với đối tượng nào, lúc nào, từ đâu (IP, thiết bị, trace id), kết quả (thành công, bị từ chối và lý do), và với thay đổi dữ liệu là giá trị trước và sau.
2. **Phạm vi**: đăng nhập, thất bại xác thực, thay đổi quyền, thao tác của nhân viên trên dữ liệu khách, thao tác tiền, xuất dữ liệu, thay đổi cấu hình bảo mật, truy cập dữ liệu nhạy cảm.
3. **Không sửa được**: ứng dụng chỉ được **thêm**; không có quyền `UPDATE` hay `DELETE`. Thêm **chuỗi băm** (mỗi bản ghi chứa hash của bản ghi trước) để phát hiện xoá hoặc sửa, và sao chép sang kho có khoá ghi một lần (WORM, ví dụ S3 Object Lock) ngoài tầm với của quản trị viên ứng dụng.
4. **Tách biệt**: nhật ký kiểm toán không nằm chung kho với log gỡ lỗi (thời hạn khác, quyền truy cập khác), và không chứa bí mật hay dữ liệu nhạy cảm không cần thiết.
5. **Thời hạn giữ**: theo yêu cầu pháp lý và tranh chấp (thường từ một năm trở lên với giao dịch tiền), dài hơn hẳn log ứng dụng.

Hệ quả thực tế: sự cố thứ ba ở mục 1.1 (nhân viên điều chỉnh số dư) không thể điều tra vì không có nhật ký kiểm toán. Với tính năng xử lý tiền, nhật ký kiểm toán là yêu cầu chức năng, không phải tuỳ chọn.

### 3.6 Vòng đời ứng phó sự cố

Quy trình ứng phó sự cố theo khung NIST SP 800-61 gồm bốn giai đoạn:

1. **Chuẩn bị**: runbook cho các loại sự cố thường gặp, danh sách liên hệ (đội bảo mật, pháp chế, truyền thông, nhà cung cấp), quyền truy cập khẩn cấp, công cụ (nhật ký, khả năng thu hồi và xoay bí mật nhanh), diễn tập định kỳ.
2. **Phát hiện và phân tích**: nguồn tín hiệu (cảnh báo, quét bí mật, báo cáo từ bên ngoài, nhà cung cấp báo), xác định phạm vi và mức nghiêm trọng, mở kênh xử lý sự cố, chỉ định người chỉ huy.
3. **Khoanh vùng, loại bỏ, khôi phục**: ngăn thiệt hại lan rộng trước (thu hồi khoá, cô lập workload), rồi loại bỏ nguyên nhân, rồi khôi phục dịch vụ; thứ tự này quan trọng: không dọn dẹp bằng chứng trước khi thu thập.
4. **Sau sự cố**: postmortem không đổ lỗi, dòng thời gian từ nhật ký, nguyên nhân gốc, hành động khắc phục có người chịu trách nhiệm; cập nhật threat model và runbook.

Sự cố lộ khoá API lên git công khai minh hoạ giai đoạn 2 và 3:

```flow
title: Khoá API cổng thanh toán bị lộ trên git công khai: thu hồi, xoay, điều tra
actors: Quét bí mật, Người trực bảo mật, Cổng thanh toán, Vault và hệ thống ShopNow
Quét bí mật -> Người trực bảo mật: cảnh báo: khoá dạng sk_live_ trong repository công khai, commit 4 phút trước | Bot của kẻ xấu cũng quét git công khai trong vài phút: coi như đã bị dùng.
Người trực bảo mật -> Cổng thanh toán: tạo khoá mới, thu hồi khoá bị lộ trên dashboard của cổng | Khoanh vùng trước tiên: khoá cũ hết giá trị ngay lập tức.
Người trực bảo mật -> Vault và hệ thống ShopNow: ghi khoá mới vào Vault, khởi động lại hoặc làm mới payment-service | Thứ tự hợp lý hơn nếu cổng cho phép hai khoá cùng lúc: tạo mới, triển khai, rồi thu hồi cũ.
Vault và hệ thống ShopNow --> Người trực bảo mật: payment-service dùng khoá mới, tỉ lệ lỗi thanh toán bình thường | Kiểm tra dịch vụ không bị gián đoạn vì việc xoay khoá.
Người trực bảo mật -> Cổng thanh toán: tải nhật ký API theo khoá cũ từ lúc commit tới lúc thu hồi | Phân tích: có giao dịch, hoàn tiền, truy vấn dữ liệu khách nào không do ShopNow tạo?
Cổng thanh toán --> Người trực bảo mật: 3 lời gọi lạ từ IP không thuộc ShopNow: liệt kê khách hàng, không có giao dịch | Xác định phạm vi ảnh hưởng: có thể lộ danh sách khách của cổng thanh toán.
Người trực bảo mật -> Vault và hệ thống ShopNow: xoá khoá khỏi lịch sử git, rà soát các bí mật khác cùng repository | Xoá khỏi git là dọn dẹp, không phải biện pháp chính; bí mật đã lộ thì phải xoay.
note: Sau sự cố: đánh giá nghĩa vụ thông báo với pháp chế, postmortem, bật chặn đẩy bí mật ở mọi repository, chuyển khoá sang chỉ máy chủ thanh toán đọc được
```

Hệ quả thực tế: tốc độ là yếu tố quyết định với bí mật bị lộ; quy trình xoay bí mật phải được **chuẩn bị và diễn tập trước** (có trong runbook, có quyền, có lệnh sẵn), không phải được nghĩ ra lúc 2 giờ sáng.

### 3.7 Chuỗi cung ứng phần mềm

Thứ chạy trên production là kết quả của mã nguồn của bạn **cộng** hàng trăm thư viện **cộng** image nền **cộng** công cụ build và CI. Mỗi thành phần là một điểm có thể bị chiếm:

1. **Phụ thuộc có lỗ hổng đã biết** (CVE): phát hiện bằng SCA, xử lý theo SLA vá (ví dụ lỗ hổng nghiêm trọng có khai thác công khai: trong 48 giờ).
2. **Phụ thuộc độc hại**: gói mạo danh tên gần giống (*typosquatting*), gói hợp lệ bị chiếm tài khoản người duy trì và phát hành phiên bản độc. Giảm thiểu bằng ghim phiên bản (lockfile, không dùng phạm vi mở), dùng registry trung gian nội bộ có kiểm duyệt, chờ một khoảng trước khi lấy phiên bản mới, và đánh giá thư viện trước khi thêm.
3. **Image nền**: dùng image tối thiểu (distroless), ghim theo digest, quét lỗ hổng, cập nhật định kỳ.
4. **Quá trình build**: CI là nơi có quyền ghi vào registry và deploy lên production, nên là mục tiêu giá trị cao. Biện pháp: CI không dùng khoá cloud tĩnh mà dùng **OIDC federation** (CI tự xin token ngắn hạn từ cloud bằng danh tính của workflow), quyền tối thiểu cho từng job, ghim action và plugin theo commit hash, tách build khỏi deploy.
5. **Tính xác thực của artifact**: **ký** image và artifact (Sigstore cosign), sinh **provenance** (ai build, từ commit nào, bằng quy trình nào, theo khung SLSA), và **kiểm tra chữ ký khi deploy** (admission controller trên Kubernetes chỉ chạy image có chữ ký hợp lệ).
6. **SBOM**: danh sách đầy đủ thành phần của mỗi bản phát hành (CycloneDX, SPDX); khi một CVE mới được công bố, trả lời được trong vài phút "service nào đang dùng thư viện này, phiên bản nào".

Hệ quả thực tế: sự cố thứ năm ở mục 1.1 bị chặn bởi ghim phiên bản và registry trung gian; sự cố cỡ Log4Shell (bài [OWASP cho backend Java](owasp-injection-ssrf)) được xử lý trong vài giờ thay vì vài tuần nhờ SBOM trả lời ngay câu hỏi "chúng ta có bị ảnh hưởng không".

## 4. Sử dụng trong thực tế

Phần này áp dụng cho Ví ShopNow: threat model đầy đủ, biến mối đe doạ thành test, nhật ký kiểm toán không sửa được, pipeline CI an toàn, runbook xử lý bí mật bị lộ, và cách đo lường.

### 4.1 Threat model cho Ví ShopNow

Kết quả buổi threat modeling (rút gọn, các dòng chính), dựa trên sơ đồ ở mục 3.2:

| # | Phần tử | STRIDE | Mối đe doạ | Biện pháp | Trạng thái |
|---|---|---|---|---|---|
| 1 | Luồng (1) hoàn tiền | E | Hoàn tiền về ví do khách chọn | **Tránh**: tiền luôn về phương thức thanh toán gốc | Đã sửa |
| 2 | Luồng (1) thanh toán | T | Khách gửi `amount` khác giá đơn | Số tiền lấy từ đơn ở server | Đã có |
| 3 | DB ví | T | Hai request đồng thời tiêu gấp đôi số dư | `UPDATE ... WHERE balance >= :amount`, khoá idempotency | Đã có test |
| 4 | Luồng (2) webhook | S | Giả mạo thông báo nạp tiền | HMAC trên body thô, timestamp ±5 phút | Đã có |
| 5 | Luồng (2) webhook | T/R | Phát lại webhook hợp lệ | Lưu id sự kiện, ràng buộc unique, xử lý idempotent | Đã sửa |
| 6 | Luồng (3) điều chỉnh số dư | E | Nhân viên tự điều chỉnh cho người quen | Hạn mức, phê duyệt hai người trên 1 triệu đồng | Đã sửa |
| 7 | Luồng (3) | R | Chối việc điều chỉnh | Nhật ký kiểm toán append-only, chuỗi băm, WORM | Đã sửa |
| 8 | API Ví | I | Lộ số dư qua thông báo lỗi | Lỗi chung, không trả số dư trong lỗi | Đã có |
| 9 | API Ví | D | Dò mã giao dịch, spam thanh toán | Rate limit theo người dùng và theo ví | Đã có |
| 10 | Tài khoản khách | S | Chiếm tài khoản rồi tiêu số dư | MFA cho thanh toán trên ngưỡng, thông báo mỗi giao dịch | Chấp nhận một phần, xem lại quý sau |
| 11 | Khoá API cổng thanh toán | I | Lộ khoá | Chỉ trong Vault, chỉ payment-service đọc, quét bí mật | Đã sửa sau sự cố |

Các điểm quyết định:

1. **Mỗi dòng có trạng thái và người chịu trách nhiệm** (cột người phụ trách lược bỏ ở đây); dòng 10 là rủi ro được chấp nhận một phần, có ngày xem lại.
2. **Dòng 1 chọn tránh thay vì giảm thiểu**: bỏ tính năng rủi ro rẻ hơn kiểm tra nó.
3. **Dòng 6 thêm quy trình** (phê duyệt hai người), không chỉ thêm code: nhiều mối đe doạ từ người bên trong được xử lý bằng quy trình và nhật ký.
4. **Tài liệu nằm trong repository** (`docs/threat-models/wallet.md`), được cập nhật trong cùng pull request khi thiết kế ví thay đổi.

### 4.2 Biến mối đe doạ thành test

Mỗi biện pháp trong bảng có ít nhất một test chứng minh nó hoạt động, viết dưới dạng **abuse case**:

```java
@SpringBootTest
@AutoConfigureMockMvc
class WalletAbuseCasesTest {
    @Autowired MockMvc mvc;
    @Autowired WalletRepository wallets;

    @Test   // dòng 3: tiêu gấp đôi số dư bằng request đồng thời
    void concurrentPaymentsCannotOverdraw() throws Exception {
        long walletId = fixtures.walletWithBalance(customer42, 100_000);
        long order1 = fixtures.unpaidOrder(customer42, 80_000), order2 = fixtures.unpaidOrder(customer42, 80_000);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            List<Future<Integer>> results = List.of(
                pool.submit(() -> pay(customer42, order1)), pool.submit(() -> pay(customer42, order2)));
            long ok = results.stream().filter(f -> status(f) == 200).count();
            assertThat(ok).isEqualTo(1);
        }
        assertThat(wallets.balanceOf(walletId)).isEqualTo(20_000);
    }

    @Test   // dòng 5: phát lại webhook hợp lệ
    void replayedTopUpWebhookCreditsOnce() throws Exception {
        String body = fixtures.topUpEvent("evt_123", customer42Wallet, 50_000);
        for (int i = 0; i < 3; i++) {
            mvc.perform(signedWebhook(body)).andExpect(status().isOk());
        }
        assertThat(wallets.balanceOf(customer42Wallet)).isEqualTo(50_000);
    }

    @Test   // dòng 1: không chọn được nơi nhận hoàn tiền
    void refundIgnoresClientSuppliedDestination() throws Exception {
        mvc.perform(post("/api/wallet/refunds").with(customer(customer42)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"orderId\": 5001, \"walletId\": 999}"))
           .andExpect(status().isOk());
        assertThat(wallets.balanceOf(999L)).isZero();               // tiền không về ví 999
    }
}
```

Các điểm quyết định:

1. **Tên test mô tả mối đe doạ**, dẫn chiếu số dòng của threat model; khi ai đó sửa code làm test hỏng, họ thấy ngay mình đang mở lại lỗ hổng nào.
2. **Test đồng thời** cho mọi thao tác trừ tiền: lỗi tranh chấp không lộ ra với test tuần tự.
3. **Test bằng request thật qua MockMvc** (kèm bảo mật), không gọi thẳng service: biện pháp có thể nằm ở filter, validator hay service.

### 4.3 Nhật ký kiểm toán không sửa được

```sql
CREATE TABLE audit_events (
    seq          bigserial    PRIMARY KEY,
    occurred_at  timestamptz  NOT NULL DEFAULT now(),
    actor        text         NOT NULL,                 -- user id hoặc service, kèm act nếu có
    action       text         NOT NULL,                 -- wallet.adjust, wallet.refund, auth.login_failed
    target       text         NOT NULL,                 -- wallet:123
    outcome      text         NOT NULL,                 -- allowed, denied:<lý do>
    details      jsonb        NOT NULL,                 -- trước/sau, số tiền, trace id; không chứa bí mật
    prev_hash    bytea        NOT NULL,
    hash         bytea        NOT NULL
);
REVOKE UPDATE, DELETE, TRUNCATE ON audit_events FROM wallet_app;
GRANT INSERT, SELECT ON audit_events TO wallet_app;
```

```java
@Service
public class AuditLog {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    @Transactional(propagation = Propagation.MANDATORY)                     // ghi trong transaction nghiệp vụ
    public void record(String actor, String action, String target, String outcome, Map<String, Object> details) {
        byte[] prev = jdbc.query("SELECT hash FROM audit_events ORDER BY seq DESC LIMIT 1 FOR UPDATE",
                rs -> rs.next() ? rs.getBytes(1) : new byte[32]);
        String payload = String.join("|", actor, action, target, outcome, canonical(details));
        byte[] hash = sha256(concat(prev, payload.getBytes(StandardCharsets.UTF_8)));
        jdbc.update("""
                INSERT INTO audit_events(actor, action, target, outcome, details, prev_hash, hash)
                VALUES (?, ?, ?, ?, ?::jsonb, ?, ?)
                """, actor, action, target, outcome, canonical(details), prev, hash);
    }
}
```

Các điểm quyết định:

1. **`MANDATORY`**: bản ghi kiểm toán commit cùng thay đổi nghiệp vụ; không có điều chỉnh số dư nào thành công mà thiếu nhật ký, và ngược lại.
2. **Chuỗi băm**: một job hằng ngày tính lại chuỗi và cảnh báo nếu đứt; xoá hay sửa một bản ghi (bằng tài khoản quản trị database) sẽ bị phát hiện.
3. **`FOR UPDATE` trên bản ghi cuối** tuần tự hoá việc ghi để chuỗi đúng thứ tự; với lượng ghi lớn, chia chuỗi theo phân vùng (mỗi ví hoặc mỗi giờ một chuỗi) để không thành nút thắt. Phần chuẩn hoá `canonical` và các hàm băm được rút gọn.
4. **Bản sao ngoài tầm với**: một consumer CDC sao chép bảng sang bucket có Object Lock ở chế độ tuân thủ (không ai xoá được trước hạn, kể cả tài khoản quản trị), thời hạn giữ 5 năm.
5. **Quyền đọc nhật ký** riêng cho đội kiểm soát nội bộ; nhân viên hỗ trợ không đọc được nhật ký về chính mình.

### 4.4 Pipeline CI an toàn

```yaml
# .github/workflows/build.yml (rút gọn)
name: build
on: [pull_request, push]
permissions:
  contents: read                       # quyền tối thiểu mặc định cho mọi job
jobs:
  verify:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@<commit-sha>                 # ghim theo commit hash, không theo tag
        with: { fetch-depth: 0 }
      - uses: gitleaks/gitleaks-action@<commit-sha>         # chặn bí mật trong commit
      - uses: actions/setup-java@<commit-sha>
        with: { distribution: temurin, java-version: '21' }
      - run: ./mvnw -B verify                               # test, gồm abuse case ở mục 4.2
      - run: ./mvnw -B org.owasp:dependency-check-maven:check -DfailBuildOnCVSS=7
      - run: ./mvnw -B org.cyclonedx:cyclonedx-maven-plugin:makeAggregateBom   # SBOM
      - uses: returntocorp/semgrep-action@<commit-sha>      # phân tích tĩnh
  publish:
    needs: verify
    if: github.ref == 'refs/heads/main'
    runs-on: ubuntu-latest
    permissions:
      contents: read
      id-token: write                  # cho OIDC federation và ký không khoá
    steps:
      - uses: aws-actions/configure-aws-credentials@<commit-sha>
        with:
          role-to-assume: arn:aws:iam::123456789012:role/ci-publish-wallet   # không có access key tĩnh
          aws-region: ap-southeast-1
      - run: docker build -t $IMAGE . && docker push $IMAGE
      - uses: aquasecurity/trivy-action@<commit-sha>
        with: { image-ref: '${{ env.IMAGE }}', severity: 'CRITICAL,HIGH', exit-code: '1' }
      - uses: sigstore/cosign-installer@<commit-sha>
      - run: cosign sign --yes $IMAGE@$DIGEST               # ký bằng danh tính OIDC của workflow
      - run: cosign attest --yes --type cyclonedx --predicate target/bom.json $IMAGE@$DIGEST
```

Các điểm quyết định:

1. **`permissions` tối thiểu**: token của workflow mặc định chỉ đọc; chỉ job `publish` có `id-token: write`.
2. **OIDC federation thay access key tĩnh**: role trên AWS chỉ tin token OIDC từ đúng repository và đúng nhánh `main` (điều kiện trong trust policy), chỉ có quyền đẩy vào một registry; không còn khoá cloud nào nằm trong CI để bị lộ.
3. **Action ghim theo commit hash**: tag có thể bị di chuyển sang mã độc nếu tài khoản của tác giả action bị chiếm.
4. **Cổng chặn**: bí mật trong commit, CVE có điểm từ 7, lỗ hổng nghiêm trọng trong image làm build thất bại; ngoại lệ được ghi vào file loại trừ có hạn dùng và người duyệt.
5. **Ký image và đính kèm SBOM**: phía Kubernetes, admission controller (Kyverno hoặc Sigstore policy-controller) chỉ cho chạy image có chữ ký của workflow này.

### 4.5 Runbook khi lộ khoá API

Runbook của ShopNow cho bí mật bị lộ, rút gọn thành các bước có lệnh sẵn:

1. **Xác nhận và mở sự cố** (5 phút): loại bí mật, nơi lộ, thời điểm lộ; mở kênh sự cố, chỉ định người chỉ huy.
2. **Thu hồi hoặc xoay ngay** (15 phút), không chờ điều tra xong:

```bash
# ghi khoá mới vào Vault (khoá mới tạo trên dashboard của nhà cung cấp)
vault kv put secret/payment-service/gateway api_key="$NEW_KEY"
# làm mới service để nạp khoá mới
kubectl -n payments rollout restart deployment/payment-service
kubectl -n payments rollout status deployment/payment-service --timeout=5m
# sau khi xác nhận giao dịch chạy bình thường: thu hồi khoá cũ trên dashboard nhà cung cấp
```

3. **Xác định phạm vi** (1–4 giờ): nhật ký của nhà cung cấp theo khoá cũ trong khoảng từ lúc lộ tới lúc thu hồi; nhật ký kiểm toán và log ứng dụng; xác định giao dịch, dữ liệu bị truy cập.
4. **Dọn dẹp**: xoá bí mật khỏi lịch sử git (`git filter-repo --replace-text`), yêu cầu nền tảng xoá cache nếu là repository công khai; nhắc lại rằng bước này **không** thay cho bước 2.
5. **Thông báo**: pháp chế đánh giá nghĩa vụ thông báo theo quy định bảo vệ dữ liệu cá nhân áp dụng (ví dụ GDPR yêu cầu thông báo cơ quan giám sát trong 72 giờ kể từ khi biết về vi phạm) và theo hợp đồng với đối tác.
6. **Postmortem** trong 5 ngày làm việc: dòng thời gian, nguyên nhân gốc (vì sao khoá có thể nằm trên máy lập trình viên), hành động khắc phục.

Các điểm quyết định:

1. **Thứ tự "xoay trước, điều tra sau"** cho bí mật: mỗi phút chờ là thêm cơ hội cho kẻ đã nhặt được khoá.
2. **Lệnh viết sẵn và đã chạy thử** trong diễn tập; người trực không phải nhớ cú pháp lúc nửa đêm.
3. **Mỗi loại bí mật một mục trong runbook** (khoá cổng thanh toán, mật khẩu database, khoá ký JWT, bí mật client OAuth2), vì cách xoay và ảnh hưởng khác nhau: xoay khoá ký JWT làm mọi access token hết hiệu lực (bài [JWT](jwt-token-auth)).

### 4.6 Đo lường

Không đo thì không biết quy trình có chạy không. ShopNow theo dõi hằng tháng:

| Chỉ số | Mục tiêu | Ý nghĩa |
|---|---|---|
| Tỉ lệ tính năng chạm ranh giới tin cậy có threat model | 100% | Quy trình thiết kế có được tuân thủ |
| Thời gian vá CVE nghiêm trọng (trung vị) | Dưới 48 giờ | Khả năng phản ứng với chuỗi cung ứng |
| Số bí mật bị chặn trong CI | Theo dõi xu hướng | Thói quen của đội, hiệu quả của chặn sớm |
| Bí mật lọt tới repository | 0 | Lớp chặn trước commit có hiệu quả |
| Thời gian từ phát hiện tới thu hồi bí mật | Dưới 30 phút | Runbook và công cụ có sẵn sàng |
| Tỉ lệ image chạy trên production có chữ ký | 100% | Chuỗi cung ứng được cưỡng chế |
| Diễn tập sự cố mỗi quý | 1 | Quy trình còn sống |

Các chỉ số được trình bày trong buổi xem lại hằng quý của kỹ thuật, cùng các postmortem; chỉ số xấu đi là đầu vào để ưu tiên công việc, không phải để đổ lỗi.

## 5. Bẫy thường gặp và sự cố

### 5.1 Threat model làm một lần rồi để đó

- **Triệu chứng:** tài liệu threat model mô tả hệ thống của hai năm trước.
- **Nguyên nhân:** coi là thủ tục trước khi ra mắt.
- **Cách sửa:** đặt trong repository, cập nhật cùng pull request thay đổi thiết kế, xem lại sau sự cố.

### 5.2 Quét mà không xử lý

- **Triệu chứng:** báo cáo quét có hàng trăm cảnh báo, không ai đọc; build vẫn qua.
- **Cách sửa:** cổng chặn theo mức nghiêm trọng, danh sách ngoại lệ có hạn và người duyệt, SLA vá.

### 5.3 Nhật ký kiểm toán sửa được

- **Triệu chứng:** nhật ký nằm cùng database, tài khoản ứng dụng có quyền xoá.
- **Cách sửa:** chỉ `INSERT`, chuỗi băm, bản sao WORM ngoài tầm với của quản trị viên ứng dụng.

### 5.4 Xoá bí mật khỏi git mà không xoay

- **Triệu chứng:** sau khi "dọn" lịch sử, khoá cũ vẫn hoạt động.
- **Cách sửa:** bí mật lộ là đã lộ; thu hồi và xoay trước, dọn sau.

:::pitfall CI có quyền production bằng khoá tĩnh
Access key cloud lưu trong biến bí mật của CI có quyền deploy lên production là mục tiêu số một: bất kỳ pull request độc hại nào chạy được trong CI, hay bất kỳ action bị chiếm nào, đều có thể đọc nó. Dùng OIDC federation với điều kiện theo repository và nhánh, quyền tối thiểu theo job, và không chạy job có quyền với code từ fork.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Phương pháp threat modeling | Ưu | Nhược | Hợp với |
|---|---|---|---|
| STRIDE theo DFD | Dễ học, có cấu trúc, phủ rộng | Có thể sinh nhiều mục hiển nhiên | Phần lớn tính năng |
| Attack tree | Đi sâu một mục tiêu cụ thể của kẻ tấn công | Tốn công, dễ thiếu nhánh | Tài sản giá trị cao (ví, khoá ký) |
| PASTA | Gắn với rủi ro kinh doanh, nhiều giai đoạn | Nặng, cần đội chuyên trách | Tổ chức lớn, hệ thống quan trọng |
| Câu hỏi nhanh theo danh mục | Nhanh, dễ áp dụng | Phụ thuộc chất lượng danh mục | Thay đổi nhỏ |

| Kiểm thử bảo mật tự động | Tìm được | Không tìm được |
|---|---|---|
| SAST (Semgrep, CodeQL) | Mẫu code nguy hiểm (ghép chuỗi SQL, `ObjectInputStream`) | Lỗi logic nghiệp vụ, lỗi phân quyền theo đối tượng |
| SCA (Dependency-Check) | CVE trong phụ thuộc | Gói độc chưa được công bố |
| DAST (ZAP) | Lỗi trên ứng dụng chạy thật (header, XSS phản chiếu) | Code không được gọi trong quá trình quét |
| Abuse case trong test | Đúng các mối đe doạ của threat model | Mối đe doạ chưa ai nghĩ tới |
| Pentest, bug bounty | Lỗi do con người sáng tạo tìm ra | Không liên tục, tốn kém |

Không có công cụ nào thay được threat modeling cho lỗi thiết kế và lỗi nghiệp vụ; không có threat model nào thay được công cụ cho lỗi lặp lại hàng nghìn lần trong code. Hai bên bổ sung cho nhau.

## 7. Vận hành production

- **Security champion** ở mỗi đội: người được đào tạo thêm, tham gia threat modeling của đội, là cầu nối với đội bảo mật; nhân rộng năng lực mà không cần đội bảo mật lớn.
- **SLA vá** theo mức nghiêm trọng và việc có khai thác công khai hay không; theo dõi bằng dashboard, có người chịu trách nhiệm ở mỗi service.
- **Diễn tập sự cố** (tabletop) mỗi quý với kịch bản thật: lộ khoá, chiếm tài khoản nhân viên, phụ thuộc độc hại; kiểm tra runbook, quyền khẩn cấp, danh sách liên hệ.
- **Nhận báo cáo từ bên ngoài**: trang chính sách công bố lỗ hổng, địa chỉ liên hệ (`security.txt`), có thể kèm chương trình bug bounty; mỗi báo cáo hợp lệ thành một test hồi quy.
- **Nhật ký đủ để điều tra**: thời hạn giữ log ứng dụng, log truy cập, nhật ký kiểm toán, nhật ký của nhà cung cấp cloud (CloudTrail) phải dài hơn thời gian thường cần để phát hiện một sự cố (thường tính bằng tháng).
- **Nghĩa vụ pháp lý**: phối hợp với pháp chế về yêu cầu bảo vệ dữ liệu cá nhân và thông báo vi phạm của từng thị trường; đưa vào runbook.
- **Postmortem không đổ lỗi**: mục tiêu là sửa hệ thống và quy trình, để người trong cuộc dám báo cáo sớm và đầy đủ.

## 8. Góc phỏng vấn

:::interview "Thực hiện threat modeling (STRIDE) cho luồng thanh toán thế nào?"
Theo bốn câu hỏi: đang xây gì (vẽ DFD: khách, cổng thanh toán, API thanh toán, database, nhật ký; đánh dấu ranh giới tin cậy), điều gì có thể sai, sẽ làm gì, đã làm tốt chưa. Áp dụng STRIDE cho từng luồng cắt ranh giới: Spoofing (token bị đánh cắp, webhook giả: MFA cho số tiền lớn, HMAC), Tampering (số tiền do client gửi, tiêu gấp đôi: tính ở server, cập nhật có điều kiện, idempotency), Repudiation (nhật ký kiểm toán append-only), Information disclosure (lỗi chi tiết, dữ liệu thẻ: không tự lưu thẻ), DoS (rate limit), Elevation of privilege (thanh toán đơn hay ví của người khác: kiểm tra sở hữu); cộng câu hỏi nghiệp vụ (hoàn tiền đi đâu, giá trị âm, khuyến mãi). Mỗi mối đe doạ được giảm thiểu, tránh, chuyển giao hoặc chấp nhận có người đứng tên; mỗi biện pháp có test abuse case; tài liệu sống cùng code.
:::

:::interview "Khoá API bị lộ lên git công khai: bạn xử lý thế nào? Bảo vệ chuỗi cung ứng phần mềm ra sao?"
Coi là đã bị dùng (bot quét git công khai trong vài phút): xoay và thu hồi ngay theo runbook (tạo khoá mới, cập nhật kho bí mật, làm mới service, thu hồi khoá cũ), rồi mới điều tra phạm vi qua nhật ký của nhà cung cấp và nhật ký kiểm toán, dọn lịch sử git (không thay cho xoay), đánh giá nghĩa vụ thông báo, postmortem và phòng ngừa (quét bí mật trước commit và trong CI, bí mật chỉ trong kho, OIDC federation cho CI). Chuỗi cung ứng: SCA và SLA vá CVE, ghim phiên bản và registry trung gian chống gói độc, image tối thiểu ghim digest, CI quyền tối thiểu và action ghim commit hash, ký image và provenance (cosign, SLSA), admission controller chỉ chạy image có chữ ký, SBOM để trả lời nhanh "có bị ảnh hưởng không" khi có CVE mới.
:::

## Key takeaways

- Threat modeling theo bốn câu hỏi, trên sơ đồ luồng dữ liệu, tập trung vào các luồng cắt ranh giới tin cậy.
- STRIDE là danh mục để không quên; thêm câu hỏi nghiệp vụ cho tính năng có tiền; kết quả là ticket và test, không phải tài liệu.
- Tránh rủi ro bằng đổi thiết kế thường rẻ và chắc hơn thêm kiểm tra; rủi ro chấp nhận phải có người đứng tên.
- Nhật ký kiểm toán chỉ thêm, có chuỗi băm và bản sao WORM, ghi cùng transaction với thao tác nghiệp vụ.
- Bí mật bị lộ: xoay và thu hồi trước, điều tra sau, theo runbook đã diễn tập.
- Chuỗi cung ứng: SCA và SLA vá, ghim phiên bản, CI quyền tối thiểu với OIDC, ký artifact, SBOM.
