package com.mfg.domain.order;

import com.mfg.common.security.CurrentUser;
import com.mfg.common.security.UserPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** 运营端：给待质检的行传返工 / 报废附件（判定之前），下载已记录的附件。 */
@RestController
class OpsQcAttachmentController {

    private final QcAttachmentService service;

    OpsQcAttachmentController(QcAttachmentService service) {
        this.service = service;
    }

    /** {@code category} 是 REWORK 或 SCRAP。 */
    public record QcAttachmentUploadRequest(@NotBlank @Size(max = 20) String category,
                                            @NotBlank @Size(max = 255) String filename,
                                            @Size(max = 200) String contentType) {
    }

    @PostMapping("/ops/supplier-orders/{id}/lines/{lineId}/qc-attachments")
    UploadTicket requestUpload(@CurrentUser UserPrincipal user, @PathVariable UUID id, @PathVariable UUID lineId,
                               @Valid @RequestBody QcAttachmentUploadRequest request) {
        return service.opsRequestUpload(user.id(), id, lineId, request.category(), request.filename(),
                request.contentType());
    }

    @PostMapping("/ops/supplier-orders/{id}/lines/{lineId}/qc-attachments/{attachmentId}/complete")
    DispatchViews.QcAttachmentView complete(@PathVariable UUID id, @PathVariable UUID lineId,
                                            @PathVariable UUID attachmentId) {
        return service.opsComplete(id, lineId, attachmentId);
    }

    @GetMapping("/ops/supplier-orders/{id}/qc-attachments/{attachmentId}/url")
    ViewUrl url(@CurrentUser UserPrincipal user, @PathVariable UUID id, @PathVariable UUID attachmentId) {
        return service.opsViewUrl(user.id(), user.partyId(), id, attachmentId);
    }
}
