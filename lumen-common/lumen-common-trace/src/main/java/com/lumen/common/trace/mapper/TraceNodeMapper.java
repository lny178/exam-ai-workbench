package com.lumen.common.trace.mapper;

import com.lumen.common.mybatis.core.mapper.BaseMapperPlus;
import com.lumen.common.trace.domain.TraceNode;
import com.lumen.common.trace.domain.vo.TraceNodeVo;

/**
 * 链路追踪节点记录 Mapper。
 */
public interface TraceNodeMapper extends BaseMapperPlus<TraceNode, TraceNodeVo> {
}
