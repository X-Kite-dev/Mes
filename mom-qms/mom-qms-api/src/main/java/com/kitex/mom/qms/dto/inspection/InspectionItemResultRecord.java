package com.kitex.mom.qms.dto.inspection;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.IOException;
import java.util.Date;

/**
 * 检测项检测结果记录
 *
 * @author kitex
 * @date 2022/12/1
 */
@Data
@Accessors(chain = true)
@Schema(description = "检测项检测结果记录")
public class InspectionItemResultRecord {

    @TableId(type = IdType.ASSIGN_ID)
    @Schema(description = "主键id")
    private Long id;

    @Schema(description = "任务id")
    private Long taskId;

    @Schema(description = "质检项id")
    private Long detailId;

    @Schema(description = "质检项名称")
    private String detailName;

    @Schema(description = "质检时间")
    private Date time;

    @Schema(description = "数值 点检类型为上下限or范围时必填")
    private Double doubleValue;

    @Schema(description = "是否合格, 点检类型Bool时必填")
    private Boolean qualified;

    /** 同一原数量报工实收范围内从1开始的实物序号；普通采集可缺省。 */
    @Schema(description = "原数量报工首轮全检批内实物序号，范围1至原实收量")
    @JsonDeserialize(using = UnitOrdinalReader.class)
    private Integer unitOrdinal;

    /** 本次见到的多原报工交接范围指纹，合批件序必须逐件原样传回，普通采集省略。 */
    @Schema(description = "多原报工交接范围指纹，合批件序采集使用")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String quantityOriginToken;

    /** 严格保留操作者填写的整件序号，拒绝字符串和小数强制转换。 */
    public static final class UnitOrdinalReader extends JsonDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Integer.class, "批内实物序号须为整数");
            }
            return parser.getIntValue();
        }
    }
}
