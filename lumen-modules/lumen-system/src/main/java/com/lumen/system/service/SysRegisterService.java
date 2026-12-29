package com.lumen.system.service;

import cn.hutool.core.convert.Convert;
import cn.hutool.crypto.digest.BCrypt;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import com.lumen.common.core.constant.Constants;
import com.lumen.common.core.domain.model.RegisterBody;
import com.lumen.common.core.enums.UserType;
import com.lumen.common.core.exception.user.UserException;
import com.lumen.common.core.utils.MessageUtils;
import com.lumen.common.core.utils.ServletUtils;
import com.lumen.common.core.utils.SpringUtils;
import com.lumen.common.log.event.LogininforEvent;
import com.lumen.common.mybatis.helper.DataPermissionHelper;
import com.lumen.common.tenant.helper.TenantHelper;
import com.lumen.system.domain.SysUser;
import com.lumen.system.domain.bo.SysUserBo;
import com.lumen.system.mapper.SysUserMapper;
import org.springframework.stereotype.Service;

/**
 * 注册校验方法
 *
 */
@RequiredArgsConstructor
@Service
public class SysRegisterService {

    private final ISysUserService userService;
    private final SysUserMapper userMapper;
    private final ISysConfigService configService;

    /**
     * 注册默认角色配置 key，值为角色 ID；未配置或为空则不绑定角色。
     */
    private static final String DEFAULT_ROLE_CONFIG_KEY = "sys.register.defaultRoleId";

    /**
     * 注册
     */
    public void register(RegisterBody registerBody) {
        String tenantId = registerBody.getTenantId();
        String phonenumber = registerBody.getPhonenumber();
        String username = registerBody.getUsername();
        String password = registerBody.getPassword();
        // 校验用户类型是否存在
        String userType = UserType.getUserType(registerBody.getUserType()).getUserType();

        SysUserBo sysUser = new SysUserBo();
        sysUser.setUserName(username);
        sysUser.setNickName(username);
        sysUser.setPhonenumber(phonenumber);
        sysUser.setPassword(BCrypt.hashpw(password));
        sysUser.setUserType(userType);

        boolean exist = TenantHelper.dynamic(tenantId, () -> userMapper.exists(new LambdaQueryWrapper<SysUser>()
            .eq(SysUser::getUserName, sysUser.getUserName())));
        if (exist) {
            throw new UserException("user.register.save.error", username);
        }
        boolean regFlag = TenantHelper.dynamic(tenantId, () -> userService.registerUser(sysUser, tenantId));
        if (!regFlag) {
            throw new UserException("user.register.error");
        }
        // 绑定默认角色（未配置则跳过，不影响注册流程）
        bindDefaultRole(tenantId, sysUser.getUserId());
        recordLogininfor(tenantId, username, Constants.REGISTER, MessageUtils.message("user.register.success"));
    }

    /**
     * 读取配置 sys.register.defaultRoleId 并为新用户绑定默认角色。
     * 配置为空或角色 ID 无效时静默跳过。
     */
    private void bindDefaultRole(String tenantId, Long userId) {
        if (userId == null) {
            return;
        }
        Long defaultRoleId = TenantHelper.dynamic(tenantId, () ->
            Convert.toLong(configService.selectConfigByKey(DEFAULT_ROLE_CONFIG_KEY), null));
        if (defaultRoleId == null) {
            return;
        }
        DataPermissionHelper.ignore(() -> TenantHelper.ignore(() -> userService.insertUserAuth(userId, new Long[]{defaultRoleId})));
    }

    /**
     * 记录登录信息
     *
     * @param tenantId 租户ID
     * @param username 用户名
     * @param status   状态
     * @param message  消息内容
     * @return
     */
    private void recordLogininfor(String tenantId, String username, String status, String message) {
        LogininforEvent logininforEvent = new LogininforEvent();
        logininforEvent.setTenantId(tenantId);
        logininforEvent.setUsername(username);
        logininforEvent.setStatus(status);
        logininforEvent.setMessage(message);
        logininforEvent.setRequest(ServletUtils.getRequest());
        SpringUtils.context().publishEvent(logininforEvent);
    }

}
