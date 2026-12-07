package com.kitex.mom.mes.dto;

/**
 * 安灯异常类型维护数据。组织和审计人员从当前授权上下文取得。
 *
 * @param id 编辑时使用的原异常类型主键，新增时为空
 * @param code 本工厂内的异常类型编码，处理流程按该标识匹配
 * @param name 操作者看到的异常类型名称
 * @param benchShow 工站展示开关，1 展示，0 隐藏
 * @param remark 类型配置备注
 * @param faultClassMode 故障分类采集方式，NONE 不采集、OPTIONAL 可选、REQUIRED 必选
 */
public record AndonExceptionTypeCommand(Long id, String code, String name, String benchShow, String remark,
                                        String faultClassMode) {
}
