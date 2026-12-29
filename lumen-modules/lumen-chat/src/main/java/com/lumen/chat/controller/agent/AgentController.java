package com.lumen.chat.controller.agent;

import cn.dev33.satoken.annotation.SaCheckPermission;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import com.lumen.common.core.domain.R;
import com.lumen.common.excel.utils.ExcelUtil;
import com.lumen.common.idempotent.annotation.RepeatSubmit;
import com.lumen.common.log.annotation.Log;
import com.lumen.common.log.enums.BusinessType;
import com.lumen.common.mybatis.core.page.PageQuery;
import com.lumen.common.mybatis.core.page.TableDataInfo;
import com.lumen.common.web.core.BaseController;
import com.lumen.chat.domain.bo.agent.AgentBo;
import com.lumen.chat.domain.vo.agent.AgentVo;
import com.lumen.chat.domain.vo.agent.SkillOptionVo;
import com.lumen.chat.service.agent.IAgentService;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 智能体管理 Controller
 *
 */
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/agent/agent")
public class AgentController extends BaseController {

    private final IAgentService agentService;

    /**
     * 分页查询智能体列表
     */
    @SaCheckPermission("agent:agent:list")
    @GetMapping("/list")
    public TableDataInfo<AgentVo> list(AgentBo bo, PageQuery pageQuery) {
        return agentService.queryPageList(bo, pageQuery);
    }

    /**
     * 查询智能体列表（不分页，用于导出）
     */
    @SaCheckPermission("agent:agent:list")
    @GetMapping("/queryList")
    public R<List<AgentVo>> queryList(AgentBo bo) {
        return R.ok(agentService.queryList(bo));
    }

    /**
     * 导出智能体列表
     */
    @SaCheckPermission("agent:agent:export")
    @Log(title = "智能体管理", businessType = BusinessType.EXPORT)
    @PostMapping("/export")
    public void export(AgentBo bo, HttpServletResponse response) {
        List<AgentVo> list = agentService.queryList(bo);
        ExcelUtil.exportExcel(list, "智能体", AgentVo.class, response);
    }

    /**
     * 根据ID获取智能体详情
     */
    @SaCheckPermission("agent:agent:query")
    @GetMapping("/{id}")
    public R<AgentVo> getInfo(@PathVariable Long id) {
        return R.ok(agentService.queryById(id));
    }

    /**
     * 新增智能体
     */
    @SaCheckPermission("agent:agent:add")
    @Log(title = "智能体管理", businessType = BusinessType.INSERT)
    @RepeatSubmit
    @PostMapping
    public R<Void> add(@Validated @RequestBody AgentBo bo) {
        return toAjax(agentService.insertByBo(bo));
    }

    /**
     * 修改智能体
     */
    @SaCheckPermission("agent:agent:edit")
    @Log(title = "智能体管理", businessType = BusinessType.UPDATE)
    @RepeatSubmit
    @PutMapping
    public R<Void> edit(@Validated @RequestBody AgentBo bo) {
        return toAjax(agentService.updateByBo(bo));
    }

    /**
     * 删除智能体
     */
    @SaCheckPermission("agent:agent:remove")
    @Log(title = "智能体管理", businessType = BusinessType.DELETE)
    @DeleteMapping("/{ids}")
    public R<Void> remove(@PathVariable Long[] ids) {
        return toAjax(agentService.deleteByIds(List.of(ids)));
    }

    /**
     * 用户端聊天页智能体下拉选项（启用状态，不需权限校验）
     */
    @GetMapping("/agentOptions")
    public R<List<AgentVo>> agentOptions() {
        return R.ok(agentService.queryEnabledOptions());
    }

    /**
     * 列出当前租户已启用的技能，供智能体关联。
     */
    @SaCheckPermission("agent:agent:list")
    @GetMapping("/skillOptions")
    public R<List<SkillOptionVo>> skillOptions() {
        return R.ok(agentService.listSkillOptions());
    }

}
