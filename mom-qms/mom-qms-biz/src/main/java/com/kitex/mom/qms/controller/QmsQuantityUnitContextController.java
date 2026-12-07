package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.QmsQuantityUnitContext;
import com.kitex.mom.qms.service.impl.QmsQuantityFirstPassService;

import lombok.RequiredArgsConstructor;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 沿现有工序检验任务办理权限回读批内实物序号；采样仍使用原检验入口。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/procedure/task")
public class QmsQuantityUnitContextController {

    private final QmsQuantityFirstPassService service;

    /**
     * 根据实际组织和任务主键读取批内序号上下文，支持原任务完成后核对已保存记录。
     *
     * @param taskId 当前实际工厂的原工序检验任务主键
     * @return 原冻结范围及实际已采样的检项序号
     */
    @GetMapping("/{taskId}/quantity-ordinal-context")
    @PreAuthorize("@pms.hasPermission('procedureTask:submit')")
    public R<QmsQuantityUnitContext> context(@PathVariable Long taskId) {
        return R.ok(service.ordinalContext(taskId));
    }
}
