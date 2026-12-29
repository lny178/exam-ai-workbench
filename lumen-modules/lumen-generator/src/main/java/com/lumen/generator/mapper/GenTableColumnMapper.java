package com.lumen.generator.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.lumen.common.mybatis.core.mapper.BaseMapperPlus;
import com.lumen.generator.domain.GenTableColumn;

/**
 * 业务字段 数据层
 *
 */
@InterceptorIgnore(dataPermission = "true", tenantLine = "true")
public interface GenTableColumnMapper extends BaseMapperPlus<GenTableColumn, GenTableColumn> {

}
