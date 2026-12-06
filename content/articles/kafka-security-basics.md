---
id: art-kafka-security-basics
slug: kafka-security-basics
title: "Bảo mật Kafka cơ bản: listener, TLS, SASL/SCRAM, ACL và cấu hình client"
summary: "Bảo mật một cluster Kafka từ đầu: listener và giao thức bảo mật, mã hoá bằng TLS, xác thực bằng SASL/SCRAM, phân quyền bằng ACL cho producer và consumer, quản lý user, cấu hình client Spring và các lỗi thường gặp."
topic: kafka
subtopic: "Nền tảng"
level: basic
readTimeMin: 29
tags: [kafka, security, sasl, scram, acl, tls]
updatedAt: 2026-11-28
relatedQuestions: [q-kafka-51, q-kafka-52]
relatedArticles: [https-tls-basics, kafka-topic-management]
---

Một broker Kafka mặc định nghe trên cổng 9092 bằng PLAINTEXT: không mã hoá, không hỏi ai đang kết nối, và ai kết nối được là đọc được mọi topic, ghi được mọi topic, xoá được mọi topic. Trên máy dev đó là tiện; trên một mạng có nhiều đội, đó là một sự cố đang chờ xảy ra: một script debug đọc nhầm topic thanh toán, một service ghi nhầm vào topic của đội khác, một kỹ sư xoá topic production từ laptop. Bài này đi qua ba lớp bảo mật của Kafka (mã hoá, xác thực, phân quyền) và cách cấu hình chúng, với các lỗi đã tái hiện trên một broker Kafka 4.1.1 bật SASL/SCRAM và ACL.

## 1. Tổng quan: bảo mật Kafka gồm những gì

Mục này trả lời: vì sao cần bảo mật Kafka ngay cả trong mạng nội bộ, ba lớp bảo mật làm gì, và nên chọn cơ chế nào.

### 1.1 Vấn đề cần giải quyết

Cluster Kafka của **ShopNow** chạy PLAINTEXT trong mạng nội bộ suốt hai năm, với lý do "chỉ service nội bộ mới kết nối được". Một quý có bốn sự việc:

- **Đọc nhầm dữ liệu nhạy cảm.** Một kỹ sư dùng console consumer để debug, gõ nhầm tên topic, đọc `payments.payment-events.v1` chứa thông tin thanh toán lên màn hình laptop.
- **Ghi nhầm topic.** Một service mới copy cấu hình của service khác và ghi sự kiện thử nghiệm vào `orders.order-events.v1` production.
- **Xoá nhầm topic.** Một script dọn dẹp chạy với bootstrap server production thay vì staging.
- **Không biết ai làm.** Khi điều tra, log broker chỉ có địa chỉ IP của pod (thay đổi liên tục); không có danh tính nào.
- **Kiểm toán thất bại.** Đợt kiểm tra tuân thủ yêu cầu dữ liệu thanh toán được mã hoá trên đường truyền và chỉ service được phép mới đọc được.

### 1.2 Bảo mật Kafka là gì

Kafka có ba lớp bảo mật độc lập, cấu hình riêng:

| Lớp | Câu hỏi | Cơ chế trong Kafka |
|---|---|---|
| **Mã hoá** (encryption) | Ai nghe lén được dữ liệu trên đường truyền? | TLS (giao thức `SSL` trong cấu hình) |
| **Xác thực** (authentication) | Ai đang kết nối? | mTLS, SASL (SCRAM, PLAIN, GSSAPI/Kerberos, OAUTHBEARER) |
| **Phân quyền** (authorization) | Người đó được làm gì? | ACL qua authorizer (`StandardAuthorizer` trong KRaft) |

Mỗi **listener** (cổng nghe) của broker có một **giao thức bảo mật**, là tổ hợp của mã hoá và xác thực:

| Giao thức | Mã hoá | Xác thực |
|---|---|---|
| `PLAINTEXT` | Không | Không (principal là `ANONYMOUS`) |
| `SSL` | TLS | Không, hoặc bằng chứng chỉ client (mTLS) |
| `SASL_PLAINTEXT` | Không | SASL |
| `SASL_SSL` | TLS | SASL |

Kết quả của xác thực là một **principal** (ví dụ `User:order-service`); authorizer kiểm tra mỗi yêu cầu (ghi topic, đọc topic, gia nhập group, tạo topic) dựa trên principal đó và danh sách ACL.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một toà văn phòng. **Mã hoá** là xe chở hồ sơ có khoá, ai đứng ngoài đường cũng không đọc được. **Xác thực** là cửa ra vào có quẹt thẻ: biết chính xác ai vào. **Phân quyền** là thẻ chỉ mở được những phòng được cấp: nhân viên kho vào kho, không vào phòng kế toán. Một toà nhà chỉ có cửa quẹt thẻ mà mọi thẻ mở mọi phòng thì vẫn không an toàn; một toà nhà mọi phòng có khoá nhưng cửa chính không ai kiểm tra thì không biết ai đã mở.

Phép so sánh đúng ở chỗ: ba lớp bổ sung cho nhau, thiếu lớp nào cũng hở. Nó thiếu một điểm: trong Kafka, "phòng" không chỉ là topic, mà còn là consumer group, cluster (tạo topic, sửa cấu hình) và transactional id; quên quyền group thì consumer vẫn không chạy được.

**Vị trí trong hệ thống.**

```text
 Client (order-service)                       Broker
 security.protocol=SASL_SSL                   listener EXTERNAL (SASL_SSL, cổng 9094)
 sasl.mechanism=SCRAM-SHA-512   ── TLS ──▶      1. TLS handshake (mã hoá, client kiểm tra chứng chỉ broker)
 username/password (từ secret)                  2. SASL/SCRAM: xác thực → principal User:order-service
                                                3. Mỗi request: authorizer kiểm tra ACL
                                                   WRITE topic orders.* ? ALLOW
                                                   DESCRIBE topic orders.* ? ALLOW
                                                   không có ACL phù hợp → từ chối (mặc định)
 Broker ↔ broker, broker ↔ controller: listener riêng, cũng nên mã hoá và xác thực
```

