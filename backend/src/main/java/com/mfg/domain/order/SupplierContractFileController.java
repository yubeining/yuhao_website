package com.mfg.domain.order;

import com.mfg.common.security.CurrentUser;
import com.mfg.common.security.UserPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * 供应商端：上传合同扫描件（2026-12-23）。供应商只能传、不能下载也不能删。
 * {@code /supplier/**} 端级闸门只放 SUPPLIER；供应商组织 id 一律取自 principal（§3 铁律 3）。
 */
@RestController
class SupplierContractFileController {

    private final ContractFileService service;

    SupplierContractFileController(ContractFileService service) {
        this.service = service;
    }

    public record ContractFileUploadRequest(@NotBlank @Size(max = 255) String filename,
                                            @Size(max = 200) String contentType) {
    }

    @PostMapping("/supplier/orders/{id}/contract-files")
    UploadTicket requestUpload(@CurrentUser UserPrincipal user, @PathVariable UUID id,
                               @Valid @RequestBody ContractFileUploadRequest request) {
        return service.supplierRequestUpload(user.partyId(), user.id(), id, request.filename(), request.contentType());
    }

    /** 第一个传完的文件就算签。 */
    @PostMapping("/supplier/orders/{id}/contract-files/{fileId}/complete")
    DispatchViews.ContractFile complete(@CurrentUser UserPrincipal user, @PathVariable UUID id,
                                        @PathVariable UUID fileId) {
        return service.supplierComplete(user.partyId(), id, fileId);
    }
}
