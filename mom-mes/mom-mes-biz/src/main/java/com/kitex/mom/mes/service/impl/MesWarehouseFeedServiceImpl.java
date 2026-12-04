package com.kitex.mom.mes.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.service.MomUser;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.dto.MdmMaterialMeasureDTO;
import com.kitex.mom.mdm.entity.MdmMaterialEntity;
import com.kitex.mom.mdm.feign.RemoteMaterialService;
import com.kitex.mom.mdm.feign.RemoteProcessRouteService;
import com.kitex.mom.mes.dto.*;
import com.kitex.mom.mes.entity.*;
import com.kitex.mom.mes.enums.ReportStatusEnum;
import com.kitex.mom.mes.enums.WarehouseOutBizTypeEnum;
import com.kitex.mom.mes.event.FeedRecordSaveEvent;
import com.kitex.mom.mes.mapper.*;
import com.kitex.mom.mes.service.MesReportMaterialConsumeService;
import com.kitex.mom.mes.service.MesWarehouseFeedBirthService;
import com.kitex.mom.mes.service.MesWarehouseFeedService;
import com.kitex.mom.mes.service.MesWarehouseLiveStockService;
import com.kitex.mom.mes.service.impl.material.MesProductionFeedAllocationPlanner;
import com.kitex.mom.mes.util.MesMaterialSubstituteResolver;
import com.kitex.mom.qms.api.feign.RemotePurchaseService;
import com.kitex.mom.qms.entity.QmsInspectionPurchaseTaskEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/**
 * 线边库投料记录
 *
 * @author kitex
 * @date 2025-02-20 17:22:19
 */
@Service
@RequiredArgsConstructor
public class MesWarehouseFeedServiceImpl extends ServiceImpl<MesWarehouseFeedMapper, MesWarehouseFeedEntity> implements MesWarehouseFeedService {

	private final MesWarehouseLiveStockService liveStockService;
	private final MesTaskMapper mesTaskMapper;
	private final MesReworkMaterialPlanService reworkMaterialPlans;
	private final MesTaskArrangeMapper arrangeMapper;
	private final RemoteMaterialService remoteMaterialService;
	private final ApplicationEventPublisher applicationEventPublisher;
	private final RemoteProcessRouteService remoteProcessRouteService;
	private final RemotePurchaseService remotePurchaseService;
	private final MesMaterialConsumptionModeResolver consumptionModes;
	private final MesStartMaterialBindingReader materialBindings;
	private final MesReportMaterialConsumeService reportMaterialConsumeService;
	private final MesMaterialSourceEligibility sourceEligibility;
	private final MesActualFactoryAccessService factoryAccess;
	private final MesTaskReportMapper reportMapper;
	private final MesExecutionTaskLock executionTaskLock;
	private final MesProductionFeedAllocationPlanner feedAllocationPlanner;
	private final MesProductionMaterialReversalMapper materialReversalMapper;
	private final MesPhysicalTransformCodec proofCodec;
	private final MesWarehouseFeedBirthService feedBirths;
	private final MesPhysicalTransformSourceScopeLock executionLocks;
	private final MesTerminalExecutionGuard terminalGuard;
	private final MesPieceMaterialSelectionService pieceMaterials;

	private final MesComponentAssemblyMapper componentAssembly;
	private final MesAssemblyReworkSwapMapper reworkSwaps;
	private final MesMaterialExecutionGuard materialExecution;

	/** {@inheritDoc} */
	@Override
	@Transactional(readOnly = true)
	public IPage<MesWarehouseFeedEntity> pageForWorkOrder(Page<MesWarehouseFeedEntity> page, String taskCode) {
		return readWorkOrderFeeds(page, taskCode, factoryAccess.require("read"));
	}

	private IPage<MesWarehouseFeedEntity> readWorkOrderFeeds(Page<MesWarehouseFeedEntity> page,
			String taskCode, String factory) {
		if (StrUtil.isBlank(taskCode)) {
			throw new CheckedException("请提供投料记录所属的完整生产工单号");
		}
		page.setSize(Math.min(100, Math.max(1, page.getSize())));
		page.setCurrent(Math.max(1, page.getCurrent()));
		return page(page, new LambdaQueryWrapper<MesWarehouseFeedEntity>()
				.select(MesWarehouseFeedEntity::getId, MesWarehouseFeedEntity::getTenantId, MesWarehouseFeedEntity::getFactoryCode,
						MesWarehouseFeedEntity::getTaskCode, MesWarehouseFeedEntity::getArrangeCode, MesWarehouseFeedEntity::getProduceTaskCode,
						MesWarehouseFeedEntity::getRequirementMatCode, MesWarehouseFeedEntity::getReservationNo, MesWarehouseFeedEntity::getSubstituteFlag,
						MesWarehouseFeedEntity::getSubstituteRatio, MesWarehouseFeedEntity::getMatCode, MesWarehouseFeedEntity::getMatUnit,
						MesWarehouseFeedEntity::getMatBatch, MesWarehouseFeedEntity::getMatBarcode, MesWarehouseFeedEntity::getFeedNum, MesWarehouseFeedEntity::getWithdrawnNum,
						MesWarehouseFeedEntity::getUsedNum, MesWarehouseFeedEntity::getFeedTime)
				.eq(MesWarehouseFeedEntity::getTenantId, TenantContextHolder.getTenantId())
				.eq(MesWarehouseFeedEntity::getFactoryCode, factory)
				.eq(MesWarehouseFeedEntity::getTaskCode, taskCode)
				.orderByDesc(MesWarehouseFeedEntity::getId));
	}

	/** {@inheritDoc} */
	@Override
	@Transactional(readOnly = true)
	public IPage<MesWorkOrderFeedDTO> workOrderBalances(Page<MesWarehouseFeedEntity> page, String taskCode) {
		String factory = factoryAccess.require("read");
		var feeds = readWorkOrderFeeds(page, taskCode, factory);
		var rows = feeds.getRecords();
		if (rows.isEmpty()) {
			return feeds.convert(MesWorkOrderFeedDTO::new);
		}
		var orders = rows.stream()
				.filter(f -> MesFeedDemandBalances.relevant(f.getRequirementMatCode(), f.getMatCode(), f.getSubstituteFlag()))
				.map(MesWarehouseFeedEntity::getTaskCode).collect(Collectors.toSet());
		var balances = new MesFeedDemandBalances(mesTaskMapper, TenantContextHolder.getTenantId(), factory, orders);
		return feeds.convert(f -> new MesWorkOrderFeedDTO(f, balances.read(taskCode, f.getRequirementMatCode(),
				f.getMatCode(), f.getSubstituteFlag(), f.getSubstituteRatio(), f.getMatUnit(),
				f.getUsedNum(), f.getWithdrawnNum(), f.remainingQuantity())));
	}

