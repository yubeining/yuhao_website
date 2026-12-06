package com.mfg.domain.order;

import com.mfg.common.exception.BusinessException;
import com.mfg.common.security.CurrentUser;
import com.mfg.common.security.UserPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * 供应商端报工：开工 / 完工 / 发给平台（2026-09-20 拍板，只报这两个动作，不报件数）。
 * {@code /supplier/**} 端级闸门只放 SUPPLIER；供应商组织 id 一律取自 principal（§3 铁律 3）。
 */
@RestController
class SupplierProductionController {

    private final ProductionService service;

    SupplierProductionController(ProductionService service) {
        this.service = service;
    }

    @PostMapping("/supplier/orders/{id}/lines/{lineId}/start")
    DispatchViews.SupplierOrderView start(@CurrentUser UserPrincipal user, @PathVariable UUID id,
                                          @PathVariable UUID lineId) {
        return service.start(user.partyId(), id, lineId);
    }

    @PostMapping("/supplier/orders/{id}/lines/{lineId}/produced")
    DispatchViews.SupplierOrderView produced(@CurrentUser UserPrincipal user, @PathVariable UUID id,
                                             @PathVariable UUID lineId) {
        return service.produced(user.partyId(), id, lineId);
    }

    /**
     * 发货方式 {@code COURIER}（快递物流）：承运商（自由文本）+ 运单号必填（2026-11-24）；
     * {@code SELF}（自送）：送货人 + 电话必填（2026-12-06）。两种都必填预计送达日期。
     */
    public record ShipRequest(@NotBlank String method,
                              @Size(max = 100) String carrier, @Size(max = 100) String trackingNo,
                              @Size(max = 100) String driverName, @Size(max = 50) String driverPhone,
                              @NotNull LocalDate expectedArrivalDate) {
    }

    /** 整单全部完工才能发；返工 / 重做的行做完之后再点一次，发的就是那几行。 */
    @PostMapping("/supplier/orders/{id}/ship")
    DispatchViews.SupplierOrderView ship(@CurrentUser UserPrincipal user, @PathVariable UUID id,
                                         @Valid @RequestBody ShipRequest request) {
        SupplierShipment.Method method = switch (request.method()) {
            case "COURIER" -> SupplierShipment.Method.COURIER;
            case "SELF" -> SupplierShipment.Method.SELF;
            default -> throw BusinessException.badRequest("production.ship_method_invalid");
        };
        if (method == SupplierShipment.Method.COURIER && (blank(request.carrier()) || blank(request.trackingNo()))) {
            throw BusinessException.badRequest("production.ship_courier_fields");
        }
        if (method == SupplierShipment.Method.SELF && (blank(request.driverName()) || blank(request.driverPhone()))) {
            throw BusinessException.badRequest("production.ship_self_fields");
        }
        // 「今天」按 UTC 再宽一天：UTC 之后的时区（如美洲）选本地今天时，UTC 已经是明天了
        if (request.expectedArrivalDate().isBefore(LocalDate.now(ZoneOffset.UTC).minusDays(1))) {
            throw BusinessException.badRequest("production.arrival_in_past");
        }
        return service.ship(user.partyId(), user.id(), id, new ProductionService.ShipInput(method,
                request.carrier(), request.trackingNo(), request.driverName(), request.driverPhone(),
                request.expectedArrivalDate()));
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
