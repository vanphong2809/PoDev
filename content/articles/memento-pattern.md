---
id: art-memento-pattern
slug: memento-pattern
title: "Memento pattern: lưu và khôi phục trạng thái mà không phá đóng gói"
summary: "Triển khai Undo/Redo và lưu lịch sử phiên bản bằng Memento trong Java 21 / Spring: đóng gói bản chụp với nested class, tránh bẫy shallow copy và OOM, so sánh với Command và biết khi nào chỉ cần record bất biến."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 21
tags: [memento, behavioral, undo, redo, snapshot, encapsulation, record]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-54, q-design-pattern-55]
relatedArticles: [command-pattern, prototype-pattern, state-pattern, mediator-pattern]
---

Khi làm màn hình soạn thảo chiến dịch khuyến mãi hoặc cấu hình workflow nhiều bước, yêu cầu tưởng đơn giản như "cho phép Undo/Redo 30 bước" hoặc "thử dán cả khối cấu hình mới, sai thì rollback nguyên trạng" rất dễ kéo bạn vào hai lựa chọn dở: hoặc mở toang toàn bộ setter để controller tự sao lưu vào `Map`, hoặc ngồi viết tay hàng chục lớp lệnh ngược (Command) cho từng thao tác. **Memento** giải quyết đúng điểm đau này bằng cách để chính object tự chụp một bản ghi kín và tự khôi phục từ nó. Bài này đi thẳng vào cách cài Memento an toàn bộ nhớ trong Java 21, lưu lịch sử phiên bản xuống PostgreSQL, so sánh với Command và chỉ rõ khi nào Java `record` bất biến làm Memento thừa luôn.

*(Đã biết ba vai trò Originator/Memento/Caretaker? Bạn có thể nhảy thẳng xuống Mục 2 để xem cách chống shallow copy với Java nestmates và Mục 3 để xem thiết kế bảng lịch sử phiên bản trong PostgreSQL.)*

## 1. Bài toán thực tế và bản chất của Memento

### 1.1 Nỗi đau trong codebase: phanh phui mọi setter chỉ để sao lưu

Trong trang quản trị **ShopNow**, một `Campaign` (chiến dịch khuyến mãi) gồm tên, danh sách điều kiện áp dụng, phần thưởng, ngân sách và ngày hết hạn. Khi đội vận hành cần chức năng Undo/Redo cho 18 loại thao tác chỉnh sửa (kể cả sắp xếp lại điều kiện hoặc dán nguyên một cấu hình JSON từ chiến dịch cũ), cách làm vội thường trông như thế này:

```java
// TRƯỚC KHI DÙNG MEMENTO: Controller tự đọc và ghi đè mọi field của Campaign
class CampaignEditorController {
    private final Deque<Map<String, Object>> history = new ArrayDeque<>();

    void backup(Campaign c) {
        history.push(Map.of(
            "name", c.getName(),
            "conditions", c.getConditions(), // Bẫy 1: lưu chung tham chiếu List mutable!
            "budget", c.getBudget(),
            "validTo", c.getValidTo()
            // Bẫy 2: tháng sau Campaign thêm field reward -> quên cập nhật ở đây!
        ));
    }

    void undo(Campaign c) {
        Map<String, Object> old = history.pop();
        c.setName((String) old.get("name"));
        c.setConditions((List<Condition>) old.get("conditions"));
        c.setBudget((Long) old.get("budget")); // Bẫy 3: lộ setter vượt qua kiểm tra nghiệp vụ
    }
}
```

Cách viết trên phá hỏng thiết kế theo ba hướng cùng lúc:

