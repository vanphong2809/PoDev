---
id: art-memento-pattern
slug: memento-pattern
title: "Memento pattern: lưu và khôi phục trạng thái mà không phá đóng gói"
summary: "Memento chụp trạng thái để khôi phục mà không lộ chi tiết bên trong: originator, memento, caretaker; undo và redo cho trình soạn thảo khuyến mãi; so với Command; chi phí bộ nhớ và cách giới hạn."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 16
tags: [memento, behavioral, undo, redo, snapshot, encapsulation, record]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-54, q-design-pattern-55]
relatedArticles: [command-pattern, prototype-pattern, state-pattern, mediator-pattern]
---

Người quản trị chỉnh một chiến dịch khuyến mãi qua 30 lần sửa, rồi muốn quay lại đúng trạng thái trước lần sửa thứ 25. Lưu từng thao tác ngược (Command) cho cả 30 loại chỉnh sửa khác nhau là nhiều việc; còn cho code bên ngoài đọc và ghi mọi field của chiến dịch để "sao lưu" thì phá vỡ đóng gói. Memento là pattern cho chính object tự chụp trạng thái của nó thành một **bản ghi kín**, để bên ngoài cất giữ mà không đọc được bên trong. Phỏng vấn ít hỏi Memento riêng lẻ, nhưng hay hỏi "làm undo/redo thế nào", và Memento là một nửa câu trả lời.

## 1. Tổng quan: Memento là gì và tại sao cần

Mục này trả lời: lưu trạng thái để khôi phục gặp khó gì, và Memento giải quyết ra sao.

### 1.1 Vấn đề cần giải quyết

Trình soạn thảo chiến dịch khuyến mãi của **ShopNow** cho phép chỉnh điều kiện, phần thưởng, thời hạn, ngân sách. Người dùng cần **hoàn tác** và **làm lại** nhiều bước. Hai cách làm đầu tiên đều có vấn đề:

- **Controller tự sao lưu**: đọc mọi field qua getter, lưu vào một `Map`, rồi gọi setter để khôi phục. Mỗi khi `Campaign` thêm field, phải nhớ sửa đoạn sao lưu; `Campaign` buộc phải có setter cho mọi field, kể cả field lẽ ra chỉ được đổi qua method nghiệp vụ.
- **Lưu lệnh ngược cho từng thao tác**: 18 loại chỉnh sửa, mỗi loại một lệnh ngược; vài thao tác (sắp xếp lại điều kiện, dán cả khối cấu hình) rất khó viết lệnh ngược chính xác.

### 1.2 Memento là gì

**Memento** là pattern trong đó object có trạng thái (**originator**) tự tạo một **bản chụp trạng thái** (memento) và tự khôi phục từ nó. Bên giữ bản chụp (**caretaker**, ví dụ lịch sử undo) chỉ cất giữ và trả lại, **không đọc hay sửa được** nội dung bên trong.

Hình dung chức năng "lưu trò chơi": trò chơi tự ghi trạng thái vào một tệp lưu; bạn chỉ thấy "Lưu lúc 21:04", không mở được tệp để sửa máu nhân vật; chọn tệp đó thì trò chơi tự nạp lại. Phép so sánh dừng ở chỗ: trong code, mỗi bản chụp tốn bộ nhớ, và lịch sử undo dài vô hạn là rò rỉ.

```text
 Campaign (originator) --save()--> Memento (kín) --> UndoHistory (caretaker) giữ các bản
 Campaign <--restore(memento)----------------------- UndoHistory trả lại bản cần quay về
```

### 1.3 Dùng để làm gì

- Undo/redo trong trình soạn thảo cấu hình, form nhiều bước.
- Điểm khôi phục trước một thao tác rủi ro: "thử áp cấu hình mới; lỗi thì quay về".
- Lưu nháp (draft) và so sánh phiên bản.
- Trong Java, `record` bất biến là cách tự nhiên để biểu diễn một memento.

