package com.mfg.domain.order;

import com.mfg.common.security.PartyType;
import com.mfg.platform.auth.ExternalAuthController;
import com.mfg.platform.auth.OpsAuthController;
import com.mfg.platform.identity.OpsUser;
import com.mfg.platform.identity.OpsUserRepository;
import com.mfg.platform.identity.Organization;
import com.mfg.platform.identity.OrganizationRepository;
import com.mfg.platform.identity.dto.RegisterRequest;
import com.mfg.platform.storage.StorageService;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 生产进度 + 质检（2026-09-20 需求方拍板，设计文档 12 §1 §5 §7 §8）。
 *
 * <p>钉死的规则：
 * <ul>
 *   <li>报工只有<b>开工 / 完工</b>两个动作，不报件数；<b>整单全部完工才能发给平台</b>。</li>
 *   <li>质检按件数记：合格 N / 返工 M / 报废 K，三个数之和必须等于该行件数。</li>
 *   <li>部分返工 / 部分报废 = 拆行：原行留合格件，问题件另开一行，溯源两头都记。</li>
 *   <li>报废补料本轮只做<b>原厂重做</b>（同一家、不加钱）。</li>
 *   <li><b>数量守恒</b>：活跃件数 + 还没补料的报废件数 = 客户要的件数，每一步之后都成立。</li>
 *   <li>客户只看得到 待安排 / 进行中 / 已完成，看不到返工、报废、供应商。</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class ProductionFlowIT {

    /** 最小的合法 PNG 文件头（8 字节签名 + IHDR 块开头），tika 按它判成 image/png。 */
    private static final byte[] PNG = new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n',
            0, 0, 0, 0x0D, 'I', 'H', 'D', 'R', 0, 0, 0, 1, 0, 0, 0, 1, 8, 2, 0, 0, 0};
    private static final byte[] PDF =
            "%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n".getBytes(StandardCharsets.US_ASCII);
    private static final LocalDate RATE_DAY = LocalDate.of(2026, 9, 16);
    /** 快递物流必填承运商 + 运单号（2026-11-24 拍板）；每次发货都必填预计送达日期（2026-12-06）。 */
    private static final LocalDate TOMORROW = LocalDate.now(java.time.ZoneOffset.UTC).plusDays(1);
    private static final Object SHIP = courier("SF Express", "SF0000000001");

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StorageService storage;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private OrganizationRepository organizations;

    @Autowired
    private OpsUserRepository opsUsers;

    @Autowired
    private PasswordEncoder passwordEncoder;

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

    /** 开工 → 完工 → 发货 → 全部合格：一路顶到客户订单待发货。 */
    @Test
    void theOrderRunsFromStartToQcPassed() throws Exception {
        Signed s = signed("happy", 5);
        String line = lineId(s);

        JsonNode started = post(supplierLine(s, line) + "/start", null, s.supplier().token());
        assertThat(started.path("status").asText()).isEqualTo("IN_PRODUCTION");
        assertThat(lineOf(started, line).path("status").asText()).isEqualTo("IN_PRODUCTION");
        assertThat(customerLine(s).path("fulfillmentStatus").asText()).isEqualTo("IN_PROGRESS");

        JsonNode produced = post(supplierLine(s, line) + "/produced", null, s.supplier().token());
        assertThat(lineOf(produced, line).path("status").asText()).isEqualTo("PRODUCED");
        assertThat(produced.path("status").asText()).isEqualTo("IN_PRODUCTION");

        JsonNode shipped = post("/supplier/orders/" + s.supplierOrderId() + "/ship", SHIP, s.supplier().token());
        assertThat(shipped.path("status").asText()).isEqualTo("SHIPPED");
        assertThat(lineOf(shipped, line).path("status").asText()).isEqualTo("QC_PENDING");
        assertThat(customerOrder(s).path("status").asText()).isEqualTo("CONFIRMED");

        // 运营点「已收到」之前不能质检（2026-12-06）
        assertConflict(rawPost(opsLine(s, line) + "/qc", new QcBody(5, 0, 0), ops), "production.not_received");
        receiveAll(s);

        JsonNode qc = post(opsLine(s, line) + "/qc", new QcBody(5, 0, 0), ops);
        assertThat(qc.path("status").asText()).isEqualTo("FULFILLED");
        assertThat(opsLineOf(qc, line).path("status").asText()).isEqualTo("QC_PASSED");
        assertThat(get("/ops/ops-orders/" + s.opsOrderId(), ops).path("status").asText()).isEqualTo("FULFILLED");
        assertThat(customerOrder(s).path("status").asText()).isEqualTo("READY");
        assertThat(customerLine(s).path("fulfillmentStatus").asText()).isEqualTo("FULFILLED");
        assertConserved(s, 5);
    }

    /** 部分合格 + 部分返工 + 部分报废 → 原厂重做 → 全部合格。每一步之后数量都得守恒。 */
    @Test
    void partialReworkAndScrapSplitTheLineAndStayConserved() throws Exception {
        Signed s = signed("split", 5);
        String line = lineId(s);
        shipAll(s);

        JsonNode qc = post(opsLine(s, line) + "/qc", qc(s, line, 2, 2, 1), ops);
        assertThat(qc.path("status").asText()).isEqualTo("IN_PRODUCTION");
        assertConserved(s, 5);

        JsonNode passed = opsLineOf(qc, line);
        assertThat(passed.path("status").asText()).isEqualTo("QC_PASSED");
        assertThat(passed.path("quantity").asInt()).isEqualTo(2);

        List<JsonNode> children = childrenOf(qc, line);
        assertThat(children).hasSize(2);
        JsonNode rework = children.stream().filter(n -> n.path("status").asText().equals("PENDING")).findFirst()
                .orElseThrow();
        JsonNode scrap = children.stream().filter(n -> n.path("status").asText().equals("SCRAPPED")).findFirst()
                .orElseThrow();
        assertThat(rework.path("quantity").asInt()).isEqualTo(2);
        assertThat(scrap.path("quantity").asInt()).isEqualTo(1);

        // 客户这一步只看得到「进行中」，看不到返工 / 报废
        assertThat(customerLine(s).path("fulfillmentStatus").asText()).isEqualTo("IN_PROGRESS");
        assertThat(customerOrder(s).path("status").asText()).isEqualTo("CONFIRMED");

        // 报废件原厂重做：旧行接上溯源，新行从头再走
        JsonNode remade = post(opsLine(s, scrap.path("id").asText()) + "/remake", null, ops);
        assertThat(opsLineOf(remade, scrap.path("id").asText()).path("supersededBy").asText()).isNotEmpty();
        JsonNode remakeLine = childrenOf(remade, scrap.path("id").asText()).get(0);
        assertThat(remakeLine.path("status").asText()).isEqualTo("PENDING");
        assertThat(remakeLine.path("quantity").asInt()).isEqualTo(1);
        assertConserved(s, 5);

        // 两条新行做完再发一次，质检全过 → 整单完成
        for (String id : List.of(rework.path("id").asText(), remakeLine.path("id").asText())) {
            ok(rawPost(supplierLine(s, id) + "/start", null, s.supplier().token()));
            ok(rawPost(supplierLine(s, id) + "/produced", null, s.supplier().token()));
        }
        assertThat(post("/supplier/orders/" + s.supplierOrderId() + "/ship", SHIP, s.supplier().token())
                .path("status").asText()).isEqualTo("SHIPPED");
        receiveAll(s);
        ok(rawPost(opsLine(s, rework.path("id").asText()) + "/qc", new QcBody(2, 0, 0), ops));
        JsonNode done = post(opsLine(s, remakeLine.path("id").asText()) + "/qc", new QcBody(1, 0, 0), ops);
        assertThat(done.path("status").asText()).isEqualTo("FULFILLED");
        assertThat(customerOrder(s).path("status").asText()).isEqualTo("READY");
        assertConserved(s, 5);
    }

    /** 全部返工：原行件数不动（库里 quantity >= 1），状态改成「已被替代」。 */
    @Test
    void aFullyReworkedLineIsSuperseded() throws Exception {
        Signed s = signed("full-rework", 3);
        String line = lineId(s);
        shipAll(s);

        JsonNode qc = post(opsLine(s, line) + "/qc", qc(s, line, 0, 3, 0), ops);
        JsonNode old = opsLineOf(qc, line);
        assertThat(old.path("status").asText()).isEqualTo("SUPERSEDED");
        assertThat(old.path("quantity").asInt()).isEqualTo(3);
        assertThat(old.path("supersededBy").asText()).isNotEmpty();
        assertThat(childrenOf(qc, line)).hasSize(1);
        assertThat(childrenOf(qc, line).get(0).path("quantity").asInt()).isEqualTo(3);
        assertConserved(s, 3);
    }

    /** 守卫：没签字不能开工、不能跳步、没全完工不能发货、质检三个数必须凑齐。 */
    @Test
    void theGuardsRejectOutOfOrderActions() throws Exception {
        Accepted a = accepted("guards", 2);
        String pendingLine = firstLineId(a.supplierOrderId(), a.supplier().token());
        assertConflict(rawPost("/supplier/orders/" + a.supplierOrderId() + "/lines/" + pendingLine + "/start",
                null, a.supplier().token()), "production.order_not_signed");

        Signed s = signed("guards2", 2);
        String line = lineId(s);
        assertConflict(rawPost(supplierLine(s, line) + "/produced", null, s.supplier().token()),
                "production.line_not_started");
        assertConflict(rawPost("/supplier/orders/" + s.supplierOrderId() + "/ship", SHIP, s.supplier().token()),
                "production.lines_unfinished");
        ok(rawPost(supplierLine(s, line) + "/start", null, s.supplier().token()));
        assertConflict(rawPost(supplierLine(s, line) + "/start", null, s.supplier().token()),
                "production.line_not_pending");
        assertConflict(rawPost("/supplier/orders/" + s.supplierOrderId() + "/ship", SHIP, s.supplier().token()),
                "production.lines_unfinished");
        assertConflict(rawPost(opsLine(s, line) + "/qc", new QcBody(2, 0, 0), ops), "production.line_not_shipped");

        ok(rawPost(supplierLine(s, line) + "/produced", null, s.supplier().token()));
        ok(rawPost("/supplier/orders/" + s.supplierOrderId() + "/ship", SHIP, s.supplier().token()));
        receiveAll(s);
        assertThat(rawPost(opsLine(s, line) + "/qc", new QcBody(1, 0, 0), ops).getStatusCode().value()).isEqualTo(400);
        assertConflict(rawPost(opsLine(s, line) + "/remake", null, ops), "production.line_not_scrapped");
        ok(rawPost(opsLine(s, line) + "/qc", new QcBody(2, 0, 0), ops));
        assertConflict(rawPost("/supplier/orders/" + s.supplierOrderId() + "/ship", SHIP, s.supplier().token()),
                "production.nothing_to_ship");
    }

    /** 越权：别家供应商 404，客户碰不到供应商 / 运营端。 */
    @Test
    void otherPartiesCannotTouchTheOrder() throws Exception {
        Signed s = signed("authz", 2);
        String line = lineId(s);
        Supplier other = supplier("authz-other", "0.8");

        assertThat(rawPost(supplierLine(s, line) + "/start", null, other.token()).getStatusCode().value())
                .isEqualTo(404);
        assertThat(rawPost("/supplier/orders/" + s.supplierOrderId() + "/ship", SHIP, other.token())
                .getStatusCode().value()).isEqualTo(404);
        assertThat(rawPost(supplierLine(s, line) + "/start", null, s.customer().token()).getStatusCode().value())
                .isEqualTo(403);
        assertThat(rawPost(opsLine(s, line) + "/qc", new QcBody(2, 0, 0), s.supplier().token())
                .getStatusCode().value()).isEqualTo(403);
        assertThat(exchange("/ops/production", HttpMethod.GET, null, s.customer().token()).getStatusCode().value())
                .isEqualTo(403);
        // 别家的行挂在别家的单上：即使运营路径对，行不属于这张单也是 404
        assertThat(rawPost("/ops/supplier-orders/" + s.supplierOrderId() + "/lines/" + UUID.randomUUID() + "/qc",
                new QcBody(2, 0, 0), ops).getStatusCode().value()).isEqualTo(404);
    }

    /** 客户端只看得到折叠后的四态，响应里不该出现供应侧的任何东西。 */
    @Test
    void theCustomerNeverSeesTheSupplySideDetail() throws Exception {
        Signed s = signed("privacy", 4);
        String line = lineId(s);
        shipAll(s);
        ok(rawPost(opsLine(s, line) + "/qc", qc(s, line, 1, 2, 1), ops));

        ResponseEntity<String> res = exchange("/customer/orders/" + s.customerOrderId(), HttpMethod.GET, null,
                s.customer().token());
        ok(res);
        String body = res.getBody();
        assertThat(body).doesNotContain("SCRAPPED").doesNotContain("REWORK").doesNotContain("QC_")
                .doesNotContain("supplier").doesNotContain("Supplier");
        assertThat(json.readTree(body).path("data").path("lines").get(0).path("fulfillmentStatus").asText())
                .isEqualTo("IN_PROGRESS");
    }

    /** 并发：同一行两次开工、两次质检，各自只有一个能成。 */
    @Test
    void concurrentActionsOnTheSameLineOnlySucceedOnce() throws Exception {
        for (int round = 0; round < 5; round++) {
            Signed s = signed("race-" + round, 2);
            String line = lineId(s);
            assertThat(inParallel(() -> rawPost(supplierLine(s, line) + "/start", null, s.supplier().token())))
                    .isEqualTo(1);
            ok(rawPost(supplierLine(s, line) + "/produced", null, s.supplier().token()));
            ok(rawPost("/supplier/orders/" + s.supplierOrderId() + "/ship", SHIP, s.supplier().token()));
            receiveAll(s);
            QcBody judged = qc(s, line, 1, 1, 0);
            assertThat(inParallel(() -> rawPost(opsLine(s, line) + "/qc", judged, ops))).isEqualTo(1);
            assertConserved(s, 2);
        }
    }

    // ---------- 质检原因和附件（2026-12-23） ----------

    @Test
    void reworkAndScrapNeedAReasonAndAnAttachmentOfTheirOwn() throws Exception {
        Signed s = signed("qc-guard", 5);
        String line = lineId(s);
        shipAll(s);
        String qcPath = opsLine(s, line) + "/qc";
        String rework = uploadQcAttachment(s, line, "REWORK", "hole.pdf", PDF);
        String scrap = uploadQcAttachment(s, line, "SCRAP", "scratch.pdf", PDF);

        assertBadRequest(rawPost(qcPath, new QcBody(3, 2, 0, null, null, List.of(rework), List.of()), ops),
                "production.qc_reason_required");
        assertBadRequest(rawPost(qcPath, new QcBody(3, 2, 0, "  ", null, List.of(rework), List.of()), ops),
                "production.qc_reason_required");
        assertBadRequest(rawPost(qcPath, new QcBody(3, 2, 0, "offset", null, List.of(), List.of()), ops),
                "production.qc_attachment_required");
        assertBadRequest(rawPost(qcPath, new QcBody(4, 0, 1, null, "scratch", List.of(), List.of()), ops),
                "production.qc_attachment_required");
        // 件数是 0 的那一类不许带原因和附件
        assertBadRequest(rawPost(qcPath, new QcBody(3, 2, 0, "offset", "scratch", List.of(rework), List.of()), ops),
                "production.qc_record_not_allowed");
        assertBadRequest(rawPost(qcPath, new QcBody(3, 2, 0, "offset", null, List.of(rework), List.of(scrap)), ops),
                "production.qc_record_not_allowed");
        // 类别不对（报废的附件拿来当返工的）
        assertBadRequest(rawPost(qcPath, new QcBody(3, 2, 0, "offset", null, List.of(scrap), List.of()), ops),
                "production.qc_attachment_invalid");
        // 别的单、别的行的附件
        Signed other = signed("qc-guard-other", 2);
        String otherLine = lineId(other);
        shipAll(other);
        String foreign = uploadQcAttachment(other, otherLine, "REWORK", "other.pdf", PDF);
        assertBadRequest(rawPost(qcPath, new QcBody(3, 2, 0, "offset", null, List.of(foreign), List.of()), ops),
                "production.qc_attachment_invalid");
        assertBadRequest(rawPost(qcPath, new QcBody(3, 2, 0, "offset", null, List.of(UUID.randomUUID().toString()),
                List.of()), ops), "production.qc_attachment_invalid");
        // 上面一个都没成功：行还在待质检，全合格照样能判
        assertThat(opsLineOf(post(qcPath, new QcBody(5, 0, 0), ops), line).path("status").asText())
                .isEqualTo("QC_PASSED");
    }

    @Test
    void attachmentsMustBeAllowedFilesAndOnlyForALineAwaitingQc() throws Exception {
        Signed s = signed("qc-upload", 2);
        String line = lineId(s);
        String base = opsLine(s, line) + "/qc-attachments";
        // 还没发到平台：不能传
        assertConflict(rawPost(base, new QcAttachmentBody("REWORK", "a.pdf", "application/pdf"), ops),
                "production.line_not_shipped");
        shipAll(s);
        assertBadRequest(rawPost(base, new QcAttachmentBody("OTHER", "a.pdf", "application/pdf"), ops),
                "production.qc_attachment_category_invalid");
        assertBadRequest(rawPost(base, new QcAttachmentBody("REWORK", "a.exe", null), ops),
                "production.qc_attachment_type_not_allowed");
        JsonNode ticket = post(base, new QcAttachmentBody("REWORK", "a.pdf", "application/pdf"), ops);
        putToUploadUrl(ticket.path("uploadUrl").asText(), "not a pdf".getBytes(StandardCharsets.US_ASCII));
        assertBadRequest(rawPost(base + "/" + ticket.path("fileId").asText() + "/complete", null, ops),
                "production.qc_attachment_type_not_allowed");
        // 供应商传不了
        assertThat(rawPost(base, new QcAttachmentBody("REWORK", "a.pdf", "application/pdf"), s.supplier().token())
                .getStatusCode().value()).isEqualTo(403);
    }

    @Test
    void reasonsAndAttachmentsLandOnTheSplitLinesAndTheSupplierSeesThemAudited() throws Exception {
        Signed s = signed("qc-record", 5);
        String line = lineId(s);
        shipAll(s);
        String reworkFile = uploadQcAttachment(s, line, "REWORK", "hole-1.pdf", PDF);
        String reworkFile2 = uploadQcAttachment(s, line, "REWORK", "marked-drawing.pdf", PDF);
        String scrapFile = uploadQcAttachment(s, line, "SCRAP", "scratch.pdf", PDF);

        JsonNode qc = post(opsLine(s, line) + "/qc", new QcBody(2, 2, 1, " hole offset 0.2mm ", "surface scratch",
                List.of(reworkFile, reworkFile2), List.of(scrapFile)), ops);
        String reworkLine = childrenOf(qc, line).stream().filter(n -> n.path("status").asText().equals("PENDING"))
                .findFirst().orElseThrow().path("id").asText();
        String scrapLine = childrenOf(qc, line).stream().filter(n -> n.path("status").asText().equals("SCRAPPED"))
                .findFirst().orElseThrow().path("id").asText();

        // 合格的原行没有记录；原因写在拆出来的那一行上
        assertThat(qcRecordOf(qc, line)).isNull();
        JsonNode r = qcRecordOf(qc, reworkLine);
        assertThat(r.path("category").asText()).isEqualTo("REWORK");
        assertThat(r.path("reason").asText()).isEqualTo("hole offset 0.2mm");
        assertThat(r.path("attachments")).hasSize(2);
        assertThat(r.path("attachments").get(0).path("originalFilename").asText()).isEqualTo("hole-1.pdf");
        JsonNode sr = qcRecordOf(qc, scrapLine);
        assertThat(sr.path("category").asText()).isEqualTo("SCRAP");
        assertThat(sr.path("reason").asText()).isEqualTo("surface scratch");
        assertThat(sr.path("attachments").get(0).path("id").asText()).isEqualTo(scrapFile);

        // 供应商看得到一样的记录
        JsonNode mine = get("/supplier/orders/" + s.supplierOrderId(), s.supplier().token());
        assertThat(qcRecordOf(mine, reworkLine).path("reason").asText()).isEqualTo("hole offset 0.2mm");
        assertThat(qcRecordOf(mine, scrapLine).path("attachments")).hasSize(1);
        assertThat(fieldNames(qcRecordOf(mine, scrapLine).path("attachments").get(0)))
                .containsExactlyInAnyOrder("id", "originalFilename");

        // 下载：本供应商、运营都能，各落审计；别家供应商 404
        String supplierUrl = "/supplier/orders/" + s.supplierOrderId() + "/qc-attachments/" + scrapFile + "/url";
        assertThat(get(supplierUrl, s.supplier().token()).path("url").asText()).isNotEmpty();
        assertThat(get("/ops/supplier-orders/" + s.supplierOrderId() + "/qc-attachments/" + scrapFile + "/url", ops)
                .path("url").asText()).isNotEmpty();
        Supplier stranger = supplier("qc-stranger", "0.8");
        assertThat(exchange(supplierUrl, HttpMethod.GET, null, stranger.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(jdbc.queryForObject("select count(*) from qc_attachment_access_log where attachment_id = ?::uuid"
                + " and accessor_party_type = 'SUPPLIER'", Integer.class, scrapFile)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from qc_attachment_access_log where attachment_id = ?::uuid"
                + " and accessor_party_type = 'OPERATOR'", Integer.class, scrapFile)).isEqualTo(1);

        // 用过的附件不能再挂到下一次质检
        ok(rawPost(supplierLine(s, reworkLine) + "/start", null, s.supplier().token()));
        ok(rawPost(supplierLine(s, reworkLine) + "/produced", null, s.supplier().token()));
        ok(rawPost("/supplier/orders/" + s.supplierOrderId() + "/ship", SHIP, s.supplier().token()));
        receiveAll(s);
        assertBadRequest(rawPost(opsLine(s, reworkLine) + "/qc", new QcBody(0, 2, 0, "again", null,
                List.of(reworkFile), List.of()), ops), "production.qc_attachment_invalid");
        // 报废件原厂重做：新行不带原来的原因
        JsonNode remade = post(opsLine(s, scrapLine) + "/remake", null, ops);
        assertThat(qcRecordOf(remade, childrenOf(remade, scrapLine).get(0).path("id").asText())).isNull();
    }

    // ---------- 发货（2026-11-24 拍板） ----------

    /** 供应商发给平台：承运商 + 运单号必填；返工后再发一次，两批的单号都留着，各自记着发了哪几行。 */
    @Test
    void supplierShipNeedsCarrierAndTrackingAndKeepsEveryBatch() throws Exception {
        Signed s = signed("ship-batches", 4);
        String line = lineId(s);
        ok(rawPost(supplierLine(s, line) + "/start", null, s.supplier().token()));
        ok(rawPost(supplierLine(s, line) + "/produced", null, s.supplier().token()));
        String ship = "/supplier/orders/" + s.supplierOrderId() + "/ship";
        assertThat(rawPost(ship, null, s.supplier().token()).getStatusCode().value()).isEqualTo(400);
        assertBadRequest(rawPost(ship, courier(" ", "SF1"), s.supplier().token()), "production.ship_courier_fields");
        assertBadRequest(rawPost(ship, courier("SF", ""), s.supplier().token()), "production.ship_courier_fields");
        assertThat(rawPost(ship, new SupplierShipBody("COURIER", "SF", "SF1", null, null, null),
                s.supplier().token()).getStatusCode().value()).isEqualTo(400);

        JsonNode first = post(ship, courier("SF Express", "SF001"), s.supplier().token());
        assertThat(first.path("shipments")).hasSize(1);
        assertThat(first.path("shipments").get(0).path("method").asText()).isEqualTo("COURIER");
        assertThat(first.path("shipments").get(0).path("carrier").asText()).isEqualTo("SF Express");
        assertThat(first.path("shipments").get(0).path("trackingNo").asText()).isEqualTo("SF001");
        assertThat(first.path("shipments").get(0).path("expectedArrivalDate").asText())
                .isEqualTo(TOMORROW.toString());
        assertThat(first.path("shipments").get(0).path("lineIds").get(0).asText()).isEqualTo(line);

        receiveAll(s);
        JsonNode qc = post(opsLine(s, line) + "/qc", qc(s, line, 2, 2, 0), ops);
        String rework = childrenOf(qc, line).get(0).path("id").asText();
        ok(rawPost(supplierLine(s, rework) + "/start", null, s.supplier().token()));
        ok(rawPost(supplierLine(s, rework) + "/produced", null, s.supplier().token()));
        JsonNode second = post(ship, courier("JD Logistics", "JD002"), s.supplier().token());
        assertThat(second.path("shipments")).hasSize(2);
        assertThat(second.path("shipments").get(1).path("trackingNo").asText()).isEqualTo("JD002");
        assertThat(second.path("shipments").get(1).path("lineIds").get(0).asText()).isEqualTo(rework);

        receiveAll(s);
        JsonNode opsView = post(opsLine(s, rework) + "/qc", new QcBody(2, 0, 0), ops);
        assertThat(opsView.path("shipments")).hasSize(2);
        assertThat(opsView.path("shipments").get(0).path("trackingNo").asText()).isEqualTo("SF001");
        assertConserved(s, 4);
    }

    /**
     * 自送（2026-12-06）：送货人 + 电话必填，不要承运商 / 运单号；预计送达不能早于今天。
     * 运营按批次点「已收到」，只能点一次；供应商看得到收货时间，看不到是谁点的。
     */
    @Test
    void selfDeliveryNeedsDriverAndOpsReceivesEachBatchOnce() throws Exception {
        Signed s = signed("ship-self", 3);
        String line = lineId(s);
        ok(rawPost(supplierLine(s, line) + "/start", null, s.supplier().token()));
        ok(rawPost(supplierLine(s, line) + "/produced", null, s.supplier().token()));
        String ship = "/supplier/orders/" + s.supplierOrderId() + "/ship";

        assertBadRequest(rawPost(ship, self("Zhang San", " "), s.supplier().token()), "production.ship_self_fields");
        assertBadRequest(rawPost(ship, self("", "13800000000"), s.supplier().token()), "production.ship_self_fields");
        assertBadRequest(rawPost(ship, new SupplierShipBody("SELF", null, null, "Zhang San", "13800000000",
                LocalDate.now(java.time.ZoneOffset.UTC).minusDays(5)), s.supplier().token()),
                "production.arrival_in_past");
        assertThat(rawPost(ship, new SupplierShipBody("PIGEON", null, null, "Zhang San", "13800000000", TOMORROW),
                s.supplier().token()).getStatusCode().value()).isEqualTo(400);

        JsonNode shipped = post(ship, self(" Zhang San ", " 13800000000 "), s.supplier().token());
        JsonNode batch = shipped.path("shipments").get(0);
        assertThat(batch.path("method").asText()).isEqualTo("SELF");
        assertThat(batch.path("driverName").asText()).isEqualTo("Zhang San");
        assertThat(batch.path("driverPhone").asText()).isEqualTo("13800000000");
        assertThat(batch.path("carrier").isNull() || batch.path("carrier").isMissingNode()).isTrue();
        assertThat(batch.path("receivedAt").isNull() || batch.path("receivedAt").isMissingNode()).isTrue();
        String receive = "/ops/supplier-orders/" + s.supplierOrderId() + "/shipments/"
                + batch.path("id").asText() + "/receive";

        assertThat(rawPost(receive, null, s.supplier().token()).getStatusCode().value()).isEqualTo(403);
        assertThat(rawPost("/ops/supplier-orders/" + s.supplierOrderId() + "/shipments/" + UUID.randomUUID()
                + "/receive", null, ops).getStatusCode().value()).isEqualTo(404);
        JsonNode received = post(receive, null, ops);
        assertThat(received.path("shipments").get(0).path("receivedAt").asText()).isNotEmpty();
        assertConflict(rawPost(receive, null, ops), "production.already_received");

        ResponseEntity<String> supplierView = exchange("/supplier/orders/" + s.supplierOrderId(), HttpMethod.GET,
                null, s.supplier().token());
        ok(supplierView);
        assertThat(json.readTree(supplierView.getBody()).path("data").path("shipments").get(0)
                .path("receivedAt").asText()).isNotEmpty();
        assertThat(supplierView.getBody()).doesNotContain("receivedBy");

        ok(rawPost(opsLine(s, line) + "/qc", new QcBody(3, 0, 0), ops));
        assertConserved(s, 3);
    }

    /**
     * 发货字段的边界（2026-12-06）：发货方式只认 COURIER / SELF；预计送达按 UTC 今天算、往前容一天
     * （东八区的供应商早上发货时 UTC 还是昨天），再往前就拒；送货人 100 字、电话 50 字为上限。
     */
    @Test
    void shipChecksMethodArrivalWindowAndFieldLengths() throws Exception {
        LocalDate today = LocalDate.now(java.time.ZoneOffset.UTC);
        Signed s = signed("ship-edge", 2);
        String line = lineId(s);
        ok(rawPost(supplierLine(s, line) + "/start", null, s.supplier().token()));
        ok(rawPost(supplierLine(s, line) + "/produced", null, s.supplier().token()));
        String ship = "/supplier/orders/" + s.supplierOrderId() + "/ship";

        assertBadRequest(rawPost(ship, new SupplierShipBody("PIGEON", null, null, "Zhang San", "13800000000", TOMORROW),
                s.supplier().token()), "production.ship_method_invalid");
        assertBadRequest(rawPost(ship, new SupplierShipBody("SELF", null, null, "Zhang San", "13800000000",
                today.minusDays(2)), s.supplier().token()), "production.arrival_in_past");
        assertThat(rawPost(ship, self("x".repeat(101), "13800000000"), s.supplier().token())
                .getStatusCode().value()).isEqualTo(400);
        assertThat(rawPost(ship, self("Zhang San", "1".repeat(51)), s.supplier().token())
                .getStatusCode().value()).isEqualTo(400);
        assertThat(get("/supplier/orders/" + s.supplierOrderId(), s.supplier().token()).path("shipments")).isEmpty();

        JsonNode yesterday = post(ship, new SupplierShipBody("SELF", null, null, "x".repeat(100), "1".repeat(50),
                today.minusDays(1)), s.supplier().token());
        assertThat(yesterday.path("shipments").get(0).path("expectedArrivalDate").asText())
                .isEqualTo(today.minusDays(1).toString());

        Signed t = signed("ship-today", 1);
        String tl = lineId(t);
        ok(rawPost(supplierLine(t, tl) + "/start", null, t.supplier().token()));
        ok(rawPost(supplierLine(t, tl) + "/produced", null, t.supplier().token()));
        JsonNode sameDay = post("/supplier/orders/" + t.supplierOrderId() + "/ship",
                new SupplierShipBody("COURIER", "SF", "SF9", null, null, today), t.supplier().token());
        assertThat(sameDay.path("shipments").get(0).path("expectedArrivalDate").asText()).isEqualTo(today.toString());
    }

    /** 收货的批次必须挂在路径里那张供应商订单下：拿别的单的批次 id 去点，一律 404，那一批也不会被记成已收到。 */
    @Test
    void receivingAShipmentThroughAnotherOrdersPathIsNotFound() throws Exception {
        Signed a = signed("recv-a", 1);
        Signed b = signed("recv-b", 1);
        for (Signed s : List.of(a, b)) {
            String l = lineId(s);
            ok(rawPost(supplierLine(s, l) + "/start", null, s.supplier().token()));
            ok(rawPost(supplierLine(s, l) + "/produced", null, s.supplier().token()));
            ok(rawPost("/supplier/orders/" + s.supplierOrderId() + "/ship", SHIP, s.supplier().token()));
        }
        String bShipment = get("/supplier/orders/" + b.supplierOrderId(), b.supplier().token())
                .path("shipments").get(0).path("id").asText();

        assertThat(rawPost("/ops/supplier-orders/" + a.supplierOrderId() + "/shipments/" + bShipment + "/receive",
                null, ops).getStatusCode().value()).isEqualTo(404);
        JsonNode bBatch = get("/supplier/orders/" + b.supplierOrderId(), b.supplier().token()).path("shipments").get(0);
        assertThat(bBatch.path("receivedAt").isNull() || bBatch.path("receivedAt").isMissingNode()).isTrue();
        assertConflict(rawPost(opsLine(b, lineId(b)) + "/qc", new QcBody(1, 0, 0), ops), "production.not_received");
    }

    /** 两个运营同时点同一批「已收到」：只有一个成功，收货时间只记一次。 */
    @Test
    void twoOperatorsReceivingTheSameShipmentAtOnceOnlyOneWins() throws Exception {
        for (int round = 0; round < 3; round++) {
            Signed s = signed("recv-race-" + round, 1);
            String l = lineId(s);
            ok(rawPost(supplierLine(s, l) + "/start", null, s.supplier().token()));
            ok(rawPost(supplierLine(s, l) + "/produced", null, s.supplier().token()));
            String id = post("/supplier/orders/" + s.supplierOrderId() + "/ship", SHIP, s.supplier().token())
                    .path("shipments").get(0).path("id").asText();
            String receive = "/ops/supplier-orders/" + s.supplierOrderId() + "/shipments/" + id + "/receive";
            assertThat(inParallel(() -> rawPost(receive, null, ops))).as("round %d", round).isEqualTo(1);
        }
    }

    /** 客户端看不到供应商怎么发的货：送货人、电话、预计送达都不出现在客户的订单响应里（客户自己的 receivedAt 是平台发给客户那一段，另一回事）。 */
    @Test
    void theCustomerNeverSeesHowTheSupplierShipped() throws Exception {
        Signed s = signed("ship-privacy", 1);
        String l = lineId(s);
        ok(rawPost(supplierLine(s, l) + "/start", null, s.supplier().token()));
        ok(rawPost(supplierLine(s, l) + "/produced", null, s.supplier().token()));
        ok(rawPost("/supplier/orders/" + s.supplierOrderId() + "/ship", self("Driver Zhou", "13912345678"),
                s.supplier().token()));
        receiveAll(s);

        ResponseEntity<String> res = exchange("/customer/orders/" + s.customerOrderId(), HttpMethod.GET, null,
                s.customer().token());
        ok(res);
        assertThat(res.getBody()).doesNotContain("Driver Zhou").doesNotContain("13912345678")
                .doesNotContain("driver").doesNotContain("expectedArrival");
    }

    /** 运营整单发给客户（承运商 + 运单号必填，只有待发货的单能发）→ 客户确认收货 → 已完成。 */
    @Test
    void opsShipsTheReadyOrderAndTheCustomerConfirmsReceipt() throws Exception {
        Signed s = signed("ship-customer", 2);
        String line = lineId(s);
        String ship = "/ops/customer-orders/" + s.customerOrderId() + "/ship";
        String confirm = "/customer/orders/" + s.customerOrderId() + "/confirm-receipt";
        shipAll(s);
        assertConflict(rawPost(ship, new ShipBody("DHL", "DHL1"), ops), "order.not_ready");
        ok(rawPost(opsLine(s, line) + "/qc", new QcBody(2, 0, 0), ops));
        assertThat(customerOrder(s).path("status").asText()).isEqualTo("READY");
        assertConflict(rawPost(confirm, null, s.customer().token()), "order.not_shipped");

        assertThat(rawPost(ship, null, ops).getStatusCode().value()).isEqualTo(400);
        assertThat(rawPost(ship, new ShipBody("DHL", " "), ops).getStatusCode().value()).isEqualTo(400);
        assertThat(rawPost(ship, new ShipBody("DHL", "DHL1"), s.customer().token()).getStatusCode().value())
                .isEqualTo(403);
        JsonNode shipped = post(ship, new ShipBody(" DHL Express ", " 1234567890 "), ops);
        assertThat(shipped.path("status").asText()).isEqualTo("SHIPPED");
        assertThat(shipped.path("shipment").path("carrier").asText()).isEqualTo("DHL Express");
        assertConflict(rawPost(ship, new ShipBody("DHL", "DHL2"), ops), "order.not_ready");

        JsonNode seen = customerOrder(s);
        assertThat(seen.path("status").asText()).isEqualTo("SHIPPED");
        assertThat(seen.path("shipment").path("carrier").asText()).isEqualTo("DHL Express");
        assertThat(seen.path("shipment").path("trackingNo").asText()).isEqualTo("1234567890");
        assertThat(seen.path("shipment").path("shippedAt").asText()).isNotEmpty();
        assertThat(seen.path("shipment").path("receivedAt").isMissingNode()
                || seen.path("shipment").path("receivedAt").isNull()).isTrue();
        // 发货人是谁不对客户暴露（白名单）
        assertThat(seen.toString()).doesNotContain("shippedBy");

        Customer other = register("ship-customer-other");
        assertThat(rawPost(confirm, null, other.token()).getStatusCode().value()).isEqualTo(404);
        JsonNode done = post(confirm, null, s.customer().token());
        assertThat(done.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(done.path("shipment").path("receivedAt").asText()).isNotEmpty();
        assertConflict(rawPost(confirm, null, s.customer().token()), "order.not_shipped");
        assertThat(get("/ops/customer-orders/" + s.customerOrderId(), ops).path("status").asText())
                .isEqualTo("COMPLETED");
    }

    /**
     * 随货文件：运营在待发货 / 已发货时上传（PDF / JPG / PNG，按内容判），客户确认收货后不能再传；
     * 客户只看得到传完的；每签发一次下载链接落一行审计，别家客户 404 且不落审计。
     */
    @Test
    void shippingDocumentsAreUploadedByOpsAndAuditedOnDownload() throws Exception {
        Signed s = signed("ship-docs", 1);
        String line = lineId(s);
        String docs = "/ops/customer-orders/" + s.customerOrderId() + "/documents";
        shipAll(s);
        assertConflict(rawPost(docs, new DocumentUploadBody("qc.pdf", "application/pdf"), ops),
                "order.documents_locked");
        ok(rawPost(opsLine(s, line) + "/qc", new QcBody(1, 0, 0), ops));

        assertThat(rawPost(docs, new DocumentUploadBody("model.step", null), ops).getStatusCode().value())
                .isEqualTo(400);
        String docId = uploadDocument(s, "qc-report.pdf", PDF);
        String fake = post(docs, new DocumentUploadBody("fake.pdf", "application/pdf"), ops).path("fileId").asText();
        storage.put(documentKey(fake), new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8)), 5,
                "application/pdf");
        assertThat(rawPost(docs + "/" + fake + "/complete", null, ops).getStatusCode().value()).isEqualTo(400);

        JsonNode seen = customerOrder(s);
        assertThat(seen.path("documents")).hasSize(1);
        assertThat(seen.path("documents").get(0).path("originalFilename").asText()).isEqualTo("qc-report.pdf");
        assertThat(seen.toString()).doesNotContain("storageKey").doesNotContain("uploadedBy");

        String customerUrl = "/customer/orders/" + s.customerOrderId() + "/documents/" + docId + "/view-url";
        assertThat(get(customerUrl, s.customer().token()).path("url").asText()).isNotEmpty();
        assertThat(auditRows(docId, "CUSTOMER")).isEqualTo(1);
        Customer other = register("ship-docs-other");
        assertThat(exchange(customerUrl, HttpMethod.GET, null, other.token()).getStatusCode().value()).isEqualTo(404);
        assertThat(exchange("/customer/orders/" + s.customerOrderId() + "/documents/" + fake + "/view-url",
                HttpMethod.GET, null, s.customer().token()).getStatusCode().value()).isEqualTo(404);
        assertThat(get(docs + "/" + docId + "/view-url", ops).path("url").asText()).isNotEmpty();
        assertThat(auditRows(docId, "CUSTOMER")).isEqualTo(1);
        assertThat(auditRows(docId, "OPERATOR")).isEqualTo(1);

        ok(rawPost("/ops/customer-orders/" + s.customerOrderId() + "/ship", new ShipBody("UPS", "1Z999"), ops));
        uploadDocument(s, "material-cert.png", PNG);
        assertThat(customerOrder(s).path("documents")).hasSize(2);
        ok(rawPost("/customer/orders/" + s.customerOrderId() + "/confirm-receipt", null, s.customer().token()));
        assertConflict(rawPost(docs, new DocumentUploadBody("late.pdf", "application/pdf"), ops),
                "order.documents_locked");
    }

    private String uploadDocument(Signed s, String filename, byte[] bytes) throws Exception {
        String docs = "/ops/customer-orders/" + s.customerOrderId() + "/documents";
        String id = post(docs, new DocumentUploadBody(filename, null), ops).path("fileId").asText();
        storage.put(documentKey(id), new ByteArrayInputStream(bytes), bytes.length, "application/octet-stream");
        assertThat(post(docs + "/" + id + "/complete", null, ops).path("uploadStatus").asText())
                .isEqualTo("COMPLETED");
        return id;
    }

    private String documentKey(String documentId) {
        return jdbc.queryForObject("select storage_key from customer_order_document where id = ?", String.class,
                UUID.fromString(documentId));
    }

    private int auditRows(String documentId, String party) {
        Integer n = jdbc.queryForObject("select count(*) from customer_order_document_access_log"
                + " where document_id = ? and accessor_party_type = ?", Integer.class, UUID.fromString(documentId), party);
        return n == null ? 0 : n;
    }

    // ---------- 断言 ----------

    /** 数量守恒：活跃件数 + 还没补料的报废件数 = 客户要的件数（设计文档 12 §5）。 */
    private void assertConserved(Signed s, int expected) {
        Integer sum = jdbc.queryForObject(
                "select coalesce(sum(sp.quantity), 0) from supplier_order_part sp"
                        + " join ops_order_part op on op.id = sp.upstream_part_id"
                        + " where op.upstream_part_id = ?"
                        + " and sp.fulfillment_status not in ('SUPERSEDED', 'CANCELLED')"
                        + " and not (sp.fulfillment_status = 'SCRAPPED' and sp.superseded_by is not null)",
                Integer.class, UUID.fromString(s.customerOrderPartId()));
        assertThat(sum).isEqualTo(expected);
    }

    private int inParallel(Callable<ResponseEntity<String>> call) throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            List<Future<ResponseEntity<String>>> futures = List.of(pool.submit(call), pool.submit(call));
            int okCount = 0;
            for (Future<ResponseEntity<String>> f : futures) {
                if (f.get().getStatusCode().value() == 200) {
                    okCount++;
                }
            }
            return okCount;
        }
    }

    // ---------- 场景搭建 ----------

    private record Customer(String token, UUID orgId) {
    }

    private record Supplier(String token, String orgId) {
    }

    private record Accepted(Customer customer, Supplier supplier, String customerOrderId, String customerOrderPartId,
                            String opsOrderId, String supplierOrderId) {
    }

    private record Signed(Customer customer, Supplier supplier, String customerOrderId, String customerOrderPartId,
                          String opsOrderId, String supplierOrderId) {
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

    /** 有返工 / 报废时要带原因和附件（2026-12-23）；全合格时只给三个数。 */
    private record QcBody(int pass, int rework, int scrap, String reworkReason, String scrapReason,
                          List<String> reworkAttachmentIds, List<String> scrapAttachmentIds) {
        QcBody(int pass, int rework, int scrap) {
            this(pass, rework, scrap, null, null, List.of(), List.of());
        }
    }

    private record QcAttachmentBody(String category, String filename, String contentType) {
    }

    /** 判定体：返工 / 报废件数不为 0 的那一类，各传一个附件、写一句原因。 */
    private QcBody qc(Signed s, String line, int pass, int rework, int scrap) throws Exception {
        List<String> reworkIds = rework > 0 ? List.of(uploadQcAttachment(s, line, "REWORK", "rework.pdf", PDF)) : List.of();
        List<String> scrapIds = scrap > 0 ? List.of(uploadQcAttachment(s, line, "SCRAP", "scrap.pdf", PDF)) : List.of();
        return new QcBody(pass, rework, scrap, rework > 0 ? "hole offset 0.2mm" : null,
                scrap > 0 ? "surface scratch" : null, reworkIds, scrapIds);
    }

    /** 运营给这一行传一个质检附件（两段式），返回附件 id。 */
    private String uploadQcAttachment(Signed s, String line, String category, String filename, byte[] bytes)
            throws Exception {
        String base = opsLine(s, line) + "/qc-attachments";
        JsonNode ticket = post(base, new QcAttachmentBody(category, filename, "application/pdf"), ops);
        putToUploadUrl(ticket.path("uploadUrl").asText(), bytes);
        String id = ticket.path("fileId").asText();
        ok(rawPost(base + "/" + id + "/complete", null, ops));
        return id;
    }

    private JsonNode qcRecordOf(JsonNode orderView, String lineId) {
        for (JsonNode r : orderView.path("qcRecords")) {
            if (r.path("lineId").asText().equals(lineId)) {
                return r;
            }
        }
        return null;
    }

    private record ShipBody(String carrier, String trackingNo) {
    }

    private record SupplierShipBody(String method, String carrier, String trackingNo, String driverName,
                                    String driverPhone, LocalDate expectedArrivalDate) {
    }

    private static SupplierShipBody courier(String carrier, String trackingNo) {
        return new SupplierShipBody("COURIER", carrier, trackingNo, null, null, TOMORROW);
    }

    private static SupplierShipBody self(String driverName, String driverPhone) {
        return new SupplierShipBody("SELF", null, null, driverName, driverPhone, TOMORROW);
    }

    private record DocumentUploadBody(String filename, String contentType) {
    }

    private Signed signed(String tag, int quantity) throws Exception {
        Accepted a = accepted(tag, quantity);
        ok(rawPost("/ops/supplier-orders/" + a.supplierOrderId() + "/contract", null, ops));
        // 线下签完，运营传扫描件就算签（2026-12-23）
        String scans = "/ops/supplier-orders/" + a.supplierOrderId() + "/contract-files";
        JsonNode ticket = post(scans, new DocumentUploadBody("contract.pdf", "application/pdf"), ops);
        putToUploadUrl(ticket.path("uploadUrl").asText(), PDF);
        ok(rawPost(scans + "/" + ticket.path("fileId").asText() + "/complete", null, ops));
        return new Signed(a.customer(), a.supplier(), a.customerOrderId(), a.customerOrderPartId(), a.opsOrderId(),
                a.supplierOrderId());
    }

    /** 客户下单 → 报价 → 确认 → 运营组单挂市场 → 供应商接单。 */
    private Accepted accepted(String tag, int quantity) throws Exception {
        Customer c = register(tag);
        String code = "PR-" + UUID.randomUUID().toString().substring(0, 8);
        JsonNode order = post("/customer/orders", new OrderDraftBody(null, LocalDate.now().plusDays(30), SHIP_TO,
                List.of(new AddLineBody(code, "Part " + code, quantity, "AL6061", null))), c.token()).path("order");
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
                "parts", List.of(Map.of("opsOrderId", opsOrderId, "quantity", quantity))), ops));
        ok(rawPost("/ops/ops-orders/" + opsOrderId + "/publish", new PublishBody(LocalDate.now().plusDays(10)), ops));
        String supplierOrderId = post("/supplier/offers/" + opsOrderId + "/accept", null, s.token()).path("id").asText();
        return new Accepted(c, s, orderId, line.path("id").asText(), opsOrderId, supplierOrderId);
    }

    private Supplier supplier(String tag, String discount) throws Exception {
        String email = "prod-" + tag + "-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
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
        String email = "prod-" + tag + "-" + UUID.randomUUID() + "@example.com";
        JsonNode reg = post("/auth/register",
                new RegisterRequest(PartyType.CUSTOMER, "Acme " + tag, "DE", email, "password123", "Alice"), null);
        String token = post("/auth/login", new ExternalAuthController.ExternalLoginRequest(email, "password123"), null)
                .path("accessToken").asText();
        return new Customer(token, UUID.fromString(reg.path("orgId").asText()));
    }

    private String opsToken() throws Exception {
        String email = "prod-ops-" + UUID.randomUUID() + "@example.com";
        Organization internal = organizations.save(new Organization(Organization.Type.INTERNAL, "HQ prod", null));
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

    /** 把整单做完并发给平台。 */
    private void shipAll(Signed s) throws Exception {
        for (JsonNode l : get("/supplier/orders/" + s.supplierOrderId(), s.supplier().token()).path("lines")) {
            if (l.path("status").asText().equals("PENDING")) {
                ok(rawPost(supplierLine(s, l.path("id").asText()) + "/start", null, s.supplier().token()));
                ok(rawPost(supplierLine(s, l.path("id").asText()) + "/produced", null, s.supplier().token()));
            }
        }
        ok(rawPost("/supplier/orders/" + s.supplierOrderId() + "/ship", SHIP, s.supplier().token()));
        receiveAll(s);
    }

    /** 运营把还没收的批次全部点「已收到」。 */
    private void receiveAll(Signed s) throws Exception {
        for (JsonNode b : get("/supplier/orders/" + s.supplierOrderId(), s.supplier().token()).path("shipments")) {
            if (b.path("receivedAt").isNull() || b.path("receivedAt").isMissingNode()) {
                ok(rawPost("/ops/supplier-orders/" + s.supplierOrderId() + "/shipments/" + b.path("id").asText()
                        + "/receive", null, ops));
            }
        }
    }

    // ---------- 取数 ----------

    private String supplierLine(Signed s, String lineId) {
        return "/supplier/orders/" + s.supplierOrderId() + "/lines/" + lineId;
    }

    private String opsLine(Signed s, String lineId) {
        return "/ops/supplier-orders/" + s.supplierOrderId() + "/lines/" + lineId;
    }

    private String lineId(Signed s) throws Exception {
        return firstLineId(s.supplierOrderId(), s.supplier().token());
    }

    private String firstLineId(String supplierOrderId, String supplierToken) throws Exception {
        return get("/supplier/orders/" + supplierOrderId, supplierToken).path("lines").get(0).path("id").asText();
    }

    private JsonNode lineOf(JsonNode supplierOrderView, String lineId) {
        for (JsonNode l : supplierOrderView.path("lines")) {
            if (l.path("id").asText().equals(lineId)) {
                return l;
            }
        }
        throw new AssertionError("line not found: " + lineId);
    }

    private JsonNode opsLineOf(JsonNode productionOrder, String lineId) {
        return lineOf(productionOrder, lineId);
    }

    /** 这一行拆出来的新行（按 replacesPartId 找）。 */
    private List<JsonNode> childrenOf(JsonNode productionOrder, String lineId) {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode l : productionOrder.path("lines")) {
            if (l.path("replacesPartId").asText().equals(lineId)) {
                out.add(l);
            }
        }
        return out;
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.propertyNames().forEach(names::add);
        return names;
    }

    private JsonNode customerOrder(Signed s) throws Exception {
        return get("/customer/orders/" + s.customerOrderId(), s.customer().token());
    }

    private JsonNode customerLine(Signed s) throws Exception {
        for (JsonNode l : customerOrder(s).path("lines")) {
            if (l.path("id").asText().equals(s.customerOrderPartId())) {
                return l;
            }
        }
        throw new AssertionError("customer line not found");
    }

    // ---------- HTTP helpers（返回 data 节点） ----------

    private record AddressBody(String country, String company, String contact, String phone, String line1,
                               String line2, String city, String region, String postalCode) {
    }

    private void ok(ResponseEntity<String> res) {
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(200);
    }

    private void assertConflict(ResponseEntity<String> res, String code) throws Exception {
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(409);
        assertThat(json.readTree(res.getBody()).path("message").asText()).isEqualTo(code);
    }

    private void assertBadRequest(ResponseEntity<String> res, String code) throws Exception {
        assertThat(res.getStatusCode().value()).as(res.getBody()).isEqualTo(400);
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
