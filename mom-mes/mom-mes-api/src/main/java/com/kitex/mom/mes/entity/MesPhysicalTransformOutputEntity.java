package com.kitex.mom.mes.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.kitex.common.core.entity.BaseEntity;
import com.kitex.common.core.util.TenantTable;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.math.BigDecimal;

/**
 * 正式转换输出事实。GOOD 生成可用库存，NG 生成隔离库存，终态报废与缺位只记录事实。
 */
@Data
@Accessors(chain = true)
@TenantTable
@TableName("mes_physical_transform_output")
@EqualsAndHashCode(callSuper = true)
@Schema(description = "实物转换输出事实")
public class MesPhysicalTransformOutputEntity extends BaseEntity<MesPhysicalTransformOutputEntity> {
    private String factoryCode;
    private Long executionId;
    private String outputKey;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String identifier;
    private String objectType;
    private String disposition;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String positionCode;
    private BigDecimal quantity;

	/** 原联产工程的输出规格键；旧协议输出为空。 */
	@TableField(select = false)
	private String outputSpecKey;

	/** 原联产输出实际物料；旧协议从执行头获得其唯一物料。 */
	@TableField(select = false)
	private String materialCode;

	/** 联产输出的实物单位；旧协议使用执行头的输出单位。 */
	@TableField(select = false)
	private String unit;

	/** 逐行实物量折合执行头共同单位的当量；旧行保留空。 */
	@TableField(select = false)
	private BigDecimal equivalentQuantity;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long resultStockId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long inFlowId;
}