### 1.4 Vì sao chọn Memento (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Bên ngoài đọc/ghi mọi field | Không cần pattern | Phá đóng gói, sót field khi class đổi | Không nên |
| **Memento (lưu bản chụp)** | Đơn giản, đúng với mọi loại thao tác | Tốn bộ nhớ theo kích thước trạng thái × số bước | Trạng thái vừa phải, nhiều loại thao tác |
| Command (lưu thao tác và lệnh ngược) | Tốn ít bộ nhớ | Phải viết lệnh ngược cho từng loại | Trạng thái lớn, ít loại thao tác |

**Khi nào không nên dùng:** trạng thái rất lớn (một catalog vài trăm MB); lưu bản chụp mỗi bước là không khả thi, dùng Command hoặc lưu phần thay đổi.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Command pattern](command-pattern), [Prototype pattern](prototype-pattern) (sao chép sâu).

- **Mục 2**: thuật ngữ.
- **Mục 3**: luồng undo và redo; bản chụp trước một thao tác rủi ro (có sơ đồ động).
- **Mục 4**: `Campaign` với memento là `record` lồng; lịch sử có giới hạn.
- **Mục 5–6**: bẫy (bản chụp nông, bộ nhớ) và so sánh với Command.
- **Mục 7**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Originator** | Object có trạng thái, tự tạo và tự khôi phục bản chụp | `Campaign` |
| **Memento** | Bản chụp trạng thái, kín với bên ngoài | `Campaign.Snapshot` |
| **Caretaker** | Bên cất giữ bản chụp, không đọc nội dung | `UndoHistory` |
| **Undo stack / redo stack** | Hai ngăn xếp bản chụp cho hoàn tác và làm lại | `Deque<Snapshot>` |
| **Narrow interface** | Caretaker chỉ thấy kiểu memento, không thấy field | `Snapshot` không có getter public |

**Mô hình tư duy:** chỉ originator biết **mình gồm những gì**. Memento là "phong bì dán kín" do originator viết và chỉ originator mở.

## 3. Cơ chế hoạt động

### 3.1 Undo và redo

```flow
title: Undo và redo bằng bản chụp
actors: Trình soạn thảo, UndoHistory (caretaker), Campaign (originator)
Trình soạn thảo -> Campaign (originator): save() trước khi sửa | Chụp trạng thái hiện tại.
Campaign (originator) --> Trình soạn thảo: Snapshot #1 (kín)
Trình soạn thảo -> UndoHistory (caretaker): push(Snapshot #1) | Caretaker cất giữ, không đọc được bên trong.
Trình soạn thảo -> Campaign (originator): changeBudget(50 triệu -> 80 triệu)
Trình soạn thảo -> UndoHistory (caretaker): undo()
UndoHistory (caretaker) -> Campaign (originator): save() để đưa vào redo | Trạng thái hiện tại (80 triệu) dành cho làm lại.
UndoHistory (caretaker) -> Campaign (originator): restore(Snapshot #1) | Chỉ Campaign biết cách đọc bản chụp.
Campaign (originator) --> Trình soạn thảo: ngân sách 50 triệu
Trình soạn thảo -> UndoHistory (caretaker): redo() | Lấy bản chụp 80 triệu từ redo stack và khôi phục.
```

Lưu ý: thao tác sửa mới sau một lần undo phải **xoá redo stack**, vì nhánh "tương lai" cũ không còn hợp lệ.

### 3.2 Điểm khôi phục trước thao tác rủi ro

Memento không chỉ dành cho undo của người dùng. Trước khi áp một khối cấu hình dán từ chiến dịch khác, hệ thống chụp trạng thái và tự quay về nếu cấu hình mới không hợp lệ:

