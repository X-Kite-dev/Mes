package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 手工制程报废永久审核原件。读及追加均沿显式租户、工厂及原单主键。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesScrapAuditEventMapper {

	/** 查询已安装的审核事件表；发布前的旧库依靠原流程。 */
	@Select("SELECT to_regclass('mom_mes.mes_manual_scrap_audit_event') IS NOT NULL")
	@Options(useCache = false)
	boolean installed();

	/** 按已锁原单、同轮审核读取唯一正向原件。 */
	@Select("""
			SELECT id, tenant_id, factory_code, scrap_id, audit_version, action, actor_id, actor_account, occurred_at,
				task_id, work_order, material_code, quantity, unit, unit_basis, reason_code, reason, original_event_id
			FROM mom_mes.mes_manual_scrap_audit_event
			WHERE (tenant_id,factory_code,scrap_id,audit_version,action)=(#{tenant},#{factory},#{scrap},#{version},'APPROVED')
			""")
	@Options(useCache = false)
	Entry approved(@Param("tenant") Long tenant, @Param("factory") String factory,
				@Param("scrap") Long scrap, @Param("version") Integer version);

	/** 同一个查看范围内返回最近的永久审核及撤审原件。 */
	@Select("""
			SELECT id, tenant_id, factory_code, scrap_id, audit_version, action, actor_id, actor_account, occurred_at,
				task_id, work_order, material_code, quantity, unit, unit_basis, reason_code, reason, original_event_id
			FROM mom_mes.mes_manual_scrap_audit_event
			WHERE (tenant_id,factory_code,scrap_id)=(#{tenant},#{factory},#{scrap})
			ORDER BY audit_version DESC, id DESC
			LIMIT 501
			""")
	@Options(useCache = false)
	List<Entry> history(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("scrap") Long scrap);

	/** 原单状态、计划回写和该行审核原件须在同一事务提交。 */
	@Insert("""
			INSERT INTO mom_mes.mes_manual_scrap_audit_event (
				id, tenant_id, factory_code, scrap_id, audit_version, action, actor_id, actor_account, occurred_at,
				task_id, work_order, material_code, quantity, unit, unit_basis, reason_code, reason, original_event_id
			) VALUES (
				#{id}, #{tenantId}, #{factoryCode}, #{scrapId}, #{auditVersion}, #{action}, #{actorId}, #{actorAccount},
				#{occurredAt}, #{taskId}, #{workOrder}, #{materialCode}, #{quantity}, #{unit}, #{unitBasis}, #{reasonCode},
				#{reason}, #{originalEventId}
			)
			""")
	int append(Entry entry);

	/**
	 * @param id 本动作唯一主键
	 * @param tenantId 当前实际租户
	 * @param factoryCode 当前实际工厂
	 * @param scrapId 报废单主键
	 * @param auditVersion 同一原单的审核轮次
	 * @param action 正向审核或正式撤审
	 * @param actorId 实际作业账号主键
	 * @param actorAccount 发生时实际账号
	 * @param occurredAt 服务器业务时刻
	 * @param taskId 真实关联生产工单主键
	 * @param workOrder 真实关联生产工单编码
	 * @param materialCode 原物料编码
	 * @param quantity 本轮审核的实际填报量，正额
	 * @param unit 原量对应的单位
	 * @param unitBasis 原单位确定方式
	 * @param reasonCode 原废品类型编码
	 * @param reason 原报废理由
	 * @param originalEventId 反向所关联的永久原审核主键
	 */
	record Entry(Long id, Long tenantId, String factoryCode, Long scrapId, int auditVersion, String action,
				Long actorId, String actorAccount, LocalDateTime occurredAt, Long taskId, String workOrder, String materialCode,
				BigDecimal quantity, String unit, String unitBasis, String reasonCode, String reason, Long originalEventId) {
	}
}
