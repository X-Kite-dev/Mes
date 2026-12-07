package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import com.kitex.mom.mes.dto.MesRouteMoldCavityDTO.Layout;

import java.io.IOException;
import java.util.List;

/** 按原派工登记同一模具生产段的实际模次、逐穴计数和正式报工凭证。 */
public final class MesMoldRunDTO {

	private MesMoldRunDTO() {
	}

	/**
	 * 已核对的在机模具和派工冻结工程。
	 *
	 * @param tenantId 真实租户 ID 文本
	 * @param factoryCode 实际授权工厂
	 * @param arrangeId 原派工 ID 文本
	 * @param arrangeCode 原派工编码
	 * @param taskCode 原生产工单编码
	 * @param produceTaskCode 原工序任务编码
	 * @param routeNodeCode 原路线稳定执行节点
	 * @param materialCode 按整件计量的生产物料
	 * @param unit 正式报工采用的物料单位
	 * @param worksiteCode 实际接收工位
	 * @param deviceCode 当前派工对应的实际设备
	 * @param mountId 实际工位设备模具绑定主键文本
	 * @param moldCode 工位在机且在本工程批准范围的模具
	 * @param lastChangeoverId 该设备最近已完成换模的原账 ID 文本，无换型记录时为空
	 * @param releaseId 派工所消费的原生产工程发布 ID 文本
	 * @param runSegmentId 当前实际连续加工段 ID 文本；无切段历史时为空
	 * @param startedAt 当前加工段开始时刻，无切段历史时为首次实际开工
	 * @param layout 原生产工程冻结的穴位顺序和启停
	 */
	public record Basis(String tenantId, String factoryCode, String arrangeId, String arrangeCode, String taskCode,
			String produceTaskCode, String routeNodeCode, String materialCode, String unit, String worksiteCode,
			String deviceCode, String mountId, String moldCode, String lastChangeoverId, String releaseId, String runSegmentId, String startedAt,
			Layout layout) {
	}

	/**
	 * 当前实际派工可用的模穴报工上下文。
	 *
	 * @param basis 本次允许采集的在机模具和冻结布局
	 * @param fingerprint 锁内提交时重核的原生产依据摘要
	 * @param canReportNg 当前作业员是否有实际不良上报权限
	 * @param defects 当前工厂实际启用的不良品项，未获权时为空
	 */
	public record Preparation(Basis basis, String fingerprint, boolean canReportNg, List<Defect> defects) {
	}

	/**
	 * 当前原派工在此终端的模穴报工或历史入口资格。
	 * @param operate 当前在机模具、原工程穴位及实名报工权限已核实
	 * @param history 本工厂同一实际派工存在已提交的正式模穴生产段
	 */
	public record Entry(boolean operate, boolean history) {
	}

	/**
	 * 当前工厂可用于登记原不良报工的主数据品项。
	 * @param code 原档案不良品项编码
	 * @param name 原档案不良品项名称
	 */
	public record Defect(String code, String name) {
	}

	/**
	 * 单个启用穴在这一生产段的完整观察。每个计数为物料整件单位。
	 *
	 * @param code 原布局的实际穴位编码
	 * @param good 良品件数，含零
	 * @param ng 不良件数，含零
	 * @param empty 未出件模次，含零
	 * @param defectCode 本段此穴原不良品项，存在不良时必填
	 */
	public record CavityCount(String code, @JsonDeserialize(using = WholeNumber.class) Integer good,
			@JsonDeserialize(using = WholeNumber.class) Integer ng, @JsonDeserialize(using = WholeNumber.class) Integer empty,
			String defectCode) {
	}

	/**
	 * 一次生产段的永久原命令。
	 *
	 * @param requestId 首次提交前冻结的请求号，用于同原号回查
	 * @param runCode 同厂唯一的现场生产段编号
	 * @param expectedFingerprint 操作员确认的在机模具及工程摘要
	 * @param cycles 本段实际模次
	 * @param cavities 每个已启用穴位的原观察，停用穴位沿冻结布局保留
	 * @param ngAccountingMode 原不良耗料口径，NONE、FEED或POLICY
	 * @param manualOverrideReason 自动工位采用人工报工时的现场原因
	 * @param cycleCaptureId 操作员确认的设备模次回执 ID，人工采集时为空
	 */
	public record Submit(String requestId, String runCode, String expectedFingerprint,
			@JsonDeserialize(using = WholeNumber.class) Integer cycles,
			List<CavityCount> cavities, String ngAccountingMode, String manualOverrideReason,
			@JsonInclude(JsonInclude.Include.NON_NULL) String cycleCaptureId) {
	}

	/**
	 * 已由原报工服务写入的实际原单。
	 *
	 * @param reportId 已写入正式报工主账的完整 ID 文本
	 * @param requestId 该报工的原请求号
	 * @param quantity 实际受理的原始数量
	 * @param defectCode 实际不良品项，良品为空
	 */
	public record Report(String reportId, String requestId, long quantity, String defectCode) {
	}

	/**
	 * 报工后可永久复查的现场结果。
	 *
	 * @param requestId 原生产段请求号
	 * @param runCode 同厂唯一的原生产段编码
	 * @param actorId 实际采集人 ID 文本
	 * @param actorCode 实际采集人账号
	 * @param recordedAt MES 实际记录时刻
	 * @param basis 同事务核对的现场和工程依据
	 * @param submitted 首次保存的完整观察及选定耗料方式
	 * @param goodQuantity 原良品合计，实际良品报工为同一笔
	 * @param ngQuantity 原不良合计，通过实际不良品项归到若干原单
	 * @param emptyQuantity 全部启用穴位未出件次数，不计入产量
	 * @param goodReport 原良品报工，无良品时为空
	 * @param ngReports 全部实际不良原报工，与本段投入同一事务
	 * @param cycleEvidence 设备增量的原采集证据，人工登记时为空
	 */
	public record Receipt(String requestId, String runCode, String actorId, String actorCode, String recordedAt,
			Basis basis, Submit submitted, long goodQuantity, long ngQuantity, long emptyQuantity,
			Report goodReport, List<Report> ngReports,
			@JsonInclude(JsonInclude.Include.NON_NULL) MesMoldCycleDTO.Evidence cycleEvidence) {
	}

	/**
	 * 原发生回执及当前良品账状态，原发生数在冲销或纠正后仍保留。
	 *
	 * @param original 不可改写的生产段原回执
	 * @param goodStatus 原良品报工当前状态，没有产出时为空
	 * @param effectiveGoodQuantity 按原报工当前主账读取的净有效量文本
	 */
	public record View(Receipt original, String goodStatus, String effectiveGoodQuantity) {
	}

	/**
	 * 原请求完成状态；已入账的发现结果仍返回原回执。
	 * @param cancelled 已在实际原请求锁内永久撤回
	 * @param receipt 已经入账的原生产段凭证，撤回时为空
	 */
	public record Resolution(boolean cancelled, View receipt) {
	}

	/** 正式件数和模次只接收 JSON 整数，避免框架截断小数后保存为原观察。 */
	public static class WholeNumber extends StdDeserializer<Integer> {

		public WholeNumber() {
			super(Integer.class);
		}

		@Override
		public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
			if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
				return context.reportInputMismatch(Integer.class, "逐穴计数和实际模次须为 JSON 整数");
			}
			return parser.getIntValue();
		}
	}
}