```flow
title: Áp cấu hình dán vào: không hợp lệ thì tự khôi phục
actors: CampaignService, Campaign (originator), Validator
CampaignService -> Campaign (originator): save() | Điểm khôi phục.
Campaign (originator) --> CampaignService: Snapshot
CampaignService -> Campaign (originator): applyPastedConfig(block) | Thay 12 điều kiện và 3 phần thưởng cùng lúc.
CampaignService -> Validator: validate(campaign)
Validator --> CampaignService: lỗi: phần thưởng 120% | Cấu hình dán vào không hợp lệ.
CampaignService -> Campaign (originator): restore(Snapshot) | Không cần viết lệnh ngược cho thao tác dán phức tạp.
CampaignService -> CampaignService: báo lỗi cho người dùng, chiến dịch giữ nguyên
```

### 3.3 Ba vai trò và lời hứa về đóng gói

GoF đặt tên ba vai trò: **Originator** (`Campaign`, object có trạng thái cần lưu), **Memento** (`Snapshot`, bản chụp), **Caretaker** (`UndoHistory`, nơi cất giữ). Điểm cốt lõi là memento có **hai mặt**: mặt "rộng" chỉ originator thấy (đọc được mọi field để khôi phục), và mặt "hẹp" mọi người khác thấy (một object kín, chỉ cầm và trả lại). Caretaker giữ hàng chục bản chụp mà không bao giờ biết bên trong có gì, nên originator đổi cấu trúc bên trong thoải mái mà caretaker không phải sửa.

Trong Java, mặt "rộng" có được nhờ class lồng: `Campaign` đọc được field `private` của `Snapshot` vì hai class lồng nhau (từ Java 11, JVM coi chúng là *nestmates* và cho phép truy cập trực tiếp). Code ngoài `Campaign` không đọc được gì.

**Bản chụp phải độc lập với object gốc.** Đây là chỗ dễ sai nhất:

1. Field là object **có thể thay đổi** (danh sách điều kiện) phải được **chép** khi chụp và khi khôi phục (`List.copyOf`, `new ArrayList<>(...)` ở mục 4.1); chỉ chép tham chiếu thì sửa chiến dịch sau đó cũng sửa luôn "bản chụp".
2. Field là object **bất biến** (`Condition`, `Reward` là record) thì dùng chung được, không cần chép. Đây là lý do thiết kế bất biến làm Memento rẻ: 50 bản chụp chia sẻ phần lớn object với nhau, chỉ khác nhau ở phần đã đổi.

**Memento hay Command cho undo?** Hai cách làm undo có chi phí ngược nhau:

| | Memento (chụp trạng thái) | Command (ghi thao tác kèm cách đảo ngược) |
|---|---|---|
| Bộ nhớ | Tỉ lệ kích thước object × số bước | Tỉ lệ kích thước thao tác |
| Viết code đảo ngược | Không cần | Mỗi loại thao tác một `undo()` |
| Thao tác phức tạp (dán cả khối cấu hình) | Dễ: chụp trước, khôi phục sau | Khó: phải viết đúng thao tác ngược |
| Object rất lớn, thay đổi nhỏ | Tốn bộ nhớ | Hiệu quả |

### 3.4 Memento được lưu bền: phiên bản và kiểm toán

Bản chụp không chỉ sống trong bộ nhớ của một phiên. Lưu chúng vào database cho ra **lịch sử phiên bản**: ai đổi gì, lúc nào, và khôi phục về phiên bản tuần trước. Khi lưu bền, ba vấn đề mới xuất hiện:

1. **Định dạng phải tiến hoá được**: bản chụp lưu tháng trước phải đọc được bằng code tháng này, khi `Campaign` đã thêm field. Lưu kèm số phiên bản định dạng, và code đọc xử lý được các định dạng cũ.
2. **Đóng gói bị nới**: để chuyển sang JSON, bản chụp cần được đọc từ bên ngoài (bởi Jackson). Giữ việc chuyển đổi trong chính `Campaign` (method `toSnapshotJson()`, `fromSnapshotJson()`) để phần còn lại của hệ thống vẫn không phụ thuộc cấu trúc bên trong.
3. **Khôi phục là một thay đổi mới**: quay về phiên bản 3 không xoá các phiên bản 4, 5 mà tạo phiên bản 6 có nội dung giống phiên bản 3, để lịch sử kiểm toán không bị mất.

