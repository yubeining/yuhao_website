package com.mfg.domain.order;

import com.mfg.common.security.CurrentUser;
import com.mfg.common.security.UserPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** 运营端：合同扫描件上传 / 下载 / 删除（2026-12-23）。{@code /ops/**} 端级闸门只放 OPERATOR。 */
@RestController
class OpsContractFileController {

    private final ContractFileService service;

    OpsContractFileController(ContractFileService service) {
        this.service = service;
    }

    public record ContractFileUploadRequest(@NotBlank @Size(max = 255) String filename,
                                            @Size(max = 200) String contentType) {
    }

    @PostMapping("/ops/supplier-orders/{id}/contract-files")
    UploadTicket requestUpload(@CurrentUser UserPrincipal user, @PathVariable UUID id,
                               @Valid @RequestBody ContractFileUploadRequest request) {
        return service.opsRequestUpload(user.id(), id, request.filename(), request.contentType());
    }

    /** 第一个传完的文件就算签。 */
    @PostMapping("/ops/supplier-orders/{id}/contract-files/{fileId}/complete")
    DispatchViews.OpsContractFile complete(@PathVariable UUID id, @PathVariable UUID fileId) {
        return service.opsComplete(id, fileId);
    }

    @GetMapping("/ops/supplier-orders/{id}/contract-files/{fileId}/url")
    ViewUrl url(@CurrentUser UserPrincipal user, @PathVariable UUID id, @PathVariable UUID fileId) {
        return service.opsViewUrl(user.id(), user.partyId(), id, fileId);
    }

    /** 软删。删光、还没开工时回到待签字。返回还剩下的扫描件。 */
    @DeleteMapping("/ops/supplier-orders/{id}/contract-files/{fileId}")
    List<DispatchViews.OpsContractFile> delete(@CurrentUser UserPrincipal user, @PathVariable UUID id,
                                               @PathVariable UUID fileId) {
        return service.opsDelete(user.id(), id, fileId);
    }
}
