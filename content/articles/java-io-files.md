---
id: art-java-io-files
slug: java-io-files
title: "I/O và file trong Java: stream byte, stream ký tự, charset và java.nio.file"
summary: "Byte stream khác character stream thế nào, vì sao charset làm hỏng tiếng Việt, buffer giúp gì, cách đọc ghi file lớn bằng Files và BufferedReader mà không tràn bộ nhớ, không rò file handle và không ghi dở file."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 33
tags: [io, nio, files, charset, utf-8, buffered-reader, csv]
updatedAt: 2026-11-28
relatedQuestions: [q-java-40, q-java-41]
relatedArticles: [java-exception-handling, java-types-and-values]
---

Đọc file CSV người bán tải lên, xuất báo cáo cho kế toán, lưu ảnh sản phẩm, đọc cấu hình: gần như service backend nào cũng đọc ghi dữ liệu dạng luồng byte. Ba lỗi kinh điển của phần này là tiếng Việt biến thành ký tự `�`, service hết bộ nhớ khi đọc một file lớn, và lỗi "Too many open files" sau vài ngày chạy. Bài này giải thích mô hình I/O của Java từ gốc, để bạn biết vì sao các lỗi đó xảy ra và tránh chúng ngay từ dòng code đầu tiên.

## 1. Tổng quan: I/O trong Java là gì và tại sao cần nắm chắc

Mục này trả lời: Java đọc ghi dữ liệu theo mô hình nào, byte và ký tự khác nhau ra sao, và vì sao "đọc một file" lại có nhiều cách đến vậy.

### 1.1 Vấn đề cần giải quyết

Tính năng "nhập sản phẩm hàng loạt từ CSV" của **ShopNow** gặp ba sự cố liên tiếp:

- Một người bán tải lên file xuất từ Excel trên Windows. Tên sản phẩm "Áo khoác" thành "�o kho�c" trên trang web; một lần khác service ném `MalformedInputException` và từ chối cả file.
- Một người bán lớn tải lên file 2 GB với 8 triệu sản phẩm. Service gọi `Files.readAllLines`, heap 1 GB đầy, pod bị khởi động lại, mọi request khác đang chạy trên pod đó thất bại theo.
- Sau một tuần chạy, service báo `java.io.IOException: Too many open files` ở những chỗ không liên quan (mở kết nối database, mở socket). Code đọc file ở một nhánh lỗi quên đóng file.

Cả ba đều không phải lỗi nghiệp vụ. Chúng đến từ việc không hiểu **byte khác ký tự**, **đọc theo luồng khác đọc cả khối**, và **tài nguyên hệ điều hành phải được trả lại**.

### 1.2 I/O trong Java là gì

**I/O** (input/output) là việc chương trình trao đổi dữ liệu với thế giới bên ngoài: file trên đĩa, kết nối mạng, bàn phím, tiến trình khác. Ở tầng thấp nhất, mọi dữ liệu trao đổi đều là **dãy byte**.

Java mô hình hoá việc này bằng khái niệm **stream** (luồng): một ống dẫn mà dữ liệu chảy qua **lần lượt từng phần**, từ nguồn tới đích. Bạn đọc một ít, xử lý, rồi đọc tiếp; không cần biết tổng cộng có bao nhiêu dữ liệu. (Khái niệm này **không liên quan** tới Stream API của Java 8 dùng cho collection, chỉ trùng tên.)

Java có hai họ stream:

- **Byte stream** (`InputStream`, `OutputStream`): đọc ghi **byte** thô. Dùng cho ảnh, file zip, PDF, dữ liệu nhị phân.
- **Character stream** (`Reader`, `Writer`): đọc ghi **ký tự**. Dùng cho văn bản: CSV, JSON, log.

Cầu nối giữa hai họ là **charset** (bảng mã): quy tắc đổi ký tự thành byte và ngược lại. Chữ "Á" trong UTF-8 là 2 byte `C3 81`; trong bảng mã Windows-1258 dành cho tiếng Việt là 1 byte `C1`. Cùng một dãy byte, đọc bằng hai charset khác nhau cho ra hai chuỗi khác nhau.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới đường ống nước trong nhà. Nước (byte) chảy từ bồn (file) qua ống (stream) tới vòi (chương trình). Bạn có thể gắn thêm các thiết bị lên đường ống: **bình chứa** để vòi không phải chờ từng giọt (buffer), **bộ lọc** đổi nước thô thành nước uống (charset decoder đổi byte thành ký tự). Thiết kế "lắp nối tiếp các thiết bị" này chính là cách Java ghép các class I/O với nhau.

Phép so sánh đúng ở mô hình chảy và lắp nối. Nó thiếu một điều quan trọng: mỗi đường ống chiếm một **file handle** (tay cầm file) của hệ điều hành, số lượng có hạn. Dùng xong mà không khoá van (gọi `close()`), sớm muộn hệ điều hành sẽ không cấp thêm.

**Vị trí trong hệ thống.**

```text
 Code của bạn
     │  readLine(), write(String)
     ▼
 BufferedReader / BufferedWriter      ← gom thành khối lớn, giảm số lần gọi xuống dưới
     │
 InputStreamReader / OutputStreamWriter ← charset: byte <-> ký tự
     │
 FileInputStream / Socket stream       ← byte thô
     │  system call: read(), write()
     ▼
 Hệ điều hành → đĩa / card mạng
```

Gói **`java.nio.file`** (Java 7+, gọi là NIO.2) với hai class `Path` và `Files` là cách hiện đại để làm việc với file: nó dựng sẵn các lớp trong sơ đồ trên cho bạn, có tham số charset rõ ràng và báo lỗi chi tiết hơn `java.io.File` cũ.

### 1.3 Dùng để làm gì

- **Nhập và xuất dữ liệu:** nhập sản phẩm từ CSV, xuất đơn hàng cho kế toán.
- **Xử lý file tải lên và tải xuống:** ảnh sản phẩm, hoá đơn PDF, file đính kèm của ticket hỗ trợ.
- **Đọc cấu hình và tài nguyên:** template email, file khoá công khai, dữ liệu mẫu.
- **Ghi file tạm và file trung gian:** báo cáo lớn được ghi ra file rồi mới gửi đi.
- **Chép dữ liệu giữa các nguồn:** từ request upload sang object storage mà không giữ hết trong bộ nhớ.

