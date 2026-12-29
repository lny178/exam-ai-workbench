package com.lumen.chat.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import com.lumen.chat.domain.KnowledgeAttach;
import com.lumen.chat.domain.vo.knowledge.KnowledgeAttachVo;
import com.lumen.common.mybatis.core.mapper.BaseMapperPlus;
import java.util.List;
import java.util.Map;

/**
 * 知识库附件Mapper接口
 *
 * @date 2025-12-17
 */
@Mapper
public interface KnowledgeAttachMapper extends BaseMapperPlus<KnowledgeAttach, KnowledgeAttachVo> {

    /**
     * 统计指定知识库下的文档数量
     */
    @Select("SELECT COUNT(*) FROM knowledge_attach WHERE knowledge_id = #{knowledgeId}")
    int countByKnowledgeId(@Param("knowledgeId") Long knowledgeId);

    @Select("<script>SELECT knowledge_id AS knowledgeId, COUNT(*) AS documentCount " +
            "FROM knowledge_attach WHERE knowledge_id IN " +
            "<foreach collection='knowledgeIds' item='id' open='(' separator=',' close=')'>#{id}</foreach> " +
            "GROUP BY knowledge_id</script>")
    List<Map<String, Object>> countByKnowledgeIds(@Param("knowledgeIds") List<Long> knowledgeIds);
}
