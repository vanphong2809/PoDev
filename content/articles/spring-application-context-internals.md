---
id: art-spring-application-context-internals
slug: spring-application-context-internals
title: "Bên trong ApplicationContext: BeanDefinition, post-processor, refresh() và phụ thuộc vòng"
summary: "Mổ xẻ ApplicationContext.refresh(): pha bản vẽ BeanDefinition/BFPP vs pha sản xuất BPP, vì sao tạo bean sớm làm mất @Transactional, cache ba tầng giải phụ thuộc vòng, viết BPP an toàn và chẩn đoán startup production."
topic: spring
subtopic: "IoC/DI"
level: advanced
readTimeMin: 22
tags: [application-context, bean-definition, bean-post-processor, bean-factory-post-processor, circular-dependency, spring-internals]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-41, q-spring-42]
relatedArticles: [spring-ioc-di, spring-bean-scope-lifecycle, spring-aop-proxy, spring-boot-autoconfiguration, spring-batch, spring-boot-3-migration]
---

Bốn lỗi sau trông như chẳng liên quan gì nhau: `@Transactional` bỗng ngừng chạy trên một bean sau khi thêm thư viện nội bộ, `@Value` trả về nguyên chuỗi `${...}`, log khởi động có dòng INFO *"is not eligible for getting processed by all BeanPostProcessors"*, và ứng dụng vỡ startup vì vòng phụ thuộc khi nâng lên Spring Boot 2.6+. Thực tế, cả bốn đều bắt nguồn từ một gốc duy nhất: **thứ tự thực thi của `ApplicationContext.refresh()`**. Bài này mở hộp đen container để bạn chẩn đoán chính xác lỗi khởi động, giải thích cơ chế cache ba tầng và tự viết post-processor không làm gãy proxy của các bean khác.

*(Đã nắm tổng quan vòng đời bean? Bạn có thể lướt nhanh Mục 1 và tập trung vào Mục 2–4 để xem 10 bước `refresh()`, bẫy tạo bean sớm, cache ba tầng, test với `ApplicationContextRunner` và chẩn đoán startup production.)*

## 1. Tổng quan: bài toán và bản chất của `ApplicationContext`

### 1.1 Vấn đề thực tế khi viết thư viện dùng chung

Đội nền tảng của **ShopNow** xây một starter dùng chung cho 30 microservice với hai tính năng: annotation `@AuditedAction` tự ghi audit log quanh method service, và tự động đăng ký động danh sách bean `PaymentGateway` từ cấu hình `shopnow.payment.gateways.*` (mỗi service có số cổng khác nhau).

Phiên bản đầu tiên gây ra chuỗi sự cố trên staging và production:

- `@AuditedAction` không hề kích hoạt trên một số service đã bọc proxy.
- Nghiêm trọng hơn, chỉ cần thêm thư viện mới, `@Transactional` trên `OrderRepositoryAdapter` ở một service bất ngờ mất tác dụng — mỗi câu SQL chạy một transaction rời rạc, để lại dữ liệu đơn hàng nửa vời khi có lỗi giữa chừng.
- Một service khác vừa nâng từ Spring Boot 2.5 lên 2.6+ lập tức không khởi động được vì vòng phụ thuộc ẩn giữa `OrderService` và `PaymentService`.

Tất cả bắt nguồn từ việc kéo bean nghiệp vụ lên khởi tạo sai pha trong quá trình khởi động container.

### 1.2 `ApplicationContext` là gì và mô hình hai pha

**`ApplicationContext`** là IoC container hoàn chỉnh của Spring: nó bọc **`BeanFactory`** (nhân cốt lõi lưu trữ và tạo bean, mặc định là `DefaultListableBeanFactory`) đồng thời bổ sung quản lý sự kiện, `Environment`, i18n và chuỗi vòng đời. Gần như toàn bộ quá trình dựng container chạy trong đúng một method: **`AbstractApplicationContext.refresh()`**.

Để không bao giờ lạc trong hàng trăm class nội bộ của Spring, hãy giữ vững **mô hình tư duy hai pha tách bạch**:

```text
  @Configuration / @ComponentScan / AutoConfiguration
                         |
                         v
  +----------------------------------------------------+
  | PHA 1 - BẢN VẼ (chưa có bean nghiệp vụ nào)        |
  |  1. Đăng ký BeanDefinition vào registry            |
  |  2. BeanFactoryPostProcessor (BFPP) sửa bản vẽ     |
  +----------------------------------------------------+
                         |
                         v
  +----------------------------------------------------+
  | PHA 2 - SẢN XUẤT (tạo bean qua dây chuyền BPP)     |
  |  3. Khởi tạo & xếp thứ tự BeanPostProcessor (BPP)  |
  |  4. Tạo singleton -> đi qua mọi BPP (bọc proxy)    |
  |  5. SmartLifecycle start (mở cổng Tomcat), events  |
  +----------------------------------------------------+
```