- **Phá vỡ đóng gói:** `Campaign` buộc phải mở setter public cho mọi field, kể cả những field lẽ ra chỉ được thay đổi qua method nghiệp vụ có kiểm tra điều kiện (`changeBudget` phải lớn hơn 0).
- **Coupling ngầm vào cấu trúc nội bộ:** bất cứ khi nào `Campaign` thêm hoặc đổi tên field, code sao lưu bên ngoài rất dễ bị sót mà compiler không hề báo lỗi.
- **Lệnh ngược quá phức tạp nếu chuyển sang Command thuần:** viết lệnh ngược cho "tăng ngân sách từ 50 lên 80 triệu" thì dễ, nhưng viết lệnh ngược chính xác cho thao tác "dán đè 12 điều kiện và 3 phần thưởng cùng lúc" lại vừa dài vừa dễ sai biên.

### 1.2 Bản chất và mô hình tư duy

**Memento** là pattern tách bạch ba vai trò để lưu và khôi phục trạng thái mà **không làm lộ cấu trúc bên trong**:

- **Originator (`Campaign`):** object đang giữ trạng thái, tự biết cách chụp (`save()`) và tự khôi phục (`restore(snapshot)`).
- **Memento (`Campaign.Snapshot`):** "phong bì dán kín" chứa trạng thái tại một thời điểm, bất biến với bên ngoài.
- **Caretaker (`UndoHistory`):** nơi cất giữ các phong bì theo ngăn xếp Undo/Redo và đưa trả lại khi cần, nhưng **không đọc hay sửa được nội dung bên trong** (**narrow interface** — bên ngoài chỉ thấy kiểu object chứ không thấy field hay getter).

```text
  Campaign (Originator) -- save() -----> Snapshot (kín) -> UndoHistory
  Campaign (Originator) <- restore() --- Snapshot (kín) <- (Caretaker)
                                               ^
                 Caretaker chỉ giữ và trả, không đọc/sửa được field
```

Trong Java, bạn đạt được hai mặt truy cập này rất tự nhiên bằng **nested class** (`static final class Snapshot` nằm trong `Campaign` với toàn bộ field và constructor là `private`). Kể từ Java 11, JVM quản lý lớp ngoài và lớp lồng như các *nestmates*, nên `Campaign` đọc trực tiếp được mọi field `private` của `Snapshot` mà không cần synthetic accessor, trong khi bất kỳ class nào bên ngoài `Campaign` đều hoàn toàn bị khoá quyền đọc/ghi.

## 2. Đóng gói bản chụp trạng thái và Undo/Redo bằng Java 21

### 2.1 Cơ chế ngăn xếp Undo/Redo và nhánh tương lai

Sơ đồ dưới đây mô tả trọn vòng đời một thao tác sửa ngân sách rồi hoàn tác (`undo`) và làm lại (`redo`):

```flow
title: Luồng Undo và Redo bằng Memento kín
actors: Editor, UndoHistory, Campaign
Editor -> Campaign: save() trước khi sửa | Chụp trạng thái 50 triệu.
Campaign --> Editor: Snapshot #1 (kín)
Editor -> UndoHistory: push(Snapshot #1) | Caretaker cất giữ, xoá redo stack.
Editor -> Campaign: changeBudget(80_000_000)
Editor -> UndoHistory: undo(campaign)
UndoHistory -> Campaign: save() đưa vào redo | Lưu trạng thái 80 triệu để redo.
UndoHistory -> Campaign: restore(Snapshot #1) | Chỉ Campaign mở được phong bì.
Campaign --> Editor: ngân sách quay về 50 triệu
Editor -> UndoHistory: redo(campaign) | Lấy bản 80 triệu từ redo stack và khôi phục.
```

Một chi tiết cực hay bị quên khi cài Undo/Redo: **ngay khi người dùng thực hiện một thay đổi mới sau khi vừa Undo, toàn bộ `redo` stack phải bị xoá sạch**, vì nhánh lịch sử "tương lai" cũ không còn liên tục với trạng thái mới nữa.

### 2.2 Cài đặt `Campaign` + `UndoHistory` an toàn bộ nhớ

Điểm sống còn nhất khi viết Memento là **bản chụp phải độc lập hoàn toàn với object sống**:

