package com.lumen.chat.mapper;

import org.apache.ibatis.annotations.Mapper;
import com.lumen.common.mybatis.core.mapper.BaseMapperPlus;
import com.lumen.chat.domain.McpTool;
import com.lumen.chat.domain.vo.mcp.McpToolVo;

/**
 * MCP 工具信息 Mapper
 *
 */
@Mapper
public interface McpToolMapper extends BaseMapperPlus<McpTool, McpToolVo> {
}