Mọi lỗi khởi động khó hiểu nhất trong Spring đều có chung một công thức: **một thứ lẽ ra thuộc Pha 2 (tạo bean nghiệp vụ) bị vô tình kéo lên làm ở Pha 1 hoặc ngay giữa bước 3**, khi các dây chuyền kiểm định (**`BeanPostProcessor`**) chưa kịp dựng xong. Hiểu cơ chế này giúp bạn đọc hiểu Spring Boot, Spring Data, Spring Security, chẩn đoán lỗi startup và viết extension an toàn.

## 2. Kiến trúc và cơ chế hoạt động

Bảng dưới gom các điểm mở rộng lõi và cờ cấu hình mặc định cần nắm trước khi đi sâu vào từng bước của `refresh()`:

| Thành phần / Thuộc tính | Vai trò / Mặc định | Thời điểm hoạt động |
|---|---|---|
| **`BeanDefinition`** | Bản vẽ mô tả bean (class, scope, lazy, factory method, phụ thuộc) | Pha 1 (lưu trong `BeanDefinitionRegistry`) |
| **`BeanDefinitionRegistryPostProcessor`** | Loại BFPP được **thêm mới** `BeanDefinition` (ví dụ `ConfigurationClassPostProcessor`) | Bước 4 của `refresh()` |
| **`BeanFactoryPostProcessor` (BFPP)** | Chỉnh sửa `BeanDefinition` trước khi tạo bean (ví dụ thay `${...}`) | Bước 4 của `refresh()` |
| **`BeanPostProcessor` (BPP)** | Can thiệp từng instance bean trước/sau init; có thể trả về **proxy** | Đăng ký ở bước 5, chạy ở bước 9 |
| `spring.main.allow-circular-references` | `false` (từ Spring Boot 2.6+) | Cấm vòng phụ thuộc kể cả với field injection |
| `spring.main.allow-bean-definition-overriding` | `false` (từ Spring Boot 2.1+) | Chặn hai `BeanDefinition` trùng tên âm thầm ghi đè |
| `spring.main.lazy-initialization` | `false` | Khởi tạo singleton eager ngay lúc startup |

### 2.1 Mười bước của `AbstractApplicationContext.refresh()`

Sau khi `SpringApplication.run()` chuẩn bị `Environment` và tạo `ApplicationContext` phù hợp (servlet hoặc reactive), `refresh()` chạy tuần tự 10 bước:

1. **`prepareRefresh()`:** thiết lập trạng thái, kiểm tra các property bắt buộc.
2. **`obtainFreshBeanFactory()`:** lấy `DefaultListableBeanFactory` — lúc này mới chỉ chứa class chính và vài processor hạ tầng.
3. **`prepareBeanFactory()`:** đăng ký bean lõi của container (`Environment`) và các BPP xử lý **Aware interface** (`ApplicationContextAware`, `BeanNameAware`).
4. **`invokeBeanFactoryPostProcessors()`:** trung tâm của Pha 1. `ConfigurationClassPostProcessor` chạy `@ComponentScan`, xử lý `@Configuration`, `@Import` và auto-configuration để đăng ký toàn bộ `BeanDefinition`; tiếp đó các BFPP khác như `PropertySourcesPlaceholderConfigurer` thay placeholder `${...}`.
5. **`registerBeanPostProcessors()`:** khởi tạo **instance** của toàn bộ BPP và xếp thứ tự: `PriorityOrdered` → `Ordered` → phần còn lại.
6. **`initMessageSource()`, `initApplicationEventMulticaster()`:** dựng hạ tầng i18n và phát sự kiện.
7. **`onRefresh()`:** Spring Boot tạo web server nhúng (Tomcat) nhưng chưa mở cổng nhận traffic.
8. **`registerListeners()`:** đăng ký các `ApplicationListener`.
9. **`finishBeanFactoryInitialization()`:** bước tốn thời gian nhất — khởi tạo toàn bộ singleton không `@Lazy`, đưa từng bean qua chuỗi BPP.
10. **`finishRefresh()`:** gọi `start()` trên các bean `SmartLifecycle` (Tomcat bắt đầu mở cổng nhận request), phát `ContextRefreshedEvent`. Tiếp sau đó Spring Boot chạy `ApplicationRunner` / `CommandLineRunner` và phát `ApplicationReadyEvent`.

### 2.2 Vòng đời tạo bean trong `doCreateBean()` và vị trí tạo proxy

Ở bước 9, mỗi singleton đi qua `AbstractAutowireCapableBeanFactory.doCreateBean()`:

```text
 1. Khởi tạo instance (constructor + constructor injection)
 2. [singleton] đăng ký factory sinh early reference vào cache tầng 3
 3. populateBean: tiêm field / setter (@Autowired, @Value)
 4. initializeBean:
    4a. Aware callbacks (BeanNameAware, BeanFactoryAware...)
    4b. BPP.postProcessBeforeInitialization  (@PostConstruct ở đây)
    4c. InitializingBean.afterPropertiesSet(), init-method
    4d. BPP.postProcessAfterInitialization   (tạo proxy AOP ở đây)
 5. Đưa instance CUỐI CÙNG (có thể là proxy) vào cache tầng 1
```

