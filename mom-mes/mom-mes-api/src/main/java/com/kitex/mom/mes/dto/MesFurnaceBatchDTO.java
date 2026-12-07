package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.util.List;

/** 同一设备上多个来源派工的共享加工、装卸与原报工回执。 */
public final class MesFurnaceBatchDTO {

	private MesFurnaceBatchDTO() {
	}

	/** 炉批的正式动作。POST 由原生产报工事务办理。 */
	public enum Action {
		CREATE, LOAD, REMOVE, START, PAUSE, RESUME, FINISH, ABORT, UNLOAD, POST, CANCEL
	}

	/**
	 * 从原路线稳定节点和实际工位设备发布的炉批规则快照。
	 * @param revision 发布修订，编辑时传原读取修订，首次为 0
	 * @param programCode 现场使用的实际加工程序编码
	 * @param programVersion 已批准的设备程序版本
	 * @param capacity 一炉最多加载的整件数
	 * @param minimumSeconds 通过加工必须达到的净运行秒数，扣除暂停
	 * @param enabled 当前规则是否允许创建新炉批，已建批次使用原快照
	 */
	public record Profile(int revision, String programCode, String programVersion, int capacity, int minimumSeconds,
			boolean enabled) {
	}

	/**
	 * 规则发布原命令。
	 * @param requestId 该次编辑唯一原号
	 * @param profile 同一真实工位、设备、路线节点的完整规则
	 */
	public record ProfileEdit(String requestId, Profile profile) {
	}

	/**
	 * 炉批正式原命令。标识、计量、观察和说明只用于所选动作。
	 * @param requestId 首次办理固定的原号
	 * @param batchId 实际炉批 ID 文本，创建时为空
	 * @param expectedRevision 当前炉批修订，创建时为 0
	 * @param action 本次装卸、加工或正式报工动作
	 * @param arrangeId 装炉成员的实际派工 ID 文本
	 * @param memberId 原装炉成员 ID 文本
	 * @param identifier 现场实扫规范单件码或流转卡
	 * @param quantity 装炉件数，同一卡在此工序的完整可用量
	 * @param goodQuantity 卸炉观察确认的良品件数，其余进入原不良路径
	 * @param defectCode 存在不良件时选本厂实际启用的品项
	 * @param accountingMode 不良的实际耗料口径，NONE、FEED 或 POLICY
	 * @param programCode 开炉或复工观察的实际程序号
	 * @param programVersion 开炉或复工观察的实际程序版本
	 * @param readings 完成加工时提供的实际工艺参数
	 * @param reason 卸载撤回、暂停、异常出炉或整批取消的实际原因
	 */
	public record Command(String requestId, String batchId, int expectedRevision, Action action, String arrangeId,
			String memberId, String identifier,
			@JsonDeserialize(using = MesMoldRunDTO.WholeNumber.class) Integer quantity,
			@JsonDeserialize(using = MesMoldRunDTO.WholeNumber.class) Integer goodQuantity,
			String defectCode, String accountingMode, String programCode, String programVersion,
			List<Reading> readings, String reason) {
	}

	/**
	 * 原工单批准的数值参数上下限。
	 * @param identifier 参数标识
	 * @param name 正式参数名称
	 * @param unit 原单位文本
	 * @param dataType 原整数或十进制数据类型
	 * @param lower 数值下限文本，无下限时为空
	 * @param upper 数值上限文本，无上限时为空
	 */
	public record Parameter(String identifier, String name, String unit, String dataType, String lower, String upper) {
	}

	/**
	 * 结束加工时实际观察的数值。
	 * @param identifier 冻结参数标识
	 * @param value 原单位的实际读数文本
	 */
	public record Reading(String identifier, String value) {
	}

	/**
	 * 工位的候选来源派工。
	 * @param id 派工 ID 文本
	 * @param code 派工编码
	 * @param taskCode 实际生产工单号
	 * @param materialCode 产出物料编码
	 * @param deviceCode 派工设备编码
	 * @param worksiteCode 实际接收工位编码
	 * @param routeId 原工单路线 ID 文本，不支持炉批的派工可为空
	 * @param routeNodeCode 原工艺稳定节点
	 * @param reportMode 原报工模式，支持单件码和流转卡
	 */
	public record Dispatch(String id, String code, String taskCode, String materialCode, String deviceCode,
			String worksiteCode, String routeId, String routeNodeCode, String reportMode) {
	}

