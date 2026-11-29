package com.kitex.mom.plan.service.impl;

import com.kitex.common.core.exception.CheckedException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** PMS 批次重排的不可变目标索引。首组沿用事件头，其余组从当次成功履历读取。 */
final class PurchaseReplanTargets {
    private static final String PREFIX = "PMS1:";
    private static final Pattern LEGACY = Pattern.compile(
            "已按PLAN当前MRP生成([1-9][0-9]?)个缺料情景、每个3个候选（(SRS-[1-9][0-9]{0,18}(?:,SRS-[1-9][0-9]{0,18}){0,19})），需先选择再A3发布");

    private PurchaseReplanTargets() {
    }

    /** 首组已在收件头。其余最多 49 个十进制 bigint 含分隔符和前缀最多 984 字符。 */
    static String encode(List<Long> ids) {
        if (ids.size() < 2 || ids.size() > 50 || ids.stream().anyMatch(id -> id == null || id <= 0)
                || new HashSet<>(ids).size() != ids.size()) {
            throw new CheckedException("采购改期生成的情景清单异常");
        }
        return PREFIX + ids.subList(1, ids.size()).stream().map(String::valueOf)
                .collect(Collectors.joining(","));
    }

    /** 结构化回执读取全组；旧回执的首组主键在事件头，其他组按历史业务编号另行核实。 */
    static List<Long> read(Long first, String content) {
        if (first == null || first <= 0) {
            throw new CheckedException("计划收件缺少原重排情景");
        }
        if (content == null || !content.startsWith(PREFIX)) {
            return List.of(first);
        }
        List<Long> ids = new ArrayList<>();
        ids.add(first);
        try {
            for (String token : content.substring(PREFIX.length()).split(",", -1)) {
                ids.add(Long.parseLong(token));
            }
        } catch (NumberFormatException ex) {
            throw new CheckedException("重排情景索引损坏");
        }
        if (!encode(ids).equals(content)) {
            throw new CheckedException("重排情景索引与原回执不符");
        }
        return ids;
    }

    /** 旧版按生成顺序写出最多 20 个情景业务号。只识别当时的固定格式及数量上限。 */
    static LegacyBatch legacy(String firstNo, String content) {
        var match = LEGACY.matcher(content == null ? "" : content);
        if (!match.matches()) {
            return new LegacyBatch(List.of(firstNo), true);
        }
        int total = Integer.parseInt(match.group(1));
        List<String> names = List.of(match.group(2).split(","));
        if (total < 2 || total > 50 || names.size() != Math.min(20, total)
                || !firstNo.equals(names.get(0)) || new HashSet<>(names).size() != names.size()) {
            throw new CheckedException("历史情景清单与计划收件不符");
        }
        return new LegacyBatch(names, names.size() < total);
    }

    /** names 为原摘要中明确保存的情景号，partial 表示另有未保存编号的组。 */
    record LegacyBatch(List<String> names, boolean partial) {
    }
}
