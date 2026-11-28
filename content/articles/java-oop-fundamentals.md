---
id: art-java-oop-fundamentals
slug: java-oop-fundamentals
title: "OOP trong Java: 4 tính chất, overloading/overriding, interface và abstract class"
summary: "Class và object, đóng gói, kế thừa, đa hình, trừu tượng; overloading khác overriding thế nào; static, final, access modifier; khi nào dùng interface, khi nào abstract class."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 29
tags: [oop, encapsulation, inheritance, polymorphism, interface, abstract-class, overriding]
updatedAt: 2026-11-27
relatedQuestions: [q-java-08, q-java-28]
relatedArticles: [java-types-and-values, java-core-essentials, java-generics, java-annotations-reflection, java-enums, java-nested-classes]
---

Java là ngôn ngữ hướng đối tượng: code Java được tổ chức trong các class, và những framework như Spring, Hibernate dựa nhiều vào kế thừa, interface và đa hình để hoạt động. Bài này giải thích từng khái niệm đó giải quyết vấn đề gì. Phỏng vấn Junior rất hay hỏi "4 tính chất của OOP" và "overloading khác overriding thế nào", và câu trả lời tốt phải nói được **vì sao** cần chúng, không chỉ đọc định nghĩa.

## 1. Tổng quan: lập trình hướng đối tượng là gì và tại sao cần

Mục này trả lời: OOP giải quyết vấn đề gì của code, và Java hỗ trợ nó bằng những công cụ nào.

### 1.1 Vấn đề cần giải quyết

Phiên bản đầu của module thanh toán **ShopNow** viết theo kiểu "một class làm tất cả":

- Class `PaymentService` có một method `pay(String method, ...)` dài 400 dòng với chuỗi `if (method.equals("CARD")) ... else if (method.equals("WALLET")) ...`.
- Số dư ví được lưu ở field `public long balance`; ở ba nơi khác nhau, code trừ thẳng vào field này, và có lúc số dư bị **âm**.
- Mỗi lần thêm một cổng thanh toán, đội phải sửa method 400 dòng đó, và lần nào cũng làm hỏng một cổng cũ.

Ba gạch đầu dòng trên là ba vấn đề khác nhau:

1. Dữ liệu bị sửa tuỳ tiện từ bất kỳ đâu.
2. Cách xử lý của nhiều loại thanh toán bị trộn vào một chỗ.
3. Muốn thêm tính năng mới thì phải sửa code cũ đang chạy tốt.

### 1.2 OOP là gì

**Lập trình hướng đối tượng** (OOP) là cách tổ chức code thành các **object**. Mỗi object gói chung hai thứ: **dữ liệu** (gọi là field) và **hành vi** thao tác trên dữ liệu đó (gọi là method).

**Class** là bản thiết kế, còn **object** là sản phẩm cụ thể được tạo ra từ bản thiết kế. Từ một class `Wallet`, bạn tạo được nhiều object ví, mỗi ví có số dư riêng.

OOP có bốn tính chất:

```text
 Đóng gói (Encapsulation) : giấu dữ liệu, chỉ cho sửa qua method kiểm soát
 Kế thừa  (Inheritance)   : class con dùng lại và mở rộng class cha
 Đa hình  (Polymorphism)  : cùng một lời gọi, mỗi object xử lý theo cách của nó
 Trừu tượng (Abstraction) : làm việc với "cái gì" (interface), không cần biết "làm thế nào"
```

**Một hình ảnh để dễ nhớ** là các thiết bị điện trong nhà:

| Tính chất | Với thiết bị điện |
|---|---|
| Đóng gói | Mạch điện nằm kín bên trong, bạn chỉ chạm được vào vài nút bấm |
| Kế thừa | Quạt đứng và quạt trần đều là "quạt", có chung những đặc điểm cơ bản của quạt |
| Trừu tượng | Ổ điện chỉ quy định một chuẩn phích cắm, không quan tâm thiết bị bên trong hoạt động ra sao |
| Đa hình | Cùng một việc "bật công tắc", quạt thì quay, đèn thì sáng |

Trong Java, "chuẩn phích cắm" ở bảng trên chính là **interface**: bản mô tả những việc một object làm được. Code chỉ cần biết interface là dùng được mọi object theo chuẩn đó. Nhờ vậy có thể thay object này bằng object khác mà code đang dùng nó không phải sửa.

### 1.3 Dùng để làm gì

- **Bảo vệ dữ liệu luôn đúng.** Ví dụ quy tắc "số dư ví không bao giờ âm" được bảo đảm vì số dư chỉ thay đổi được qua method `debit()`. Một quy tắc phải luôn đúng như vậy gọi là **bất biến** (invariant).
- **Thêm loại mới mà không sửa code cũ.** Muốn thêm một cổng thanh toán, bạn viết một class mới implement interface `PaymentGateway`.
- **Thay thế khi viết test.** Bạn đưa vào một `PaymentGateway` giả thay cho cổng thật, để test không gọi ra ngân hàng.
- **Làm việc với framework.** Spring tạo proxy (một object đứng thay để chèn thêm xử lý) dựa trên interface và kế thừa; JPA ánh xạ class thành bảng database.