### 1.3 Dùng để làm gì

- **Bảo vệ dữ liệu trên đường truyền** giữa client và broker, giữa các broker.
- **Biết ai làm gì**: mọi request gắn với một principal, ghi được vào log kiểm toán.
- **Giới hạn phạm vi sai sót**: service chỉ ghi được topic của mình, công cụ debug chỉ đọc được topic không nhạy cảm, không ai ngoài đội nền tảng tạo hay xoá được topic.
- **Đáp ứng yêu cầu tuân thủ** (dữ liệu thanh toán, dữ liệu cá nhân).
- **Tách môi trường**: thông tin đăng nhập của staging không dùng được trên production.

### 1.4 Chọn cơ chế xác thực

| Cơ chế | Cách xác thực | Ưu | Nhược | Hợp khi |
|---|---|---|---|---|
| **SASL/SCRAM-SHA-512** | Tên + mật khẩu, broker lưu hash có salt | Đơn giản, user quản lý bằng lệnh, không cần hạ tầng thêm | Phải phân phối và xoay mật khẩu | Mặc định tốt cho nhiều công ty |
| **mTLS** | Chứng chỉ client | Không có mật khẩu; hợp với hạ tầng có PKI sẵn (service mesh) | Cấp, xoay, thu hồi chứng chỉ phức tạp | Đã có PKI tự động |
| **SASL/OAUTHBEARER** | Token OAuth/OIDC từ identity provider | Dùng chung danh tính với hệ thống khác, token ngắn hạn | Phụ thuộc IdP; cấu hình phức tạp hơn | Có IdP trung tâm |
| **SASL/GSSAPI (Kerberos)** | Ticket Kerberos | Tích hợp Active Directory | Vận hành Kerberos nặng | Môi trường doanh nghiệp đã dùng Kerberos |
| **SASL/PLAIN** | Tên + mật khẩu gửi nguyên văn | Đơn giản nhất | Mật khẩu đi nguyên văn (bắt buộc TLS); mặc định đọc user từ file cấu hình | Thường dùng với callback tới hệ thống khác |

**Khi nào có thể chưa cần đủ ba lớp:** cluster dev cá nhân; cluster nằm trong mạng cô lập mà mọi client do cùng một đội quản lý. Ngay cả khi đó, ACL tối thiểu (không cho xoá topic) vẫn đáng làm. Cluster dùng chung giữa nhiều đội hoặc chứa dữ liệu nhạy cảm cần đủ cả ba.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kafka nhập môn](kafka-fundamentals), [HTTPS và TLS cơ bản](https-tls-basics).

- **Mục 2**: thuật ngữ và mô hình tư duy "principal, resource, operation".
- **Mục 3**: listener và giao thức, TLS, SASL/SCRAM, authorizer và ACL, quyền cần cho producer và consumer, user và mật khẩu, lỗi phía client.
- **Mục 4**: cấu hình broker với SASL và ACL, tạo user SCRAM, cấp quyền cho order-service và notification-service, cấu hình client Spring Boot, TLS cho listener, quản lý ACL bằng code, kiểm tra.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Môi trường thử nghiệm trong bài dùng `SASL_PLAINTEXT` (SCRAM không TLS) để tập trung vào xác thực và ACL; cấu hình TLS ở mục 3.2 và 4.5 theo tài liệu chính thức, chưa chạy thử trong bài này. Production luôn dùng `SASL_SSL`.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Listener** | Một cổng nghe của broker với tên và giao thức bảo mật | `EXTERNAL://:9094` |
| **listener.security.protocol.map** | Gán giao thức cho từng tên listener | `EXTERNAL:SASL_SSL` |
| **Principal** | Danh tính sau xác thực | `User:order-service` |
| **Authorizer** | Thành phần kiểm tra quyền; trong KRaft là `StandardAuthorizer` | `authorizer.class.name=...StandardAuthorizer` |
| **ACL** | Luật: principal, host, operation, resource, allow/deny | Cho `User:order-service` WRITE topic tiền tố `orders.` |
| **Resource type** | Loại tài nguyên | `TOPIC`, `GROUP`, `CLUSTER`, `TRANSACTIONAL_ID` |
| **Pattern type** | Cách khớp tên | `LITERAL`, `PREFIXED` |
| **Operation** | Hành động | `READ`, `WRITE`, `DESCRIBE`, `CREATE`, `DELETE`, `ALTER`, `IDEMPOTENT_WRITE`, `ALL` |
| **super.users** | Principal bỏ qua mọi kiểm tra ACL | `User:admin` |
| **SCRAM** | Cơ chế xác thực bằng mật khẩu, broker chỉ lưu hash có salt | `SCRAM-SHA-512` |
| **JAAS config** | Chuỗi cấu hình đăng nhập SASL của client | `ScramLoginModule required username=... password=...;` |

**Mô hình tư duy: mỗi request là câu hỏi "principal P có được làm operation O trên resource R không?"**

```text
 Producer gửi record vào orders.order-events.v1:
   P = User:order-service,  O = WRITE,    R = TOPIC orders.order-events.v1
 Producer lấy metadata:
   P = User:order-service,  O = DESCRIBE, R = TOPIC orders.order-events.v1
 Consumer gia nhập group và commit offset:
   P = User:notification-service, O = READ, R = GROUP notification
 Consumer đọc:
   P = User:notification-service, O = READ, R = TOPIC orders.order-events.v1
 Tạo topic:
   P = ...,  O = CREATE, R = CLUSTER (hoặc TOPIC tên đó)

 Không có ACL ALLOW nào khớp → từ chối (allow.everyone.if.no.acl.found mặc định false)
 Có ACL DENY khớp → từ chối, kể cả khi có ALLOW
```

## 3. Cơ chế hoạt động

Mục này đi qua bảy cơ chế: listener, TLS, SASL/SCRAM, authorizer và ACL, quyền của producer và consumer, quản lý user, và lỗi phía client.

### 3.1 Listener và giao thức bảo mật

