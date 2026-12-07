package com.kitex.mom.mes.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.kitex.common.core.util.R;
import com.kitex.mom.mes.service.impl.MesTransformReleaseSupplyService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 按正式放行库存执行本人定向投料，实际出流沿原投料撤料流程。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesWarehouseFeedCommand/transform-release")
@PreAuthorize("@pms.hasPermission('mes_mesWarehouseFeed_add')")
public class MesTransformReleaseSupplyController {
    private final MesTransformReleaseSupplyService service;

    @Operation(summary = "读取转换放行后的实际可用库存")
    @GetMapping("/{stockId}/prepare")
    public R<JsonNode> prepare(@PathVariable String stockId) {
        return R.ok(service.prepare(stockId));
    }

    @Operation(summary = "按原放行库存向指定派工正式投料")
    @PostMapping(consumes = "application/json")
    public R<JsonNode> execute(@RequestBody String raw) {
        return R.ok(service.execute(raw));
    }

    @Operation(summary = "核对转换放行供料的本人原号凭证")
    @GetMapping("/requests/{requestId}/receipt")
    public R<JsonNode> receipt(@PathVariable String requestId) {
        return R.ok(service.receipt(requestId));
    }
}
