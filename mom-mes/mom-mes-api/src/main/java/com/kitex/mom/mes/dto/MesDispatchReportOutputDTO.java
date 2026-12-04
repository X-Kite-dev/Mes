package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

/** 工单详情按单张真实派工核对报工产出。主键和数量均按十进制文本传输。 */
public final class MesDispatchReportOutputDTO {

	private MesDispatchReportOutputDTO() {
	}

	/**
	 * @param materialCode 报工时的物料编码
	 * @param unit 报工时的单位，历史可空
	 * @param kind NORMAL 为正常生产，ROUTE_RETURN 为原实物退回重过站
	 * @param count 此物料、单位和执行种类的全部报工笔数
	 * @param originalQuantity 原报工合计，单位或原数量不明时为空
	 * @param deductedQuantity 部分纠正及完整冲销的累计扣减，无法核清时为空
	 * @param effectiveQuantity 此组当前有效量，退回重过站单独统计
	 * @param releasedQuantity 当前已放行产出合计，含免检有效量；有未核清的质量数量时为空
	 * @param pendingQuantity 该组有效产出中待判数量
	 * @param rejectedQuantity 该组有效产出中经质量判退的数量
	 */
	@Schema(description = "全派工按物料、单位和执行种类分别核算的数量")
	public record Summary(String materialCode, String unit, String kind, long count,
						  String originalQuantity, String deductedQuantity, String effectiveQuantity,
						  String releasedQuantity, String pendingQuantity, String rejectedQuantity) {
	}

	/**
	 * @param id 原报工主键文本
	 * @param identifier 原报工对应的规范生产标识，数量模式可空
	 * @param worker 原报工执行人
	 * @param reportedAt 原报工发生时间
	 * @param mode 原报工方式，例如数量、单件或流转卡
	 * @param channel 人工、设备或集成触发来源
	 * @param materialCode 本次报工物料
	 * @param unit 本次原报工单位
	 * @param kind 正常生产或退回重过站
	 * @param status 当前报工状态，EFFECTIVE 有效、REVERSED 已完整冲销
	 * @param originalQuantity 原始报工数量
	 * @param deductedQuantity 累计已扣数量，包含本报工已执行的完整冲销
	 * @param effectiveQuantity 当前有效数量，未经核定为空
	 * @param correctionTime 最近数量纠正或完整冲销时间
	 * @param reverseReason 完整冲销时登记的原因
	 * @param qualityStatus 原报工的质量数量状态，含免检、待判、部分判定、已放行或判退
	 * @param releasedQuantity 该报工当前有效的放行量，按报工单位
	 * @param pendingQuantity 当前有效数量中仍待判的数量，按报工单位
	 * @param rejectedQuantity 当前有效数量中已判退的数量，按报工单位
	 * @param qualitySyncedAt 原报工最近一次质量数量同步时刻，未同步时为空
	 */
	@Schema(description = "一笔原报工的当前结果")
	public record Entry(String id, String identifier, String worker, String reportedAt, String mode, String channel, String materialCode,
						String unit, String kind, String status, String originalQuantity, String deductedQuantity,
						String effectiveQuantity, String correctionTime, String reverseReason, String qualityStatus,
						String releasedQuantity, String pendingQuantity, String rejectedQuantity, String qualitySyncedAt) {
	}

	/**
	 * @param inspectionId 已核关联的 QMS 实际任务主键文本
	 * @param stage 当次原质量依据或经核证后生成任务的检验阶段，可空
	 * @param gateStatus 该原件对应的质量门判定，可空
	 * @param recordId 可回看的 MES 报检记录主键，同组织、原工序、报检请求和任务仍匹配时返回
	 * @param sourceRequestId 与同工序原报检匹配的创建请求号，旧依据或来源不符时为空
	 * @param lateGenerated 为真时表示按原报工冻结末检范围核实的后生成任务，普通原引用时省略
	 */
	public record Inspection(String inspectionId, String stage, String gateStatus, String recordId, String sourceRequestId,
				@JsonInclude(JsonInclude.Include.NON_NULL) Boolean lateGenerated) {
		/** 原快照已保存该任务引用时，继续返回同样的五项历史身份。 */
		public Inspection(String inspectionId, String stage, String gateStatus, String recordId, String sourceRequestId) {
			this(inspectionId, stage, gateStatus, recordId, sourceRequestId, null);
		}

		/** 兼容仅读取原事件的调用方，缺少创建请求时不提供跨域处置入口。 */
		public Inspection(String inspectionId, String stage, String gateStatus, String recordId) {
			this(inspectionId, stage, gateStatus, recordId, null);
		}
	}

