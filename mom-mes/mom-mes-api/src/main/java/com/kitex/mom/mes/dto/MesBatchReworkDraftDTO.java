package com.kitex.mom.mes.dto;

/** QMS 已提交批返工建单意向的内部交付合同。 */
public final class MesBatchReworkDraftDTO {

	private MesBatchReworkDraftDTO() {
	}

	/**
	 * 按原请求接收已判退的批返工工单草稿。MES 从数据库读取正式原件和已批准份额。
	 *
	 * @param tenantId 质检人员当前授权租户主键
	 * @param factoryCode 质检人员当前授权工厂编码
	 * @param taskId 原工序检验任务主键文本
	 * @param basisId 已批准批返工申请 UUID
	 * @param actionId 已提交的原建单动作 UUID
	 * @param requestId 由批返工申请生成的永久 MES 建单请求号
	 */
	public record Command(Long tenantId, String factoryCode, String taskId, String basisId, String actionId,
			String requestId) {
	}
}