### 1.4 Vì sao chọn OOP (và khi nào không lạm dụng)

| Cách tổ chức | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Thủ tục (một class nhiều `if`) | Nhanh lúc đầu | Khó mở rộng, dễ hỏng code cũ | Script nhỏ |
| **OOP với interface + đa hình** | Mở rộng bằng class mới, test dễ | Nhiều class hơn | Logic có nhiều biến thể |
| Kế thừa sâu nhiều tầng | Dùng lại code | Class con phụ thuộc chặt chi tiết của cha | Hiếm khi; ưu tiên composition |
| Hàm + dữ liệu bất biến (`record`, lambda) | Ngắn, dễ suy luận | Không hợp với trạng thái phức tạp | DTO, biến đổi dữ liệu |

**Khi nào không nên ép OOP:**

- Dữ liệu chỉ để chuyên chở (DTO): dùng `record`, không cần getter/setter và kế thừa.
- Chỉ có một cài đặt và không có kế hoạch thay thế: tạo interface "cho đủ bộ" chỉ làm code dài hơn.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kiểu dữ liệu trong Java](java-types-and-values).

- **Mục 2**: thuật ngữ (class, constructor, override, overload, `static`, `final`...).
- **Mục 3**: JVM chọn method nào khi gọi (overloading lúc biên dịch, overriding lúc chạy); interface và abstract class khác nhau ở đâu.
- **Mục 4**: viết lại module thanh toán và ví của ShopNow.
- **Mục 5–6**: các bẫy hay gặp; chọn interface, abstract class hay composition.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được 4 tính chất bằng ví dụ thật, phân biệt overloading và overriding, và chọn đúng giữa interface và abstract class.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các khái niệm dùng trong cơ chế và code.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Class / object** | Bản thiết kế / thực thể được tạo bằng `new` | `Wallet` / `new Wallet(id)` |
| **Constructor** | Khối code chạy khi tạo object, khởi tạo trạng thái hợp lệ | `Wallet(long id)` |
| **Overloading** | Nhiều method **cùng tên, khác danh sách tham số** trong một class | `charge(Money)` và `charge(Money, String voucher)` |
| **Overriding** | Class con **định nghĩa lại** method của cha với cùng chữ ký | `CardGateway.charge()` |
| **Dynamic dispatch** | JVM chọn method override theo **kiểu thật** của object lúc chạy | `gateway.charge()` gọi bản của `WalletGateway` |
| **`static`** | Thuộc về class, không thuộc object nào | `Money.zero()` |
| **`final`** | Không đổi được: biến không gán lại, method không override, class không kế thừa | `final class Money` |
| **Interface** | Hợp đồng hành vi, không có trạng thái instance | `PaymentGateway` |
| **Abstract class** | Class không tạo trực tiếp được, chứa trạng thái và code dùng chung | `AbstractPaymentGateway` |
| **Composition** | Dùng lại bằng cách **chứa** object khác thay vì kế thừa | `OrderService` chứa `PaymentGateway` |

**Access modifier** quyết định ai được thấy một thành phần:

| Modifier | Cùng class | Cùng package | Class con (package khác) | Mọi nơi |
|---|---|---|---|---|
| `private` | Có | Không | Không | Không |
| (mặc định, package-private) | Có | Có | Không | Không |
| `protected` | Có | Có | Có | Không |
| `public` | Có | Có | Có | Có |

**Mô hình tư duy:** OOP tốt là **giảm số chỗ phải sửa** khi yêu cầu thay đổi. Đóng gói giảm số chỗ được chạm vào dữ liệu; đa hình qua interface giảm số chỗ phải biết có những loại nào.

## 3. Cơ chế hoạt động

Mục này giải thích điều quan trọng nhất về mặt kỹ thuật của OOP trong Java: khi bạn gọi một method, method **nào** thực sự chạy.

### 3.1 Overloading: chọn lúc biên dịch

Khi một class có nhiều method cùng tên, **compiler** là bên quyết định gọi bản nào. Nó chỉ dựa vào **kiểu khai báo** của các đối số ở chỗ gọi, vì lúc biên dịch chưa có object nào cả. Các bước chọn:

1. Tìm các method cùng tên có số tham số phù hợp.
2. Xét theo thứ tự ưu tiên dưới đây, tìm thấy bản phù hợp ở mức nào thì dừng ở mức đó:
   - khớp kiểu trực tiếp (hoặc kiểu cha), kể cả nới rộng kiểu nguyên thuỷ như `int` thành `long`;
   - phải autoboxing hoặc unboxing;
   - phải dùng varargs (tham số dạng `String... args`).
3. Trong cùng một mức, bản có kiểu **cụ thể nhất** được chọn.