- Mọi collection mutable (như `List<Condition>`) **bắt buộc phải chép phòng thủ** (`List.copyOf` khi chụp và `new ArrayList<>` khi khôi phục).
- Các phần tử bên trong (`Condition`, `Reward`) nên thiết kế là Java `record` bất biến. Nhờ đó ta tận dụng được **structural sharing** (chia sẻ cấu trúc): 50 bản chụp liên tiếp dùng chung tham chiếu tới tất cả `Condition` không thay đổi, chỉ cấp phát bộ nhớ mới cho phần vừa sửa, giúp giảm mạnh áp lực lên heap.

```java
public record Condition(String expression) {}
public record Reward(String type, long value) {}
public class Campaign {
    private String name;
    private List<Condition> conditions = new ArrayList<>();
    private Reward reward;
    private long budget;
    private LocalDate validTo;

    public static final class Snapshot {
        private final String name;
        private final List<Condition> conditions;
        private final Reward reward;
        private final long budget;
        private final LocalDate validTo;

        private Snapshot(Campaign c) {
            this.name = c.name;
            this.conditions = List.copyOf(c.conditions); // chép danh sách
            this.reward = c.reward;
            this.budget = c.budget;
            this.validTo = c.validTo;
        }
    }

    public Snapshot save() { return new Snapshot(this); }

    public void restore(Snapshot s) {
        this.name = s.name;
        this.conditions = new ArrayList<>(s.conditions);
        this.reward = s.reward;
        this.budget = s.budget;
        this.validTo = s.validTo;
    }

    public void changeBudget(long newBudget) {
        if (newBudget <= 0) throw new IllegalArgumentException("Ngân sách > 0");
        this.budget = newBudget;
    }
}
```

Caretaker (`UndoHistory`) giữ hai ngăn xếp `Deque` và **bắt buộc đặt trần số bước (`MAX_STEPS`)** để tránh rò rỉ bộ nhớ trên phiên chỉnh sửa kéo dài:

```java
public class UndoHistory {
    private static final int MAX_STEPS = 50;
    private final Deque<Campaign.Snapshot> undo = new ArrayDeque<>();
    private final Deque<Campaign.Snapshot> redo = new ArrayDeque<>();

    public void beforeChange(Campaign campaign) {
        undo.push(campaign.save());
        if (undo.size() > MAX_STEPS) {
            undo.removeLast(); // loại bỏ bản chụp cũ nhất
        }
        redo.clear();          // sửa mới làm nhánh redo cũ vô hiệu
    }

    public boolean undo(Campaign campaign) {
        if (undo.isEmpty()) {
            return false;
        }
        redo.push(campaign.save());
        campaign.restore(undo.pop());
        return true;
    }

    public boolean redo(Campaign campaign) {
        if (redo.isEmpty()) {
            return false;
        }
        undo.push(campaign.save());
        campaign.restore(redo.pop());
        return true;
    }
}
```

**Góc nhìn Java 21:** Nếu bản thân đối tượng nghiệp vụ của bạn đã được thiết kế **bất biến hoàn toàn bằng Java `record`** (ví dụ một `record PricingConfig(long cap, List<Condition> rules)` nhỏ gọn có `List.copyOf` trong compact constructor), bạn **không cần viết thêm class `Snapshot` hay `save()/restore()` nữa**. Chính bản thể `PricingConfig` cũ đã là một Memento hoàn hảo — Caretaker chỉ việc đẩy thẳng tham chiếu cũ vào `Deque<PricingConfig>`.

### 2.3 Unit test kiểm chứng chống shallow copy và hành vi Redo

Hai bài test bắt buộc cho bất kỳ cài đặt Memento nào: khẳng định bản chụp **không bị biến đổi theo object gốc** (chống shallow copy) và nhánh `redo` bị xoá sau một thay đổi mới:

```java
class CampaignSnapshotTest {
    @Test
    void snapshotRemainsIsolatedWhenLiveConditionsChange() {
        Campaign c = sampleCampaign(50_000_000L, List.of(new Condition("tier == 'VIP'")));
        Campaign.Snapshot snap = c.save();

        c.addCondition(new Condition("total >= 500000")); // sửa list sau khi chụp
        c.changeBudget(80_000_000L);

        c.restore(snap);
        assertThat(c.budget()).isEqualTo(50_000_000L);
        assertThat(c.conditions()).containsExactly(new Condition("tier == 'VIP'"));
    }

    @Test
    void newChangeAfterUndoClearsRedoStack() {
        UndoHistory history = new UndoHistory();
        Campaign c = sampleCampaign(50_000_000L, List.of());

        history.beforeChange(c);
        c.changeBudget(80_000_000L);
        history.undo(c);

        history.beforeChange(c);
        c.changeBudget(60_000_000L);

        assertThat(history.redo(c)).isFalse();
    }
}
```

## 3. Điểm khôi phục trước thao tác rủi ro và lưu phiên bản trong PostgreSQL

Memento không chỉ phục vụ nút Ctrl+Z trên giao diện. Trong backend, nó còn hữu dụng ở hai bài toán rất thực tế: **tự rollback trạng thái trong bộ nhớ** trước một thao tác biến đổi phức tạp, và **lưu lịch sử phiên bản cấu hình** xuống database để kiểm toán.

### 3.1 Tự khôi phục khi áp cấu hình lỗi

Khi người vận hành dán nguyên một khối cấu hình chứa 12 điều kiện và 3 phần thưởng vào `Campaign`, bạn không thể kiểm tra từng mảnh lẻ tẻ mà phải áp cả khối rồi chạy bộ `Validator` tổng thể. Chụp một `Snapshot` trước khi áp giúp khôi phục nguyên vẹn trong một dòng nếu validation thất bại:

```flow
title: Áp cấu hình dán vào: không hợp lệ thì tự khôi phục
actors: CampaignService, Campaign, Validator
CampaignService -> Campaign: save() | Tạo điểm khôi phục trong bộ nhớ.
Campaign --> CampaignService: Snapshot
CampaignService -> Campaign: applyPastedConfig(block) | Thay đồng loạt nhiều điều kiện và phần thưởng.
CampaignService -> Validator: validate(campaign)
Validator -x CampaignService: lỗi tổng mức giảm vượt 100%
CampaignService -> Campaign: restore(Snapshot) | Quay về nguyên trạng không cần lệnh ngược.
```

### 3.2 Lưu bền bản chụp trong PostgreSQL và liên hệ với Event Sourcing

Khi đội vận hành muốn xem lại "tuần trước ai đã sửa chiến dịch này và quay về phiên bản 3", bản chụp cần được lưu bền xuống database:

```sql
CREATE TABLE campaign_versions (
    campaign_id  bigint      NOT NULL,
    version      int         NOT NULL,
    format       int         NOT NULL DEFAULT 1, -- quản lý schema evolution của JSON
    snapshot     jsonb       NOT NULL,
    changed_by   text        NOT NULL,
    changed_at   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (campaign_id, version)
);
```

```java
@Transactional
public void saveVersion(Campaign campaign, String actor) {
    int next = versions.maxVersion(campaign.id()) + 1;
    // Khoá chính (campaign_id, version) chặn 2 người cùng ghi đè một version
    versions.insert(campaign.id(), next, Campaign.SNAPSHOT_FORMAT, campaign.toSnapshotJson(), actor);
    campaigns.update(campaign);
}

@Transactional
public Campaign restoreVersion(long campaignId, int targetVersion, String actor) {
    CampaignVersion old = versions.find(campaignId, targetVersion);
    Campaign campaign = campaigns.load(campaignId);
    campaign.restoreFromSnapshotJson(old.format(), old.snapshot());
    saveVersion(campaign, actor); // khôi phục = tạo version mới, không xoá lịch sử cũ
    return campaign;
}
```

Ba nguyên tắc khi biến Memento thành lịch sử lưu bền:

1. **Giữ việc chuyển đổi JSON bên trong `Campaign`:** Jackson cần đọc dữ liệu để tuần tự hoá, nhưng hãy gom `toSnapshotJson()` và `restoreFromSnapshotJson(format, json)` vào bên trong `Campaign` để phần còn lại của hệ thống không phụ thuộc cấu trúc JSON.
2. **Lưu kèm `format` version để tiến hoá schema:** bản chụp lưu cách đây 3 tháng phải vẫn khôi phục được khi `Campaign` hôm nay đã thêm field mới.
3. **Khôi phục là tạo phiên bản mới (append-only):** quay về version 3 sẽ sinh ra version 6 có nội dung giống version 3, tuyệt đối không xoá version 4 và 5 để bảo toàn lịch sử kiểm toán.

Nhiều kỹ sư hay nhầm Memento lưu bền với **Event Sourcing**. Khác biệt nằm ở dữ liệu gốc: Memento lưu **trạng thái đầy đủ** tại các mốc thời gian, còn Event Sourcing lưu **chuỗi sự kiện đã xảy ra** và dựng lại trạng thái bằng cách phát lại (replay). Trong thực tế, Event Sourcing thường mượn chính kỹ thuật Snapshot của Memento (chụp định kỳ mỗi N sự kiện) để tăng tốc quá trình tải lại aggregate thay vì phát lại hàng chục nghìn sự kiện từ đầu.

## 4. Bẫy thường gặp và over-engineering

### 4.1 Bản chụp nông (Shallow Copy)

- **Triệu chứng:** Bấm Undo nhưng danh sách điều kiện vẫn giữ nguyên giá trị mới sửa; bản chụp "tự biến đổi" theo object hiện tại.
- **Nguyên nhân:** `Snapshot` gán thẳng `this.conditions = c.conditions`, giữ cùng tham chiếu tới `ArrayList` mutable của `Campaign`.
- **Cách phát hiện:** Viết test sửa list của originator sau khi gọi `save()`, rồi `restore()` và kiểm tra kích thước list (như Mục 2.3).
- **Cách sửa:** Luôn chép phòng thủ collection khi chụp (`List.copyOf`) và khi khôi phục (`new ArrayList<>`); phần tử bên trong ưu tiên là `record` bất biến (xem thêm [Prototype pattern](prototype-pattern)).

### 4.2 Lịch sử không giới hạn hoặc để trong bean singleton

- **Triệu chứng:** Heap tăng tuyến tính theo thời gian vận hành và dẫn tới `OutOfMemoryError`, hoặc người quản trị A bấm Undo lại khôi phục nhầm chiến dịch của người quản trị B.
- **Nguyên nhân:** Đẩy bản chụp vào stack mà không giới hạn `MAX_STEPS`, hoặc nhét `UndoHistory` vào một `@Service` singleton dùng chung giữa các phiên.
- **Cách phát hiện:** Heap dump thấy hàng chục nghìn object `Snapshot` không được GC thu hồi; review thấy `UndoHistory` gắn annotation `@Component` mặc định.
- **Cách sửa:** Đặt trần số bước (ví dụ 50 bước) hoặc giới hạn theo dung lượng bộ nhớ; giữ lịch sử theo phiên làm việc (hoặc ở phía client/Redis có TTL), không giữ trong bean singleton.

### 4.3 Memento lộ nội dung thành DTO đọc/ghi công khai

- **Triệu chứng:** Controller bắt đầu gọi `snapshot.getBudget()` để hiển thị dòng "Ngân sách trước khi sửa", lâu dần code ngoài phụ thuộc chặt vào cấu trúc nội bộ của `Snapshot`.
- **Nguyên nhân:** Tạo `Snapshot` thành một class độc lập có đầy đủ getter public thay vì đóng kín.
- **Cách phát hiện:** Grep các lời gọi getter trên `Snapshot` nằm ngoài class originator.
- **Cách sửa:** Để field và constructor của `Snapshot` là `private` bên trong originator. Nếu UI cần hiện nhãn lịch sử ("Đổi ngân sách lúc 14:05"), chỉ phơi đúng siêu dữ liệu hiển thị (ví dụ `createdAt`, `summary`) qua một interface hẹp, tuyệt đối không phơi state bên trong.

