package com.kitex.mom.mes.dto;

import java.util.List;

/** 原派工的准备段、本人实际申报和班组核账合同。 */
public final class MesCrewLaborDTO {

	private MesCrewLaborDTO() {
	}

	/** 准备动作及开工前实际班组绑定。 */
	public enum Action {
		BIND_CREW, BEGIN_SETUP, FINISH_SETUP, CANCEL_SETUP
	}

	/**
	 * 现场原操作正文。
	 * @param requestId 实际终端首次操作号，同号重试须保留原正文
	 * @param action 本次实际动作
	 * @param segmentId 完成或取消时使用的原准备段 ID 文本
	 * @param teamId 绑定时选择的本厂班组 ID 文本
	 * @param expectedCrewRevision 绑定时的当前修订，首次为零
	 * @param reason 本次实际工序准备或选择班组的依据
	 */
	public record Command(String requestId, Action action, String segmentId, String teamId,
			Integer expectedCrewRevision, String reason) {
	}

	/**
	 * 与实际工时来源或班组版本同时提交的永久操作回执。
	 * @param requestId 原操作号
	 * @param arrangeId 同厂派工 ID 文本
	 * @param action 实际受理的动作
	 * @param segmentId 本次实际准备段 ID 文本
	 * @param crewRevision 本次绑定的班组修订
	 */
	public record Receipt(String requestId, String arrangeId, Action action, String segmentId, Integer crewRevision) {
	}

	/** @param id 本厂原派工 ID 文本
	 * @param code 原派工号
	 * @param taskCode 原工单号
	 * @param produceTaskCode 原实际工序任务号
	 * @param status 派工当前状态
	 * @param shiftCode 实际派工班次
	 * @param worksiteCode 实际接收工位
	 */
	public record Dispatch(String id, String code, String taskCode, String produceTaskCode, String status,
			String shiftCode, String worksiteCode) {
	}

	/**
	 * 通过实际组织和原派工人员名单校验的候选班组。
	 * @param id 班组主键文本
	 * @param code 班组原编码
	 * @param name 班组原名称
	 */
	public record CrewOption(String id, String code, String name) {
	}

	/**
	 * 工时发生前保存的原班组和人员依据。
	 * @param revision 本派工的班组绑定修订
	 * @param id 当时的本厂班组 ID 文本
	 * @param code 原班组编码
	 * @param name 原班组名称
	 * @param shiftCode 绑定时的班次
	 * @param workerCodes 绑定时的原派工人员编码列表
	 */
	public record Crew(int revision, String id, String code, String name, String shiftCode, String workerCodes) {
	}

	/**
	 * 准备或正式开工产生的原时间窗。
	 * @param id 原时间段主键文本
	 * @param segmentNo 本派工原时间段序号
	 * @param segmentType SETUP 为准备，RUN 为加工
	 * @param status 原事实段当前状态
	 * @param startTime 原实际开始时刻
	 * @param endTime 原实际结束时刻，未关闭为 null
	 * @param workerCodes 原时间窗冻结的人员列表
	 * @param canSubmit 当前实名能否基于该窗口申报
	 */
	public record Source(String id, int segmentNo, String segmentType, String status, String startTime, String endTime,
			String workerCodes, boolean canSubmit) {
	}

	/**
	 * 可核对到原派工和时间段的个人申报。
	 * @param id 工时记录主键文本
	 * @param segmentId 实际时间窗主键文本
	 * @param segmentType 原时间窗分类
	 * @param workerId 实际申报人主键文本
	 * @param workerCode 原申报人账号
	 * @param workerName 原申报人姓名
	 * @param laborStart 申报的实际作业开始
	 * @param laborEnd 申报的实际作业结束
	 * @param durationSeconds 本人实际作业秒数
	 * @param status 原审核和作废状态
	 * @param reason 申报时的实际工作依据
	 * @param correctedFromId 已作废的原工时主键文本
	 */
	public record Entry(String id, String segmentId, String segmentType, String workerId, String workerCode,
			String workerName, String laborStart, String laborEnd, int durationSeconds, String status, String reason,
			String correctedFromId) {
	}

	/**
	 * 按工时来源分类汇总的实际人秒。
	 * @param segmentType 原时间窗分类
	 * @param approvedSeconds 当前有效人秒文本，含待作废
	 * @param pendingSeconds 待审人秒文本
	 * @param voidPendingSeconds 有效人秒中尚待作废的部分
	 * @param approvedWorkers 贡献有效工时的实名人数
	 */
	public record Total(String segmentType, String approvedSeconds, String pendingSeconds, String voidPendingSeconds,
			int approvedWorkers) {
	}

	/**
	 * 从冻结班组沿工时来源反查的派工行。时间窗外的段只计实际交集。
	 * @param arrangeId 原实际派工 ID 文本
	 * @param arrangeCode 原派工号
	 * @param taskCode 原生产工单号
	 * @param shiftCode 冻结班次
	 * @param teamCode 当时班组编码
	 * @param teamName 当时班组名称
	 * @param segmentType 原工时分类
	 * @param approvedSeconds 当前有效人秒文本
	 * @param pendingSeconds 待审人秒文本
	 * @param voidPendingSeconds 有效人秒中待作废的部分
	 * @param approvedWorkers 当前有效工时涉及的实名人数
	 */
	public record CrewLedgerRow(String arrangeId, String arrangeCode, String taskCode, String shiftCode,
			String teamCode, String teamName, String segmentType, String approvedSeconds, String pendingSeconds,
			String voidPendingSeconds, int approvedWorkers) {
	}

	/** @param rows 当前页真实数据
	 * @param total 相同筛选下的总行数
	 */
	public record Page<T>(List<T> rows, long total) {
	}

	/**
	 * 当前派工的现场准备和工时核对。
	 * @param installed 数据库中是否已安装本期保护
	 * @param actorId 实际登录人员主键文本
	 * @param canSubmit 本人有工时申报权限
	 * @param canReview 当前用户有独立审核权限
	 * @param canBind 本工序准备前可核定班组
	 * @param canBeginSetup 本原派工可开始实体准备
	 * @param canManageSetup 本人可完成或取消当前准备段
	 * @param arrange 实际派工
	 * @param crew 已绑定的原班组
	 * @param openSetup 当前未结束的准备时段
	 * @param sources 原时间段分页
	 * @param entries 可按权限查看的实际工时明细分页
	 * @param totals 本派工各类工时的当前人秒与人数
	 */
	public record Workbench(boolean installed, String actorId, boolean canSubmit, boolean canReview, boolean canBind,
			boolean canBeginSetup, boolean canManageSetup, Dispatch arrange, Crew crew, Source openSetup,
			Page<Source> sources, Page<Entry> entries, List<Total> totals) {
	}
}