	/**
	 * 实际新投料：原工单/派工锁内核BOM，保存一份新feed并真实领出库存。
	 * 原单位数量及每条实际OUT来源须精确一致；Boolean外部接口保持兼容，不把库存条码当重试号。
	 */
	@Override
	@Transactional(rollbackFor = Exception.class)
	public Boolean saveFeed(MesWarehouseFeedEntity feed) {
		saveAuthorizedFeed(feed, null);
		return Boolean.TRUE;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
	public MesWarehouseFeedEntity saveTransformReleaseFeed(MesWarehouseFeedEntity feed, long stockId,
			long releaseReceiptId, BigDecimal expectedBalance, String receivingWorksite) {
		return saveAuthorizedFeed(feed, new PinnedFeedSource(stockId, releaseReceiptId, null,
				expectedBalance, receivingWorksite, false));
	}

	/** {@inheritDoc} */
	@Override
	@Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
	public MesWarehouseFeedEntity saveAssemblySubassemblyFeed(MesWarehouseFeedEntity feed, long stockId,
			long sourceReportId, String receivingWorksite) {
		require(stockId > 0 && sourceReportId > 0 && feed != null && feed.getFeedNum() != null
						&& BigDecimal.ONE.compareTo(feed.getFeedNum()) == 0 && StrUtil.isNotBlank(feed.getMatBarcode())
						&& StrUtil.isNotBlank(receivingWorksite),
				"装配交接须指定原合格报工、实际工位及所扫半成品整件");
		return saveAuthorizedFeed(feed, new PinnedFeedSource(stockId, null, sourceReportId,
				BigDecimal.ONE, receivingWorksite, false));
	}

	/** {@inheritDoc} */
	@Override
	@Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
	public MesWarehouseFeedEntity saveAssemblyRecoveredComponentFeed(MesWarehouseFeedEntity feed, long stockId,
			long releaseReceiptId, String receivingWorksite) {
		require(stockId > 0 && releaseReceiptId > 0 && feed != null && feed.getFeedNum() != null
						&& BigDecimal.ONE.compareTo(feed.getFeedNum()) == 0 && StrUtil.isNotBlank(feed.getMatBarcode())
						&& StrUtil.isNotBlank(receivingWorksite),
				"旧件交接须提供实际工位、原件码和独立质量放行回执");
		return saveAuthorizedFeed(feed, new PinnedFeedSource(stockId, releaseReceiptId, null,
				BigDecimal.ONE, receivingWorksite, true));
	}

	private MesWarehouseFeedEntity saveAuthorizedFeed(MesWarehouseFeedEntity feed, PinnedFeedSource pinned) {
		String factory = factoryAccess.require("write");
		feedBirths.assertReady();
		Long tenant = TenantContextHolder.getTenantId();
		if (feed == null || feed.getId() != null || feed.getFeedNum() == null
				|| (feed.getTenantId() != null && !Objects.equals(feed.getTenantId(), tenant))
				|| (StrUtil.isNotBlank(feed.getFactoryCode()) && !Objects.equals(feed.getFactoryCode(), factory))) {
			throw new CheckedException("新投料禁止指定主键或跨租户工厂，数量必须明确");
		}
		proofCodec.code(feed.getTaskCode(), "投料工单", 100);
		proofCodec.code(feed.getArrangeCode(), "投料派工", 100);
		proofCodec.quantity(proofCodec.amount(feed.getFeedNum()), false, "投料原量");
		// 独立saveFeed也先定位真实派工；不能只在外层命令补冻结，或凭客户端工单选锁。
		var ownership = arrangeMapper.selectList(new LambdaQueryWrapper<MesTaskArrangeEntity>()
				.eq(MesTaskArrangeEntity::getTenantId, tenant).eq(MesTaskArrangeEntity::getFactoryCode, factory)
				.eq(MesTaskArrangeEntity::getCode, feed.getArrangeCode()).last("LIMIT 2"));
		require(ownership.size() == 1 && Objects.equals(ownership.get(0).getTaskCode(), feed.getTaskCode()),
				"投料工单与实际派工来源不一致");
		materialExecution.task(ownership.get(0).getTaskCode());
		executionLocks.task(tenant, factory, feed.getTaskCode());
		var tasks = mesTaskMapper.selectList(new LambdaQueryWrapper<MesTaskEntity>()
				.eq(MesTaskEntity::getTenantId, tenant).eq(MesTaskEntity::getFactoryCode, factory)
				.eq(MesTaskEntity::getCode, feed.getTaskCode()).orderByAsc(MesTaskEntity::getId)
				.last("LIMIT 2 FOR UPDATE NOWAIT"));
		if (tasks.size() != 1) {
			throw new CheckedException("投料工单未唯一归属当前实际租户工厂");
		}
		MesTaskEntity mesTask = tasks.get(0);
		var arranges = arrangeMapper.selectList(new LambdaQueryWrapper<MesTaskArrangeEntity>()
				.eq(MesTaskArrangeEntity::getTenantId, tenant).eq(MesTaskArrangeEntity::getFactoryCode, factory)
				.eq(MesTaskArrangeEntity::getTaskCode, mesTask.getCode())
				.eq(MesTaskArrangeEntity::getCode, feed.getArrangeCode()).orderByAsc(MesTaskArrangeEntity::getId)
				.last("LIMIT 2 FOR UPDATE NOWAIT"));
		if (arranges.size() != 1) {
			throw new CheckedException("投料派工未唯一归属当前工单");
		}
		MesTaskArrangeEntity arrange = arranges.get(0);
		require(Objects.equals(ownership.get(0).getId(), arrange.getId())
						&& Objects.equals(ownership.get(0).getProduceTaskCode(), arrange.getProduceTaskCode()),
				"投料派工归属已变化，请重新核对");
		if (pinned != null) {
			require(StrUtil.isNotBlank(pinned.receivingWorksite())
					&& Objects.equals(arrange.getActualWorksiteCode(), pinned.receivingWorksite()),
					"目标派工尚未接收，或当前实际接收工位已变化");
			if (pinned.assemblyComponent()) {
				// 严格齐套需要先实际投料再开工；已有开工的派工仍按已冻结工位正常补给。
				boolean beforeStart = "RECEIVE".equals(arrange.getStatus()) && arrange.getStartTime() == null;
				boolean running = "PRODUCT".equals(arrange.getStatus()) && arrange.getStartTime() != null;
				require((beforeStart || running) && MesAssemblySlotEngineering.configured(arrange),
						"装配件须领入已接收待开工或正在生产的冻结装配派工");
			}
		}
		var consumptionMode = consumptionModes.resolve(arrange);
		require(consumptionMode != MesMaterialConsumptionModeResolver.Mode.BACKFLUSH,
				"原派工固定为倒冲模式，不能再次手工投料扣库");
		terminalGuard.assertUnoccupied(arrange);
		if (!Set.of("DISPATCH", "PRODUCT").contains(mesTask.getStatus())
				|| !Set.of("UN_RECEIVE", "RECEIVE", "PRODUCT", "PAUSE").contains(arrange.getStatus())) {
			throw new CheckedException("只有有效已派工/生产中的工单及未完工关闭派工可新增投料");
		}
		proofCodec.code(arrange.getProduceTaskCode(), "实际投料工序任务", 100);
		if (StrUtil.isNotBlank(feed.getProduceTaskCode())
				&& !Objects.equals(feed.getProduceTaskCode(), arrange.getProduceTaskCode())) {
			throw new CheckedException("请求工序任务与实际投料派工不一致");
		}
		feed.setProduceTaskCode(arrange.getProduceTaskCode());
		feed.setFactoryCode(factory);
		feed.setTenantId(tenant);
		reworkMaterialPlans.assertMaterialPreparationReady(mesTask);
		var bindings = MesMaterialConsumptionModeResolver.manualFeedBindings(mesTask, arrange, consumptionMode,
				feed.getMatCode(), feed.getRequirementMatCode());
		require(bindings.size() == 1, "当前工序有多个可用需求，请选择本次投料对应的需求物料");
		var binding = bindings.get(0);
		feed.setRequirementMatCode(binding.requirementMatCode());
		feed.setSubstituteFlag(binding.substitute());
		feed.setSubstituteRatio(binding.ratio());
		feed.setSubstitutePolicySnapshot(JSONUtil.toJsonStr(binding));
		if (mesTask.getReworkMaterialPlanId() != null) {
			assertReworkFeedBudget(mesTask, feed, binding);
		}
		var lineage = pinned == null ? bindLineStockLineage(mesTask, feed)
				: bindPinnedStock(mesTask, arrange, feed, pinned);
		// 2.每次实际领料保存独立新记录，不按相同批次合并来源。
		feed.setFeedTime(LocalDateTime.now());
		MomUser user = SecurityUtils.getUser();
		feed.setFeedPersonCode(user.getUsername());
		feed.setFeedPersonName(user.getName());
		// 查找物料信息
		var materialResponse = remoteMaterialService.getDetails(feed.getMatCode());
		MdmMaterialEntity material = materialResponse == null ? null : materialResponse.getData();
		if (materialResponse == null || !materialResponse.isOk() || material == null
				|| !Boolean.TRUE.equals(material.getStatus())
				|| !Objects.equals(material.getMaterialCode(), feed.getMatCode())
				|| !Objects.equals(material.getTenantId(), tenant) ||
				!Objects.equals(material.getFactoryCode(), factory)) {
			throw new CheckedException("投料物料未启用或当前租户工厂原计量不可核验");
		}
		proofCodec.code(material.getBasicUnit(), "投料原单位", 100);
		require(pinned == null || Objects.equals(feed.getMatUnit(), material.getBasicUnit()),
				"正式来源原单位与目标基本单位不一致，不允许按当前物料换算");
		if (pinned != null && pinned.assemblyComponent()) {
			require(Boolean.TRUE.equals(material.getSerialManaged()), "交接原件物料必须处于逐件序列号管理");
		}
		feed.setMatUnit(material.getBasicUnit());
		feed.setMatSpec(material.getSpecificationModel());
		feed.setMatName(material.getMaterialName());
		// 设置物料锁定状态为未锁定
		feed.setIsLock(Boolean.FALSE);

		// 查询质量 得到质检结果
		if (pinned == null) {
			QmsInspectionPurchaseTaskEntity inspectionPurchaseTask = remotePurchaseService.getTaskByMatCodeAndSupplierCodeAndBatchNo(
					feed.getMatCode(), feed.getSupplierCode(), feed.getMatBatch()).getData();
			if (Objects.nonNull(inspectionPurchaseTask)) {
				feed.setInspectionTaskId(inspectionPurchaseTask.getId());
				feed.setInspectionResult(inspectionPurchaseTask.getResult());
			}
		}
		feed.setFactoryCode(mesTask.getFactoryCode());
		feed.setTenantId(mesTask.getTenantId());
		feed.setUsedNum(BigDecimal.ZERO);
		feed.setId(IdWorker.getId());
		feed.setDelFlag("0");
		feed.setCreateBy(user.getUsername());
		feed.setCreateTime(feed.getFeedTime());
		feed.setUpdateBy(null);
		feed.setUpdateTime(null);
		if (!save(feed)) {
			throw new CheckedException("投料记录保存失败");
		}
		verifySavedFeed(feed);
		// 3.出库
		MesWarehouseLiveStockInoutDTO inoutDTO = new MesWarehouseLiveStockInoutDTO();
		BeanUtil.copyProperties(feed, inoutDTO);
		inoutDTO.setBillId(feed.getId());
		inoutDTO.setBillNo(feed.getArrangeCode());
		inoutDTO.setResourceNo("MES-FEED-" + feed.getId());
		inoutDTO.setNum(feed.getFeedNum());
		inoutDTO.setProduceTaskCode(null);
		inoutDTO.setBizType(WarehouseOutBizTypeEnum.FEEDING.getCode());
		if (lineage.assemblySource() != null) {
			// 实际出流保留库存原归属，投料主账记录目标派工及接收工位。
			inoutDTO.setSourceReportId(lineage.assemblySource().sourceReportId());
			inoutDTO.setMatDetailType(pinned.recoveredComponent() ? "WIP" : "SEMI_FINISHED");
		}
		var receipt = liveStockService.outStockWithReceipt(inoutDTO, lineage);
		verifyFeedOut(feed, receipt);
		if (pinned != null && pinned.assemblyComponent()) {
			require(receipt.lines().size() == 1, "原件交接须有且只有一笔实际整件领出");
			var issued = receipt.lines().get(0);
			require(Objects.equals(issued.stockId(), lineage.stockId())
							&& Objects.equals(issued.sourceReportId(), pinned.assemblyReportId())
							&& BigDecimal.ONE.compareTo(issued.beforeQuantity()) == 0 && issued.afterQuantity().signum() == 0,
					"实际领出与原库存、报工归属或整件数量不一致");
		}
		feedBirths.record(feed, mesTask, arrange, receipt);
		// 4.保存操作记录
		MesTaskReportFeedVO params = new MesTaskReportFeedVO();
		BeanUtil.copyProperties(feed, params);
		params.setWorkerCode(feed.getFeedPersonCode());
		params.setWorkerName(feed.getFeedPersonName());
		params.setFeedNum(feed.getFeedNum());
		params.setTransferCode(feed.getMatBarcode());
		params.setFactoryCode(mesTask.getFactoryCode());
		applicationEventPublisher.publishEvent(new FeedRecordSaveEvent(this, params));
		return feed;
	}

	/** 父工单和接收派工锁内取唯一库存，保留正式来料的原库位、效期及同件标识。 */
	private MesWarehouseStockOutReceiptDTO.Lineage bindPinnedStock(MesTaskEntity task, MesTaskArrangeEntity arrange,
			MesWarehouseFeedEntity feed, PinnedFeedSource pinned) {
		var source = liveStockService.getOne(new LambdaQueryWrapper<MesWarehouseLiveStockEntity>()
				.eq(MesWarehouseLiveStockEntity::getId, pinned.stockId())
				.eq(MesWarehouseLiveStockEntity::getTenantId, task.getTenantId())
				.eq(MesWarehouseLiveStockEntity::getFactoryCode, task.getFactoryCode())
				.last("FOR UPDATE NOWAIT"));
		require(source != null && source.getNum() != null
				&& pinned.expectedBalance().compareTo(source.getNum()) == 0
				&& feed.getFeedNum().compareTo(source.getNum()) <= 0
				&& Objects.equals(source.getMatCode(), feed.getMatCode())
				&& Objects.equals(source.getMatUnit(), feed.getMatUnit())
				&& "0".equals(source.getStatus()) && StrUtil.isBlank(source.getJudgeStatus())
				&& (source.getMatValidEndDate() == null || !source.getMatValidEndDate().isBefore(LocalDate.now())),
				"精确来源库存数量、位置或质量已变化，请核实物后重试");
		MesWarehouseStockOutReceiptDTO.AssemblySource assemblySource = null;
		if (pinned.assemblyReportId() == null) {
			require(Objects.equals(source.getQualityReleaseReceiptId(), pinned.releaseReceiptId())
							&& "RELEASED".equals(source.getInspectionStatus()),
					"原质量放行回执与实际库存不一致");
			if (pinned.recoveredComponent()) {
				// 放行库存沿独立质量回执追溯，不登记为原总成报工的良品产出。
				require(source.getQualityOriginCaseId() != null && source.getSourceReportId() == null
								&& source.getMaterialReceiptId() == null && "WIP".equals(source.getMatDetailType())
								&& Objects.equals(source.getMatBarcode(), feed.getMatBarcode()),
						"所扫旧件与原隔离案独立放行的整件库存不一致");
				assemblySource = new MesWarehouseStockOutReceiptDTO.AssemblySource(null, arrange.getId(),
						pinned.releaseReceiptId());
			}
		} else {
			require(Objects.equals(source.getSourceReportId(), pinned.assemblyReportId())
							&& Objects.equals(source.getMatBarcode(), feed.getMatBarcode())
							&& "SEMI_FINISHED".equals(source.getMatDetailType()) && source.getMaterialReceiptId() == null
							&& Set.of("RELEASED", "NOT_REQUIRED").contains(Objects.toString(source.getInspectionStatus(), "")),
					"所扫子总成不是该子工单已放行的原半成品整件");
			assemblySource = new MesWarehouseStockOutReceiptDTO.AssemblySource(pinned.assemblyReportId(), arrange.getId());
		}
		sourceEligibility.assertEligible(task, source, feed.getRequirementMatCode(), feed.getSubstituteRatio());
		feed.setReservationNo(source.getReservationNo());
		feed.setMatBatch(source.getMatBatch());
		feed.setMatBarcode(source.getMatBarcode());
		feed.setWarehouseCode(source.getWarehouseCode());
		feed.setWarehouseName(source.getWarehouseName());
		feed.setSiteCode(source.getSiteCode());
		feed.setSiteName(source.getSiteName());
		feed.setContainerCode(source.getContainerCode());
		feed.setContainerName(source.getContainerName());
		feed.setMatProduceDate(source.getMatProduceDate());
		feed.setMatValidPeriod(source.getMatValidPeriod());
		feed.setMatValidEndDate(source.getMatValidEndDate());
		return new MesWarehouseStockOutReceiptDTO.Lineage(source.getReservationNo(), source.getRequirementMatCode(),
				source.getId(), pinned.recoveredComponent() ? null : pinned.releaseReceiptId(), assemblySource);
	}

	/** 转换放行与装配交接分别携带独立原件，均不得转入自动库存匹配。 */
	/** 受控直接出库的同事务证据。返工旧件和末序子总成使用不同来源凭证。 */
	private record PinnedFeedSource(long stockId, Long releaseReceiptId, Long assemblyReportId,
			BigDecimal expectedBalance, String receivingWorksite, boolean recoveredComponent) {

		private boolean assemblyComponent() {
			return assemblyReportId != null || recoveredComponent;
		}
	}

	/**
	 * 普通投料和返工投料均核真实持久值，不允许feed先舍入再扣出更大的原实物量。
	 */
	private void verifySavedFeed(MesWarehouseFeedEntity expected) {
		var stored = getById(expected.getId());
		if (stored == null || stored.getFeedNum() == null || stored.getFeedNum().compareTo(expected.getFeedNum()) != 0
				|| stored.getSubstituteRatio() == null ||
				stored.getSubstituteRatio().compareTo(expected.getSubstituteRatio()) != 0
				|| stored.getUsedNum() == null || stored.getUsedNum().signum() != 0
				|| !Objects.equals(stored.getTenantId(), expected.getTenantId())
				|| !Objects.equals(stored.getFactoryCode(), expected.getFactoryCode())
				|| !Objects.equals(stored.getTaskCode(), expected.getTaskCode())
				|| !Objects.equals(stored.getProduceTaskCode(), expected.getProduceTaskCode())
				|| !Objects.equals(stored.getArrangeCode(), expected.getArrangeCode())
				|| !Objects.equals(stored.getMatCode(), expected.getMatCode())
				|| !Objects.equals(stored.getMatUnit(), expected.getMatUnit())
				|| !Objects.equals(stored.getMatBatch(), expected.getMatBatch())
				|| !Objects.equals(stored.getMatBarcode(), expected.getMatBarcode())
				|| !Objects.equals(stored.getSupplierCode(), expected.getSupplierCode())
				|| !Objects.equals(stored.getSiteCode(), expected.getSiteCode())
				|| !Objects.equals(stored.getRequirementMatCode(), expected.getRequirementMatCode())
				|| !Objects.equals(stored.getSubstituteFlag(), expected.getSubstituteFlag())
				|| !Objects.equals(stored.getReservationNo(), expected.getReservationNo())
				|| !"0".equals(stored.getDelFlag()) || !Boolean.FALSE.equals(stored.getIsLock())) {
			throw new CheckedException("实际投料原量、单位或派工归属回读不一致，已回滚");
		}
	}

	/**
	 * 只核本次真实OUT全集；不能按批次事后拼来源，也不把该回执冒充完整永久出生账。
	 */
	private void verifyFeedOut(MesWarehouseFeedEntity feed, MesWarehouseStockOutReceiptDTO receipt) {
		if (receipt == null || !"STOCK_LINE_V1".equals(receipt.version())
				|| !Objects.equals(receipt.tenantId(), feed.getTenantId())
				|| !Objects.equals(receipt.factoryCode(), feed.getFactoryCode())
				|| !Objects.equals(receipt.billId(), feed.getId())
				|| !Objects.equals(receipt.billNo(), feed.getArrangeCode())
				|| !WarehouseOutBizTypeEnum.FEEDING.getCode().equals(receipt.bizType())
				|| !Objects.equals(receipt.materialCode(), feed.getMatCode())
				|| !Objects.equals(receipt.materialUnit(), feed.getMatUnit())
				|| receipt.quantity() == null || receipt.quantity().compareTo(feed.getFeedNum()) != 0
				|| receipt.lines().isEmpty() || receipt.lines().size() > 5000) {
			throw new CheckedException("实际投料与逐源OUT原回执不一致，已回滚");
		}
		Set<Long> stocks = new HashSet<>();
		Set<Long> flows = new HashSet<>();
		BigDecimal total = BigDecimal.ZERO;
		for (var line : receipt.lines()) {
			if (line.inoutId() == null || line.stockId() == null
					|| !flows.add(line.inoutId()) || !stocks.add(line.stockId())
					|| !Objects.equals(line.billId(), feed.getId())
					|| !Objects.equals(line.billNo(), feed.getArrangeCode())
					|| !Objects.equals(line.resourceNo(), "MES-FEED-" + feed.getId())
					|| !Objects.equals(line.tenantId(), feed.getTenantId())
					|| !Objects.equals(line.factoryCode(), feed.getFactoryCode())
					|| !WarehouseOutBizTypeEnum.FEEDING.getCode().equals(line.bizType())
					|| !"STOCK_LINE_V1".equals(line.proofVersion())
					|| !Objects.equals(line.materialCode(), feed.getMatCode())
					|| !Objects.equals(line.materialUnit(), feed.getMatUnit())
					|| !Objects.equals(line.batchNo(), feed.getMatBatch())
					||
					(StrUtil.isNotBlank(feed.getMatBarcode()) && !Objects.equals(line.barcode(), feed.getMatBarcode()))
					|| !Objects.equals(line.reservationNo(), feed.getReservationNo())
					|| !Objects.equals(line.requirementMaterialCode(), feed.getRequirementMatCode())
					|| !Objects.equals(line.substitute(), feed.getSubstituteFlag())
					|| line.substituteRatio() == null ||
					line.substituteRatio().compareTo(feed.getSubstituteRatio()) != 0
					|| line.quantity() == null || line.quantity().signum() <= 0
					|| line.beforeQuantity() == null || line.afterQuantity() == null ||
					line.afterQuantity().signum() < 0
					|| line.beforeQuantity().subtract(line.afterQuantity()).compareTo(line.quantity()) != 0) {
				throw new CheckedException("实际投料逐源OUT身份、原单位或前后量不守恒，已回滚");
			}
			total = total.add(line.quantity());
		}
		if (total.compareTo(feed.getFeedNum()) != 0) {
			throw new CheckedException("实际OUT全集与投料原量不守恒，已回滚");
		}
	}

	private void assertReworkFeedBudget(MesTaskEntity task, MesWarehouseFeedEntity feed,
	                                    MesMaterialSubstituteResolver.Binding binding) {
		var arrange = arrangeMapper.selectOne(new LambdaQueryWrapper<MesTaskArrangeEntity>()
				.eq(MesTaskArrangeEntity::getCode, feed.getArrangeCode())
				.eq(MesTaskArrangeEntity::getTaskCode, task.getCode())
				.eq(MesTaskArrangeEntity::getTenantId, task.getTenantId())
				.eq(MesTaskArrangeEntity::getFactoryCode, task.getFactoryCode()));
		if (arrange == null) {
			throw new CheckedException("返工投料派工不属于当前工单");
		}
		var requirement = MesMaterialSubstituteResolver.flattenBom(task.getBomSnapshot()).stream()
				.filter(x -> binding.requirementMatCode().equals(x.getMaterialCode())).findFirst()
				.orElseThrow(() -> new CheckedException("物料不在批准返工补料清单"));
		var prior = list(
				new LambdaQueryWrapper<MesWarehouseFeedEntity>().eq(MesWarehouseFeedEntity::getTaskCode, task.getCode())
						.eq(MesWarehouseFeedEntity::getFactoryCode, task.getFactoryCode())
						.eq(MesWarehouseFeedEntity::getTenantId, task.getTenantId())
						.eq(MesWarehouseFeedEntity::getRequirementMatCode, binding.requirementMatCode())
						.last("LIMIT 5001"));
		if (prior.size() > 5000 || feed.getFeedNum() == null || feed.getFeedNum().signum() <= 0) {
			throw new CheckedException("返工投料数量无效或历史超过核验容量");
		}
		BigDecimal used = feed.getFeedNum().divide(binding.ratio(), 8, java.math.RoundingMode.UNNECESSARY);
		for (var row : prior) {
			if (row.getFeedNum() == null || row.getFeedNum().signum() < 0 || row.getSubstituteRatio() == null ||
					row.getSubstituteRatio().signum() <= 0) {
				throw new CheckedException("返工历史投料量或替代比例不明，须先核对实物");
			}
			used = used.add(row.effectiveFeedQuantity().divide(row.getSubstituteRatio(), 8, java.math.RoundingMode.UNNECESSARY));
		}
		if (used.compareTo(requirement.getQuantity().multiply(task.getNoticeNum())) > 0) {
			throw new CheckedException("返工累计投料超过批准补料总量，不得以重复投料绕过额度");
		}
	}

	/**
	 * 条码投料不能只按物料/批次扣减，否则同批次下不同正式预留可能串用。
	 * 由线边实物库存反查并冻结唯一预留来源；无预留号的历史库存保持兼容。
	 */
	private MesWarehouseStockOutReceiptDTO.Lineage bindLineStockLineage(MesTaskEntity task,
	                                                                    MesWarehouseFeedEntity feed) {
		List<MesWarehouseLiveStockEntity> candidates = liveStockService.list(
				new LambdaQueryWrapper<MesWarehouseLiveStockEntity>()
						.eq(MesWarehouseLiveStockEntity::getTenantId, feed.getTenantId())
						.eq(MesWarehouseLiveStockEntity::getFactoryCode, feed.getFactoryCode())
						.eq(MesWarehouseLiveStockEntity::getMatCode, feed.getMatCode())
						.and(process -> process.eq(MesWarehouseLiveStockEntity::getProduceTaskCode,
										feed.getProduceTaskCode())
								.or().isNull(MesWarehouseLiveStockEntity::getProduceTaskCode)
								.or().eq(MesWarehouseLiveStockEntity::getProduceTaskCode, ""))
						.isNull(MesWarehouseLiveStockEntity::getQualityCaseId)
						.isNull(MesWarehouseLiveStockEntity::getSourceUnqualifiedReportId)
						.isNull(MesWarehouseLiveStockEntity::getProductionNgCaptureId)
						.apply("""
								NOT EXISTS (SELECT 1 FROM mom_mes.mes_inventory_quality_case qc
									WHERE qc.id=mes_warehouse_live_stock.quality_origin_case_id
									  AND qc.origin_type IN ('TRANSFORM_NG','REWORK_COMPONENT'))
								""")
						.eq(StrUtil.isNotBlank(feed.getMatBatch()), MesWarehouseLiveStockEntity::getMatBatch,
								feed.getMatBatch())
						.eq(StrUtil.isNotBlank(feed.getSiteCode()), MesWarehouseLiveStockEntity::getSiteCode,
								feed.getSiteCode())
						.eq(StrUtil.isNotBlank(feed.getWarehouseCode()), MesWarehouseLiveStockEntity::getWarehouseCode,
								feed.getWarehouseCode())
						.eq(StrUtil.isNotBlank(feed.getSupplierCode()), MesWarehouseLiveStockEntity::getSupplierCode,
								feed.getSupplierCode())
						.eq(StrUtil.isNotBlank(feed.getMatBarcode()), MesWarehouseLiveStockEntity::getMatBarcode,
								feed.getMatBarcode())
						.eq(StrUtil.isNotBlank(feed.getReservationNo()), MesWarehouseLiveStockEntity::getReservationNo,
								feed.getReservationNo())
						.eq(MesWarehouseLiveStockEntity::getStatus, "0")
						.and(w -> w.isNull(MesWarehouseLiveStockEntity::getMatValidEndDate)
								.or().ge(MesWarehouseLiveStockEntity::getMatValidEndDate, LocalDate.now()))
						.and(w -> w.isNull(MesWarehouseLiveStockEntity::getInspectionStatus)
								.or().in(MesWarehouseLiveStockEntity::getInspectionStatus,
										"NOT_REQUIRED", "RELEASED", "QUALIFIED", "RELEASE", "RECEIVE", "EXEMPTION"))
						.gt(MesWarehouseLiveStockEntity::getNum, BigDecimal.ZERO)
						.orderByAsc(MesWarehouseLiveStockEntity::getId).last("LIMIT 5001"));
		if (candidates.size() > 5000) {
			throw new CheckedException("投料预留谱系候选超过5000行，请收窄范围，不能截断后选择");
		}
		candidates = candidates.stream().filter(stock -> sourceEligibility.eligible(task, stock,
				feed.getRequirementMatCode(), feed.getSubstituteRatio())).toList();
		if (CollUtil.isEmpty(candidates)) {
			throw new CheckedException("线边库存中未找到本次投料对应的实物批次");
		}
		Map<MesWarehouseStockOutReceiptDTO.Lineage, List<MesWarehouseLiveStockEntity>> lineages = candidates.stream()
				.collect(Collectors.groupingBy(item -> new MesWarehouseStockOutReceiptDTO.Lineage(
						item.getReservationNo(), item.getRequirementMatCode())));
		List<MesWarehouseLiveStockEntity> selected;
		if (lineages.size() == 1) {
			selected = lineages.values().iterator().next();
		} else {
			List<List<MesWarehouseLiveStockEntity>> sufficient = lineages.values().stream()
					.filter(items -> items.stream().map(MesWarehouseLiveStockEntity::getNum)
							.filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add)
							.compareTo(feed.getFeedNum()) >= 0)
					.toList();
			if (sufficient.size() != 1) {
				throw new CheckedException("同一实物批次存在多个物料预留来源，请按预留单号分开投料");
			}
			selected = sufficient.get(0);
		}
		MesWarehouseLiveStockEntity source = selected.get(0);
		if (StrUtil.isNotBlank(source.getRequirementMatCode())
				&& !Objects.equals(source.getRequirementMatCode(), feed.getRequirementMatCode())) {
			throw new CheckedException("该库存已预留给需求物料[" + source.getRequirementMatCode()
					+ "]，不能用于需求物料[" + feed.getRequirementMatCode() + "]");
		}
		feed.setReservationNo(source.getReservationNo());
		return new MesWarehouseStockOutReceiptDTO.Lineage(source.getReservationNo(), source.getRequirementMatCode());
	}