### 4.4 Cố "Undo" dữ liệu đã xuất bản và tác động tới khách hàng

- **Triệu chứng:** Chiến dịch khuyến mãi đã bật live, hàng trăm khách đã áp mã và đặt hàng, nhân viên bấm Undo mong hệ thống quay lại như chưa từng bật.
- **Nguyên nhân:** Nhầm lẫn giữa khôi phục trạng thái bản nháp trong bộ nhớ với việc đảo ngược tác dụng phụ đã phát sinh trên production.
- **Cách phát hiện:** Yêu cầu thiết kế gộp chung nút Undo của trình soạn thảo với thao tác chỉnh sửa chiến dịch đang chạy.
- **Cách sửa:** Giới hạn Undo/Redo chỉ áp dụng trên **bản nháp (draft)**. Khi chiến dịch đã kích hoạt, mọi điều chỉnh là một phiên bản mới có kiểm toán rõ ràng (Mục 3.2) hoặc dùng tác vụ bù trừ (compensating action).

:::pitfall Cẩn thận chi phí bộ nhớ với object đồ sộ
Nếu một đối tượng cấu hình nặng 5 MB mà bạn lưu 50 bản chụp không chia sẻ cấu trúc (deep clone hoàn toàn), chỉ 100 người dùng đồng thời đã ngốn 25 GB heap (số liệu minh hoạ: $100 \times 50 \times 5\text{ MB}$). Luôn ước lượng `kích thước state × số bước × số phiên đồng thời` trước khi chọn Memento.
:::

## 5. Trade-off và khi nào không dùng

Khi làm Undo/Redo, Memento và Command có đường cong chi phí hoàn toàn ngược nhau. Trong các hệ thống cấu hình lớn, hai pattern này thường được **kết hợp** với nhau:

| Tiêu chí | Memento (chụp trạng thái) | Command (lệnh + lệnh ngược) | Kết hợp (Snapshot định kỳ + Command) |
|---|---|---|---|
| **Dữ liệu lưu mỗi bước** | Toàn bộ trạng thái (hoặc phần chia sẻ bất biến) | Chỉ thao tác và tham số đảo ngược | Chụp định kỳ mỗi $K$ bước + Command ở giữa |
| **Chi phí bộ nhớ** | Lớn: kích thước state × số bước | Nhỏ: tỉ lệ theo kích thước thao tác | Trung bình, kiểm soát tốt |
| **Công viết code đảo ngược** | Không cần | Phải viết `undo()` cho từng loại thao tác | Cần `undo()` hoặc replay từ snapshot gần nhất |
| **Thao tác phức tạp (dán khối)** | Rất dễ, chính xác tuyệt đối | Khó viết và dễ sai biên | Dễ (ép chụp snapshot ngay trước thao tác lớn) |
| **Kiểm toán "ai làm gì"** | Kém (chỉ thấy hai ảnh trước/sau) | Tốt (mỗi command là một bản ghi hành động) | Tốt |

**Khi nào KHÔNG nên dùng Memento cổ điển:**

- **Trạng thái quá lớn** (ví dụ catalog sản phẩm vài trăm MB, mỗi lần chỉ đổi giá 1 SKU): lưu bản chụp mỗi bước gây tràn bộ nhớ; hãy dùng [Command pattern](command-pattern) lưu phần chênh lệch (delta).
- **Object đã là Java `record` bất biến nhỏ gọn:** chính tham chiếu object trước khi tạo bản mới đã là memento — giữ tham chiếu cũ trong `Deque` là đủ, không cần tạo thêm class `Snapshot`.
- **Chỉ cần khôi phục đơn giản trong DB transaction:** một `@Transactional` rollback của database đã giải quyết bài toán khôi phục dữ liệu khi lỗi; đừng tự chụp Memento trong bộ nhớ cho những gì DB lo sẵn.

