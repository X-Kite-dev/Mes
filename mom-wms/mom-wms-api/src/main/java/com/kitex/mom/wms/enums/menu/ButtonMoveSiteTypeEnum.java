package com.kitex.mom.wms.enums.menu;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 库内移动按钮权限
 *
 * @author kitex
 * @date 2025-1-14 10:53:43
 **/
@Getter
@AllArgsConstructor
public enum ButtonMoveSiteTypeEnum {

    /**
     * 查看
     */
    VIEW("wms_wmsMaterialMoveSite_view", "查看", 1),

    /**
     * 移动
     */
    ADD("wms_wmsMaterialMoveSite_add", "移动", 2),

    /**
     * 导入导出
     */
    EXPORT("wms_wmsMaterialMoveSite_export", "导入导出", 3),

    /**
     * 对本仓已生效的原移库办理反向移库。
     */
    REVERSE("wms_wmsMaterialMoveSite_reverse", "反向移库", 4);

    private final String code;
    private final String name;
    private final Integer sort;

    /**
     * 根据code获取枚举
     *
     * @param code 编码
     * @return 对应的枚举值，如果不存在则返回null
     */
    public static ButtonMoveSiteTypeEnum getByCode(String code) {
        for (ButtonMoveSiteTypeEnum type : values()) {
            if (type.getCode().equals(code)) {
                return type;
            }
        }
        return null;
    }
}
