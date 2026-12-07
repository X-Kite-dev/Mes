package com.kitex.mom.mdm.agent.dto;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.Map;

/**
 * BOM 工程变更在原 MDM 业务单冻结的只读证据。仅保留调查所需的标识、数量和有限样本。
 *
 * @param schemaVersion 证据合同版本
 * @param tenantId 实际实名租户的十进制字符串
 * @param factoryCode 当前授权工厂编码
 * @param ecnId 原工程变更主键的十进制字符串
 * @param ecnNo 原工程变更单号
 * @param productCode 原工程变更产品编码
 * @param sourceBomId 旧基线 BOM 主键，无默认基线时为空
 * @param targetBomId 本次目标 BOM 主键
 * @param status 原 ECN 当前办理状态
 * @param disposition 原 ECN 已保存的在制处置约定
 * @param fingerprint 原申请冻结指纹
 * @param evidenceVersion 原快照证据版本
 * @param submittedTime 原申请提交时间，ISO 本地日期时间
 * @param coverage 原冻结 V2 精确引用或历史未核定
 * @param differenceCount 原冻结 BOM 差异总项数
 * @param referenceCount 原冻结精确引用总数，历史未核定时为零且不表示无影响
 * @param referenceCounts 各来源原冻结精确引用数，历史未核定时为空
 * @param differences 按原顺序提取的有限差异摘要
 * @param referenceSamples 各域轮询抽取的有限精确引用样本
 * @param limitations 冻结观察与有限样本的正常使用边界
 * @param dataGaps 来源确实缺失或未核定时的证据缺口
 */
public record MdmBomEcnEvidence(
		String schemaVersion, String tenantId, String factoryCode, String ecnId, String ecnNo,
		String productCode, String sourceBomId, String targetBomId, String status, String disposition,
		String fingerprint, int evidenceVersion, String submittedTime, String coverage, int differenceCount,
		int referenceCount, Map<String, Integer> referenceCounts, List<Difference> differences,
		List<ReferenceSample> referenceSamples, List<String> limitations, List<String> dataGaps) {

	/**
	 * 原单只读查询。使用 JSON 节点拒绝把数字主键隐式转换成字符串，防止调用方已丢失精度。
	 *
	 * @param ecnId 原 ECN 主键，须为正整数文本
	 * @param factoryCode 须与所选工厂请求头完全一致的文本编码
	 */
	public record Query(@NotNull JsonNode ecnId, @NotNull JsonNode factoryCode) {
	}

	/**
	 * BOM 差异只保留项名和变化种类，原字段值继续在原 ECN 查看。
	 *
	 * @param item BOM 抬头标识 HEADER 或原物料编码
	 * @param changeType ADDED、REMOVED 或 MODIFIED
	 */
	public record Difference(String item, String changeType) {
	}

	/**
	 * 可回查的冻结引用元数据。样本顺序与总数不用于推算当前在制。
	 *
	 * @param domain 原引用来源类型
	 * @param id 原业务行主键的十进制字符串
	 * @param number 原业务单号，可空
	 * @param status 原冻结行状态，可空
	 * @param matchKind 直接引用 HEADER、快照引用 SNAPSHOT 或父 BOM PARENT_BOM
	 * @param matchedBomIds 原精确命中的 BOM 主键，父 BOM 链路没有该字段时为空列表
	 */
	public record ReferenceSample(String domain, String id, String number, String status,
			String matchKind, List<String> matchedBomIds) {
	}
}
