package com.mfg.domain.order;

import com.mfg.common.security.CurrentUser;
import com.mfg.common.security.UserPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** 供应商端：下载自己单子上已记录的质检附件（2026-12-23：供应商能看全部）。别家的单 404。 */
@RestController
class SupplierQcAttachmentController {

    private final QcAttachmentService service;

    SupplierQcAttachmentController(QcAttachmentService service) {
        this.service = service;
    }

    @GetMapping("/supplier/orders/{id}/qc-attachments/{attachmentId}/url")
    ViewUrl url(@CurrentUser UserPrincipal user, @PathVariable UUID id, @PathVariable UUID attachmentId) {
        return service.supplierViewUrl(user.partyId(), user.id(), id, attachmentId);
    }
}