### 1.4 Vì sao chọn cách nào (và khi nào không đụng tới file)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| `java.io.File` + `FileReader` (cũ) | Có từ Java 1.0 | Báo lỗi mơ hồ (`delete()` chỉ trả `false`); trước Java 18 dùng charset mặc định của máy | Code cũ |
| `Files.readString`, `readAllLines` | Một dòng là xong, charset mặc định UTF-8 | Nạp **toàn bộ** file vào bộ nhớ | File nhỏ: cấu hình, template (vài MB) |
| `Files.newBufferedReader` / `Files.lines` | Đọc theo dòng, bộ nhớ không phụ thuộc kích thước file | Phải đóng; phải tự xử lý từng dòng | File văn bản lớn: CSV, log |
| `InputStream` + `transferTo` | Chép byte nhị phân theo luồng | Không hiểu ký tự | Ảnh, PDF, chuyển tiếp upload |
| Thư viện chuyên dụng (Apache Commons CSV, Jackson CSV) | Xử lý dấu ngoặc kép, xuống dòng trong ô | Thêm dependency | CSV thật từ người dùng |

**Khi nào không nên ghi file cục bộ:**

- **Service chạy nhiều instance trong container.** File ghi lên đĩa của pod này không có ở pod khác và mất khi pod khởi động lại. Dữ liệu cần giữ (ảnh, hoá đơn) đưa lên object storage như S3; file cục bộ chỉ dùng làm file tạm.
- **Dữ liệu cần truy vấn, cập nhật đồng thời.** Đó là việc của database, không phải file.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Exception trong Java](java-exception-handling) (try-with-resources), [Kiểu dữ liệu trong Java](java-types-and-values) (`byte`, `char`).

- **Mục 2**: thuật ngữ và mô hình tư duy "các lớp bọc nối tiếp nhau".
- **Mục 3**: buffer hoạt động thế nào, charset đổi byte sang ký tự ra sao, file handle là gì, `Files` dựng các lớp ra sao, ghi file có an toàn không.
- **Mục 4**: nhập CSV lớn, xuất CSV mở được bằng Excel, chép upload theo luồng, ghi file an toàn, duyệt thư mục.
- **Mục 5–6**: các bẫy kinh điển và bảng chọn API.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn đọc được file vài GB với bộ nhớ cố định, không bao giờ làm hỏng tiếng Việt vì charset, và không để rò file handle.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ sẽ dùng trong bài và đưa ra mô hình tư duy để đặt mọi class I/O vào đúng chỗ.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Byte stream** | Luồng đọc ghi byte thô | `InputStream`, `FileOutputStream` |
| **Character stream** | Luồng đọc ghi ký tự (`char`) | `Reader`, `BufferedWriter` |
| **Charset** | Quy tắc đổi ký tự sang byte và ngược lại | `UTF-8`, `windows-1258`, `ISO-8859-1` |
| **Encode / decode** | Đổi ký tự thành byte / byte thành ký tự | `"Á".getBytes(UTF_8)` cho 2 byte |
| **Buffer** | Vùng nhớ tạm gom dữ liệu thành khối lớn | `BufferedReader` mặc định 8.192 ký tự |
| **File handle** (file descriptor) | "Vé" hệ điều hành cấp cho mỗi file/socket đang mở | Linux giới hạn theo `ulimit -n` |
| **Decorator** | Class bọc một stream khác để thêm khả năng | `new BufferedReader(new InputStreamReader(in, UTF_8))` |
| **`Path`** | Đường dẫn file trong NIO.2, chỉ là địa chỉ, chưa mở gì | `Path.of("/data/import.csv")` |
| **BOM** (byte order mark) | Vài byte đánh dấu ở đầu file văn bản để báo bảng mã | UTF-8 BOM là `EF BB BF` |
| **Flush** | Đẩy dữ liệu còn trong buffer xuống lớp dưới | `writer.flush()` |

**Mô hình tư duy: củ hành nhiều lớp.** Mỗi object I/O bọc một object khác và chỉ làm **một việc**. Đọc từ ngoài vào trong:

```text
   BufferedReader          việc: gom ký tự, cho readLine()
   ┌─────────────────────────────────────────────┐
   │ InputStreamReader     việc: byte -> ký tự (charset)
   │ ┌───────────────────────────────────────┐   │
   │ │ FileInputStream     việc: đọc byte từ file
   │ │ ┌─────────────────────────────────┐   │   │
   │ │ │ file handle của hệ điều hành    │   │   │
   │ │ └─────────────────────────────────┘   │   │
   │ └───────────────────────────────────────┘   │
   └─────────────────────────────────────────────┘
   close() lớp ngoài cùng → tự close() dần vào trong
```

Ba hệ quả của mô hình này:

1. Muốn thêm khả năng (buffer, giải mã, nén gzip), bạn bọc thêm một lớp; không cần class mới cho mỗi tổ hợp.
2. Charset chỉ xuất hiện ở **một lớp duy nhất**: chỗ đổi byte thành ký tự. Lớp đó chọn sai là cả chuỗi sai.
3. Chỉ cần đóng **lớp ngoài cùng**; nó tự đóng các lớp bên trong, và cuối cùng trả file handle cho hệ điều hành.

## 3. Cơ chế hoạt động

Mục này đi qua năm cơ chế: một lần `readLine()` thực sự làm gì, charset giải mã byte ra sao, file handle là tài nguyên thế nào, `Files` dựng các lớp cho bạn ra sao, và vì sao ghi file có thể bị "dở dang".

### 3.1 Một lần `readLine()` đi qua những lớp nào