	/**
	 * 退料
	 *
	 * @param feed
	 */
	@Override
	@Transactional(rollbackFor = Exception.class)
	public void feedBack(MesWarehouseFeedEntity feed) {
		throw new CheckedException("旧投料记录直接退料入口已关闭，请从线边库存发起受控退库并完成异岗审核");
	}

	/**
	 * 合格报工的实际投料耗用。
	 *
	 * <p>与不良报工共用精确分配内核，但仍保存原GOOD消耗表及原冲销语义。
	 * 这里的唯一产出仅为当前合格报告，不能传GOOD+NG总量或代替组合生产独立账。</p>
	 *
	 * @param useDTO 原合格报告关联及原派工快照；身份、单位和数量再从实际原报告核验
	 */
	@Override
	@Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
	public void use(MesWarehouseUseDTO useDTO) {
		require(useDTO != null && useDTO.getReportId() != null && useDTO.getReportId() > 0
				&& StrUtil.isNotBlank(useDTO.getReportRequestId()), "报工物料消耗缺少实际报告及原请求号");
		String factory = factoryAccess.require("write");
		Long tenant = TenantContextHolder.getTenantId();
		require(Objects.equals(factory, useDTO.getFactoryCode()), "耗料不能跨认证工厂归属");
		require(Boolean.TRUE.equals(materialReversalMapper.ready()),
				"GOOD/NG投料真实变动及受控恢复保护未就绪，请核V2第257—258节");

		// 普通报工在此之前已经取得同一父工单锁；重入仍按真实派工定位，不能按传入taskCode猜锁。
		var ownership = executionTaskLock.arrange(useDTO.getArrangeCode());
		var arrangeRows = arrangeMapper.selectList(new LambdaQueryWrapper<MesTaskArrangeEntity>()
				.eq(MesTaskArrangeEntity::getTenantId, tenant).eq(MesTaskArrangeEntity::getFactoryCode, factory)
				.eq(MesTaskArrangeEntity::getCode, useDTO.getArrangeCode()).last("LIMIT 2 FOR UPDATE NOWAIT"));
		require(arrangeRows.size() == 1, "实际耗料派工不唯一，不能选择首项");
		var arrange = arrangeRows.get(0);
		executionTaskLock.assertArrange(ownership, arrange);
		var taskRows = mesTaskMapper.selectList(new LambdaQueryWrapper<MesTaskEntity>()
				.eq(MesTaskEntity::getTenantId, tenant).eq(MesTaskEntity::getFactoryCode, factory)
				.eq(MesTaskEntity::getCode, arrange.getTaskCode()).last("LIMIT 2 FOR UPDATE NOWAIT"));
		require(taskRows.size() == 1, "实际耗料父工单不唯一，不能猜快照");
		var task = taskRows.get(0);
		var report = reportMapper.selectOne(new LambdaQueryWrapper<MesTaskReportEntity>()
				.eq(MesTaskReportEntity::getId, useDTO.getReportId())
				.eq(MesTaskReportEntity::getTenantId, tenant).eq(MesTaskReportEntity::getFactoryCode, factory));
		require(report != null && ReportStatusEnum.EFFECTIVE.name().equals(report.getStatus())
						&& Objects.equals(report.getRequestId(), useDTO.getReportRequestId())
						&& Objects.equals(report.getArrangeCode(), arrange.getCode())
						&& Objects.equals(report.getTaskCode(), task.getCode())
						&& Objects.equals(report.getProduceTaskCode(), arrange.getProduceTaskCode())
						&& Objects.equals(report.getMatCode(), arrange.getMatCode())
						&& report.getReportNum() != null && report.getReportNum().signum() > 0
						&& sameAmount(report.getReportNum(), useDTO.getReportNum())
						&& sameAmount(report.getEffectiveReportNum(), report.getReportNum())
						&& sameAmount(report.getCorrectedReportNum(), BigDecimal.ZERO)
						&& !"ROUTE_RETURN".equals(report.getExecutionKind())
						&& StrUtil.isNotBlank(report.getReportUnit()),
				"耗料须属于尚未纠正的本次正量GOOD原报告，不允许以总加工量或旧报告代替");
		require(Objects.equals(useDTO.getSnapshot(), task.getProcessRouteSnapshot())
						&& Objects.equals(useDTO.getBomSnapshot(), task.getBomSnapshot())
						&& Objects.equals(useDTO.getRouteCode(), arrange.getRouteCode())
						&& Objects.equals(useDTO.getProcessRouteCode(), task.getProcessRouteCode()),
				"耗料参数与实际父工单冻结路线/BOM不同，不能重解释原工程依据");
		require(reportMaterialConsumeService.count(new LambdaQueryWrapper<MesReportMaterialConsumeEntity>()
						.eq(MesReportMaterialConsumeEntity::getTenantId, tenant)
						.eq(MesReportMaterialConsumeEntity::getFactoryCode, factory)
						.eq(MesReportMaterialConsumeEntity::getReportId, report.getId())) == 0,
				"原GOOD报告已经有耗料分配，禁止再次扣料");

		ProcessProcedureDTO route = com.kitex.mom.mes.util.MesTaskUtils.getCurrentProcess(
				task.getProcessRouteSnapshot(),
				arrange.getRouteCode(), arrange.getSourceRouteNodeCode());
		var requirements = Objects.requireNonNullElse(route.getMdmProcessProcedureMatList(),
				List.<ProcessProcedureDTO.ProcessProcedureMatDTO>of());
		var consumptionMode = consumptionModes.resolve(arrange);
		require(consumptionMode != MesMaterialConsumptionModeResolver.Mode.BACKFLUSH,
				"原派工固定为倒冲模式，不能在GOOD投料链继续耗料");
		requirements = MesMaterialConsumptionModeResolver.partition(consumptionMode, requirements,
				MesMaterialConsumptionModeResolver.Mode.FEED);
		var feedQuery = new LambdaQueryWrapper<MesWarehouseFeedEntity>()
				.eq(MesWarehouseFeedEntity::getTenantId, tenant)
				.eq(MesWarehouseFeedEntity::getFactoryCode, factory)
				.eq(MesWarehouseFeedEntity::getTaskCode, task.getCode())
				.eq(MesWarehouseFeedEntity::getProduceTaskCode, arrange.getProduceTaskCode())
				.eq(MesWarehouseFeedEntity::getArrangeCode, arrange.getCode())
				.eq(MesWarehouseFeedEntity::getIsLock, Boolean.FALSE)
				.and(w -> w.isNull(MesWarehouseFeedEntity::getMatValidEndDate)
						.or().ge(MesWarehouseFeedEntity::getMatValidEndDate, LocalDate.now()))
				.orderByAsc(MesWarehouseFeedEntity::getId);
		materialBindings.constrain(arrange, feedQuery);
		var locked = requirements.isEmpty() ? List.<MesWarehouseFeedEntity>of() : list(
				feedQuery.last("LIMIT 5001 FOR UPDATE NOWAIT"));
		require(locked.size() <= 5000, "实际投料超过5000条，须收窄而非截断耗用");
		String outputKey = report.getId().toString();
		if (useDTO.getMaterialSelectionJson() != null) {
			require(com.kitex.mom.mes.enums.ReportModeEnum.ONE_CODE.name().equals(report.getReportMode())
							&& BigDecimal.ONE.compareTo(report.getReportNum()) == 0
							&& "NORMAL".equals(report.getExecutionKind()) &&
							Integer.valueOf(1).equals(report.getIdentifierRouteVersion())
							&& report.getIdentifierBindingId() == null,
					"指定用料须对应当前普通单件原报告");
		}
		var scope = new MesProductionFeedAllocationPlanner.Scope(tenant, factory, task.getCode(),
				arrange.getProduceTaskCode(), arrange.getCode(), report.getReportUnit());
		var outputs = List.of(new MesProductionFeedAllocationPlanner.OutputDemand(outputKey,
				MesProductionFeedAllocationPlanner.OutputKind.GOOD, report.getReportNum(), report.getReportUnit()));
		MesProductionFeedAllocationPlanner.Plan plan;
		boolean assemblyConfigured = MesAssemblySlotEngineering.configured(arrange);
		Set<Long> installed = assemblyConfigured || ("REWORK".equals(task.getResourceType()) && reworkSwaps.installed())
				? Set.copyOf(componentAssembly.reportFeeds(tenant, factory, report.getId())) : Set.of();
		if (assemblyConfigured || !installed.isEmpty()) {
			require(useDTO.getMaterialSelectionJson() == null, "总成耗料必须沿本件已安装组件的原凭证");
			var reserved = Set.copyOf(componentAssembly.reservedFeeds(tenant, factory, arrange.getId()));
			require(!installed.isEmpty() && reserved.containsAll(installed), "本件装配组件占用未完整绑定原报工");
			// 其他总成正在使用的组件不能被本件补料取走；本件已装的实物先于普通投料分配。
			var available = locked.stream().filter(feed -> installed.contains(feed.getId())
					|| !reserved.contains(feed.getId())).toList();
			plan = feedAllocationPlanner.planWithAssembly(scope, outputs, requirements, task.getBomSnapshot(),
					available, this::readConsumptionMeasure, installed);
		}
		else if (useDTO.getMaterialSelectionJson() != null) {
			plan = pieceMaterials.plan(arrange, task, locked, useDTO.getMaterialSelectionJson(), outputKey,
					report.getReportUnit());
		}
		else {
			plan = feedAllocationPlanner.plan(scope, outputs, requirements, task.getBomSnapshot(),
					locked, this::readConsumptionMeasure);
		}
		require(sameAmount(plan.processedQuantity(), report.getReportNum())
						&& plan.attributions().size() == plan.consumptions().size()
						&& plan.attributions().stream().allMatch(edge -> outputKey.equals(edge.outputKey())
						&& edge.kind() == MesProductionFeedAllocationPlanner.OutputKind.GOOD),
				"旧GOOD协议只能接当前合格报告份额，组合总料须独立永久协议");

		var feedById = locked.stream().collect(Collectors.toMap(MesWarehouseFeedEntity::getId, row -> row));
		var plannedIds = new HashSet<Long>();
		var consumes = new ArrayList<MesReportMaterialConsumeEntity>();
		for (var consumption : plan.consumptions()) {
			require(plannedIds.add(consumption.feedId()),
					"旧GOOD协议不能以同一feed多次CAS接组合消耗，须使用独立总耗用账");
			var feed = feedById.get(consumption.feedId());
			require(feed != null, "实际耗料来源未在锁定全集中");
			var update = new LambdaUpdateWrapper<MesWarehouseFeedEntity>()
					.eq(MesWarehouseFeedEntity::getId, feed.getId())
					.eq(MesWarehouseFeedEntity::getTenantId, tenant)
					.eq(MesWarehouseFeedEntity::getFactoryCode, factory)
					.eq(MesWarehouseFeedEntity::getTaskCode, task.getCode())
					.eq(MesWarehouseFeedEntity::getProduceTaskCode, arrange.getProduceTaskCode())
					.eq(MesWarehouseFeedEntity::getArrangeCode, arrange.getCode())
					.eq(MesWarehouseFeedEntity::getFeedNum, consumption.feedQuantity())
					.eq(MesWarehouseFeedEntity::getMatUnit, consumption.matUnit())
					.eq(MesWarehouseFeedEntity::getIsLock, Boolean.FALSE);
			update.eq(MesWarehouseFeedEntity::getUsedNum, consumption.usedBefore());
			require(baseMapper.update(null, update.set(MesWarehouseFeedEntity::getUsedNum, consumption.usedAfter())) ==
							1,
					"实际GOOD投料耗用更新失败，整次报工回滚");
			var savedFeed = getById(feed.getId());
			require(savedFeed != null && sameAmount(savedFeed.getUsedNum(), consumption.usedAfter()),
					"实际投料已用量不能精确落库，禁止静默舍入");

			var row = new MesReportMaterialConsumeEntity()
					.setReportId(report.getId()).setReportRequestId(report.getRequestId())
					.setArrangeCode(arrange.getCode()).setFeedId(feed.getId())
					.setRequirementMatCode(consumption.requirementMatCode())
					.setMatCode(consumption.matCode()).setMatBatch(feed.getMatBatch())
					.setMatBarcode(feed.getMatBarcode()).setConsumeNum(consumption.consumeQuantity())
					.setRequirementNum(consumption.requirementQuantity())
					.setSubstituteFlag(consumption.substitute()).setSubstituteRatio(consumption.substituteRatio())
					.setStatus(ReportStatusEnum.EFFECTIVE.name()).setFactoryCode(factory);
			row.setId(IdWorker.getId());
			row.setTenantId(tenant);
			row.setCreateBy(SecurityUtils.getUser().getUsername());
			row.setDelFlag("0");
			consumes.add(row);
		}
		if (!consumes.isEmpty()) {
			require(reportMaterialConsumeService.saveBatch(consumes), "GOOD实际耗用分配必要写失败，整次报工回滚");
		}
		verifyConsumptionRows(report, consumes, tenant, factory);
	}