Proxy cho `@Transactional`, `@Cacheable` và `@Aspect` được tạo ở bước **4d** bởi `AnnotationAwareAspectJAutoProxyCreator` (lớp con của `AbstractAutoProxyCreator`). Điều này dẫn tới hai điểm phải nhớ:

- **`@PostConstruct` chạy ở 4b trước khi có proxy ở 4d** (xem [Bean scope và vòng đời](spring-bean-scope-lifecycle)).
- **BPP bạn tự viết có thể nhận vào một proxy chứ không phải bean gốc:** nếu gọi `bean.getClass().getMethods()` trên JDK dynamic proxy, bạn sẽ không thấy annotation trên class thật. Phải dùng `AopUtils.getTargetClass(bean)` hoặc `AopProxyUtils.ultimateTargetClass(bean)`.

### 2.3 Vì sao bean bị tạo quá sớm và mất `@Transactional`

Ở bước 5 (`registerBeanPostProcessors`), container phải tạo instance cho từng BPP, đồng nghĩa với việc khởi tạo luôn **mọi dependency trong constructor của BPP đó**. Sơ đồ dưới đây tái hiện chính xác sự cố mất transaction ở Mục 1.1:

```flow
title: BPP tiêm trực tiếp bean nghiệp vụ kéo cả cây JPA tạo sớm và mất proxy
actors: refresh(), AuditedActionBPP, OrderRepoAdapter, AutoProxyCreator
refresh() -> AuditedActionBPP: bước 5: khởi tạo BPP trước AutoProxyCreator | AutoProxyCreator chưa được đăng ký vào chuỗi BPP!
AuditedActionBPP -> OrderRepoAdapter: cần AuditRepository -> kéo theo JPA & OrderRepoAdapter | Bị ép tạo ngay ở bước 5.
OrderRepoAdapter -> OrderRepoAdapter: initializeBean() chạy không qua AutoProxyCreator
OrderRepoAdapter --> refresh(): lưu bản GỐC (không proxy) vào singletonObjects | Ghi log INFO "is not eligible for getting processed...".
refresh() -> AutoProxyCreator: bước 5 (sau đó): giờ mới đăng ký AutoProxyCreator
refresh() -> OrderRepoAdapter: bước 9: đã có sẵn trong cache, bỏ qua | OrderRepoAdapter vĩnh viễn không có @Transactional!
note refresh(): Cách đúng: BPP khai báo @Bean static và nhận dependency lười qua ObjectProvider
```

Với BFPP ở bước 4 còn nghiêm trọng hơn: nếu method `@Bean` trả về BFPP **không phải `static`**, container buộc phải tạo instance của class `@Configuration` chứa nó ngay ở bước 4, khi các BPP xử lý `@Value` và `@Autowired` chưa tồn tại — khiến `@Value("${...}")` trong class cấu hình đó trả về `null` hoặc nguyên chuỗi placeholder.

### 2.4 Cache ba tầng giải phụ thuộc vòng và giới hạn

Khi A cần B và B cần A (**circular dependency**), `DefaultSingletonBeanRegistry` giải vòng cho singleton dùng **field hoặc setter injection** bằng **cache ba tầng**:

| Tầng | Map nội bộ | Vai trò |
|---|---|---|
| Tầng 1 | `singletonObjects` | Singleton đã hoàn chỉnh sau bước 4d |
| Tầng 2 | `earlySingletonObjects` | **Early reference** (tham chiếu sớm) đã sinh ra cho bean đang tạo dở |
| Tầng 3 | `singletonFactories` | `ObjectFactory` tạo tham chiếu sớm, đi qua `getEarlyBeanReference` |

```flow
title: Cache ba tầng giải phụ thuộc vòng A -> B -> A với field injection
actors: Container, BeanA, BeanB, AutoProxyCreator
Container -> BeanA: 1. new BeanA() | Đã có object thô, chưa tiêm field.
Container -> Container: 2. tầng 3 += factory gọi getEarlyBeanReference(A)
Container -> BeanA: 3. populateBean() -> cần BeanB
Container -> BeanB: 4. new BeanB(), populateBean() -> cần BeanA
Container -> AutoProxyCreator: 5. gọi factory tầng 3 -> getEarlyBeanReference(A) | Nếu A có @Transactional, tạo proxy sớm ngay lúc này!
AutoProxyCreator --> Container: 6. trả proxy sớm của A -> đưa vào tầng 2
Container --> BeanB: 7. tiêm proxy sớm của A vào B -> B hoàn chỉnh vào tầng 1
Container --> BeanA: 8. tiêm B vào A -> A hoàn chỉnh vào tầng 1
note Container: Constructor injection (new A(b)) và prototype KHÔNG có instance sớm -> không giải được
```

Lý do Spring phải có **tầng 3 (`singletonFactories`)** thay vì đẩy thẳng object thô vào tầng 2 là vì **AOP proxy**: nếu A có `@Transactional`, B bắt buộc phải nhận **proxy của A**, không phải object thô. Nếu một BPP tự viết không hỗ trợ `getEarlyBeanReference` lại bọc A thêm lần nữa ở bước 4d, bean cuối cùng sẽ khác bản đã tiêm cho B và Spring ném ngay `BeanCurrentlyInCreationException` (*"has been injected into other beans in its raw version"*).

