package com.lumen.chat.controller.chat;

import java.util.List;
import java.util.Objects;

import lombok.RequiredArgsConstructor;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.*;
import cn.dev33.satoken.annotation.SaCheckPermission;
import lombok.extern.slf4j.Slf4j;
import com.lumen.common.core.exception.ServiceException;
import com.lumen.common.satoken.utils.LoginHelper;
import com.lumen.chat.service.chat.IChatSessionService;
import com.lumen.chat.service.chat.impl.ChatServiceFacade;
import org.springframework.web.bind.annotation.*;
import org.springframework.validation.annotation.Validated;
import com.lumen.common.idempotent.annotation.RepeatSubmit;
import com.lumen.common.log.annotation.Log;
import com.lumen.common.web.core.BaseController;
import com.lumen.common.mybatis.core.page.PageQuery;
import com.lumen.common.core.domain.R;
import com.lumen.common.core.validate.AddGroup;
import com.lumen.common.core.validate.EditGroup;
import com.lumen.common.log.enums.BusinessType;
import com.lumen.common.excel.utils.ExcelUtil;
import com.lumen.chat.domain.vo.chat.ChatSessionVo;
import com.lumen.chat.domain.bo.chat.ChatSessionBo;
import com.lumen.common.mybatis.core.page.TableDataInfo;

/**
 * 会话管理
 *
 * <p>数据归属：会话与聊天记录属于用户私有数据。除超级管理员外的所有入口（列表、详情、
 * 改名、删除、导出）都必须按当前登录用户收敛，避免拿着主键就能操作他人会话。</p>
 *
 * @date 2025-12-30
 */
@Slf4j
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/system/session")
public class ChatSessionController extends BaseController {

    /** 单次导出的最大行数 */
    private static final int MAX_EXPORT_ROWS = 50_000;

    private final IChatSessionService chatSessionService;

    private final ChatServiceFacade chatServiceFacade;

    /**
     * 查询会话管理列表
     */
    @SaCheckPermission("system:session:list")
    @GetMapping("/list")
    public TableDataInfo<ChatSessionVo> list(ChatSessionBo bo, PageQuery pageQuery) {
        if (!LoginHelper.isLogin()) {
            // 如果用户没有登录,返回空会话列表
            return TableDataInfo.build();
        }
        // 默认查询当前用户会话
        scopeToCurrentUser(bo);
        return chatSessionService.queryPageList(bo, pageQuery);
    }

    /**
     * 导出会话管理列表
     */
    @SaCheckPermission("system:session:export")
    @Log(title = "会话管理", businessType = BusinessType.EXPORT)
    @PostMapping("/export")
    public void export(ChatSessionBo bo, HttpServletResponse response) {
        scopeToCurrentUser(bo);
        // PageQuery 只有 (pageSize, pageNum) 构造器：一次最多取 MAX_EXPORT_ROWS 条用于导出
        PageQuery pageQuery = new PageQuery(MAX_EXPORT_ROWS, 1);
        TableDataInfo<ChatSessionVo> page = chatSessionService.queryPageList(bo, pageQuery);
        if (page.getTotal() > MAX_EXPORT_ROWS) {
            throw new ServiceException("本次导出命中 " + page.getTotal() + " 条记录，超过单次上限 "
                + MAX_EXPORT_ROWS + " 条，请缩小范围后再导出");
        }
        ExcelUtil.exportExcel(page.getRows(), "会话管理", ChatSessionVo.class, response);
    }

    /**
     * 获取会话管理详细信息
     *
     * @param id 主键
     */
    @SaCheckPermission("system:session:query")
    @GetMapping("/{id}")
    public R<ChatSessionVo> getInfo(@NotNull(message = "主键不能为空")
                                     @PathVariable Long id) {
        ChatSessionVo vo = chatSessionService.queryById(id);
        assertOwned(vo, id);
        return R.ok(vo);
    }

    /**
     * 新增会话管理
     */
    @SaCheckPermission("system:session:add")
    @Log(title = "会话管理", businessType = BusinessType.INSERT)
    @RepeatSubmit()
    @PostMapping()
    public R<Long> add(@Validated(AddGroup.class) @RequestBody ChatSessionBo bo) {
        // 归属由服务端写入，禁止前端伪造
        bo.setUserId(LoginHelper.getUserId());
        chatSessionService.insertByBo(bo);
        // 返回会话id
        return R.ok(bo.getId());
    }

    /**
     * 修改会话管理
     */
    @SaCheckPermission("system:session:edit")
    @Log(title = "会话管理", businessType = BusinessType.UPDATE)
    @RepeatSubmit()
    @PutMapping()
    public R<Void> edit(@Validated(EditGroup.class) @RequestBody ChatSessionBo bo) {
        assertOwned(chatSessionService.queryById(bo.getId()), bo.getId());
        // 不允许通过请求体改动归属
        bo.setUserId(null);
        return toAjax(chatSessionService.updateByBo(bo));
    }

    /**
     * 删除会话管理
     *
     * @param ids 主键串
     */
    @SaCheckPermission("system:session:remove")
    @Log(title = "会话管理", businessType = BusinessType.DELETE)
    @DeleteMapping("/{ids}")
    public R<Void> remove(@NotEmpty(message = "主键不能为空")
                          @PathVariable Long[] ids) {
        for (Long id : ids) {
            assertOwned(chatSessionService.queryById(id), id);
        }
        R<Void> result = toAjax(chatSessionService.deleteWithValidByIds(List.of(ids), true));
        // 同步清掉内存里的会话窗口，避免"会话已删但上下文还在内存里被继续用"
        for (Long id : ids) {
            chatServiceFacade.evictSessionMemory(id);
        }
        return result;
    }

    /**
     * 非超级管理员只能操作自己的数据：把查询条件强制收敛到当前用户
     */
    private void scopeToCurrentUser(ChatSessionBo bo) {
        if (!LoginHelper.isSuperAdmin()) {
            bo.setUserId(LoginHelper.getUserId());
        }
    }

    /**
     * 非超级管理员只能操作自己的数据：校验单条记录的归属
     */
    private void assertOwned(ChatSessionVo vo, Long id) {
        if (vo == null) {
            throw new ServiceException("会话不存在或已被删除");
        }
        if (LoginHelper.isSuperAdmin()) {
            return;
        }
        if (!Objects.equals(vo.getUserId(), LoginHelper.getUserId())) {
            log.warn("越权访问会话被拦截: sessionId={}, ownerId={}, currentUser={}",
                id, vo.getUserId(), LoginHelper.getUserId());
            throw new ServiceException("无权操作他人的会话");
        }
    }
}