Broker có thể có nhiều listener, mỗi listener một cổng và một giao thức. Cấu hình điển hình trong KRaft:

```properties
listeners=INTERNAL://:9092,CONTROLLER://:9093,EXTERNAL://:9094
advertised.listeners=INTERNAL://kafka-1.internal:9092,EXTERNAL://kafka-1.shopnow.vn:9094
listener.security.protocol.map=INTERNAL:SASL_SSL,CONTROLLER:SSL,EXTERNAL:SASL_SSL
inter.broker.listener.name=INTERNAL
controller.listener.names=CONTROLLER
```

Ba loại lưu lượng cần nghĩ tới:

1. **Client tới broker** (listener của client).
2. **Broker tới broker** (replication): qua `inter.broker.listener.name`.
3. **Broker tới controller** và giữa các controller trong KRaft: qua `controller.listener.names`.

Mỗi listener có cấu hình riêng theo tiền tố `listener.name.<tên>.` (ví dụ JAAS cho SASL, keystore cho TLS). Môi trường thử nghiệm của bài có listener `EXTERNAL` dùng `SASL_PLAINTEXT` cho client, và listener `INTERNAL` dùng `PLAINTEXT` chỉ để quản trị từ trong container (principal `User:ANONYMOUS` được đặt là super user: **chỉ hợp với phòng thí nghiệm**, không bao giờ làm vậy trên production).

**Hệ quả thực tế:** mọi listener mà mạng khác chạm tới được đều phải có xác thực; đừng để một listener PLAINTEXT "cho tiện" bên cạnh listener an toàn, vì nó vô hiệu hoá mọi lớp khác.

### 3.2 TLS: mã hoá và xác thực broker

Với giao thức `SSL` hoặc `SASL_SSL`, kết nối được bọc trong TLS (cơ chế giống HTTPS, bài [HTTPS và TLS cơ bản](https-tls-basics)):

- **Broker** có keystore chứa chứng chỉ và khoá riêng; tên trong chứng chỉ (SAN) phải khớp với tên host trong `advertised.listeners`.
- **Client** có truststore chứa CA đã ký chứng chỉ broker, và **kiểm tra tên host** (`ssl.endpoint.identification.algorithm=https`, mặc định từ Kafka 2.0). Đặt giá trị này rỗng là tắt kiểm tra tên: kẻ ở giữa đưa chứng chỉ hợp lệ của tên khác vẫn được chấp nhận.
- **mTLS**: thêm `ssl.client.auth=required` ở broker; client trình chứng chỉ của nó, principal mặc định là DN của chứng chỉ (đổi được bằng `ssl.principal.mapping.rules`).

Cấu hình listener phía broker (keystore dạng PKCS12 hoặc PEM):

```properties
listener.name.external.ssl.keystore.type=PKCS12
listener.name.external.ssl.keystore.location=/etc/kafka/certs/kafka-1.p12
listener.name.external.ssl.keystore.password=${file:/etc/kafka/secrets.properties:keystore.password}
listener.name.external.ssl.truststore.location=/etc/kafka/certs/ca.p12
listener.name.external.ssl.truststore.password=${file:/etc/kafka/secrets.properties:truststore.password}
```

Cú pháp `${file:...}` dùng `FileConfigProvider` (khai báo `config.providers=file`) để mật khẩu không nằm thẳng trong file cấu hình.

Chi phí TLS: CPU cho mã hoá; và broker **mất zero-copy** khi gửi dữ liệu cho consumer qua TLS (dữ liệu phải đi qua bộ nhớ của JVM để mã hoá), nên thông lượng đọc giảm. Với phần cứng hiện đại có tăng tốc AES, mức giảm thường chấp nhận được, nhưng cần đo khi lập kế hoạch dung lượng.

**Hệ quả thực tế:** production dùng `SASL_SSL` (hoặc mTLS) cho mọi listener; giữ kiểm tra tên host ở client; tính chi phí TLS vào dung lượng broker.

### 3.3 SASL/SCRAM: xác thực bằng mật khẩu không gửi nguyên văn

SCRAM (Salted Challenge Response Authentication Mechanism) là cơ chế hỏi–đáp: client chứng minh biết mật khẩu mà không gửi mật khẩu; broker chỉ lưu **hash có salt và số vòng lặp**, không lưu mật khẩu. Trong KRaft, thông tin SCRAM được lưu trong metadata của cluster.

Tạo user:

- **Khi format storage** (trước lần khởi động đầu, để có user admin ngay từ đầu): `kafka-storage.sh format ... --add-scram 'SCRAM-SHA-512=[name=admin,password=...]'`. Đã dùng cách này để tạo `admin`, `order-service`, `notification-service` cho broker thử nghiệm.
- **Khi cluster đang chạy**: `kafka-configs.sh --alter --entity-type users --entity-name inventory-service --add-config 'SCRAM-SHA-512=[iterations=8192,password=...]'`. Đã thử: lệnh trả "Completed updating config for user inventory-service", và `--describe` chỉ hiện `SCRAM-SHA-512=iterations=8192`, không hiện mật khẩu hay hash.

Phía broker, bật cơ chế trên listener:

```properties
sasl.enabled.mechanisms=SCRAM-SHA-512
listener.name.external.scram-sha-512.sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required;
```

Phía client:

```properties
security.protocol=SASL_SSL
sasl.mechanism=SCRAM-SHA-512
sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required username="order-service" password="...";
```

Đã thử với mật khẩu sai: producer nhận `SaslAuthenticationException: Authentication failed during authentication due to invalid credentials with SASL mechanism SCRAM-SHA-512`. Lỗi rõ ràng, xuất hiện ngay khi kết nối.

Với `SASL_PLAINTEXT` (không TLS), SCRAM vẫn không lộ mật khẩu, nhưng **dữ liệu** của record vẫn đi nguyên văn. Đổi mật khẩu không ngắt kết nối đang mở; client bị ảnh hưởng ở lần xác thực lại (khi kết nối lại, hoặc theo `connections.max.reauth.ms` nếu broker bật xác thực lại định kỳ).