Gọi thẳng `FileInputStream.read()` để đọc **từng byte** nghĩa là mỗi byte một **system call** (lời gọi vào nhân hệ điều hành). Một system call tốn cỡ vài trăm nano giây tới vài micro giây (số liệu minh hoạ, tuỳ máy), nhiều hơn rất nhiều so với đọc một byte từ RAM. File 100 MB đọc từng byte là 100 triệu system call. Buffer tồn tại để gom chúng lại.

Sơ đồ dưới đây theo một lần gọi `readLine()` khi buffer đang rỗng, trong lúc ShopNow nhập file CSV.

```flow
title: readLine() với BufferedReader khi buffer rỗng
actors: ImportService, BufferedReader, InputStreamReader, Hệ điều hành
ImportService -> BufferedReader: readLine() | Code chỉ muốn một dòng văn bản.
BufferedReader -> BufferedReader: buffer ký tự rỗng | Mảng char[8192] bên trong chưa có dữ liệu.
BufferedReader -> InputStreamReader: read(char[], 0, 8192) | Xin một khối lớn, không xin từng ký tự.
InputStreamReader -> Hệ điều hành: read(fd, byte[8192]) | Một system call lấy tối đa 8 KB byte.
Hệ điều hành --> InputStreamReader: 8192 byte | Có thể ít hơn nếu gần cuối file.
InputStreamReader -> InputStreamReader: giải mã UTF-8 | Byte thành ký tự; "Á" (2 byte) thành 1 char.
InputStreamReader --> BufferedReader: khoảng 8.000 ký tự | Số ký tự thường ít hơn số byte với tiếng Việt.
BufferedReader -> BufferedReader: tìm \n trong buffer
BufferedReader --> ImportService: "SKU-001,Áo khoác,199000" | Các lần readLine() sau lấy luôn từ buffer, không gọi xuống dưới.
```

Theo sơ đồ, các bước của `readLine()`:

1. `BufferedReader` giữ một mảng `char[]` (mặc định 8.192 ký tự) và vị trí đọc hiện tại.
2. Nếu buffer còn ký tự, nó tìm ký tự xuống dòng (`\n`, `\r` hoặc `\r\n`) bắt đầu từ vị trí hiện tại.
3. Nếu buffer hết trước khi thấy xuống dòng, nó xin lớp dưới **một khối mới** và tiếp tục tìm. Dòng dài hơn buffer được ghép qua nhiều khối.
4. Trả về dòng **không kèm** ký tự xuống dòng. Hết file thì trả `null`.

Với dòng CSV dài khoảng 100 ký tự, một lần đổ đầy buffer phục vụ khoảng 80 lần `readLine()`. File 2 GB cần cỡ 250.000 system call thay vì 2 tỉ (số liệu minh hoạ, ước lượng bậc).

**Ghi thì ngược lại:** `BufferedWriter` gom ký tự vào buffer, chỉ khi đầy (hoặc khi gọi `flush()`, `close()`) mới đẩy xuống. Hệ quả: dữ liệu đã `write()` **chưa chắc đã nằm trong file**. Nếu chương trình dừng trước `close()`, phần cuối nằm trong buffer bị mất. Đó là lý do lớp ghi luôn phải được đóng đúng cách.

**Hệ quả thực tế:** luôn có **một** lớp buffer trong chuỗi, và chỉ một lớp. `Files.newBufferedReader` đã có buffer; bọc thêm `BufferedReader` lần nữa không nhanh hơn. Đọc mảng byte lớn một lần (`read(byte[])`) thì bản thân lời gọi đã là "có buffer".

### 3.2 Charset: byte trở thành ký tự thế nào

Một `char` trong Java là một đơn vị UTF-16 (16 bit). Văn bản trên đĩa thì là byte theo một charset nào đó. **Giải mã** (decode) là quá trình đổi byte sang `char`.

Các bước bên trong `InputStreamReader` (dùng `CharsetDecoder`):

1. Nhận một mảng byte từ lớp dưới.
2. Đọc từng byte theo quy tắc của charset. Với UTF-8, byte đầu cho biết ký tự dài mấy byte: `0xxxxxxx` là 1 byte (chữ Latin cơ bản), `110xxxxx` là 2 byte (như "Á"), `1110xxxx` là 3 byte (như "ạ" dạng dựng sẵn, chữ Hán), `11110xxx` là 4 byte (emoji).
3. Ghép đủ byte thì ra một ký tự. Ký tự 4 byte UTF-8 (emoji) thành **hai** `char` trong Java (gọi là surrogate pair).
4. Nếu dãy byte **không hợp lệ** theo charset đã chọn, decoder làm theo một trong hai chính sách:
   - **REPLACE**: thay bằng ký tự `U+FFFD` (hiển thị là `�`) và đi tiếp. Đây là mặc định của `InputStreamReader` và `new String(bytes, charset)`.
   - **REPORT**: ném `MalformedInputException`. Đây là mặc định của `Files.readAllLines`, `Files.readString`, `Files.newBufferedReader`, `Files.lines`.
5. Byte cuối của khối có thể là nửa đầu của một ký tự nhiều byte; decoder giữ lại và ghép với khối sau.

Đây chính là lỗi đầu tiên của ShopNow (đã chạy thử trên JDK 21): file "Áo khoác" ghi bằng `windows-1258`, đọc bằng UTF-8:

| Cách đọc | Kết quả |
|---|---|
| `Files.readAllLines(path)` (UTF-8, REPORT) | `MalformedInputException: Input length = 1` |
| `new InputStreamReader(in, UTF_8)` (REPLACE) | `�o kho�c,199000` |

Trong `windows-1258`, chữ "Á" là một byte `C1`. Với UTF-8, `C1` không bao giờ hợp lệ (byte `C0`, `C1` bị cấm vì chỉ tạo ra cách mã hoá thừa cho ký tự ASCII), nên decoder dừng ngay ở byte đó. Nói chung, các byte từ `80` trở lên của một bảng mã một byte hiếm khi ghép thành dãy UTF-8 hợp lệ; đó là lý do "thử UTF-8 nghiêm ngặt" ở mục 4.2 phân biệt được hai loại file khá chắc chắn.