Memento lưu bền khác **event sourcing** ở chỗ lưu gì: memento lưu **trạng thái** tại các thời điểm, event sourcing lưu **chuỗi sự kiện** và dựng trạng thái bằng cách phát lại; trong event sourcing, snapshot thường được dùng như một tối ưu để không phải phát lại từ đầu.

## 4. Sử dụng trong thực tế

### 4.1 Originator với memento là `record` lồng

Để ý `Snapshot` có constructor và field `private` với bên ngoài: chỉ `Campaign` tạo và đọc được.

```java
public class Campaign {
    private String name;
    private List<Condition> conditions = new ArrayList<>();   // Condition là record bất biến
    private Reward reward;
    private long budget;
    private LocalDate validTo;

    /** Memento: bất biến; bên ngoài chỉ giữ, không đọc được field. */
    public static final class Snapshot {
        private final String name; private final List<Condition> conditions;
        private final Reward reward; private final long budget; private final LocalDate validTo;
        private Snapshot(Campaign c) {
            this.name = c.name; this.conditions = List.copyOf(c.conditions);     // chép danh sách
            this.reward = c.reward; this.budget = c.budget; this.validTo = c.validTo;
        }
    }

    public Snapshot save() { return new Snapshot(this); }

    public void restore(Snapshot s) {
        this.name = s.name; this.conditions = new ArrayList<>(s.conditions);
        this.reward = s.reward; this.budget = s.budget; this.validTo = s.validTo;
    }

    public void changeBudget(long newBudget) {
        if (newBudget <= 0) throw new IllegalArgumentException("Ngân sách phải dương");
        this.budget = newBudget;
    }
    // các method nghiệp vụ khác...
}
```

`Campaign` không cần setter public cho từng field; mọi thay đổi vẫn đi qua method nghiệp vụ có kiểm tra. Vì `Condition` và `Reward` là `record` bất biến, bản chụp chỉ cần chép **danh sách**, không cần chép từng phần tử.

### 4.2 Caretaker có giới hạn

```java
public class UndoHistory {
    private static final int MAX_STEPS = 50;
    private final Deque<Campaign.Snapshot> undo = new ArrayDeque<>();
    private final Deque<Campaign.Snapshot> redo = new ArrayDeque<>();

    public void beforeChange(Campaign c) {
        undo.push(c.save());
        if (undo.size() > MAX_STEPS) undo.removeLast();         // bỏ bản cũ nhất
        redo.clear();                                           // sửa mới: nhánh redo cũ không còn hợp lệ
    }

    public boolean undo(Campaign c) {
        if (undo.isEmpty()) return false;
        redo.push(c.save());
        c.restore(undo.pop());
        return true;
    }

    public boolean redo(Campaign c) {
        if (redo.isEmpty()) return false;
        undo.push(c.save());
        c.restore(redo.pop());
        return true;
    }
}
```

Lịch sử undo nằm theo **phiên làm việc** của người quản trị (bộ nhớ hoặc cache phiên), không nằm trong bean singleton dùng chung.

### 4.3 Lịch sử phiên bản chiến dịch trong PostgreSQL

Mỗi lần lưu chiến dịch, ghi thêm một phiên bản; khôi phục là ghi một phiên bản mới (mục 3.4):

```sql
CREATE TABLE campaign_versions (
    campaign_id  bigint      NOT NULL,
    version      int         NOT NULL,
    format       int         NOT NULL DEFAULT 1,          -- phiên bản định dạng của snapshot
    snapshot     jsonb       NOT NULL,
    changed_by   text        NOT NULL,
    changed_at   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (campaign_id, version)
);
```