Lựa chọn này được **ghi cố định vào bytecode**, lúc chạy không thay đổi nữa.

Lưu ý: hai method chỉ khác nhau ở kiểu trả về **không** phải là overloading hợp lệ. Compiler báo lỗi, vì nhìn vào lời gọi thì không biết nên chọn bản nào.

#### Kết quả trái với trực giác

Vì compiler dựa vào **kiểu khai báo** chứ không phải kiểu thật của object, đoạn code dưới đây cho kết quả nhiều người không ngờ tới:

```java
void audit(Payment p)     { log("payment chung"); }
void audit(CardPayment p) { log("thanh toán thẻ"); }

Payment p = new CardPayment();
audit(p);                       // in "payment chung": biến p có kiểu khai báo Payment
```

Object thật là `CardPayment`, nhưng compiler chỉ nhìn thấy biến `p` kiểu `Payment`, nên đã chọn bản `audit(Payment)`. Nếu muốn hành vi phụ thuộc vào kiểu thật, hãy dùng overriding (mục 3.2) hoặc `switch` theo kiểu, đừng dùng overloading.

#### Hai trường hợp khác hay gặp

**`List<Integer>.remove`.** Lời gọi `list.remove(1)` chọn bản `remove(int index)`, vì bản này khớp ngay với `int`, không cần autoboxing. Kết quả là phần tử **ở vị trí 1** bị xoá, không phải phần tử có giá trị 1. Muốn xoá theo giá trị, viết `list.remove(Integer.valueOf(1))`.

**Truyền `null`.** Giả sử có `notify(String s)` và `notify(Order o)`. Lời gọi `notify(null)` không biên dịch được: `null` khớp cả hai bản, và không kiểu nào cụ thể hơn kiểu kia. Phải ép kiểu để chỉ rõ, ví dụ `notify((Order) null)`.

### 3.2 Overriding: chọn lúc chạy

Overriding thì ngược lại: bản method nào chạy được quyết định **lúc chạy**. Xét hai dòng `PaymentGateway gateway = new WalletGateway();` và `gateway.charge(order);`:

1. **Lúc biên dịch**, compiler chỉ biết `gateway` có kiểu khai báo `PaymentGateway`. Nó kiểm tra kiểu này có method `charge`, rồi sinh một lệnh gọi "ảo", tức là chưa chỉ định bản cài đặt cụ thể.
2. **Lúc chạy**, JVM nhìn vào **kiểu thật** của object, ở đây là `WalletGateway`.
3. JVM tra **bảng method** của class đó (thường gọi là vtable hoặc itable) để tìm bản `charge` gần nhất trong cây kế thừa.
4. Bản của `WalletGateway` được gọi.

```text
 Biến:  PaymentGateway gateway  (kiểu khai báo)
               |
               v
 Object thật:  WalletGateway  ---> bảng method:
                                     charge()  -> WalletGateway.charge
                                     refund()  -> PaymentGateway.refund (default)
```

Đây chính là **đa hình**: cùng một dòng `gateway.charge(order)` nhưng chạy những đoạn code khác nhau, tuỳ object thật là gì. Cơ chế JVM chọn method theo kiểu thật gọi là **dynamic dispatch**.

#### Những thứ không có đa hình

| Thành phần | Điều xảy ra |
|---|---|
| Method `static` | Được chọn theo kiểu khai báo, lúc biên dịch. Class con khai báo method `static` cùng tên chỉ **che** (hide) bản của cha, không phải override |
| Method `private` | Class con không nhìn thấy nên không override được |
| Method `final` | Bị cấm override |
| **Field** | Luôn được truy cập theo kiểu khai báo |

#### Quy tắc khi override

Method override phải thoả các điều kiện sau:

- cùng tên và cùng danh sách tham số;
- kiểu trả về giống hệt, hoặc là kiểu con của kiểu cũ (gọi là covariant);
- không được thu hẹp phạm vi truy cập, ví dụ bản cha là `public` thì bản con không thể là `protected`;
- không được ném thêm checked exception mới hoặc rộng hơn bản cha.

Hãy luôn đặt `@Override`. Nếu bạn gõ sai chữ ký, compiler sẽ báo lỗi ngay.

#### Đa hình có làm chương trình chậm không

Bảng dưới cho biết mỗi loại lời gọi dùng lệnh bytecode nào, và method được chọn vào lúc nào:

| Lệnh | Dùng cho | Chọn method lúc |
|---|---|---|
| `invokestatic` | Method `static` | Biên dịch |
| `invokespecial` | Constructor, `super.method()` | Biên dịch |
| `invokevirtual` | Method instance gọi qua kiểu class | Chạy, theo kiểu thật |
| `invokeinterface` | Method gọi qua kiểu interface | Chạy, theo kiểu thật |
| `invokedynamic` | Lambda, ghép chuỗi | Quyết định ở lần chạy đầu, rồi giữ nguyên |

