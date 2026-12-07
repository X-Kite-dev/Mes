package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 期间报表队列与不可变快照。本人的读取全部显式限定租户、工厂和用户。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsFirstPassReportMapper {

	boolean available();

	int enqueue(@Param("owner") Owner owner, @Param("request") Query request);

	String readRun(@Param("owner") Owner owner, @Param("id") String id);

	List<String> recent(@Param("owner") Owner owner);

	String readPage(@Param("owner") Owner owner, @Param("id") String id, @Param("filter") RowFilter filter);

	/** 每次认领使用短事务和数据库互斥锁，跨实例保持单份重查询。 */
	boolean tryDispatchLock();

	int exhaustExpiredLeases();

	int purgeExpired();

	int claim(@Param("token") String token);

	String claimed(@Param("token") String token);

	/** @return 本次一致性读取开始时的 UTC 观察时刻。 */
	String snapshotTime();

	/** 同工作事务将全部原件写入快照，只有随后成功发布才会提交。 */
	int insertRows(@Param("job") ClaimedJob job, @Param("product") String product);

	int finish(@Param("job") ClaimedJob job, @Param("summary") String summary);

	int fail(@Param("job") ClaimedJob job, @Param("message") String message);

	/** @param tenant 实际租户 @param factory 实际工厂 @param user 实名用户主键 */
	record Owner(Long tenant, String factory, Long user) {
	}

	/**
	 * @param id 客户端稳定请求 UUID
	 * @param product 物料原码
	 * @param process 主工序原码
	 * @param from 半开期间起点
	 * @param to 半开期间终点
	 */
	record Query(String id, String product, String process, LocalDateTime from, LocalDateTime to) {
	}

	/**
	 * @param id 已认领的报表 UUID
	 * @param token 当前尝试的隔离令牌
	 * @param tenant 原提交的实际租户
	 * @param factory 原提交的实际工厂
	 * @param product 原提交的物料
	 * @param process 原提交的工序
	 * @param from 原提交报工期间的本地整秒起点
	 * @param to 原提交报工期间的本地整秒终点
	 */
	record ClaimedJob(String id, String token, Long tenant, String factory, String product, String process, String from, String to) {
	}

	/**
	 * @param kind 快照原件或待归属原件类别
	 * @param unit 归属原件的冻结单位
	 * @param day 可选的原报工日期
	 * @param dimension 可选的班次、产线或组合筛选
	 * @param shiftCode 精确班次码，可空表示待归属
	 * @param lineCode 精确产线码，可空表示待归属
	 * @param lineId 稳定冻结产线主键文本
	 * @param orderCode 可选的原工单编码
	 * @param routeNodeCode 可选的稳定工艺节点编码
	 * @param page 页码，从 1 开始
	 * @param size 页内原件上限
	 * @param offset 固定快照记录的偏移量
	 */
	record RowFilter(String kind, String unit, LocalDate day, String dimension, String shiftCode, String lineCode, String lineId,
				String orderCode, String routeNodeCode, int page, int size, int offset) {
	}
}
