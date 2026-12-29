package com.lumen.common.chat.service.video;

import jakarta.validation.Valid;
import com.lumen.common.chat.entity.media.MediaGenerationResponse;
import com.lumen.common.chat.entity.video.VideoContext;

/**
 * Public text-to-video service.
 */
public interface IVideoGenerationService {

    MediaGenerationResponse generateVideo(@Valid VideoContext videoContext);

    MediaGenerationResponse retrieveVideo(@Valid VideoContext videoContext);

    String getProviderName();
}