**Charset mặc định.** Các API không nhận tham số charset (`FileReader(file)` không có tham số charset, `String.getBytes()`, `new String(bytes)`) dùng **charset mặc định**:

- Trước Java 18: charset mặc định lấy theo hệ điều hành. Linux thường là UTF-8, Windows thường là `windows-1252`. Cùng code, chạy trên hai máy cho hai kết quả.
- Từ Java 18 (JEP 400): charset mặc định **luôn là UTF-8** trên mọi hệ điều hành. Charset của hệ điều hành vẫn xem được qua thuộc tính `native.encoding`.
- Các method của `Files` không có tham số charset dùng **UTF-8** từ khi ra đời (Java 7/8/11), không phụ thuộc charset mặc định.

**Hệ quả thực tế:** luôn ghi rõ charset (`StandardCharsets.UTF_8`) ở mọi chỗ đổi byte và ký tự, kể cả trên Java 21. Code đó đọc rõ ý, chạy đúng cả khi ai đó chạy trên Java cũ, và cho bạn chỗ để đổi sang charset khác khi biết file đến từ Excel Windows.

### 3.3 File handle là tài nguyên có hạn

Mỗi lần mở file (`new FileInputStream`, `Files.newBufferedReader`, `Files.lines`), JVM xin hệ điều hành một **file descriptor**. Socket, kết nối database, pipe cũng dùng chung loại tài nguyên này.

Vòng đời của một file descriptor:

1. **Mở**: hệ điều hành cấp một số nguyên nhỏ (ví dụ 37) và giữ thông tin file đang mở trong bảng của tiến trình.
2. **Dùng**: mọi lệnh đọc ghi tham chiếu tới số 37.
3. **Đóng** (`close()`): hệ điều hành thu hồi số 37 để cấp lại sau.
4. Nếu không đóng, số đó bị giữ cho tới khi tiến trình kết thúc. Garbage collector **không** đóng file kịp thời: object stream có thể bị thu gom muộn hoặc không bao giờ, và từ Java 18 cơ chế `finalize` dùng để đóng file khi thu gom đã bị đánh dấu sẽ loại bỏ (deprecated for removal).

Linux giới hạn số file descriptor mỗi tiến trình (`ulimit -n`; nhiều image container mặc định 1.048.576, nhiều máy chủ cấu hình 65.536 hoặc thấp hơn, số liệu tuỳ môi trường). Khi chạm giới hạn, **mọi** lời mở tiếp theo đều thất bại với `Too many open files`, kể cả mở kết nối database hay nhận request mới. Đó là lý do lỗi thứ ba của ShopNow xuất hiện ở những chỗ không liên quan tới code rò rỉ.

**try-with-resources** (Java 7+) là cách bảo đảm đóng: mọi object khai báo trong ngoặc của `try (...)` được `close()` khi ra khỏi khối, kể cả khi có exception, theo thứ tự ngược lại với lúc mở. Bài [Exception trong Java](java-exception-handling) giải thích chi tiết cơ chế này.

**Hệ quả thực tế:** mọi thứ mở ra một file handle (stream, reader, writer, `Files.lines`, `Files.list`, `Files.walk`) phải nằm trong try-with-resources. Đây là quy tắc không có ngoại lệ trong code backend.

### 3.4 `Path` và `Files` dựng các lớp cho bạn

`Path` chỉ là **địa chỉ**: `Path.of("/data", "import", "seller-42.csv")` không kiểm tra file có tồn tại, không mở gì. `Files` là class tiện ích chứa các thao tác thật.

Các method `Files` chia làm hai nhóm theo cách dùng bộ nhớ:

| Nhóm | Method | Bộ nhớ dùng |
|---|---|---|
| **Đọc/ghi cả khối** | `readAllBytes`, `readString` (Java 11), `readAllLines`, `write`, `writeString` (Java 11) | Tỉ lệ với kích thước file |
| **Theo luồng** | `newInputStream`, `newOutputStream`, `newBufferedReader`, `newBufferedWriter`, `lines` | Cố định (cỡ buffer) |

`Files.newBufferedReader(path, charset)` bên trong làm đúng chuỗi ở mục 2: mở kênh đọc file, bọc lớp giải mã với decoder ở chế độ REPORT, bọc `BufferedReader`. Bạn nhận về lớp ngoài cùng và chỉ cần đóng nó.

`Files.lines(path)` trả về `Stream<String>` **lười**: mỗi dòng chỉ được đọc khi stream cần tới. Nhờ vậy xử lý file lớn mà bộ nhớ không tăng. Đổi lại, stream đang giữ file mở, nên `Files.lines` **phải** nằm trong try-with-resources. Tương tự với `Files.list` (liệt kê thư mục) và `Files.walk` (duyệt cây thư mục).

**Khi ghi**, `Files.newBufferedWriter(path, charset)` mặc định dùng các tuỳ chọn `CREATE`, `TRUNCATE_EXISTING`, `WRITE`: tạo file nếu chưa có, **xoá sạch** nội dung cũ nếu đã có. Muốn ghi nối thì truyền `StandardOpenOption.APPEND`. Muốn bắt buộc file chưa tồn tại thì dùng `CREATE_NEW`.

**Báo lỗi rõ ràng hơn `File`.** `new File(p).delete()` trả `false` khi thất bại mà không nói vì sao. `Files.delete(path)` ném `NoSuchFileException`, `DirectoryNotEmptyException` hoặc `AccessDeniedException`, cho bạn biết chính xác chuyện gì xảy ra.

**Hệ quả thực tế:** dùng `Files.readString` cho file bạn biết chắc là nhỏ; mọi file từ người dùng hoặc có thể lớn thì dùng `newBufferedReader`/`lines`/`newInputStream`.

### 3.5 Ghi file có thể bị dở dang

Ghi một file 500 MB mất vài giây. Nếu trong thời gian đó service bị khởi động lại, hoặc một tiến trình khác (job gửi file cho kế toán) đọc file, nó sẽ thấy một file **ghi được một nửa**. Với `TRUNCATE_EXISTING`, file cũ còn bị xoá trước khi file mới ghi xong, tức là có một khoảng thời gian không có file đúng nào.

