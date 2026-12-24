package com.mfg.domain.order;

import com.mfg.common.security.PartyType;
import com.mfg.platform.auth.ExternalAuthController;
import com.mfg.platform.auth.OpsAuthController;
import com.mfg.platform.identity.OpsUser;
import com.mfg.platform.identity.OpsUserRepository;
import com.mfg.platform.identity.Organization;
import com.mfg.platform.identity.OrganizationRepository;
import com.mfg.platform.identity.dto.RegisterRequest;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;

/**
 * 合同：运营建合同 → 线下签 → 运营或供应商上传扫描件，第一个传完的文件就算签（2026-12-23 需求方拍板，
 * 取代 2026-09-20 的「供应商在系统里点签字」和「接单 7 天不签自动取消」）。
 *
 * <p>钉死的规则：
 * <ul>
 *   <li>建了合同之后才能传；单子没取消就能传，签了之后还能补传。</li>
 *   <li>只有运营能下载（每次先校验再落审计）、能删除；供应商只看得到文件名和上传时间。</li>
 *   <li>删到一个不剩、而且还没有零件开工：回到待签字；开工之后删光，状态不变。</li>
 *   <li>签字前双方都能退（供应商退单 / 运营收回）；签字之后锁定，退不了也改不了。</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class ContractFlowIT {

    private static final byte[] PDF =
            "%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n".getBytes(StandardCharsets.US_ASCII);
    private static final LocalDate RATE_DAY = LocalDate.of(2026, 9, 16);

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private OrganizationRepository organizations;

    @Autowired
    private OpsUserRepository opsUsers;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private PlatformTransactionManager txManager;

    @MockitoSpyBean
    private OpsOrderRepository opsOrderRepository;

    @Autowired
    private EntityManager entityManager;

    private String ops;

    @BeforeEach
    void reset() throws Exception {
        redis.execute((RedisConnection c) -> {
            c.serverCommands().flushDb();
            return null;
        });
        jdbc.update("delete from fx_rate");
        jdbc.update("insert into fx_rate (source, rate_date, base_currency, quote_currency, rate, fetched_at)"
                + " values ('ECB', ?, 'EUR', 'CNY', 7.7380, now())", RATE_DAY);
        ops = opsToken();
    }

    @Test
    void anOperatorUploadedScanSignsTheOrderAndLocksIt() throws Exception {
        Accepted a = accepted("ops-scan");

        JsonNode pending = post("/ops/supplier-orders/" + a.supplierOrderId() + "/contract", null, ops);
        assertThat(pending.path("status").asText()).isEqualTo("CONTRACT_PENDING");
        assertThat(pending.path("contractCreatedAt").asText()).isNotEmpty();
        assertThat(pending.has("signByDeadline")).isFalse();
        assertThat(pending.path("contractFiles")).isEmpty();

        JsonNode file = uploadScan(opsScanPath(a), "contract-p1.pdf", PDF, ops);
        assertThat(file.path("originalFilename").asText()).isEqualTo("contract-p1.pdf");

        JsonNode so = opsSupplierOrder(a);
        assertThat(so.path("status").asText()).isEqualTo("CONTRACTED");
        assertThat(Instant.parse(so.path("signedAt").asText())).isEqualTo(Instant.parse(file.path("completedAt").asText()));
        assertThat(so.path("contractFiles")).hasSize(1);
        assertThat(so.path("contractFiles").get(0).path("uploadedBy").asText()).isEqualTo("OPS");
        assertThat(so.path("contractFiles").get(0).path("originalFilename").asText()).isEqualTo("contract-p1.pdf");

        // 签了就锁定：不能退、运营也收不回、合同作废不了
        assertConflict(rawPost("/supplier/orders/" + a.supplierOrderId() + "/withdraw", null, a.supplier().token()),
                "dispatch.contract_signed");
        assertConflict(rawPost("/ops/ops-orders/" + a.opsOrderId() + "/revoke-supplier", null, ops),
                "dispatch.contract_signed");
        assertConflict(exchange("/ops/supplier-orders/" + a.supplierOrderId() + "/contract", HttpMethod.DELETE, null, ops),
                "dispatch.contract_signed");
        // 系统里点签字的入口已经去掉
        assertThat(rawPost("/supplier/orders/" + a.supplierOrderId() + "/sign", null, a.supplier().token())
                .getStatusCode().value()).isNotEqualTo(200);
    }

    @Test
    void aSupplierUploadedScanSignsTooAndTheSupplierSeesOnlyNameAndTime() throws Exception {
        Accepted a = contracted("supplier-scan");

        JsonNode file = uploadScan(supplierScanPath(a), "signed.pdf", PDF, a.supplier().token());

        JsonNode mine = get("/supplier/orders/" + a.supplierOrderId(), a.supplier().token());
        assertThat(mine.path("status").asText()).isEqualTo("CONTRACTED");
        assertThat(mine.has("signByDeadline")).isFalse();
        JsonNode seen = mine.path("contractFiles").get(0);
        assertThat(seen.path("id").asText()).isEqualTo(file.path("id").asText());
        assertThat(seen.path("originalFilename").asText()).isEqualTo("signed.pdf");
        assertThat(seen.path("completedAt").asText()).isNotEmpty();
        // 白名单：供应商看不到上传方、大小、存储位置、下载地址
        assertThat(fieldNames(seen)).containsExactlyInAnyOrder("id", "originalFilename", "completedAt");

        assertThat(opsSupplierOrder(a).path("contractFiles").get(0).path("uploadedBy").asText()).isEqualTo("SUPPLIER");
    }

    @Test
    void aFileWhoseContentIsNotAnAllowedTypeDoesNotSign() throws Exception {
        Accepted a = contracted("bad-type");

        assertBadRequest(rawPost(opsScanPath(a), new UploadBody("contract.exe", null), ops),
                "dispatch.contract_file_type_not_allowed");

        // 扩展名是 pdf，内容不是
        JsonNode ticket = post(opsScanPath(a), new UploadBody("contract.pdf", "application/pdf"), ops);
        putToUploadUrl(ticket.path("uploadUrl").asText(), "just some text".getBytes(StandardCharsets.US_ASCII));
        assertBadRequest(rawPost(opsScanPath(a) + "/" + ticket.path("fileId").asText() + "/complete", null, ops),
                "dispatch.contract_file_type_not_allowed");

        JsonNode so = opsSupplierOrder(a);
        assertThat(so.path("status").asText()).isEqualTo("CONTRACT_PENDING");
        assertThat(so.path("contractFiles")).isEmpty();
    }

    @Test
    void scansNeedAContractAnOpenOrderAndTheOwnSupplier() throws Exception {
        Accepted a = accepted("guards");
        Supplier other = supplier("other", "0.8");

        // 还没建合同
        assertConflict(rawPost(opsScanPath(a), new UploadBody("c.pdf", "application/pdf"), ops),
                "dispatch.contract_missing");
        assertConflict(rawPost(supplierScanPath(a), new UploadBody("c.pdf", "application/pdf"), a.supplier().token()),
                "dispatch.contract_missing");

        ok(rawPost("/ops/supplier-orders/" + a.supplierOrderId() + "/contract", null, ops));
        assertConflict(rawPost("/ops/supplier-orders/" + a.supplierOrderId() + "/contract", null, ops),
                "dispatch.contract_exists");
        // 别家的单：404
        assertThat(rawPost(supplierScanPath(a), new UploadBody("c.pdf", "application/pdf"), other.token())
                .getStatusCode().value()).isEqualTo(404);
        assertThat(rawPost("/ops/supplier-orders/" + UUID.randomUUID() + "/contract-files",
                new UploadBody("c.pdf", "application/pdf"), ops).getStatusCode().value()).isEqualTo(404);
        assertThat(rawPost("/ops/supplier-orders/" + a.supplierOrderId() + "/contract", null, a.supplier().token())
                .getStatusCode().value()).isEqualTo(403);

        // 别家供应商拿不到这张单的文件去 complete
        JsonNode ticket = post(supplierScanPath(a), new UploadBody("c.pdf", "application/pdf"), a.supplier().token());
        putToUploadUrl(ticket.path("uploadUrl").asText(), PDF);
        assertThat(rawPost(supplierScanPath(a) + "/" + ticket.path("fileId").asText() + "/complete", null,
                other.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(opsSupplierOrder(a).path("status").asText()).isEqualTo("CONTRACT_PENDING");

        // 取消了的单不能传
        Accepted c = contracted("cancelled");
        ok(rawPost("/supplier/orders/" + c.supplierOrderId() + "/withdraw", null, c.supplier().token()));
        assertConflict(rawPost(opsScanPath(c), new UploadBody("c.pdf", "application/pdf"), ops),
                "dispatch.supplier_order_not_active");
    }

    @Test
    void onlyOperatorsDownloadAndEveryDownloadIsAudited() throws Exception {
        Accepted a = contracted("download");
        String fileId = uploadScan(supplierScanPath(a), "signed.pdf", PDF, a.supplier().token()).path("id").asText();
        String urlPath = opsScanPath(a) + "/" + fileId + "/url";

        assertThat(exchange(urlPath, HttpMethod.GET, null, a.supplier().token()).getStatusCode().value())
                .isEqualTo(403);

        JsonNode first = get(urlPath, ops);
        assertThat(first.path("url").asText()).isNotEmpty();
        get(urlPath, ops);
        assertThat(jdbc.queryForObject("select count(*) from supplier_order_contract_file_access_log"
                + " where file_id = ?::uuid and accessor_party_type = 'OPERATOR'", Integer.class, fileId))
                .isEqualTo(2);

        // 别的单的 id 拼进路径：404，不留审计
        Accepted b = contracted("download-other");
        assertThat(exchange(opsScanPath(b) + "/" + fileId + "/url", HttpMethod.GET, null, ops)
                .getStatusCode().value()).isEqualTo(404);
        assertThat(jdbc.queryForObject("select count(*) from supplier_order_contract_file_access_log"
                + " where file_id = ?::uuid", Integer.class, fileId)).isEqualTo(2);
    }

    @Test
    void aSecondScanKeepsTheSigningTimeAndDeletingAllOfThemGoesBackToPending() throws Exception {
        Accepted a = contracted("delete-all");
        String first = uploadScan(opsScanPath(a), "p1.pdf", PDF, ops).path("id").asText();
        Instant signedAt = Instant.parse(opsSupplierOrder(a).path("signedAt").asText());
        String second = uploadScan(supplierScanPath(a), "p2.pdf", PDF, a.supplier().token()).path("id").asText();

        JsonNode both = opsSupplierOrder(a);
        assertThat(Instant.parse(both.path("signedAt").asText())).isEqualTo(signedAt);
        assertThat(both.path("contractFiles")).hasSize(2);

        // 供应商删不了
        assertThat(exchange(opsScanPath(a) + "/" + first, HttpMethod.DELETE, null, a.supplier().token())
                .getStatusCode().value()).isEqualTo(403);

        ok(exchange(opsScanPath(a) + "/" + first, HttpMethod.DELETE, null, ops));
        JsonNode one = opsSupplierOrder(a);
        assertThat(one.path("status").asText()).isEqualTo("CONTRACTED");
        assertThat(one.path("contractFiles")).hasSize(1);
        assertThat(exchange(opsScanPath(a) + "/" + first + "/url", HttpMethod.GET, null, ops)
                .getStatusCode().value()).isEqualTo(404);

        ok(exchange(opsScanPath(a) + "/" + second, HttpMethod.DELETE, null, ops));
        JsonNode none = opsSupplierOrder(a);
        assertThat(none.path("status").asText()).isEqualTo("CONTRACT_PENDING");
        assertThat(none.has("signedAt")).isFalse();
        assertThat(none.path("contractFiles")).isEmpty();
        assertThat(get("/supplier/orders/" + a.supplierOrderId(), a.supplier().token()).path("contractFiles")).isEmpty();
        // 软删：库里还在，记着谁什么时候删的
        assertThat(jdbc.queryForObject("select count(*) from supplier_order_contract_file where supplier_order_id = ?::uuid"
                + " and deleted_at is not null and deleted_by_user_id is not null", Integer.class, a.supplierOrderId()))
                .isEqualTo(2);
        assertThat(exchange(opsScanPath(a) + "/" + second, HttpMethod.DELETE, null, ops).getStatusCode().value())
                .isEqualTo(404);

        // 回到待签字 = 签字前，双方又能退
        ok(rawPost("/supplier/orders/" + a.supplierOrderId() + "/withdraw", null, a.supplier().token()));
    }

    @Test
    void deletingAllScansAfterWorkStartedKeepsTheStatus() throws Exception {
        Accepted a = contracted("started");
        String fileId = uploadScan(opsScanPath(a), "p1.pdf", PDF, ops).path("id").asText();
        String lineId = get("/supplier/orders/" + a.supplierOrderId(), a.supplier().token())
                .path("lines").get(0).path("id").asText();
        ok(rawPost("/supplier/orders/" + a.supplierOrderId() + "/lines/" + lineId + "/start", null,
                a.supplier().token()));

        ok(exchange(opsScanPath(a) + "/" + fileId, HttpMethod.DELETE, null, ops));
        JsonNode so = opsSupplierOrder(a);
        assertThat(so.path("status").asText()).isEqualTo("IN_PRODUCTION");
        assertThat(so.path("signedAt").asText()).isNotEmpty();
        assertThat(so.path("contractFiles")).isEmpty();

        // 开工之后也还能补传
        uploadScan(opsScanPath(a), "p1-again.pdf", PDF, ops);
        assertThat(opsSupplierOrder(a).path("contractFiles")).hasSize(1);
    }

    @Test
    void bothSidesCanStillBackOutBeforeSigning() throws Exception {
        Accepted a = accepted("before-sign");
        ok(rawPost("/ops/supplier-orders/" + a.supplierOrderId() + "/contract", null, ops));
        // 运营作废合同：回到「已接单、等合同」
        JsonNode back = json.readTree(exchange("/ops/supplier-orders/" + a.supplierOrderId() + "/contract",
                HttpMethod.DELETE, null, ops).getBody()).path("data");
        assertThat(back.path("status").asText()).isEqualTo("ACCEPTED");
        assertThat(back.has("contractCreatedAt")).isFalse();

        // 重新建合同后，供应商仍可退单
        ok(rawPost("/ops/supplier-orders/" + a.supplierOrderId() + "/contract", null, ops));
        JsonNode withdrawn = post("/supplier/orders/" + a.supplierOrderId() + "/withdraw", null, a.supplier().token());
        assertThat(withdrawn.path("status").asText()).isEqualTo("CANCELLED");
        assertThat(withdrawn.path("cancelReason").asText()).isEqualTo("WITHDRAWN");
        assertThat(get("/ops/ops-orders/" + a.opsOrderId(), ops).path("status").asText()).isEqualTo("ASSEMBLING");

        // 换一张：待签时运营收回
        Accepted b = contracted("revoke-pending");
        ok(rawPost("/ops/ops-orders/" + b.opsOrderId() + "/revoke-supplier", null, ops));
        assertThat(get("/supplier/orders/" + b.supplierOrderId(), b.supplier().token()).path("cancelReason").asText())
                .isEqualTo("REVOKED");
        assertThat(get("/ops/ops-orders/" + b.opsOrderId(), ops).path("status").asText()).isEqualTo("ASSEMBLING");
    }

    /**
     * ★ 退单在等锁的时候，别人把合同签了 —— 拿到锁之后必须看到「已签」。
     *
     * <p>以前是「先读供应商订单 → 锁生产订单 → 再读一次」，但同一个事务里第二次读拿到的是
     * Hibernate 缓存的同一个对象，状态还是锁之前的「待签」：业务判断放行，最后靠 @Version
     * 在 flush 时撞成一个笼统的 409，而不是 {@code dispatch.contract_signed}。
     *
     * <p>「等锁期间别人签了字」用 spy 在拿锁前插一个独立事务来模拟，同一线程、结果确定。
     */
    @Test
    void aWithdrawWaitingForTheLockSeesTheSignatureMadeMeanwhile() throws Exception {
        Accepted a = contracted("lock-race");

        TransactionTemplate other = new TransactionTemplate(txManager);
        other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        doAnswer(inv -> {
            other.executeWithoutResult(s -> jdbc.update("update supplier_order set status = 'CONTRACTED',"
                    + " signed_at = now(), version = version + 1 where id = ?::uuid", a.supplierOrderId()));
            // spy 包的是 Spring Data 代理，callRealMethod 调不到；用同一个事务里的 EntityManager 照原样拿锁
            return entityManager.createQuery("select o from OpsOrder o where o.id = :id", OpsOrder.class)
                    .setParameter("id", inv.getArgument(0))
                    .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                    .getResultStream().findFirst();
        }).when(opsOrderRepository).lockById(UUID.fromString(a.opsOrderId()));
        try {
            assertConflict(rawPost("/supplier/orders/" + a.supplierOrderId() + "/withdraw", null, a.supplier().token()),
                    "dispatch.contract_signed");
        } finally {
            org.mockito.Mockito.reset(opsOrderRepository);
        }
    }

    // ---------- 扫描件 ----------

    private static String opsScanPath(Accepted a) {
        return "/ops/supplier-orders/" + a.supplierOrderId() + "/contract-files";
    }

    private static String supplierScanPath(Accepted a) {
        return "/supplier/orders/" + a.supplierOrderId() + "/contract-files";
    }

    /** 两段式上传：申请地址 → PUT 字节 → complete。返回 complete 的结果。 */
    private JsonNode uploadScan(String base, String filename, byte[] bytes, String bearer) throws Exception {
        JsonNode ticket = post(base, new UploadBody(filename, "application/pdf"), bearer);
        putToUploadUrl(ticket.path("uploadUrl").asText(), bytes);
        return post(base + "/" + ticket.path("fileId").asText() + "/complete", null, bearer);
    }

    private JsonNode opsSupplierOrder(Accepted a) throws Exception {
        for (JsonNode so : get("/ops/ops-orders/" + a.opsOrderId(), ops).path("supplierOrders")) {
            if (so.path("id").asText().equals(a.supplierOrderId())) {
                return so;
            }
        }
        throw new AssertionError("supplier order not on the ops order: " + a.supplierOrderId());
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new java.util.ArrayList<>();
        node.propertyNames().forEach(names::add);
        return names;
    }

    private Accepted contracted(String tag) throws Exception {
        Accepted a = accepted(tag);
        ok(rawPost("/ops/supplier-orders/" + a.supplierOrderId() + "/contract", null, ops));
        return a;
    }

    // ---------- 场景搭建 ----------

    private record Customer(String token, UUID orgId) {
    }

    private record Supplier(String token, String orgId) {
    }

    private record Accepted(Supplier supplier, String opsOrderId, String supplierOrderId) {
    }

    /** 整张建单（2026-11-27）：名称、交期、收货地址、零件一次带上。 */
    private record OrderDraftBody(String title, LocalDate wantedDate, AddressBody shipTo, List<AddLineBody> lines) {
    }

    private static final AddressBody SHIP_TO = new AddressBody("DE", "Acme Receiving GmbH", "Bob Weber",
            "+49 30 1234567", "Hauptstr. 1", null, "Berlin", null, "10115");

    private record AddLineBody(String code, String name, int quantity, String material, String surfaceTreatment) {
    }

    private record UploadBody(String filename, String contentType) {
    }

    private record QuoteLineBody(UUID lineId, BigDecimal unitPriceCny) {
    }

    private record SendQuoteBody(String currency, String commitDate, List<QuoteLineBody> lines) {
    }

    private record MarkupBody(BigDecimal markupRate) {
    }

    private record DiscountBody(BigDecimal discountRate) {
    }

    private record ConfirmBody(UUID quoteId, LocalDate rateDate) {
    }

    private record InviteBody(String orgName, String email) {
    }

    private record InviteRegisterBody(String orgName, String displayName, String password) {
    }

    private record PublishBody(LocalDate supplierDueDate) {
    }

    /** 客户下单 → 报价 → 确认 → 运营组单挂市场 → 供应商接单。 */
    private Accepted accepted(String tag) throws Exception {
        Customer c = register(tag);
        String code = "CT-" + UUID.randomUUID().toString().substring(0, 8);
        JsonNode order = post("/customer/orders", new OrderDraftBody(null, LocalDate.now().plusDays(30), SHIP_TO,
                List.of(new AddLineBody(code, "Part " + code, 2, "AL6061", null))), c.token()).path("order");
        String orderId = order.path("id").asText();
        JsonNode line = order.path("lines").get(0);
        uploadPdf(c, line);
        ok(rawPost("/customer/orders/" + orderId + "/submit", null, c.token()));
        ok(exchange("/ops/customers/" + c.orgId() + "/markup", HttpMethod.PUT, new MarkupBody(BigDecimal.ONE), ops));
        ok(rawPost("/ops/customer-orders/" + orderId + "/quotes", new SendQuoteBody("EUR", LocalDate.now().plusDays(20).toString(),
                List.of(new QuoteLineBody(UUID.fromString(line.path("id").asText()), new BigDecimal("50.00")))), ops));
        JsonNode quote = get("/customer/orders/" + orderId + "/quote", c.token());
        ok(rawPost("/customer/orders/" + orderId + "/quote/confirm", new ConfirmBody(
                UUID.fromString(quote.path("id").asText()), LocalDate.parse(quote.path("rateDate").asText())),
                c.token()));

        Supplier s = supplier(tag, "0.8");
        String opsOrderId = post("/ops/ops-orders", null, ops).path("id").asText();
        ok(rawPost("/ops/dispatch/allocate", Map.of("customerOrderPartId", line.path("id").asText(),
                "parts", List.of(Map.of("opsOrderId", opsOrderId, "quantity", 2))), ops));
        ok(rawPost("/ops/ops-orders/" + opsOrderId + "/publish", new PublishBody(LocalDate.now().plusDays(10)), ops));
        String supplierOrderId = post("/supplier/offers/" + opsOrderId + "/accept", null, s.token()).path("id").asText();
        return new Accepted(s, opsOrderId, supplierOrderId);
    }

    private Supplier supplier(String tag, String discount) throws Exception {
        String email = "contract-" + tag + "-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        String token = post("/ops/supplier-invites", new InviteBody("Supplier " + tag, email), ops).path("token").asText();
        String orgId = post("/auth/supplier-invites/" + token + "/register",
                new InviteRegisterBody("Supplier " + tag, "Wang", "supplierpw1"), null).path("orgId").asText();
        ok(exchange("/ops/suppliers/" + orgId + "/discount", HttpMethod.PUT, new DiscountBody(new BigDecimal(discount)),
                ops));
        String access = post("/auth/login", new ExternalAuthController.ExternalLoginRequest(email, "supplierpw1"), null)
                .path("accessToken").asText();
        return new Supplier(access, orgId);
    }

    private Customer register(String tag) throws Exception {
        String email = "contract-" + tag + "-" + UUID.randomUUID() + "@example.com";
        JsonNode reg = post("/auth/register",
                new RegisterRequest(PartyType.CUSTOMER, "Acme " + tag, "DE", email, "password123", "Alice"), null);
        String token = post("/auth/login", new ExternalAuthController.ExternalLoginRequest(email, "password123"), null)
                .path("accessToken").asText();
        return new Customer(token, UUID.fromString(reg.path("orgId").asText()));
    }

    private String opsToken() throws Exception {
        String email = "contract-ops-" + UUID.randomUUID() + "@example.com";
        Organization internal = organizations.save(new Organization(Organization.Type.INTERNAL, "HQ contract", null));
        opsUsers.save(new OpsUser(internal.getId(), email, "Ops", passwordEncoder.encode("password123")));
        return post("/auth/internal/login", new OpsAuthController.OpsLoginRequest(email, "password123"), null)
                .path("accessToken").asText();
    }

    private void uploadPdf(Customer c, JsonNode line) throws Exception {
        JsonNode ticket = post("/customer/parts/" + line.path("partId").asText() + "/revisions/"
                + line.path("revision").path("id").asText() + "/files",
                new UploadBody("drawing.pdf", "application/pdf"), c.token());
        putToUploadUrl(ticket.path("uploadUrl").asText(), PDF);
        ok(rawPost("/customer/uploads/" + ticket.path("uploadId").asText() + "/complete", null, c.token()));
    }

    // ---------- HTTP helpers（返回 data 节点） ----------

    private record AddressBody(String country, String company, String contact, String phone, String line1,
                               String line2, String city, String region, String postalCode) {
    }

    private void ok(ResponseEntity<String> res) {
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(200);
    }

    private void assertBadRequest(ResponseEntity<String> res, String code) throws Exception {
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(400);
        assertThat(json.readTree(res.getBody()).path("message").asText()).isEqualTo(code);
    }

    private void assertConflict(ResponseEntity<String> res, String code) throws Exception {
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(409);
        assertThat(json.readTree(res.getBody()).path("message").asText()).isEqualTo(code);
    }

    private JsonNode post(String path, Object body, String bearer) throws Exception {
        ResponseEntity<String> res = rawPost(path, body, bearer);
        ok(res);
        return json.readTree(res.getBody()).path("data");
    }

    private JsonNode get(String path, String bearer) throws Exception {
        ResponseEntity<String> res = exchange(path, HttpMethod.GET, null, bearer);
        ok(res);
        return json.readTree(res.getBody()).path("data");
    }

    private ResponseEntity<String> rawPost(String path, Object body, String bearer) {
        return exchange(path, HttpMethod.POST, body, bearer);
    }

    private ResponseEntity<String> exchange(String path, HttpMethod method, Object body, String bearer) {
        HttpHeaders headers = new HttpHeaders();
        if (body != null) {
            headers.setContentType(MediaType.APPLICATION_JSON);
        }
        if (bearer != null) {
            headers.setBearerAuth(bearer);
        }
        return rest.exchange("http://localhost:" + port + path, method, new HttpEntity<>(body, headers), String.class);
    }

    /** 模拟浏览器直传：PUT 到签名地址（测试用的 memory 存储由 DevStorageController 接住）。 */
    private void putToUploadUrl(String uploadUrl, byte[] bytes) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        assertThat(rest.exchange("http://localhost:" + port + uploadUrl, HttpMethod.PUT,
                new HttpEntity<>(bytes, headers), String.class).getStatusCode().value()).isEqualTo(200);
    }
}