Cây quyết định nhanh cho bài toán khôi phục trạng thái:

```text
Object đã là Java record bất biến cỡ nhỏ?
  -> Giữ thẳng tham chiếu cũ trong Deque, không cần class Snapshot

State vừa phải (vài chục KB), nhiều loại thao tác phức tạp?
  -> Memento (nested Snapshot kín + giới hạn MAX_STEPS)

State rất lớn (nhiều MB), ít loại thao tác, cần audit log từng lệnh?
  -> Command (lưu thao tác + lệnh ngược)

State vừa lớn vừa có nhiều thao tác phức tạp / Event Sourcing?
  -> Chụp Snapshot định kỳ (mỗi ~20 bước) + lưu Command/Event ở giữa
```

## 6. Checklist khi Review PR

Trước khi approve một PR có chức năng chụp trạng thái, Undo/Redo hoặc quản lý phiên bản, kiểm tra nhanh 5 mục sau:

- **Memento có thật sự kín không?** Field và constructor của `Snapshot` có để `private` trong lớp lồng không, hay đang mở getter/setter public cho bên ngoài tuỳ ý đọc?
- **Có bẫy shallow copy ở các collection/object mutable không?** Mọi `List`, `Map`, `Set` bên trong bản chụp đã được chép bằng `copyOf` / constructor copy ở cả lúc `save()` lẫn `restore()` chưa?
- **Lịch sử Undo có giới hạn kích thước và đúng phạm vi phiên không?** Đã có `MAX_STEPS` (hoặc giới hạn dung lượng) chưa, và `UndoHistory` có chắc chắn không nằm trong bean singleton dùng chung không?
- **Có xoá `redo` stack khi phát sinh thay đổi mới không?** Đây là bug UI/logic rất hay sót khi viết tay `UndoHistory`.
- **Nếu lưu bền xuống DB, đã có `format` version và cơ chế chống ghi đè đồng thời chưa?** Kiểm tra khoá chính `(entity_id, version)` hoặc `@Version`, và đảm bảo thao tác khôi phục tạo phiên bản mới thay vì xoá lịch sử cũ.

## 7. Góc phỏng vấn

Phỏng vấn ít khi hỏi riêng định nghĩa Memento, mà thường đặt tình huống thực tế về **thiết kế Undo/Redo**, **bảo vệ đóng gói trong Java** và **tối ưu bộ nhớ**.

:::interview "Memento pattern là gì? Làm sao lưu và khôi phục trạng thái trong Java mà không phá vỡ đóng gói?"
**Trả lời mẫu:**
Memento tách bài toán khôi phục trạng thái thành ba vai trò: **Originator** (`Campaign`) tự chụp trạng thái thành một **Memento** (`Snapshot`) và tự khôi phục từ nó; còn **Caretaker** (`UndoHistory`) chỉ cất giữ và trả lại bản chụp mà không đọc hay sửa được nội dung bên trong.

Trong Java, cách giữ đóng gói sạch nhất là viết `Snapshot` thành `public static final class` lồng bên trong `Campaign`, với toàn bộ field và constructor đều `private`. Nhờ cơ chế nestmates của Java (từ Java 11), `Campaign` truy cập trực tiếp được các field của `Snapshot` để lưu và khôi phục, còn mọi class bên ngoài chỉ thấy kiểu `Snapshot` mà không đọc được gì. Originator không cần mở setter public cho từng field, và vẫn phải chép phòng thủ mọi collection mutable (`List.copyOf`).

