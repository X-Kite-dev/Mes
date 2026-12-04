package com.kitex.mom.mes.api.feign;

import com.fasterxml.jackson.databind.JsonNode;
import com.kitex.common.core.util.R;
import com.kitex.common.feign.annotation.InternalCall;
import com.kitex.mom.mes.Constants;
import com.kitex.mom.mes.dto.MesRemovedComponentReceipt;
import com.kitex.mom.mes.entity.MesInventoryQualityCaseEntity;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@FeignClient(contextId = "remoteMesInventoryQualityCaseService", value = Constants.Name)
public interface RemoteMesInventoryQualityCaseService {
    /** 查询实扫旧件是否已接收，保留操作者的工厂和实名权限。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesInventoryQualityCase/internal/removed-component/preview")
    R<JsonNode> previewRemovedComponent(@RequestBody MesRemovedComponentReceipt.Scan scan);

    /** 让 MES 按同一实际换件登记质检接收，当前用户须拥有真实工厂写权限。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesInventoryQualityCase/internal/removed-component/receive")
    R<JsonNode> receiveRemovedComponent(@RequestBody MesRemovedComponentReceipt.Confirm command);

    /** 按原实名用户、实物收件和双码取得同一个隔离案件。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/mesInventoryQualityCase/internal/removed-component/open-quality")
    R<JsonNode> openRemovedComponentQuality(@RequestBody MesRemovedComponentReceipt.Confirm command);

    @InternalCall
    @org.springframework.web.bind.annotation.PostMapping("/mesInventoryQualityCase/internal/receipt-read")
    R<com.kitex.mom.mes.dto.MesCaseReceiptBundle> readReceipts(@org.springframework.web.bind.annotation.RequestBody com.kitex.mom.mes.dto.MesCaseReceiptRead request);

    @InternalCall(userTokenRequired = true)
    @GetMapping("/mesInventoryQualityCase/internal/receipt-chain/{caseId}/{ncrId}/{detailId}/{decisionKey}")
    R<com.kitex.mom.mes.dto.MesCaseReceiptBundle> chain(@PathVariable("caseId") Long caseId, @PathVariable("ncrId") Long ncrId, @PathVariable("detailId") Long detailId, @PathVariable("decisionKey") String key);

    @InternalCall(userTokenRequired = true)
    @GetMapping("/mesInventoryQualityCase/internal/{id}")
    R<MesInventoryQualityCaseEntity> source(@PathVariable("id") Long id);

    @InternalCall(userTokenRequired = true)
    @org.springframework.web.bind.annotation.PostMapping("/mesInventoryQualityCase/internal/disposition")
    R<com.kitex.mom.mes.entity.MesCaseDispositionReceiptEntity> execute(@org.springframework.web.bind.annotation.RequestBody com.kitex.mom.mes.dto.MesCaseDispositionCommand command);

    @InternalCall(userTokenRequired = true)
    @GetMapping("/mesInventoryQualityCase/internal/disposition/{detailId}/{decisionKey}")
    R<com.kitex.mom.mes.entity.MesCaseDispositionReceiptEntity> latest(@PathVariable("detailId") Long detailId, @PathVariable("decisionKey") String decisionKey);
}