Vì vòng phụ thuộc là dấu hiệu thiết kế gắn chặt và dễ sinh lỗi proxy khó hiểu, từ **Spring Boot 2.6+** thuộc tính `spring.main.allow-circular-references` mặc định là `false`.

## 3. Triển khai thực tế và kiểm thử

### 3.1 `BeanPostProcessor` cho `@AuditedAction`: từ bản gây lỗi tới bản an toàn

Phiên bản đầu gây mất `@Transactional` vì tiêm trực tiếp `AuditRepository` và đọc annotation trên `bean.getClass()` (bị che nếu là JDK proxy):

```java
// TRƯỚC KHI SỬA: tạo AuditRepository sớm ở bước 5 và bỏ lỡ annotation trên JDK proxy
@Component
public class AuditedActionPostProcessor implements BeanPostProcessor {
    private final AuditRepository auditRepository;

    public AuditedActionPostProcessor(AuditRepository auditRepository) {
        this.auditRepository = auditRepository;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String name) {
        if (hasAuditedMethod(bean.getClass())) {
            return wrapWithAuditProxy(bean, auditRepository);
        }
        return bean;
    }
}
```

Phiên bản an toàn dùng `ObjectProvider<AuditWriter>` (chỉ khởi tạo `AuditWriter` ở lần gọi runtime đầu tiên), khai báo `@Bean static` và luôn soi class gốc qua `AopUtils.getTargetClass(bean)`:

```java
// SAU KHI SỬA: không tạo bean sớm, đọc đúng annotation trên class gốc
public class AuditedActionPostProcessor implements BeanPostProcessor {
    private final ObjectProvider<AuditWriter> auditWriter;

    public AuditedActionPostProcessor(ObjectProvider<AuditWriter> auditWriter) {
        this.auditWriter = auditWriter;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        Class<?> target = AopUtils.getTargetClass(bean);
        boolean audited = Arrays.stream(target.getMethods())
                .anyMatch(m -> AnnotatedElementUtils.hasAnnotation(m, AuditedAction.class));
        if (!audited) {
            return bean;
        }
        ProxyFactory pf = new ProxyFactory(bean);
        pf.addAdvice((MethodInterceptor) inv -> {
            Object result = inv.proceed();
            Method method = AopUtils.getMostSpecificMethod(inv.getMethod(), target);
            AuditedAction ann = AnnotatedElementUtils.findMergedAnnotation(method, AuditedAction.class);
            if (ann != null) {
                auditWriter.getObject().write(ann.value(), beanName);
            }
            return result;
        });
        return pf.getProxy();
    }
}

@AutoConfiguration
class AuditAutoConfiguration {
    @Bean
    static AuditedActionPostProcessor auditedActionPostProcessor(ObjectProvider<AuditWriter> writer) {
        return new AuditedActionPostProcessor(writer);
    }
}
```

Trong dự án thật, bạn còn có lựa chọn sạch hơn nữa để tránh bọc hai lớp proxy: khai báo một `Advisor` (gồm `Pointcut` theo `@AuditedAction` + `MethodInterceptor`) làm `@Bean` và để `AnnotationAwareAspectJAutoProxyCreator` sẵn có tự gộp chung vào proxy duy nhất của bean.

### 3.2 Đăng ký bean động theo cấu hình bằng `BeanDefinitionRegistryPostProcessor`

Khi số lượng bean `PaymentGateway` phụ thuộc cấu hình từng service, dùng `BeanDefinitionRegistryPostProcessor` kết hợp `Binder` (vì `@Value` chưa chạy ở pha bản vẽ):

```java
public class PaymentGatewayRegistrar implements BeanDefinitionRegistryPostProcessor, EnvironmentAware {
    private Environment environment;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
        Map<String, GatewayProps> gateways = Binder.get(environment)
                .bind("shopnow.payment.gateways", Bindable.mapOf(String.class, GatewayProps.class))
                .orElse(Map.of());

        gateways.forEach((name, props) -> {
            var def = BeanDefinitionBuilder
                    .genericBeanDefinition(PaymentGateway.class, () -> new PaymentGateway(name, props))
                    .getBeanDefinition();
            registry.registerBeanDefinition(name + "PaymentGateway", def);
        });
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {}
}
```

Nhớ đăng ký `PaymentGatewayRegistrar` bằng method **`@Bean static`** trong auto-configuration. Karena registrar chỉ đăng ký bản vẽ `BeanDefinition` mà không gọi `getBean()`, nó hoàn toàn không gây tạo bean sớm; các service tiêm `List<PaymentGateway>` hay `Map<String, PaymentGateway>` sẽ nhận đủ mọi cổng cấu hình.

### 3.3 Gỡ phụ thuộc vòng khi nâng cấp Spring Boot 2.6+

Khi nâng cấp lên Boot 2.6+, lỗi vòng phụ thuộc được vẽ rõ trong log:

```text
The dependencies of some of the beans in the application context form a cycle:
+-----+
|  orderService defined in file [.../OrderService.class]
^     v
|  paymentService defined in file [.../PaymentService.class]
+-----+
```

Thứ tự ưu tiên khi gỡ vòng: (1) **phá vòng bằng thiết kế** — phát sự kiện `PaymentCompleted` thay vì gọi ngược; (2) **tách phần dùng chung** ra bean thứ ba (`OrderStatusUpdater`); (3) gắn **`@Lazy`** ở một điểm tiêm (tạo proxy lười, chỉ lấy bean thật ở lần gọi đầu tiên) như giải pháp tạm thời.

```java
@Service
class PaymentService {
    private final PaymentGateway gateway;
    private final ApplicationEventPublisher events;

    PaymentService(PaymentGateway gateway, ApplicationEventPublisher events) {
        this.gateway = gateway;
        this.events = events;
    }

    @Transactional
    public void charge(String orderId, BigDecimal amount) {
        gateway.charge(orderId, amount);
        events.publishEvent(new PaymentCompleted(orderId)); // cắt phụ thuộc ngược về OrderService
    }
}

@Service
class OrderService {
    @EventListener
    void on(PaymentCompleted event) {
        markPaid(event.orderId());
    }
}
```

### 3.4 Khoá chặn lỗi tạo sớm bằng `ApplicationContextRunner` và đo startup

Đưa bài test sau vào CI của thư viện nội bộ để đảm bảo BPP không bao giờ tước mất proxy `@Transactional` của bean nghiệp vụ:

```java
class AuditAutoConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    TransactionAutoConfiguration.class,
                    AuditAutoConfiguration.class))
            .withUserConfiguration(SampleTransactionalService.class);

    @Test
    void doesNotBreakTransactionalProxyOnBusinessBeans() {
        runner.run(ctx -> {
            SampleTransactionalService service = ctx.getBean(SampleTransactionalService.class);
            assertThat(AopUtils.isAopProxy(service)).isTrue();
        });
    }
}
```

Để điều tra bean nào kéo dài thời gian `refresh()`, gắn `BufferingApplicationStartup` và truy vấn `/actuator/startup` (chỉ bật ở môi trường test/staging để tránh giữ buffer trên RAM production):

```java
public static void main(String[] args) {
    SpringApplication app = new SpringApplication(OrderServiceApplication.class);
    app.setApplicationStartup(new BufferingApplicationStartup(4096));
    app.run(args);
}
```

```bash
# management.endpoints.web.exposure.include=startup
curl -s -X POST localhost:8081/actuator/startup \
  | jq '[.timeline.events[] | select(.startupStep.name=="spring.beans.instantiate")
        | {bean: (.startupStep.tags[] | select(.key=="beanName").value), dur: .duration}]
        | .[:10]'
```

## 4. Bẫy thường gặp và sự cố

### 4.1 BPP kéo bean nghiệp vụ lên tạo sớm làm mất `@Transactional`

- **Triệu chứng:** Sau khi nâng cấp hoặc thêm starter nội bộ, `@Transactional`, `@Async`, `@Cacheable` ngừng chạy trên một số bean; log startup xuất hiện dòng INFO `"is not eligible for getting processed by all BeanPostProcessors"`.
- **Nguyên nhân:** BPP (hoặc bean nó phụ thuộc) tiêm trực tiếp repository/service nghiệp vụ, kéo cả cây phụ thuộc lên tạo ở bước 5 trước khi `AnnotationAwareAspectJAutoProxyCreator` được đăng ký.
- **Cách phát hiện:** Tìm chuỗi `not eligible for getting processed` trong log khởi động và kiểm tra `AopUtils.isAopProxy(bean)` trong integration test.
- **Cách sửa:** Chuyển dependency của BPP sang `ObjectProvider<T>`, khai báo bằng `@Bean static`, hoặc chuyển sang khai báo `Advisor` dùng chung auto-proxy sẵn có.

:::pitfall Đừng bỏ qua dòng log mức INFO `"not eligible for getting processed"`
Vì chỉ in ở mức `INFO`, dòng cảnh báo này rất hay bị lọc bỏ khi review log. Nhưng thực chất nó đang báo một sự cố nghiêm trọng: bean bị nhắc tên sẽ **không bao giờ được bọc proxy**, đồng nghĩa mọi `@Transactional` trên bean đó đều vô hiệu trên production.
:::

### 4.2 `@Bean` trả BFPP không phải `static` làm hỏng `@Value`

- **Triệu chứng:** Field `@Value("${shopnow.audit.enabled}")` trong class `@Configuration` nhận về `null` hoặc nguyên chuỗi `"${shopnow.audit.enabled}"`.
- **Nguyên nhân:** Class `@Configuration` khai báo method `@Bean` (không `static`) trả về một `BeanFactoryPostProcessor`. Container buộc phải tạo instance của class cấu hình ngay ở bước 4 trước khi BPP xử lý `@Value` sẵn sàng.
- **Cách phát hiện:** Log startup có cảnh báo `@Bean method ... is non-static and returns an object assignable to Spring's BeanFactoryPostProcessor interface`.
- **Cách sửa:** Đổi method trả BFPP/BPP thành `static`; nếu cần đọc property trong BFPP, dùng `Environment` + `Binder`.

