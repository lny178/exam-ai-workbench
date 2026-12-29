package com.lumen.exam.wrongbook.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.lumen.exam.wrongbook.domain.ExamWrongBook;

/**
 * 错题本 Mapper。
 *
 * <p>为什么忽略租户插件：平台开启了 {@code tenant.enable}，插件会给所有未排除的表自动拼 {@code tenant_id}，
 * 而本表按「访问者标识」隔离、没有 tenant_id 列，不忽略会直接报 Unknown column。
 * 数据隔离由 owner_key 条件保证（所有查询都带 owner_key，见 Service）。</p>
 */
@InterceptorIgnore(tenantLine = "true")
public interface ExamWrongBookMapper extends BaseMapper<ExamWrongBook> {
}
