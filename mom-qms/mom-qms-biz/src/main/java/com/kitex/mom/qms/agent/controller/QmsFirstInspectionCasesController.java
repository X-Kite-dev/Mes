package com.kitex.mom.qms.agent.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.agent.service.QmsFirstInspectionCases;
import com.kitex.mom.qms.agent.dto.QmsFirstInspectionCasesPage;
import com.kitex.mom.qms.agent.dto.QmsFirstInspectionReworks;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 原派工首检及 QMS 不合格品工作台的实名只读入口。 */
@RestController
@RequestMapping("/bad/first-inspections")
@RequiredArgsConstructor
public class QmsFirstInspectionCasesController {

    private final QmsFirstInspectionCases cases;

    /** 只读同工厂、工单、工序及请求号对应的首检原案，可按已选案件精确定位。 */
    @GetMapping("/{taskId}/cases")
    @PreAuthorize("@pms.hasPermission('procedureTask:show') and @pms.hasPermission('bad:show')")
    public R<QmsFirstInspectionCasesPage> page(@PathVariable Long taskId, @RequestParam String factoryCode,
            @RequestParam String workOrder, @RequestParam String operation, @RequestParam String requestId,
            @RequestParam(required = false) Long caseId, @RequestParam(defaultValue = "1") int current,
            @RequestParam(defaultValue = "5") int size) {
        return R.ok(cases.read(taskId, factoryCode, workOrder, operation, requestId, caseId, current, size));
    }

    /** 从首检回看各轮返工及复检，岗位沿用过程检验查看权限。 */
    @GetMapping("/{taskId}/reworks")
    @PreAuthorize("@pms.hasPermission('procedureTask:show')")
    public R<QmsFirstInspectionReworks> reworks(@PathVariable Long taskId, @RequestParam String factoryCode,
            @RequestParam String workOrder, @RequestParam String operation, @RequestParam String requestId) {
        return R.ok(cases.reworks(taskId, factoryCode, workOrder, operation, requestId));
    }
}
