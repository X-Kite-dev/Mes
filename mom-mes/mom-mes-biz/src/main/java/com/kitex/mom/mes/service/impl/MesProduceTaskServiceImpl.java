package com.kitex.mom.mes.service.impl;

import cn.hutool.core.collection.CollUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.mom.mes.dto.GanttListDTO;
import com.kitex.mom.mes.dto.GanttResultDTO;
import com.kitex.mom.mes.dto.RouteProcessDTO;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.mapper.MesProduceTaskMapper;
import com.kitex.mom.mes.service.MesProduceTaskService;
import com.kitex.mom.mes.util.MesFrozenExecutionGraph;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 生产工序任务单
 *
 * @author kitex
 * @since 2025-05-06
 */
@Service
@AllArgsConstructor
public class MesProduceTaskServiceImpl extends ServiceImpl<MesProduceTaskMapper, MesProduceTaskEntity> implements MesProduceTaskService {

    private final MesProduceTaskLookup lookup;

    /**
     * 查询列表
     *
     * @param query
     * @return
     */
    @Override
    public List<MesProduceTaskEntity> queryList(MesProduceTaskEntity query) {
        return this.list(new LambdaQueryWrapper<MesProduceTaskEntity>().eq(MesProduceTaskEntity::getTaskCode, query.getTaskCode()));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<RouteProcessDTO> queryProcessList(String taskCode, String taskId, String sourceTenant, String sourceFactory) {
        List<MesProduceTaskEntity> processTasks = lookup.workOrderOperations(taskCode, taskId, sourceTenant, sourceFactory);
        if (processTasks.isEmpty()) {
            return List.of();
        }
        MesFrozenExecutionGraph graph = MesFrozenExecutionGraph.of(processTasks);
        LocalDateTime now = LocalDateTime.now();
        return processTasks.stream().map(task -> {
            RouteProcessDTO process = MesOperationProgress.from(task);
            List<MesProduceTaskEntity> blocking = graph.predecessors(task).stream()
                    .filter(predecessor -> predecessor.getTransferReleasedTime() == null
                            || predecessor.getTransferReleasedTime().isAfter(now))
                    .toList();
            process.setReadyToStart(blocking.isEmpty());
            process.setBlockingPredecessorCodes(blocking.stream().map(MesProduceTaskEntity::getRouteCode)
                    .collect(Collectors.joining(",")));
            if (task.getRouteExecutionSchemaVersion() != null) {
                process.setBlockingPredecessorNodeCodes(blocking.stream().map(graph::key).collect(Collectors.joining(",")));
            }
            return process;
        }).toList();
    }

    private List<String> splitCodes(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split(",")).map(String::trim).filter(code -> !code.isBlank()).distinct().toList();
    }


    /**
     * 查询甘特图
     *
     * @param query
     * @return
     */
    @Override
    public GanttResultDTO getGanttList(MesProduceTaskEntity query) {
        List<MesProduceTaskEntity> tasks = this.list(new LambdaQueryWrapper<MesProduceTaskEntity>()
                .eq(query != null && query.getTaskCode() != null && !query.getTaskCode().isBlank(), MesProduceTaskEntity::getTaskCode, query.getTaskCode())
                .eq(query != null && query.getMatCode() != null && !query.getMatCode().isBlank(), MesProduceTaskEntity::getMatCode, query.getMatCode())
                .orderByAsc(MesProduceTaskEntity::getNoticeDate)
                .orderByAsc(MesProduceTaskEntity::getRouteOrder));

        GanttResultDTO resultDTO = new GanttResultDTO();
        if (CollUtil.isEmpty(tasks)) {
            resultDTO.setTaskList(new ArrayList<>());
            return resultDTO;
        }

        List<GanttListDTO> ganttGroups = tasks.stream()
                .collect(java.util.stream.Collectors.groupingBy(MesProduceTaskEntity::getTaskCode, java.util.LinkedHashMap::new, java.util.stream.Collectors.toList()))
                .entrySet().stream()
                .map(entry -> {
                    GanttListDTO dto = new GanttListDTO();
                    dto.setId(entry.getValue().get(0).getId());
                    dto.setTitle(entry.getKey());
                    dto.setChildren(entry.getValue());
                    return dto;
                }).toList();

        java.time.LocalDateTime minStart = tasks.stream()
                .map(task -> task.getStartTime() != null ? task.getStartTime() : task.getNoticeDate())
                .filter(java.util.Objects::nonNull)
                .min(java.time.LocalDateTime::compareTo)
                .orElse(null);

        java.time.LocalDateTime maxEnd = tasks.stream()
                .map(task -> task.getFinishTime() != null ? task.getFinishTime() : task.getNoticeDate())
                .filter(java.util.Objects::nonNull)
                .max(java.time.LocalDateTime::compareTo)
                .orElse(null);

        if (minStart != null) {
            resultDTO.setGanttStart(java.sql.Timestamp.valueOf(minStart));
        }
        if (maxEnd != null) {
            resultDTO.setGanttEnd(java.sql.Timestamp.valueOf(maxEnd));
        }
        resultDTO.setTaskList(ganttGroups);
        return resultDTO;
    }

}
