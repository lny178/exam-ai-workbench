package com.lumen.chat.domain.dto.mcp;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import com.lumen.chat.domain.McpTool;

import java.util.List;

/**
 * MCP 工具列表返回结果
 *
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class McpToolListResult {

    /**
     * 是否成功
     */
    private boolean success;

    /**
     * 工具列表
     */
    private List<McpToolListItem> data;

    /**
     * 总数
     */
    private int total;

    public static McpToolListResult of(List<McpTool> data) {
        List<McpToolListItem> publicData = data == null
            ? List.of()
            : data.stream().map(McpToolListItem::from).toList();
        return McpToolListResult.builder()
            .success(true)
            .data(publicData)
            .total(publicData.size())
            .build();
    }
}