### 4.3 Phụ thuộc vòng ẩn bị che bởi field injection

- **Triệu chứng:** Dự án chạy bình thường nhiều năm bỗng vỡ startup ngay khi nâng lên Spring Boot 2.6+ hoặc khi refactor sang constructor injection.
- **Nguyên nhân:** Field injection cho phép cache ba tầng âm thầm giải vòng bằng tham chiếu sớm, che giấu vòng phụ thuộc trong thời gian dài.
- **Cách phát hiện:** Đọc sơ đồ vòng trong thông báo lỗi của `FailureAnalyzer`, hoặc dùng ArchUnit / Spring Modulith phát hiện phụ thuộc vòng giữa các package trong CI.
- **Cách sửa:** Phá vòng bằng `ApplicationEventPublisher` hoặc tách bean thứ ba; chỉ dùng `@Lazy` làm cầu nối ngắn hạn và không bật `allow-circular-references=true`.

### 4.4 Gọi trực tiếp method `@Bean` trong `@Configuration(proxyBeanMethods = false)`

- **Triệu chứng:** Ứng dụng vô tình tạo hai connection pool HikariCP hoặc hai instance của cùng một bean singleton.
- **Nguyên nhân:** Ở chế độ lite (`proxyBeanMethods = false`, mặc định trên `@AutoConfiguration`, hoặc trong class `@Component`), không có proxy CGLIB chặn lời gọi giữa các method `@Bean`, nên gọi `dataSource()` trực tiếp thực chất gọi lại hàm `new`.
- **Cách phát hiện:** Kiểm tra `/actuator/beans`, metric HikariCP thấy xuất hiện hai pool hoặc soi heap dump.
- **Cách sửa:** Luôn nhận bean phụ thuộc qua tham số của method `@Bean` (`@Bean JdbcTemplate jdbc(DataSource ds)`) thay vì gọi trực tiếp method khác.

### 4.5 Gọi API ngoài hoặc nạp dữ liệu nặng trong constructor / `@PostConstruct`

- **Triệu chứng:** Bước `finishBeanFactoryInitialization` kéo dài hàng phút, Kubernetes kill pod do hết thời gian startup probe, hoặc service không thể lên khi một API đối tác đang sập.
- **Nguyên nhân:** Logic I/O nặng chạy ngay ở bước 9 của `refresh()` chặn tuần tự toàn bộ chuỗi tạo bean.
- **Cách phát hiện:** Dùng `/actuator/startup` tìm top bean tốn thời gian nhất ở bước `spring.beans.instantiate`.
- **Cách sửa:** Đẩy warm-up cache sang `@EventListener(ApplicationReadyEvent.class)` hoặc nạp lazy; tách hoàn toàn sự sống còn lúc startup khỏi các dịch vụ bên ngoài không thiết yếu.

## 5. Trade-off, so sánh và khi nào không dùng

**So sánh `BeanFactoryPostProcessor` và `BeanPostProcessor`:**

| Tiêu chí | `BeanFactoryPostProcessor` (BFPP) | `BeanPostProcessor` (BPP) |
|---|---|---|
| Thời điểm chạy | Bước 4 của `refresh()` (Pha bản vẽ) | Bước 9, với từng bean (Pha sản xuất) |
| Đối tượng thao tác | `BeanDefinition` (chưa có instance) | Instance bean thật (có thể trả proxy) |
| Ví dụ built-in | `ConfigurationClassPostProcessor`, `PropertySourcesPlaceholderConfigurer` | `AnnotationAwareAspectJAutoProxyCreator`, `CommonAnnotationBeanPostProcessor` |
| Rủi ro lớn nhất | Gọi `getBean()` bên trong gây tạo bean sớm | Tiêm trực tiếp bean nghiệp vụ làm chúng mất proxy |

**Khi nào KHÔNG nên tự viết post-processor:**

- **Ứng dụng nghiệp vụ thông thường:** 95% nhu cầu giải quyết gọn bằng `@Bean`, `@ConditionalOnProperty`, `...Customizer` hoặc `@Aspect` dùng chung auto-proxy sẵn có; tự viết BPP dễ vô tình bọc hai lớp proxy hoặc phá transaction.
- **Chỉ cần chạy code lúc ứng dụng vừa lên:** dùng `ApplicationRunner` hoặc `@EventListener(ApplicationReadyEvent.class)`, không can thiệp vào quy trình tạo bean.

```text
Cần khai báo bean cố định theo cấu hình?    -> @Bean + @Conditional...
Cần chỉnh bean do Spring Boot tạo sẵn?      -> ...Customizer (ví dụ RestClientCustomizer)
Cần chèn logic quanh method theo annotation? -> @Aspect / Advisor (dùng auto-proxy)
Số lượng bean sinh động theo map cấu hình?  -> BeanDefinitionRegistryPostProcessor (static)
Cần can thiệp/kiểm tra mọi bean (platform)? -> BeanPostProcessor (static + ObjectProvider)
Cần chạy việc sau khi app đã sẵn sàng?      -> ApplicationReadyEvent / ApplicationRunner
```