```java
@Transactional
public void save(Campaign campaign, String user) {
    int next = versions.maxVersion(campaign.id()) + 1;
    versions.insert(campaign.id(), next, campaign.toSnapshotJson(), user);   // PK chặn hai người cùng ghi một version
    campaigns.update(campaign);
}

@Transactional
public Campaign restore(long campaignId, int version, String user) {
    CampaignVersion old = versions.find(campaignId, version);
    Campaign campaign = campaigns.load(campaignId);
    campaign.restoreFromSnapshotJson(old.format(), old.snapshot());          // Campaign tự đọc định dạng của nó
    save(campaign, user);                                                    // khôi phục = một phiên bản mới
    return campaign;
}
```

Các điểm quyết định:

1. **Khoá chính `(campaign_id, version)`** biến việc hai người cùng lưu một chiến dịch thành một lỗi unique rõ ràng, thay vì một người âm thầm ghi đè người kia.
2. **`jsonb`** cho phép truy vấn lịch sử khi cần ("phiên bản nào đặt ngân sách trên 100 triệu"), nhưng code ứng dụng không nên phụ thuộc cấu trúc JSON ngoài `Campaign`.
3. **Dữ liệu tăng mãi**: giữ toàn bộ phiên bản cho chiến dịch đang chạy, dọn bớt phiên bản trung gian của chiến dịch đã kết thúc theo chính sách lưu trữ.

### 4.4 Test khôi phục đúng và độc lập

Hai tính chất của Memento cần test: khôi phục trả lại **đúng** trạng thái, và bản chụp **không bị ảnh hưởng** bởi thay đổi sau đó.

```java
class CampaignSnapshotTest {

    @Test
    void restoreBringsBackExactState() {
        Campaign c = campaign(budget(50_000_000), conditions("tier == 'VIP'"));
        Campaign.Snapshot before = c.save();

        c.changeBudget(80_000_000);
        c.addCondition(Condition.of("total >= 500000"));
        c.restore(before);

        assertThat(c.budget()).isEqualTo(50_000_000);
        assertThat(c.conditions()).extracting(Condition::text).containsExactly("tier == 'VIP'");
    }

    @Test
    void snapshotIsNotAliasedToLiveList() {
        Campaign c = campaign(budget(50_000_000), conditions("tier == 'VIP'"));
        Campaign.Snapshot s = c.save();
        c.addCondition(Condition.of("total >= 500000"));     // sửa danh sách sau khi chụp

        Campaign other = campaign(budget(1), conditions());
        other.restore(s);
        assertThat(other.conditions()).hasSize(1);           // bản chụp vẫn chỉ có 1 điều kiện
    }

    @Test
    void newChangeAfterUndoClearsRedo() {
        UndoHistory h = new UndoHistory();
        Campaign c = campaign(budget(50_000_000), conditions());
        h.beforeChange(c); c.changeBudget(80_000_000);
        h.undo(c);
        h.beforeChange(c); c.changeBudget(60_000_000);       // thay đổi mới sau undo
        assertThat(h.redo(c)).isFalse();                     // nhánh 80 triệu không còn
    }
}
```

Test thứ hai bắt lỗi chép nông (mục 3.3): nếu `Snapshot` chỉ giữ tham chiếu tới danh sách sống của chiến dịch, `other` sẽ nhận 2 điều kiện.

## 5. Bẫy thường gặp và sự cố

### 5.1 Bản chụp nông

- **Triệu chứng:** undo không khôi phục danh sách điều kiện; bản chụp "tự thay đổi" theo object hiện tại.
- **Nguyên nhân:** memento giữ **cùng** danh sách mutable với originator.
- **Cách sửa:** chép collection khi chụp và khi khôi phục; các phần tử nên là bất biến (xem [Prototype](prototype-pattern)).

### 5.2 Lịch sử không giới hạn