	/**
	 * 必须核真实计量观察；不从替代料名称或历史“个”推断原投料单位。
	 */
	private MdmMaterialMeasureDTO readConsumptionMeasure(String materialCode) {
		var response = remoteMaterialService.productionMeasure(materialCode);
		require(response != null && response.isOk() && response.getData() != null, "无法取得实际投料物料计量");
		return response.getData();
	}

	/**
	 * 保存后的完整原分配逐字段回读，捕捉数量列舍入、部分批量失败或错误关联。
	 */
	private void verifyConsumptionRows(MesTaskReportEntity report, List<MesReportMaterialConsumeEntity> expected,
	                                   Long tenant, String factory) {
		var rows = reportMaterialConsumeService.list(new LambdaQueryWrapper<MesReportMaterialConsumeEntity>()
				.eq(MesReportMaterialConsumeEntity::getTenantId, tenant)
				.eq(MesReportMaterialConsumeEntity::getFactoryCode, factory)
				.eq(MesReportMaterialConsumeEntity::getReportId, report.getId())
				.orderByAsc(MesReportMaterialConsumeEntity::getId).last("LIMIT 5001"));
		require(rows.size() == expected.size() && rows.size() <= 5000, "GOOD实际耗用分配全集回读不一致");
		var byId = rows.stream().collect(Collectors.toMap(MesReportMaterialConsumeEntity::getId, row -> row));
		for (var row : expected) {
			var saved = byId.get(row.getId());
			require(saved != null && Objects.equals(saved.getTenantId(), tenant)
							&& Objects.equals(saved.getFactoryCode(), factory)
							&& Objects.equals(saved.getReportId(), row.getReportId())
							&& Objects.equals(saved.getReportRequestId(), row.getReportRequestId())
							&& Objects.equals(saved.getArrangeCode(), row.getArrangeCode())
							&& Objects.equals(saved.getFeedId(), row.getFeedId())
							&& Objects.equals(saved.getRequirementMatCode(), row.getRequirementMatCode())
							&& Objects.equals(saved.getMatCode(), row.getMatCode())
							&& Objects.equals(saved.getMatBatch(), row.getMatBatch())
							&& Objects.equals(saved.getMatBarcode(), row.getMatBarcode())
							&& Objects.equals(saved.getSubstituteFlag(), row.getSubstituteFlag())
							&& sameAmount(saved.getConsumeNum(), row.getConsumeNum())
							&& sameAmount(saved.getRequirementNum(), row.getRequirementNum())
							&& sameAmount(saved.getSubstituteRatio(), row.getSubstituteRatio())
							&& Objects.equals(saved.getStatus(), row.getStatus()) && "0".equals(saved.getDelFlag())
							&& saved.getReverseRequestId() == null && saved.getReverseTime() == null,
					"GOOD实际耗用关联或精确数量回读不一致，整次报工回滚");
		}
	}

