package com.lumen.workflow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import com.lumen.workflow.entity.WorkflowEdge;

@Mapper
public interface WorkflowEdgeMapper extends BaseMapper<WorkflowEdge> {
}
