package com.lumen.workflow.controller.admin;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import com.lumen.common.core.domain.R;
import com.lumen.workflow.dto.workflow.WfComponentReq;
import com.lumen.workflow.dto.workflow.WfComponentSearchReq;
import com.lumen.workflow.entity.WorkflowComponent;
import com.lumen.workflow.service.WorkflowComponentService;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/admin/workflow/component")
@Validated
public class AdminWorkflowComponentController {
    @Resource
    private WorkflowComponentService workflowComponentService;

    @PostMapping("/search")
    public R<Page<WorkflowComponent>> search(@RequestBody WfComponentSearchReq searchReq, @NotNull @Min(1) Integer currentPage, @NotNull @Min(10) Integer pageSize) {
        return R.ok(workflowComponentService.search(searchReq, currentPage, pageSize));
    }

    @PostMapping("/enable")
    public R enable(@RequestParam String uuid, @RequestParam Boolean isEnable) {
        workflowComponentService.enable(uuid, isEnable);
        return R.ok();
    }

    @PostMapping("/del/{uuid}")
    public R del(@PathVariable String uuid) {
        workflowComponentService.deleteByUuid(uuid);
        return R.ok();
    }


    @PostMapping("/addOrUpdate")
    public R<WorkflowComponent> addOrUpdate(@Validated @RequestBody WfComponentReq req) {
        return R.ok(workflowComponentService.addOrUpdate(req));
    }

}