Tra bảng ở mỗi lần gọi nghe có vẻ tốn kém. Thực tế JIT (xem bài JDK, JRE và JVM) tối ưu được phần lớn chi phí này, tuỳ vào số class mà một chỗ gọi thực sự gặp:

| Chỗ gọi gặp | Tên gọi | JIT thường làm gì |
|---|---|---|
| Một class | monomorphic | Gọi thẳng, có thể inline (chép thân method vào chỗ gọi) |
| Hai class | bimorphic | Thêm một phép kiểm tra kiểu rồi gọi thẳng |
| Từ ba class trở lên | megamorphic | Nhiều khả năng phải tra bảng ở mỗi lần gọi |

Vì vậy trong code nghiệp vụ, việc dùng interface không gây chi phí hiệu năng đáng kể.

#### Thứ tự tạo object và bẫy trong constructor

Phần này giải thích vì sao gọi một method bị override trong constructor lại nguy hiểm. Câu lệnh `new CardGateway(...)` diễn ra theo thứ tự:

1. Cấp bộ nhớ cho object. **Mọi** field, của cả class cha lẫn class con, nhận giá trị mặc định (`0`, `null`).
2. Constructor của class cha chạy trước, thông qua lời gọi `super(...)` (viết rõ hoặc ngầm định).
3. Sau khi constructor cha xong, các phép gán khởi tạo field và khối khởi tạo của class con mới chạy.
4. Cuối cùng, phần thân còn lại của constructor class con chạy.

Giả sử constructor của class cha gọi một method mà class con đã override. Bản của **class con** sẽ chạy, ngay ở bước 2. Lúc đó bước 3 chưa diễn ra, nên field của class con chưa được gán và method nhìn thấy `null`. Vì vậy constructor không nên gọi method có thể bị override. Nếu cần gọi, hãy khai báo method đó là `private` hoặc `final`.

### 3.3 Interface và abstract class

Cả hai đều dùng để mô tả một kiểu chung cho nhiều class, nên rất dễ bị lẫn. Khác biệt cốt lõi: abstract class **giữ được dữ liệu của từng object**, còn interface thì không.

| | Interface | Abstract class |
|---|---|---|
| Trạng thái (field của từng object) | Không (chỉ có hằng số) | Có |
| Constructor | Không | Có |
| Một class kế thừa được bao nhiêu | Nhiều interface | Chỉ một class |
| Method có thân | `default`, `static` (Java 8), `private` (Java 9) | Mọi loại |
| Phạm vi của method | Mặc định `public` | Tuỳ chọn, dùng được `protected` |
| Ý nghĩa | "Có khả năng làm gì" | "Là một loại gì, dùng chung phần lõi" |

#### Method `default` trong interface

Từ Java 8, interface có thể có method **`default`**, tức method có sẵn phần thân. Lợi ích là bạn thêm được method mới vào một interface mà các class đang implement nó không phải sửa gì.

Nếu một class implement hai interface có cùng một method `default`, compiler bắt buộc class đó phải tự override. Bên trong bản override, nó có thể chọn gọi bản của một interface bằng cú pháp `A.super.method()`.

#### Khi có nhiều bản để chọn

Một method có thể đến cùng lúc từ class cha và từ các interface. Java phân định theo ba quy tắc, xét lần lượt:

1. **Class thắng interface.** Method có thân trong class (kể cả được thừa hưởng từ class cha) luôn được ưu tiên hơn method `default` của interface.
2. **Interface cụ thể hơn thắng.** Nếu interface `B` kế thừa `A` và cả hai có method `default` cùng chữ ký, bản của `B` được dùng.
3. Nếu hai quy tắc trên không phân định được, compiler báo lỗi và class phải tự override.

### 3.4 Sealed type: khi tập kiểu con đã biết trước

Interface thông thường cho phép **bất kỳ ai** viết thêm class implement nó. Có những trường hợp bạn muốn ngược lại: chỉ có đúng một số kiểu con đã định sẵn. **Sealed type** (Java 17) làm được việc này.

Một interface hoặc class khai báo `sealed ... permits A, B, C` chỉ cho phép đúng ba kiểu con `A`, `B`, `C`. Có hai ràng buộc đi kèm:

- Các kiểu con phải nằm cùng module với kiểu cha, hoặc cùng package nếu dự án không dùng module.
- Mỗi kiểu con phải tự khai báo là `final`, `sealed` hoặc `non-sealed` (record vốn đã là `final`).

Lợi ích lớn nhất: compiler biết **đầy đủ** danh sách trường hợp. Khi bạn viết `switch` trên kiểu này (pattern matching cho `switch`, Java 21), compiler kiểm tra được bạn đã xử lý hết chưa, nên không cần nhánh `default` (mục 4.5).

Interface mở và sealed type hợp với hai hướng thay đổi khác nhau:

| Bạn thường phải thêm gì | Nên dùng | Vì sao |
|---|---|---|
| **Kiểu mới**, ví dụ một cổng thanh toán | Interface mở | Chỉ cần viết thêm một class, code cũ không phải sửa |
| **Thao tác mới** trên một tập kiểu cố định | Sealed type | Viết thêm một `switch`, compiler bảo đảm nó đủ trường hợp |

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây viết lại module thanh toán của ShopNow theo từng tính chất.

### 4.1 Đóng gói: ví không bao giờ âm

Ở phiên bản cũ, field `balance` là `public`, nên chỗ nào cũng trừ tiền được và không chỗ nào bắt buộc phải kiểm tra. Phiên bản đóng gói giấu field đi, và chỉ cho thay đổi qua method có kiểm tra:

```java
public class Wallet {
    private final long id;
    private long balanceVnd;                     // không ai bên ngoài sửa trực tiếp được

    public Wallet(long id, long initialVnd) {
        if (initialVnd < 0) throw new IllegalArgumentException("Số dư ban đầu âm");
        this.id = id;
        this.balanceVnd = initialVnd;
    }

    public void debit(long amountVnd) {
        if (amountVnd <= 0) throw new IllegalArgumentException("Số tiền phải dương");
        if (amountVnd > balanceVnd) throw new InsufficientBalanceException(id, amountVnd);
        balanceVnd -= amountVnd;                  // chỉ một chỗ trừ tiền, luôn đã kiểm tra
    }

    public long balanceVnd() { return balanceVnd; }   // chỉ đọc, không có setter
}
```

Có ba điểm cần để ý:

- **Constructor** từ chối số dư ban đầu âm, nên object ví đúng ngay từ lúc được tạo.
- **`debit()`** là chỗ duy nhất trừ tiền, và luôn kiểm tra trước khi trừ. Quy tắc "số dư không âm" nhờ vậy chỉ cần giữ ở một nơi.
- **Không có `setBalance()`.** Nếu sinh getter và setter cho mọi field thì ai cũng sửa được số dư như trước, tức là chưa đóng gói gì cả.

Ví dụ này chỉ bảo vệ quy tắc khi mỗi ví được một thread xử lý tại một thời điểm. Nhiều thread cùng trừ một ví cần thêm cơ chế đồng bộ (xem các bài về thread).

### 4.2 Trừu tượng và đa hình: cổng thanh toán

Thay cho method 400 dòng, ta viết một interface mô tả "một cổng thanh toán làm được gì", rồi mỗi cổng là một class riêng:

```java
public interface PaymentGateway {
    boolean supports(PaymentMethod method);
    PaymentResult charge(Order order);

    default PaymentResult refund(Order order) {                 // thêm sau, không vỡ class cũ
        throw new UnsupportedOperationException(getClass().getSimpleName() + " chưa hỗ trợ hoàn tiền");
    }
}

public class CardGateway implements PaymentGateway {
    @Override public boolean supports(PaymentMethod m) { return m == PaymentMethod.CARD; }
    @Override public PaymentResult charge(Order order) { /* gọi ngân hàng */ return PaymentResult.ok(); }
}

public class WalletGateway implements PaymentGateway {
    @Override public boolean supports(PaymentMethod m) { return m == PaymentMethod.WALLET; }
    @Override public PaymentResult charge(Order order) { /* trừ ví */ return PaymentResult.ok(); }
}
```

Mỗi cổng tự trả lời hai câu hỏi: nó nhận phương thức thanh toán nào (`supports`), và nó thu tiền ra sao (`charge`). Method `refund` là `default`, nên cổng nào chưa hỗ trợ hoàn tiền không cần viết gì thêm.

Tiếp theo, `OrderService` chỉ làm việc với interface và chọn cổng phù hợp lúc chạy:

```java
public class OrderService {
    private final List<PaymentGateway> gateways;               // Spring inject mọi bean PaymentGateway

    public OrderService(List<PaymentGateway> gateways) { this.gateways = gateways; }

    public PaymentResult pay(Order order) {
        return gateways.stream()
                .filter(g -> g.supports(order.paymentMethod()))
                .findFirst()
                .orElseThrow(() -> new UnsupportedPaymentException(order.paymentMethod()))
                .charge(order);                                  // đa hình: bản của cổng tương ứng
    }
}
```

`OrderService` không hề biết có bao nhiêu loại cổng. Muốn thêm cổng trả góp, bạn chỉ viết thêm class `InstallmentGateway`; `OrderService` không phải sửa dòng nào. Cả ba vấn đề "thêm tính năng phải sửa code cũ" và "logic trộn lẫn" ở mục 1.1 được giải quyết ở đây.

### 4.3 Abstract class: dùng chung luồng xử lý

Giả sử cổng nào cũng phải đo thời gian xử lý theo cùng một cách. Nếu viết lại phần này trong từng class thì code bị lặp. Ta đưa phần chung vào một abstract class, còn class con chỉ viết phần riêng. Cách tổ chức "cha giữ khung các bước, con điền phần khác nhau" gọi là mẫu **Template Method**.

