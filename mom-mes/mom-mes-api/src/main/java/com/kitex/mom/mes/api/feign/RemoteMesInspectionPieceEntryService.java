package com.kitex.mom.mes.api.feign;

import com.kitex.common.core.util.R;
import com.kitex.common.feign.annotation.InternalCall;
import com.kitex.mom.mes.Constants;
import com.kitex.mom.mes.dto.MesPieceCustody;
import com.kitex.mom.mes.dto.MesReworkPieceSource;
import com.kitex.mom.mes.dto.MesInspectionPieceEntryDTO.*;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

@FeignClient(contextId = "remoteMesInspectionPieceEntryService", value = Constants.Name)
public interface RemoteMesInspectionPieceEntryService {
    @InternalCall
    @PostMapping("/inspection-piece-entry/internal/query")
    R<View> query(@RequestBody Query query);

    /** 按已接收的实际子复检及原规范码读取本次返工的现场观察。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/inspection-piece-entry/internal/rework-observation")
    R<ReworkObservation> reworkObservation(@RequestBody ReworkQuery query);

    /** QMS 按已登记样本核对正式报工、过站和来源计划，返回一件在本次查询时的生产事实。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/inspection-piece-entry/internal/rework-source")
    R<MesReworkPieceSource.Proof> reworkSource(@RequestBody MesReworkPieceSource.Query query);

    /** 返工申请提交前核对正式质量事件和待交接实物库存。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/inspection-piece-entry/internal/rework-stock")
    R<MesReworkPieceSource.Handover> reworkStock(@RequestBody MesReworkPieceSource.StockQuery query);

    /** 查询车间对原申请的保管及退回凭证。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/inspection-piece-entry/internal/custody/read")
    R<MesPieceCustody.Receipt> custody(@RequestBody MesPieceCustody.Key key);

    /** 车间按原申请接收已复扫的单件。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/inspection-piece-entry/internal/custody/receive")
    R<MesPieceCustody.Receipt> receive(@RequestBody MesPieceCustody.Delivery delivery);

    /** 车间按同一原件退回，解除 MES 库存保管。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/inspection-piece-entry/internal/custody/return")
    R<MesPieceCustody.Receipt> giveBack(@RequestBody MesPieceCustody.Key key);
}
