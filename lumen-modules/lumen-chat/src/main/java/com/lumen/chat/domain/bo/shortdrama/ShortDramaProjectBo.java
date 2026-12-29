package com.lumen.chat.domain.bo.shortdrama;

import io.github.linpeilie.annotations.AutoMapper;
import lombok.Data;
import lombok.EqualsAndHashCode;
import com.lumen.common.mybatis.core.domain.BaseEntity;
import com.lumen.chat.domain.ShortDramaProject;

@Data
@EqualsAndHashCode(callSuper = true)
@AutoMapper(target = ShortDramaProject.class, reverseConvertGenerate = false)
public class ShortDramaProjectBo extends BaseEntity {

    private Long id;

    private Long userId;

    private String projectName;

    private String description;

    private String originalIdea;

    private String status;

    private String artStyle;
    private String aestheticSkillName;
    private String directorSkillName;
    private java.util.List<String> storyboardSkillNames;

    private String composeAspectRatio;
}
