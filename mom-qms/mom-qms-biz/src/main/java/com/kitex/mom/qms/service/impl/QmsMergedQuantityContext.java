package com.kitex.mom.qms.service.impl;

import static com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport.require;

import com.fasterxml.jackson.databind.JsonNode;
import com.kitex.mom.qms.dto.QmsQuantityUnitContext.Entry;
import com.kitex.mom.qms.dto.QmsQuantityUnitContext.Origin;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** 数据库冻结的合批范围和各检项的件序占用，只投影已核实的原单主键及范围。 */
record QmsMergedQuantityContext(int quantity, String token, boolean sealed, boolean current, List<Origin> origins,
                                List<Entry> entries) {

    private static final String INVALID = "原报工首判的范围或已保存实物序号不完整，请核对原检验任务";
    private static final int MAX_SAMPLES = 5000;

    /** 空查询结果表示没有可用合批合同，任何已返回的范围必须完整读回。 */
    static QmsMergedQuantityContext read(String raw) {
        if (raw == null) {
            return null;
        }
        JsonNode source = QmsInspectionBasisJson.read(raw, JsonNode.class);
        require(source != null && source.isObject(), INVALID);
        var manifest = source.path("manifest");
        String token = source.path("token").textValue();
        var sealed = source.path("sealed");
        var current = source.path("current");
        var unit = manifest.path("unit").textValue();
        require(token != null && token.matches("[0-9a-f]{64}") && sealed.isBoolean() && current.isBoolean()
                && unit != null && !unit.isBlank() && unit.length() <= 40, INVALID);
        int quantity = positiveInt(manifest.path("quantity"), MAX_SAMPLES);
        var origins = origins(manifest.path("origins"), quantity);
        var entries = entries(source.path("entries"), quantity);
        require(sealed.booleanValue() || entries.isEmpty(), INVALID);
        return new QmsMergedQuantityContext(quantity, token, sealed.booleanValue(), current.booleanValue(), origins, entries);
    }

    /** 每笔净实送占用一段不重叠、无缺号的全局件序，完整覆盖本次实际检验量。 */
    private static List<Origin> origins(JsonNode rows, int quantity) {
        require(rows.isArray() && !rows.isEmpty() && rows.size() <= quantity, INVALID);
        var result = new ArrayList<Origin>(rows.size());
        var reports = new HashSet<String>();
        var carriers = new HashSet<List<String>>();
        int nextOrdinal = 1;
        for (JsonNode row : rows) {
            String reportId = identifier(row.path("reportId"));
            String arrangeCode = row.path("arrangeCode").textValue();
            int start = positiveInt(row.path("startOrdinal"), quantity);
            int length = positiveInt(row.path("quantity"), quantity);
            String mode = optional(row.path("reportMode"));
            String carrier = optional(row.path("identifier"));
            if (mode != null || carrier != null) {
                require(("TRANSFER_CARD".equals(mode) || "PACKAGE_QUANTITY".equals(mode))
                        && carrier != null && !carrier.isBlank() && carrier.length() <= 100
                        && carriers.add(List.of(mode, carrier)), INVALID);
            }
            require(arrangeCode != null && !arrangeCode.isBlank() && arrangeCode.length() <= 100
                    && reports.add(reportId) && start == nextOrdinal && length <= quantity - start + 1, INVALID);
            result.add(new Origin(reportId, arrangeCode, start, length, mode, carrier));
            nextOrdinal += length;
        }
        require(nextOrdinal == quantity + 1 && (rows.size() > 1 || !carriers.isEmpty()), INVALID);
        return List.copyOf(result);
    }

    /** 历史数量区间省略载体字段，存在时必须提供原码文本。 */
    private static String optional(JsonNode node) {
        require(node.isMissingNode() || node.isNull() || node.isTextual(), INVALID);
        return node.textValue();
    }

    private static List<Entry> entries(JsonNode rows, int quantity) {
        require(rows.isArray() && rows.size() <= MAX_SAMPLES, INVALID);
        var result = new ArrayList<Entry>(rows.size());
        var unique = new HashSet<Entry>();
        for (JsonNode row : rows) {
            var entry = new Entry(identifier(row.path("detailId")), positiveInt(row.path("unitOrdinal"), quantity));
            require(unique.add(entry), INVALID);
            result.add(entry);
        }
        return List.copyOf(result);
    }

    private static int positiveInt(JsonNode node, int limit) {
        require(node.isIntegralNumber() && node.canConvertToInt() && node.intValue() > 0 && node.intValue() <= limit, INVALID);
        return node.intValue();
    }

    private static String identifier(JsonNode node) {
        String id = node.textValue();
        require(id != null && id.matches("[1-9][0-9]{0,18}"), INVALID);
        return id;
    }
}
