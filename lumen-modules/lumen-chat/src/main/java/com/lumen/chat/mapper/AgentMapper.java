package com.lumen.chat.mapper;

import org.apache.ibatis.annotations.Mapper;
import com.lumen.common.mybatis.core.mapper.BaseMapperPlus;
import com.lumen.chat.domain.Agent;
import com.lumen.chat.domain.vo.agent.AgentVo;
/**
 * 智能体信息 Mapper
 *
 */
@Mapper
public interface AgentMapper extends BaseMapperPlus<Agent, AgentVo> {
}
