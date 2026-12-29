package com.lumen.system.controller.monitor;

import cn.dev33.satoken.annotation.SaCheckPermission;
import lombok.RequiredArgsConstructor;
import com.lumen.common.core.domain.R;
import com.lumen.common.mybatis.core.page.PageQuery;
import com.lumen.common.mybatis.core.page.TableDataInfo;
import com.lumen.common.trace.domain.bo.TraceRunBo;
import com.lumen.common.trace.domain.vo.TraceDetailVo;
import com.lumen.common.trace.domain.vo.TraceNodeVo;
import com.lumen.common.trace.domain.vo.TraceRunVo;
import com.lumen.common.trace.service.TraceRecordService;
import com.lumen.common.web.core.BaseController;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 链路追踪监控
 */
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/monitor/trace")
public class TraceController extends BaseController {

    private final TraceRecordService traceRecordService;

    /**
     * 获取链路追踪运行列表
     */
    @SaCheckPermission("monitor:trace:list")
    @GetMapping("/run/list")
    public TableDataInfo<TraceRunVo> list(TraceRunBo bo, PageQuery pageQuery) {
        return traceRecordService.pageRuns(bo, pageQuery);
    }

    /**
     * 获取链路追踪运行详情
     */
    @SaCheckPermission("monitor:trace:query")
    @GetMapping("/run/{traceId}")
    public R<TraceRunVo> run(@PathVariable String traceId) {
        return R.ok(traceRecordService.getRun(traceId));
    }

    /**
     * 获取链路追踪节点列表
     */
    @SaCheckPermission("monitor:trace:query")
    @GetMapping("/node/list/{traceId}")
    public R<List<TraceNodeVo>> nodes(@PathVariable String traceId) {
        return R.ok(traceRecordService.listNodes(traceId));
    }

    /**
     * 获取链路追踪完整详情
     */
    @SaCheckPermission("monitor:trace:query")
    @GetMapping("/detail/{traceId}")
    public R<TraceDetailVo> detail(@PathVariable String traceId) {
        return R.ok(traceRecordService.getDetail(traceId));
    }
}