## 6. Vận hành production

### 6.1 Công cụ chẩn đoán lỗi khởi động và metric cần theo dõi

| Tình huống production | Công cụ / Metric | Cách đọc nhanh |
|---|---|---|
| Pod không lên được, stack trace dài | Khối `APPLICATION FAILED TO START` của `FailureAnalyzer` | Đọc `Description` + `Action` trước khi cuộn stack trace |
| Không rõ vì sao bean có hoặc mất | `--debug` hoặc `/actuator/conditions` | Soi `Positive matches` / `Negative matches` |
| Muốn kiểm tra đồ thị phụ thuộc bean | `/actuator/beans` (cổng quản trị nội bộ) | Xem tên bean, scope và mảng `dependencies` |
| Startup tăng từ 12s lên 45s qua các release | Metric `application.started.time`, `application.ready.time` | Đặt alert khi `application.ready.time` vượt ngưỡng SLO startup |
| Tìm đích danh bean chậm lúc startup | `BufferingApplicationStartup` + `/actuator/startup` | Chỉ bật trên staging/canary để tránh giữ bộ đệm trên production |

### 6.2 Case study thực tế: mất `@Transactional` sau khi nâng thư viện nội bộ

- **Hiện tượng (kịch bản minh hoạ):** Sau khi nâng thư viện audit v1.2, service đặt hàng tăng tỷ lệ đơn bị lệch trạng thái khi gặp lỗi trừ kho giữa chừng, nhưng không có lỗi startup nào.
- **Truy vết:** Kiểm tra bean đang chạy thấy `OrderRepositoryAdapter` không còn là CGLIB proxy. Đối chiếu log startup phát hiện dòng INFO `Bean 'orderRepositoryAdapter' ... is not eligible for getting processed by all BeanPostProcessors` xuất hiện đúng từ bản v1.2 vì BPP mới tiêm trực tiếp `AuditRepository`.
- **Khắc phục triệt để:** Chuyển BPP sang nhận `ObjectProvider<AuditWriter>` với `@Bean static`, bổ sung test `assertThat(AopUtils.isAopProxy(...)).isTrue()` vào bộ test của starter, và cấu hình bước CI fail build nếu log startup của service mẫu chứa chuỗi `not eligible for getting processed`.

## 7. Checklist áp dụng và Review PR cho thư viện dùng chung

- **Mọi method `@Bean` trả về BFPP / BDRPP / BPP đã khai báo `static` chưa?** Thiếu `static` sẽ tạo sớm class `@Configuration` và làm hỏng `@Value`.
- **BPP có tiêm trực tiếp repository hay service nghiệp vụ không?** Phải đổi sang `ObjectProvider<T>` hoặc tách thành `Advisor` dùng auto-proxy có sẵn.
- **BPP có đọc annotation trên `AopUtils.getTargetClass(bean)` thay vì `bean.getClass()` không?** Tránh bỏ sót annotation khi bean đã là JDK proxy.
- **Starter có bài test `ApplicationContextRunner` khẳng định bean nghiệp vụ vẫn là AOP proxy không?**
- **CI của service mẫu có quét log startup để chặn chuỗi `is not eligible for getting processed by all BeanPostProcessors` không?**
- **PR có lén bật `spring.main.allow-circular-references=true` hoặc `allow-bean-definition-overriding=true` không?** Từ chối và xử lý tận gốc.

## 8. Góc phỏng vấn

:::interview "`ApplicationContext.refresh()` làm những bước gì? `BeanFactoryPostProcessor` khác `BeanPostProcessor` thế nào?"
Trả lời rõ theo **hai pha**:

1. **Pha bản vẽ:** sau `prepareRefresh`, `obtainFreshBeanFactory`, `prepareBeanFactory`, bước `invokeBeanFactoryPostProcessors` chạy `ConfigurationClassPostProcessor` để quét `@ComponentScan`, xử lý `@Configuration`, `@Import` và auto-configuration nhằm đăng ký toàn bộ `BeanDefinition`, rồi các BFPP khác sửa bản vẽ (ví dụ thay `${...}`). Sau đó `registerBeanPostProcessors` khởi tạo và xếp thứ tự các BPP (`PriorityOrdered` → `Ordered` → còn lại).
2. **Pha sản xuất:** dựng message source, event multicaster, `onRefresh` (Boot tạo Tomcat), rồi `finishBeanFactoryInitialization` khởi tạo mọi singleton không lazy: constructor → tiêm phụ thuộc → Aware → BPP before (`@PostConstruct`) → init → BPP after (**tạo proxy AOP**). Cuối cùng `finishRefresh` chạy `SmartLifecycle.start()` mở cổng nhận request, phát `ContextRefreshedEvent`, chạy `ApplicationRunner` và phát `ApplicationReadyEvent`.