	/**
	 * @param tenantId 已授权租户主键文本
	 * @param factoryCode 实际工厂
	 * @param taskCode 实际工单
	 * @param operationCode 所选派工所属工序任务
	 * @param arrangeId 派工主键文本
	 * @param reportId 原报工主键文本
	 * @param inspections 原报工保存的检验引用或经核证的后生成末检；同一任务可参与多道检验规则
	 */
	public record InspectionSource(String tenantId, String factoryCode, String taskCode, String operationCode,
			String arrangeId, String reportId, List<Inspection> inspections) {
	}

	/**
	 * @param arrangeCode 原报工记载的派工编码
	 * @param materialCode 原报工物料
	 * @param shiftCode 唯一原派工的班次编码，缺少对应派工或存在歧义时为空
	 * @param shiftName 原派工记载的班次名称，旧单可仅有编码
	 * @param reportedAt 原报工发生时间，供质检员核对数量放行的先后顺序
	 * @param balance 本笔 MES 报工的有效、放行、待判、判退量及其原单位；未知分量为空
	 */
	public record InspectionReport(String arrangeCode, String materialCode, String shiftCode, String shiftName,
			@JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime reportedAt, MesPackagingDTO.BoxReport balance) {
	}

	/**
	 * @param origin MES 核实的组织、派工、报工及关联质检任务
	 * @param report 原报工单位、物料、有效量及质量余额
	 * @param awaiting 原报工是否有已核平的待判产出，独立于交接数量
	 * @param evidenceFingerprint 原报工质量快照指纹，供收样岗留存交接时的依据
	 * @param reportMode 原报工保存的对象模式，例如 QUANTITY；历史缺失时为空
	 * @param executionKind 原报工保存的执行种类，例如 NORMAL 或 ROUTE_RETURN；历史缺失时为空
	 * @param routeNodeCode 原派工与其实际工序任务共同证明的稳定工艺节点；无法核实时为空
	 * @param ordinaryProduction 已核实为非返工工单的正常生产报工，且无受控重报或退回引用
	 */
	public record HandoverSource(InspectionSource origin, InspectionReport report, boolean awaiting,
			String evidenceFingerprint, String reportMode, String executionKind, String routeNodeCode,
			boolean ordinaryProduction) {
		/** 兼容仅传递原质量交接依据的调用方，此时无新增的生产归属证明。 */
		public HandoverSource(InspectionSource origin, InspectionReport report, boolean awaiting,
				String evidenceFingerprint) {
			this(origin, report, awaiting, evidenceFingerprint, null, null, null, false);
		}
	}

	/**
	 * @param origin 发起核对的原组织、派工及报工
	 * @param inspection 原报工核实的检验任务及报检创建号
	 * @param selected 当前人员选中的报工，同页快照核对其质量余额
	 * @param reports 当前页确实引用同一报检的 MES 报工
	 * @param unverified 当前页有同一任务号、但原报检或指纹未核实的候选笔数
	 * @param nextAfter 下一页起点，空表示已到末页
	 */
	public record InspectionReports(InspectionSource origin, Inspection inspection, InspectionReport selected,
			List<InspectionReport> reports,
			int unverified, String nextAfter) {
	}

	/**
	 * @param tenantId 当前租户主键文本
	 * @param factoryCode 已授权工厂
	 * @param taskCode 原工单编码
	 * @param operationCode 原工序任务号
	 * @param arrangeId 派工主键文本
	 * @param arrangeCode 派工编码
	 * @param current 明细当前页
	 * @param size 明细每页笔数
	 * @param total 原报工总笔数，含已冲销和重过站
	 * @param summaries 同一数据库快照内的全量分组
	 * @param records 同一快照内当前页的原报工
	 */
	@Schema(description = "单张派工的报工数量核对及分页明细")
	public record View(String tenantId, String factoryCode, String taskCode, String operationCode, String arrangeId,
					   String arrangeCode, int current, int size, long total, List<Summary> summaries, List<Entry> records) {
	}
}
