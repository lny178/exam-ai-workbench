package com.lumen.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.lumen.workflow.entity.Workflow;

@Mapper
public interface WorkflowMapper extends BaseMapper<Workflow> {
}