	/**
	 * 一条原装炉、卸炉和实际报工的业务记录。
	 * @param id 原成员 ID 文本
	 * @param dispatch 实际来源派工
	 * @param identifier 原单件码或流转卡
	 * @param sourceReportIds 直接前序的实际良品原报工 ID 文本
	 * @param quantity 实际装炉件数
	 * @param status LOADED、REMOVED、UNLOADED 或 POSTED
	 * @param goodQuantity 实际卸炉良品件数，未卸时为空
	 * @param defectCode 原不良品项，无不良时为空
	 * @param goodReportId 已建账的良品报工 ID 文本
	 * @param goodReportStatus 原良品报工当前状态
	 * @param effectiveGoodQuantity 当前净有效量文本
	 * @param ngReportId 已建账的不良报工 ID 文本
	 */
	public record Member(String id, Dispatch dispatch, String identifier, List<String> sourceReportIds, int quantity,
			String status, Integer goodQuantity, String defectCode, String goodReportId, String goodReportStatus,
			String effectiveGoodQuantity, String ngReportId) {
	}

	/**
	 * 从炉批和成员永久账回读的当前状态。
	 * @param id 炉批 ID 文本
	 * @param batchCode 现场炉批编号
	 * @param deviceCode 本批实际设备
	 * @param worksiteCode 共用加工的实际工位
	 * @param routeId 建批时冻结的原工单路线 ID 文本
	 * @param routeNodeCode 建批时冻结的原工艺稳定节点
	 * @param status 装载、运行、暂停、卸载、待报工或终态
	 * @param revision 当前动作修订
	 * @param profile 创建时被冻结的炉批规则
	 * @param startedAt 第一次开炉时间
	 * @param endedAt 加工结束或中止时间
	 * @param activeSeconds 整个炉批只计一次的累计净加工秒数
	 * @param outcome PASS 或 FAIL，尚未加工结束时为空
	 * @param reason 最近动作说明
	 * @param parameters 本批使用的原批准测量要求
	 * @param readings 加工结束时的实际测量结果
	 * @param members 含已撤回装载的全部原成员
	 * @param operations 原工位人员的历次动作，按办理先后排列
	 */
	public record Batch(String id, String batchCode, String deviceCode, String worksiteCode, String routeId,
			String routeNodeCode, String status, int revision, Profile profile, String startedAt, String endedAt,
			long activeSeconds, String outcome,
			String reason, List<Parameter> parameters, List<Reading> readings, List<Member> members,
			List<OperationEntry> operations) {
	}

	/**
	 * 原动作的不可修改审计摘要。
	 * @param action 原正式动作
	 * @param recordedAt 本厂服务记录时间
	 * @param actorId 实际实名人员 ID 文本
	 * @param reason 用户记录的原原因，可空
	 */
	public record OperationEntry(String action, String recordedAt, String actorId, String reason) {
	}

	/**
	 * 原派工或当前设备上的炉批索引。
	 * @param id 实际炉批 ID 文本
	 * @param batchCode 现场炉批编号
	 * @param status 当前实际状态
	 */
	public record Summary(String id, String batchCode, String status) {
	}

	/**
	 * 当前实际派工的炉批入口资格。
	 * @param operate 当前作业员有终端与工厂写权限，且可按启用规则作业或续办同工位的原炉批
	 * @param history 当前派工为正式炉批的创建派工或已登记且未撤回的成员
	 * @param configure 当前派工可用于发布炉批规则，且当前管理岗位有工厂写权限
	 */
	public record Entry(boolean operate, boolean history, boolean configure) {
	}

	/**
	 * 当前派工的炉批作业上下文。
	 * @param installed 实际数据库是否已安装炉批目录
	 * @param canOperate 当前工位及实名权限是否允许办理
	 * @param canConfigure 当前是否可发布该稳定节点的炉批规则
	 * @param deviceBusy 当前工作台未显示在炉批次，但派工设备仍有实物在炉占用
	 * @param dispatch 已鉴权的当前实际派工
	 * @param profile 该工位和节点当前发布的规则
	 * @param current 当前可办理的同工位在炉批次，停用后可为本派工仍待办的原炉批
	 * @param recent 本派工实际创建或作为未撤回成员参与的炉批原单，可按 ID 回读
	 * @param candidates 同设备、同实际节点的已开工派工候选
	 * @param defects 本厂可用于卸炉不良的实际品项
	 */
	public record Desk(boolean installed, boolean canOperate, boolean canConfigure, boolean deviceBusy, Dispatch dispatch,
			Profile profile, Batch current, List<Summary> recent, List<Dispatch> candidates,
			List<MesMoldRunDTO.Defect> defects) {
	}

	/**
	 * 首次办理后可按原号恢复的确定原回执。
	 * @param requestId 首次请求号
	 * @param batchId 实际炉批 ID 文本
	 * @param action 原动作
	 * @param revision 动作完成时的修订，当前状态需读取原炉批
	 */
	public record Receipt(String requestId, String batchId, Action action, int revision) {
	}
}
