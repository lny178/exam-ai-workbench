package com.lumen.chat.service.video;

import lombok.extern.slf4j.Slf4j;
import com.lumen.common.chat.entity.media.MediaGenerationResponse;
import com.lumen.common.chat.entity.video.VideoContext;
import com.lumen.common.chat.service.video.IVideoGenerationService;
import org.springframework.validation.annotation.Validated;

@Slf4j
@Validated
public abstract class AbstractVideoGenerationService implements IVideoGenerationService {

    @Override
    public MediaGenerationResponse generateVideo(VideoContext videoContext) {
        return doGenerateVideo(videoContext);
    }

    @Override
    public MediaGenerationResponse retrieveVideo(VideoContext videoContext) {
        return doRetrieveVideo(videoContext);
    }

    protected abstract MediaGenerationResponse doGenerateVideo(VideoContext videoContext);

    protected abstract MediaGenerationResponse doRetrieveVideo(VideoContext videoContext);
}