Cách làm an toàn gồm ba bước:

1. Ghi toàn bộ nội dung vào **file tạm** trong **cùng thư mục** với file đích (ví dụ `orders-2026-11-28.csv.tmp`).
2. Đóng file tạm để chắc chắn buffer đã đẩy hết xuống.
3. Gọi `Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)`.

Trên cùng một hệ thống file, đổi tên là thao tác **nguyên tử** (atomic): người đọc hoặc thấy file cũ hoàn chỉnh, hoặc thấy file mới hoàn chỉnh, không bao giờ thấy file dở. Nếu thư mục tạm nằm ở ổ khác (ví dụ `/tmp` là một mount riêng), hệ điều hành không đổi tên được mà phải chép, và `ATOMIC_MOVE` sẽ ném `AtomicMoveNotSupportedException`. Đó là lý do file tạm phải ở cùng thư mục.

`close()` bảo đảm dữ liệu đã giao cho hệ điều hành, chưa chắc đã nằm trên đĩa vật lý (hệ điều hành còn cache). Nếu cần sống sót qua mất điện, mở bằng `FileChannel` và gọi `force(true)` trước khi đổi tên. Với file báo cáo có thể tạo lại, bước này thường không cần.

**Hệ quả thực tế:** file được tiến trình khác đọc, hoặc file thay thế một bản cũ, luôn ghi theo kiểu "file tạm rồi đổi tên".

## 4. Sử dụng trong thực tế

Mục này sửa ba sự cố của ShopNow ở mục 1.1, rồi thêm các tình huống I/O hay gặp trong service Spring Boot. Code dùng Java 21.

### 4.1 Nhập CSV lớn với bộ nhớ cố định

Bối cảnh: sự cố thứ hai. File sản phẩm có thể tới vài GB. Ta đọc **từng dòng**, gom thành lô 1.000 sản phẩm, lưu từng lô, và đếm dòng lỗi thay vì dừng cả file.

**Phiên bản sai:**

```java
List<String> lines = Files.readAllLines(path);   // SAI: nạp cả 2 GB vào heap
for (String line : lines) { ... }
```

Một file 2 GB văn bản thành hơn 2 GB trong heap (mỗi `String` còn có phần đầu object, và chuỗi có ký tự ngoài Latin-1 tốn 2 byte mỗi ký tự), nên heap 1 GB đầy ngay.

**Phiên bản đúng:** đọc theo luồng bằng `newBufferedReader`, để ý try-with-resources và lô có kích thước cố định.

```java
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public ImportResult importProducts(Path csv, Charset charset) throws IOException {
    int ok = 0, failed = 0, lineNo = 0;
    List<ProductRow> batch = new ArrayList<>(1_000);
    try (BufferedReader reader = Files.newBufferedReader(csv, charset)) {
        reader.readLine();                                 // bỏ dòng tiêu đề
        lineNo++;
        String line;
        while ((line = reader.readLine()) != null) {
            lineNo++;
            try {
                batch.add(ProductRow.parse(line));
            } catch (IllegalArgumentException e) {
                failed++;
                errors.record(lineNo, e.getMessage());   // ghi lại dòng lỗi, không dừng cả file
                continue;
            }
            if (batch.size() == 1_000) {
                ok += saveBatch(batch);
                batch.clear();                             // dùng lại list, bộ nhớ không tăng
            }
        }
    }
    if (!batch.isEmpty()) ok += saveBatch(batch);
    return new ImportResult(ok, failed);
}
```

Các quyết định trong code:

- **Bộ nhớ** chỉ gồm buffer 8.192 ký tự và tối đa 1.000 `ProductRow`, không phụ thuộc file 2 MB hay 2 GB.
- **Lô 1.000**: đủ lớn để giảm số lần ghi database (dùng batch insert), đủ nhỏ để một lô lỗi không phải làm lại quá nhiều. Đây là giá trị khởi đầu; đo thời gian mỗi lô rồi chỉnh.
- **Đếm số dòng** để báo lỗi kèm vị trí, người bán sửa đúng dòng.
- **`charset` là tham số**, không đoán ngầm (mục 4.2).

`ProductRow.parse` ở đây tách dòng bằng `split(",")` cho gọn (rút gọn). CSV thật có ô chứa dấu phẩy trong ngoặc kép (`"Áo, size L"`) và ô xuống dòng; với file do người dùng tải lên, dùng thư viện như Apache Commons CSV, bọc quanh cùng `Reader` này.

**Cách kiểm chứng:** tạo file test 1 triệu dòng, chạy import với `-Xmx128m`, xác nhận không có `OutOfMemoryError`; theo dõi số file descriptor của tiến trình (`ls /proc/<pid>/fd | wc -l` trên Linux) trước và sau, phải bằng nhau.

**Biến thể với `Files.lines`:** nếu xử lý từng dòng độc lập và không cần đếm dòng phức tạp, `Files.lines` gọn hơn, nhưng vẫn phải đóng:

```java
try (Stream<String> lines = Files.lines(csv, charset)) {
    long count = lines.skip(1).filter(l -> !l.isBlank()).count();
}
```

### 4.2 File CSV từ Excel trên Windows: chọn đúng charset

Bối cảnh: sự cố thứ nhất. Người bán xuất file từ Excel trên Windows. Tuỳ phiên bản Excel và cách lưu, file có thể là UTF-8 có BOM, UTF-8 không BOM, hoặc `windows-1258`.

Đoán charset một cách hoàn hảo là không thể. Cách thực tế là: **thử UTF-8 nghiêm ngặt trước** (UTF-8 có cấu trúc chặt, file không phải UTF-8 thường sẽ vi phạm), thất bại thì dùng charset dự phòng, và luôn bỏ BOM.

```java
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

static Charset detectCharset(byte[] sample) {
    try {
        StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(sample));
        return StandardCharsets.UTF_8;
    } catch (CharacterCodingException e) {
        return Charset.forName("windows-1258");   // dự phòng cho file tiếng Việt từ Windows
    }
}
```

