package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

@Data
@Schema(description = "包装重组命令")
public class MesWrapRepackCommand {

    @NotBlank
    @Size(max = 64)
    private String requestId;

    @Schema(description = "目标箱码；为空时按来源包装规则生成新箱码")
    private String targetWrapCode;

    @NotBlank
    @Size(max = 500)
    private String reason;

    @Valid
    @NotEmpty
    private List<Allocation> allocations;

    /**
     * 原申请在本厂包装审计中的办理结果。
     * @param requestId 首次提交的重组请求号
     * @param completed 已登记同一分配的重组履历
     * @param targetWrapCode 已办理的实际目标箱码，尚无履历时为空
     */
    public record Receipt(
            @Schema(description = "原重组请求号") String requestId,
            @Schema(description = "是否已有同一重组履历") boolean completed,
            @Schema(description = "实际目标箱码") String targetWrapCode) {
    }

    @Data
    public static class Allocation {
        @NotNull
        private Long recordId;

        @NotNull
        @DecimalMin(value = "0.000001")
        private BigDecimal quantity;
    }
}