	private boolean sameAmount(BigDecimal left, BigDecimal right) {
		return left != null && right != null && left.compareTo(right) == 0;
	}

	/**
	 * 查询投料列表
	 *
	 * @param query
	 * @return
	 */
	@Override
	public List<MesWarehouseFeedLeftDTO> queryTaskFeedList(MesWarehouseFeedLeftDTO query) {
		query.setFactoryCode(factoryAccess.require("read"));
		Long tenant = TenantContextHolder.getTenantId();
		var rows = baseMapper.queryTaskFeedList(query, tenant);
		fillGroupDemandBalances(rows, tenant, query.getFactoryCode());
		return rows;
	}

	/** 工站与管理端共用按原比例分组的未耗量，整组余额不能归属到其中某一笔投料。 */
	private void fillGroupDemandBalances(List<MesWarehouseFeedLeftDTO> rows, Long tenant, String factory) {
		var orders = rows.stream()
				.filter(f -> MesFeedDemandBalances.relevant(f.getRequirementMatCode(), f.getMatCode(), f.getSubstituteFlag()))
				.map(MesWarehouseFeedLeftDTO::getTaskCode).collect(Collectors.toSet());
		var balances = new MesFeedDemandBalances(mesTaskMapper, tenant, factory, orders);
		for (var row : rows) {
			row.setDemandBalance(balances.read(row.getTaskCode(), row.getRequirementMatCode(), row.getMatCode(),
					row.getSubstituteFlag(), row.getSubstituteRatio(), row.getMatUnit(), null, null, row.getLeftNum()));
		}
	}