**Hệ quả thực tế:** SCRAM-SHA-512 qua TLS là lựa chọn mặc định đơn giản; mỗi service một user; mật khẩu lấy từ secret manager, không nằm trong repo.

### 3.4 Authorizer và ACL

Khi đặt `authorizer.class.name=org.apache.kafka.metadata.authorizer.StandardAuthorizer` (KRaft), broker kiểm tra mọi request. ACL được lưu trong metadata của cluster và quản lý bằng `kafka-acls.sh` hoặc Admin API.

Một ACL gồm: principal, host (thường `*`), operation, resource (type + tên + pattern type), permission (`ALLOW`/`DENY`). Quy tắc quyết định:

1. Principal nằm trong `super.users`: cho phép tất cả.
2. Có ACL `DENY` khớp: từ chối.
3. Có ACL `ALLOW` khớp: cho phép.
4. Không có ACL nào khớp với resource đó: từ chối, trừ khi `allow.everyone.if.no.acl.found=true` (mặc định `false`; đặt `true` làm cluster gần như không có phân quyền với mọi resource chưa có ACL).

Hai pattern type:

- `LITERAL`: đúng tên (`orders.order-events.v1`), hoặc `*` cho mọi resource cùng loại.
- `PREFIXED`: mọi tên bắt đầu bằng chuỗi (`orders.`). Kết hợp với quy ước đặt tên topic (bài [Quản lý topic](kafka-topic-management)), một ACL tiền tố cấp quyền cho cả miền.

Một số operation ngầm bao gồm operation khác: `READ`, `WRITE`, `DELETE`, `ALTER` trên topic ngầm cho phép `DESCRIBE`; `ALL` bao mọi operation.

**Hệ quả thực tế:** bật authorizer với `allow.everyone.if.no.acl.found=false`; cấp quyền theo tiền tố miền; giữ danh sách super user nhỏ nhất có thể.

### 3.5 Quyền tối thiểu cho producer và consumer

Đã thử từng trường hợp trên broker Kafka 4.1.1 với ACL:

| Principal | ACL | Thao tác | Kết quả |
|---|---|---|---|
| `order-service` | Không có | Gửi vào `orders.order-events.v1` | `TopicAuthorizationException: Not authorized to access topics: [orders.order-events.v1]` |
| `order-service` | WRITE + DESCRIBE trên tiền tố `orders.` | Gửi | Thành công (offset 0) |
| `notification-service` | READ + DESCRIBE trên topic | Đọc với group `notification` | `GroupAuthorizationException: Not authorized to access group: notification` |
| `notification-service` | Thêm READ trên group `notification` | Đọc | Nhận được record |
| `notification-service` | Như trên | Đọc với group `debug-tool` | `GroupAuthorizationException: Not authorized to access group: debug-tool` |
| `notification-service` | Không có WRITE trên topic nào | Gửi | `ClusterAuthorizationException: Cluster authorization failed.` |

Quyền tối thiểu rút ra:

| Vai trò | Resource | Operation |
|---|---|---|
| Producer | TOPIC (đích) | `WRITE`, `DESCRIBE` |
| Producer transaction | thêm TRANSACTIONAL_ID | `WRITE`, `DESCRIBE` |
| Consumer | TOPIC (nguồn) | `READ`, `DESCRIBE` |
| Consumer | GROUP | `READ` |
| Service tự tạo topic (Spring `KafkaAdmin`) | TOPIC hoặc CLUSTER | `CREATE` (và `ALTER`, `DESCRIBE_CONFIGS` nếu sửa cấu hình) |

Dòng cuối của bảng thử nghiệm đáng chú ý: một principal **không có quyền ghi topic nào** gặp lỗi ngay ở bước khởi tạo idempotent producer (lấy producer id), với `ClusterAuthorizationException`, chứ không phải `TopicAuthorizationException`. Từ Kafka 3.0, idempotent producer chỉ cần `WRITE` trên ít nhất một topic thay vì quyền `IDEMPOTENT_WRITE` trên cluster; producer có quyền ghi topic thì không gặp lỗi này (đã thấy với `order-service`).

`kafka-acls.sh` có hai lệnh tắt: `--producer` (WRITE, DESCRIBE, CREATE trên topic) và `--consumer` (READ, DESCRIBE trên topic, READ trên group). Đã thử `--consumer --topic orders.order-events.v1 --group inventory` cho `inventory-service`: tạo ACL `READ`, `DESCRIBE` và consumer đọc được ngay. Lưu ý `--producer` cấp cả `CREATE` trên topic, có thể nhiều hơn mức bạn muốn.

**Hệ quả thực tế:** mỗi service một principal, chỉ có quyền trên topic và group của nó; consumer luôn cần quyền group, tên group phải cố định và được cấp quyền trước.

### 3.6 Quản lý user và mật khẩu

User SCRAM là một phần của cấu hình cluster cần quản lý như mọi secret:

1. **Tạo** user cho mỗi service ở mỗi môi trường (mật khẩu khác nhau giữa staging và production).
2. **Lưu** mật khẩu trong secret manager (Vault, AWS Secrets Manager, Kubernetes Secret được mã hoá), đưa vào service qua biến môi trường hoặc file; không commit vào repo.
3. **Xoay** định kỳ: vì broker chỉ lưu một mật khẩu cho mỗi user và cơ chế, cách xoay không gián đoạn phổ biến là tạo user mới (`order-service-v2`) với cùng ACL, chuyển service sang, rồi xoá user cũ.
4. **Thu hồi**: xoá thông tin SCRAM (`--delete-config 'SCRAM-SHA-512'`) và ACL của user khi service ngừng hoạt động.

Danh tính con người (kỹ sư debug) cũng nên là principal riêng có quyền đọc giới hạn, không dùng chung user của service.

**Hệ quả thực tế:** vòng đời user gắn với vòng đời service; có quy trình xoay và thu hồi.

### 3.7 Lỗi phía client: cái nào rõ, cái nào không