`sample` là vài chục KB đầu file. Có một điểm cần cẩn thận: nếu mẫu bị cắt giữa một ký tự nhiều byte, vài byte cuối có thể bị coi là lỗi; cách đơn giản là bỏ qua tối đa 3 byte cuối của mẫu khi kiểm tra. Nếu file đúng là UTF-8 nhưng ký tự tiếng Việt đầu tiên nằm sau phần mẫu, kết quả vẫn đúng (UTF-8), vì phần ASCII hợp lệ với cả hai.

Sau khi đọc, bỏ BOM nếu dòng đầu bắt đầu bằng `﻿`. Decoder UTF-8 của Java **không** tự bỏ BOM: nó trả về ký tự `U+FEFF` ở đầu dòng đầu tiên (đã chạy thử), làm tên cột đầu tiên thành `"﻿sku"` và mọi phép so sánh `"sku".equals(header)` đều sai.

```java
static String stripBom(String firstLine) {
    return firstLine != null && firstLine.startsWith("﻿") ? firstLine.substring(1) : firstLine;
}
```

**Lựa chọn tốt hơn về lâu dài:** ghi rõ trong tài liệu hướng dẫn rằng file phải là "CSV UTF-8" (Excel có lựa chọn lưu này), và cung cấp file mẫu. Phát hiện charset chỉ là lưới an toàn.

### 4.3 Xuất CSV cho kế toán mở được bằng Excel

Bối cảnh: kế toán mở file xuất đơn hàng bằng Excel, tiếng Việt bị lỗi font. Excel trên Windows chỉ nhận ra file CSV là UTF-8 khi có BOM ở đầu.

Ta ghi theo kiểu "file tạm rồi đổi tên" ở mục 3.5 và thêm BOM:

```java
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

public Path exportOrders(Path dir, LocalDate day, Iterable<OrderRow> rows) throws IOException {
    Path target = dir.resolve("orders-" + day + ".csv");
    Path tmp = dir.resolve("orders-" + day + ".csv.tmp");        // cùng thư mục với file đích

    try (BufferedWriter w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
        w.write('﻿');                                        // BOM để Excel nhận UTF-8
        w.write("Mã đơn,Khách hàng,Tổng tiền (VND)");
        w.newLine();
        for (OrderRow r : rows) {
            w.write(r.orderId() + "," + csvEscape(r.customerName()) + "," + r.totalVnd());
            w.newLine();
        }
    }                                                             // close() đẩy hết buffer xuống
    return Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
}

static String csvEscape(String v) {
    boolean needQuote = v.contains(",") || v.contains("\"") || v.contains("\n");
    return needQuote ? "\"" + v.replace("\"", "\"\"") + "\"" : v;
}
```

Ba điểm quyết định:

- **BOM chỉ dành cho Excel.** Nếu file được một chương trình khác đọc (job đối soát), BOM có thể làm hỏng cột đầu tiên của bên đó. Xuất hai biến thể nếu cần.
- **`newLine()`** ghi ký tự xuống dòng của hệ điều hành đang chạy (`\n` trên Linux). Nếu bên nhận cần `\r\n`, ghi thẳng `"\r\n"`.
- **`rows` là `Iterable`**: nguồn có thể là một cursor đọc từ database theo từng phần, nên xuất triệu đơn hàng cũng không cần giữ hết trong bộ nhớ.

`csvEscape` xử lý tên khách có dấu phẩy hoặc ngoặc kép theo quy ước CSV (bọc trong ngoặc kép, nhân đôi ngoặc kép bên trong). Đây là phần tối thiểu; với dữ liệu đưa vào Excel, cũng cần đề phòng ô bắt đầu bằng `=`, `+`, `-`, `@` bị Excel hiểu là công thức (CSV injection), ví dụ thêm dấu `'` ở đầu.

**Cách kiểm chứng:** test đọc lại file bằng `Files.readAllBytes`, khẳng định 3 byte đầu là `EF BB BF`; test xuất hai lần liên tiếp và khẳng định không còn file `.tmp` nào trong thư mục.

### 4.4 Chép file upload theo luồng

Bối cảnh: người bán tải ảnh sản phẩm lên (tối đa 20 MB), service lưu ra thư mục tạm để xử lý rồi đẩy lên object storage.

**Phiên bản sai:** `byte[] data = file.getBytes();` nạp cả file vào heap; 50 upload đồng thời 20 MB là 1 GB.

**Phiên bản đúng:** chép theo luồng, không giữ toàn bộ nội dung.

```java
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.*;
import org.springframework.web.multipart.MultipartFile;

public Path storeUpload(MultipartFile file, Path uploadDir) throws IOException {
    Path target = uploadDir.resolve(java.util.UUID.randomUUID() + ".bin");  // không dùng tên client gửi
    try (InputStream in = file.getInputStream();
         OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
        long copied = in.transferTo(out);                                   // Java 9+, chép theo khối
        log.info("Đã lưu {} byte vào {}", copied, target);
    }
    return target;
}
```

`InputStream.transferTo` (Java 9+) đọc từng khối vào một buffer nhỏ và ghi ra, cho tới hết. Hai resource được khai báo trong cùng một `try`, nên được đóng theo thứ tự ngược lại (`out` trước, `in` sau) kể cả khi chép lỗi giữa chừng.

**Không bao giờ dùng tên file client gửi lên để ghép đường dẫn.** Tên như `../../etc/cron.d/x` có thể ghi file ra ngoài thư mục upload (lỗi path traversal). Sinh tên ngẫu nhiên, giữ tên gốc trong database nếu cần hiển thị. Nếu buộc phải dùng một phần đường dẫn từ bên ngoài, chuẩn hoá và kiểm tra:

```java
Path resolved = uploadDir.resolve(userPart).normalize();
if (!resolved.startsWith(uploadDir.normalize())) {
    throw new SecurityException("Đường dẫn không hợp lệ");
}
```