**Khác biệt cốt lõi:** BFPP làm việc trên **bản vẽ `BeanDefinition`** trước khi có bean; BPP làm việc trên **từng instance bean** và có thể trả về proxy thay thế. Bean bị tạo trước bước `registerBeanPostProcessors` sẽ vĩnh viễn mất proxy (`@Transactional`, `@Async`) kèm log INFO `"not eligible for getting processed"`.

**Follow-up hay gặp:**
- *"Vì sao method `@Bean` trả về `BeanFactoryPostProcessor` phải là `static`?"* → Để container gọi được method đó ở bước 4 mà không phải khởi tạo sớm instance của class `@Configuration` chứa nó; nếu không static, class cấu hình bị tạo trước khi các BPP sẵn sàng nên `@Value`/`@Autowired` trong đó sẽ bị hỏng.
- *"Làm sao biết chính xác bean nào làm ứng dụng khởi động chậm?"* → Gắn `BufferingApplicationStartup` vào `SpringApplication`, mở endpoint `/actuator/startup` ở môi trường kiểm tra và lọc các bước `spring.beans.instantiate` theo `duration` giảm dần, kết hợp theo dõi metric `application.ready.time`.

**Bị trừ điểm:** không phân biệt được BFPP với BPP, hoặc xem dòng log INFO `"not eligible for getting processed"` là cảnh báo vô hại.
:::

:::interview "Spring giải phụ thuộc vòng tròn thế nào (cache ba tầng)? Vì sao Spring Boot 2.6+ cấm mặc định và constructor injection không giải được?"
- **Cache ba tầng của `DefaultSingletonBeanRegistry`:** (1) `singletonObjects` lưu bean hoàn chỉnh, (2) `earlySingletonObjects` lưu tham chiếu sớm đã tạo, (3) `singletonFactories` lưu factory sinh tham chiếu sớm qua `getEarlyBeanReference`.
- **Luồng giải vòng với field/setter injection:** tạo A → đẩy factory của A vào tầng 3 → tiêm phụ thuộc của A nên tạo B → B cần A, container gọi factory ở tầng 3 (tạo **proxy sớm** nếu A có `@Transactional`) đưa vào tầng 2 và tiêm cho B → B hoàn chỉnh vào tầng 1 → tiêm B vào A, A hoàn chỉnh vào tầng 1.
- **Vì sao constructor injection và prototype không giải được:** `new A(b)` yêu cầu B hoàn chỉnh trước khi A kịp có instance để đưa vào tầng 3; còn bean prototype không dùng singleton cache.
- **Vì sao Boot 2.6+ cấm mặc định (`allow-circular-references=false`):** phụ thuộc vòng là mùi thiết kế gắn chặt và dễ nổ lỗi `BeanCurrentlyInCreationException` (*"injected in its raw version"*) khi có proxy. Cách sửa đúng là phát sự kiện (`ApplicationEvent`) hoặc tách bean thứ ba; `@Lazy` chỉ là phương án tạm.

**Follow-up hay gặp:**
- *"Vì sao cần cache tầng 3 thay vì lưu thẳng object thô vào tầng 2?"* → Nếu A cần proxy AOP (`@Transactional`), B phải nhận đúng proxy chứ không phải object thô; tầng 3 cho phép trì hoãn việc gọi `getEarlyBeanReference` chỉ khi thực sự phát sinh vòng phụ thuộc, tránh tạo proxy sớm một cách không cần thiết cho mọi bean bình thường.
- *"`@Lazy` phá vòng phụ thuộc bằng cơ chế gì?"* → Khi đặt `@Lazy` ở một tham số constructor, Spring không đi khởi tạo bean thật ngay mà tiêm một proxy lười; bean thật chỉ được lấy từ container ở lần gọi method đầu tiên, nên chuỗi khởi tạo không còn bị khoá chéo.

**Bị trừ điểm:** đề xuất bật `spring.main.allow-circular-references=true` hoặc chuyển từ constructor injection về field injection để ứng dụng khởi động được.
:::

## Key takeaways

- `refresh()` tách rõ pha bản vẽ (`BeanDefinition`, BFPP) và pha sản xuất (tạo singleton qua chuỗi BPP); proxy AOP sinh ra ở `postProcessAfterInitialization`.
- Bean bị kéo lên tạo trước bước `registerBeanPostProcessors` sẽ vĩnh viễn mất proxy; dòng log INFO `"not eligible for getting processed"` là cảnh báo lỗi thật.
- Luôn khai báo BFPP/BPP bằng `@Bean static`, lấy dependency qua `ObjectProvider`, và đọc annotation trên `AopUtils.getTargetClass(bean)`.
- Cache ba tầng (`singletonObjects`, `earlySingletonObjects`, `singletonFactories`) chỉ giải vòng cho singleton dùng field/setter; constructor injection không giải được.
- Spring Boot 2.6+ cấm vòng phụ thuộc mặc định; hãy gỡ bằng event hoặc tách bean thứ ba thay vì bật lại `allow-circular-references=true`.
- Chẩn đoán lỗi và tốc độ khởi động trên production bằng `FailureAnalyzer`, `/actuator/conditions`, `/actuator/startup` và metric `application.ready.time`.