Không phải lỗi bảo mật nào cũng hiện ra rõ ràng. Đã tái hiện:

- **Client không cấu hình SASL kết nối tới listener SASL**: producer không nhận được lỗi xác thực nào; nó chờ metadata tới `max.block.ms` rồi báo `TimeoutException: Topic orders.order-events.v1 not present in metadata after 5000 ms`. Thông điệp gợi ý "topic không tồn tại" trong khi vấn đề là giao thức. Manh mối thật nằm ở log mức `INFO` của client: dòng `[Producer clientId=producer-1] Node -1 disconnected.` lặp lại (node `-1` là bootstrap broker), vì broker đóng kết nối ngay khi nhận request không theo SASL.
- **Sai mật khẩu**: `SaslAuthenticationException` rõ ràng.
- **Thiếu quyền**: `TopicAuthorizationException`, `GroupAuthorizationException`, `ClusterAuthorizationException`, mỗi loại chỉ đúng resource bị thiếu quyền.
- **TLS sai** (CA không tin, tên host không khớp): `SslAuthenticationException` với chi tiết từ JSSE.

Sơ đồ dưới đây theo lần đầu `notification-service` kết nối vào cluster đã bật bảo mật, và lỗi xuất hiện ở từng bước nếu thiếu cấu hình.

```flow
title: notification-service kết nối cluster có SASL/SCRAM và ACL
actors: notification-service, Listener EXTERNAL (SASL), Authorizer, Group coordinator
notification-service -> Listener EXTERNAL (SASL): kết nối với security.protocol=SASL_PLAINTEXT, SCRAM-SHA-512 | Thiếu cấu hình SASL: chỉ thấy TimeoutException chờ metadata.
Listener EXTERNAL (SASL) --> notification-service: xác thực thành công: principal User:notification-service | Sai mật khẩu: SaslAuthenticationException.
notification-service -> Authorizer: Metadata cho orders.order-events.v1 (DESCRIBE topic)
Authorizer --> notification-service: ALLOW (ACL READ ngầm bao DESCRIBE)
notification-service -> Group coordinator: JoinGroup notification
Group coordinator -> Authorizer: READ trên GROUP notification?
Authorizer --> Group coordinator: ALLOW | Thiếu ACL group: GroupAuthorizationException.
notification-service -> Listener EXTERNAL (SASL): Fetch orders.order-events.v1 (READ topic)
Listener EXTERNAL (SASL) --> notification-service: record | Thiếu READ topic: TopicAuthorizationException.
note: Mỗi bước kiểm tra một cặp (operation, resource) khác nhau; thiếu bất kỳ cặp nào là consumer không chạy
```

**Hệ quả thực tế:** khi client kẹt ở "not present in metadata" trên cluster có bảo mật, kiểm tra `security.protocol` và cổng trước khi nghi topic; giữ log `INFO` của client Kafka (ít nhất của `NetworkClient`).

## 4. Sử dụng trong thực tế

Mục này sửa năm vấn đề của ShopNow ở mục 1.1. Lệnh và code đã chạy trên một broker Kafka 4.1.1 bật SASL/SCRAM-SHA-512 và `StandardAuthorizer` (listener `SASL_PLAINTEXT`; phần TLS ở mục 4.5 theo tài liệu, chưa chạy thử).

### 4.1 Cấu hình broker

Bối cảnh: chuyển cluster sang bắt buộc xác thực và phân quyền.

```properties
# Listener
listeners=INTERNAL://:9092,CONTROLLER://:9093,EXTERNAL://:9094
advertised.listeners=INTERNAL://kafka-1.internal:9092,EXTERNAL://kafka-1.shopnow.vn:9094
listener.security.protocol.map=INTERNAL:SASL_SSL,CONTROLLER:SSL,EXTERNAL:SASL_SSL
inter.broker.listener.name=INTERNAL
controller.listener.names=CONTROLLER

# SASL/SCRAM
sasl.enabled.mechanisms=SCRAM-SHA-512
sasl.mechanism.inter.broker.protocol=SCRAM-SHA-512
listener.name.internal.scram-sha-512.sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required \
  username="broker" password="${file:/etc/kafka/secrets.properties:broker.password}";
listener.name.external.scram-sha-512.sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required;

# Phân quyền
authorizer.class.name=org.apache.kafka.metadata.authorizer.StandardAuthorizer
allow.everyone.if.no.acl.found=false
super.users=User:broker;User:kafka-admin

# Đọc secret từ file thay vì ghi thẳng
config.providers=file
config.providers.file.class=org.apache.kafka.common.config.provider.FileConfigProvider
```

Các quyết định:

- **Broker có principal riêng** (`User:broker`) và là super user, để replication không bị ACL chặn.
- **`kafka-admin`** là principal cho đội nền tảng; không ai khác là super user.
- **`allow.everyone.if.no.acl.found=false`**: resource chưa có ACL là không ai dùng được.

Chuyển một cluster đang chạy từ PLAINTEXT sang an toàn cần làm theo bước: thêm listener mới bên cạnh listener cũ, chuyển client sang listener mới, bật authorizer sau khi đã tạo ACL cho mọi client (nếu không, bật authorizer là mọi client cũ bị từ chối ngay), cuối cùng gỡ listener cũ.

### 4.2 Tạo user SCRAM

Bối cảnh: mỗi service một user.

```bash
# Khi khởi tạo cluster mới (trước lần chạy đầu)
kafka-storage.sh format -t "$CLUSTER_ID" -c server.properties \
  --add-scram 'SCRAM-SHA-512=[name=broker,password=...]' \
  --add-scram 'SCRAM-SHA-512=[name=kafka-admin,password=...]'

# Khi cluster đang chạy, với quyền của kafka-admin
kafka-configs.sh --bootstrap-server kafka-1.shopnow.vn:9094 --command-config admin.properties \
  --alter --entity-type users --entity-name order-service \
  --add-config 'SCRAM-SHA-512=[iterations=8192,password='"$ORDER_SERVICE_PASSWORD"']'

# Kiểm tra (không hiện mật khẩu)
kafka-configs.sh --bootstrap-server kafka-1.shopnow.vn:9094 --command-config admin.properties \
  --describe --entity-type users --entity-name order-service
# SCRAM credential configs for user-principal 'order-service' are SCRAM-SHA-512=iterations=8192
```

