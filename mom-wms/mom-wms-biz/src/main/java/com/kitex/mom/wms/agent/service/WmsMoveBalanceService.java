package com.kitex.mom.wms.agent.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.wms.agent.mapper.WmsMoveBalanceMapper;
import com.kitex.mom.wms.agent.model.WmsMoveBalance.Evidence;
import com.kitex.mom.wms.agent.model.WmsMoveBalance.Move;
import com.kitex.mom.wms.agent.model.WmsMoveBalance.Position;
import com.kitex.mom.wms.agent.model.WmsMoveBalance.Query;
import com.kitex.mom.wms.agent.model.WmsMoveBalance.Reversal;
import com.kitex.mom.wms.agent.model.WmsMoveBalance.Stock;
import com.kitex.mom.wms.agent.model.WmsMoveBalance.Transfer;
import com.kitex.mom.wms.agent.service.WmsAgentFactoryAccessService.Scope;
import com.kitex.mom.wms.dto.WmsSiteMoveReversalDTO.Receipt;
import com.kitex.mom.wms.service.impl.WmsMaterialMoveSiteAccess;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** 从调查时的库存行沿仓内移动单追踪去向，用同一数据库快照逐行核对实存。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class WmsMoveBalanceService {
    private static final int MAX_MOVES = 100;
    private static final int MAX_LEVELS = 10;
    private static final Pattern REVERSAL_REQUEST_ID = Pattern.compile("[A-Za-z0-9_-]{16,100}");

    private final WmsAgentFactoryAccessService factoryAccess;
    private final WmsMaterialMoveSiteAccess moveAccess;
    private final WmsMoveBalanceMapper mapper;
    private final ObjectMapper json;

    /** 仅返回本仓有权查看的移动事实。质量放行、报废及领料继续由各自的原单核验。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Evidence read(Query query) {
        var scope = factoryAccess.requireRead(query.factoryCode());
        moveAccess.requireView(query.warehouseCode());
        LocalDateTime checkedAt = LocalDateTime.now();
        if (query.observedAt().isAfter(checkedAt)) {
            throw new CheckedException("原调查取证时间晚于当前时间");
        }
        Ledger ledger = new Ledger(query, checkedAt);
        List<Long> frontier = List.of(query.stockId());
        for (int depth = 0; !frontier.isEmpty(); depth++) {
            int capacity = MAX_MOVES - ledger.moves.size();
            var moves = mapper.moves(scope.tenantId(), scope.factoryCode(), query.warehouseCode(), frontier,
                    query.observedAt().truncatedTo(ChronoUnit.SECONDS), depth == MAX_LEVELS ? 1 : capacity + 1);
            if (moves.isEmpty()) {
                break;
            }
            if (moves.size() > capacity || depth == MAX_LEVELS) {
                ledger.issues.add("移库链超过单次核对范围，请按移动单分段核对");
                break;
            }
            frontier = new ArrayList<>();
            for (Move move : moves) {
                if (ledger.apply(move)) {
                    frontier.add(move.targetId());
                }
            }
        }
        var targets = ledger.lines.keySet().stream().filter(id -> !id.equals(query.stockId())).toList();
        if (!targets.isEmpty() && !mapper.sharedTargets(scope.tenantId(), scope.factoryCode(),
                query.warehouseCode(), targets).isEmpty()) {
            ledger.issues.add("目标库存行关联多条移入记录，请核对原单归属");
        }
        var stocks = mapper.stocks(scope.tenantId(), scope.factoryCode(), query.warehouseCode(), ledger.lines.keySet());
        return ledger.compare(scope.tenantId(), stocks, readReversals(scope, ledger));
    }

    /**
     * 关联本次追踪触及的正式复位。取证前的原移动可独立回读用于核证，不并入本次余量计算。
     * 第 478 节缺失、权限不足或正式凭证与实际明细冲突时返回空，继续提供本仓普通移库对账。
     */
    private List<Reversal> readReversals(Scope scope, Ledger ledger) {
        if (!mapper.canReadReversals()) {
            return null;
        }
        Map<Long, Move> traced = new LinkedHashMap<>();
        ledger.moves.forEach(move -> traced.put(move.id(), move));
        if (traced.isEmpty()) {
            return List.of();
        }
        String warehouse = ledger.query.warehouseCode();
        Map<Long, Move> byId = new HashMap<>(traced);
        Map<Long, Receipt> receipts = new LinkedHashMap<>();
        Set<Long> counterparts = new LinkedHashSet<>();
        try {
            var proofs = mapper.reversalReceipts(scope.tenantId(), scope.factoryCode(), warehouse, traced.keySet());
            for (String proof : proofs) {
                Receipt receipt = json.readValue(proof, Receipt.class);
                if (receipt == null) {
                    return unavailableReversals(ledger.query.stockId());
                }
                Long originalId = Long.valueOf(receipt.originalMoveId());
                Long reversalId = Long.valueOf(receipt.reversalMoveId());
                if (originalId <= 0 || reversalId <= 0 || originalId.equals(reversalId)
                        || !traced.containsKey(originalId) && !traced.containsKey(reversalId)
                        || receipts.putIfAbsent(reversalId, receipt) != null) {
                    return unavailableReversals(ledger.query.stockId());
                }
                counterparts.add(originalId);
                counterparts.add(reversalId);
            }
            counterparts.removeAll(traced.keySet());
            if (!counterparts.isEmpty()) {
                mapper.movesById(scope.tenantId(), scope.factoryCode(), warehouse, counterparts)
                        .forEach(move -> byId.put(move.id(), move));
            }
            List<Reversal> result = new ArrayList<>();
            for (var entry : receipts.entrySet()) {
                Receipt receipt = entry.getValue();
                Move original = byId.get(Long.valueOf(receipt.originalMoveId()));
                Move reverse = byId.get(entry.getKey());
                Reversal reversal = verifyReversal(ledger.query, receipt, original, reverse);
                if (reversal == null) {
                    return unavailableReversals(ledger.query.stockId());
                }
                result.add(reversal);
            }
            return result.stream().sorted(Comparator.comparing(Reversal::appliedAt)).toList();
        } catch (JsonProcessingException | NumberFormatException | DateTimeParseException exception) {
            return unavailableReversals(ledger.query.stockId());
        }
    }

    /**
     * 按实际反向移动核对库存主键、库位、物料、批次、单位、数量及过账时刻，并核对原单的反向关系。
     * 原单的目标库存可经后继正式复位变化，实际扣减库存只与反向移动的来源核对。
     */
    private static Reversal verifyReversal(Query query, Receipt receipt, Move original, Move reverse) {
        if (original == null || reverse == null || !query.warehouseCode().equals(receipt.warehouseCode())
                || !query.materialCode().equals(receipt.materialCode()) || !Objects.equals(query.batch(), receipt.batchCode())
                || !query.unit().equals(receipt.unit()) || !Objects.equals(original.billNo(), receipt.originalBillNo())
                || !StringUtils.hasText(receipt.reversalBillNo()) || !receipt.reversalBillNo().equals(reverse.billNo())
                || reverse.sourceId() == null || reverse.sourceId() <= 0 || reverse.targetId() == null || reverse.targetId() <= 0
                || reverse.sourceId().equals(reverse.targetId()) || !id(reverse.sourceId()).equals(receipt.currentStockId())
                || !id(reverse.targetId()).equals(receipt.reversalStockId())
                || !StringUtils.hasText(receipt.sourceSiteCode()) || !StringUtils.hasText(receipt.targetSiteCode())
                || !receipt.sourceSiteCode().equals(original.newSite()) || !receipt.sourceSiteCode().equals(reverse.oldSite())
                || !receipt.targetSiteCode().equals(original.oldSite()) || !receipt.targetSiteCode().equals(reverse.newSite())
                || !sameMaterial(query, original.material(), original.batch(), original.unit())
                || !sameMaterial(query, reverse.material(), reverse.batch(), reverse.unit())
                || original.documentQty() == null || reverse.documentQty() == null
                || !StringUtils.hasText(receipt.quantity())
                || !StringUtils.hasText(receipt.appliedAt()) || original.movedAt() == null || reverse.movedAt() == null
                || original.movedAt().isAfter(reverse.movedAt())
                || receipt.requestId() == null || !REVERSAL_REQUEST_ID.matcher(receipt.requestId()).matches()) {
            return null;
        }
        BigDecimal quantity = new BigDecimal(receipt.quantity());
        LocalDateTime appliedAt = LocalDateTime.parse(receipt.appliedAt());
        if (quantity.signum() <= 0 || quantity.compareTo(original.documentQty()) != 0
                || quantity.compareTo(reverse.documentQty()) != 0
                || !appliedAt.equals(reverse.movedAt())) {
            return null;
        }
        return new Reversal(id(original.id()), receipt.originalBillNo(), id(reverse.id()), receipt.reversalBillNo(),
                receipt.currentStockId(), receipt.reversalStockId(), receipt.requestId(), qty(quantity), appliedAt);
    }

    /** 回执异常时保留库存对账，日志只登记本次核对的库存身份。 */
    private static List<Reversal> unavailableReversals(Long stockId) {
        log.warn("移库复位回执与正式记录未能核对，调查库存行 {}", stockId);
        return null;
    }

    /** 每次移库仅在父行扣一次、子行记一次。各行的差异独立判定，避免盈亏互抵。 */
    private static final class Ledger {
        private final Query query;
        private final LocalDateTime checkedAt;
        private final Map<Long, Line> lines = new LinkedHashMap<>();
        private final List<Move> moves = new ArrayList<>();
        private final Set<String> issues = new LinkedHashSet<>();

        Ledger(Query query, LocalDateTime checkedAt) {
            this.query = query;
            this.checkedAt = checkedAt;
            lines.put(query.stockId(), new Line(query.siteCode(), query.observedAt(), query.originalQty()));
        }

        boolean apply(Move move) {
            // 秒精度的旧回执落在采样同一秒时，无法区分在取证前还是取证后。
            if (move.movedAt() != null && move.movedAt().isBefore(query.observedAt())
                    && move.movedAt().getNano() != 0) {
                return false;
            }
            moves.add(move);
            Line source = lines.get(move.sourceId());
            if (source == null || move.targetId() == null || move.targetId() <= 0
                    || lines.containsKey(move.targetId()) || !StringUtils.hasText(move.billNo())
                    || !StringUtils.hasText(move.newSite()) || !Objects.equals(source.site, move.oldSite())
                    || !sameMaterial(query, move.material(), move.batch(), move.unit())
                    || move.qty() == null || move.qty().signum() <= 0 || move.movedAt() == null
                    || !move.movedAt().isAfter(query.observedAt())
                    || query.observedAt().getNano() == 0 && query.observedAt().equals(move.movedAt().withNano(0))
                    || move.movedAt().isBefore(source.created)
                    || move.movedAt().isAfter(checkedAt)) {
                issues.add("移动记录 " + move.id() + " 的去向、数量或时间需核实");
                return false;
            }
            source.expected = source.expected.subtract(move.qty());
            lines.put(move.targetId(), new Line(move.newSite(), move.movedAt(), move.qty()));
            return true;
        }

        Evidence compare(Long tenantId, List<Stock> stocks, List<Reversal> reversals) {
            Map<Long, Stock> byId = new HashMap<>();
            stocks.forEach(stock -> byId.put(stock.id(), stock));
            List<Position> positions = new ArrayList<>();
            BigDecimal sourceRemaining = null;
            BigDecimal destinationRemaining = BigDecimal.ZERO;
            boolean different = false;
            boolean completeChain = issues.isEmpty();
            for (var entry : lines.entrySet()) {
                Long stockId = entry.getKey();
                Line line = entry.getValue();
                Stock stock = byId.get(stockId);
                BigDecimal actual = activeQuantity(stock, line.site);
                if (actual == null) {
                    issues.add("库存行 " + stockId + " 的实存或归属待核");
                } else if (stockId.equals(query.stockId())) {
                    sourceRemaining = actual;
                } else {
                    destinationRemaining = destinationRemaining.add(actual);
                }
                BigDecimal difference = completeChain && actual != null ? actual.subtract(line.expected) : null;
                different |= difference != null && difference.signum() != 0;
                positions.add(new Position(id(stockId), line.site, stock != null && "1".equals(stock.deleted()),
                        completeChain ? qty(line.expected) : null, qty(actual), qty(difference)));
            }
            String status = "BALANCED";
            if (!issues.isEmpty()) {
                status = "INCOMPLETE";
            } else if (different) {
                status = "DISCREPANCY";
            } else if (moves.isEmpty()) {
                status = "NO_MOVES";
            }
            List<Transfer> transfers = moves.stream()
                    .map(move -> {
                        BigDecimal documentQty = move.documentQty() == null ? move.qty() : move.documentQty();
                        return new Transfer(id(move.id()), move.billNo(), id(move.sourceId()), id(move.targetId()),
                                move.oldSite(), move.newSite(), qty(documentQty), move.movedAt());
                    })
                    .toList();
            return new Evidence(id(tenantId), query.factoryCode(), query.warehouseCode(), id(query.stockId()),
                    query.unit(), query.observedAt(), checkedAt, status, qty(query.originalQty()), qty(sourceRemaining),
                    issues.isEmpty() ? qty(destinationRemaining) : null, positions, transfers, List.copyOf(issues), reversals);
        }

        private BigDecimal activeQuantity(Stock stock, String site) {
            if (stock == null || !Objects.equals(site, stock.site())
                    || !sameMaterial(query, stock.material(), stock.batch(), stock.unit())) {
                return null;
            }
            if ("1".equals(stock.deleted())) {
                return BigDecimal.ZERO;
            }
            return "0".equals(stock.deleted()) && stock.qty() != null && stock.qty().signum() >= 0 ? stock.qty() : null;
        }
    }

    /** 实时库存、移库明细和正式复位须使用调查冻结的物料、批次及库存单位。 */
    private static boolean sameMaterial(Query query, String material, String batch, String unit) {
        return query.materialCode().equals(material) && Objects.equals(query.batch(), batch)
                && query.unit().equals(unit);
    }

    private static final class Line {
        private final String site;
        private final LocalDateTime created;
        private BigDecimal expected;

        Line(String site, LocalDateTime created, BigDecimal expected) {
            this.site = site;
            this.created = created;
            this.expected = expected;
        }
    }

    private static String id(Long value) {
        return value == null ? null : value.toString();
    }

    private static String qty(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }
}