```java
public abstract class AbstractPaymentGateway implements PaymentGateway {
    private final MeterRegistry metrics;                         // trạng thái dùng chung

    protected AbstractPaymentGateway(MeterRegistry metrics) { this.metrics = metrics; }

    @Override
    public final PaymentResult charge(Order order) {             // final: class con không phá luồng
        return metrics.timer("payment.charge", "gateway", name()).record(() -> doCharge(order));
    }

    protected abstract PaymentResult doCharge(Order order);      // phần riêng của từng cổng
    protected abstract String name();
}
```

Đọc code theo vai trò của từng thành phần:

- `charge()` là **khung chung**: đo thời gian rồi gọi `doCharge()`. Nó là `final` để class con không thể bỏ qua bước đo.
- `doCharge()` và `name()` là `abstract`: mỗi class con **bắt buộc** phải viết.
- `metrics` là field, tức trạng thái dùng chung. Đây là thứ interface không giữ được.

Code bên ngoài vẫn chỉ phụ thuộc vào interface `PaymentGateway`. Abstract class chỉ là chi tiết bên trong, giúp các cổng không phải lặp code.

### 4.4 Overloading đúng cách

Overloading hợp khi các bản method làm **cùng một việc**, chỉ khác lượng thông tin đầu vào. Ví dụ thanh toán có hoặc không có mã giảm giá:

```java
public PaymentResult charge(Order order) { return charge(order, null); }

public PaymentResult charge(Order order, String voucherCode) {   // bản đầy đủ
    Money amount = voucherCode == null ? order.total() : vouchers.apply(order, voucherCode);
    return gatewayFor(order).charge(order.withTotal(amount));
}
```

Cách viết đáng chú ý là bản ngắn **gọi lại** bản đầy đủ. Logic chỉ nằm ở một chỗ, nên hai bản không thể lệch hành vi khi sau này có người sửa.

### 4.5 Sealed interface cho kết quả thanh toán

Kết quả thanh toán chỉ có ba trường hợp: được duyệt (kèm mã giao dịch), bị từ chối (kèm lý do), đang chờ (kèm thời điểm kiểm tra lại). Mô hình hoá bằng sealed interface và record:

```java
public sealed interface PaymentResult permits Approved, Declined, Pending {}

public record Approved(String transactionId) implements PaymentResult {}
public record Declined(String reason, boolean retryable) implements PaymentResult {}
public record Pending(Instant checkAgainAt) implements PaymentResult {}
```

Xử lý kết quả bằng `switch` theo kiểu (Java 21), không có nhánh `default`:

```java
String customerMessage(PaymentResult result) {
    return switch (result) {
        case Approved a                      -> "Thanh toán thành công, mã " + a.transactionId();
        case Declined d when d.retryable()   -> "Giao dịch chưa thành công, vui lòng thử lại";
        case Declined d                      -> "Giao dịch bị từ chối: " + d.reason();
        case Pending p                       -> "Đang xác nhận với ngân hàng";
    };
}
```

Bốn điểm cần hiểu trong đoạn code này:

1. **Không có `default`** là có chủ đích. Khi thêm trường hợp thứ tư (`RequiresOtp`), mọi `switch` chưa xử lý nó **báo lỗi biên dịch**, thay vì âm thầm rơi vào nhánh mặc định.
2. **Thứ tự nhánh quan trọng**: nhánh có điều kiện `when` phải đứng trước nhánh cùng kiểu không điều kiện; đặt ngược lại, compiler báo nhánh sau không bao giờ chạy tới.
3. **Record cho từng trường hợp** mang đúng dữ liệu của trường hợp đó: không còn `PaymentResult` với năm field mà mỗi trường hợp chỉ dùng hai.
4. So với một `enum Status` kèm các field có thể `null`, cách này loại bỏ hẳn loại lỗi "đọc `transactionId` của một kết quả bị từ chối".

### 4.6 Kết hợp (composition) thay vì kế thừa để thêm hành vi

**Yêu cầu mới:** cổng thẻ cần **thử lại** (retry) khi ngân hàng trả lỗi tạm thời.

**Nếu dùng kế thừa**, bạn viết `RetryingCardGateway extends CardGateway`. Sau đó cổng ví cũng cần retry, nên phải viết thêm `RetryingWalletGateway`. Rồi lại cần ghi log, và mỗi tổ hợp "loại cổng + hành vi thêm vào" thành một class. Số class tăng rất nhanh.

**Nếu dùng composition**, bạn viết một class retry **chứa** một cổng bất kỳ bên trong:

```java
public final class RetryingGateway implements PaymentGateway {
    private final PaymentGateway delegate;                       // bất kỳ cổng nào
    private final int maxAttempts;

    public RetryingGateway(PaymentGateway delegate, int maxAttempts) {
        this.delegate = delegate;
        this.maxAttempts = maxAttempts;
    }

    @Override public boolean supports(PaymentMethod m) { return delegate.supports(m); }

    @Override
    public PaymentResult charge(Order order) {
        PaymentResult result = delegate.charge(order);
        for (int attempt = 2; attempt <= maxAttempts
                && result instanceof Declined d && d.retryable(); attempt++) {
            result = delegate.charge(order);                     // chỉ thử lại lỗi tạm thời
        }
        return result;
    }
}
```

`RetryingGateway` vừa **là** một `PaymentGateway` (nên dùng được ở mọi chỗ cần cổng thanh toán), vừa **chứa** một `PaymentGateway` để chuyển việc thật cho nó. Nó chỉ thêm đúng một hành vi: gọi lại khi kết quả là `Declined` và được phép thử lại.

Bạn ghép các phần lúc cấu hình, ví dụ `new RetryingGateway(new CardGateway(...), 3)`. Tương tự, đo thời gian hay ghi log cũng có thể là những lớp bọc độc lập, ghép theo nhu cầu. Đây là mẫu **Decorator** (xem chủ đề Design Pattern). Thứ tự bọc có ảnh hưởng: lớp đo thời gian đặt ngoài lớp retry sẽ đo tổng cả các lần thử, đặt trong thì đo từng lần.

**Điều kiện bắt buộc để retry an toàn:** ngân hàng phải nhận ra lần gửi lại là **cùng một giao dịch**, thường nhờ một mã idempotency gắn theo đơn hàng. Nếu không, khách có thể bị trừ tiền hai lần. Đặc biệt, khi bị timeout bạn không biết lần gửi trước đã thành công hay chưa.

### 4.7 Test khẳng định mỗi phương thức có đúng một cổng

Thiết kế ở mục 4.2 có một điểm yếu. Nếu bạn thêm giá trị `PaymentMethod.INSTALLMENT` vào enum nhưng quên viết cổng tương ứng, compiler không báo gì. Lỗi chỉ lộ ra lúc chạy, khi một khách chọn trả góp và nhận `UnsupportedPaymentException`.

Một test nhỏ giúp phát hiện lỗi này sớm, bằng cách kiểm tra mỗi phương thức thanh toán có đúng một cổng nhận:

```java
@SpringBootTest
class PaymentGatewayCoverageTest {

    @Autowired List<PaymentGateway> gateways;

    @ParameterizedTest
    @EnumSource(PaymentMethod.class)
    void everyMethodHasExactlyOneGateway(PaymentMethod method) {
        long count = gateways.stream().filter(g -> g.supports(method)).count();
        assertThat(count).as("số cổng hỗ trợ %s", method).isEqualTo(1);
    }
}
```

Nhờ `@EnumSource`, test chạy một lần cho **mỗi giá trị** của enum. Khi có giá trị mới, nó tự động được kiểm tra mà không ai phải nhớ sửa test.

Điều kiện "đúng bằng 1" còn phát hiện lỗi ngược lại: hai cổng cùng nhận một phương thức. Khi đó `findFirst()` ở mục 4.2 chọn cổng nào đứng trước trong danh sách bean, và lỗi kiểu này rất khó tìm.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều biên dịch được và gây lỗi lúc chạy.

### 5.1 Tưởng là override nhưng thực ra là overload

- **Triệu chứng:** method bạn viết trong class con không bao giờ được gọi như mong đợi.
- **Nguyên nhân:** kiểu tham số bị viết sai. Ví dụ bạn viết `equals(Money other)` trong khi method gốc là `equals(Object o)`. Vì tham số khác nhau, đây là một method **mới** (overload), không thay thế method gốc. `HashSet` vẫn gọi `equals(Object)` thừa hưởng từ `Object`.
- **Cách phát hiện:** thêm `@Override` lên method; nếu nó không thật sự override, compiler báo lỗi ngay.
- **Cách sửa:** sửa chữ ký cho đúng, và luôn đặt `@Override` cho mọi method định override.

### 5.2 Gọi method có thể override trong constructor

- **Triệu chứng:** tạo object của class con thì gặp `NullPointerException`, hoặc field có giá trị mặc định một cách khó hiểu.
- **Nguyên nhân:** constructor của class cha gọi một method đã bị class con override. Tại thời điểm đó, field của class con **chưa được khởi tạo** (xem thứ tự tạo object ở mục 3.2).
- **Cách phát hiện:** đọc stack trace; nếu thấy constructor của class cha gọi vào method của class con thì đúng là lỗi này.
- **Cách sửa:** trong constructor chỉ gọi method `private` hoặc `final`.

### 5.3 Kế thừa để dùng lại code