`admin.properties` chứa cấu hình client của `kafka-admin` (giao thức, cơ chế, JAAS). Mật khẩu đưa vào lệnh qua biến môi trường từ secret manager, không gõ trực tiếp để tránh nằm trong lịch sử shell.

### 4.3 Cấp quyền cho các service

Bối cảnh: sửa sự cố "ghi nhầm topic" và "đọc nhầm dữ liệu nhạy cảm".

```bash
CMD="kafka-acls.sh --bootstrap-server kafka-1.shopnow.vn:9094 --command-config admin.properties"

# order-service: ghi mọi topic của miền orders
$CMD --add --allow-principal User:order-service \
     --operation Write --operation Describe \
     --topic orders. --resource-pattern-type prefixed

# notification-service: đọc sự kiện đơn hàng bằng group của mình
$CMD --add --allow-principal User:notification-service \
     --consumer --topic orders.order-events.v1 --group notification

# Kỹ sư debug: chỉ đọc topic không nhạy cảm, chỉ dùng group có tiền tố debug-
$CMD --add --allow-principal User:dev-readonly \
     --operation Read --operation Describe --topic orders. --resource-pattern-type prefixed
$CMD --add --allow-principal User:dev-readonly \
     --operation Read --group debug- --resource-pattern-type prefixed

# Xem lại
$CMD --list --topic orders. --resource-pattern-type prefixed
```

Kết quả `--list` trên broker thử nghiệm (rút gọn):

```text
Current ACLs for resource `ResourcePattern(resourceType=TOPIC, name=orders., patternType=PREFIXED)`:
    (principal=User:order-service, host=*, operation=WRITE, permissionType=ALLOW)
    (principal=User:order-service, host=*, operation=DESCRIBE, permissionType=ALLOW)
Current ACLs for resource `ResourcePattern(resourceType=GROUP, name=notification, patternType=LITERAL)`:
    (principal=User:notification-service, host=*, operation=READ, permissionType=ALLOW)
```

`dev-readonly` không có quyền nào trên `payments.`: console consumer của kỹ sư gõ nhầm tên topic thanh toán nhận `TopicAuthorizationException` thay vì in dữ liệu thanh toán ra màn hình. Không ai ngoài `kafka-admin` có `DELETE` trên topic: script dọn dẹp chạy nhầm môi trường bị từ chối.

### 4.4 Cấu hình client Spring Boot

Bối cảnh: `order-service` và `notification-service` kết nối với thông tin đăng nhập từ biến môi trường.

```yaml
spring:
  kafka:
    bootstrap-servers: kafka-1.shopnow.vn:9094,kafka-2.shopnow.vn:9094,kafka-3.shopnow.vn:9094
    security:
      protocol: SASL_SSL
    ssl:
      trust-store-location: file:/etc/kafka-client/ca.p12
      trust-store-password: ${KAFKA_TRUSTSTORE_PASSWORD}
      trust-store-type: PKCS12
    properties:
      sasl.mechanism: SCRAM-SHA-512
      sasl.jaas.config: >-
        org.apache.kafka.common.security.scram.ScramLoginModule required
        username="${KAFKA_USERNAME}" password="${KAFKA_PASSWORD}";
    consumer:
      group-id: notification                 # cố định: đã được cấp quyền READ
    admin:
      auto-create: false                     # service không có quyền CREATE topic
```

Ba điểm:

- `group-id` phải trùng tên group đã cấp ACL; group sinh ngẫu nhiên (thêm hostname) sẽ bị `GroupAuthorizationException`, trừ khi ACL dùng tiền tố.
- `spring.kafka.admin.auto-create=false` vì service không có quyền tạo topic; nếu để mặc định, `KafkaAdmin` cố tạo các bean `NewTopic` và log lỗi phân quyền khi khởi động.
- Với client gốc, cấu hình tương đương:

```java
props.put("security.protocol", "SASL_SSL");
props.put("sasl.mechanism", "SCRAM-SHA-512");
props.put("sasl.jaas.config", "org.apache.kafka.common.security.scram.ScramLoginModule required "
        + "username=\"" + System.getenv("KAFKA_USERNAME") + "\" password=\"" + System.getenv("KAFKA_PASSWORD") + "\";");
props.put("ssl.truststore.location", "/etc/kafka-client/ca.p12");
props.put("ssl.truststore.password", System.getenv("KAFKA_TRUSTSTORE_PASSWORD"));
props.put("ssl.truststore.type", "PKCS12");
```

Đoạn này (không có phần truststore) là đúng cấu hình đã dùng cho các client thử nghiệm ở mục 3.5.

### 4.5 TLS cho listener

Bối cảnh: đáp ứng yêu cầu mã hoá trên đường truyền. Các bước (theo tài liệu Kafka; chưa chạy thử trong bài):

1. Có một CA nội bộ (PKI của công ty, hoặc cert-manager trên Kubernetes).
2. Cấp cho mỗi broker một chứng chỉ có SAN chứa tên trong `advertised.listeners` (`kafka-1.shopnow.vn`, `kafka-1.internal`).
3. Cấu hình keystore và truststore cho từng listener (mục 3.2), giao thức `SASL_SSL`.
4. Phân phối file CA (truststore) cho client; giữ `ssl.endpoint.identification.algorithm=https` (mặc định).
5. Kiểm tra từ một máy client:

```bash
openssl s_client -connect kafka-1.shopnow.vn:9094 -servername kafka-1.shopnow.vn </dev/null 2>/dev/null \
  | openssl x509 -noout -subject -issuer -dates -ext subjectAltName
```

Lên lịch xoay chứng chỉ trước khi hết hạn: broker Kafka cho phép cập nhật keystore động (`kafka-configs --alter --entity-type brokers ... --add-config listener.name.external.ssl.keystore.location=...`) mà không cần khởi động lại.