	/**
	 * 余料分页查询
	 *
	 * @param pageParam
	 * @param query
	 * @return
	 */
	@Override
	public IPage<MesWarehouseFeedLeftDTO> queryLeftPage(Page<MesWarehouseFeedLeftDTO> pageParam,
	                                                    MesWarehouseFeedLeftDTO query) {
		query.setFactoryCode(factoryAccess.require("read"));
		Long tenant = TenantContextHolder.getTenantId();
		var result = baseMapper.queryLeftPage(pageParam, query, tenant);
		fillGroupDemandBalances(result.getRecords(), tenant, query.getFactoryCode());
		return result;
	}

	/** {@inheritDoc} */
	@Override
	public IPage<MesWarehouseFeedUsageDTO> usagePage(Page<MesWarehouseFeedUsageDTO> page, String keyword, String usageState) {
		String factory = factoryAccess.require("read");
		String filter = StrUtil.trimToEmpty(usageState);
		if (!filter.isEmpty() && !Set.of("UNUSED", "PARTIAL", "USED", "WITHDRAWN", "HAS_WITHDRAWAL", "UNKNOWN").contains(filter)) {
			throw new CheckedException("无法识别投料使用状态");
		}
		page.setCurrent(Math.max(1, page.getCurrent()));
		page.setSize(Math.max(1, Math.min(100, page.getSize())));
		Long tenant = TenantContextHolder.getTenantId();
		var result = baseMapper.usagePage(page, tenant, factory, StrUtil.trimToEmpty(keyword), filter);
		var orders = result.getRecords().stream()
				.filter(f -> MesFeedDemandBalances.relevant(f.getRequirementMatCode(), f.getMatCode(), f.getSubstituteFlag()))
				.map(MesWarehouseFeedUsageDTO::getTaskCode).collect(Collectors.toSet());
		var balances = new MesFeedDemandBalances(mesTaskMapper, tenant, factory, orders);
		for (var row : result.getRecords()) {
			// remaining 只在 SQL 已确认原行单位、实耗及撤料守恒时返回。
			boolean known = row.getRemaining() != null;
			row.setDemandBalance(balances.read(row.getTaskCode(), row.getRequirementMatCode(), row.getMatCode(),
					row.getSubstituteFlag(), row.getSubstituteRatio(), row.getMatUnit(),
					known ? new BigDecimal(row.getUsedNum()) : null,
					known ? new BigDecimal(row.getWithdrawnNum()) : null,
					known ? new BigDecimal(row.getRemaining()) : null));
		}
		return result;
	}

}