- **Triệu chứng:** bộ nhớ phiên tăng dần khi người dùng chỉnh lâu; với nhiều người dùng đồng thời, heap đầy.
- **Nguyên nhân:** mỗi thao tác một bản chụp, không bao giờ bỏ.
- **Cách sửa:** giới hạn số bước; với trạng thái lớn, chụp định kỳ kết hợp lưu thao tác (Command) giữa các lần chụp.

### 5.3 Memento lộ nội dung

- **Triệu chứng:** controller đọc `snapshot.getBudget()` để hiển thị "trước đó là bao nhiêu", rồi dần dần sửa luôn memento.
- **Nguyên nhân:** memento có getter/setter public.
- **Cách sửa:** memento kín; cần hiển thị lịch sử thì originator cung cấp method riêng (`describeChangesSince(snapshot)`).

:::pitfall Undo khi trạng thái đã được lưu xuống database
Memento khôi phục object trong bộ nhớ. Nếu chiến dịch đã được lưu và đang chạy, undo trong trình soạn thảo không tự đảo những gì đã xảy ra (khách đã dùng voucher). Coi undo là thao tác trên **bản nháp**; thay đổi trên chiến dịch đang chạy là một phiên bản mới có kiểm toán.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Memento | Command (lệnh ngược) |
|---|---|---|
| Lưu gì | Toàn bộ trạng thái mỗi bước | Thao tác và cách đảo ngược |
| Bộ nhớ | Kích thước trạng thái × số bước | Nhỏ |
| Viết thêm cho mỗi loại thao tác | Không | Một lệnh ngược mỗi loại |
| Thao tác phức tạp (dán khối, sắp xếp lại) | Dễ | Khó viết lệnh ngược chính xác |
| Kiểm toán "ai làm gì" | Kém (chỉ có ảnh chụp) | Tốt (mỗi command là một bản ghi) |

```text
Trạng thái vừa phải, nhiều loại thao tác khác nhau?    -> Memento
Trạng thái lớn, ít loại thao tác, cần kiểm toán?        -> Command
Trạng thái lớn và nhiều loại thao tác?                  -> chụp định kỳ + Command giữa các lần chụp
Object bất biến (record)?                               -> chính object cũ là memento; giữ tham chiếu là đủ
```

## 7. Góc phỏng vấn

:::interview "Memento pattern là gì? Lưu và khôi phục trạng thái mà không phá đóng gói thế nào?"
Originator tự tạo bản chụp trạng thái (memento) và tự khôi phục từ nó; caretaker (lịch sử undo) chỉ cất giữ và trả lại, không đọc hay sửa được nội dung. Trong Java: memento là class lồng với field và constructor `private`, chỉ originator truy cập; nên bất biến và chép collection khi chụp. Nhờ vậy originator không phải mở setter cho mọi field. Bị trừ điểm: để controller tự đọc getter và gọi setter để "sao lưu".
:::

:::interview "Undo/redo cho trình soạn thảo cấu hình: Memento hay Command? Bộ nhớ ra sao?"
Memento lưu toàn bộ trạng thái mỗi bước: đơn giản, đúng với mọi loại thao tác (kể cả dán cả khối), nhưng tốn bộ nhớ theo kích thước trạng thái × số bước. Command lưu thao tác và lệnh ngược: tiết kiệm bộ nhớ, có kiểm toán, nhưng phải viết lệnh ngược cho từng loại. Thực tế: giới hạn số bước, xoá redo khi có sửa mới; trạng thái lớn thì chụp định kỳ kết hợp Command. Với object bất biến, chính phiên bản cũ là memento.
:::

## Key takeaways

- Memento: originator tự chụp và tự khôi phục trạng thái; caretaker chỉ cất giữ, không đọc được nội dung.
- Memento kín giúp originator không phải mở setter cho mọi field.
- Bản chụp phải chép collection mutable; phần tử nên bất biến.
- Giới hạn lịch sử undo và xoá redo khi có thay đổi mới.
- Memento tốn bộ nhớ nhưng đúng với mọi loại thao tác; Command tiết kiệm bộ nhớ nhưng cần lệnh ngược.