### 4.6 Quản lý ACL bằng code

Bối cảnh: ACL tạo bằng tay cũng lệch giữa môi trường như topic. ShopNow đặt ACL cùng với định nghĩa topic (bài [Quản lý topic](kafka-topic-management)) và áp dụng bằng Admin API:

```java
List<AclBinding> bindings = List.of(
    new AclBinding(new ResourcePattern(ResourceType.TOPIC, "orders.", PatternType.PREFIXED),
                   new AccessControlEntry("User:order-service", "*", AclOperation.WRITE, AclPermissionType.ALLOW)),
    new AclBinding(new ResourcePattern(ResourceType.TOPIC, "orders.", PatternType.PREFIXED),
                   new AccessControlEntry("User:order-service", "*", AclOperation.DESCRIBE, AclPermissionType.ALLOW)),
    new AclBinding(new ResourcePattern(ResourceType.GROUP, "notification", PatternType.LITERAL),
                   new AccessControlEntry("User:notification-service", "*", AclOperation.READ, AclPermissionType.ALLOW)));

admin.createAcls(bindings).all().get();                                  // idempotent: ACL trùng không lỗi

// Đối soát: ACL trên cluster mà không có trong định nghĩa → báo cáo để review
Collection<AclBinding> actual = admin.describeAcls(AclBindingFilter.ANY).values().get();
actual.stream().filter(b -> !bindings.contains(b)).forEach(b -> report.unexpectedAcl(b));
```

Với Strimzi, ACL khai báo trong tài nguyên `KafkaUser` (kèm mật khẩu SCRAM do operator sinh và lưu vào Kubernetes Secret), nên user và quyền đi cùng một file.

### 4.7 Kiểm tra định kỳ

Bối cảnh: sửa sự cố "không biết ai làm" và chuẩn bị cho kiểm toán.

- **Log kiểm toán quyền**: bật logger `kafka.authorizer.logger` ở mức `INFO` để ghi các yêu cầu bị từ chối (mức `DEBUG` ghi cả yêu cầu được chấp nhận, rất nhiều). Mỗi dòng có principal, operation, resource, host.
- **Metric**: số lần xác thực thất bại theo listener (`failed-authentication-total` trong metric của socket server); tăng đột ngột là dấu hiệu thử mật khẩu hoặc client cấu hình sai sau deploy.
- **Rà soát**: hằng quý liệt kê principal và ACL, so với danh sách service còn hoạt động; xoá user và ACL thừa.
- **Kiểm thử âm**: một job trong CI dùng user `dev-readonly` thử đọc topic thanh toán và khẳng định nhận `TopicAuthorizationException`; nếu đọc được, ACL đã bị nới.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây làm bảo mật "có trên giấy" mà không bảo vệ được gì, hoặc làm service ngừng chạy sau khi bật bảo mật.

### 5.1 Để lại listener PLAINTEXT

- **Triệu chứng:** đã bật SASL và ACL, nhưng một công cụ vẫn đọc ghi mọi thứ.
- **Nguyên nhân:** listener PLAINTEXT cũ vẫn mở, principal `ANONYMOUS`, đôi khi còn được đặt làm super user "để quản trị" (mục 3.1).
- **Cách phát hiện:** `listeners` và `listener.security.protocol.map` của mọi broker; quét cổng từ mạng của client.
- **Cách sửa:** mọi listener mạng khác chạm tới được đều có xác thực; không bao giờ để `User:ANONYMOUS` là super user.

### 5.2 allow.everyone.if.no.acl.found=true

- **Triệu chứng:** topic mới tạo ai cũng đọc ghi được tới khi có người thêm ACL.
- **Nguyên nhân:** cấu hình làm resource chưa có ACL mở cho mọi người (mục 3.4).
- **Cách phát hiện:** cấu hình broker; kiểm thử âm với user không có quyền.
- **Cách sửa:** đặt `false`; cấp ACL trước khi client cần.

### 5.3 Consumer thiếu quyền group

- **Triệu chứng:** sau khi bật ACL, producer chạy nhưng consumer lỗi `GroupAuthorizationException`; hoặc chỉ một số pod lỗi vì group id có hostname.
- **Nguyên nhân:** chỉ cấp quyền topic, quên group; group id không cố định (mục 3.5).
- **Cách phát hiện:** thông điệp lỗi nêu đúng tên group.
- **Cách sửa:** cấp `READ` trên group (hoặc tiền tố group); dùng group id cố định.

### 5.4 Client cấu hình sai giao thức nhìn như topic không tồn tại

- **Triệu chứng:** producer báo `Topic ... not present in metadata` hoặc consumer không nhận gì, trên topic chắc chắn có.
- **Nguyên nhân:** client dùng PLAINTEXT (hoặc thiếu TLS) tới listener SASL; kết nối bị đóng ngay, client chỉ thấy timeout (mục 3.7).
- **Cách phát hiện:** log `INFO` của client lặp lại `Node -1 disconnected.`; so `security.protocol` với listener.
- **Cách sửa:** đặt đúng `security.protocol`, cổng và cơ chế; kiểm tra kết nối khi service khởi động.

### 5.5 Tắt kiểm tra tên host của TLS

- **Triệu chứng:** không có triệu chứng: kết nối hoạt động bình thường, nhưng kẻ ở giữa có chứng chỉ của một tên khác (cùng CA) vẫn được chấp nhận.
- **Nguyên nhân:** `ssl.endpoint.identification.algorithm=` (rỗng) được thêm để "sửa" lỗi chứng chỉ không khớp tên (mục 3.2).
- **Cách phát hiện:** rà cấu hình client tìm giá trị rỗng.
- **Cách sửa:** cấp chứng chỉ broker có SAN đúng tên; giữ mặc định `https`.