Giới hạn kích thước upload cấu hình ở Spring Boot bằng `spring.servlet.multipart.max-file-size` và `max-request-size` (mặc định lần lượt 1 MB và 10 MB); vượt giới hạn thì request bị từ chối trước khi tới code của bạn.

### 4.5 Đọc tài nguyên đóng gói trong file jar

Bối cảnh: template email nằm trong `src/main/resources/templates/order-confirmed.html`. Lập trình viên đọc bằng `Files.readString(Path.of("src/main/resources/templates/..."))`: chạy được trong IDE, ném `NoSuchFileException` khi chạy bằng `java -jar`.

**Nguyên nhân:** sau khi đóng gói, tài nguyên nằm **bên trong** file jar, không phải một file trên đĩa. `Path.of` chỉ trỏ tới hệ thống file thật.

**Cách đúng:** đọc qua class loader, nhận về `InputStream`:

```java
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

static String loadTemplate(String name) {
    String path = "templates/" + name;
    try (InputStream in = EmailTemplates.class.getClassLoader().getResourceAsStream(path)) {
        if (in == null) throw new IllegalStateException("Không tìm thấy tài nguyên " + path);
        return new String(in.readAllBytes(), StandardCharsets.UTF_8);      // template nhỏ: đọc cả khối
    } catch (IOException e) {
        throw new UncheckedIOException(e);
    }
}
```

`getResourceAsStream` trả `null` (không ném exception) khi không tìm thấy, nên phải kiểm tra. Trong Spring, cách tương đương là `new ClassPathResource("templates/order-confirmed.html").getInputStream()`, hoặc tiêm `@Value("classpath:templates/order-confirmed.html") Resource template`. Đọc template một lần lúc khởi động và giữ lại, không đọc lại mỗi request.

### 4.6 Dọn file tạm cũ trong thư mục

Bối cảnh: thư mục import chứa file tạm của các lần nhập lỗi. Một job chạy mỗi giờ xoá file `.tmp` cũ hơn 24 giờ.

```java
import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.Stream;

void cleanStaleTempFiles(Path dir, Instant now) throws IOException {
    Instant cutoff = now.minus(Duration.ofHours(24));
    try (Stream<Path> files = Files.list(dir)) {                  // Files.list giữ thư mục mở: phải đóng
        files.filter(p -> p.getFileName().toString().endsWith(".tmp"))
             .filter(p -> lastModified(p).isBefore(cutoff))
             .forEach(this::deleteQuietly);
    }
}

private Instant lastModified(Path p) {
    try { return Files.getLastModifiedTime(p).toInstant(); }
    catch (IOException e) { return Instant.MAX; }                 // không đọc được thì bỏ qua, không xoá nhầm
}

private void deleteQuietly(Path p) {
    try { Files.deleteIfExists(p); }
    catch (IOException e) { log.warn("Không xoá được {}", p, e); }
}
```

Lambda trong Stream không được ném checked exception, nên hai thao tác có thể lỗi được tách ra method riêng tự xử lý `IOException`. Chọn `Instant.MAX` khi không đọc được thời gian sửa đổi nghĩa là "coi như mới", tức là không xoá: trong job dọn dẹp, xoá thiếu an toàn hơn xoá nhầm. `now` được truyền vào để test được bằng thời gian cố định.

`Files.list` chỉ liệt kê một cấp; `Files.walk(dir)` đi xuống mọi thư mục con. Cả hai đều trả `Stream` giữ thư mục mở và phải đóng.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây là nguyên nhân của phần lớn sự cố I/O trong service Java.

### 5.1 Quên đóng stream

- **Triệu chứng:** sau nhiều giờ hoặc nhiều ngày, `IOException: Too many open files` ở các chỗ ngẫu nhiên (socket, kết nối DB); khởi động lại thì hết rồi tái diễn.
- **Nguyên nhân:** stream, reader, `Files.lines`, `Files.list` không nằm trong try-with-resources; hoặc được đóng ở cuối khối `try` thường nên bị bỏ qua khi có exception (mục 3.3).
- **Cách phát hiện:** đếm file descriptor của tiến trình theo thời gian (`ls /proc/<pid>/fd | wc -l`, hoặc `lsof -p <pid>`); metric `process.files.open` của Spring Boot Actuator (Micrometer) trên Linux; xem trong danh sách đó những file nào lặp lại nhiều lần.
- **Cách sửa:** đưa mọi resource vào try-with-resources; bật cảnh báo "resource leak" của IDE và công cụ phân tích tĩnh.

### 5.2 Đọc cả file vào bộ nhớ

- **Triệu chứng:** `OutOfMemoryError: Java heap space` hoặc pod bị OOMKilled đúng lúc có người tải file lớn; lỗi kéo theo các request khác trên cùng instance.
- **Nguyên nhân:** `readAllLines`, `readAllBytes`, `readString`, `MultipartFile.getBytes()` với dữ liệu không giới hạn kích thước.
- **Cách phát hiện:** heap dump cho thấy một `byte[]` hoặc `ArrayList<String>` khổng lồ; tìm các lời gọi đọc cả khối trên dữ liệu từ người dùng.
- **Cách sửa:** đọc theo luồng (mục 4.1, 4.4); giới hạn kích thước upload ở tầng web.

### 5.3 Dùng charset mặc định

- **Triệu chứng:** tiếng Việt đúng trên máy dev, sai trên server (hoặc ngược lại); lỗi biến mất khi nâng Java 17 lên 21 mà không ai sửa code.
- **Nguyên nhân:** `new FileReader(file)`, `new String(bytes)`, `getBytes()` không tham số dùng charset mặc định, khác nhau giữa hệ điều hành trước Java 18 (mục 3.2).
- **Cách phát hiện:** grep các lời gọi không có tham số `Charset`; công cụ như SpotBugs có quy tắc "reliance on default encoding".
- **Cách sửa:** luôn truyền `StandardCharsets.UTF_8` hoặc charset đã biết.

### 5.4 Ghi đè trực tiếp file đang được đọc

