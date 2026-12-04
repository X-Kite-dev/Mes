package com.kitex.mom.plan.service;

import com.kitex.mom.plan.dto.PlnResourceLoadQueryDTO;
import com.kitex.mom.plan.vo.PlnResourceLoadOperationVO;
import com.kitex.mom.plan.vo.PlnResourceLoadVO;

import com.kitex.mom.plan.vo.PlnToolingWindowReview.Window;

import java.time.LocalDate;
import java.util.List;

public interface PlnResourceLoadService {

    /** 取得与 APS 同口径的连续工作时段，班次或日历服务不可用时拒绝推算换装机会。 */
    List<Window> verifiedWorkingWindows(LocalDate start, LocalDate end);

    List<PlnResourceLoadVO> queryDailyLoads(PlnResourceLoadQueryDTO query);

    List<PlnResourceLoadOperationVO> queryLoadOperations(Long taskId, String resourceType,
                                                         String resourceCode, LocalDate loadDate);
}