- **Triệu chứng:** sửa class cha làm hỏng class con ở module khác; class con có những method vô nghĩa đối với nó.
- **Nguyên nhân:** kế thừa chỉ để lấy vài method có sẵn, trong khi hai class không có quan hệ "là một" thật sự. Ví dụ `class OrderList extends ArrayList<Order>` nhận luôn mọi method của `ArrayList`, kể cả `clear()` hay `remove()` mà bạn không muốn cho phép.
- **Cách phát hiện:** tự hỏi "class con có thể dùng ở **mọi** chỗ cần class cha mà vẫn đúng không?" Nếu không, quan hệ kế thừa này sai.
- **Cách sửa:** dùng **composition**: class chứa một `List<Order>` bên trong và chỉ cung cấp ra ngoài những method cần thiết.

:::pitfall Getter/setter cho mọi field không phải là đóng gói
Nếu sinh getter và setter cho mọi field (kể cả bằng Lombok `@Data`), object chỉ còn là một túi dữ liệu và ai cũng sửa được trạng thái của nó.

Đóng gói nghĩa là object **tự bảo vệ quy tắc của mình**. Thay cho `setBalance()`, hãy cung cấp `debit()` và `credit()` có kiểm tra.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Khi cần dùng lại code hoặc cho phép mở rộng, bạn có nhiều công cụ. Hãy bắt đầu từ câu hỏi mô tả đúng tình huống của mình:

| Tình huống | Nên dùng |
|---|---|
| Nhiều class không liên quan cùng "có khả năng" làm một việc | Interface |
| Các class cùng loại chia sẻ field hoặc một luồng xử lý cố định | Abstract class (và implement interface) |
| Chỉ cần dùng lại hành vi của một object khác | Composition |
| Các biến thể đã biết trước và không cho thêm tuỳ ý | Sealed interface (Java 17) |
| Chỉ dùng để chở dữ liệu | `record` |

Hai lựa chọn hay bị cân nhắc với nhau nhất là kế thừa và composition:

| | Kế thừa (`extends`) | Composition |
|---|---|---|
| Quan hệ | "là một" | "có một" |
| Mức ràng buộc | Chặt: class con phụ thuộc vào chi tiết của class cha | Lỏng: chỉ phụ thuộc vào interface của thành phần bên trong |
| Thay đổi lúc chạy | Không đổi được class cha | Đổi được, bằng cách đưa vào cài đặt khác |
| Nên dùng khi | Có quan hệ "là một" thật, và class cha được thiết kế để cho kế thừa | Mặc định, khi chỉ muốn dùng lại hành vi |

Một thói quen tốt: nếu một class không được thiết kế để cho kế thừa, hãy khai báo nó là `final`. Cách này ngăn bẫy ở mục 5.3 ngay từ đầu. Lưu ý một số framework tạo proxy bằng kế thừa (ví dụ proxy CGLIB của Spring), nên class cần proxy kiểu này không được là `final`.

## 7. Góc phỏng vấn

Câu OOP ở mức Junior kiểm tra định nghĩa; câu trả lời được đánh giá cao luôn đi kèm ví dụ và hệ quả.

:::interview "Overloading khác overriding thế nào?"
**Trả lời theo hai định nghĩa:**

- **Overloading:** các method cùng tên nhưng khác tham số. Compiler chọn bản nào **lúc biên dịch**, dựa trên kiểu khai báo của đối số.
- **Overriding:** class con định nghĩa lại method của cha với cùng chữ ký. JVM chọn bản nào **lúc chạy**, dựa trên kiểu thật của object (dynamic dispatch).

**Nêu thêm các ngoại lệ:** method `static` chỉ bị che chứ không override; method `private` và `final` không override được; field không có đa hình.

**Điểm cộng:** đưa ví dụ lỗi `equals(Money)` và giải thích `@Override` giúp phát hiện nó.
:::

:::interview "Interface khác abstract class thế nào? Khi nào dùng cái nào?"
**Khác biệt chính:**

- **Interface:** không giữ trạng thái; một class implement được nhiều interface; dùng để mô tả khả năng. Từ Java 8 có thêm method `default` và `static`.
- **Abstract class:** có field và constructor; một class chỉ kế thừa được một; dùng khi cần chia sẻ trạng thái hoặc luồng xử lý, như mẫu Template Method.

**Cách chọn trong thực tế:** thiết kế kiểu chung bằng interface; chỉ thêm abstract class bên dưới như một chi tiết cài đặt khi các class bị lặp code.

**Câu trả lời bị trừ điểm:** nói rằng từ Java 8 hai thứ "như nhau".
:::

## Key takeaways

- Đóng gói là object tự bảo vệ bất biến qua method có kiểm tra, không phải getter/setter cho mọi field.
- Overloading chọn lúc biên dịch theo kiểu khai báo; overriding chọn lúc chạy theo kiểu thật của object.
- `static`, `private`, `final` và field không tham gia đa hình; luôn đặt `@Override`.
- Interface mô tả khả năng, không trạng thái; abstract class chia sẻ field và luồng xử lý.
- Ưu tiên composition hơn kế thừa; đánh dấu `final` class không thiết kế để kế thừa.