**Follow-up hay gặp:**
- *"Vì sao phải xoá redo stack ngay khi người dùng thực hiện một thay đổi mới sau khi Undo?"* → Vì lịch sử đã rẽ sang một nhánh mới; giữ lại nhánh redo cũ sẽ cho phép người dùng nhảy sang một trạng thái tương lai mâu thuẫn với chỉnh sửa vừa tạo.
- *"Nếu dùng Java `record` bất biến thì Memento thay đổi ra sao?"* → Nếu toàn bộ state là `record` bất biến cỡ nhỏ (và collection bên trong đã `List.copyOf`), chính instance cũ là một memento tự nhiên; chỉ cần đẩy thẳng tham chiếu cũ vào `UndoHistory` mà không cần thêm class `Snapshot`.

**Bị trừ điểm:** đề xuất để controller gọi toàn bộ getter nhét vào `Map` rồi gọi setter để khôi phục; hoặc quên chép phòng thủ collection mutable bên trong snapshot.
:::

:::interview "Thiết kế Undo/Redo cho trình soạn thảo cấu hình khuyến mãi: chọn Memento hay Command? Xử lý bài toán bộ nhớ thế nào?"
**Trả lời mẫu:**
Cần cân đối giữa kích thước trạng thái và độ đa dạng của thao tác:
- **Memento** lưu toàn bộ bản chụp mỗi bước: đơn giản, xử lý gọn cả những thao tác phức tạp như dán cả khối JSON hay sắp xếp lại danh sách, nhưng bộ nhớ tăng theo `kích thước trạng thái × số bước`. Nếu một chiến dịch nặng khoảng 40 KB và giới hạn 50 bước, mỗi phiên chỉ tốn ~2 MB — hoàn toàn hợp lý.
- **Command** lưu thao tác và lệnh ngược: tiết kiệm bộ nhớ hơn nhiều và có sẵn lịch sử kiểm toán "ai đổi gì", nhưng bắt buộc viết và bảo trì `undo()` chính xác cho từng loại thao tác.

Với cấu hình rất lớn (hàng MB), giải pháp thực tế là **kết hợp**: chụp Memento định kỳ (ví dụ mỗi 20 bước hoặc trước thao tác dán khối) và lưu Command ở các bước xen giữa.

**Follow-up hay gặp:**
- *"Structural sharing giúp giảm bộ nhớ của Memento thế nào?"* → Khi các phần tử con (như `Condition`, `Reward`) được thiết kế bất biến (`record`), 50 bản chụp kế tiếp sẽ dùng chung tham chiếu tới tất cả phần tử không thay đổi và chỉ cấp phát bộ nhớ mới cho phần vừa bị sửa.
- *"Event Sourcing sử dụng Snapshot với mục đích gì, có giống Memento không?"* → Trong Event Sourcing, nguồn chân lý vẫn là chuỗi sự kiện; Snapshot (về bản chất là Memento lưu bền) chỉ là lớp tối ưu để tải trạng thái từ mốc gần nhất rồi phát lại vài sự kiện mới thay vì replay toàn bộ từ đầu.

**Bị trừ điểm:** để ngăn xếp undo tăng vô hạn trong bộ nhớ; quên phân biệt undo bản nháp với việc sửa chiến dịch đang chạy live trên production.
:::

## Key takeaways

- Memento để Originator tự chụp và tự khôi phục trạng thái; Caretaker chỉ cất giữ bản chụp kín mà không đọc hay sửa được bên trong.
- Trong Java, đặt `Snapshot` làm lớp lồng có constructor và field `private` giúp bảo toàn đóng gói mà không phải mở setter cho mọi field.
- Luôn chép phòng thủ collection mutable khi chụp và khôi phục; thiết kế phần tử con bất biến (`record`) để tận dụng structural sharing giảm RAM.
- Luôn giới hạn số bước Undo, xoá Redo stack khi có thay đổi mới, và không bao giờ lưu lịch sử phiên trong Spring bean singleton.
- Chọn Memento khi trạng thái vừa phải và nhiều thao tác phức tạp; chọn Command hoặc kết hợp chụp định kỳ khi trạng thái rất lớn và cần audit log.
- Với bản chụp lưu bền xuống database, cần đánh `format` version cho JSON và coi mỗi lần khôi phục là một phiên bản mới để không mất dấu kiểm toán.
