package com.lumen.chat.controller.chat;

import java.util.List;
import java.util.Objects;

import lombok.RequiredArgsConstructor;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.*;
import cn.dev33.satoken.annotation.SaCheckPermission;
import lombok.extern.slf4j.Slf4j;
import com.lumen.common.chat.domain.bo.chat.ChatMessageBo;
import com.lumen.common.chat.domain.vo.chat.ChatMessageVo;
import com.lumen.common.core.exception.ServiceException;
import com.lumen.common.satoken.utils.LoginHelper;
import com.lumen.chat.service.chat.IChatMessageService;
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
import com.lumen.common.mybatis.core.page.TableDataInfo;

/**
 * 聊天消息
 *
 * <p>数据归属：聊天消息属于「高频、隐私敏感」数据，除超级管理员外的所有入口都必须
 * 按当前登录用户收敛，避免通过主键越权读取/修改/删除他人的聊天内容。</p>
 *
 * @date 2025-12-14
 */
@Slf4j
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/system/message")
public class ChatMessageController extends BaseController {

    /** 单次导出的最大行数，超出时提示缩小查询范围（避免全量结果集进内存） */
    private static final int MAX_EXPORT_ROWS = 50_000;

    private final IChatMessageService chatMessageService;

    /**
     * 查询聊天消息列表
     */
    @SaCheckPermission("system:message:list")
    @GetMapping("/list")
    public TableDataInfo<ChatMessageVo> list(ChatMessageBo bo, PageQuery pageQuery) {
        scopeToCurrentUser(bo);
        return chatMessageService.queryPageList(bo, pageQuery);
    }

    /**
     * 导出聊天消息列表
     */
    @SaCheckPermission("system:message:export")
    @Log(title = "聊天消息", businessType = BusinessType.EXPORT)
    @PostMapping("/export")
    public void export(ChatMessageBo bo, HttpServletResponse response) {
        scopeToCurrentUser(bo);
        // PageQuery 只有 (pageSize, pageNum) 构造器：一次最多取 MAX_EXPORT_ROWS 条用于导出
        PageQuery pageQuery = new PageQuery(MAX_EXPORT_ROWS, 1);
        TableDataInfo<ChatMessageVo> page = chatMessageService.queryPageList(bo, pageQuery);
        if (page.getTotal() > MAX_EXPORT_ROWS) {
            throw new ServiceException("本次导出命中 " + page.getTotal() + " 条记录，超过单次上限 "
                + MAX_EXPORT_ROWS + " 条，请按会话或时间段缩小范围后再导出");
        }
        ExcelUtil.exportExcel(page.getRows(), "聊天消息", ChatMessageVo.class, response);
    }

    /**
     * 获取聊天消息详细信息
     *
     * @param id 主键
     */
    @SaCheckPermission("system:message:query")
    @GetMapping("/{id}")
    public R<ChatMessageVo> getInfo(@NotNull(message = "主键不能为空")
                                     @PathVariable Long id) {
        ChatMessageVo vo = chatMessageService.queryById(id);
        assertOwned(vo);
        return R.ok(vo);
    }

    /**
     * 新增聊天消息
     */
    @SaCheckPermission("system:message:add")
    @Log(title = "聊天消息", businessType = BusinessType.INSERT)
    @RepeatSubmit()
    @PostMapping()
    public R<Void> add(@Validated(AddGroup.class) @RequestBody ChatMessageBo bo) {
        // 归属由服务端写入，禁止前端伪造
        bo.setUserId(LoginHelper.getUserId());
        return toAjax(chatMessageService.insertByBo(bo));
    }

    /**
     * 修改聊天消息
     */
    @SaCheckPermission("system:message:edit")
    @Log(title = "聊天消息", businessType = BusinessType.UPDATE)
    @RepeatSubmit()
    @PutMapping()
    public R<Void> edit(@Validated(EditGroup.class) @RequestBody ChatMessageBo bo) {
        assertOwned(chatMessageService.queryById(bo.getId()));
        // 不允许通过请求体改动归属
        bo.setUserId(null);
        return toAjax(chatMessageService.updateByBo(bo));
    }

    /**
     * 删除聊天消息
     *
     * @param ids 主键串
     */
    @SaCheckPermission("system:message:remove")
    @Log(title = "聊天消息", businessType = BusinessType.DELETE)
    @DeleteMapping("/{ids}")
    public R<Void> remove(@NotEmpty(message = "主键不能为空")
                          @PathVariable Long[] ids) {
        for (Long id : ids) {
            assertOwned(chatMessageService.queryById(id));
        }
        return toAjax(chatMessageService.deleteWithValidByIds(List.of(ids), true));
    }

    /**
     * 非超级管理员只能操作自己的数据：把查询条件强制收敛到当前用户
     */
    private void scopeToCurrentUser(ChatMessageBo bo) {
        if (!LoginHelper.isSuperAdmin()) {
            bo.setUserId(LoginHelper.getUserId());
        }
    }

    /**
     * 非超级管理员只能操作自己的数据：校验单条记录的归属
     */
    private void assertOwned(ChatMessageVo vo) {
        if (vo == null) {
            throw new ServiceException("消息不存在或已被删除");
        }
        if (LoginHelper.isSuperAdmin()) {
            return;
        }
        if (!Objects.equals(vo.getUserId(), LoginHelper.getUserId())) {
            log.warn("越权访问聊天消息被拦截: messageId={}, ownerId={}, currentUser={}",
                vo.getId(), vo.getUserId(), LoginHelper.getUserId());
            throw new ServiceException("无权访问他人的聊天消息");
        }
    }
}