:::pitfall Mật khẩu trong file cấu hình trong repo
`sasl.jaas.config` với mật khẩu viết thẳng trong `application.yml` được commit vào git là lộ mật khẩu cho mọi người đọc được repo, và lịch sử git giữ nó mãi. Dùng biến môi trường từ secret manager (Spring đọc `${KAFKA_PASSWORD}`), và với broker, dùng `FileConfigProvider` hoặc provider của secret manager.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi bảo mật Kafka.

**Giao thức của listener:**

| Giao thức | Mã hoá | Xác thực | Dùng khi |
|---|---|---|---|
| `PLAINTEXT` | Không | Không | Chỉ dev cá nhân |
| `SASL_PLAINTEXT` | Không | Có | Phòng thí nghiệm; mạng cô lập hoàn toàn (vẫn nên tránh) |
| `SSL` (mTLS) | Có | Chứng chỉ client | Đã có PKI tự động |
| `SASL_SSL` | Có | SASL | Mặc định cho production |

**Cơ chế xác thực:**

| | SCRAM | mTLS | OAUTHBEARER |
|---|---|---|---|
| Bí mật của client | Mật khẩu | Khoá riêng + chứng chỉ | Client secret để lấy token |
| Xoay | Tạo user mới hoặc đổi mật khẩu | Cấp chứng chỉ mới | Token tự hết hạn |
| Hạ tầng thêm | Không | PKI | Identity provider |
| Độ phức tạp | Thấp | Trung bình | Trung bình tới cao |

**ACL theo tên hay theo tiền tố:**

| | `LITERAL` | `PREFIXED` |
|---|---|---|
| Chính xác | Từng topic | Cả miền |
| Topic mới | Phải thêm ACL | Tự có quyền nếu đúng tiền tố |
| Rủi ro | Quên ACL cho topic mới | Quyền rộng hơn cần nếu tiền tố quá ngắn |

**Cây quyết định nhanh:**

```text
Cluster dùng chung hoặc có dữ liệu nhạy cảm?
├─ Không (dev cá nhân)        → PLAINTEXT được, vẫn nên tắt quyền xoá topic với user thường
└─ Có
     ├─ Mã hoá: SASL_SSL (hoặc SSL với mTLS) cho mọi listener, giữ kiểm tra tên host
     ├─ Xác thực: có PKI tự động → mTLS; có IdP trung tâm → OAUTHBEARER; còn lại → SCRAM-SHA-512
     ├─ Phân quyền: StandardAuthorizer, allow.everyone.if.no.acl.found=false, super user tối thiểu
     │    ├─ producer: WRITE + DESCRIBE trên topic (tiền tố miền)
     │    ├─ consumer: READ + DESCRIBE trên topic, READ trên group cố định
     │    └─ CREATE/DELETE/ALTER chỉ cho công cụ quản lý topic
     └─ Vận hành: secret từ secret manager, ACL trong code, log từ chối, kiểm thử âm, rà soát định kỳ
```

## 7. Góc phỏng vấn

Câu hỏi về bảo mật Kafka thường bắt đầu "bạn bảo mật Kafka thế nào" và đi vào chi tiết quyền của consumer. Người phỏng vấn muốn thấy bạn phân biệt ba lớp và biết quyền tối thiểu.

:::interview "Bạn bảo mật một cluster Kafka thế nào?"
**Cấu trúc câu trả lời:**

1. Ba lớp: mã hoá (TLS), xác thực (SASL/SCRAM, mTLS, OAUTHBEARER), phân quyền (ACL qua authorizer).
2. Mọi listener dùng `SASL_SSL` (hoặc mTLS); không để listener PLAINTEXT; cả lưu lượng broker–broker và controller cũng mã hoá.
3. Mỗi service một principal; mật khẩu hoặc chứng chỉ từ secret manager, có quy trình xoay và thu hồi.
4. `StandardAuthorizer` với `allow.everyone.if.no.acl.found=false`; quyền tối thiểu: producer WRITE + DESCRIBE topic, consumer READ + DESCRIBE topic và READ group; CREATE/DELETE chỉ cho công cụ quản lý.
5. ACL theo tiền tố gắn với quy ước tên topic, quản lý bằng code; log từ chối và kiểm thử âm.

**Điểm cộng:** TLS làm mất zero-copy nên cần tính dung lượng; client thiếu SASL chỉ thấy timeout metadata; idempotent producer không có quyền ghi topic nào lỗi `ClusterAuthorizationException`; chuyển cluster đang chạy theo từng bước.

**Câu trả lời bị trừ điểm:** "Kafka nằm trong mạng nội bộ nên không cần".
:::

:::interview "Consumer báo GroupAuthorizationException sau khi bật ACL, dù đã cấp quyền đọc topic. Vì sao?"
**Trả lời:** consumer cần hai loại quyền: `READ` (và `DESCRIBE`) trên topic để fetch, và `READ` trên **consumer group** để gia nhập group và commit offset. Lỗi nêu tên group bị từ chối; cấp `READ` cho principal trên group đó (hoặc trên tiền tố nếu group id có phần thay đổi). Nếu chỉ một số pod lỗi, kiểm tra group id có chứa hostname hay không. `kafka-acls --consumer --topic ... --group ...` cấp đủ cả hai.

**Câu trả lời bị trừ điểm:** "cấp ALL trên cluster cho service".
:::

## Key takeaways

- Kafka có ba lớp bảo mật độc lập: TLS mã hoá, SASL hoặc mTLS xác thực, ACL phân quyền; mỗi listener chọn một giao thức.
- Production dùng `SASL_SSL` cho mọi listener; không để listener PLAINTEXT, không đặt `User:ANONYMOUS` làm super user.
- SCRAM-SHA-512 không gửi mật khẩu và broker chỉ lưu hash; mỗi service một user, mật khẩu từ secret manager.
- Quyền tối thiểu: producer WRITE + DESCRIBE topic; consumer READ + DESCRIBE topic và READ trên group cố định.
- Bật authorizer với `allow.everyone.if.no.acl.found=false`; ACL theo tiền tố miền, quản lý bằng code.
- Client thiếu cấu hình SASL chỉ thấy timeout chờ metadata; sai mật khẩu và thiếu quyền mới có lỗi rõ ràng.
