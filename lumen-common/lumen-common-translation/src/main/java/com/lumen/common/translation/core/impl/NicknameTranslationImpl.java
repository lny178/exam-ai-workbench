package com.lumen.common.translation.core.impl;

import lombok.AllArgsConstructor;
import com.lumen.common.core.service.UserService;
import com.lumen.common.translation.annotation.TranslationType;
import com.lumen.common.translation.constant.TransConstant;
import com.lumen.common.translation.core.TranslationInterface;

/**
 * 用户名称翻译实现
 *
 */
@AllArgsConstructor
@TranslationType(type = TransConstant.USER_ID_TO_NICKNAME)
public class NicknameTranslationImpl implements TranslationInterface<String> {

    private final UserService userService;

    @Override
    public String translation(Object key, String other) {
        if (key instanceof Long id) {
            return userService.selectNicknameByIds(id.toString());
        } else if (key instanceof String ids) {
            return userService.selectNicknameByIds(ids);
        }
        return null;
    }
}
