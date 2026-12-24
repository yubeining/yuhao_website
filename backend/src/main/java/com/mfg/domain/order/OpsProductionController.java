package com.mfg.domain.order;

import com.mfg.common.dto.PageQuery;
import com.mfg.common.dto.PagedResponse;
import com.mfg.common.security.CurrentUser;
import com.mfg.common.security.UserPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** 运营端：看生产进度、按件数质检、报废件原厂重做。{@code /ops/**} 端级闸门只放 OPERATOR 进来。 */
@RestController
class OpsProductionController {

    private final ProductionService service;

    OpsProductionController(ProductionService service) {
        this.service = service;
    }

    /** 三个数之和必须等于该行件数（服务层判，这里只挡负数）。 */
    public record QcRequest(@PositiveOrZero int pass, @PositiveOrZero int rework, @PositiveOrZero int scrap,
                            @Size(max = MAX_REASON) String reworkReason, @Size(max = MAX_REASON) String scrapReason,
                            @Size(max = MAX_ATTACHMENTS) List<@NotNull UUID> reworkAttachmentIds,
                            @Size(max = MAX_ATTACHMENTS) List<@NotNull UUID> scrapAttachmentIds) {
    }

    /** 输入上限，只防超大请求，不是业务规则。 */
    private static final int MAX_REASON = 2000;
    private static final int MAX_ATTACHMENTS = 20;

    /** 已签字之后的供应商订单：生产中 / 待质检 / 已完成。 */
    @GetMapping("/ops/production")
    PagedResponse<DispatchViews.OpsProductionOrder> list(PageQuery page) {
        return service.list(page);
    }

    @PostMapping("/ops/supplier-orders/{id}/lines/{lineId}/qc")
    DispatchViews.OpsProductionOrder qc(@PathVariable UUID id, @PathVariable UUID lineId,
                                        @Valid @RequestBody QcRequest request) {
        return service.qc(id, lineId, new ProductionService.QcInput(request.pass(), request.rework(),
                request.scrap(), request.reworkReason(), request.scrapReason(), request.reworkAttachmentIds(),
                request.scrapAttachmentIds()));
    }

    /** 运营确认这一批货已收到（2026-12-06）：收到之后这一批的行才能质检。 */
    @PostMapping("/ops/supplier-orders/{id}/shipments/{shipmentId}/receive")
    DispatchViews.OpsProductionOrder receive(@CurrentUser UserPrincipal user, @PathVariable UUID id,
                                             @PathVariable UUID shipmentId) {
        return service.receive(id, shipmentId, user.id());
    }

    /** 报废件补料：本轮只做原厂重做（同一家、不加钱）。 */
    @PostMapping("/ops/supplier-orders/{id}/lines/{lineId}/remake")
    DispatchViews.OpsProductionOrder remake(@PathVariable UUID id, @PathVariable UUID lineId) {
        return service.remake(id, lineId);
    }
}
