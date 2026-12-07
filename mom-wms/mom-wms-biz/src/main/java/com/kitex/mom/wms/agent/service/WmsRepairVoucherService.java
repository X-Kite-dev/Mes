package com.kitex.mom.wms.agent.service;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.security.component.PermissionService;
import com.kitex.mom.wms.agent.mapper.WmsRepairVoucherMapper;
import com.kitex.mom.wms.agent.mapper.WmsRepairVoucherMapper.Bill;
import com.kitex.mom.wms.agent.mapper.WmsRepairVoucherMapper.Line;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** 仓管员按正式单号回看备件实物收发。只接受逐行有库存流水且数量守恒的完整单据。 */
@Service
@RequiredArgsConstructor
public class WmsRepairVoucherService {
    private static final String VIEW = "wms_wmsInoutFlow_view";
    private static final int MAX_FLOWS = 200;

    private final WmsAgentFactoryAccessService factoryAccess;
    private final PermissionService permissions;
    private final WmsRepairVoucherMapper mapper;

    /** 当前工厂及核对人选择的 WMS 收发单号，最多十二张。 */
    public record Query(@NotBlank String factoryCode, @NotEmpty @Size(max = 12)
                        List<@NotBlank @Size(max = 100) String> numbers) {}

    /**
     * WMS 过账产生的实物明细，主键按文本传输。
     * @param id 库存流水主键
     * @param billId 原收发单主键
     * @param number 原收发单号
     * @param direction IN 为收回，OUT 为发出
     * @param lineId 原收发单明细主键
     * @param stockId 入库生成或出库实际扣减的库存行
     * @param material 物料编码
     * @param unit 库存计量单位
     * @param warehouse 原单所属仓库编码
     * @param site 实际库位编码
     * @param batch 物料批次，未记批次时可为空
     * @param quantity 本流水的正向实物数量，按 direction 区分领退
     * @param postedAt 库存流水生成时间
     */
    public record Row(String id, String billId, String number, String direction, String lineId, String stockId,
                      String material, String unit, String warehouse, String site, String batch,
                      String quantity, LocalDateTime postedAt) {}

    /** 正式来源字段供 MomAI 排除归属于其他业务的单据。 */
    public record Source(String number, String direction, String documentTable, String documentId,
                         String noticeDocumentTable, String noticeDocumentId) {}

    /** 当前组织下完整的所选原单和流水。 */
    public record Evidence(String tenantId, String factoryCode, List<Source> documents, List<Row> rows) {}

    /** 先按每一张单的实际仓库验权，再在同一快照核对整组单据。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Evidence read(Query query) {
        var scope = factoryAccess.requireRead(query.factoryCode());
        List<String> numbers = query.numbers();
        require(numbers.size() == new HashSet<>(numbers).size(), "所选收发单号重复");
        List<Bill> bills = mapper.bills(scope.tenantId(), scope.factoryCode(), numbers);
        Map<String, Bill> selected = new HashMap<>();
        for (Bill bill : bills) {
            String warehouse = bill.warehouse();
            require(StringUtils.hasText(warehouse) && !warehouse.contains("*")
                    && (permissions.hasPermission(VIEW) || permissions.hasPermission(VIEW + "_" + warehouse))
                    && selected.putIfAbsent(bill.number(), bill) == null, "所选单据不可核对，请核实单号及仓库流水权限");
        }
        require(selected.keySet().equals(new HashSet<>(numbers)), "所选单据不可核对，请核实单号及仓库流水权限");
        List<Source> documents = new ArrayList<>();
        List<Row> rows = new ArrayList<>();
        for (String number : numbers) {
            Bill bill = selected.get(number);
            require("2".equals(bill.state()) || "12".equals(bill.state()), number + " 尚未过账");
            append(scope, bill, rows);
            require(bill.noticeId() == null || Objects.equals(bill.noticeId(), bill.matchedNoticeId()),
                    number + " 的来源通知无法核实");
            String noticeTable = "OUT".equals(bill.direction()) ? "wms_out_notice" : "wms_in_notice";
            boolean pointsToNotice = bill.matchedNoticeId() != null && bill.matchedNoticeId().equals(bill.documentId())
                    && (noticeTable.equals(bill.documentTable()) || ("mom_wms." + noticeTable).equals(bill.documentTable()));
            documents.add(new Source(number, bill.direction(), pointsToNotice ? null : bill.documentTable(),
                    pointsToNotice ? null : id(bill.documentId()), bill.noticeDocumentTable(), id(bill.noticeDocumentId())));
        }
        return new Evidence(scope.tenantId().toString(), scope.factoryCode(), documents, rows);
    }

    private void append(WmsAgentFactoryAccessService.Scope scope, Bill bill, List<Row> rows) {
        boolean out = "OUT".equals(bill.direction());
        List<Line> lines = mapper.lines(scope.tenantId(), scope.factoryCode(), bill.id(), out);
        int remaining = MAX_FLOWS - rows.size();
        require(!lines.isEmpty() && lines.size() <= remaining, bill.number() + " 明细不完整或超出核对范围");
        Map<Long, Line> byId = new HashMap<>();
        Map<Long, BigDecimal> posted = new HashMap<>();
        for (Line line : lines) {
            require(StringUtils.hasText(line.material()) && StringUtils.hasText(line.unit())
                    && line.qty() != null && line.qty().signum() > 0, bill.number() + " 明细缺少物料、单位或数量");
            byId.put(line.id(), line);
        }
        var movements = mapper.movements(scope.tenantId(), scope.factoryCode(), bill.id(), bill.number(),
                bill.warehouse(), bill.direction().toLowerCase(Locale.ROOT), remaining + 1);
        require(movements.size() <= remaining, "所选单据超过 200 条实物流水，请分次核对");
        for (var movement : movements) {
            Line line = byId.get(movement.lineId());
            require(line != null && Objects.equals(movement.billId(), bill.id())
                    && bill.number().equals(movement.billNo()) && bill.warehouse().equals(movement.warehouse())
                    && (out ? "other_out" : "other_in").equals(movement.billType())
                    && (out ? "OUTBOUND" : "INBOUND").equals(movement.proof())
                    && movement.stockId() != null && movement.stockId() > 0 && movement.postedAt() != null
                    && line.material().equals(movement.material()) && line.unit().equals(movement.unit())
                    && movement.qty() != null && movement.qty().signum() > 0, bill.number() + " 缺少一致的实物收发凭据");
            posted.merge(line.id(), movement.qty(), BigDecimal::add);
            rows.add(new Row(movement.id().toString(), bill.id().toString(), bill.number(), bill.direction(),
                    line.id().toString(), movement.stockId().toString(), line.material(), line.unit(), bill.warehouse(),
                    movement.site(), movement.batch(), movement.qty().toPlainString(), movement.postedAt()));
        }
        for (Line line : lines) {
            require(posted.containsKey(line.id()) && line.qty().compareTo(posted.get(line.id())) == 0,
                    bill.number() + " 的实物流水未覆盖全部单据数量");
        }
    }

    private static String id(Long value) {
        return value == null ? null : value.toString();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new CheckedException(message);
        }
    }
}