- **Triệu chứng:** job gửi file cho đối tác thỉnh thoảng gửi file thiếu dòng cuối hoặc rỗng; đối tác báo số dòng không khớp.
- **Nguyên nhân:** job xuất ghi thẳng vào file đích với `TRUNCATE_EXISTING`; job gửi đọc đúng lúc file đang ghi dở (mục 3.5).
- **Cách phát hiện:** so thời điểm sửa đổi file với thời điểm job gửi chạy; file nhận được có kích thước nhỏ hơn bình thường.
- **Cách sửa:** ghi file tạm cùng thư mục rồi `Files.move` với `ATOMIC_MOVE`; nếu bên đọc là hệ thống ngoài, thêm file đánh dấu hoàn tất (`.done`) sau khi đổi tên.

:::pitfall Bắt `IOException` rồi bỏ qua
`try { Files.delete(p); } catch (IOException e) {}` che mất lỗi quyền truy cập, ổ đầy, file đang bị khoá. Ít nhất hãy log ở mức cảnh báo kèm đường dẫn, và chỉ "nuốt" đúng loại exception bạn đã lường trước (ví dụ dùng `deleteIfExists` thay vì bắt `NoSuchFileException`).
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại cách chọn API theo loại dữ liệu và kích thước.

**Chọn API theo bài toán:**

| Bài toán | API nên dùng | Không nên |
|---|---|---|
| Đọc file cấu hình, template nhỏ | `Files.readString(path)` | Tự lắp `FileReader` không charset |
| Đọc file văn bản lớn theo dòng | `Files.newBufferedReader(path, cs)` / `Files.lines` | `readAllLines` |
| Đọc tài nguyên trong jar | `getResourceAsStream` / `ClassPathResource` | `Path.of("src/main/resources/...")` |
| Chép dữ liệu nhị phân | `InputStream.transferTo`, `Files.copy` | `readAllBytes` rồi `write` |
| Ghi file được tiến trình khác đọc | File tạm + `Files.move(ATOMIC_MOVE)` | Ghi đè trực tiếp |
| CSV thật từ người dùng | Thư viện CSV bọc quanh `Reader` | `split(",")` |

**`java.io.File` hay `java.nio.file`:**

| Tiêu chí | `File` | `Path` + `Files` |
|---|---|---|
| Báo lỗi | Trả `boolean`, không lý do | Exception cụ thể |
| Charset mặc định | Theo hệ thống (trước Java 18) | UTF-8 |
| Thao tác nâng cao | Hạn chế | Symlink, thuộc tính file, `ATOMIC_MOVE`, theo dõi thư mục |
| Dùng khi | Thư viện cũ đòi `File` (đổi bằng `path.toFile()`) | Mặc định cho code mới |

**Cây quyết định nhanh:**

```text
Dữ liệu là gì?
├─ Nhị phân (ảnh, PDF, zip)       → InputStream/OutputStream, transferTo
└─ Văn bản
   ├─ Nhỏ, kích thước biết trước  → Files.readString / writeString (UTF-8)
   └─ Lớn hoặc từ người dùng      → newBufferedReader/lines + try-with-resources
        └─ Charset không rõ?      → thử UTF-8 nghiêm ngặt, dự phòng, bỏ BOM
Ghi để người khác đọc?            → file tạm cùng thư mục + ATOMIC_MOVE
Nhiều instance cần thấy file?     → object storage, không dùng đĩa cục bộ
```

## 7. Góc phỏng vấn

Câu hỏi I/O ở mức Junior thường xoay quanh byte và ký tự; câu nâng hơn hỏi đọc file lớn và quản lý tài nguyên.

:::interview "Byte stream và character stream khác nhau thế nào? Charset liên quan gì?"
**Ý chính:**

1. `InputStream`/`OutputStream` đọc ghi byte thô, dùng cho dữ liệu nhị phân; `Reader`/`Writer` đọc ghi ký tự, dùng cho văn bản.
2. Đổi giữa hai họ cần charset: `InputStreamReader`/`OutputStreamWriter` là cầu nối. Cùng dãy byte, charset khác cho chuỗi khác.
3. Luôn ghi rõ charset. Trước Java 18 charset mặc định phụ thuộc hệ điều hành; từ Java 18 mặc định là UTF-8. `Files` luôn dùng UTF-8 nếu không truyền.

**Điểm cộng:** giải thích vì sao tiếng Việt thành `�` (decoder REPLACE) hoặc ném `MalformedInputException` (decoder REPORT trong `Files`).

**Câu trả lời bị trừ điểm:** "Reader nhanh hơn InputStream" hoặc không nhắc tới charset.
:::

:::interview "Đọc một file CSV 5 GB thế nào để không hết bộ nhớ?"
**Trả lời theo bước:**

1. Đọc theo luồng bằng `Files.newBufferedReader(path, UTF_8)` hoặc `Files.lines`, không `readAllLines`.
2. Xử lý từng dòng, gom lô cố định (ví dụ 1.000 dòng) để ghi database bằng batch.
3. Đặt reader trong try-with-resources để không rò file handle.
4. Ghi nhận dòng lỗi kèm số dòng, không dừng cả file vì một dòng sai.

**Điểm cộng:** nhắc buffer giảm số system call, dùng thư viện CSV cho ô có dấu phẩy, và ghi kết quả theo kiểu file tạm rồi đổi tên.

**Câu trả lời bị trừ điểm:** "tăng `-Xmx` lên".
:::

## Key takeaways

- Byte stream cho dữ liệu nhị phân, character stream cho văn bản; charset là cầu nối, luôn ghi rõ `UTF_8`.
- Mọi stream, reader, `Files.lines`, `Files.list` phải nằm trong try-with-resources; rò file handle làm hỏng cả service.
- `readAllLines`/`readAllBytes` chỉ cho file nhỏ; file lớn đọc theo dòng với buffer, bộ nhớ không phụ thuộc kích thước.
- Decoder UTF-8 không tự bỏ BOM; CSV cho Excel cần BOM, CSV cho máy thì thường không.
- Ghi file người khác đọc: ghi file tạm cùng thư mục rồi `Files.move` với `ATOMIC_MOVE`.
