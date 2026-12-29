package com.lumen.chat.service.shortdrama;

import com.lumen.chat.domain.bo.shortdrama.ShortDramaComposeVideoBo;
import com.lumen.chat.domain.vo.shortdrama.ShortDramaComposeVideoVo;

import java.nio.file.Path;

public interface IShortDramaVideoComposeService {

    ShortDramaComposeVideoVo composeVideo(Long projectId, ShortDramaComposeVideoBo bo, Long userId);

    ShortDramaComposeVideoVo getComposedVideo(Long projectId, Long userId);

    Path getLocalComposedVideo(Long projectId, Long userId);

    void invalidateComposition(Long projectId);

    void deleteComposition(Long projectId);
}
